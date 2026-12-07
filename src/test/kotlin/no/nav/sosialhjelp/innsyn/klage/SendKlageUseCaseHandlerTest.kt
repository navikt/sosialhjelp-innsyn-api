package no.nav.sosialhjelp.innsyn.klage

import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.sosialhjelp.innsyn.klage.draft.KlageDraftService
import no.nav.sosialhjelp.innsyn.klage.draft.KlageMetadata
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

internal class SendKlageUseCaseHandlerTest {
    private val digisosId = UUID.randomUUID()
    private val vedtakId = UUID.randomUUID()
    private val klageId = UUID.randomUUID()
    private val klageDraftService = mockk<KlageDraftService>()
    private val metricsService = mockk<KlageMetricsService>()
    private val klageService = mockk<KlageService>()
    private val jsonKlageGenerator = mockk<JsonKlageGenerator>()
    private val kommuneService = mockk<KommuneService>()
    private val klageTilgangService = mockk<KlageTilgangService>()
    private val handler =
        SendKlageUseCaseHandler(
            klageDraftService,
            metricsService,
            klageService,
            jsonKlageGenerator,
            kommuneService,
            klageTilgangService,
        )

    @BeforeEach
    fun setUp() {
        val metadata = mockk<KlageMetadata>()
        every { metadata.vedtakFilreferanseId } returns vedtakId
        coEvery { klageDraftService.getDraft(klageId, digisosId) } returns (metadata to mockk())
        coEvery { kommuneService.validerMottakOgInnsynForKommune(digisosId) } just runs
        coEvery { klageTilgangService.kanSendeKlage(digisosId) } returns true
        coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns
            mockk { every { klageId } returns this@SendKlageUseCaseHandlerTest.klageId }
    }

    @Test
    fun `markerer samme klage hos Fiks som sendt uten sletting eller ny innsending`() =
        runTest {
            coEvery { klageDraftService.setStatusSendt(klageId, digisosId) } just runs

            handler.sendKlage(digisosId, klageId)

            coVerify(exactly = 1) { klageDraftService.setStatusSendt(klageId, digisosId) }
            coVerify(exactly = 0) { klageDraftService.deleteDraft(any(), any()) }
            coVerify(exactly = 0) { klageDraftService.setStatusFeilet(any(), any()) }
            coVerify(exactly = 0) { klageService.fetchJsonVedleggSpec(any(), any()) }
            coVerify(exactly = 0) { klageService.sendKlage(any(), any(), any()) }
            verify { jsonKlageGenerator wasNot Called }
            verify { metricsService wasNot Called }
        }

    @Test
    fun `videreformidler feil ved statusoppdatering uten aa slette eller sende paa nytt`() =
        runTest {
            val feil = IllegalStateException("Kunne ikke oppdatere status")
            coEvery { klageDraftService.setStatusSendt(klageId, digisosId) } throws feil

            assertThat(assertThrows<IllegalStateException> { handler.sendKlage(digisosId, klageId) })
                .isSameAs(feil)

            coVerify(exactly = 0) { klageDraftService.deleteDraft(any(), any()) }
            coVerify(exactly = 0) { klageDraftService.setStatusFeilet(any(), any()) }
            coVerify(exactly = 0) { klageService.sendKlage(any(), any(), any()) }
        }

    @Test
    fun `annen klage hos Fiks sletter utkastet og avviser innsendingen`() =
        runTest {
            val annenKlageId = UUID.randomUUID()
            coEvery { klageService.hentKlageForVedtak(digisosId, vedtakId) } returns
                mockk { every { klageId } returns annenKlageId }
            coEvery { klageDraftService.deleteDraft(klageId, digisosId) } just runs

            assertThrows<KlageIkkeTilgjengeligException> { handler.sendKlage(digisosId, klageId) }

            coVerify(exactly = 1) { klageDraftService.deleteDraft(klageId, digisosId) }
            coVerify(exactly = 0) { klageDraftService.setStatusSendt(any(), any()) }
            coVerify(exactly = 0) { klageService.sendKlage(any(), any(), any()) }
        }
}
