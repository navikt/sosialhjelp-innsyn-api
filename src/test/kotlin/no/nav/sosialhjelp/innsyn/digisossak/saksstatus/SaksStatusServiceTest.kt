package no.nav.sosialhjelp.innsyn.digisossak.saksstatus

import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.InternalDigisosSoker
import no.nav.sosialhjelp.innsyn.domain.Sak
import no.nav.sosialhjelp.innsyn.domain.SaksStatus
import no.nav.sosialhjelp.innsyn.domain.UtfallVedtak
import no.nav.sosialhjelp.innsyn.domain.Vedtak
import no.nav.sosialhjelp.innsyn.event.EventService
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftService
import no.nav.sosialhjelp.innsyn.klage.draft.KlageMetadata
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

internal class SaksStatusServiceTest {
    private val eventService: EventService = mockk()
    private val fiksService: FiksService = mockk()

    private val klageDraftService: KlageDraftService = mockk()
    private val service = SaksStatusService(eventService, fiksService, klageDraftService)

    private val tittel = "tittel"
    private val referanse = "referanse"
    private val vedtaksfilUrl = "url"
    private val id = "id"

    private val mockDigisosSak: DigisosSak = mockk()

    @BeforeEach
    fun init() {
        clearMocks(eventService, fiksService)

        coEvery { fiksService.getSoknad(any()) } returns mockDigisosSak
    }

    @Test
    fun `vedtak viser bare utkast for riktig vedtak`() =
        runTest {
            val digisosId = UUID.randomUUID()
            val vedtakId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val model = InternalDigisosSoker(fiksDigisosId = digisosId.toString())
            model.saker.add(
                Sak(
                    "sak",
                    SaksStatus.FERDIGBEHANDLET,
                    tittel,
                    mutableListOf(
                        vedtakId,
                        otherId,
                    ).map { Vedtak(it.toString(), "sak", "ref", null, "url", LocalDate.now()) }.toMutableList(),
                    mutableListOf(),
                ),
            )
            val metadata: KlageMetadata = mockk()
            io.mockk.every { metadata.vedtakFilreferanseId } returns vedtakId
            coEvery { eventService.createModel(any()) } returns model
            coEvery { klageDraftService.getOpenDrafts(digisosId) } returns listOf(metadata)

            assertThat(service.hentSaksStatuser(digisosId.toString()).single().vedtak.map { it.hasKlageUtkast })
                .containsExactly(true, false)
        }

    @Test
    fun `vedtak viser om vedtaksreferanse finnes`() =
        runTest {
            val model = InternalDigisosSoker(fiksDigisosId = "123")
            val vedtak =
                listOf("ref", null, "  ").mapIndexed { index, ref ->
                    Vedtak(index.toString(), "sak", ref, null, "url", LocalDate.now())
                }
            model.saker.add(Sak("sak", SaksStatus.FERDIGBEHANDLET, tittel, vedtak.toMutableList(), mutableListOf()))
            coEvery { eventService.createModel(any()) } returns model

            assertThat(service.hentSaksStatuser("123").single().vedtak.map { it.kanKlage })
                .containsExactly(true, false, false)
        }

    @Test
    fun `Skal returnere emptyList når model_saker er null`() =
        runTest(timeout = 5.seconds) {
            val model = InternalDigisosSoker(fiksDigisosId = "123")
            coEvery { eventService.createModel(any()) } returns model

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isEmpty()
        }

