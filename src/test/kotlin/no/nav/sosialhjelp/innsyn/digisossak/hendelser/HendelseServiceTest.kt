package no.nav.sosialhjelp.innsyn.digisossak.hendelser

import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.api.fiks.DokumentInfo
import no.nav.sosialhjelp.digisos.hendelser.domain.DokumentRef
import no.nav.sosialhjelp.digisos.hendelser.domain.NavEnhet
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadHendelse
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadSendt
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.SoknadsStatusEndret
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.UtbetalingEndret
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.HendelseTekstType
import no.nav.sosialhjelp.innsyn.domain.UtbetalingsStatus
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.klage.KlageService
import no.nav.sosialhjelp.innsyn.navenhet.NorgClient
import no.nav.sosialhjelp.innsyn.vedlegg.InternalVedlegg
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus as FoldSoknadsStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.UtbetalingsStatus as FoldUtbetalingsStatus

internal class HendelseServiceTest {
    private val innsynFoldService: InnsynFoldService = mockk()
    private val vedleggService: VedleggService = mockk()
    private val fiksService: FiksService = mockk()
    private val klageService: KlageService = mockk()
    private val norgClient: NorgClient = mockk()
    private val clientProperties =
        ClientProperties().apply {
            fiksDokumentlagerEndpointUrl = "https://dokumentlager.test"
            fiksSvarUtEndpointUrl = "https://svarut.test"
        }
    private val service =
        HendelseService(innsynFoldService, vedleggService, fiksService, klageService, norgClient, clientProperties)

    private val mockDigisosSak: DigisosSak = mockk()
    private val fiksDigisosId = UUID.randomUUID()

    companion object {
        private val tidspunkt_sendt = LocalDateTime.now().minusDays(1).truncatedTo(ChronoUnit.MILLIS)
        private val tidspunkt_mottatt = LocalDateTime.now().minusHours(10).truncatedTo(ChronoUnit.MILLIS)
        private val tidspunkt3 = LocalDateTime.now().minusHours(9).truncatedTo(ChronoUnit.MILLIS)
        private val tidspunkt4 = LocalDateTime.now().minusHours(8).truncatedTo(ChronoUnit.MILLIS)
        private val tidspunkt5 = LocalDateTime.now().minusHours(7).truncatedTo(ChronoUnit.MILLIS)

        private val DOC_ID = Uuid.parse("11111111-1111-1111-1111-111111111111")

        private const val DOKUMENTTYPE_1 = "strømregning"
        private const val DOKUMENTTYPE_2 = "tannlegeregning"

        private val DOK_1 = DokumentInfo("tittel 4", "id1", 11)
        private val DOK_2 = DokumentInfo("tittel 5", "id2", 22)
        private val DOK_3 = DokumentInfo("tittel 6", "id3", 33)
    }

    @BeforeEach
    fun init() {
        clearAllMocks()

        coEvery { fiksService.getSoknad(any()) } returns mockDigisosSak
        coEvery { klageService.hentKlager(fiksDigisosId) } returns emptyList()
        coEvery { innsynFoldService.mottakerNavn(any()) } returns null
        every { mockDigisosSak.ettersendtInfoNAV } returns mockk()
        every { mockDigisosSak.originalSoknadNAV?.timestampSendt } returns tidspunkt_sendt.toInstant(ZoneOffset.UTC).toEpochMilli()
        every { mockDigisosSak.kommunenummer } returns "123"
    }

