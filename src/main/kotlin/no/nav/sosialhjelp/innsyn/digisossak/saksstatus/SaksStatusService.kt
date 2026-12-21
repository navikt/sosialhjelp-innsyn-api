package no.nav.sosialhjelp.innsyn.digisossak.saksstatus

import kotlinx.datetime.toJavaLocalDate
import no.nav.sosialhjelp.digisos.hendelser.domain.Sak
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.SaksStatus
import no.nav.sosialhjelp.innsyn.domain.UtfallVedtak
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.utils.hentDokumentUrl
import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.stereotype.Component
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus as FoldSaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.UtfallVedtak as FoldUtfallVedtak
import no.nav.sosialhjelp.digisos.hendelser.domain.Vedtak as FoldVedtak

const val DEFAULT_SAK_TITTEL = "default_sak_tittel"

@Component
class SaksStatusService(
    private val innsynFoldService: InnsynFoldService,
    private val fiksService: FiksService,
    private val clientProperties: ClientProperties,
) {
    private val log by logger()

    suspend fun hentSaksStatuser(fiksDigisosId: String): List<SaksStatusResponse> {
        val digisosSak = fiksService.getSoknad(fiksDigisosId)
        val model = innsynFoldService.fold(digisosSak).soknad

        if (model.saker.isEmpty()) {
            return emptyList()
        }

        val responseList = model.saker.filter { it.saksStatus != FoldSaksStatus.FEILREGISTRERT }.map { mapToResponse(it) }
        log.info("Hentet ${responseList.size} sak(er) ${responseList.map { it.status?.name ?: "UKJENT_STATUS" }}")
        return responseList
    }

    private fun mapToResponse(sak: Sak): SaksStatusResponse {
        val saksStatus =
            if (sak.vedtak.isEmpty()) {
                sak.saksStatus?.let { SaksStatus.valueOf(it.name) } ?: SaksStatus.UNDER_BEHANDLING
            } else {
                SaksStatus.FERDIGBEHANDLET
            }
        val vedtakDtos = sak.vedtak.map { it.toVedtakDto(clientProperties) }
        val vedtakfilUrlList =
            vedtakDtos
                .map {
                    FilUrl(it.dato, it.vedtaksFilUrl, it.id)
                }.ifEmpty { null }
        val skalViseVedtakInfoPanel = getSkalViseVedtakInfoPanel(sak)
        val utfallVedtak = sak.vedtak.lastOrNull()?.utfall?.let { UtfallVedtak.valueOf(it.name) }
        return SaksStatusResponse(
            sak.tittel ?: DEFAULT_SAK_TITTEL,
            saksStatus,
            skalViseVedtakInfoPanel,
            vedtakfilUrlList,
            utfallVedtak,
            sak.referanse,
            vedtakDtos,
        )
    }

    fun getSkalViseVedtakInfoPanel(sak: Sak): Boolean =
        sak.vedtak.lastOrNull()?.let { it.utfall in listOf(FoldUtfallVedtak.DELVIS_INNVILGET, FoldUtfallVedtak.INNVILGET) } ?: false
}

internal fun FoldVedtak.toVedtakDto(clientProperties: ClientProperties): VedtakDto =
    VedtakDto(
        id = dokument.id.toString(),
        utfall = utfall?.let { UtfallVedtak.valueOf(it.name) },
        vedtaksFilUrl = hentDokumentUrl(clientProperties, dokument),
        dato = dato.toJavaLocalDate(),
        kanKlage = !vedtaksreferanse.isNullOrBlank(),
    )
