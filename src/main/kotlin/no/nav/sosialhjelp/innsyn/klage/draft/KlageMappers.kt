package no.nav.sosialhjelp.innsyn.klage.draft

import org.springframework.jdbc.core.RowMapper
import java.sql.ResultSet
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

object KlageMetadataRowMapper : RowMapper<KlageMetadata> {
    override fun mapRow(
        rs: ResultSet,
        rowNum: Int,
    ): KlageMetadata =
        KlageMetadata(
            klageId = rs.getObject("klage_id", UUID::class.java),
            digisosId = rs.getObject("digisos_id", UUID::class.java),
            vedtakFilreferanseId = rs.getObject("vedtak_filreferanse_id", UUID::class.java),
            kommunenummer = rs.getString("kommunenummer"),
            digitalKlagefrist = rs.getObject("digital_klagefrist", LocalDateTime::class.java),
            opprettet = rs.getObject("opprettet", OffsetDateTime::class.java).toInstant(),
            sendt = rs.getObject("sendt", LocalDateTime::class.java),
            status = KlageStatus.valueOf(rs.getString("status")),
        )
}

object KlageRowMapper : RowMapper<Klage> {
    override fun mapRow(
        rs: ResultSet,
        rowNum: Int,
    ): Klage =
        Klage(
            id = rs.getObject("id", UUID::class.java),
            personId = rs.getString("person_id"),
            begrunnelse = rs.getString("begrunnelse"),
            sistOppdatert = rs.getObject("sist_oppdatert", OffsetDateTime::class.java).toInstant(),
        )
}

fun KlageMetadata.toSqlParams(): Map<String, Any?> =
    mapOf(
        "klageId" to klageId,
        "digisosId" to digisosId,
        "vedtakFilreferanseId" to vedtakFilreferanseId,
        "kommunenummer" to kommunenummer,
        "digitalKlagefrist" to digitalKlagefrist,
        "opprettet" to opprettet.atOffset(ZoneOffset.UTC),
        "sendt" to sendt,
        "status" to status.name,
    )

fun Klage.toSqlParams(): Map<String, Any?> =
    mapOf(
        "id" to id,
        "personId" to personId,
        "begrunnelse" to begrunnelse,
        "sistOppdatert" to sistOppdatert.atOffset(ZoneOffset.UTC),
    )
