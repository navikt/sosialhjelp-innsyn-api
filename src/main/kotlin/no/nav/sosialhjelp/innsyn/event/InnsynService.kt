package no.nav.sosialhjelp.innsyn.event

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.withContext
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonDigisosSoker
import no.nav.sbl.soknadsosialhjelp.soknad.JsonSoknad
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.stereotype.Component

@Component
class InnsynService(
    private val fiksService: FiksService,
    private val kommuneService: KommuneService,
) {
    suspend fun hentJsonDigisosSoker(digisosSak: DigisosSak): JsonDigisosSoker? {
        val metadataId = digisosSak.digisosSoker?.metadata
        val sistOppdatert = digisosSak.digisosSoker?.timestampSistOppdatert
        return when {
            kommuneService.erInnsynDeaktivertForKommune(
                digisosSak.fiksDigisosId,
            ) -> {
                log.debug("Kommune har deaktivert innsyn -> henter ikke innsynsdata").let {
                    null
                }
            }

            metadataId != null && sistOppdatert != null -> {
                fiksService.getDocument(
                    digisosSak.fiksDigisosId,
                    metadataId,
                    JsonDigisosSoker::class.java,
                    "${metadataId}_$sistOppdatert",
                )
            }

            else -> {
                null
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun hentJsonDigisosSokerBulk(saker: List<DigisosSak>): Map<String, JsonDigisosSoker> =
        withContext(Dispatchers.IO) {
            saker
                .chunked(CHUNK_SIZE)
                .asFlow()
                .flatMapMerge(concurrency = MAX_CONCURRENT_CHUNK_REQUESTS) { chunk ->
                    flow { emit(fiksService.getAllInnsynsfiler(chunk)) }
                }.fold(mutableMapOf<String, JsonDigisosSoker>()) { acc, chunkMap ->
                    acc.apply { putAll(chunkMap) }
                }
        }

    suspend fun hentOriginalSoknad(digisosSak: DigisosSak): JsonSoknad? {
        val originalMetadataId = digisosSak.originalSoknadNAV?.metadata
        return when {
            originalMetadataId != null -> {
                fiksService.getDocument(
                    digisosSak.fiksDigisosId,
                    originalMetadataId,
                    JsonSoknad::class.java,
                )
            }

            else -> {
                null
            }
        }
    }

    companion object {
        private val log by logger()
        const val CHUNK_SIZE = 25
        const val MAX_CONCURRENT_CHUNK_REQUESTS = 10
    }
}
