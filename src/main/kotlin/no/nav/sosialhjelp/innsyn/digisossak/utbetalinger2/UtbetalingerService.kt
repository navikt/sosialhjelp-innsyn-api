package no.nav.sosialhjelp.innsyn.digisossak.utbetalinger2

import io.getunleash.Unleash
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.Utbetaling
import no.nav.sosialhjelp.digisos.hendelser.domain.UtbetalingsStatus
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.digisossak.saksstatus.DEFAULT_SAK_TITTEL
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.utils.logger
import no.nav.sosialhjelp.innsyn.utils.unixToLocalDateTime
import org.springframework.stereotype.Service
import java.time.LocalDateTime

data class SoknadRef(
    val fiksDigisosId: String,
    val soknadTittel: String,
    val datoSendt: LocalDateTime?,
)

data class UtbetalingMedSoknader(
    val utbetaling: Utbetaling,
    val tilknyttedeSoknader: List<SoknadRef>,
)

private data class SoknadMedUtbetalinger(
    val soknadRef: SoknadRef,
    val utbetalinger: List<Utbetaling>,
)

@Service("UtbetalingService2")
class UtbetalingerService(
    private val fiksService: FiksService,
    private val innsynFoldService: InnsynFoldService,
    private val unleash: Unleash,
    private val meterRegistry: MeterRegistry,
) {
    private val log by logger()

    suspend fun hentUtbetalinger(): List<UtbetalingMedSoknader> {
        val digisosSaker = fiksService.getAllSoknader()
        if (digisosSaker.isEmpty()) {
            log.info("Fant ingen søknader for bruker")
            return emptyList()
        }

        val newBulkApiEnabled = unleash.isEnabled("sosialhjelp.innsyn.fiks.bulk")
        val foldedeSoknader =
            if (newBulkApiEnabled) {
                innsynFoldService.foldUtbetalingerBulk(digisosSaker)
            } else {
                coroutineScope {
                    digisosSaker
                        .map { digisosSak -> async { digisosSak to innsynFoldService.foldUtbetalinger(digisosSak) } }
                        .awaitAll()
                }
            }
        val soknader =
            foldedeSoknader.map { (digisosSak, result) ->
                val soknad = result.soknad
                val utbetalinger =
                    (soknad.saker.flatMap { it.utbetalinger } + soknad.utbetalingerUtenSak)
                        .sortedBy { it.sistEndret }
                        .filter { it.status != UtbetalingsStatus.ANNULLERT }
                        .filter { it.utbetalingsDato != null || it.forfallsDato != null }
                val datoSendt = digisosSak.originalSoknadNAV?.timestampSendt?.takeIf { it != 0L }?.let { unixToLocalDateTime(it) }
                val tittel =
                    soknad.saker.filter { it.saksStatus != SaksStatus.FEILREGISTRERT }.joinToString {
                        it.tittel
                            ?: DEFAULT_SAK_TITTEL
                    }
                SoknadMedUtbetalinger(SoknadRef(soknad.fiksDigisosId, tittel, datoSendt), utbetalinger)
            }
        val soknaderPerReferanse: Map<String, List<SoknadRef>> =
            soknader
                .flatMap { soknad -> soknad.utbetalinger.map { it.referanse to soknad.soknadRef } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, list) -> list.distinctBy { it.fiksDigisosId } }

        val result =
            soknader
                .flatMap { soknad ->
                    soknad.utbetalinger.map { utbetaling ->
                        UtbetalingMedSoknader(
                            utbetaling = utbetaling,
                            tilknyttedeSoknader =
                                soknaderPerReferanse[utbetaling.referanse] ?: listOf(soknad.soknadRef),
                        )
                    }
                }.distinctBy { it.utbetaling.referanse }

        val kommunePerSak = digisosSaker.associate { it.fiksDigisosId to it.kommunenummer }
        result
            .groupingBy { kommunePerSak[it.tilknyttedeSoknader.first().fiksDigisosId] ?: "ukjent" }
            .eachCount()
            .forEach { (kommunenummer, antall) ->
                meterRegistry
                    .counter("innsyn_utbetalinger_hentet_total", "kommunenummer", kommunenummer)
                    .increment(antall.toDouble())
            }
        return result
    }
}
