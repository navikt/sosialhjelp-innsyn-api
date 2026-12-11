package no.nav.sosialhjelp.innsyn.klage.job

import no.nav.sosialhjelp.innsyn.app.LeaderElection
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus
import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class DeleteKlageMetadataJob(
    private val klageJobService: KlageJobService,
    private val leaderElection: LeaderElection,
) {
    @Scheduled(cron = "0 0 0 * * *", zone = "Europe/Oslo")
    suspend fun deleteKlageMetadata() {
        if (leaderElection.isLeader()) {
            logger.info("Starter jobb for sletting av klage-metadata eldre enn $ANTALL_DAGER_KLAGE_SENDT dager")

            deleteKlageMetadataEldreEnn(TimestampUtil.nowInstantWithMillis().minus(ANTALL_DAGER_KLAGE_SENDT, ChronoUnit.DAYS))
            deleteKlageMetadataEldreEnnKlageFrist()
            deleteKlageUnderArbeidEldreEnn(TimestampUtil.nowInstantWithMillis().minus(ANTALL_DAGER_MELLOMLAGRING, ChronoUnit.DAYS))

            logger.info("Ferdig med jobb for sletting av klage-metadata eldre enn $ANTALL_DAGER_KLAGE_SENDT dager")
        }
    }

    private suspend fun deleteKlageMetadataEldreEnn(dato: Instant) {
        klageJobService
            .slettMetadataEldreEnn(dato)
            .also { antall ->
                logger.info("Slettet $antall klage-metadata eldre enn $ANTALL_DAGER_KLAGE_SENDT dager")
            }
    }

    private suspend fun deleteKlageMetadataEldreEnnKlageFrist() {
        klageJobService
            .hentOpenKlager()
            .filter { open -> TimestampUtil.nowWithMillis() > open.digitalKlagefrist }
            .also { fristPassert ->
                klageJobService.slettKlager(
                    fristPassert.map { it.klageId },
                    listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET),
                )
            }.also { fristPassert ->
                logger.info("Slettet $fristPassert klage-metadata med frist passert")
            }
    }

    private suspend fun deleteKlageUnderArbeidEldreEnn(dato: Instant) {
        klageJobService
            .hentOpenKlager()
            .filter { open -> open.opprettet < dato }
            .also { underArbeidEldreEnn ->
                klageJobService.slettKlager(
                    underArbeidEldreEnn.map { it.klageId },
                    listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET),
                )
            }.also { underArbeidEldreEnn ->
                logger.info("Slettet $underArbeidEldreEnn klage-metadata under arbeid eldre enn $ANTALL_DAGER_MELLOMLAGRING dager")
            }
    }

    companion object {
        private val logger by logger()

        // Antall dager vi tar vare på metadata for sendte klager
        private const val ANTALL_DAGER_KLAGE_SENDT = 30L

        // antall dager en klage kan være under arbeid
        private const val ANTALL_DAGER_MELLOMLAGRING = 7L
    }
}
