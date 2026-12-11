package no.nav.sosialhjelp.innsyn.klage.draft

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import no.nav.sosialhjelp.innsyn.klage.KlageAlleredeSendtException
import no.nav.sosialhjelp.innsyn.klage.KlageKanIkkeOpprettesException
import no.nav.sosialhjelp.innsyn.klage.KlageMetricsService
import no.nav.sosialhjelp.innsyn.klage.KlageService
import no.nav.sosialhjelp.innsyn.klage.KlageTilgangService
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class KlageDraftUseCaseHandler(
    private val kommuneService: KommuneService,
    private val klageTilgangService: KlageTilgangService,
    private val klageDraftService: KlageDraftService,
    private val klageService: KlageService,
    private val metricsService: KlageMetricsService,
) {
    suspend fun getDraftForVedtak(
        digisosId: UUID,
        vedtakId: UUID,
    ): Pair<KlageMetadata, Klage>? = klageDraftService.getDraftForVedtak(digisosId, vedtakId)

    suspend fun upsertDraft(
        digisosId: UUID,
        vedtakId: UUID,
        begrunnelse: String? = null,
    ): UpsertDraftResult {
        val draft = klageDraftService.getDraftForVedtak(digisosId, vedtakId)
        validerIngenKlageForVedtak(digisosId, vedtakId)
        kommuneService.validerMottakOgInnsynForKommune(digisosId)

        if (!klageTilgangService.kanSendeKlage(digisosId)) {
            throw KlageKanIkkeOpprettesException(KlageKanIkkeOpprettesException.Reason.IKKE_TILGJENGELIG)
        }
        klageDraftService.validerVedtakForKlage(digisosId, vedtakId)
        if (draft != null && TimestampUtil.nowWithMillis().toLocalDate().isAfter(draft.first.digitalKlagefrist.toLocalDate())) {
            throw KlageKanIkkeOpprettesException(KlageKanIkkeOpprettesException.Reason.KLAGEFRIST_UTLOPT)
        }

        if (draft != null) return UpsertDraftResult(false, updateDraft(draft, digisosId, begrunnelse))

        val result =
            runCatching { klageDraftService.createKlage(digisosId, vedtakId) }
                .onSuccess { metricsService.registerKlageOpprettet(true) }
                .map { UpsertDraftResult(true, it) }
                .getOrElse {
                    currentCoroutineContext().ensureActive()
                    if (it is DuplicateKeyException) {
                        validerIngenKlageForVedtak(digisosId, vedtakId)
                        val existing = klageDraftService.getDraftForVedtak(digisosId, vedtakId) ?: throw it
                        UpsertDraftResult(false, existing)
                    } else {
                        metricsService.registerKlageOpprettet(false)
                        throw it
                    }
                }
        return if (begrunnelse == null && result.created) result else result.copy(draft = updateDraft(result.draft, digisosId, begrunnelse))
    }

    suspend fun getOpenDrafts(digisosId: UUID): List<KlageMetadata> = klageDraftService.getOpenDrafts(digisosId)

    private suspend fun updateDraft(
        draft: Pair<KlageMetadata, Klage>,
        digisosId: UUID,
        begrunnelse: String?,
    ): Pair<KlageMetadata, Klage> {
        val updated = klageDraftService.updateDraft(draft.first.klageId, digisosId, begrunnelse ?: "")
        return draft.first to draft.second.copy(begrunnelse = begrunnelse ?: "", sistOppdatert = updated)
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
        if (klageDraftService.hasSubmittedKlage(digisosId, vedtakId) || klageService.hentKlageForVedtak(digisosId, vedtakId) != null) {
            throw KlageAlleredeSendtException()
        }
    }
}

data class UpsertDraftResult(
    val created: Boolean,
    val draft: Pair<KlageMetadata, Klage>,
)
