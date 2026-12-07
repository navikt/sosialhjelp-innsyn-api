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
import kotlinx.coroutines.test.runTest
import no.nav.sosialhjelp.innsyn.klage.draft.Klage
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftService
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftUseCaseHandler
import no.nav.sosialhjelp.innsyn.klage.draft.KlageMetadata
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import no.nav.sosialhjelp.innsyn.kommuneinfo.MottakUtilgjengeligException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime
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
            "personId",
            "1234",
            LocalDateTime.of(2026, 2, 3, 23, 59, 59),
            LocalDateTime.of(2026, 1, 2, 3, 4, 5),
            null,
            KlageStatus.OPPRETTET,
        )

    @Test
    fun `validerer mottak og klagetilgang for opprettelse og registrerer suksess`() =
        runTest {
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
            coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns null
            coEvery { klageDraftService.createKlage(digisosId, vedtakId) } returns metadata
            every { metricsService.registerKlageOpprettet(true) } just runs

            assertThat(handler.createKlage(digisosId, vedtakId)).isSameAs(metadata)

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

            assertThat(assertThrows<MottakUtilgjengeligException> { handler.createKlage(digisosId, vedtakId) })
                .isSameAs(feil)

            coVerify { klageTilgangService wasNot Called }
            coVerify { klageDraftService wasNot Called }
            verify { metricsService wasNot Called }
        }

    @Test
    fun `oppretter ikke klage naar klage ikke er tilgjengelig`() =
        runTest {
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns false

            assertThrows<KlageIkkeTilgjengeligException> { handler.createKlage(digisosId, vedtakId) }

            coVerify(exactly = 1) { kommuneService.validerMottakOgInnsynForKommune(digisosId) }
            coVerify(exactly = 1) { klageTilgangService.kanSendeKlage(digisosId) }
            coVerify { klageDraftService wasNot Called }
            verify { metricsService wasNot Called }
        }

    @Test
    fun `videreformidler feil fra klagetilgang uten aa opprette klage`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke sjekke klagetilgang")
            coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
            coEvery { klageTilgangService.kanSendeKlage(digisosId) } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.createKlage(digisosId, vedtakId) })
                .isSameAs(feil)

            coVerify { klageDraftService wasNot Called }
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

            assertThat(assertThrows<VedtakNotValidException> { handler.createKlage(digisosId, vedtakId) })
                .isSameAs(feil)

            coVerify(exactly = 1) { klageDraftService.createKlage(digisosId, vedtakId) }
            verify(exactly = 1) { metricsService.registerKlageOpprettet(false) }
            verify(exactly = 0) { metricsService.registerKlageOpprettet(true) }
        }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ["Uenig i vedtaket"])
    fun `henter utkast med lagret begrunnelse`(begrunnelse: String?) =
        runTest {
            val utkast = metadata to Klage(klageId, begrunnelse)
            coEvery { klageDraftService.getDraft(klageId, digisosId) } returns utkast

            assertThat(handler.getDraft(klageId, digisosId)).isSameAs(utkast)

            coVerify(exactly = 1) { klageDraftService.getDraft(klageId, digisosId) }
        }

    @Test
    fun `returnerer null naar draftservicen ikke finner utkast`() =
        runTest {
            coEvery { klageDraftService.getDraft(klageId, digisosId) } returns null

            assertThat(handler.getDraft(klageId, digisosId)).isNull()

            coVerify(exactly = 1) { klageDraftService.getDraft(klageId, digisosId) }
        }

    @Test
    fun `videreformidler feil ved henting av utkast`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke hente utkast")
            coEvery { klageDraftService.getDraft(klageId, digisosId) } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.getDraft(klageId, digisosId) }).isSameAs(feil)
        }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ["Uenig i vedtaket"])
    fun `oppdaterer utkast og erstatter null begrunnelse med tom tekst`(begrunnelse: String?) =
        runTest {
            coEvery { klageDraftService.updateDraft(klageId, digisosId, begrunnelse ?: "") } just runs

            handler.updateDraft(klageId, digisosId, begrunnelse)

            coVerify(exactly = 1) { klageDraftService.updateDraft(klageId, digisosId, begrunnelse ?: "") }
        }

    @Test
    fun `videreformidler feil ved oppdatering av utkast`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke oppdatere utkast")
            coEvery { klageDraftService.updateDraft(klageId, digisosId, "Tekst") } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.updateDraft(klageId, digisosId, "Tekst") })
                .isSameAs(feil)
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
