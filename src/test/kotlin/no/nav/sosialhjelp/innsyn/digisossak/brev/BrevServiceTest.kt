package no.nav.sosialhjelp.innsyn.digisossak.brev

import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.datetime.toKotlinLocalDate
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.digisos.hendelser.domain.DatertDokument
import no.nav.sosialhjelp.digisos.hendelser.domain.DokumentRef
import no.nav.sosialhjelp.digisos.hendelser.domain.DokumentasjonEtterspurt
import no.nav.sosialhjelp.digisos.hendelser.domain.Oppgavestatus
import no.nav.sosialhjelp.digisos.hendelser.domain.Sak
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.Vedtak
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Instant
import kotlin.uuid.Uuid

internal class BrevServiceTest {
    private val fiksService: FiksService = mockk()
    private val innsynFoldService: InnsynFoldService = mockk()
    private val clientProperties =
        ClientProperties().apply {
            fiksDokumentlagerEndpointUrl = "https://dokumentlager.test"
            fiksSvarUtEndpointUrl = "https://svarut.test"
        }

    private val service = BrevService(fiksService, innsynFoldService, clientProperties)

    private val mockDigisosSak: DigisosSak = mockk()

    @BeforeEach
    fun init() {
        clearMocks(fiksService, innsynFoldService)
        coEvery { fiksService.getSoknad(any()) } returns mockDigisosSak
    }

    @Test
    suspend fun `Skal returnere tom liste når modellen er tom`() {
        coEvery { innsynFoldService.fold(any()) } returns foldResult()

        val result = service.getBrev("123")

        assertThat(result).isEmpty()
    }

    @Test
    suspend fun `Skal returnere forelopigSvar-brev når forelopigSvar er satt`() {
        val docId = Uuid.parse("11111111-1111-1111-1111-111111111111")
        val timestamp = LocalDateTime.of(2024, 6, 15, 12, 0)
        coEvery { innsynFoldService.fold(any()) } returns
            foldResult(forelopigSvar = DatertDokument(DokumentRef.Dokumentlager(docId), timestamp.toKotlinInstant()))

        val result = service.getBrev("123")

        assertThat(result).hasSize(1)
        assertThat(result[0].type).isEqualTo(Brev.BrevType.FORELOPIG_SVAR)
        assertThat(result[0].url).isEqualTo("https://dokumentlager.test/dokumentlager/nedlasting/niva4/$docId?inline=true")
        assertThat(result[0].timestamp).isEqualTo(timestamp)
    }

    @Test
    suspend fun `Skal returnere vedtaksbrev fra saker`() {
        val docId = Uuid.parse("22222222-2222-2222-2222-222222222222")
        val dato = LocalDate.of(2024, 1, 15)
        coEvery { innsynFoldService.fold(any()) } returns
            foldResult(
                saker =
                    listOf(
                        sak("ref1", "Livsopphold", listOf(Vedtak(DokumentRef.Dokumentlager(docId), null, dato.toKotlinLocalDate()))),
                    ),
            )

        val result = service.getBrev("123")

        assertThat(result).hasSize(1)
        assertThat(result[0].type).isEqualTo(Brev.BrevType.VEDTAK)
        assertThat(result[0].url).isEqualTo("https://dokumentlager.test/dokumentlager/nedlasting/niva4/$docId?inline=true")
        assertThat(result[0].timestamp).isEqualTo(dato.atStartOfDay())
    }

    @Test
    suspend fun `Skal returnere vedtaksbrev fra alle vedtak på tvers av saker`() {
        val dato = LocalDate.of(2024, 1, 15).toKotlinLocalDate()
        coEvery { innsynFoldService.fold(any()) } returns
            foldResult(
                saker =
                    listOf(
                        sak(
                            "ref1",
                            "Livsopphold",
                            listOf(
                                Vedtak(DokumentRef.Dokumentlager(Uuid.parse("00000000-0000-0000-0000-000000000001")), null, dato),
                                Vedtak(DokumentRef.Dokumentlager(Uuid.parse("00000000-0000-0000-0000-000000000002")), null, dato),
                            ),
                        ),
                        sak(
                            "ref2",
                            "Tannlege",
                            listOf(
                                Vedtak(DokumentRef.Dokumentlager(Uuid.parse("00000000-0000-0000-0000-000000000003")), null, dato),
                            ),
                        ),
                    ),
            )

        val result = service.getBrev("123")

        assertThat(result).hasSize(3)
        assertThat(result).allMatch { it.type == Brev.BrevType.VEDTAK }
    }

    @Test
    suspend fun `Skal returnere dokumentasjonEtterspurt-brev fra oppgaver med forvaltningsbrev`() {
        val docId = Uuid.parse("33333333-3333-3333-3333-333333333333")
        val timestamp = LocalDateTime.of(2024, 7, 1, 10, 30)
        coEvery { innsynFoldService.fold(any()) } returns
            foldResult(
                dokumentasjonEtterspurt =
                    listOf(
                        dokEtterspurt("o1", timestamp, DokumentRef.Dokumentlager(docId)),
                    ),
            )

        val result = service.getBrev("123")

        assertThat(result).hasSize(1)
        assertThat(result[0].type).isEqualTo(Brev.BrevType.DOKUMENTASJON_ETTERSPURT)
        assertThat(result[0].url).isEqualTo("https://dokumentlager.test/dokumentlager/nedlasting/niva4/$docId?inline=true")
        assertThat(result[0].timestamp).isEqualTo(timestamp)
    }

