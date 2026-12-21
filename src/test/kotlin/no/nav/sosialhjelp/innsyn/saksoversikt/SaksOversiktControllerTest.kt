package no.nav.sosialhjelp.innsyn.saksoversikt

import io.mockk.Called
import io.mockk.Runs
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.api.fiks.exceptions.FiksException
import no.nav.sosialhjelp.digisos.hendelser.domain.Sak
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadsStatusEndret
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.DokumentasjonkravElement
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.DokumentasjonkravResponse
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.OppgaveResponseBeta
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.OppgaveService
import no.nav.sosialhjelp.innsyn.digisossak.oppgaver.VilkarResponse
import no.nav.sosialhjelp.innsyn.domain.SoknadsStatus.UNDER_BEHANDLING
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.tilgang.TilgangskontrollService
import no.nav.sosialhjelp.innsyn.utils.runTestWithToken
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.time.Instant
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus as FoldSaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus as FoldSoknadsStatus

internal class SaksOversiktControllerTest {
    private val saksOversiktService: SaksOversiktService = mockk()
    private val fiksService: FiksService = mockk()
    private val innsynFoldService: InnsynFoldService = mockk()
    private val oppgaveService: OppgaveService = mockk()
    private val tilgangskontroll: TilgangskontrollService = mockk()
    private val clientProperties =
        ClientProperties().apply {
            fiksDokumentlagerEndpointUrl = "https://dokumentlager.test"
            fiksSvarUtEndpointUrl = "https://svarut.test"
        }

    private val controller =
        SaksOversiktController(
            saksOversiktService,
            fiksService,
            innsynFoldService,
            oppgaveService,
            tilgangskontroll,
            clientProperties,
        )

    private val digisosSak1: DigisosSak = mockk()
    private val digisosSak2: DigisosSak = mockk()

    private val oppgaveResponseBetaMock: OppgaveResponseBeta = mockk()
    private val vilkarResponseMock: VilkarResponse = mockk()
    private val dokumentasjonkravResponseMock: DokumentasjonkravResponse = mockk()
    private val dokumentasjonkravElement1: DokumentasjonkravElement = mockk()

    @BeforeEach
    internal fun setUp() {
        clearAllMocks()

        coEvery { tilgangskontroll.sjekkTilgang() } just Runs

        every { digisosSak1.fiksDigisosId } returns "123"
        every { digisosSak1.sistEndret } returns 0L
        every { digisosSak1.digisosSoker } returns null
        every { digisosSak1.originalSoknadNAV } returns
            mockk {
                every { this@mockk.timestampSendt } returns 0L
            }

        every { digisosSak2.fiksDigisosId } returns "456"
        every { digisosSak2.sistEndret } returns 1000L
        every { digisosSak2.digisosSoker } returns
            mockk {
                every { this@mockk.timestampSistOppdatert } returns 10L
            }
        every { digisosSak2.originalSoknadNAV } returns
            mockk {
                every { this@mockk.timestampSendt } returns 0L
            }

        every { oppgaveResponseBetaMock.innsendelsesfrist } returns LocalDate.now()
        every { oppgaveResponseBetaMock.erFraInnsyn } returns true
        every { oppgaveResponseBetaMock.erLastetOpp } returns false
        every { dokumentasjonkravResponseMock.dokumentasjonkravElementer } returns listOf(dokumentasjonkravElement1)
        every { dokumentasjonkravResponseMock.frist } returns LocalDate.now()

        coEvery { oppgaveService.hentOppgaverBeta("123") } returns listOf(oppgaveResponseBetaMock, oppgaveResponseBetaMock)
        coEvery { oppgaveService.hentOppgaverBeta("456") } returns listOf(oppgaveResponseBetaMock)
        coEvery { oppgaveService.getVilkar("123") } returns listOf(vilkarResponseMock, vilkarResponseMock)
        coEvery { oppgaveService.getVilkar("456") } returns listOf(vilkarResponseMock)
        coEvery {
            oppgaveService.getDokumentasjonkrav("123")
        } returns listOf(dokumentasjonkravResponseMock, dokumentasjonkravResponseMock)
        coEvery { oppgaveService.getDokumentasjonkrav("456") } returns listOf(dokumentasjonkravResponseMock)
    }

    @AfterEach
    internal fun tearDown() {
    }

    @Test
    internal fun `skal returnere 503 ved FiksException`() =
        runTestWithToken {
            coEvery { saksOversiktService.hentAlleSaker() } throws FiksException("message", null)

            val response = controller.hentAlleSaker()

            assertThat(response.statusCode).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        }

