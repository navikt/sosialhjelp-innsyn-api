package no.nav.sosialhjelp.innsyn.digisossak.oppgaver

import io.micrometer.core.instrument.MeterRegistry
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.toKotlinLocalDate
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.api.fiks.EttersendtInfoNAV
import no.nav.sosialhjelp.digisos.hendelser.domain.Dokumentasjonkrav
import no.nav.sosialhjelp.digisos.hendelser.domain.NavEnhet
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.Vilkar
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadHendelse
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadSendt
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadsStatusEndret
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.TildeltNavKontor
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.Oppgavestatus
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import no.nav.sosialhjelp.digisos.hendelser.domain.Oppgavestatus as FoldOppgavestatus
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus as FoldSoknadsStatus

internal class OppgaveServiceTest {
    private val innsynFoldService: InnsynFoldService = mockk()
    private val vedleggService: VedleggService = mockk()
    private val fiksService: FiksService = mockk()
    private val meterRegistry: MeterRegistry = mockk(relaxed = true)
    private val service = OppgaveService(innsynFoldService, vedleggService, fiksService, meterRegistry)

    private val mockDigisosSak: DigisosSak = mockk()
    private val mockEttersendtInfoNAV: EttersendtInfoNAV = mockk()

    private val frist = LocalDateTime.now()
    private val frist2 = LocalDateTime.now().plusDays(1)
    private val frist3 = LocalDateTime.now().plusDays(2)

    private val dokumentasjonkravId = "068e5c6516019eec95f19dd4fd78045aa25b634849538440ba49f7050cdbe4ce"

    @BeforeEach
    fun init() {
        clearAllMocks()
        coEvery { fiksService.getSoknad(any()) } returns mockDigisosSak
        every { mockDigisosSak.ettersendtInfoNAV } returns mockEttersendtInfoNAV
    }

    @Test
    fun `Should return vilkar with tittel`() =
        runTest(timeout = 5.seconds) {
            val tittel = "VILKAR1"
            val beskrivelse = "mer vilkarer2"
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    vilkar =
                        listOf(
                            vilkar("vilkar1", tittel, "mer vilkarer1", FoldOppgavestatus.RELEVANT),
                            vilkar("vilkar2", null, beskrivelse, FoldOppgavestatus.RELEVANT),
                            vilkar("vilkar3", "", null, FoldOppgavestatus.RELEVANT),
                        ),
                )

            val responseList = service.getVilkar("123")

