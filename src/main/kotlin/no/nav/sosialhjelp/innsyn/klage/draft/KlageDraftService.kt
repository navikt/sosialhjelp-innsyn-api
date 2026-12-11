package no.nav.sosialhjelp.innsyn.klage.draft

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.nav.sosialhjelp.innsyn.app.exceptions.NotFoundException
import no.nav.sosialhjelp.innsyn.app.exceptions.TilgangskontrollException
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.event.EventService
import no.nav.sosialhjelp.innsyn.klage.KLAGEFRIST_UKER
import no.nav.sosialhjelp.innsyn.klage.KlageAlleredeSendtException
import no.nav.sosialhjelp.innsyn.klage.KlageKanIkkeOpprettesException
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import no.nav.sosialhjelp.innsyn.klage.VedtakNotValidException
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus.INNSENDING_FEILET
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus.OPPRETTET
import no.nav.sosialhjelp.innsyn.klage.erInnenforKlagefrist
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.LocalTime
import java.util.UUID
import no.nav.sosialhjelp.innsyn.app.token.TokenUtils.getUserIdFromToken as personId

interface KlageDraftService {
    suspend fun validerVedtakForKlage(
        digisosId: UUID,
        vedtakId: UUID,
    )

    suspend fun hasSubmittedKlage(
        digisosId: UUID,
        vedtakId: UUID,
    ): Boolean

    suspend fun createKlage(
        digisosId: UUID,
        vedtakId: UUID,
    ): Pair<KlageMetadata, Klage>

    suspend fun getDraftForVedtak(
        digisosId: UUID,
        vedtakId: UUID,
    ): Pair<KlageMetadata, Klage>?

    suspend fun getDraft(
        klageId: UUID,
        digisosId: UUID,
    ): Pair<KlageMetadata, Klage>?

    suspend fun getOpenDrafts(digisosId: UUID): List<KlageMetadata>

    suspend fun updateDraft(
        klageId: UUID,
        digisosId: UUID,
        begrunnelse: String,
    ): Instant

    suspend fun deleteDraft(
        klageId: UUID,
        digisosId: UUID,
    )

    suspend fun setStatusSendt(
        klageId: UUID,
        digisosId: UUID,
    )

    suspend fun setStatusFeilet(
        klageId: UUID,
        digisosId: UUID,
    )
}

