package no.nav.sosialhjelp.innsyn.klage.draft

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import no.nav.sosialhjelp.innsyn.klage.KlageFinnesAlleredeException
import no.nav.sosialhjelp.innsyn.klage.KlageIkkeTilgjengeligException
import no.nav.sosialhjelp.innsyn.klage.KlageMetricsService
import no.nav.sosialhjelp.innsyn.klage.KlageService
import no.nav.sosialhjelp.innsyn.klage.KlageTilgangService
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

@Component
class KlageDraftUseCaseHandler(
    private val kommuneService: KommuneService,
    private val klageTilgangService: KlageTilgangService,
    private val klageDraftService: KlageDraftService,
    private val klageService: KlageService,
    private val metricsService: KlageMetricsService,
) {
    suspend fun getOrCreateDraft(
        digisosId: UUID,
        vedtakId: UUID,
    ): Pair<KlageMetadata, Klage> {
        klageDraftService.getDraftForVedtak(digisosId, vedtakId)?.let { return it }
        kommuneService.validerMottakOgInnsynForKommune(digisosId)

        if (!klageTilgangService.kanSendeKlage(digisosId)) {
            throw KlageIkkeTilgjengeligException("Klage er ikke tilgjengelig for digisosId=$digisosId")
        }

        validerIngenKlageForVedtak(digisosId, vedtakId)

        return runCatching { klageDraftService.createKlage(digisosId, vedtakId) }
            .onSuccess { metricsService.registerKlageOpprettet(true) }
            .getOrElse {
                currentCoroutineContext().ensureActive()
                if (it is DuplicateKeyException) {
                    klageDraftService.getDraftForVedtak(digisosId, vedtakId) ?: throw it
                } else {
                    metricsService.registerKlageOpprettet(false)
                    throw it
                }
            }
    }

    suspend fun getOpenDrafts(digisosId: UUID): List<KlageMetadata> = klageDraftService.getOpenDrafts(digisosId)

    suspend fun updateDraft(
        klageId: UUID,
        digisosId: UUID,
        begrunnelse: String?,
    ): Instant {
        return klageDraftService.updateDraft(klageId, digisosId, begrunnelse ?: "")
    }

    suspend fun deleteDraft(
        klageId: UUID,
        digisosId: UUID,
    ) {
        runCatching { klageDraftService.deleteDraft(klageId, digisosId) }
            .onSuccess { metricsService.registerKlageAvbrutt() }
            .getOrThrow()
    }

    suspend fun kanSendeKlage(fiksDigisosId: UUID): Boolean = klageTilgangService.kanSendeKlage(fiksDigisosId)

    private suspend fun validerIngenKlageForVedtak(
        digisosId: UUID,
        vedtakId: UUID,
    ) {
        klageService.hentKlageForVedtak(digisosId, vedtakId)?.let {
            throw KlageFinnesAlleredeException("Det finnes allerede en innsend klage for vedtak $vedtakId med klageId ${it.klageId}")
        }
    }
}
