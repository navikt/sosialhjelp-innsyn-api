package no.nav.sosialhjelp.innsyn.klage

import no.nav.sbl.soknadsosialhjelp.klage.JsonAutentisering
import no.nav.sbl.soknadsosialhjelp.klage.JsonBegrunnelse
import no.nav.sbl.soknadsosialhjelp.klage.JsonKlage
import no.nav.sbl.soknadsosialhjelp.klage.JsonVedtakReferanse
import no.nav.sbl.soknadsosialhjelp.soknad.JsonSoknadsmottaker
import no.nav.sbl.soknadsosialhjelp.soknad.common.JsonKildeBruker
import no.nav.sbl.soknadsosialhjelp.soknad.personalia.JsonPersonIdentifikator
import no.nav.sbl.soknadsosialhjelp.soknad.personalia.JsonSokernavn
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.innsyn.app.token.TokenUtils.getUserIdFromToken
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.Sak
import no.nav.sosialhjelp.innsyn.domain.Soknadsmottaker
import no.nav.sosialhjelp.innsyn.domain.Vedtak
import no.nav.sosialhjelp.innsyn.event.EventService
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil.convertToOffsetDateTimeUTCString
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil.nowWithMillis
import no.nav.sosialhjelp.innsyn.klage.draft.Klage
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

private const val ZONE_STRING = "Europe/Oslo"
internal const val KLAGEFRIST_UKER = 4L

@Component
class JsonKlageGenerator(
    private val fiksService: FiksService,
    private val eventService: EventService,
    private val pdlService: PdlService,
) {
    @Deprecated("Bruk generateJsonKlage med Klage og VedtakId i stedet")
    suspend fun generateJsonKlage(
        input: KlageInput,
        fiksDigisosId: UUID,
    ): JsonKlage {
        val digisosSak = fiksService.getSoknad(fiksDigisosId.toString())
        val innsynfilModel = eventService.createModel(digisosSak)
        val vedtak = innsynfilModel.saker.findVedtakForReferanse(input.vedtakId)
        val vedtaksreferanse =
            vedtak.nySakReferanse?.takeIf { it.isNotBlank() }
                ?: throw KlageIkkeTilgjengeligException("Vedtak mangler vedtaksreferanse")
        if (!erInnenforKlagefrist(vedtak.dato, LocalDate.now(ZoneId.of(ZONE_STRING)))) {
            throw KlageValidationException("Klagefristen for vedtaket er utløpt", KlageValidationException.Reason.KLAGEFRIST_UTLOPT)
        }

        return JsonKlage(
            klageId = input.klageId.toString(),
            vedtakReferanse =
                JsonVedtakReferanse(
                    filreferanseId = vedtak.id,
                    referanse = vedtaksreferanse,
                ),
            digisosId = fiksDigisosId.toString(),
            innsendingstidspunkt = createInnsendingstidspunktString(),
            begrunnelse = input.toJsonBegrunnelse(),
            personIdentifikator = createJsonPersonIdentifikator(),
            navn = createJsonSokernavn(),
            mottaker = innsynfilModel.soknadsmottaker.createSoknadsmottaker(digisosSak.kommunenummer()),
            autentisering = createJsonAutentisering(),
        )
    }

    suspend fun generateJsonKlage(
        klage: Klage,
        vedtakId: UUID,
        fiksDigisosId: UUID,
    ): JsonKlage {
        val digisosSak = fiksService.getSoknad(fiksDigisosId.toString())
        val innsynfilModel = eventService.createModel(digisosSak)
        val vedtak = innsynfilModel.saker.findVedtakForReferanse(vedtakId)
        val vedtaksreferanse =
            vedtak.nySakReferanse?.takeIf { it.isNotBlank() }
                ?: throw KlageIkkeTilgjengeligException("Vedtak mangler vedtaksreferanse")
        if (!erInnenforKlagefrist(vedtak.dato, LocalDate.now(ZoneId.of(ZONE_STRING)))) {
            throw KlageValidationException("Klagefristen for vedtaket er utløpt", KlageValidationException.Reason.KLAGEFRIST_UTLOPT)
        }

        return JsonKlage(
            klageId = klage.id.toString(),
            vedtakReferanse =
                JsonVedtakReferanse(
                    filreferanseId = vedtak.id,
                    referanse = vedtaksreferanse,
                ),
            digisosId = fiksDigisosId.toString(),
            innsendingstidspunkt = createInnsendingstidspunktString(),
            begrunnelse = klage.toJsonBegrunnelse(),
            personIdentifikator = createJsonPersonIdentifikator(),
            navn = createJsonSokernavn(),
            mottaker = innsynfilModel.soknadsmottaker.createSoknadsmottaker(digisosSak.kommunenummer()),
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

private fun Soknadsmottaker?.createSoknadsmottaker(kommunenummer: String): JsonSoknadsmottaker =
    JsonSoknadsmottaker(
        navEnhetsnavn = this?.navEnhetsnavn,
        enhetsnummer =
            this?.navEnhetsnummer.also { if (it.isNullOrBlank()) throw KlageMottakerManglerException("Enhetsnummer for mottaker mangler") },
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

private fun MutableList<Sak>.findVedtakForReferanse(vedtakFilreferanseId: UUID): Vedtak =
    flatMap { it.vedtak }.find { it.id == vedtakFilreferanseId.toString() }
        ?: throw VedtakNotValidException("Fant ikke vedtak med vedtaksreferanse $vedtakFilreferanseId")

private fun Klage.toJsonBegrunnelse(): JsonBegrunnelse = JsonBegrunnelse(kilde = JsonKildeBruker.BRUKER, klageTekst = begrunnelse ?: "")

private fun KlageInput.toJsonBegrunnelse(): JsonBegrunnelse = JsonBegrunnelse(kilde = JsonKildeBruker.BRUKER, klageTekst = tekst)

object TimestampUtil {
    private const val TIMESTAMP_REGEX = "^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9]*Z$"
    private const val MILLISECOND = 1000000L

    fun nowWithMillis(): LocalDateTime = ZonedDateTime.now(ZoneId.of(ZONE_STRING)).toLocalDateTime().truncatedTo(ChronoUnit.MILLIS)

    fun nowInstantWithMillis(): Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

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
