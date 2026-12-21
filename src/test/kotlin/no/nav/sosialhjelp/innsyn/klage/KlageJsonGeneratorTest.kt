package no.nav.sosialhjelp.innsyn.klage

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.toKotlinLocalDate
import no.nav.sbl.soknadsosialhjelp.soknad.JsonSoknad
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.api.fiks.DokumentInfo
import no.nav.sosialhjelp.api.fiks.OriginalSoknadNAV
import no.nav.sosialhjelp.digisos.hendelser.domain.DokumentRef
import no.nav.sosialhjelp.digisos.hendelser.domain.NavEnhet
import no.nav.sosialhjelp.digisos.hendelser.domain.Sak
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.UtfallVedtak
import no.nav.sosialhjelp.digisos.hendelser.domain.Vedtak
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.app.token.TokenUtils
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.event.HendelseFoldService
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.event.InnsynService
import no.nav.sosialhjelp.innsyn.navenhet.NorgClient
import no.nav.sosialhjelp.innsyn.pdl.PdlService
import no.nav.sosialhjelp.innsyn.pdl.dto.PdlNavn
import no.nav.sosialhjelp.innsyn.responses.ok_digisossak_response
import no.nav.sosialhjelp.innsyn.utils.InnsynsfilBuilder
import no.nav.sosialhjelp.innsyn.utils.sosialhjelpJsonMapper
import no.nav.sosialhjelp.innsyn.vedlegg.VEDLEGG_KREVES_STATUS
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.module.kotlin.readValue
import java.time.LocalDate
import java.util.UUID
import kotlin.uuid.toKotlinUuid

class KlageJsonGeneratorTest {
    private val fiksService: FiksService = mockk()
    private val innsynFoldService: InnsynFoldService = mockk()
    private val pdlService: PdlService = mockk()

    private val jsonKlageGenerator: JsonKlageGenerator = JsonKlageGenerator(fiksService, innsynFoldService, pdlService)

    @BeforeEach
    fun setup() {
        mockkObject(TokenUtils)
        coEvery { TokenUtils.getUserIdFromToken() } returns "11111111111"
        coEvery { pdlService.getNavn(any()) } returns
            PdlNavn("Ola", null, "Nordmann")
        coEvery { fiksService.getSoknad(any()) } returns
            sosialhjelpJsonMapper.readValue(ok_digisossak_response)
        coEvery { innsynFoldService.mottakerNavn(any()) } returns "En navEnhet"
    }

    @Test
    suspend fun `Generere json for klage`() {
        val fiksDigisosId = UUID.randomUUID()
        val vedtakFilreferanseId = UUID.randomUUID()

        coEvery { innsynFoldService.fold(any()) } returns createModel(fiksDigisosId, vedtakFilreferanseId, enhetsnummer = "1234")

        val input =
            KlageInput(
                klageId = UUID.randomUUID(),
                vedtakId = vedtakFilreferanseId,
                tekst = "Dette er en klage",
            )

        jsonKlageGenerator
            .generateJsonKlage(input, fiksDigisosId)
            .also { jsonKlage ->
                assertThat(jsonKlage.klageId).isEqualTo(input.klageId.toString())
                assertThat(jsonKlage.vedtakReferanse.filreferanseId).isEqualTo(input.vedtakId.toString())
                assertThat(jsonKlage.vedtakReferanse.referanse).isEqualTo("vedtaksreferanse")
                assertThat(jsonKlage.digisosId).isEqualTo(fiksDigisosId.toString())
                assertThat(jsonKlage.begrunnelse?.klageTekst).isEqualTo(input.tekst)
            }
    }

    @Test
    fun `genererer klage med vedtaksreferansen fra foldet innsynsfil`() =
        runTest {
            val id = UUID.randomUUID()
            val vedtakId = UUID.randomUUID()
            val digisosSak: DigisosSak = mockk()
            every { digisosSak.fiksDigisosId } returns id.toString()
            every { digisosSak.kommunenummer } returns "0301"
            every { digisosSak.digisosSoker } returns null
            every { digisosSak.sistEndret } returns 0L
            every { digisosSak.originalSoknadNAV } returns
                OriginalSoknadNAV(
                    navEksternRefId = "ref",
                    metadata = "metadata",
                    vedleggMetadata = "vedlegg-metadata",
                    soknadDokument = DokumentInfo("soknad.pdf", UUID.randomUUID().toString(), 0),
                    vedlegg = emptyList(),
                    timestampSendt = System.currentTimeMillis(),
                )
            val innsynService: InnsynService = mockk()
            val vedleggService: VedleggService = mockk()
            val norgClient: NorgClient = mockk()
            val soknad: JsonSoknad = mockk()
            every { soknad.mottaker.enhetsnummer } returns "1234"
            every { soknad.mottaker.navEnhetsnavn } returns "Nav Test"
            coEvery { fiksService.getSoknad(id.toString()) } returns digisosSak
            coEvery { innsynService.hentOriginalSoknad(digisosSak) } returns soknad
            coEvery { innsynService.hentJsonDigisosSoker(digisosSak) } returns
                InnsynsfilBuilder()
                    .addVedtakFattetHendelse(saksreferanse = "sak", vedtaksreferanse = "ny-ref", vedtaksfilId = vedtakId.toString())
                    .build()
            coEvery { vedleggService.hentSoknadVedleggMedStatus(VEDLEGG_KREVES_STATUS, digisosSak) } returns emptyList()
            val foldService =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val klage =
                JsonKlageGenerator(
                    fiksService,
                    foldService,
                    pdlService,
                ).generateJsonKlage(KlageInput(UUID.randomUUID(), vedtakId, "tekst"), id)

            assertThat(klage.vedtakReferanse.referanse).isEqualTo("ny-ref")
            assertThat(klage.vedtakReferanse.filreferanseId).isEqualTo(vedtakId.toString())
            assertThat(klage.mottaker.enhetsnummer).isEqualTo("1234")
            assertThat(klage.mottaker.navEnhetsnavn).isEqualTo("Nav Test")
        }

