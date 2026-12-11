package no.nav.sosialhjelp.innsyn.digisossak.saksstatus

import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.Sak
import no.nav.sosialhjelp.innsyn.domain.SaksStatus
import no.nav.sosialhjelp.innsyn.domain.UtfallVedtak
import no.nav.sosialhjelp.innsyn.domain.Vedtak
import no.nav.sosialhjelp.innsyn.event.EventService
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftService
import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.stereotype.Component
import java.util.UUID

const val DEFAULT_SAK_TITTEL = "default_sak_tittel"

@Component
class SaksStatusService(
    private val eventService: EventService,
    private val fiksService: FiksService,
    private val klageDraftService: KlageDraftService,
) {
    private val log by logger()

    suspend fun hentSaksStatuser(fiksDigisosId: String): List<SaksStatusResponse> {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val model = eventService.createModel(digisosSak)

        if (model.saker.isEmpty()) {
            return emptyList()
        }

        val vedtakMedUtkast = klageDraftService.vedtakMedAapentUtkast(fiksDigisosId)
        val responseList = model.saker.filter { it.saksStatus != SaksStatus.FEILREGISTRERT }.map { mapToResponse(it, vedtakMedUtkast) }
        log.info("Hentet ${responseList.size} sak(er) ${responseList.map { it.status?.name ?: "UKJENT_STATUS" }}")
        return responseList
    }

    private fun mapToResponse(
        sak: Sak,
        vedtakMedUtkast: Set<String>,
    ): SaksStatusResponse {
        val saksStatus =
            if (sak.vedtak.isEmpty()) {
                sak.saksStatus ?: SaksStatus.UNDER_BEHANDLING
            } else {
                SaksStatus.FERDIGBEHANDLET
            }
        val vedtakfilUrlList =
            sak.vedtak
                .map {
                    FilUrl(it.dato, it.vedtaksFilUrl, it.id)
                }.ifEmpty { null }
        val skalViseVedtakInfoPanel = getSkalViseVedtakInfoPanel(sak)
        val utfallVedtak = sak.vedtak.lastOrNull()?.utfall
        return SaksStatusResponse(
            sak.tittel ?: DEFAULT_SAK_TITTEL,
            saksStatus,
            skalViseVedtakInfoPanel,
            vedtakfilUrlList,
            utfallVedtak,
            sak.referanse,
            sak.vedtak.map { it.toVedtakDto(it.id in vedtakMedUtkast) },
        )
    }

    fun getSkalViseVedtakInfoPanel(sak: Sak): Boolean =
        sak.vedtak.lastOrNull()?.let { it.utfall in listOf(UtfallVedtak.DELVIS_INNVILGET, UtfallVedtak.INNVILGET) } ?: false
}

internal suspend fun KlageDraftService.vedtakMedAapentUtkast(fiksDigisosId: String): Set<String> {
    val id = runCatching { UUID.fromString(fiksDigisosId) }.getOrNull() ?: return emptySet()
    return getOpenDrafts(id).mapTo(mutableSetOf()) { it.vedtakFilreferanseId.toString() }
}

internal fun Vedtak.toVedtakDto(hasKlageUtkast: Boolean): VedtakDto =
    VedtakDto(
        id = id,
        utfall = utfall,
        vedtaksFilUrl = vedtaksFilUrl,
        dato = dato,
        kanKlage = kanKlage,
        hasKlageUtkast = hasKlageUtkast,
    )
