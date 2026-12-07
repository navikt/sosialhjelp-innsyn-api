package no.nav.sosialhjelp.innsyn.klage

import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifySequence
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import no.nav.sosialhjelp.innsyn.app.LeaderElection
import no.nav.sosialhjelp.innsyn.klage.draft.KlageMetadata
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus
import no.nav.sosialhjelp.innsyn.klage.job.DeleteKlageMetadataJob
import no.nav.sosialhjelp.innsyn.klage.job.KlageJobService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.LocalDateTime
import java.util.UUID

internal class DeleteKlageMetadataJobTest {
    private val klageJobService = mockk<KlageJobService>()
    private val leaderElection = mockk<LeaderElection>()
    private val job = DeleteKlageMetadataJob(klageJobService, leaderElection)
    private val naa = LocalDateTime.of(2026, 12, 7, 12, 0)
    private val tillatteStatuser = listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET)

    @BeforeEach
    fun setUp() {
        clearAllMocks()
        mockkObject(TimestampUtil)
        every { TimestampUtil.nowWithMillis() } returns naa
        coEvery { leaderElection.isLeader() } returns true
        coEvery { klageJobService.slettMetadataEldreEnn(any()) } returns 0
        coEvery { klageJobService.hentOpenKlager() } returns emptyList()
        coEvery { klageJobService.slettKlager(any(), tillatteStatuser) } answers { firstArg<List<UUID>>().size }
    }

    @AfterEach
    fun tearDown() = unmockkObject(TimestampUtil)

    @Test
    fun `sletter ingenting naar instansen ikke er leder`() =
        runTest {
            coEvery { leaderElection.isLeader() } returns false

            job.deleteKlageMetadata()

            coVerify(exactly = 0) { klageJobService.slettMetadataEldreEnn(any()) }
            coVerify(exactly = 0) { klageJobService.hentOpenKlager() }
            coVerify(exactly = 0) { klageJobService.slettKlager(any(), any()) }
        }

    @Test
    fun `bruker tretti dagers datogrense og haandterer tomme lister over apne klager`() =
        runTest {
            job.deleteKlageMetadata()

            coVerifySequence {
                leaderElection.isLeader()
                klageJobService.slettMetadataEldreEnn(naa.minusDays(30))
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(emptyList(), tillatteStatuser)
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(emptyList(), tillatteStatuser)
            }
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `sletter bare apne klager med klagefrist strengt for naa`(status: KlageStatus) =
        runTest {
            val utlopt = metadata(status, digitalKlagefrist = naa.minusNanos(1_000_000))
            val paaFristen = metadata(status, digitalKlagefrist = naa)
            val innenFristen = metadata(status, digitalKlagefrist = naa.plusNanos(1_000_000))
            coEvery { klageJobService.hentOpenKlager() } returnsMany
                listOf(listOf(utlopt, paaFristen, innenFristen), listOf(paaFristen, innenFristen))

            job.deleteKlageMetadata()

            coVerifySequence {
                leaderElection.isLeader()
                klageJobService.slettMetadataEldreEnn(naa.minusDays(30))
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(listOf(utlopt.klageId), tillatteStatuser)
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(emptyList(), tillatteStatuser)
            }
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `sletter bare apne klager opprettet strengt for sju dagers datogrensen`(status: KlageStatus) =
        runTest {
            val datogrense = naa.minusDays(7)
            val eldre = metadata(status, opprettet = datogrense.minusNanos(1_000_000))
            val paaGrensen = metadata(status, opprettet = datogrense)
            val nyere = metadata(status, opprettet = datogrense.plusNanos(1_000_000))
            coEvery { klageJobService.hentOpenKlager() } returns listOf(eldre, paaGrensen, nyere)

            job.deleteKlageMetadata()

            coVerifySequence {
                leaderElection.isLeader()
                klageJobService.slettMetadataEldreEnn(naa.minusDays(30))
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(emptyList(), tillatteStatuser)
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(listOf(eldre.klageId), tillatteStatuser)
            }
        }

    @Test
    fun `henter apne klager paa nytt etter sletting av utlopte klager`() =
        runTest {
            val utloptOgGammel =
                metadata(KlageStatus.OPPRETTET, digitalKlagefrist = naa.minusDays(1), opprettet = naa.minusDays(8))
            val gammel = metadata(KlageStatus.INNSENDING_FEILET, opprettet = naa.minusDays(8))
            val ny = metadata(KlageStatus.OPPRETTET)
            coEvery { klageJobService.hentOpenKlager() } returnsMany
                listOf(listOf(utloptOgGammel, gammel, ny), listOf(gammel, ny))

            job.deleteKlageMetadata()

            coVerifySequence {
                leaderElection.isLeader()
                klageJobService.slettMetadataEldreEnn(naa.minusDays(30))
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(listOf(utloptOgGammel.klageId), tillatteStatuser)
                klageJobService.hentOpenKlager()
                klageJobService.slettKlager(listOf(gammel.klageId), tillatteStatuser)
            }
        }

    @Test
    fun `feil ved sletting av gammel metadata videreformidles og stopper videre sletting`() =
        runTest {
            val feil = IllegalStateException("Sletting feilet")
            coEvery { klageJobService.slettMetadataEldreEnn(naa.minusDays(30)) } throws feil

            assertThat(assertThrows<IllegalStateException> { job.deleteKlageMetadata() }).isSameAs(feil)

            coVerify(exactly = 0) { klageJobService.hentOpenKlager() }
            coVerify(exactly = 0) { klageJobService.slettKlager(any(), any()) }
        }

    @Test
    fun `feil ved sletting av utlopte klager videreformidles og stopper aldersopprydding`() =
        runTest {
            val utlopt = metadata(KlageStatus.OPPRETTET, digitalKlagefrist = naa.minusDays(1))
            val feil = IllegalStateException("Sletting feilet")
            coEvery { klageJobService.hentOpenKlager() } returns listOf(utlopt)
            coEvery { klageJobService.slettKlager(listOf(utlopt.klageId), tillatteStatuser) } throws feil

            assertThat(assertThrows<IllegalStateException> { job.deleteKlageMetadata() }).isSameAs(feil)

            coVerify(exactly = 1) { klageJobService.hentOpenKlager() }
            coVerify(exactly = 1) { klageJobService.slettKlager(listOf(utlopt.klageId), tillatteStatuser) }
        }

    private fun metadata(
        status: KlageStatus,
        digitalKlagefrist: LocalDateTime = naa.plusDays(1),
        opprettet: LocalDateTime = naa.minusDays(1),
    ) = KlageMetadata(
        klageId = UUID.randomUUID(),
        digisosId = UUID.randomUUID(),
        vedtakFilreferanseId = UUID.randomUUID(),
        kommunenummer = "0301",
        digitalKlagefrist = digitalKlagefrist,
        opprettet = opprettet,
        sendt = null,
        status = status,
    )
}
