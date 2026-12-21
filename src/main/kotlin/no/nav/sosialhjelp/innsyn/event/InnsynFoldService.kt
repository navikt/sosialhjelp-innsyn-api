package no.nav.sosialhjelp.innsyn.event

import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonDigisosSoker
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonSaksStatus
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonUtbetaling
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonVedtakFattet
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.toInstant
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.filformat.vedlegg.Vedlegg
import no.nav.sosialhjelp.innsyn.navenhet.NorgClient
import no.nav.sosialhjelp.innsyn.utils.logger
import no.nav.sosialhjelp.innsyn.vedlegg.VEDLEGG_KREVES_STATUS
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.springframework.stereotype.Component
import kotlin.coroutines.cancellation.CancellationException

@Component
class InnsynFoldService(
    private val innsynService: InnsynService,
    private val vedleggService: VedleggService,
    private val hendelseFoldService: HendelseFoldService,
    private val norgClient: NorgClient,
) {
    suspend fun fold(digisosSak: DigisosSak): FoldResult = fold(digisosSak, innsynService.hentJsonDigisosSoker(digisosSak))

    suspend fun foldSaksoversikt(digisosSak: DigisosSak): FoldResult {
        val soker = innsynService.hentJsonDigisosSoker(digisosSak)
        return hendelseFoldService.fold(digisosSak, soker, null) {
            vedleggService.hentSoknadVedleggMedStatus(VEDLEGG_KREVES_STATUS, digisosSak).map {
                Vedlegg(type = it.type, tilleggsinfo = it.tilleggsinfo, hendelseReferanse = it.hendelseReferanse)
            }
        }
    }

    suspend fun foldSoknadsStatus(digisosSak: DigisosSak): FoldResult =
        fold(digisosSak, innsynService.hentJsonDigisosSoker(digisosSak)?.tilpassSaksreferanser())

    private suspend fun fold(
        digisosSak: DigisosSak,
        soker: JsonDigisosSoker?,
    ): FoldResult {
        val soknad = innsynService.hentOriginalSoknad(digisosSak)
        return hendelseFoldService.fold(digisosSak, soker, soknad) {
            vedleggService.hentSoknadVedleggMedStatus(VEDLEGG_KREVES_STATUS, digisosSak).map {
                Vedlegg(type = it.type, tilleggsinfo = it.tilleggsinfo, hendelseReferanse = it.hendelseReferanse)
            }
        }
    }

    // Søknadsstatus må beholde grupperingen fra EventService. Referansene i dette resultatet er ikke egnet for andre kallere.
    private fun JsonDigisosSoker.tilpassSaksreferanser(): JsonDigisosSoker {
        val referanser =
            hendelser
                .mapNotNull {
                    when (it) {
                        is JsonSaksStatus -> it.referanse
                        is JsonVedtakFattet -> it.saksreferanse
                        else -> null
                    }
                }.toMutableSet()
        val tommeReferanser = mutableMapOf<String, String>()

        fun referanseForFold(referanse: String): String =
            if (referanse.isNotBlank()) {
                referanse
            } else {
                tommeReferanser.getOrPut(referanse) {
                    var nyReferanse = "__innsyn_tom_saksreferanse__"
                    while (nyReferanse in referanser) nyReferanse += "_"
                    referanser.add(nyReferanse)
                    nyReferanse
                }
            }

        val saker = mutableListOf<String>()
        val tilpassedeHendelser = hendelser.toMutableList()
        hendelser.withIndex().sortedBy { it.value.hendelsestidspunkt.toInstant() }.forEach { (index, hendelse) ->
            tilpassedeHendelser[index] =
                when (hendelse) {
                    is JsonSaksStatus -> {
                        if (hendelse.referanse !in saker) saker.add(hendelse.referanse)
                        hendelse.copy(referanse = referanseForFold(hendelse.referanse))
                    }

                    is JsonVedtakFattet -> {
                        val saksreferanse =
                            saker.firstOrNull { it == hendelse.saksreferanse || it == "default" }
                                ?: hendelse.saksreferanse.also { saker.add(it) }
                        hendelse.copy(saksreferanse = referanseForFold(saksreferanse))
                    }

                    else -> {
                        hendelse
                    }
                }
        }
        return copy(hendelser = tilpassedeHendelser)
    }

    suspend fun foldUtbetalinger(digisosSak: DigisosSak): FoldResult =
        foldUtbetalinger(digisosSak, innsynService.hentJsonDigisosSoker(digisosSak))

    suspend fun foldUtbetalingerBulk(digisosSaker: List<DigisosSak>): List<Pair<DigisosSak, FoldResult>> {
        val sokerPerSak = innsynService.hentJsonDigisosSokerBulk(digisosSaker)
        return digisosSaker.map { sak -> sak to foldUtbetalinger(sak, sokerPerSak[sak.fiksDigisosId]) }
    }

    private suspend fun foldUtbetalinger(
        digisosSak: DigisosSak,
        soker: JsonDigisosSoker?,
    ): FoldResult {
        val hendelser =
            soker
                ?.hendelser
                ?.filter { it is JsonUtbetaling || it is JsonSaksStatus }
        return hendelseFoldService.foldUtbetalinger(digisosSak, soker?.copy(hendelser = hendelser.orEmpty()))
    }

    suspend fun mottakerNavn(soknad: Soknad): String? {
        val mottaker = soknad.mottaker ?: return null
        if (soknad.navKontorHistorikk.isEmpty()) return mottaker.navn
        return try {
            norgClient.hentNavEnhet(mottaker.enhetsnummer).navn
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            log.warn("Could not resolve assigned Nav office")
            "et annet Nav-kontor"
        }
    }

    companion object {
        private val log by logger()
    }
}
