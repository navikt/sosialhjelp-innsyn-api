package no.nav.sosialhjelp.innsyn.klage

import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import no.nav.sosialhjelp.innsyn.klage.draft.Klage
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftService
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftUseCaseHandler
import no.nav.sosialhjelp.innsyn.klage.draft.KlageMetadata
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import no.nav.sosialhjelp.innsyn.kommuneinfo.MottakUtilgjengeligException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.dao.DuplicateKeyException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

internal class KlageDraftUseCaseHandlerTest {
    private val digisosId = UUID.randomUUID()
    private val vedtakId = UUID.randomUUID()
    private val klageId = UUID.randomUUID()
    private val kommuneService = mockk<KommuneService>()
    private val klageTilgangService = mockk<KlageTilgangService>()
    private val klageDraftService = mockk<KlageDraftService>()
    private val klageService = mockk<KlageService>()
    private val metricsService = mockk<KlageMetricsService>()
    private val handler =
        KlageDraftUseCaseHandler(kommuneService, klageTilgangService, klageDraftService, klageService, metricsService)
    private val metadata =
        KlageMetadata(
            klageId,
            digisosId,
            vedtakId,
            "1234",
            LocalDateTime.now().plusWeeks(4),
            LocalDateTime.of(2026, 1, 2, 3, 4, 5).toInstant(ZoneOffset.UTC),
            null,
            KlageStatus.OPPRETTET,
        )

    @BeforeEach
    fun setup() {
        coEvery { klageDraftService.getDraftForVedtak(digisosId, vedtakId) } returns null
        coEvery { klageDraftService.hasSubmittedKlage(digisosId, vedtakId) } returns false
        coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns null
        coEvery { klageDraftService.validerVedtakForKlage(digisosId, vedtakId) } just runs
    }

    @Test
    fun `validerer mottak og klagetilgang for opprettelse og registrerer suksess`() =
        runTest {
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns null
            val utkast = metadata to Klage(klageId, "personId", null, metadata.opprettet)
            coEvery { klageDraftService.createKlage(digisosId, vedtakId) } returns utkast
            every { metricsService.registerKlageOpprettet(true) } just runs

            val result = handler.upsertDraft(digisosId, vedtakId)
            assertThat(result.created).isTrue()
            assertThat(result.draft).isEqualTo(utkast)

            coVerifyOrder {
                kommuneService.validerMottakOgInnsynForKommune(digisosId)
                klageTilgangService.kanSendeKlage(digisosId)
                klageDraftService.createKlage(digisosId, vedtakId)
                metricsService.registerKlageOpprettet(true)
            }
            verify(exactly = 1) { metricsService.registerKlageOpprettet(true) }
            verify(exactly = 0) { metricsService.registerKlageOpprettet(false) }
        }

    @Test
    fun `oppretter ikke klage naar kommunen ikke kan motta`() =
        runTest {
            val feil = MottakUtilgjengeligException("Kan ikke motta", false, false)
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } throws feil

            assertThat(assertThrows<MottakUtilgjengeligException> { handler.upsertDraft(digisosId, vedtakId) })
                .isSameAs(feil)