    @Test
    suspend fun `Ny saksreferanse brukes i klagen når den finnes`() {
        val fiksDigisosId = UUID.randomUUID()
        val vedtakId = UUID.randomUUID()
        coEvery { innsynFoldService.fold(any()) } returns
            createModel(fiksDigisosId, vedtakId, enhetsnummer = "1234", nySakReferanse = "ny-saksreferanse")

        val jsonKlage = jsonKlageGenerator.generateJsonKlage(KlageInput(UUID.randomUUID(), vedtakId, "tekst"), fiksDigisosId)

        assertThat(jsonKlage.vedtakReferanse.referanse).isEqualTo("ny-saksreferanse")
    }

    @Test
    suspend fun `Klage avvises når vedtaksreferansen mangler eller er blank`() {
        val vedtakId = UUID.randomUUID()
        for (referanse in listOf(null, "", "  ")) {
            coEvery { innsynFoldService.fold(any()) } returns createModel(vedtakFilreferanseId = vedtakId, nySakReferanse = referanse)
            assertThrows<KlageIkkeTilgjengeligException> {
                jsonKlageGenerator.generateJsonKlage(KlageInput(UUID.randomUUID(), vedtakId, "tekst"), UUID.randomUUID())
            }
        }
    }

    @Test
    suspend fun `Mangler enhetsnummer gir exception`() {
        val id = UUID.randomUUID()
        coEvery { innsynFoldService.fold(any()) } returns createModel(vedtakFilreferanseId = id, enhetsnummer = " ")

        assertThrows<KlageMottakerManglerException> {
            jsonKlageGenerator.generateJsonKlage(KlageInput(UUID.randomUUID(), id, "tekst"), id)
        }
    }

    @Test
    suspend fun `FilreferanseId finnes ikke i Sak`() {
        val fiksDigisosId = UUID.randomUUID()
        val vedtakFilreferanseId = UUID.randomUUID()

        coEvery { innsynFoldService.fold(any()) } returns createModel(fiksDigisosId, vedtakFilreferanseId)

        val input =
            KlageInput(
                klageId = UUID.randomUUID(),
                vedtakId = UUID.randomUUID(),
                tekst = "Dette er en klage",
            )

        assertThrows<VedtakNotValidException> { jsonKlageGenerator.generateJsonKlage(input, fiksDigisosId) }
    }

    @Test
    fun `Klagefrist inkluderer hele dagen fire uker etter vedtaksdato`() {
        val vedtaksdato = LocalDate.of(2024, 2, 15)

        assertThat(erInnenforKlagefrist(vedtaksdato, vedtaksdato)).isTrue()
        assertThat(erInnenforKlagefrist(vedtaksdato, LocalDate.of(2024, 3, 14))).isTrue()
        assertThat(erInnenforKlagefrist(vedtaksdato, LocalDate.of(2024, 3, 15))).isFalse()
    }

    @Test
    suspend fun `Utløpt klagefrist gir validation exception`() {
        val id = UUID.randomUUID()
        val model = createModel(vedtakFilreferanseId = id, dato = LocalDate.of(2000, 1, 1))
        coEvery { innsynFoldService.fold(any()) } returns model

        val exception =
            assertThrows<KlageValidationException> {
                jsonKlageGenerator.generateJsonKlage(KlageInput(UUID.randomUUID(), id, "tekst"), UUID.randomUUID())
            }
        assertThat(exception.reason).isEqualTo(KlageValidationException.Reason.KLAGEFRIST_UTLOPT)
    }
}

private fun createModel(
    digisosId: UUID = UUID.randomUUID(),
    vedtakFilreferanseId: UUID = UUID.randomUUID(),
    enhetsnummer: String = " ",
    nySakReferanse: String? = "vedtaksreferanse",
    dato: LocalDate = LocalDate.now(),
): FoldResult {
    val vedtak =
        Vedtak(
            DokumentRef.Dokumentlager(vedtakFilreferanseId.toKotlinUuid()),
            UtfallVedtak.DELVIS_INNVILGET,
            dato.toKotlinLocalDate(),
            nySakReferanse,
        )
    val sak: Sak = mockk()
    val soknad: Soknad = mockk()
    val result: FoldResult = mockk()
    every { sak.vedtak } returns listOf(vedtak)
    every { soknad.fiksDigisosId } returns digisosId.toString()
    every { soknad.mottaker } returns NavEnhet(enhetsnummer, "En navEnhet")
    every { soknad.saker } returns listOf(sak)
    every { soknad.vedtakUtenSak } returns emptyList()
    every { result.soknad } returns soknad
    return result
}
