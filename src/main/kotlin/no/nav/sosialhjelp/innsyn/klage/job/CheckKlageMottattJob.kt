package no.nav.sosialhjelp.innsyn.klage.job

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import no.nav.sosialhjelp.innsyn.app.LeaderElection
import no.nav.sosialhjelp.innsyn.klage.fiks.FiksKlageClient
import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class CheckKlageMottattJob(
    private val leaderElection: LeaderElection,
    private val klageJobService: KlageJobService,
    private val fiksKlageClient: FiksKlageClient,
) {
    @Scheduled(cron = "0 0 * * * *", zone = "Europe/Oslo")
    suspend fun checkMottatt() {
        logger.info("Klager mottatt-jobb starter")

        if (leaderElection.isLeader()) {
            doCheckMottatt()
        }
        logger.info("Klager mottatt-jobb ferdig")
    }

    private suspend fun doCheckMottatt() {
        val klageIdsStatusSendt = klageJobService.hentKlagerStatusSendt()
        if (klageIdsStatusSendt.isEmpty()) {
            logger.info("Ingen klager med status SENDT funnet")
            return
        }

        logger.info("Fant ${klageIdsStatusSendt.size} klager med status SENDT, sjekker status mot FiksKlage")
        val statusForKlageIds = fiksKlageClient.hentStatusForKlageIds(klageIdsStatusSendt)

        statusForKlageIds.forEach { statusInfo ->
            if (statusInfo.levertFagsystem) {
                setMottattAndDeleteBegrunnelse(statusInfo.klageId)
            }
        }
    }

    private suspend fun setMottattAndDeleteBegrunnelse(klageId: UUID) {
        runCatching { klageJobService.setStatusMottatt(klageId) }
            .onFailure {
                if (it is CancellationException) {
                    currentCoroutineContext().ensureActive()
                }
                logger.error("Feil ved oppdatering av status for klageId=$klageId", it)
            }
    }

    companion object {
        private val logger by logger()
    }
}