    @Test
    fun `skal mappe fra DigisosSak til SakResponse for detaljer`() =
        runTestWithToken {
            coEvery { fiksService.getSoknad("123") } returns digisosSak1
            coEvery { fiksService.getSoknad("456") } returns digisosSak2

            val date = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS)
            val date2 = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS)

            val sak1 = Sak("r1", FoldSaksStatus.UNDER_BEHANDLING, "Livsopphold", emptyList(), emptyList(), emptyList(), emptyList())
            val sak2 = Sak("r2", FoldSaksStatus.UNDER_BEHANDLING, "Strøm", emptyList(), emptyList(), emptyList(), emptyList())

            coEvery { innsynFoldService.foldSaksoversikt(digisosSak1) } returns
                FoldResult(
                    soknad =
                        soknad(
                            fiksDigisosId = "123",
                            status = FoldSoknadsStatus.MOTTATT,
                            saker = emptyList(),
                            harOppgaver = true,
                        ),
                    hendelser = listOf(SoknadsStatusEndret(date.toKotlinInstant(), FoldSoknadsStatus.MOTTATT, "Nav Test")),
                )
            coEvery { innsynFoldService.foldSaksoversikt(digisosSak2) } returns
                FoldResult(
                    soknad =
                        soknad(
                            fiksDigisosId = "456",
                            status = FoldSoknadsStatus.UNDER_BEHANDLING,
                            saker = listOf(sak1, sak2),
                            harOppgaver = true,
                        ),
                    hendelser = listOf(SoknadsStatusEndret(date2.toKotlinInstant(), FoldSoknadsStatus.MOTTATT, "Nav Test")),
                )

            val res1 = controller.getSaksDetaljer("123")

            assertThat(res1).isNotNull
            assertThat(res1.soknadTittel).isEqualTo("")
            assertThat(res1.antallNyeOppgaver).isEqualTo(6)
            assertThat(res1.mottattTidspunkt).isEqualTo(date)

            val res2 = controller.getSaksDetaljer("456")

            assertThat(res2).isNotNull
            assertThat(res2.soknadTittel).contains("Livsopphold", "Strøm")
            assertThat(res2.status).isEqualTo(UNDER_BEHANDLING)
            assertThat(res2.antallNyeOppgaver).isEqualTo(3)
            assertThat(res2.mottattTidspunkt).isEqualTo(date2)
        }

    @Test
    fun `hvis model ikke har noen oppgaver, skal ikke oppgaveService kalles`() =
        runTestWithToken {
            coEvery { fiksService.getSoknad("123") } returns digisosSak1
            coEvery { innsynFoldService.foldSaksoversikt(digisosSak1) } returns
                FoldResult(
                    soknad = soknad("123", FoldSoknadsStatus.MOTTATT, emptyList(), harOppgaver = false),
                    hendelser = emptyList(),
                )

            val sak = controller.getSaksDetaljer(digisosSak1.fiksDigisosId)

            assertThat(sak).isNotNull
            verify { oppgaveService wasNot Called }
            assertThat(sak.antallNyeOppgaver).isEqualTo(0)
        }

    private fun LocalDateTime.toKotlinInstant(): Instant =
        Instant.fromEpochMilliseconds(atZone(ZoneId.of("Europe/Oslo")).toInstant().toEpochMilli())

    private fun soknad(
        fiksDigisosId: String,
        status: FoldSoknadsStatus,
        saker: List<Sak>,
        harOppgaver: Boolean,
    ) = Soknad(
        fiksDigisosId = fiksDigisosId,
        navEksternRefId = null,
        kommunenummer = "0301",
        fagsystem = null,
        erPapirsoknad = false,
        tidspunktSendt = null,
        sistEndret = Instant.fromEpochMilliseconds(0),
        status = status,
        mottaker = null,
        navKontorHistorikk = emptyList(),
        saker = saker,
        vedtakUtenSak = emptyList(),
        utbetalingerUtenSak = emptyList(),
        vilkarUtenSak = if (harOppgaver) listOf(mockk()) else emptyList(),
        dokumentasjonkravUtenSak = if (harOppgaver) listOf(mockk()) else emptyList(),
        dokumentasjonEtterspurt = if (harOppgaver) listOf(mockk()) else emptyList(),
        forvaltningsbrev = emptyList(),
        forelopigSvar = null,
        originalSoknad = null,
    )
}
