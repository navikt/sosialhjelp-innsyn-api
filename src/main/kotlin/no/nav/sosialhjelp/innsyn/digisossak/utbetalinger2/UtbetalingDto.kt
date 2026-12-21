package no.nav.sosialhjelp.innsyn.digisossak.utbetalinger2

import com.fasterxml.jackson.annotation.JsonFormat
import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.datetime.toJavaLocalDate
import no.nav.sosialhjelp.digisos.hendelser.domain.Utbetaling
import no.nav.sosialhjelp.digisos.hendelser.domain.belopAsBigDecimal
import no.nav.sosialhjelp.innsyn.domain.UtbetalingsStatus
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

private const val UTBETALING_DEFAULT_TITTEL = "default_utbetaling_tittel"

data class UtbetalingDto(
    val referanse: String,
    val tittel: String,
    val belop: BigDecimal,
    @param:JsonFormat(pattern = "yyyy-MM-dd")
    val utbetalingsdato: LocalDate?,
    @param:JsonFormat(pattern = "yyyy-MM-dd")
    val forfallsdato: LocalDate?,
    val status: UtbetalingsStatus,
    val fiksDigisosId: String,
    @param:JsonFormat(pattern = "yyyy-MM-dd")
    val fom: LocalDate?,
    @param:JsonFormat(pattern = "yyyy-MM-dd")
    val tom: LocalDate?,
    val mottaker: String?,
    val annenMottaker: Boolean,
    @param:Schema(pattern = "^[0-9]{11}$")
    val kontonummer: String?,
    val utbetalingsmetode: String?,
    val tilknyttedeSoknader: List<TilknyttetSoknadDto> = emptyList(),
)

data class TilknyttetSoknadDto(
    val fiksDigisosId: String,
    val soknadTittel: String,
    val datoSendt: LocalDateTime?,
)

fun Utbetaling.toDto(
    fiksDigisosId: String,
    tilknyttedeSoknader: List<TilknyttetSoknadDto> = emptyList(),
) = UtbetalingDto(
    referanse = this.referanse,
    tittel = this.beskrivelse ?: UTBETALING_DEFAULT_TITTEL,
    belop = this.belopAsBigDecimal,
    utbetalingsdato = this.utbetalingsDato?.toJavaLocalDate(),
    forfallsdato = this.forfallsDato?.toJavaLocalDate(),
    status = UtbetalingsStatus.valueOf(this.status.name),
    fiksDigisosId = fiksDigisosId,
    fom = this.fom?.toJavaLocalDate(),
    tom = this.tom?.toJavaLocalDate(),
    mottaker = this.mottaker,
    annenMottaker = this.annenMottaker,
    kontonummer = this.kontonummer,
    utbetalingsmetode = this.utbetalingsmetode,
    tilknyttedeSoknader = tilknyttedeSoknader,
)

fun UtbetalingMedSoknader.toDto() =
    utbetaling.toDto(
        fiksDigisosId = tilknyttedeSoknader.first().fiksDigisosId,
        tilknyttedeSoknader = tilknyttedeSoknader.map { TilknyttetSoknadDto(it.fiksDigisosId, it.soknadTittel, it.datoSendt) },
    )
