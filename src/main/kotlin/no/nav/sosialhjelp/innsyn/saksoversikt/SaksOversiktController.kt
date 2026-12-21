package no.nav.sosialhjelp.innsyn.saksoversikt

import kotlinx.datetime.toJavaLocalDate
import no.nav.sosialhjelp.api.fiks.exceptions.FiksException
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadsStatusEndret
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.DokumentasjonkravResponse
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.OppgaveResponseBeta
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.OppgaveService
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.VilkarResponse
import no.nav.sosialhjelp.innsyn.digisossak.saksstatus.DEFAULT_SAK_TITTEL
import no.nav.sosialhjelp.innsyn.digisossak.saksstatus.toVedtakDto
import no.nav.sosialhjelp.innsyn.domain.ForelopigSvar
import no.nav.sosialhjelp.innsyn.domain.SaksStatus
import no.nav.sosialhjelp.innsyn.domain.SoknadsStatus
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.tilgang.TilgangskontrollService
import no.nav.sosialhjelp.innsyn.utils.hentDokumentUrl
import no.nav.sosialhjelp.innsyn.utils.unixToLocalDateTime
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus as FoldSaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus as FoldSoknadsStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.UtbetalingsStatus as FoldUtbetalingsStatus

@RestController
@RequestMapping("/api/v1/innsyn")
class SaksOversiktController(
    private val saksOversiktService: SaksOversiktService,
    private val fiksService: FiksService,
    private val innsynFoldService: InnsynFoldService,
    private val oppgaveService: OppgaveService,
    private val tilgangskontroll: TilgangskontrollService,
    private val clientProperties: ClientProperties,
) {
    @GetMapping("/saker")
    suspend fun hentAlleSaker(): ResponseEntity<List<SaksListeResponse>> {
        tilgangskontroll.sjekkTilgang()

        val alleSaker =
            try {
                saksOversiktService.hentAlleSaker()
            } catch (e: FiksException) {
                return ResponseEntity.status(503).build()
            }

        return ResponseEntity.ok(alleSaker)
    }

    @GetMapping("/sak/{fiksDigisosId}/detaljer")
    suspend fun getSaksDetaljer(
        @PathVariable fiksDigisosId: String,
    ): SaksDetaljerResponse {
        tilgangskontroll.sjekkTilgang()

        val sak = fiksService.getSoknad(fiksDigisosId)
        val foldResult = innsynFoldService.foldSaksoversikt(sak)
        val model = foldResult.soknad
        val oppgaver = hentNyeOppgaver(model, sak.fiksDigisosId)
        val vilkar = hentNyeVilkar(model, sak.fiksDigisosId)
        val dokkrav = hentNyeDokumentasjonkrav(model, sak.fiksDigisosId)
        val antallNyeVilkarOgDokumentasjonkrav = hentAntallNyeVilkarOgDokumentasjonkrav(model, sak.fiksDigisosId)
        val mottattTidspunkt =
            foldResult.hendelser
                .filterIsInstance<SoknadsStatusEndret>()
                .firstOrNull { it.status == FoldSoknadsStatus.MOTTATT }
                ?.tidspunkt
                ?.let { unixToLocalDateTime(it.toEpochMilliseconds()) }

        val soknadOpprettet =
            sak.originalSoknadNAV?.timestampSendt?.let { timestamp ->
                unixToLocalDateTime(timestamp)
            }
        val sistOppdatert = unixToLocalDateTime(setOfNotNull(sak.digisosSoker?.timestampSistOppdatert, sak.sistEndret).max())
        val forelopigSvar =
            model.forelopigSvar?.let {
                ForelopigSvar(
                    harMottattForelopigSvar = true,
                    link = hentDokumentUrl(clientProperties, it.dokumentRef),
                    timestamp = unixToLocalDateTime(it.tidspunkt.toEpochMilliseconds()),
                )
            } ?: ForelopigSvar(false, null)
        return SaksDetaljerResponse(
            fiksDigisosId = sak.fiksDigisosId,
            soknadTittel =
                model.saker
                    .filter { it.saksStatus != FoldSaksStatus.FEILREGISTRERT }
                    .joinToString { it.tittel ?: DEFAULT_SAK_TITTEL },
            status = SoknadsStatus.valueOf(model.avledetStatus.name),
            antallNyeOppgaver =
                oppgaver.filter { it.erFraInnsyn }.size +
                    antallNyeVilkarOgDokumentasjonkrav,
            antallNyeVilkarOgDokumentasjonKrav = antallNyeVilkarOgDokumentasjonkrav,
            dokumentasjonEtterspurt = oppgaver.isNotEmpty(),
            dokumentasjonkrav = dokkrav.sumOf { it.dokumentasjonkravElementer.size } > 0,
            vilkar = vilkar.isNotEmpty(),
            forelopigSvar = forelopigSvar,
            saker =
                model.saker.map { sakModel ->
                    SaksDetaljerResponse.Sak(
                        sakModel.vedtak.size,
                        sakModel.vedtak.map { it.toVedtakDto(clientProperties) },
                        if (sakModel.vedtak.isEmpty()) {
                            sakModel.saksStatus?.let { SaksStatus.valueOf(it.name) } ?: SaksStatus.UNDER_BEHANDLING
                        } else {
                            SaksStatus.FERDIGBEHANDLET
                        },
                    )
                },
            forsteOppgaveFrist = (oppgaver.mapNotNull { it.innsendelsesfrist } + dokkrav.mapNotNull { it.frist }).minOrNull(),
            sisteDokumentasjonKravFrist = dokkrav.mapNotNull { it.frist }.minOrNull(),
            mottattTidspunkt = mottattTidspunkt,
            sistOppdatert = sistOppdatert,
            soknadOpprettet = soknadOpprettet,
        )
    }

    private suspend fun hentAntallNyeVilkarOgDokumentasjonkrav(
        model: Soknad,
        fiksDigisosId: String,
    ): Int {
        // Alle vilkår og dokumentasjonskrav fjernes hvis alle utbetalinger har status utbetalt/annullert og er forbigått utbetalingsperioden med 21 dager
        val alleUtbetalinger = model.saker.flatMap { it.utbetalinger } + model.utbetalingerUtenSak
        val filterUtbetalinger =
            alleUtbetalinger
                .filter { utbetaling ->
                    utbetaling.status == FoldUtbetalingsStatus.UTBETALT || utbetaling.status == FoldUtbetalingsStatus.ANNULLERT
                }.filter { utbetaling -> utbetaling.tom?.toJavaLocalDate()?.isBefore(LocalDate.now().minusDays(21)) ?: false }

        return when {
            alleUtbetalinger.isNotEmpty() && alleUtbetalinger.size == filterUtbetalinger.size -> {
                0
            }

            else -> {
                hentNyeVilkar(model, fiksDigisosId).size +
                    hentNyeDokumentasjonkrav(model, fiksDigisosId).sumOf { it.dokumentasjonkravElementer.size }
            }
        }
    }

    private suspend fun hentNyeOppgaver(
        model: Soknad,
        fiksDigisosId: String,
    ): List<OppgaveResponseBeta> =
        when {
            model.dokumentasjonEtterspurt.isEmpty() -> emptyList()
            else -> oppgaveService.hentOppgaverBeta(fiksDigisosId).filter { !it.erLastetOpp }
        }

    private suspend fun hentNyeVilkar(
        model: Soknad,
        fiksDigisosId: String,
    ): List<VilkarResponse> =
        when {
            model.saker.all { it.vilkar.isEmpty() } && model.vilkarUtenSak.isEmpty() -> emptyList()
            else -> oppgaveService.getVilkar(fiksDigisosId)
        }

    private suspend fun hentNyeDokumentasjonkrav(
        model: Soknad,
        fiksDigisosId: String,
    ): List<DokumentasjonkravResponse> =
        when {
            model.saker.all { it.dokumentasjonkrav.isEmpty() } && model.dokumentasjonkravUtenSak.isEmpty() -> emptyList()
            else -> oppgaveService.getDokumentasjonkrav(fiksDigisosId)
        }
}
