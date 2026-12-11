package no.nav.sosialhjelp.innsyn.klage.draft

import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID

data class KlageMetadata(
    val klageId: UUID,
    val digisosId: UUID,
    val vedtakFilreferanseId: UUID,
    val kommunenummer: String,
    val digitalKlagefrist: LocalDateTime,
    val opprettet: Instant,
    val sendt: LocalDateTime?,
    val status: KlageStatus,
) {
    init {
        if (status == KlageStatus.SENDT || status == KlageStatus.MOTTATT_FSL || status == KlageStatus.MANUELT_KVITTERT_UT) {
            requireNotNull(sendt) { "Sendt-tidspunkt må være satt når status er $status" }
        }
    }
}

data class Klage(
    val id: UUID,
    val personId: String,
    val begrunnelse: String?,
    val sistOppdatert: Instant,
)

enum class KlageStatus {
    OPPRETTET,
    INNSENDING_FEILET,
    SENDT,
    MOTTATT_FSL,
    MANUELT_KVITTERT_UT,
    ;

    val erAvsluttet: Boolean
        get() = this == MOTTATT_FSL || this == MANUELT_KVITTERT_UT
}