    @Test
    fun `Skal returnere respons med 1 hendelse`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        SoknadSendt(
                            tidspunkt_sendt.toKotlinInstant(),
                            NavEnhet("1234", "Nav Test"),
                            DokumentRef.Dokumentlager(DOC_ID),
                        ),
                    ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(1)
            assertThat(hendelser[0].hendelseType).isEqualTo(HendelseTekstType.SOKNAD_SEND_TIL_KONTOR)
            assertThat(hendelser[0].tidspunkt).isEqualTo(tidspunkt_sendt)
            assertThat(hendelser[0].url?.link).contains(DOC_ID.toString())
        }

    @Test
    fun `Skal returnere historikk selv om henting av klager feiler`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        SoknadsStatusEndret(tidspunkt_mottatt.toKotlinInstant(), FoldSoknadsStatus.MOTTATT, "Nav Test"),
                        SoknadSendt(tidspunkt_sendt.toKotlinInstant(), NavEnhet("1234", "Nav Test"), null),
                    ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()
            coEvery { klageService.hentKlager(fiksDigisosId) } throws IllegalStateException("Feil ved henting av klager")

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser.map { it.hendelseType })
                .containsExactly(HendelseTekstType.SOKNAD_SEND_TIL_KONTOR, HendelseTekstType.SOKNAD_MOTTATT_MED_KOMMUNENAVN)
            coVerify(exactly = 1) { klageService.hentKlager(fiksDigisosId) }
        }

    @Test
    fun `Skal returnere respons med flere hendelser`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        SoknadSendt(tidspunkt_sendt.toKotlinInstant(), NavEnhet("1234", "Nav Test"), DokumentRef.Dokumentlager(DOC_ID)),
                        SoknadsStatusEndret(tidspunkt_mottatt.toKotlinInstant(), FoldSoknadsStatus.MOTTATT, "Nav Test"),
                        SoknadsStatusEndret(tidspunkt3.toKotlinInstant(), FoldSoknadsStatus.UNDER_BEHANDLING, null),
                    ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(3)
        }

    @Test
    fun `Hendelse for opplastet vedlegg`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns foldResult(emptyList())
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns
                listOf(
                    InternalVedlegg(DOKUMENTTYPE_1, null, null, null, mutableListOf(DOK_1), tidspunkt4, null),
                    InternalVedlegg(DOKUMENTTYPE_2, null, null, null, mutableListOf(DOK_2, DOK_3), tidspunkt5, null),
                )

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(2)
            assertThat(hendelser[0].hendelseType).isEqualTo(HendelseTekstType.ANTALL_SENDTE_VEDLEGG)
            assertThat(hendelser[0].tidspunkt).isEqualTo(tidspunkt4)
            assertThat(hendelser[0].tekstArgument).isEqualTo("1")
            assertThat(hendelser[1].hendelseType).isEqualTo(HendelseTekstType.ANTALL_SENDTE_VEDLEGG)
            assertThat(hendelser[1].tidspunkt).isEqualTo(tidspunkt5)
        }

    @Test
    fun `Hendelse for opplastet vedlegg - tom fil-liste skal ikke resultere i hendelse`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns foldResult(emptyList())
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns
                listOf(
                    InternalVedlegg(DOKUMENTTYPE_2, null, null, null, mutableListOf(), tidspunkt5, null),
                )

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(0)
        }

    @Test
    fun `Hendelse for opplastet vedlegg - samme dokument tilknyttet to saker`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns foldResult(emptyList())
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns
                listOf(
                    InternalVedlegg(DOKUMENTTYPE_1, null, null, null, mutableListOf(DOK_1, DOK_2), tidspunkt4, null),
                    InternalVedlegg(DOKUMENTTYPE_2, null, null, null, mutableListOf(DOK_2, DOK_3), tidspunkt5, null),
                )

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(2)
            assertThat(hendelser[0].hendelseType).isEqualTo(HendelseTekstType.ANTALL_SENDTE_VEDLEGG)
            assertThat(hendelser[0].tidspunkt).isEqualTo(tidspunkt4)
            assertThat(hendelser[0].tekstArgument).isEqualTo("2")
            assertThat(hendelser[1].hendelseType).isEqualTo(HendelseTekstType.ANTALL_SENDTE_VEDLEGG)
            assertThat(hendelser[1].tidspunkt).isEqualTo(tidspunkt5)
            assertThat(hendelser[1].tekstArgument).isEqualTo("2")
        }

    @Test
    fun `Hendelse for opplastet vedlegg - grupperer opplastinger som har samme tidspunkt`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns foldResult(emptyList())
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns
                listOf(
                    InternalVedlegg(DOKUMENTTYPE_1, null, null, null, mutableListOf(DOK_1), tidspunkt4, null),
                    InternalVedlegg(DOKUMENTTYPE_2, null, null, null, mutableListOf(DOK_2), tidspunkt4, null),
                )

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(1)
            assertThat(hendelser[0].hendelseType).isEqualTo(HendelseTekstType.ANTALL_SENDTE_VEDLEGG)
            assertThat(hendelser[0].tidspunkt).isEqualTo(tidspunkt4)
            assertThat(hendelser[0].tekstArgument).isEqualTo("2")
        }

    @Test
    fun `Hendelse for opplastet vedlegg - grupperer ikke ved millisekund-avvik`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns foldResult(emptyList())
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns
                mutableListOf(
                    InternalVedlegg(DOKUMENTTYPE_1, null, null, null, mutableListOf(DOK_1), tidspunkt4, null),
                    InternalVedlegg(DOKUMENTTYPE_2, null, null, null, mutableListOf(DOK_2), tidspunkt4.plus(1, ChronoUnit.MILLIS), null),
                )

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(2)
        }

    @Test
    internal fun `hendelser for utbetalinger - grupper utbetalinger`() =
        runTest(timeout = 5.seconds) {
            val time = LocalDateTime.of(2020, 3, 1, 12, 30, 0)
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        utbetalingshendelse(time, FoldUtbetalingsStatus.UTBETALT),
                        utbetalingshendelse(time.plusMinutes(4).plusSeconds(59), FoldUtbetalingsStatus.UTBETALT),
                        utbetalingshendelse(time.plusMinutes(5), FoldUtbetalingsStatus.UTBETALT),
                    ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(2)
            assertThat(hendelser[0].tidspunkt).isEqualTo(time)
            assertThat(hendelser[1].tidspunkt).isEqualTo(time.plusMinutes(5))
        }

    @Test
    internal fun `hendelser for utbetalinger - ulike statuser i samme 5-minuttersvindu grupperes ikke`() =
        runTest(timeout = 5.seconds) {
            val time = LocalDateTime.of(2020, 3, 1, 12, 30, 0)
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        utbetalingshendelse(time, FoldUtbetalingsStatus.PLANLAGT_UTBETALING),
                        utbetalingshendelse(time.plusMinutes(1), FoldUtbetalingsStatus.STOPPET),
                    ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser.map { it.utbetalingsStatus })
                .containsExactly(UtbetalingsStatus.PLANLAGT_UTBETALING, UtbetalingsStatus.STOPPET)
        }

    @Test
    internal fun `hendelser for utbetalinger - alle statusendringer beholdes, inkludert ANNULLERT`() =
        runTest(timeout = 5.seconds) {
            val time = LocalDateTime.of(2020, 3, 1, 12, 30, 0)
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        utbetalingshendelse(time, FoldUtbetalingsStatus.PLANLAGT_UTBETALING),
                        utbetalingshendelse(time.plusMinutes(10), FoldUtbetalingsStatus.UTBETALT),
                        utbetalingshendelse(time.plusMinutes(20), FoldUtbetalingsStatus.STOPPET),
                        utbetalingshendelse(time.plusMinutes(30), FoldUtbetalingsStatus.ANNULLERT),
                    ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser).hasSize(4)
            assertThat(hendelser.map { it.tidspunkt })
                .containsExactly(time, time.plusMinutes(10), time.plusMinutes(20), time.plusMinutes(30))
            assertThat(hendelser.map { it.utbetalingsStatus }).containsExactly(
                UtbetalingsStatus.PLANLAGT_UTBETALING,
                UtbetalingsStatus.UTBETALT,
                UtbetalingsStatus.STOPPET,
                UtbetalingsStatus.ANNULLERT,
            )
        }

    @Test
    internal fun `hendelser for utbetalinger - tilbake til tidligere status i samme 5-minuttersvindu beholdes`() =
        runTest(timeout = 5.seconds) {
            val time = LocalDateTime.of(2020, 3, 1, 12, 30, 0)
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        utbetalingshendelse(time, FoldUtbetalingsStatus.PLANLAGT_UTBETALING),
                        utbetalingshendelse(time.plusMinutes(1), FoldUtbetalingsStatus.STOPPET),
                        utbetalingshendelse(time.plusMinutes(2), FoldUtbetalingsStatus.PLANLAGT_UTBETALING),
                    ),
                )
            coEvery { vedleggService.hentEttersendteVedlegg(any(), any<Soknad>()) } returns emptyList()

            val hendelser = service.hentHendelser(fiksDigisosId.toString()).hendelser

            assertThat(hendelser.map { it.utbetalingsStatus }).containsExactly(
                UtbetalingsStatus.PLANLAGT_UTBETALING,
                UtbetalingsStatus.STOPPET,
                UtbetalingsStatus.PLANLAGT_UTBETALING,
            )
            assertThat(hendelser.last().tidspunkt).isEqualTo(time.plusMinutes(2))
        }

    private fun LocalDateTime.toKotlinInstant(): Instant =
        Instant.fromEpochMilliseconds(atZone(ZoneId.of("Europe/Oslo")).toInstant().toEpochMilli())

    private fun utbetalingshendelse(
        tidspunkt: LocalDateTime,
        status: FoldUtbetalingsStatus,
    ) = UtbetalingEndret(tidspunkt.toKotlinInstant(), "ref", status)

    private fun foldResult(hendelser: List<SoknadHendelse>) =
        FoldResult(
            soknad =
                Soknad(
                    fiksDigisosId = fiksDigisosId.toString(),
                    navEksternRefId = null,
                    kommunenummer = "123",
                    fagsystem = null,
                    erPapirsoknad = false,
                    tidspunktSendt = null,
                    sistEndret = Instant.fromEpochMilliseconds(0),
                    status = FoldSoknadsStatus.UNDER_BEHANDLING,
                    mottaker = null,
                    navKontorHistorikk = emptyList(),
                    saker = emptyList(),
                    vedtakUtenSak = emptyList(),
                    utbetalingerUtenSak = emptyList(),
                    vilkarUtenSak = emptyList(),
                    dokumentasjonkravUtenSak = emptyList(),
                    dokumentasjonEtterspurt = emptyList(),
                    forvaltningsbrev = emptyList(),
                    forelopigSvar = null,
                    originalSoknad = null,
                ),
            hendelser = hendelser,
        )
}
