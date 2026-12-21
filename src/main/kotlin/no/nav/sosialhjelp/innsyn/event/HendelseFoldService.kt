package no.nav.sosialhjelp.innsyn.event

import io.opentelemetry.instrumentation.annotations.WithSpan
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonDigisosSoker
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonDokumentasjonEtterspurt
import no.nav.sbl.soknadsosialhjelp.soknad.JsonSoknad
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.digisos.hendelser.fold.SoknadMetadata
import no.nav.sosialhjelp.filformat.digisos.soker.DigisosSoker
import no.nav.sosialhjelp.filformat.filformatJson
import no.nav.sosialhjelp.filformat.vedlegg.Vedlegg
import no.nav.sosialhjelp.innsyn.utils.sosialhjelpJsonMapper
import org.springframework.stereotype.Component
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import no.nav.sosialhjelp.digisos.hendelser.fold.fold as foldHendelser

@Component
class HendelseFoldService(
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val foldDispatcher = dispatcher.limitedParallelism(MAX_CONCURRENT_FOLDS)

    @WithSpan("hendelseFold")
    suspend fun fold(
        digisosSak: DigisosSak,
        jsonDigisosSoker: JsonDigisosSoker?,
        jsonSoknad: JsonSoknad?,
        hentVedlegg: suspend () -> List<Vedlegg> = { emptyList() },
    ): FoldResult {
        val now = Clock.System.now()
        val clock =
            object : Clock {
                override fun now(): Instant = now
            }
        val timestampSendt = digisosSak.originalSoknadNAV?.timestampSendt?.takeIf { it != 0L }
        val oslo = ZoneId.of("Europe/Oslo")
        val sendtDato = timestampSendt?.let { java.time.Instant.ofEpochMilli(it).atZone(oslo).toLocalDate() }
        val idag = java.time.Instant.ofEpochMilli(now.toEpochMilliseconds()).atZone(oslo).toLocalDate()
        val skalHenteVedlegg =
            sendtDato != null &&
                sendtDato.isAfter(idag.minusDays(30)) &&
                jsonDigisosSoker?.hendelser?.none { it is JsonDokumentasjonEtterspurt } != false
        val vedlegg = if (skalHenteVedlegg) hentVedlegg() else emptyList()
        return withContext(foldDispatcher) {
            buildAndFold(jsonDigisosSoker, digisosSak, jsonSoknad, clock) { vedlegg }
        }
    }

    suspend fun foldUtbetalinger(
        digisosSak: DigisosSak,
        jsonDigisosSoker: JsonDigisosSoker?,
    ): FoldResult =
        withContext(foldDispatcher) {
            buildAndFold(jsonDigisosSoker, digisosSak, null, Clock.System, includeOriginalMetadata = false) { emptyList() }
        }

    private fun buildAndFold(
        jsonDigisosSoker: JsonDigisosSoker?,
        digisosSak: DigisosSak,
        jsonSoknad: JsonSoknad?,
        clock: Clock,
        includeOriginalMetadata: Boolean = true,
        hentVedlegg: () -> List<Vedlegg>,
    ): FoldResult {
        val digisosSoker =
            jsonDigisosSoker?.let {
                filformatJson.decodeFromString<DigisosSoker>(
                    sosialhjelpJsonMapper.writeValueAsString(it),
                )
            }
        val originalSoknad = digisosSak.originalSoknadNAV.takeIf { includeOriginalMetadata }
        return foldHendelser(
            digisosSoker,
            SoknadMetadata(
                fiksDigisosId = digisosSak.fiksDigisosId,
                kommunenummer = digisosSak.kommunenummer,
                erPapirsoknad = digisosSak.originalSoknadNAV == null,
                sistEndret =
                    Instant.fromEpochMilliseconds(digisosSak.digisosSoker?.timestampSistOppdatert ?: digisosSak.sistEndret),
                timestampSendt = originalSoknad?.timestampSendt?.takeIf { it != 0L }?.let(Instant::fromEpochMilliseconds),
                navEksternRefId = originalSoknad?.navEksternRefId,
                originalSoknadDokumentlagerId = originalSoknad?.soknadDokument?.dokumentlagerDokumentId?.let { Uuid.parse(it) },
                vedleggMetadataDokumentlagerId = originalSoknad?.vedleggMetadata,
                // fold falls back to digisosSoker.avsender when these are null.
                fagsystemNavn = null,
                fagsystemVersjon = null,
                mottakerEnhetsnummer = jsonSoknad?.mottaker?.enhetsnummer,
                mottakerEnhetsnavn = jsonSoknad?.mottaker?.navEnhetsnavn,
            ),
            clock = clock,
        ) { hentVedlegg() }
    }

    companion object {
        private const val MAX_CONCURRENT_FOLDS = 8
    }
}
