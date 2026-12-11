package no.nav.sosialhjelp.innsyn.klage

import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifySequence
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import no.nav.sosialhjelp.innsyn.app.LeaderElection
import no.nav.sosialhjelp.innsyn.klage.fiks.FiksKlageClient
import no.nav.sosialhjelp.innsyn.klage.fiks.KlageForsendelseStatus
import no.nav.sosialhjelp.innsyn.klage.job.CheckKlageMottattJob
import no.nav.sosialhjelp.innsyn.klage.job.KlageJobService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

internal class CheckKlageMottattJobTest {
    private val leaderElection = mockk<LeaderElection>()
    private val klageJobService = mockk<KlageJobService>()
    private val fiksKlageClient = mockk<FiksKlageClient>()
    private val job = CheckKlageMottattJob(leaderElection, klageJobService, fiksKlageClient)
    private val klageIds = List(3) { UUID.randomUUID() }

    @BeforeEach
    fun setUp() {
        clearAllMocks()
        coEvery { leaderElection.isLeader() } returns true
        coEvery { klageJobService.hentKlagerStatusSendt() } returns klageIds
        coEvery { klageJobService.setStatusMottatt(any()) } just runs
    }

    @Test
    fun `gjor ingen oppslag eller oppdateringer naar instansen ikke er leder`() =
        runTest {
            coEvery { leaderElection.isLeader() } returns false

            job.checkMottatt()

            coVerify(exactly = 0) { klageJobService.hentKlagerStatusSendt() }
            coVerify(exactly = 0) { fiksKlageClient.hentStatusForKlageIds(any()) }
            coVerify(exactly = 0) { klageJobService.setStatusMottatt(any()) }
        }

    @Test
    fun `henter ikke status fra Fiks naar ingen klager er sendt`() =
        runTest {
            coEvery { klageJobService.hentKlagerStatusSendt() } returns emptyList()

            job.checkMottatt()

            coVerify(exactly = 1) { klageJobService.hentKlagerStatusSendt() }
            coVerify(exactly = 0) { fiksKlageClient.hentStatusForKlageIds(any()) }
            coVerify(exactly = 0) { klageJobService.setStatusMottatt(any()) }
        }

    @Test
    fun `henter status for sendte klager og markerer bare leverte klager mottatt`() =
        runTest {
            coEvery { fiksKlageClient.hentStatusForKlageIds(klageIds) } returns
                listOf(status(klageIds[0], true), status(klageIds[1], false), status(klageIds[2], true))

            job.checkMottatt()

            coVerifySequence {
                leaderElection.isLeader()
                klageJobService.hentKlagerStatusSendt()
                fiksKlageClient.hentStatusForKlageIds(klageIds)
                klageJobService.setStatusMottatt(klageIds[0])
                klageJobService.setStatusMottatt(klageIds[2])
            }
        }

    @Test
    fun `oppdaterer ingen klager naar Fiks returnerer tom statusliste`() =
        runTest {
            coEvery { fiksKlageClient.hentStatusForKlageIds(klageIds) } returns emptyList()

            job.checkMottatt()

            coVerify(exactly = 1) { fiksKlageClient.hentStatusForKlageIds(klageIds) }
            coVerify(exactly = 0) { klageJobService.setStatusMottatt(any()) }
        }

    @Test
    fun `fortsetter med neste klage dersom en statusoppdatering feiler`() =
        runTest {
            coEvery { fiksKlageClient.hentStatusForKlageIds(klageIds) } returns klageIds.map { status(it, true) }
            coEvery { klageJobService.setStatusMottatt(klageIds[0]) } throws IllegalStateException("Oppdatering feilet")

            job.checkMottatt()

            coVerifySequence {
                leaderElection.isLeader()
                klageJobService.hentKlagerStatusSendt()
                fiksKlageClient.hentStatusForKlageIds(klageIds)
                klageJobService.setStatusMottatt(klageIds[0])
                klageJobService.setStatusMottatt(klageIds[1])
                klageJobService.setStatusMottatt(klageIds[2])
            }
        }

    @Test
    fun `feil fra Fiks videreformidles uten aa oppdatere klager`() =
        runTest {
            val feil = IllegalStateException("Fiks utilgjengelig")
            coEvery { fiksKlageClient.hentStatusForKlageIds(klageIds) } throws feil

            assertThat(assertThrows<IllegalStateException> { job.checkMottatt() }).isSameAs(feil)

            coVerify(exactly = 0) { klageJobService.setStatusMottatt(any()) }
        }

    @Test
    fun `feil ved henting av sendte klager videreformidles uten oppslag hos Fiks`() =
        runTest {
            val feil = IllegalStateException("Database utilgjengelig")
            coEvery { klageJobService.hentKlagerStatusSendt() } throws feil

            assertThat(assertThrows<IllegalStateException> { job.checkMottatt() }).isSameAs(feil)

            coVerify(exactly = 0) { fiksKlageClient.hentStatusForKlageIds(any()) }
            coVerify(exactly = 0) { klageJobService.setStatusMottatt(any()) }
        }

    @Test
    fun `kansellering stopper jobben uten aa oppdatere flere klager`() =
        runTest {
            coEvery { fiksKlageClient.hentStatusForKlageIds(klageIds) } returns klageIds.map { status(it, true) }
            coEvery { klageJobService.setStatusMottatt(klageIds[0]) } coAnswers {
                currentCoroutineContext().cancel()
                throw CancellationException("Jobben stoppet")
            }

            val kjoring = launch { job.checkMottatt() }
            kjoring.join()

            assertThat(kjoring.isCancelled).isTrue()
            coVerify(exactly = 1) { klageJobService.setStatusMottatt(klageIds[0]) }
            coVerify(exactly = 0) { klageJobService.setStatusMottatt(klageIds[1]) }
            coVerify(exactly = 0) { klageJobService.setStatusMottatt(klageIds[2]) }
        }

    private fun status(
        klageId: UUID,
        levertFagsystem: Boolean,
    ) = KlageForsendelseStatus(
        digisosId = UUID.randomUUID(),
        klageId = klageId,
        levertFagsystem = levertFagsystem,
        tidspunktEpochMillis = 0,
        kommunenr = "0301",
    )
}
