package no.nav.sosialhjelp.innsyn.digisossak.saksstatus

import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.toKotlinLocalDate
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.digisos.hendelser.domain.DokumentRef
import no.nav.sosialhjelp.digisos.hendelser.domain.Sak
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.SaksStatus
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus as FoldSaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.UtfallVedtak as FoldUtfallVedtak
import no.nav.sosialhjelp.digisos.hendelser.domain.Vedtak as FoldVedtak

internal class SaksStatusServiceTest {
    private val innsynFoldService: InnsynFoldService = mockk()
    private val fiksService: FiksService = mockk()
    private val clientProperties =
        ClientProperties().apply {
            fiksDokumentlagerEndpointUrl = "https://dokumentlager.test"
            fiksSvarUtEndpointUrl = "https://svarut.test"
        }

    private val service = SaksStatusService(innsynFoldService, fiksService, clientProperties)

    private val tittel = "tittel"
    private val referanse = "referanse"
    private val vedtakUuid = Uuid.parse("11111111-1111-1111-1111-111111111111")
    private val expectedVedtaksfilUrl =
        "https://dokumentlager.test/dokumentlager/nedlasting/niva4/$vedtakUuid?inline=true"

    private val mockDigisosSak: DigisosSak = mockk()

    @BeforeEach
    fun init() {
        clearMocks(innsynFoldService, fiksService)

        coEvery { fiksService.getSoknad(any()) } returns mockDigisosSak
    }

    @Test
    fun `vedtak viser om vedtaksreferanse finnes`() =
        runTest {
            val vedtak =
                listOf("ref", null, "  ").mapIndexed { index, ref ->
                    FoldVedtak(
                        dokument = DokumentRef.Dokumentlager(Uuid.parse("00000000-0000-0000-0000-00000000000$index")),
                        utfall = null,
                        dato = LocalDate.now().toKotlinLocalDate(),
                        vedtaksreferanse = ref,
                    )
                }
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(listOf(sak("sak", FoldSaksStatus.FERDIGBEHANDLET, tittel, vedtak)))

            assertThat(service.hentSaksStatuser("123").single().vedtak.map { it.kanKlage })
                .containsExactly(true, false, false)
        }

