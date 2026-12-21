package no.nav.sosialhjelp.innsyn.digisossak.utbetalinger2

import io.getunleash.Unleash
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.Utbetaling
import no.nav.sosialhjelp.digisos.hendelser.domain.UtbetalingsStatus
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Instant

class UtbetalingerServiceTest {
    private val fiksService = mockk<FiksService>()
    private val innsynFoldService = mockk<InnsynFoldService>()
    private val unleash = mockk<Unleash>()
    private val meterRegistry = SimpleMeterRegistry()
    private val service = UtbetalingerService(fiksService, innsynFoldService, unleash, meterRegistry)

    private fun sak(
        id: String,
        kommune: String,
    ) = mockk<DigisosSak>(relaxed = true) {
        every { fiksDigisosId } returns id
        every { kommunenummer } returns kommune
    }

    private fun utbetaling(referanse: String): Utbetaling =
        mockk {
            every { this@mockk.referanse } returns referanse
            every { status } returns UtbetalingsStatus.UTBETALT
            every { utbetalingsDato } returns LocalDate(2026, 1, 1)
            every { sistEndret } returns Instant.fromEpochMilliseconds(0)
        }

    private fun model(
        id: String,
        vararg utbetalinger: Utbetaling,
    ): FoldResult {
        val soknad: Soknad = mockk()
        val result: FoldResult = mockk()
        every { soknad.fiksDigisosId } returns id
        every { soknad.saker } returns emptyList()
        every { soknad.utbetalingerUtenSak } returns utbetalinger.toList()
        every { result.soknad } returns soknad
        return result
    }

    private fun counter(kommune: String) = meterRegistry.counter("innsyn_utbetalinger_hentet_total", "kommunenummer", kommune).count()

    @Test
    fun `teller utbetalinger per kommune i bulk og uten bulk`() {
        listOf(true, false).forEach { bulk ->
            val a = sak("a", "0301")
            val b = sak("b", "1103")
            val ma = model("a", utbetaling("1"), utbetaling("2"))
            val mb = model("b", utbetaling("3"))
            coEvery { fiksService.getAllSoknader() } returns listOf(a, b)
            every { unleash.isEnabled(any<String>()) } returns bulk
            coEvery { innsynFoldService.foldUtbetalingerBulk(any()) } returns listOf(a to ma, b to mb)
            coEvery { innsynFoldService.foldUtbetalinger(a) } returns ma
            coEvery { innsynFoldService.foldUtbetalinger(b) } returns mb

            val before0301 = counter("0301")
            val before1103 = counter("1103")
            runBlocking { service.hentUtbetalinger() }

            assertEquals(2.0, counter("0301") - before0301)
            assertEquals(1.0, counter("1103") - before1103)
        }
    }

    @Test
    fun `samme referanse i flere saker telles en gang`() {
        val a = sak("a", "0301")
        val b = sak("b", "1103")
        val ma = model("a", utbetaling("1"))
        val mb = model("b", utbetaling("1"))
        coEvery { fiksService.getAllSoknader() } returns listOf(a, b)
        every { unleash.isEnabled(any<String>()) } returns true
        coEvery { innsynFoldService.foldUtbetalingerBulk(any()) } returns listOf(a to ma, b to mb)

        runBlocking { service.hentUtbetalinger() }

        assertEquals(1.0, counter("0301") + counter("1103"))
    }
}
