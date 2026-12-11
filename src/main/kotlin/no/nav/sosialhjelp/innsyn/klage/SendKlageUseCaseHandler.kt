package no.nav.sosialhjelp.innsyn.klage

import no.nav.sbl.soknadsosialhjelp.klage.JsonKlage
import no.nav.sbl.soknadsosialhjelp.vedlegg.JsonVedleggSpesifikasjon
import no.nav.sosialhjelp.innsyn.klage.draft.Klage
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftService
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import no.nav.sosialhjelp.innsyn.utils.logger
import no.nav.sosialhjelp.innsyn.vedlegg.FilForOpplasting
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class SendKlageUseCaseHandler(
    private val klageDraftService: KlageDraftService,
    private val metricsService: KlageMetricsService,
    private val klageService: KlageService,
    private val jsonKlageGenerator: JsonKlageGenerator,
    private val kommuneService: KommuneService,
    private val klageTilgangService: KlageTilgangService,
) {
    suspend fun sendKlage(
        digisosId: UUID,
        klageId: UUID,
    ) {
        val (metadata, klage) = klageDraftService.getDraft(klageId, digisosId) ?: error("Klage med klageId=$klageId finnes ikke")

        kommuneService.validerMottakOgInnsynForKommune(digisosId)
        if (!klageTilgangService.kanSendeKlage(digisosId)) {
            throw KlageIkkeTilgjengeligException("Klage er ikke tilgjengelig for denne Nav-enheten")
        }

        klageService
            .hentKlageForVedtak(digisosId, metadata.vedtakFilreferanseId)
            ?.also {
                if (it.klageId == klageId) {
                    klageDraftService.setStatusSendt(klageId, digisosId)
                    return
                }
                klageDraftService.deleteDraft(klageId, digisosId)
                throw KlageIkkeTilgjengeligException(
                    "Det finnes allerede en innsend klage for vedtak ${metadata.vedtakFilreferanseId} med klageId ${it.klageId}",
                )
            }

        val vedleggJson = createVedleggJson(klageId)
        if (klage.begrunnelse.isNullOrBlank() && vedleggJson.hasNoFiles()) {
            throw KlageValidationException("Klage mangler både tekst og vedlegg", KlageValidationException.Reason.MANGLER_TEKST_OG_VEDLEGG)
        }

        val jsonKlage = createKlageJson(digisosId, klage, metadata.vedtakFilreferanseId)
        val klagePdf = KlagePdfGenerator.generatePdf(jsonKlage, vedleggJson)

        runCatching { doSendKlage(jsonKlage, klagePdf, vedleggJson) }
            .onSuccess { klageDraftService.setStatusSendt(klageId, digisosId) }
            .getOrElse {
                klageDraftService.setStatusFeilet(klageId, digisosId)
                throw it
            }
    }

    private suspend fun createVedleggJson(klageId: UUID): JsonVedleggSpesifikasjon =
        runCatching { klageService.fetchJsonVedleggSpec(klageId) }
            .onFailure { metricsService.registerKlageSent(success = false) }
            .getOrElse { throw KlageIkkeSentException("Kunne ikke hente vedlegg for klageId=$klageId", it) }

    private suspend fun createKlageJson(
        digisosId: UUID,
        klage: Klage,
        vedtakId: UUID,
    ): JsonKlage =
        runCatching { jsonKlageGenerator.generateJsonKlage(klage, vedtakId, digisosId) }
            .onFailure { metricsService.registerKlageSent(success = false) }
            .getOrThrow()

    private suspend fun doSendKlage(
        jsonKlage: JsonKlage,
        klagePdf: FilForOpplasting,
        vedleggJson: JsonVedleggSpesifikasjon,
    ) {
        runCatching { klageService.sendKlage(jsonKlage, klagePdf, vedleggJson) }
            .onSuccess {
                logger.info(
                    "Klage sendt til kommunenummer=${jsonKlage.mottaker.kommunenummer}, enhetsnummer=${jsonKlage.mottaker.enhetsnummer}",
                )
                metricsService.registerKlageSent(success = true)
            }.onFailure {
                logger.error("Kunne ikke sende klage for digisosId=${jsonKlage.digisosId}, klageId=${jsonKlage.klageId}", it)
                metricsService.registerKlageSent(success = false)
            }.getOrElse {
                throw KlageIkkeSentException("Kunne ikke sende klage", it)
            }
    }

    companion object {
        private val logger by logger()
    }
}
