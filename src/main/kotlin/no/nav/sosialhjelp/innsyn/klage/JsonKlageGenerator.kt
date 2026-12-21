package no.nav.sosialhjelp.innsyn.klage

import kotlinx.datetime.toJavaLocalDate
import no.nav.sbl.soknadsosialhjelp.klage.JsonAutentisering
import no.nav.sbl.soknadsosialhjelp.klage.JsonBegrunnelse
import no.nav.sbl.soknadsosialhjelp.klage.JsonKlage
import no.nav.sbl.soknadsosialhjelp.klage.JsonVedtakReferanse
import no.nav.sbl.soknadsosialhjelp.soknad.JsonSoknadsmottaker
import no.nav.sbl.soknadsosialhjelp.soknad.common.JsonKildeBruker
import no.nav.sbl.soknadsosialhjelp.soknad.personalia.JsonPersonIdentifikator
import no.nav.sbl.soknadsosialhjelp.soknad.personalia.JsonSokernavn
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.Vedtak
import no.nav.sosialhjelp.innsyn.app.token.TokenUtils.getUserIdFromToken
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil.convertToOffsetDateTimeUTCString
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil.nowWithMillis
import no.nav.sosialhjelp.innsyn.pdl.PdlService
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.uuid.toJavaUuid

private const val ZONE_STRING = "Europe/Oslo"
private const val KLAGEFRIST_UKER = 4L

@Component
class JsonKlageGenerator(
    private val fiksService: FiksService,
    private val innsynFoldService: InnsynFoldService,
    private val pdlService: PdlService,
) {
    suspend fun generateJsonKlage(
        input: KlageInput,
        fiksDigisosId: UUID,
    ): JsonKlage {
        val digisosSak = fiksService.getSoknad(fiksDigisosId.toString())
        val innsynfilModel = innsynFoldService.fold(digisosSak).soknad
        val vedtak = innsynfilModel.findVedtakForReferanse(input.vedtakId)
        val vedtaksreferanse =
            vedtak.vedtaksreferanse?.takeIf { it.isNotBlank() }
                ?: throw KlageIkkeTilgjengeligException("Vedtak mangler vedtaksreferanse")
        if (!erInnenforKlagefrist(vedtak.dato.toJavaLocalDate(), LocalDate.now(ZoneId.of(ZONE_STRING)))) {
            throw KlageValidationException("Klagefristen for vedtaket er utløpt", KlageValidationException.Reason.KLAGEFRIST_UTLOPT)
        }

        return JsonKlage(
            klageId = input.klageId.toString(),
            vedtakReferanse =
                JsonVedtakReferanse(
                    filreferanseId = vedtak.dokument.id.toString(),
                    referanse = vedtaksreferanse,
                ),
            digisosId = fiksDigisosId.toString(),
            innsendingstidspunkt = createInnsendingstidspunktString(),
            begrunnelse = input.createKlageBegrunnelse(),
            personIdentifikator = createJsonPersonIdentifikator(),
            navn = createJsonSokernavn(),
            mottaker =
                createSoknadsmottaker(
                    digisosSak.kommunenummer(),
                    innsynfilModel.mottaker?.enhetsnummer,
                    innsynFoldService.mottakerNavn(innsynfilModel),
                ),
            autentisering = createJsonAutentisering(),
        )
    }

    private suspend fun createJsonSokernavn(): JsonSokernavn =
        pdlService
            .getNavn(getUserIdFromToken())
            .let {
                JsonSokernavn(
                    kilde = JsonSokernavn.Kilde.SYSTEM,
                    fornavn = it.fornavn,
                    mellomnavn = it.mellomnavn ?: "",
                    etternavn = it.etternavn,
                )
            }
}

private fun DigisosSak.kommunenummer(): String {
    if (this.kommunenummer.isBlank()) throw KlageMottakerManglerException("Kommunenummer for mottaker mangler")
    return this.kommunenummer
}

private fun createSoknadsmottaker(
    kommunenummer: String,
    enhetsnummer: String?,
    navn: String?,
): JsonSoknadsmottaker =
    JsonSoknadsmottaker(
        navEnhetsnavn = navn,
        enhetsnummer =
            enhetsnummer.also {
                if (it.isNullOrBlank()) {
                    throw KlageMottakerManglerException(
                        "Enhetsnummer for mottaker mangler",
                    )
                }
            },
        kommunenummer = kommunenummer,
    )

private suspend fun createJsonPersonIdentifikator() =
    JsonPersonIdentifikator(
        kilde = JsonPersonIdentifikator.Kilde.SYSTEM,
        verdi = getUserIdFromToken(),
    )

private fun createJsonAutentisering() =
    JsonAutentisering(
        // TODO Denne må settes fra informasjon i token
        autentiseringsTidspunkt = convertToOffsetDateTimeUTCString(nowWithMillis()),
        autentisertDigitalt = true,
    )

private fun createInnsendingstidspunktString(): String = convertToOffsetDateTimeUTCString(nowWithMillis())

internal fun erInnenforKlagefrist(
    vedtaksdato: LocalDate,
    idag: LocalDate,
): Boolean = !idag.isAfter(vedtaksdato.plusWeeks(KLAGEFRIST_UKER))

private fun Soknad.findVedtakForReferanse(vedtakFilreferanseId: UUID): Vedtak =
    (saker.flatMap { it.vedtak } + vedtakUtenSak).find { it.dokument.id.toJavaUuid() == vedtakFilreferanseId }
        ?: throw VedtakNotValidException("Fant ikke vedtak med vedtaksreferanse $vedtakFilreferanseId")

private fun KlageInput.createKlageBegrunnelse(): JsonBegrunnelse = JsonBegrunnelse(kilde = JsonKildeBruker.BRUKER, klageTekst = tekst)

object TimestampUtil {
    private const val TIMESTAMP_REGEX = "^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9]*Z$"
    private const val MILLISECOND = 1000000L

    fun nowWithMillis(): LocalDateTime = ZonedDateTime.now(ZoneId.of(ZONE_STRING)).toLocalDateTime().truncatedTo(ChronoUnit.MILLIS)

    fun convertToOffsetDateTimeUTCString(localDateTime: LocalDateTime) = localDateTime.toUTCTimestampStringWithMillis()

    fun epochMillisToLocalDateTime(epochMillis: Long): LocalDateTime = convertInstantToLocalDateTime(Instant.ofEpochMilli(epochMillis))

    fun convertInstantToLocalDateTime(instant: Instant): LocalDateTime = LocalDateTime.ofInstant(instant, ZoneId.of(ZONE_STRING))

    private fun validateTimestamp(timestampString: String) {
        if (!Regex(TIMESTAMP_REGEX).matches(timestampString)) error("Tidspunkt $timestampString matcher ikke formatet")
    }

    // I Json-strukturen skal tidspunkt være UTC med 3 desimaler
    private fun LocalDateTime.toUTCTimestampStringWithMillis(): String =
        this
            .let { if (it.nano < MILLISECOND) it.plusNanos(MILLISECOND) else it }
            .atZone(ZoneId.of(ZONE_STRING))
            .withZoneSameInstant(ZoneOffset.UTC)
            .toOffsetDateTime()
            .truncatedTo(ChronoUnit.MILLIS)
            .toString()
            .also { validateTimestamp(it) }
}

data class VedtakNotValidException(
    override val message: String,
) : RuntimeException(message)