            coVerify { klageTilgangService wasNot Called }
            coVerify(exactly = 0) { klageDraftService.createKlage(any(), any()) }
            verify { metricsService wasNot Called }
        }

    @Test
    fun `oppretter ikke klage naar klage ikke er tilgjengelig`() =
        runTest {
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns false

            assertThrows<KlageKanIkkeOpprettesException> { handler.upsertDraft(digisosId, vedtakId) }

            coVerify(exactly = 1) { kommuneService.validerMottakOgInnsynForKommune(digisosId) }
            coVerify(exactly = 1) { klageTilgangService.kanSendeKlage(digisosId) }
            coVerify(exactly = 0) { klageDraftService.createKlage(any(), any()) }
            verify { metricsService wasNot Called }
        }

    @Test
    fun `videreformidler feil fra klagetilgang uten aa opprette klage`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke sjekke klagetilgang")
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.upsertDraft(digisosId, vedtakId) })
                .isSameAs(feil)

            coVerify(exactly = 0) { klageDraftService.createKlage(any(), any()) }
            verify { metricsService wasNot Called }
        }

    @Test
    fun `registrerer mislykket opprettelse og videreformidler feilen fra draftservicen`() =
        runTest {
            val feil = VedtakNotValidException("Fant ikke vedtak")
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns null
            coEvery { klageDraftService.createKlage(digisosId, vedtakId) } throws feil
            every { metricsService.registerKlageOpprettet(false) } just runs

            assertThat(assertThrows<VedtakNotValidException> { handler.upsertDraft(digisosId, vedtakId) })
                .isSameAs(feil)

            coVerify(exactly = 1) { klageDraftService.createKlage(digisosId, vedtakId) }
            verify(exactly = 1) { metricsService.registerKlageOpprettet(false) }
            verify(exactly = 0) { metricsService.registerKlageOpprettet(true) }
        }

    @Test
    fun `registrerer mislykket opprettelse ved intern timeout`() =
        runTest {
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns null
            coEvery { klageDraftService.createKlage(digisosId, vedtakId) } coAnswers {
                withTimeout(1) { delay(2) }
                error("Timeout expected")
            }
            every { metricsService.registerKlageOpprettet(false) } just runs

            assertThrows<TimeoutCancellationException> { handler.upsertDraft(digisosId, vedtakId) }

            verify(exactly = 1) { metricsService.registerKlageOpprettet(false) }
        }

    @Test
    fun `registrerer ikke mislykket opprettelse ved kansellering`() =
        runTest {
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns null
            coEvery { klageDraftService.createKlage(digisosId, vedtakId) } coAnswers {
                currentCoroutineContext().cancel()
                yield()
                error("Cancellation expected")
            }

            val opprettelse = async { handler.upsertDraft(digisosId, vedtakId) }
            assertThrows<CancellationException> { opprettelse.await() }

            verify { metricsService wasNot Called }
        }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ["Uenig i vedtaket"])
    fun `henter utkast med lagret begrunnelse`(begrunnelse: String?) =
        runTest {
            val utkast = metadata to Klage(klageId, "personId", begrunnelse, metadata.opprettet)
            coEvery { klageDraftService.getDraftForVedtak(digisosId, vedtakId) } returns utkast

            assertThat(handler.getDraftForVedtak(digisosId, vedtakId)).isSameAs(utkast)

            coVerify(exactly = 1) { klageDraftService.getDraftForVedtak(digisosId, vedtakId) }
            coVerify { kommuneService wasNot Called }
        }

    @Test
    fun `samtidig opprettelse returnerer eksisterende utkast`() =
        runTest {
            val utkast = metadata to Klage(klageId, "personId", "Lagret", metadata.opprettet)
            coEvery { klageDraftService.getDraftForVedtak(digisosId, vedtakId) } returnsMany listOf(null, utkast)
            coEvery { klageDraftService.updateDraft(klageId, digisosId, "Ny tekst") } returns metadata.opprettet
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns null
            coEvery { klageDraftService.createKlage(digisosId, vedtakId) } throws DuplicateKeyException("duplicate")

            val result = handler.upsertDraft(digisosId, vedtakId, "Ny tekst")
            assertThat(result.created).isFalse()
            assertThat(result.draft.second.begrunnelse).isEqualTo("Ny tekst")
            verify { metricsService wasNot Called }
        }

    @Test
    fun `videreformidler feil ved henting av utkast`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke hente utkast")
            coEvery { klageDraftService.getDraftForVedtak(digisosId, vedtakId) } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.upsertDraft(digisosId, vedtakId) }).isSameAs(feil)
        }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ["Uenig i vedtaket"])
    fun `oppdaterer utkast og erstatter null begrunnelse med tom tekst`(begrunnelse: String?) =
        runTest {
            coEvery { klageDraftService.getDraftForVedtak(digisosId, vedtakId) } returns
                (metadata to Klage(klageId, "personId", "Gammel tekst", metadata.opprettet))
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageDraftService.updateDraft(klageId, digisosId, begrunnelse ?: "") } returns metadata.opprettet

            val result = handler.upsertDraft(digisosId, vedtakId, begrunnelse)
            assertThat(result.created).isFalse()
            assertThat(result.draft.second.begrunnelse).isEqualTo(begrunnelse ?: "")
            assertThat(result.draft.second.sistOppdatert).isEqualTo(metadata.opprettet)

            coVerify(exactly = 1) { klageDraftService.updateDraft(klageId, digisosId, begrunnelse ?: "") }
        }

    @Test
    fun `videreformidler feil ved oppdatering av utkast`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke oppdatere utkast")
            coEvery { klageDraftService.getDraftForVedtak(digisosId, vedtakId) } returns
                (metadata to Klage(klageId, "personId", null, metadata.opprettet))
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageDraftService.updateDraft(klageId, digisosId, "Tekst") } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.upsertDraft(digisosId, vedtakId, "Tekst") })
                .isSameAs(feil)
        }

    @Test
    fun `lokalt innsendt klage avvises uten oppslag hos Fiks`() =
        runTest {
            coEvery { klageDraftService.hasSubmittedKlage(digisosId, vedtakId) } returns true

            assertThrows<KlageAlleredeSendtException> { handler.upsertDraft(digisosId, vedtakId) }

            coVerify(exactly = 0) { klageService.hentKlageForVedtak(any(), any()) }
            coVerify(exactly = 0) { klageDraftService.createKlage(any(), any()) }
            coVerify(exactly = 0) { klageDraftService.updateDraft(any(), any(), any()) }
        }

    @Test
    fun `utlopt lagret frist avviser oppdatering selv om vedtak valideres`() =
        runTest {
            val expired = metadata.copy(digitalKlagefrist = TimestampUtil.nowWithMillis().minusDays(1))
            coEvery { klageDraftService.getDraftForVedtak(digisosId, vedtakId) } returns
                (expired to Klage(klageId, "personId", "Lagret", metadata.opprettet))
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true

            assertThat(
                assertThrows<KlageKanIkkeOpprettesException> {
                    handler.upsertDraft(digisosId, vedtakId, "Ny tekst")
                }.reason,
            ).isEqualTo(KlageKanIkkeOpprettesException.Reason.KLAGEFRIST_UTLOPT)

            coVerify(exactly = 0) { klageDraftService.updateDraft(any(), any(), any()) }
        }

    @Test
    fun `sletter utkast og registrerer avbrutt klage etter vellykket sletting`() =
        runTest {
            coEvery { klageDraftService.deleteDraft(klageId, digisosId) } just runs
            every { metricsService.registerKlageAvbrutt() } just runs

            handler.deleteDraft(klageId, digisosId)

            coVerifyOrder {
                klageDraftService.deleteDraft(klageId, digisosId)
                metricsService.registerKlageAvbrutt()
            }
            verify(exactly = 1) { metricsService.registerKlageAvbrutt() }
        }

    @Test
    fun `videreformidler slettefeil uten aa registrere avbrutt klage`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke slette utkast")
            coEvery { klageDraftService.deleteDraft(klageId, digisosId) } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.deleteDraft(klageId, digisosId) }).isSameAs(feil)

            coVerify(exactly = 1) { klageDraftService.deleteDraft(klageId, digisosId) }
            verify { metricsService wasNot Called }
        }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `delegerer tilgjengelighetssjekk til klagetilgang`(tilgjengelig: Boolean) =
        runTest {
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns tilgjengelig

            assertThat(handler.kanSendeKlage(digisosId)).isEqualTo(tilgjengelig)

            coVerify(exactly = 1) { klageTilgangService.kanSendeKlage(digisosId) }
            coVerify { kommuneService wasNot Called }
            coVerify { klageDraftService wasNot Called }
            verify { metricsService wasNot Called }
        }

    @Test
    fun `videreformidler feil ved tilgjengelighetssjekk`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke sjekke klagetilgang")
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.kanSendeKlage(digisosId) }).isSameAs(feil)
        }
}
