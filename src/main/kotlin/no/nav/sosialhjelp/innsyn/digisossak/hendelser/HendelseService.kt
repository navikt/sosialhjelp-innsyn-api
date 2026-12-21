package no.nav.sosialhjelp.innsyn.digisossak.hendelser

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.DokumentasjonEtterspurt
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.ForelopigSvarMottatt
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.KravEndret
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.KravType
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.OppgaverTrukket
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SaksStatusEndret
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadHendelse
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadKravLagtTil
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadSendt
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadsStatusEndret
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.TildeltNavKontor
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.UtbetalingEndret
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.VedtakFattet
import no.nav.sosialhjelp.digisos.hendelser.domain.stripEnhetsnavnForKommune
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.Hendelse
import no.nav.sosialhjelp.innsyn.domain.HendelseTekstType
import no.nav.sosialhjelp.innsyn.domain.HistorikkType
import no.nav.sosialhjelp.innsyn.domain.UrlResponse
import no.nav.sosialhjelp.innsyn.domain.UtbetalingsStatus
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.klage.KlageService
import no.nav.sosialhjelp.innsyn.navenhet.NorgClient
import no.nav.sosialhjelp.innsyn.utils.hentDokumentUrl
import no.nav.sosialhjelp.innsyn.utils.logger
import no.nav.sosialhjelp.innsyn.utils.unixToLocalDateTime
import no.nav.sosialhjelp.innsyn.vedlegg.InternalVedlegg
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.math.floor
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus as FoldSaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus as FoldSoknadsStatus

data class HendelseInfo(
    val hendelser: List<Hendelse>,
    val kommunenummer: String,
    val enhetNummer: String?,
    val enhetNavn: String?,
)

