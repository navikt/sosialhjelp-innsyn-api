package no.nav.sosialhjelp.innsyn.digisossak.brev

import kotlinx.datetime.toJavaLocalDate
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.utils.hentDokumentUrl
import no.nav.sosialhjelp.innsyn.utils.unixToLocalDateTime
import org.springframework.stereotype.Service
import java.time.LocalDateTime

@Service
class BrevService(
    private val fiksService: FiksService,
    private val innsynFoldService: InnsynFoldService,
    private val clientProperties: ClientProperties,
) {
    suspend fun getBrev(id: String): List<Brev> {
        val digisosSak = fiksService.getSoknad(id)
        val model = innsynFoldService.fold(digisosSak).soknad
        val forelopigSvarBrev: Brev? =
            model.forelopigSvar?.let {
                Brev(
                    type = Brev.BrevType.FORELOPIG_SVAR,
                    url = hentDokumentUrl(clientProperties, it.dokumentRef),
                    timestamp = unixToLocalDateTime(it.tidspunkt.toEpochMilliseconds()),
                )
            }

        val vedtaksbrev =
            (model.saker.flatMap { it.vedtak } + model.vedtakUtenSak).map {
                Brev(
                    type = Brev.BrevType.VEDTAK,
                    url = hentDokumentUrl(clientProperties, it.dokument),
                    timestamp = it.dato.toJavaLocalDate().atStartOfDay(),
                )
            }
        val dokEtterspurtBrev =
            model.dokumentasjonEtterspurt
                .mapNotNull { oppgave ->
                    oppgave.forvaltningsbrevRef?.let { ref ->
                        Brev(
                            type = Brev.BrevType.DOKUMENTASJON_ETTERSPURT,
                            url = hentDokumentUrl(clientProperties, ref),
                            timestamp = unixToLocalDateTime(oppgave.tidspunktForKrav.toEpochMilliseconds()),
                        )
                    }
                }.distinctBy { it.url }
        return listOf(
            vedtaksbrev,
            dokEtterspurtBrev,
            listOf(forelopigSvarBrev),
        ).flatten().filterNotNull().sortedByDescending { it.timestamp }
    }
}

data class Brev(
    val type: BrevType,
    val url: String,
    val timestamp: LocalDateTime?,
) {
    enum class BrevType {
        FORELOPIG_SVAR,
        DOKUMENTASJON_ETTERSPURT,
        VEDTAK,
    }
}
