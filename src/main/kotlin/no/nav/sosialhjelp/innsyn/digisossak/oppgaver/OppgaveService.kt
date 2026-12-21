package no.nav.sosialhjelp.innsyn.digisossak.oppgaver

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.datetime.toJavaLocalDate
import no.nav.sbl.soknadsosialhjelp.vedlegg.JsonVedlegg
import no.nav.sosialhjelp.digisos.hendelser.domain.DokumentasjonEtterspurt
import no.nav.sosialhjelp.digisos.hendelser.domain.Dokumentasjonkrav
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadSendt
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.Oppgavestatus
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.utils.logger
import no.nav.sosialhjelp.innsyn.utils.unixToLocalDateTime
import no.nav.sosialhjelp.innsyn.vedlegg.InternalVedlegg
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.springframework.stereotype.Component
import kotlin.comparisons.nullsLast
import no.nav.sosialhjelp.digisos.hendelser.domain.Oppgavestatus as FoldOppgavestatus
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus as FoldSoknadsStatus

@Component
class OppgaveService(
    private val innsynFoldService: InnsynFoldService,
    private val vedleggService: VedleggService,
    private val fiksService: FiksService,
    private val meterRegistry: MeterRegistry,
) {
    private val oppgaveTeller = Counter.builder("oppgave_teller")

    suspend fun hentOppgaverBeta(fiksDigisosId: String): List<OppgaveResponseBeta> {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val model = innsynFoldService.fold(digisosSak).soknad
        if (model.avledetStatus == FoldSoknadsStatus.FERDIGBEHANDLET || model.dokumentasjonEtterspurt.isEmpty()) {
            return emptyList()
        }

        val ettersendteVedlegg = vedleggService.hentEttersendteVedlegg(digisosSak, model)

        val oppgaveResponseList =
            model.dokumentasjonEtterspurt
                .map { oppgave ->
                    val alleredeLastetOpp = finnAlleredeLastetOpp(oppgave, ettersendteVedlegg)
                    val hendelsetype =
                        when (oppgave.kilde) {
                            DokumentasjonEtterspurt.Kilde.DOKUMENTASJON_ETTERSPURT -> JsonVedlegg.HendelseType.DOKUMENTASJON_ETTERSPURT
                            DokumentasjonEtterspurt.Kilde.SOKNAD_VEDLEGG_KREVES -> JsonVedlegg.HendelseType.SOKNAD
                        }
                    OppgaveResponseBeta(
                        innsendelsesfrist = oppgave.frist?.toJavaLocalDate(),
                        oppgaveId = oppgave.referanse,
                        dokumenttype = oppgave.tittel ?: "",
                        tilleggsinformasjon = oppgave.beskrivelse,
                        hendelsetype = hendelsetype,
                        hendelsereferanse = oppgave.hendelsereferanse,
                        erFraInnsyn = oppgave.kilde == DokumentasjonEtterspurt.Kilde.DOKUMENTASJON_ETTERSPURT,
                        erLastetOpp = alleredeLastetOpp.isNotEmpty(),
                        opplastetDato = alleredeLastetOpp.firstOrNull()?.tidspunktLastetOpp,
                    )
                }.sortedWith(compareBy<OppgaveResponseBeta> { it.erLastetOpp }.thenBy { it.innsendelsesfrist })
        oppgaveTeller.tag("fiksDigisosId", fiksDigisosId).register(meterRegistry).increment(oppgaveResponseList.size.toDouble())
        return oppgaveResponseList
    }

    private fun finnAlleredeLastetOpp(
        oppgave: DokumentasjonEtterspurt,
        vedleggListe: List<InternalVedlegg>,
    ): List<InternalVedlegg> {
        val tidspunktForKrav = unixToLocalDateTime(oppgave.tidspunktForKrav.toEpochMilliseconds())
        return vedleggListe
            .filter { it.type == (oppgave.tittel ?: "") }
            .filter { it.tilleggsinfo == oppgave.beskrivelse }
            .filter { it.tidspunktLastetOpp.isAfter(tidspunktForKrav) }
    }

    suspend fun getVilkar(fiksDigisosId: String): List<VilkarResponse> {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val model = innsynFoldService.fold(digisosSak).soknad
        val alleVilkar = model.saker.flatMap { it.vilkar } + model.vilkarUtenSak
        if (alleVilkar.isEmpty()) {
            return emptyList()
        }

        val vilkarResponseList =
            alleVilkar
                .filter {
                    val isEmpty = it.tittel.isNullOrBlank() && it.beskrivelse.isNullOrBlank()
                    if (isEmpty) log.error("Tittel og beskrivelse på vilkår er tomt")
                    !isEmpty
                }.filter { it.status == FoldOppgavestatus.RELEVANT }
                .map {
                    val (tittel, beskrivelse) = tittelOgBeskrivelse(it.tittel, it.beskrivelse)
                    VilkarResponse(
                        unixToLocalDateTime(it.datoLagtTil.toEpochMilliseconds()).toLocalDate(),
                        it.referanse,
                        tittel,
                        beskrivelse,
                        it.status.toLegacyOppgavestatus(),
                        it.utbetalingsReferanser,
                        it.saksReferanse,
                    )
                }.sortedBy { it.hendelsetidspunkt }

        return vilkarResponseList
    }

    suspend fun getDokumentasjonkravBeta(fiksDigisosId: String): List<DokumentasjonkravDto> {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val model = innsynFoldService.fold(digisosSak).soknad
        val alleKrav = model.saker.flatMap { it.dokumentasjonkrav } + model.dokumentasjonkravUtenSak
        if (alleKrav.isEmpty()) {
            return emptyList()
        }

        val ettersendteVedlegg = vedleggService.hentEttersendteVedlegg(digisosSak, model)

        val dokumentasjonkravResponseList =
            alleKrav
                .asSequence()
                .filter {
                    val isEmpty = it.tittel.isNullOrBlank() && it.beskrivelse.isNullOrBlank()
                    if (isEmpty) log.error("Tittel og beskrivelse på dokumentasjonkrav er tomt")
                    !isEmpty
                }.filter { it.status == FoldOppgavestatus.RELEVANT }
                .map {
                    val (tittel, beskrivelse) = tittelOgBeskrivelse(it.tittel, it.beskrivelse)
                    val alleredeLastetOpp = finnAlleredeLastetOpp(it, ettersendteVedlegg)
                    DokumentasjonkravDto(
                        dokumentasjonkravId = it.gruppeId,
                        frist = it.frist?.toJavaLocalDate(),
                        hendelsetidspunkt = unixToLocalDateTime(it.datoLagtTil.toEpochMilliseconds()).toLocalDate(),
                        hendelsetype = JsonVedlegg.HendelseType.DOKUMENTASJONKRAV,
                        dokumentasjonkravReferanse = it.referanse,
                        tittel = tittel,
                        beskrivelse = beskrivelse,
                        status = it.status.toLegacyOppgavestatus(),
                        utbetalingsReferanse = it.utbetalingsReferanser,
                        saksreferanse = it.saksReferanse,
                        erLastetOpp = alleredeLastetOpp.isNotEmpty(),
                        opplastetDato = alleredeLastetOpp.firstOrNull()?.tidspunktLastetOpp,
                    )
                }.sortedWith(
                    compareBy<DokumentasjonkravDto> {
                        it.erLastetOpp
                    }.thenBy(nullsLast()) { it.frist },
                ).toList()

        return dokumentasjonkravResponseList
    }

    @Deprecated("Gammel funksjon", replaceWith = ReplaceWith("getDokumentasjonkravBeta(fiksDigisosId)"))
    suspend fun getDokumentasjonkrav(fiksDigisosId: String): List<DokumentasjonkravResponse> {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val model = innsynFoldService.fold(digisosSak).soknad
        val alleKrav = model.saker.flatMap { it.dokumentasjonkrav } + model.dokumentasjonkravUtenSak
        if (alleKrav.isEmpty()) {
            return emptyList()
        }

        val ettersendteVedlegg = vedleggService.hentEttersendteVedlegg(digisosSak, model)

        val dokumentasjonkravResponseList =
            alleKrav
                .asSequence()
                .filter {
                    val isEmpty = it.tittel.isNullOrBlank() && it.beskrivelse.isNullOrBlank()
                    if (isEmpty) log.error("Tittel og beskrivelse på dokumentasjonkrav er tomt")
                    !isEmpty
                }.filter { finnAlleredeLastetOpp(it, ettersendteVedlegg).isEmpty() }
                .filter { it.status == FoldOppgavestatus.RELEVANT }
                .groupBy { it.frist?.toJavaLocalDate() }
                .map { (key, value) ->
                    DokumentasjonkravResponse(
                        dokumentasjonkravId = value[0].gruppeId,
                        frist = key,
                        dokumentasjonkravElementer =
                            value.map {
                                val (tittel, beskrivelse) = tittelOgBeskrivelse(it.tittel, it.beskrivelse)
                                DokumentasjonkravElement(
                                    unixToLocalDateTime(it.datoLagtTil.toEpochMilliseconds()).toLocalDate(),
                                    JsonVedlegg.HendelseType.DOKUMENTASJONKRAV,
                                    it.referanse,
                                    tittel,
                                    beskrivelse,
                                    it.status.toLegacyOppgavestatus(),
                                    utbetalingsReferanse = it.utbetalingsReferanser,
                                )
                            },
                    )
                }.sortedWith(compareBy(nullsLast()) { it.frist })
                .toList()

        return dokumentasjonkravResponseList
    }

    private fun finnAlleredeLastetOpp(
        dokumentasjonkrav: Dokumentasjonkrav,
        vedleggListe: List<InternalVedlegg>,
    ): List<InternalVedlegg> {
        val datoLagtTil = unixToLocalDateTime(dokumentasjonkrav.datoLagtTil.toEpochMilliseconds())
        return vedleggListe
            .filter { it.type == dokumentasjonkrav.tittel }
            .filter { it.tilleggsinfo == dokumentasjonkrav.beskrivelse }
            .filter { it.tidspunktLastetOpp.isAfter(datoLagtTil) || dokumentasjonkrav.frist == null }
    }

    suspend fun sakHarStatusMottattOgIkkeHattSendt(fiksDigisosId: String): Boolean {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val foldResult = innsynFoldService.fold(digisosSak)
        if (foldResult.soknad.avledetStatus != FoldSoknadsStatus.MOTTATT) {
            return false
        }

        return foldResult.hendelser.none { it is SoknadSendt }
    }

    private fun tittelOgBeskrivelse(
        tittel: String?,
        beskrivelse: String?,
    ): Pair<String?, String?> = if (tittel.isNullOrBlank()) Pair(beskrivelse, null) else Pair(tittel, beskrivelse)

    private fun FoldOppgavestatus.toLegacyOppgavestatus(): Oppgavestatus =
        when (this) {
            FoldOppgavestatus.OPPFYLT, FoldOppgavestatus.IKKE_OPPFYLT -> Oppgavestatus.RELEVANT
            else -> Oppgavestatus.valueOf(name)
        }

    companion object {
        private val log by logger()
    }
}