@Service
class KlageDraftServiceImpl(
    private val fiksService: FiksService,
    private val eventService: EventService,
    private val klageRepository: KlageRepository,
    private val transactionTemplate: TransactionTemplate,
) : KlageDraftService {
    override suspend fun validerVedtakForKlage(
        digisosId: UUID,
        vedtakId: UUID,
    ) {
        val model = eventService.createModel(fiksService.getSoknad(digisosId.toString()))
        val vedtak = model.saker.flatMap { it.vedtak }.find { it.id == vedtakId.toString() }
        if (vedtak == null || vedtak.nySakReferanse.isNullOrBlank()) {
            throw KlageKanIkkeOpprettesException(KlageKanIkkeOpprettesException.Reason.IKKE_TILGJENGELIG)
        }
        if (!erInnenforKlagefrist(vedtak.dato, TimestampUtil.nowWithMillis().toLocalDate())) {
            throw KlageKanIkkeOpprettesException(KlageKanIkkeOpprettesException.Reason.KLAGEFRIST_UTLOPT)
        }
    }

    override suspend fun hasSubmittedKlage(
        digisosId: UUID,
        vedtakId: UUID,
    ): Boolean =
        runQuery {
            klageRepository.hentMetadataForVedtakId(vedtakId).any {
                it.digisosId == digisosId && it.status !in listOf(OPPRETTET, INNSENDING_FEILET)
            }
        }

    override suspend fun createKlage(
        digisosId: UUID,
        vedtakId: UUID,
    ): Pair<KlageMetadata, Klage> {
        val digisosSak = fiksService.getSoknad(digisosId.toString())
        val model = eventService.createModel(digisosSak)
        val vedtak =
            model.saker.flatMap { it.vedtak }.find { it.id == vedtakId.toString() }
                ?: throw VedtakNotValidException("Fant ikke vedtak med vedtaksreferanse $vedtakId")
        val digitalKlagefrist = vedtak.dato.plusWeeks(KLAGEFRIST_UKER).atTime(LocalTime.of(23, 59, 59))

        val personId = personId()

        return runInTransaction {
            val klageId = klageRepository.createKlageMetadata(digisosId, vedtakId, digisosSak.kommunenummer, digitalKlagefrist)
            klageRepository.createKlage(klageId, personId)
            val metadata = klageRepository.getMetadata(klageId) ?: error("Fant ikke opprettet klage")
            val klage = checkNotNull(klageRepository.getKlage(klageId)) { "Fant ikke opprettet klageinnhold" }
            metadata to klage
        }
    }

    override suspend fun getDraftForVedtak(
        digisosId: UUID,
        vedtakId: UUID,
    ): Pair<KlageMetadata, Klage>? {
        val brukerId = personId()
        return runQuery {
            val metadata = klageRepository.hentAapentUtkastForVedtak(digisosId, vedtakId) ?: return@runQuery null
            val klage = checkNotNull(klageRepository.getKlage(metadata.klageId)) { "Aktiv klage mangler klageinnhold" }
            if (klage.personId != brukerId) {
                throw TilgangskontrollException("Bruker har ikke tilgang til klage med klageId=${metadata.klageId}")
            }
            metadata to klage
        }
    }

    override suspend fun getDraft(
        klageId: UUID,
        digisosId: UUID,
    ): Pair<KlageMetadata, Klage>? {
        val utkast = verifiserEierskapForKlageId(klageId, digisosId)
        val status = utkast.first.status
        check(status in listOf(OPPRETTET, INNSENDING_FEILET)) {
            "Klage (klageId=$klageId) har status $status. Forventet status ${listOf(OPPRETTET, INNSENDING_FEILET)}"
        }
        return utkast
    }

    override suspend fun getOpenDrafts(digisosId: UUID): List<KlageMetadata> {
        val brukerId = personId()
        verifiserEierskapForDigisosId(digisosId, personId())

        return runQuery {
            klageRepository
                .hentMetadataForDigisosId(digisosId, listOf(OPPRETTET, INNSENDING_FEILET))
                .onEach { metadata ->
                    val klage = checkNotNull(klageRepository.getKlage(metadata.klageId)) { "Aktiv klage mangler klageinnhold" }
                    if (klage.personId != brukerId) {
                        throw TilgangskontrollException("Bruker har ikke tilgang til klage(r) for digisosId=$digisosId")
                    }
                }
        }
    }

    override suspend fun updateDraft(
        klageId: UUID,
        digisosId: UUID,
        begrunnelse: String,
    ): Instant {
        val (metadata, _) = verifiserEierskapForKlageId(klageId, digisosId)
        if (metadata.status !in listOf(OPPRETTET, INNSENDING_FEILET)) throw KlageAlleredeSendtException()
        return runQuery { klageRepository.updateKlage(klageId, begrunnelse, listOf(OPPRETTET, INNSENDING_FEILET)) }
    }

    override suspend fun deleteDraft(
        klageId: UUID,
        digisosId: UUID,
    ) {
        verifiserEierskapForKlageId(klageId, digisosId)
        val slettet = runQuery { klageRepository.slettAlleMetadata(listOf(klageId), listOf(OPPRETTET, INNSENDING_FEILET)) }
        check(slettet == 1) { "Fant ikke klage (klageId=$klageId) med forventet status som skulle slettes" }
    }

    override suspend fun setStatusSendt(
        klageId: UUID,
        digisosId: UUID,
    ) {
        verifiserEierskapForKlageId(klageId, digisosId)
        runQuery {
            klageRepository.markAsSent(klageId, TimestampUtil.nowWithMillis(), listOf(OPPRETTET, INNSENDING_FEILET))
        }
    }

    override suspend fun setStatusFeilet(
        klageId: UUID,
        digisosId: UUID,
    ) {
        verifiserEierskapForKlageId(klageId, digisosId)
        runQuery {
            klageRepository.updateStatus(klageId, INNSENDING_FEILET, listOf(OPPRETTET, INNSENDING_FEILET))
        }
    }

    private suspend fun verifiserEierskapForKlageId(
        klageId: UUID,
        digisosId: UUID,
    ): Pair<KlageMetadata, Klage> {
        val brukerId = personId()
        return runQuery {
            val metadata = klageRepository.getMetadata(klageId) ?: throw NotFoundException("Fant ikke klage med klageId=$klageId")
            if (metadata.digisosId != digisosId) throw NotFoundException("Klage med klageId=$klageId finnes ikke for digisosId=$digisosId")
            check(!metadata.status.erAvsluttet) { "Klagen er avsluttet" }
            val klage = checkNotNull(klageRepository.getKlage(klageId)) { "Aktiv klage mangler klageinnhold" }
            if (klage.personId != brukerId) {
                throw TilgangskontrollException("Bruker har ikke tilgang til klage med klageId=$klageId")
            }
            metadata to klage
        }
    }

    private suspend fun verifiserEierskapForDigisosId(
        digisosId: UUID,
        personId: String,
    ) {
        val metadatas = runQuery { klageRepository.hentMetadataForDigisosId(digisosId, listOf(OPPRETTET, INNSENDING_FEILET)) }
        val klageIdToKlageMap = runQuery { klageRepository.getKlager(metadatas.map { it.klageId }).associateBy { it.id } }

        metadatas.forEach { metadata ->
            val klage = checkNotNull(klageIdToKlageMap[metadata.klageId]) { "Aktiv klage mangler klageinnhold" }
            if (klage.personId != personId) {
                throw TilgangskontrollException("Bruker har ikke tilgang til klage(r) for digisosId=$digisosId")
            }
        }
    }

    private suspend fun <T> runInTransaction(block: () -> T): T =
        withContext(Dispatchers.IO) {
            transactionTemplate.execute { block.invoke() } ?: error("Transaksjon feilet")
        }

    private suspend fun <T> runQuery(block: () -> T): T = withContext(Dispatchers.IO) { block.invoke() }
}