@Component
class HendelseService(
    private val innsynFoldService: InnsynFoldService,
    private val vedleggService: VedleggService,
    private val fiksService: FiksService,
    private val klageService: KlageService,
    private val norgClient: NorgClient,
    private val clientProperties: ClientProperties,
) {
    suspend fun hentHendelser(fiksDigisosId: String): HendelseInfo {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val foldResult = innsynFoldService.fold(digisosSak)
        val model = foldResult.soknad

        val historikk =
            foldResult.hendelser
                .mapNotNull { it.tilHistorikkHendelse(model) }
                .toMutableList()

        val vedlegg: List<InternalVedlegg> = vedleggService.hentEttersendteVedlegg(digisosSak, model)
        digisosSak.originalSoknadNAV?.timestampSendt?.let { historikk.leggTilHendelserForOpplastinger(it, vedlegg) }

        val gruppertHistorikk = historikk.grupperHendelserForUtbetalinger().toMutableList()
        gruppertHistorikk.leggTilHendelserForKlage(model.fiksDigisosId)

        return HendelseInfo(
            gruppertHistorikk.sortedBy { it.tidspunkt },
            digisosSak.kommunenummer,
            model.mottaker?.enhetsnummer,
            innsynFoldService.mottakerNavn(model),
        )
    }

    private suspend fun SoknadHendelse.tilHistorikkHendelse(soknad: Soknad): Hendelse? {
        val tidspunkt = unixToLocalDateTime(this.tidspunkt.toEpochMilliseconds())
        return when (this) {
            is SoknadSendt -> {
                Hendelse(
                    HendelseTekstType.SOKNAD_SEND_TIL_KONTOR,
                    tidspunkt,
                    soknadDokumentRef?.let {
                        UrlResponse(HendelseTekstType.SOKNAD_SEND_TIL_KONTOR_LENKETEKST, hentDokumentUrl(clientProperties, it))
                    },
                    tekstArgument = stripEnhetsnavnForKommune(mottaker.navn),
                )
            }

            is SoknadsStatusEndret -> {
                when (status) {
                    FoldSoknadsStatus.MOTTATT -> {
                        if (mottakerNavn == null) {
                            Hendelse(HendelseTekstType.SOKNAD_MOTTATT_UTEN_KOMMUNENAVN, tidspunkt)
                        } else {
                            Hendelse(HendelseTekstType.SOKNAD_MOTTATT_MED_KOMMUNENAVN, tidspunkt, tekstArgument = mottakerNavn)
                        }
                    }

                    FoldSoknadsStatus.UNDER_BEHANDLING -> {
                        Hendelse(HendelseTekstType.SOKNAD_UNDER_BEHANDLING, tidspunkt)
                    }

                    FoldSoknadsStatus.FERDIGBEHANDLET -> {
                        Hendelse(HendelseTekstType.SOKNAD_FERDIGBEHANDLET, tidspunkt)
                    }

                    FoldSoknadsStatus.BEHANDLES_IKKE -> {
                        Hendelse(HendelseTekstType.SOKNAD_BEHANDLES_IKKE, tidspunkt)
                    }

                    FoldSoknadsStatus.SENDT -> {
                        null
                    }
                }
            }

            is TildeltNavKontor -> {
                val destinasjon =
                    try {
                        norgClient.hentNavEnhet(tilEnhetsnummer).navn
                    } catch (e: Exception) {
                        if (e is CancellationException) currentCoroutineContext().ensureActive()
                        null
                    }
                val hendelseTekstType =
                    if (soknad.erPapirsoknad && erForsteTildeling) {
                        if (destinasjon != null) {
                            HendelseTekstType.SOKNAD_VIDERESENDT_PAPIRSOKNAD_MED_NORG_ENHET
                        } else {
                            HendelseTekstType.SOKNAD_VIDERESENDT_PAPIRSOKNAD_UTEN_NORG_ENHET
                        }
                    } else {
                        if (destinasjon != null) {
                            HendelseTekstType.SOKNAD_VIDERESENDT_MED_NORG_ENHET
                        } else {
                            HendelseTekstType.SOKNAD_VIDERESENDT_UTEN_NORG_ENHET
                        }
                    }
                Hendelse(
                    hendelseTekstType,
                    tidspunkt,
                    type = HistorikkType.TILDELT_NAV_KONTOR,
                    tekstArgument = destinasjon,
                )
            }

            is SaksStatusEndret -> {
                if (erNyeSak) {
                    val hendelsestype =
                        when (status) {
                            FoldSaksStatus.UNDER_BEHANDLING -> {
                                if (tittel != null) {
                                    HendelseTekstType.SAK_UNDER_BEHANDLING_MED_TITTEL
                                } else {
                                    HendelseTekstType.SAK_UNDER_BEHANDLING_UTEN_TITTEL
                                }
                            }

                            FoldSaksStatus.BEHANDLES_IKKE, FoldSaksStatus.IKKE_INNSYN -> {
                                if (tittel != null) {
                                    HendelseTekstType.SAK_KAN_IKKE_VISE_STATUS_MED_TITTEL
                                } else {
                                    HendelseTekstType.SAK_KAN_IKKE_VISE_STATUS_UTEN_TITTEL
                                }
                            }

                            else -> {
                                null
                            }
                        }
                    hendelsestype?.let {
                        Hendelse(it, tidspunkt, tekstArgument = tittel, saksReferanse = saksReferanse)
                    }
                } else if (status == FoldSaksStatus.IKKE_INNSYN || status == FoldSaksStatus.BEHANDLES_IKKE) {
                    if (tittel != null) {
                        Hendelse(
                            hendelseType = HendelseTekstType.SOKNAD_KAN_IKKE_VISE_STATUS_MED_TITTEL,
                            tidspunkt = tidspunkt,
                            tekstArgument = tittel,
                            saksReferanse = saksReferanse,
                        )
                    } else {
                        Hendelse(
                            hendelseType = HendelseTekstType.SOKNAD_KAN_IKKE_VISE_STATUS_UTEN_TITTEL,
                            tidspunkt = tidspunkt,
                            saksReferanse = saksReferanse,
                        )
                    }
                } else {
                    null
                }
            }

            is VedtakFattet -> {
                val url = UrlResponse(HendelseTekstType.VIS_BREVET_LENKETEKST, hentDokumentUrl(clientProperties, vedtakRef))
                if (saksTittel != null) {
                    Hendelse(
                        HendelseTekstType.SAK_FERDIGBEHANDLET_MED_TITTEL,
                        tidspunkt,
                        url,
                        tekstArgument = saksTittel,
                        saksReferanse = saksReferanse,
                    )
                } else {
                    Hendelse(
                        HendelseTekstType.SAK_FERDIGBEHANDLET_UTEN_TITTEL,
                        tidspunkt,
                        url,
                        saksReferanse = saksReferanse,
                    )
                }
            }

            is DokumentasjonEtterspurt -> {
                Hendelse(
                    HendelseTekstType.ETTERSPOR_MER_DOKUMENTASJON,
                    tidspunkt,
                    UrlResponse(HendelseTekstType.VIS_BREVET_LENKETEKST, hentDokumentUrl(clientProperties, forvaltningsbrevRef)),
                )
            }

            is OppgaverTrukket -> {
                Hendelse(HendelseTekstType.ETTERSPOR_IKKE_MER_DOKUMENTASJON, tidspunkt, null)
            }

            is ForelopigSvarMottatt -> {
                Hendelse(
                    HendelseTekstType.BREV_OM_SAKSBEANDLINGSTID,
                    tidspunkt,
                    UrlResponse(HendelseTekstType.VIS_BREVET_LENKETEKST, hentDokumentUrl(clientProperties, brevRef)),
                )
            }

            is UtbetalingEndret -> {
                Hendelse(
                    hendelseType = HendelseTekstType.UTBETALINGER_OPPDATERT,
                    tidspunkt = tidspunkt,
                    utbetalingsStatus = UtbetalingsStatus.valueOf(status.name),
                )
            }

            is KravEndret -> {
                when (kravType) {
                    KravType.DOKUMENTASJONKRAV -> {
                        Hendelse(
                            HendelseTekstType.DOKUMENTASJONKRAV,
                            tidspunkt,
                            type = HistorikkType.DOKUMENTASJONSKRAV,
                        )
                    }

                    KravType.VILKAR -> {
                        null
                    }
                }
            }

            is SoknadKravLagtTil -> {
                null
            }
        }
    }

    private fun MutableList<Hendelse>.leggTilHendelserForOpplastinger(
        timestampSoknadSendt: Long,
        vedlegg: List<InternalVedlegg>,
    ) {
        vedlegg
            .filter { it.tidspunktLastetOpp.isAfter(unixToLocalDateTime(timestampSoknadSendt)) }
            .filter { it.dokumentInfoList.isNotEmpty() }
            .groupBy { it.tidspunktLastetOpp }
            .forEach { (tidspunkt, samtidigOpplastedeVedlegg) ->
                val antallVedleggForTidspunkt = samtidigOpplastedeVedlegg.sumOf { it.dokumentInfoList.size }
                add(
                    Hendelse(HendelseTekstType.ANTALL_SENDTE_VEDLEGG, tidspunkt, tekstArgument = "$antallVedleggForTidspunkt"),
                )
            }
    }

    /**
     * Slår sammen påfølgende utbetalingshendelser med samme status i samme 5-minuttersvindu.
     * Bare påfølgende, så planlagt → stoppet → planlagt gir tre linjer.
     */
    private fun List<Hendelse>.grupperHendelserForUtbetalinger(): List<Hendelse> {
        val (utbetalingshendelser, andreHendelser) =
            partition { it.hendelseType == HendelseTekstType.UTBETALINGER_OPPDATERT }

        val grupperteUtbetalingshendelser =
            utbetalingshendelser
                .sortedBy { it.tidspunkt }
                .fold(mutableListOf<Hendelse>()) { grupperte, hendelse ->
                    val forrige = grupperte.lastOrNull()
                    val sammeGruppe =
                        forrige != null &&
                            forrige.utbetalingsStatus == hendelse.utbetalingsStatus &&
                            forrige.tidspunkt.rundNedTilNaermeste5Minutt() == hendelse.tidspunkt.rundNedTilNaermeste5Minutt()
                    if (!sammeGruppe) grupperte.add(hendelse)
                    grupperte
                }

        return andreHendelser + grupperteUtbetalingshendelser
    }

    private suspend fun MutableList<Hendelse>.leggTilHendelserForKlage(fiksDigisosId: String) {
        runCatching {
            klageService
                .hentKlager(UUID.fromString(fiksDigisosId))
                .forEach { klage ->
                    klage.timestampSendt?.also {
                        add(
                            Hendelse(
                                HendelseTekstType.KLAGE_SENDT,
                                unixToLocalDateTime(it),
                            ),
                        )
                    } ?: logger.error("Klage har ikke timestampSendt")
                }
        }.onFailure {
            logger.error("Feil ved innhenting av klager for historikk/hendelser")
            if (it is CancellationException) currentCoroutineContext().ensureActive()
        }
    }

    private fun LocalDateTime.rundNedTilNaermeste5Minutt(): LocalDateTime =
        withMinute((floor(this.minute / 5.0) * 5.0).toInt())
            .truncatedTo(ChronoUnit.MINUTES)

    companion object {
        private val logger by logger()
    }
}