    @Test
    suspend fun `Skal ignorere oppgaver uten forvaltningsbrev`() {
        coEvery { innsynFoldService.fold(any()) } returns
            foldResult(
                dokumentasjonEtterspurt =
                    listOf(
                        dokEtterspurt("o1", LocalDateTime.of(2024, 7, 1, 10, 30), null),
                    ),
            )

        val result = service.getBrev("123")

        assertThat(result).isEmpty()
    }

    @Test
    suspend fun `Skal deduplisere dokumentasjonEtterspurt-brev med samme url`() {
        val docId = Uuid.parse("44444444-4444-4444-4444-444444444444")
        val timestamp = LocalDateTime.of(2024, 7, 1, 10, 30)
        coEvery { innsynFoldService.fold(any()) } returns
            foldResult(
                dokumentasjonEtterspurt =
                    listOf(
                        dokEtterspurt("o1", timestamp, DokumentRef.Dokumentlager(docId)),
                        dokEtterspurt("o2", timestamp, DokumentRef.Dokumentlager(docId)),
                    ),
            )

        val result = service.getBrev("123")

        assertThat(result).hasSize(1)
    }

    @Test
    suspend fun `Skal sortere brev etter timestamp synkende`() {
        val oldest = LocalDate.of(2023, 1, 1)
        val middle = LocalDateTime.of(2024, 6, 15, 12, 0)
        val newest = LocalDateTime.of(2025, 3, 1, 9, 0)
        coEvery { innsynFoldService.fold(any()) } returns
            foldResult(
                forelopigSvar =
                    DatertDokument(
                        DokumentRef.Dokumentlager(Uuid.parse("00000000-0000-0000-0000-000000000010")),
                        middle.toKotlinInstant(),
                    ),
                saker =
                    listOf(
                        sak(
                            "ref1",
                            "Livsopphold",
                            listOf(
                                Vedtak(
                                    DokumentRef.Dokumentlager(Uuid.parse("00000000-0000-0000-0000-000000000011")),
                                    null,
                                    oldest.toKotlinLocalDate(),
                                ),
                            ),
                        ),
                    ),
                dokumentasjonEtterspurt =
                    listOf(
                        dokEtterspurt(
                            "o1",
                            newest,
                            DokumentRef.Dokumentlager(Uuid.parse("00000000-0000-0000-0000-000000000012")),
                        ),
                    ),
            )

        val result = service.getBrev("123")

        assertThat(result).hasSize(3)
        assertThat(result[0].timestamp).isEqualTo(newest)
        assertThat(result[1].timestamp).isEqualTo(middle)
        assertThat(result[2].timestamp).isEqualTo(oldest.atStartOfDay())
    }

    private fun LocalDateTime.toKotlinInstant(): Instant =
        Instant.fromEpochMilliseconds(atZone(ZoneId.of("Europe/Oslo")).toInstant().toEpochMilli())

    private fun sak(
        referanse: String,
        tittel: String,
        vedtak: List<Vedtak>,
    ) = Sak(
        referanse = referanse,
        saksStatus = SaksStatus.FERDIGBEHANDLET,
        tittel = tittel,
        vedtak = vedtak,
        utbetalinger = emptyList(),
        dokumentasjonkrav = emptyList(),
        vilkar = emptyList(),
    )

    private fun dokEtterspurt(
        referanse: String,
        tidspunkt: LocalDateTime,
        forvaltningsbrevRef: DokumentRef?,
    ) = DokumentasjonEtterspurt(
        referanse = referanse,
        tittel = "type",
        beskrivelse = null,
        status = Oppgavestatus.RELEVANT,
        frist = null,
        gruppeId = "g1",
        tidspunktForKrav = tidspunkt.toKotlinInstant(),
        forvaltningsbrevRef = forvaltningsbrevRef,
        kilde = DokumentasjonEtterspurt.Kilde.DOKUMENTASJON_ETTERSPURT,
    )

    private fun foldResult(
        saker: List<Sak> = emptyList(),
        dokumentasjonEtterspurt: List<DokumentasjonEtterspurt> = emptyList(),
        forelopigSvar: DatertDokument? = null,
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
                status = SoknadsStatus.UNDER_BEHANDLING,
                mottaker = null,
                navKontorHistorikk = emptyList(),
                saker = saker,
                vedtakUtenSak = emptyList(),
                utbetalingerUtenSak = emptyList(),
                vilkarUtenSak = emptyList(),
                dokumentasjonkravUtenSak = emptyList(),
                dokumentasjonEtterspurt = dokumentasjonEtterspurt,
                forvaltningsbrev = emptyList(),
                forelopigSvar = forelopigSvar,
                originalSoknad = null,
            ),
        hendelser = emptyList(),
    )
}
