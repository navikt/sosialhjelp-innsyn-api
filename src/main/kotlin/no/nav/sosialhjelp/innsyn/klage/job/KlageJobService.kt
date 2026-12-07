package no.nav.sosialhjelp.innsyn.klage.job

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.nav.sosialhjelp.innsyn.klage.draft.KlageMetadata
import no.nav.sosialhjelp.innsyn.klage.draft.KlageRepository
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime
import java.util.UUID

interface KlageJobService {
    suspend fun hentOpenKlager(): List<KlageMetadata>

    suspend fun hentKlagerStatusSendt(): List<UUID>

    suspend fun setStatusMottatt(klageId: UUID)

    suspend fun avsluttKlage(
        klageId: UUID,
        status: KlageStatus,
    )

    suspend fun slettMetadataEldreEnn(dato: LocalDateTime): Int

    suspend fun slettKlager(
        klageIds: List<UUID>,
        tillatteStatuser: List<KlageStatus>,
    ): Int
}

@Service
class KlageJobServiceImpl(
    private val transactionTemplate: TransactionTemplate,
    private val klageRepository: KlageRepository,
) : KlageJobService {
    override suspend fun hentOpenKlager(): List<KlageMetadata> = klageRepository.hentAlleKlagerOpen()

    override suspend fun hentKlagerStatusSendt(): List<UUID> = runQuery { klageRepository.hentKlagerSendt() }

    override suspend fun setStatusMottatt(klageId: UUID) = avsluttKlage(klageId, KlageStatus.MOTTATT_FSL)

    override suspend fun avsluttKlage(
        klageId: UUID,
        status: KlageStatus,
    ) {
        require(status.erAvsluttet) { "Klage kan bare avsluttes med status MOTTATT_FSL eller MANUELT_KVITTERT_UT" }
        runInTransaction {
            klageRepository.updateStatus(klageId, status, listOf(KlageStatus.SENDT, status))
            klageRepository.deleteKlage(klageId)
        }
    }

    override suspend fun slettMetadataEldreEnn(dato: LocalDateTime): Int =
        runQuery {
            klageRepository.slettMetadataMottattEldreEnn(dato)
        }

    override suspend fun slettKlager(
        klageIds: List<UUID>,
        tillatteStatuser: List<KlageStatus>,
    ): Int = klageRepository.slettAlleMetadata(klageIds, tillatteStatuser)

    private suspend fun <T> runInTransaction(block: () -> T): T =
        withContext(Dispatchers.IO) {
            transactionTemplate.execute { block.invoke() } ?: error("Transaksjon feilet")
        }

    private suspend fun <T> runQuery(block: () -> T): T = withContext(Dispatchers.IO) { block.invoke() }
}
