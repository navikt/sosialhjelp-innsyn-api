package no.nav.sosialhjelp.innsyn.klage.job

import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class DeleteKlageMetadataJob(
    private val klageJobService: KlageJobService,
) {
    @Scheduled(cron = "0 0 0 * * *", zone = "Europe/Oslo")
    suspend fun deleteKlageMetadata() {
        logger.info("Starter jobb for sletting av klage-metadata eldre enn $ANTALL_DAGER_LAGRET dager")

        val dato = TimestampUtil.nowWithMillis().minusDays(ANTALL_DAGER_LAGRET)
        klageJobService
            .slettMetadataEldreEnn(dato)
            .also { logger.info("Slettet $it klage-metadata eldre enn $ANTALL_DAGER_LAGRET dager") }

        logger.info("Ferdig med jobb for sletting av klage-metadata eldre enn $ANTALL_DAGER_LAGRET dager")
    }

    companion object {
        private val logger by logger()

        private const val ANTALL_DAGER_LAGRET = 30L
    }
}
