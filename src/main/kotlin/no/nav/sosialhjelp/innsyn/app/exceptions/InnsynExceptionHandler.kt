package no.nav.sosialhjelp.innsyn.app.exceptions

import no.nav.sosialhjelp.api.fiks.exceptions.FiksClientException
import no.nav.sosialhjelp.api.fiks.exceptions.FiksException
import no.nav.sosialhjelp.api.fiks.exceptions.FiksNotFoundException
import no.nav.sosialhjelp.api.fiks.exceptions.FiksServerException
import no.nav.sosialhjelp.innsyn.klage.KlageAlleredeSendtException
import no.nav.sosialhjelp.innsyn.klage.KlageFinnesAlleredeException
import no.nav.sosialhjelp.innsyn.klage.KlageIkkeTilgjengeligException
import no.nav.sosialhjelp.innsyn.klage.KlageKanIkkeOpprettesException
import no.nav.sosialhjelp.innsyn.klage.KlageMottakerManglerException
import no.nav.sosialhjelp.innsyn.klage.KlageValidationException
import no.nav.sosialhjelp.innsyn.klage.VedtakNotValidException
import no.nav.sosialhjelp.innsyn.kommuneinfo.MottakUtilgjengeligException
import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.reactive.function.client.WebClientResponseException
import org.springframework.web.reactive.result.method.annotation.ResponseEntityExceptionHandler
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.ServerWebInputException
import reactor.core.publisher.Mono

@ControllerAdvice
class InnsynExceptionHandler : ResponseEntityExceptionHandler() {
    @ExceptionHandler(KlageAlleredeSendtException::class)
    fun handleKlageAlleredeSendt(e: KlageAlleredeSendtException): ResponseEntity<FrontendErrorMessage> =
        ResponseEntity(FrontendErrorMessage(FrontendErrorType.KLAGE_SUBMITTED, e.message), HttpStatus.CONFLICT)

    @ExceptionHandler(KlageKanIkkeOpprettesException::class)
    fun handleKlageKanIkkeOpprettes(e: KlageKanIkkeOpprettesException): ResponseEntity<FrontendErrorMessage> {
        val type =
            when (e.reason) {
                KlageKanIkkeOpprettesException.Reason.KLAGEFRIST_UTLOPT -> FrontendErrorType.KLAGEFRIST_UTLOPT
                KlageKanIkkeOpprettesException.Reason.IKKE_TILGJENGELIG -> FrontendErrorType.KLAGE_IKKE_TILGJENGELIG
            }
        return ResponseEntity(FrontendErrorMessage(type, e.message), HttpStatus.UNPROCESSABLE_CONTENT)
    }