    @Test
    fun `Skal returnere response med status = UNDER_BEHANDLING`() =
        runTest(timeout = 5.seconds) {
            val model = InternalDigisosSoker(fiksDigisosId = "123")
            model.saker.add(
                Sak(
                    referanse = referanse,
                    saksStatus = SaksStatus.UNDER_BEHANDLING,
                    tittel = tittel,
                    vedtak = mutableListOf(),
                    utbetalinger = mutableListOf(),
                ),
            )

            coEvery { eventService.createModel(any()) } returns model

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
            val model = InternalDigisosSoker(fiksDigisosId = "123")
            model.saker.add(
                Sak(
                    referanse = referanse,
                    saksStatus = SaksStatus.UNDER_BEHANDLING,
                    tittel = tittel,
                    vedtak =
                        mutableListOf(
                            Vedtak(
                                originalSakReferanse = "vedtaksreferanse",
                                nySakReferanse = null,
                                utfall = UtfallVedtak.INNVILGET,
                                vedtaksFilUrl = vedtaksfilUrl,
                                dato = LocalDate.now(),
                                id = "",
                            ),
                        ),
                    utbetalinger = mutableListOf(),
                ),
            )

            coEvery { eventService.createModel(any()) } returns model

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isNotNull
            assertThat(response).hasSize(1)
            assertThat(response[0].status).isEqualTo(SaksStatus.FERDIGBEHANDLET)
            assertThat(response[0].tittel).isEqualTo(tittel)
            assertThat(response[0].vedtaksfilUrlList).hasSize(1)
            assertThat(response[0].vedtaksfilUrlList?.get(0)?.url).isEqualTo(vedtaksfilUrl)
            assertThat(response[0].vedtak).hasSize(1)
            assertThat(response[0].vedtak.first().vedtaksFilUrl).isEqualTo(vedtaksfilUrl)
        }

    @Test
    fun `Skal returnere response med status = FERDIGBEHANDLET og vedtaksfilUrl og DEFAULT_TITTEL`() =
        runTest(timeout = 5.seconds) {
            val model = InternalDigisosSoker(fiksDigisosId = "123")
            model.saker.add(
                Sak(
                    referanse = referanse,
                    saksStatus = SaksStatus.UNDER_BEHANDLING,
                    tittel = DEFAULT_SAK_TITTEL,
                    vedtak =
                        mutableListOf(
                            Vedtak(
                                originalSakReferanse = "vedtaksreferanse",
                                nySakReferanse = null,
                                utfall = UtfallVedtak.INNVILGET,
                                vedtaksFilUrl = vedtaksfilUrl,
                                dato = LocalDate.now(),
                                id = id,
                            ),
                        ),
                    utbetalinger = mutableListOf(),
                ),
            )

            coEvery { eventService.createModel(any()) } returns model

            val response: List<SaksStatusResponse> = service.hentSaksStatuser("123")

            assertThat(response).isNotNull
            assertThat(response).hasSize(1)
            assertThat(response[0].status).isEqualTo(SaksStatus.FERDIGBEHANDLET)
            assertThat(response[0].tittel).isEqualTo(DEFAULT_SAK_TITTEL)
            assertThat(response[0].vedtaksfilUrlList).hasSize(1)
            assertThat(response[0].vedtaksfilUrlList?.get(0)?.url).isEqualTo(vedtaksfilUrl)

            assertThat(response[0].vedtak).hasSize(1)
            assertThat(response[0].vedtak.first().vedtaksFilUrl).isEqualTo(vedtaksfilUrl)
        }