            assertThat(responseList).isNotNull
            assertThat(responseList).hasSize(2)
            assertThat(responseList[0].tittel).isEqualTo(tittel)
            assertThat(responseList[1].tittel).isEqualTo(beskrivelse)
            assertThat(responseList[1].beskrivelse).isNull()
            assertThat(responseList[1].vilkarReferanse).isEqualTo("vilkar2")
        }

    @Test
    fun `Should not return Vilkar with status ANNULLERT`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    vilkar =
                        listOf(
                            vilkar("vilkar1", "tittel", null, FoldOppgavestatus.ANNULLERT),
                            vilkar("vilkar2", "tittel", null, FoldOppgavestatus.RELEVANT),
                        ),
                )

            val responseList = service.getVilkar("123")

            assertThat(responseList).hasSize(1)
            assertThat(responseList[0].status).isEqualTo(Oppgavestatus.RELEVANT)
        }

    @Test
    fun `Should not return Dokumentasjonkrav with status ANNULERT or LEVERT_TIDLIGERE`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    dokumentasjonkrav =
                        listOf(
                            dokkrav("dokumentasjonkrav1", "tittel", null, FoldOppgavestatus.ANNULLERT, LocalDate.now()),
                            dokkrav("dokumentasjonkrav1", "tittel", null, FoldOppgavestatus.LEVERT_TIDLIGERE, LocalDate.now()),
                            dokkrav("dokumentasjonkrav2", "tittel", null, FoldOppgavestatus.RELEVANT, LocalDate.now()),
                        ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val responseList = service.getDokumentasjonkrav("123")

            assertThat(responseList).hasSize(1)
            assertThat(responseList[0].dokumentasjonkravElementer).hasSize(1)
            assertThat(responseList[0].dokumentasjonkravElementer[0].status).isEqualTo(Oppgavestatus.RELEVANT)
        }

    @Test
    fun `Should return dokumentasjonkrav with tittel and filter out empty dokumentasjonkrav`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    dokumentasjonkrav =
                        listOf(
                            dokkrav("dokumentasjonkrav1", "tittel", "beskrivelse1", FoldOppgavestatus.RELEVANT, LocalDate.now()),
                            dokkrav("dokumentasjonkrav2", null, "beskrivelse2", FoldOppgavestatus.RELEVANT, LocalDate.now()),
                            dokkrav("dokumentasjonkrav3", "", null, FoldOppgavestatus.RELEVANT, LocalDate.now()),
                            dokkrav("dokumentasjonkrav4", null, " ", FoldOppgavestatus.RELEVANT, LocalDate.now()),
                        ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val responseList = service.getDokumentasjonkrav("123")

            assertThat(responseList).hasSize(1)
            assertThat(responseList[0].dokumentasjonkravElementer).hasSize(2)
            assertThat(responseList[0].dokumentasjonkravElementer[0].tittel).isNotNull
            assertThat(responseList[0].dokumentasjonkravElementer[1].beskrivelse).isNull()
            assertThat(responseList[0].dokumentasjonkravElementer[1].tittel).isNotNull
            assertThat(responseList[0].dokumentasjonkravElementer[1].dokumentasjonkravReferanse).isEqualTo("dokumentasjonkrav2")
        }

    @Test
    fun `Should not include statuses OPPFYLT or IKKE_OPPFYLT for Dokumentasjonkrav`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    dokumentasjonkrav =
                        listOf(
                            dokkrav("dokumentasjonkrav1", "tittel", "beskrivelse1", FoldOppgavestatus.OPPFYLT, LocalDate.now()),
                            dokkrav("dokumentasjonkrav2", null, "beskrivelse2", FoldOppgavestatus.IKKE_OPPFYLT, LocalDate.now()),
                            dokkrav("dokumentasjonkrav4", null, "beskrivelse", FoldOppgavestatus.RELEVANT, LocalDate.now()),
                        ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val responseList = service.getDokumentasjonkrav("123")

            assertThat(responseList).hasSize(1)
            assertThat(responseList[0].dokumentasjonkravElementer).hasSize(1)
            assertThat(responseList[0].dokumentasjonkravElementer[0].status).isEqualTo(Oppgavestatus.RELEVANT)
        }

    @Test
    fun `Should not include statuses OPPFYLT or IKKE_OPPFYLT for Vilkar`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    vilkar =
                        listOf(
                            vilkar("vilkar1", "tittel", null, FoldOppgavestatus.OPPFYLT),
                            vilkar("vilkar2", "tittel", null, FoldOppgavestatus.IKKE_OPPFYLT),
                            vilkar("vilkar3", "tittel", null, FoldOppgavestatus.RELEVANT),
                        ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val responseList = service.getVilkar("123")

            assertThat(responseList).hasSize(1)
            assertThat(responseList[0].status).isEqualTo(Oppgavestatus.RELEVANT)
        }

    @Test
    fun `Should sort Dokumentasjonkrav by date and group by date`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    dokumentasjonkrav =
                        listOf(
                            dokkrav("dokumentasjonkrav1", "tittel", "", FoldOppgavestatus.RELEVANT, frist2.toLocalDate()),
                            dokkrav("dokumentasjonkrav2", "tittel", "", FoldOppgavestatus.RELEVANT, frist2.toLocalDate()),
                            dokkrav("dokumentasjonkrav3", "tittel", "", FoldOppgavestatus.RELEVANT, frist.toLocalDate()),
                            dokkrav("dokumentasjonkrav4", "tittel", "", FoldOppgavestatus.RELEVANT, frist3.toLocalDate()),
                        ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val responseList = service.getDokumentasjonkrav("123")

            assertThat(responseList).hasSize(3)
            assertThat(responseList[0].dokumentasjonkravElementer).hasSize(1)
            assertThat(responseList[1].dokumentasjonkravElementer).hasSize(2)
            assertThat(responseList[2].dokumentasjonkravElementer).hasSize(1)
            assertThat(responseList[0].frist).isEqualTo(frist.toLocalDate())
            assertThat(responseList[1].frist).isEqualTo(frist2.toLocalDate())
            assertThat(responseList[2].frist).isEqualTo(frist3.toLocalDate())
            assertThat(responseList[0].frist).isBefore(responseList[1].frist)
        }

    @Test
    fun `Should group Dokumentasjonkrav without frist together`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    dokumentasjonkrav =
                        listOf(
                            dokkrav("dokumentasjonkrav1", "tittel", "", FoldOppgavestatus.RELEVANT, frist.toLocalDate()),
                            dokkrav("dokumentasjonkrav3", "tittel", "", FoldOppgavestatus.RELEVANT, null),
                            dokkrav("dokumentasjonkrav2", "tittel", "", FoldOppgavestatus.RELEVANT, frist2.toLocalDate()),
                            dokkrav("dokumentasjonkrav4", "tittel", "", FoldOppgavestatus.RELEVANT, null),
                        ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val responseList = service.getDokumentasjonkrav("123")

            assertThat(responseList).hasSize(3)
            assertThat(responseList[2].dokumentasjonkravElementer).hasSize(2)
            assertThat(responseList[2].frist).isNull()
        }

    @Test
    fun `should return true if soknad har mottat-status og ikke har hatt SENDT-status`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    status = FoldSoknadsStatus.MOTTATT,
                    hendelser = listOf(SoknadsStatusEndret(nowInstant(), FoldSoknadsStatus.UNDER_BEHANDLING, null)),
                )

            val sakHarStatusMottattOgIkkeHattSendt = service.sakHarStatusMottattOgIkkeHattSendt("123")
            assertThat(sakHarStatusMottattOgIkkeHattSendt).isTrue
        }

    @Test
    fun `should return false if soknad har mottat-status og har hatt SENDT-status`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    status = FoldSoknadsStatus.MOTTATT,
                    hendelser =
                        listOf(
                            TildeltNavKontor(nowInstant(), null, "1234", true),
                            SoknadSendt(nowInstant(), NavEnhet("1234", "Nav Test"), null),
                        ),
                )

            val sakHarStatusMottattOgIkkeHattSendt = service.sakHarStatusMottattOgIkkeHattSendt("123")
            assertThat(sakHarStatusMottattOgIkkeHattSendt).isFalse
        }

    private fun nowInstant(): Instant =
        Instant.fromEpochMilliseconds(LocalDateTime.now().atZone(ZoneId.of("Europe/Oslo")).toInstant().toEpochMilli())

    private fun vilkar(
        referanse: String,
        tittel: String?,
        beskrivelse: String?,
        status: FoldOppgavestatus,
    ) = Vilkar(
        referanse = referanse,
        saksReferanse = null,
        tittel = tittel,
        beskrivelse = beskrivelse,
        status = status,
        utbetalingsReferanser = emptyList(),
        datoLagtTil = nowInstant(),
        datoSistEndret = nowInstant(),
    )

    private fun dokkrav(
        referanse: String,
        tittel: String?,
        beskrivelse: String?,
        status: FoldOppgavestatus,
        frist: LocalDate?,
    ) = Dokumentasjonkrav(
        referanse = referanse,
        saksReferanse = null,
        tittel = tittel,
        beskrivelse = beskrivelse,
        status = status,
        frist = frist?.toKotlinLocalDate(),
        gruppeId = dokumentasjonkravId,
        utbetalingsReferanser = emptyList(),
        datoLagtTil = nowInstant(),
    )

    private fun foldResult(
        status: FoldSoknadsStatus = FoldSoknadsStatus.UNDER_BEHANDLING,
        vilkar: List<Vilkar> = emptyList(),
        dokumentasjonkrav: List<Dokumentasjonkrav> = emptyList(),
        hendelser: List<SoknadHendelse> = emptyList(),
    ) = FoldResult(
        soknad =
            Soknad(
                fiksDigisosId = "123",
                navEksternRefId = null,
                kommunenummer = "0301",
                fagsystem = null,
                erPapirsoknad = false,
                tidspunktSendt = null,
                sistEndret = Instant.fromEpochMilliseconds(0),
                status = status,
                mottaker = null,
                navKontorHistorikk = emptyList(),
                saker = emptyList(),
                vedtakUtenSak = emptyList(),
                utbetalingerUtenSak = emptyList(),
                vilkarUtenSak = vilkar,
                dokumentasjonkravUtenSak = dokumentasjonkrav,
                dokumentasjonEtterspurt = emptyList(),
                forvaltningsbrev = emptyList(),
                forelopigSvar = null,
                originalSoknad = null,
            ),
        hendelser = hendelser,
    )
}