    @Test
    fun `Skal returnere emptyList når model_saker er tom`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns foldResult(emptyList())

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isEmpty()
        }

    @Test
    fun `Skal returnere response med status = UNDER_BEHANDLING`() =
        runTest(timeout = 5.seconds) {
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(listOf(sak(referanse, FoldSaksStatus.UNDER_BEHANDLING, tittel)))

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isNotNull
            assertThat(response).hasSize(1)
            assertThat(response[0].status).isEqualTo(SaksStatus.UNDER_BEHANDLING)
            assertThat(response[0].tittel).isEqualTo(tittel)
            assertThat(response[0].vedtaksfilUrlList).isNull()
            assertThat(response[0].vedtak).isEmpty()
        }

    @Test
    fun `Skal returnere response med status = FERDIGBEHANDLET ved vedtakFattet uavhengig av utfallet til vedtakFattet`() =
        runTest(timeout = 5.seconds) {
            val vedtak =
                FoldVedtak(
                    dokument = DokumentRef.Dokumentlager(vedtakUuid),
                    utfall = FoldUtfallVedtak.INNVILGET,
                    dato = LocalDate.now().toKotlinLocalDate(),
                    vedtaksreferanse = null,
                )
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(listOf(sak(referanse, FoldSaksStatus.UNDER_BEHANDLING, tittel, listOf(vedtak))))

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isNotNull
            assertThat(response).hasSize(1)
            assertThat(response[0].status).isEqualTo(SaksStatus.FERDIGBEHANDLET)
            assertThat(response[0].tittel).isEqualTo(tittel)
            assertThat(response[0].vedtaksfilUrlList).hasSize(1)
            assertThat(response[0].vedtaksfilUrlList?.get(0)?.url).isEqualTo(expectedVedtaksfilUrl)
            assertThat(response[0].vedtak).hasSize(1)
            assertThat(response[0].vedtak.first().vedtaksFilUrl).isEqualTo(expectedVedtaksfilUrl)
        }

    @Test
    fun `Skal returnere response med status = FERDIGBEHANDLET og vedtaksfilUrl og DEFAULT_TITTEL`() =
        runTest(timeout = 5.seconds) {
            val vedtak =
                FoldVedtak(
                    dokument = DokumentRef.Dokumentlager(vedtakUuid),
                    utfall = FoldUtfallVedtak.INNVILGET,
                    dato = LocalDate.now().toKotlinLocalDate(),
                    vedtaksreferanse = null,
                )
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(listOf(sak(referanse, FoldSaksStatus.UNDER_BEHANDLING, null, listOf(vedtak))))

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isNotNull
            assertThat(response).hasSize(1)
            assertThat(response[0].status).isEqualTo(SaksStatus.FERDIGBEHANDLET)
            assertThat(response[0].tittel).isEqualTo(DEFAULT_SAK_TITTEL)
            assertThat(response[0].vedtaksfilUrlList).hasSize(1)
            assertThat(response[0].vedtaksfilUrlList?.get(0)?.url).isEqualTo(expectedVedtaksfilUrl)
            assertThat(response[0].vedtak).hasSize(1)
            assertThat(response[0].vedtak.first().vedtaksFilUrl).isEqualTo(expectedVedtaksfilUrl)
        }

    @Test
    fun `Skal returnere response med 2 elementer ved 2 Saker`() =
        runTest(timeout = 5.seconds) {
            val vedtak =
                FoldVedtak(
                    dokument = DokumentRef.Dokumentlager(vedtakUuid),
                    utfall = FoldUtfallVedtak.INNVILGET,
                    dato = LocalDate.now().toKotlinLocalDate(),
                    vedtaksreferanse = null,
                )
            coEvery { innsynFoldService.fold(any()) } returns
                foldResult(
                    listOf(
                        sak(referanse, FoldSaksStatus.UNDER_BEHANDLING, tittel, listOf(vedtak, vedtak)),
                        sak(referanse, FoldSaksStatus.IKKE_INNSYN, DEFAULT_SAK_TITTEL),
                    ),
                )

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isNotNull
            assertThat(response).hasSize(2)
            assertThat(response[0].tittel).isEqualTo(tittel)
            assertThat(response[1].tittel).isEqualTo(DEFAULT_SAK_TITTEL)
            assertThat(response[0].vedtaksfilUrlList).hasSize(2)
            assertThat(response[1].vedtaksfilUrlList).isNull()
            assertThat(response[0].vedtak).hasSize(2)
            assertThat(response[1].vedtak).isEmpty()
        }

    @Test
    fun `teste at getSkalViseVedtakInfoPanel gir riktig svar`() =
        runTest(timeout = 5.seconds) {
            val dato = LocalDate.of(2024, 1, 15).toKotlinLocalDate()
            val vedtak1 = FoldVedtak(DokumentRef.Dokumentlager(vedtakUuid), FoldUtfallVedtak.INNVILGET, dato)
            val vedtak2 = FoldVedtak(DokumentRef.Dokumentlager(vedtakUuid), FoldUtfallVedtak.DELVIS_INNVILGET, dato)
            val vedtak3 = FoldVedtak(DokumentRef.Dokumentlager(vedtakUuid), FoldUtfallVedtak.AVVIST, dato)
            val vedtak4 = FoldVedtak(DokumentRef.Dokumentlager(vedtakUuid), FoldUtfallVedtak.AVSLATT, dato)
            val vedtak5 = FoldVedtak(DokumentRef.Dokumentlager(vedtakUuid), null, dato)

            val sakSomSkalGiTrue = sak("ref1", FoldSaksStatus.FERDIGBEHANDLET, "Tittel på sak", listOf(vedtak1, vedtak2))
            val sakSomSkalGiFalse =
                sak("ref1", FoldSaksStatus.FERDIGBEHANDLET, "Tittel på sak", listOf(vedtak1, vedtak2, vedtak3, vedtak4, vedtak5))

            val digisosSak1 = DigisosSak("id1", "", "", "", 1L, null, null, null, null)
            coEvery { fiksService.getSoknad("id1") } returns digisosSak1
            val digisosSak2 = DigisosSak("id2", "", "", "", 1L, null, null, null, null)
            coEvery { fiksService.getSoknad("id2") } returns digisosSak2

            coEvery { innsynFoldService.fold(digisosSak1) } returns foldResult(listOf(sakSomSkalGiTrue), "id1")
            coEvery { innsynFoldService.fold(digisosSak2) } returns foldResult(listOf(sakSomSkalGiFalse), "id2")

            assertThat(service.hentSaksStatuser("id1").first().skalViseVedtakInfoPanel).isEqualTo(true)
            assertThat(service.hentSaksStatuser("id2").first().skalViseVedtakInfoPanel).isEqualTo(false)
        }

    private fun sak(
        referanse: String,
        status: FoldSaksStatus?,
        tittel: String?,
        vedtak: List<FoldVedtak> = emptyList(),
    ) = Sak(
        referanse = referanse,
        saksStatus = status,
        tittel = tittel,
        vedtak = vedtak,
        utbetalinger = emptyList(),
        dokumentasjonkrav = emptyList(),
        vilkar = emptyList(),
    )

    private fun foldResult(
        saker: List<Sak>,
        fiksDigisosId: String = "123",
    ) = FoldResult(
        soknad =
            Soknad(
                fiksDigisosId = fiksDigisosId,
                navEksternRefId = null,
                kommunenummer = "0301",
                fagsystem = null,
                erPapirsoknad = false,
                tidspunktSendt = null,
                sistEndret = Instant.fromEpochMilliseconds(0),
                status = SoknadsStatus.UNDER_BEHANDLING,
                mottaker = null,
                navKontorHistorikk = emptyList(),
                saker = saker,
                vedtakUtenSak = emptyList(),
                utbetalingerUtenSak = emptyList(),
                vilkarUtenSak = emptyList(),
                dokumentasjonkravUtenSak = emptyList(),
                dokumentasjonEtterspurt = emptyList(),
                forvaltningsbrev = emptyList(),
                forelopigSvar = null,
                originalSoknad = null,
            ),
        hendelser = emptyList(),
    )
}