    @Test
    fun `Skal returnere response med 2 elementer ved 2 Saker`() =
        runTest(timeout = 5.seconds) {
            val model = InternalDigisosSoker(fiksDigisosId = "123")
            model.saker.addAll(
                listOf(
                    Sak(
                        referanse = referanse,
                        saksStatus = SaksStatus.UNDER_BEHANDLING,
                        tittel = tittel,
                        vedtak =
                            mutableListOf(
                                Vedtak(
                                    originalSakReferanse = "vedtaksreferanse",
                                    nySakReferanse = null,
                                    utfall = UtfallVedtak.INNVILGET,
                                    vedtaksFilUrl = vedtaksfilUrl,
                                    dato = LocalDate.now(),
                                    id = id,
                                ),
                                Vedtak(
                                    originalSakReferanse = "vedtaksreferanse",
                                    nySakReferanse = null,
                                    utfall = UtfallVedtak.INNVILGET,
                                    vedtaksFilUrl = vedtaksfilUrl,
                                    dato = LocalDate.now(),
                                    id = id,
                                ),
                            ),
                        utbetalinger = mutableListOf(),
                    ),
                    Sak(
                        referanse = referanse,
                        saksStatus = SaksStatus.IKKE_INNSYN,
                        tittel = DEFAULT_SAK_TITTEL,
                        vedtak = mutableListOf(),
                        utbetalinger = mutableListOf(),
                    ),
                ),
            )

            coEvery { eventService.createModel(any()) } returns model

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
            val vedtak1 =
                Vedtak(
                    originalSakReferanse = "vedtaksreferanse",
                    nySakReferanse = null,
                    utfall = UtfallVedtak.INNVILGET,
                    vedtaksFilUrl = "en link til noe",
                    dato = LocalDate.of(2024, 1, 15),
                    id = id,
                )
            val vedtak2 =
                Vedtak(
                    originalSakReferanse = "vedtaksreferanse",
                    nySakReferanse = null,
                    utfall = UtfallVedtak.DELVIS_INNVILGET,
                    vedtaksFilUrl = "en link til noe",
                    dato = LocalDate.of(2024, 1, 15),
                    id = id,
                )
            val vedtak3 =
                Vedtak(
                    originalSakReferanse = "vedtaksreferanse",
                    nySakReferanse = null,
                    utfall = UtfallVedtak.AVVIST,
                    vedtaksFilUrl = "en link til noe",
                    dato = LocalDate.of(2024, 1, 15),
                    id = id,
                )
            val vedtak4 =
                Vedtak(
                    originalSakReferanse = "vedtaksreferanse",
                    nySakReferanse = null,
                    utfall = UtfallVedtak.AVSLATT,
                    vedtaksFilUrl = "en link til noe",
                    dato = LocalDate.of(2024, 1, 15),
                    id = id,
                )
            val vedtak5 =
                Vedtak(
                    originalSakReferanse = "vedtaksreferanse",
                    nySakReferanse = null,
                    utfall = null,
                    vedtaksFilUrl = "en link til noe",
                    dato = LocalDate.of(2024, 1, 15),
                    id = id,
                )
            val sakSomSkalGiTrue =
                Sak(
                    "ref1",
                    SaksStatus.FERDIGBEHANDLET,
                    "Tittel på sak",
                    vedtak = mutableListOf(vedtak1, vedtak2),
                    utbetalinger = mutableListOf(),
                )
            val sakSomSkalGiFalse =
                Sak(
                    "ref1",
                    SaksStatus.FERDIGBEHANDLET,
                    "Tittel på sak",
                    vedtak = mutableListOf(vedtak1, vedtak2, vedtak3, vedtak4, vedtak5),
                    utbetalinger = mutableListOf(),
                )

            val digisosSak1 = DigisosSak("id1", "", "", "", 1L, null, null, null, null)
            coEvery {
                fiksService.getSoknad("id1")
            } returns digisosSak1
            val digisosSak2 = DigisosSak("id2", "", "", "", 1L, null, null, null, null)
            coEvery {
                fiksService.getSoknad("id2")
            } returns digisosSak2

            coEvery {
                eventService.createModel(digisosSak1)
            } returns InternalDigisosSoker(fiksDigisosId = digisosSak1.fiksDigisosId, saker = mutableListOf(sakSomSkalGiTrue))
            coEvery {
                eventService.createModel(digisosSak2)
            } returns InternalDigisosSoker(fiksDigisosId = digisosSak2.fiksDigisosId, saker = mutableListOf(sakSomSkalGiFalse))

            assertThat(service.hentSaksStatuser("id1").first().skalViseVedtakInfoPanel).isEqualTo(true)
            assertThat(service.hentSaksStatuser("id2").first().skalViseVedtakInfoPanel).isEqualTo(false)
        }
}
