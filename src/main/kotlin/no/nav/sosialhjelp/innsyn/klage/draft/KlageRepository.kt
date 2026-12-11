package no.nav.sosialhjelp.innsyn.klage.draft

import no.nav.sosialhjelp.innsyn.klage.KlageAlleredeSendtException
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@Repository
class KlageRepository(
    private val jdbcClient: JdbcClient,
) {
    fun createKlageMetadata(
        digisosId: UUID,
        vedtakId: UUID,
        kommunenummer: String,
        digitalKlagefrist: LocalDateTime,
    ): UUID {
        val klageId = UUID.randomUUID()
        val created = TimestampUtil.nowInstantWithMillis().atOffset(ZoneOffset.UTC)
        val status = KlageStatus.OPPRETTET

        jdbcClient
            .sql(
                """
                INSERT INTO klage_metadata (klage_id, digisos_id, vedtak_filreferanse_id, kommunenummer, digital_klagefrist, opprettet, status)
                VALUES (:klageId, :digisosId, :vedtakFilreferanseId, :kommunenummer, :digitalKlagefrist, :opprettet, :status)
                """.trimIndent(),
            ).params(
                mapOf(
                    "klageId" to klageId,
                    "digisosId" to digisosId,
                    "vedtakFilreferanseId" to vedtakId,
                    "kommunenummer" to kommunenummer,
                    "digitalKlagefrist" to digitalKlagefrist,
                    "opprettet" to created,
                    "status" to status.name,
                ),
            ).update()

        return klageId
    }

    fun createKlage(
        klageId: UUID,
        personId: String,
    ) {
        jdbcClient
            .sql(
                """
                INSERT INTO klage (id, person_id, begrunnelse, sist_oppdatert)
                SELECT klage_id, :personId, :begrunnelse, :sistOppdatert FROM klage_metadata
                WHERE klage_id = :klageId AND status = :status
                """.trimIndent(),
            ).params(
                mapOf(
                    "klageId" to klageId,
                    "personId" to personId,
                    "begrunnelse" to null,
                    "sistOppdatert" to TimestampUtil.nowInstantWithMillis().atOffset(ZoneOffset.UTC),
                    "status" to KlageStatus.OPPRETTET.name,
                ),
            ).update()
            .also { check(it == 1) { "Klage kan bare opprettes når metadata har status OPPRETTET" } }
    }

    fun updateKlage(
        klageId: UUID,
        begrunnelse: String,
        forventedeStatuser: List<KlageStatus>,
    ): Instant {
        require(forventedeStatuser.isNotEmpty()) { "Listen over forventede statuser kan ikke være tom" }
        val sistOppdatertInstant = TimestampUtil.nowInstantWithMillis()
        val sistOppdatert = sistOppdatertInstant.atOffset(ZoneOffset.UTC)
        jdbcClient
            .sql(
                """
                UPDATE klage
                SET begrunnelse = :begrunnelse, sist_oppdatert = :sistOppdatert
                WHERE id = :klageId
                AND EXISTS (
                    SELECT 1 FROM klage_metadata
                    WHERE klage_id = :klageId AND status IN (:forventedeStatuser)
                )
                """.trimIndent(),
            ).params(
                mapOf(
                    "klageId" to klageId,
                    "begrunnelse" to begrunnelse,
                    "sistOppdatert" to sistOppdatert,
                    "forventedeStatuser" to forventedeStatuser.map { it.name },
                ),
            ).update()
            .also {
                if (it != 1 && getMetadata(klageId)?.status?.let { status -> status !in forventedeStatuser } == true) {
                    throw KlageAlleredeSendtException()
                }
                check(it == 1) { "Fant ikke klage med forventet status $forventedeStatuser som skulle oppdateres" }
            }
        return sistOppdatertInstant
    }

    fun slettBegrunnelse(klageId: UUID) {
        jdbcClient
            .sql(
                """
                DELETE FROM klage
                WHERE id = :klageId
                """.trimIndent(),
            ).params(
                mapOf(
                    "klageId" to klageId,
                ),
            ).update()
    }

    fun updateStatus(
        klageId: UUID,
        status: KlageStatus,
        forventedeStatuser: List<KlageStatus>,
    ) {
        require(forventedeStatuser.isNotEmpty()) { "Listen over forventede statuser kan ikke være tom" }
        val oppdatert =
            jdbcClient
                .sql(
                    """
                    UPDATE klage_metadata
                    SET status = :status
                    WHERE klage_id = :klageId
                    AND status IN (:forventedeStatuser)
                    """.trimIndent(),
                ).params(
                    mapOf(
                        "klageId" to klageId,
                        "status" to status.name,
                        "forventedeStatuser" to forventedeStatuser.map { it.name },
                    ),
                ).update()
        check(oppdatert == 1) { "Fant ikke klage med forventet status $forventedeStatuser som skulle få status $status" }
    }

    fun markAsSent(
        klageId: UUID,
        sendt: LocalDateTime,
        forventedeStatuser: List<KlageStatus>,
    ) {
        require(forventedeStatuser.isNotEmpty()) { "Listen over forventede statuser kan ikke være tom" }
        val oppdatert =
            jdbcClient
                .sql(
                    """
                    UPDATE klage_metadata
                    SET status = :status, sendt = :sendt
                    WHERE klage_id = :klageId
                    AND status IN (:forventedeStatuser)
                    """.trimIndent(),
                ).params(
                    mapOf(
                        "klageId" to klageId,
                        "status" to KlageStatus.SENDT.name,
                        "sendt" to sendt,
                        "forventedeStatuser" to forventedeStatuser.map { it.name },
                    ),
                ).update()
        check(oppdatert == 1) { "Fant ikke klage med forventet status $forventedeStatuser som skulle markeres sendt" }
    }

    fun getMetadata(klageId: UUID): KlageMetadata? =
        jdbcClient
            .sql("SELECT * FROM klage_metadata WHERE klage_id = :klageId")
            .param("klageId", klageId)
            .query(KlageMetadataRowMapper)
            .optional()
            .orElse(null)

    fun hentAapentUtkastForVedtak(
        digisosId: UUID,
        vedtakId: UUID,
    ): KlageMetadata? =
        jdbcClient
            .sql(
                """
                SELECT * FROM klage_metadata
                WHERE digisos_id = :digisosId AND vedtak_filreferanse_id = :vedtakId
                  AND status IN ('OPPRETTET', 'INNSENDING_FEILET')
                """.trimIndent(),
            ).param("digisosId", digisosId)
            .param("vedtakId", vedtakId)
            .query(KlageMetadataRowMapper)
            .optional()
            .orElse(null)

    fun hentMetadataForDigisosId(
        digisosId: UUID,
        statuser: List<KlageStatus>,
    ): List<KlageMetadata> =
        jdbcClient
            .sql(
                """
                SELECT * FROM klage_metadata
                WHERE digisos_id = :digisosId AND status IN (:statuser)
                ORDER BY opprettet
                """.trimIndent(),
            ).param("digisosId", digisosId)
            .param("statuser", statuser.map { it.name })
            .query(KlageMetadataRowMapper)
            .list()

    fun hentMetadataForVedtakId(vedtakId: UUID): List<KlageMetadata> =
        jdbcClient
            .sql("SELECT * FROM klage_metadata WHERE vedtak_filreferanse_id = :vedtakId ORDER BY opprettet")
            .param("vedtakId", vedtakId)
            .query(KlageMetadataRowMapper)
            .list()

    fun getKlage(klageId: UUID): Klage? =
        jdbcClient
            .sql("SELECT * FROM klage WHERE id = :id")
            .param("id", klageId)
            .query(KlageRowMapper)
            .optional()
            .orElse(null)

    fun getKlager(klageIds: List<UUID>): List<Klage> {
        if (klageIds.isEmpty()) return emptyList()
        return jdbcClient
            .sql("SELECT * FROM klage WHERE id IN (:klageIds)")
            .param("klageIds", klageIds)
            .query(KlageRowMapper)
            .list()
    }

    /** Sletter metadata. Tilhørende rad i klage slettes av ON DELETE CASCADE. */
    fun delete(klageId: UUID): Boolean =
        jdbcClient
            .sql("DELETE FROM klage_metadata WHERE klage_id = :klageId")
            .param("klageId", klageId)
            .update() > 0

    fun deleteKlage(klageId: UUID): Boolean =
        jdbcClient
            .sql("DELETE FROM klage WHERE id = :klageId")
            .param("klageId", klageId)
            .update() > 0

    fun hentKlagerSendt(): List<UUID> =
        jdbcClient
            .sql("SELECT klage_id FROM klage_metadata WHERE status = :status")
            .param("status", KlageStatus.SENDT.name)
            .query { rs, _ -> rs.getObject("klage_id", UUID::class.java) }
            .list()

    fun slettMetadataMottattEldreEnn(dato: Instant): Int =
        jdbcClient
            .sql("DELETE FROM klage_metadata WHERE status IN (:statuser) AND opprettet < :dato")
            .param("statuser", listOf(KlageStatus.MOTTATT_FSL.name, KlageStatus.MANUELT_KVITTERT_UT.name))
            .param("dato", dato.atOffset(ZoneOffset.UTC))
            .update()

    fun hentAlleKlagerOpen(): List<KlageMetadata> =
        jdbcClient
            .sql("SELECT * FROM klage_metadata WHERE status IN (:statuser)")
            .param("statuser", listOf(KlageStatus.OPPRETTET.name, KlageStatus.INNSENDING_FEILET.name))
            .query(KlageMetadataRowMapper)
            .list()

    fun slettAlleMetadata(
        klageIds: List<UUID>,
        tillatteStatuser: List<KlageStatus>,
    ): Int {
        if (klageIds.isEmpty() || tillatteStatuser.isEmpty()) return 0
        return jdbcClient
            .sql("DELETE FROM klage_metadata WHERE klage_id IN (:klageIds) AND status IN (:statuser)")
            .param("klageIds", klageIds)
            .param("statuser", tillatteStatuser.map { it.name })
            .update()
    }
}