    @ExceptionHandler(Throwable::class)
    fun handleAll(e: Throwable): Mono<ResponseEntity<FrontendErrorMessage>> {
        log.error(e.message, e)
        val error = FrontendErrorMessage(FrontendErrorType.UNEXPECTED_ERROR, e.message)
        return Mono.just(ResponseEntity(error, HttpStatus.INTERNAL_SERVER_ERROR))
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    override fun handleServerWebInputException(
        ex: ServerWebInputException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        exchange: ServerWebExchange,
    ): Mono<ResponseEntity<Any>> {
        log.warn(ex.message, ex)
        val error = FrontendErrorMessage(FrontendErrorType.UNEXPECTED_ERROR, ex.message)
        return Mono.just(ResponseEntity(error, HttpStatus.BAD_REQUEST))
    }

    @ExceptionHandler(FiksNotFoundException::class)
    fun handleFiksNotFoundError(e: FiksNotFoundException): ResponseEntity<FrontendErrorMessage> {
        log.warn(e.message, e)
        val error = FrontendErrorMessage(FrontendErrorType.FIKS_ERROR, "DigisosSak finnes ikke")
        return ResponseEntity(error, HttpStatus.NOT_FOUND)
    }

    @ExceptionHandler(FiksException::class)
    fun handleFiksError(e: FiksException): ResponseEntity<FrontendErrorMessage> {
        log.error("Noe feilet ved kall til Fiks", e)
        val error = FrontendErrorMessage(FrontendErrorType.FIKS_ERROR, NOE_UVENTET_FEILET)
        return ResponseEntity(error, HttpStatus.INTERNAL_SERVER_ERROR)
    }

    @ExceptionHandler(FiksClientException::class)
    fun handleFiksClientError(e: FiksClientException): ResponseEntity<FrontendErrorMessage> {
        if (e.cause is WebClientResponseException.Unauthorized) {
            log.warn("Bruker er ikke autorisert for kall mot fiks. Token har utløpt")
            return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .body(FrontendErrorMessage(FrontendErrorType.TOKEN_UTLOPT, "Token utløpt"))
        } else {
            log.error("Client-feil - ${e.message}", e)
        }
        val error = FrontendErrorMessage(FrontendErrorType.FIKS_ERROR, NOE_UVENTET_FEILET)
        return ResponseEntity(error, HttpStatus.INTERNAL_SERVER_ERROR)
    }

    @ExceptionHandler(FiksServerException::class)
    fun handleFiksServerError(e: FiksServerException): ResponseEntity<FrontendErrorMessage> {
        log.error("Server-feil - ${e.message}", e)
        val error = FrontendErrorMessage(FrontendErrorType.FIKS_ERROR, NOE_UVENTET_FEILET)
        return ResponseEntity(error, HttpStatus.INTERNAL_SERVER_ERROR)
    }

    @ExceptionHandler(NorgException::class)
    fun handleNorgError(e: NorgException): ResponseEntity<FrontendErrorMessage> {
        log.error("Noe feilet ved kall til Norg", e)
        val error = FrontendErrorMessage(FrontendErrorType.NORG_ERROR, NOE_UVENTET_FEILET)
        return ResponseEntity(error, HttpStatus.INTERNAL_SERVER_ERROR)
    }

    @ExceptionHandler(PdlException::class)
    fun handlePdlError(e: PdlException): ResponseEntity<FrontendErrorMessage> {
        log.error("Noe feilet ved kall til Pdl", e)
        val error = FrontendErrorMessage(FrontendErrorType.PDL_ERROR, NOE_UVENTET_FEILET)
        return ResponseEntity(error, HttpStatus.INTERNAL_SERVER_ERROR)
    }

    @ExceptionHandler(VirusScanException::class)
    fun handleVirusScanError(e: VirusScanException): ResponseEntity<FrontendErrorMessage> {
        log.warn("Mulig virus funnet i vedlegg", e)
        val error = FrontendErrorMessage(FrontendErrorType.FILOPPLASTING_ERROR, "Mulig virus funnet")
        return ResponseEntity(error, HttpStatus.CONTENT_TOO_LARGE)
    }

    @ExceptionHandler(OpplastingFilnavnMismatchException::class)
    fun handleOpplastingFilnavnMismatchError(e: OpplastingFilnavnMismatchException): ResponseEntity<FrontendErrorMessage> {
        log.error("Det er mismatch mellom opplastede filer og metadata", e)
        val error = FrontendErrorMessage(FrontendErrorType.FILOPPLASTING_ERROR, "Det er mismatch mellom opplastede filer og metadata")
        return ResponseEntity(error, HttpStatus.BAD_REQUEST)
    }

    @ExceptionHandler(NedlastingFilnavnMismatchException::class)
    fun handleNedlastingFilnavnMismatchError(e: NedlastingFilnavnMismatchException): ResponseEntity<FrontendErrorMessage> {
        log.error("Det er mismatch mellom nedlastede filer og metadata", e)
        val error = FrontendErrorMessage(FrontendErrorType.FIKS_ERROR, "Det er mismatch mellom nedlastede filer og metadata")
        return ResponseEntity(error, HttpStatus.INTERNAL_SERVER_ERROR)
    }

    @ExceptionHandler(TilgangskontrollException::class)
    fun handleTilgangskontrollException(e: TilgangskontrollException): ResponseEntity<FrontendErrorMessage> {
        log.error("Bruker har ikke tilgang til ressurs", e)
        val error = FrontendErrorMessage(FrontendErrorType.TILGANG_ERROR, "Ingen tilgang")
        return ResponseEntity(error, HttpStatus.FORBIDDEN)
    }

    @ExceptionHandler(NotFoundException::class)
    fun handleNotFoundException(e: NotFoundException): ResponseEntity<FrontendErrorMessage> {
        log.warn("Ressurs ikke funnet", e)
        val error = FrontendErrorMessage(FrontendErrorType.NOT_FOUND_ERROR, "Ressurs ikke funnet")
        return ResponseEntity(error, HttpStatus.NOT_FOUND)
    }

    @ExceptionHandler(MottakUtilgjengeligException::class)
    fun handleMottakUtilgjengeligException(e: MottakUtilgjengeligException): ResponseEntity<FrontendErrorMessage> {
        log.error("Kommune har deaktivert mottak", e)
        return ResponseEntity(
            FrontendErrorMessage(FrontendErrorType.UNAVAILABLE_ERROR, "Kommune har deaktivert mottak"),
            HttpStatus.SERVICE_UNAVAILABLE,
        )
    }

    @ExceptionHandler(VedtakNotValidException::class)
    fun handleNotValidVedtaksreferanseException(e: VedtakNotValidException): ResponseEntity<FrontendErrorMessage> {
        log.error("Ugyldig Vedtak: ${e.message}", e)
        return ResponseEntity(
            FrontendErrorMessage(FrontendErrorType.NOT_FOUND_ERROR, e.message),
            HttpStatus.BAD_REQUEST,
        )
    }

    @ExceptionHandler(KlageFinnesAlleredeException::class)
    fun handleKlageFinnesAllerede(e: KlageFinnesAlleredeException): ResponseEntity<FrontendErrorMessage> {
        log.warn(e.message)
        return ResponseEntity(
            FrontendErrorMessage(FrontendErrorType.KLAGE_IKKE_TILGJENGELIG, "Det finnes allerede en klage for vedtaket"),
            HttpStatus.BAD_REQUEST,
        )
    }

    @ExceptionHandler(KlageIkkeTilgjengeligException::class)
    fun handleKlageIkkeTilgjengelig(e: KlageIkkeTilgjengeligException): ResponseEntity<FrontendErrorMessage> {
        log.warn(e.message)
        return ResponseEntity(
            FrontendErrorMessage(FrontendErrorType.KLAGE_IKKE_TILGJENGELIG, "Klage er ikke tilgjengelig"),
            HttpStatus.FORBIDDEN,
        )
    }

    @ExceptionHandler(KlageMottakerManglerException::class)
    fun handleKlageMottakerMangler(e: KlageMottakerManglerException): ResponseEntity<FrontendErrorMessage> {
        log.error(e.message, e)
        return ResponseEntity(
            FrontendErrorMessage(FrontendErrorType.KLAGE_MOTTAKER_ERROR, NOE_UVENTET_FEILET),
            HttpStatus.INTERNAL_SERVER_ERROR,
        )
    }

    @ExceptionHandler(KlageValidationException::class)
    fun handleKlageValidationException(e: KlageValidationException): ResponseEntity<FrontendErrorMessage> {
        log.warn(e.message, e)
        val type =
            when (e.reason) {
                KlageValidationException.Reason.TEKST_FOR_LANG -> FrontendErrorType.KLAGE_FOR_LANG_TEKST
                KlageValidationException.Reason.MANGLER_TEKST_OG_VEDLEGG -> FrontendErrorType.KLAGE_MANGLER_TEKST_OG_VEDLEGG
                KlageValidationException.Reason.KLAGEFRIST_UTLOPT -> FrontendErrorType.KLAGEFRIST_UTLOPT
            }
        return ResponseEntity(
            FrontendErrorMessage(type, e.message),
            HttpStatus.BAD_REQUEST,
        )
    }

    companion object {
        private val log by logger()

        private const val NOE_UVENTET_FEILET = "Noe uventet feilet"
    }
}
