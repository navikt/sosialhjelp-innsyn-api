package no.nav.sosialhjelp.innsyn.integrasjonstest

import com.ninjasquad.springmockk.MockkBean
import io.getunleash.FakeUnleash
import io.getunleash.Unleash
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.runs
import io.mockk.spyk
import kotlinx.coroutines.test.runTest
import no.nav.sbl.soknadsosialhjelp.vedlegg.JsonVedleggSpesifikasjon
import no.nav.sosialhjelp.api.fiks.KommuneInfo
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.InternalDigisosSoker
import no.nav.sosialhjelp.innsyn.domain.Sak
import no.nav.sosialhjelp.innsyn.domain.SaksStatus
import no.nav.sosialhjelp.innsyn.domain.Soknadsmottaker
import no.nav.sosialhjelp.innsyn.domain.UtfallVedtak
import no.nav.sosialhjelp.innsyn.domain.Vedtak
import no.nav.sosialhjelp.innsyn.event.EventService
import no.nav.sosialhjelp.innsyn.klage.KlageTilgangService
import no.nav.sosialhjelp.innsyn.klage.KlageUtkastDto
import no.nav.sosialhjelp.innsyn.klage.KlageUtkastInput
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import no.nav.sosialhjelp.innsyn.klage.draft.KlageMetadata
import no.nav.sosialhjelp.innsyn.klage.draft.KlageRepository
import no.nav.sosialhjelp.innsyn.klage.draft.KlageStatus
import no.nav.sosialhjelp.innsyn.klage.fiks.FiksKlageClient
import no.nav.sosialhjelp.innsyn.klage.job.KlageJobService
import no.nav.sosialhjelp.innsyn.klage.job.KlageJobServiceImpl
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneInfoClient
import no.nav.sosialhjelp.innsyn.pdl.PdlClient
import no.nav.sosialhjelp.innsyn.upload.UploadClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.test.web.reactive.server.expectBody
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

class KlageDraftIntegrationTest : AbstractIntegrationTest() {
    private data class Klage(
        val id: UUID,
        val personId: String,
        val begrunnelse: String?,
    )

    @Autowired
    private lateinit var jdbcClient: JdbcClient

    @Autowired
    private lateinit var unleash: Unleash

    @Autowired
    private lateinit var klageJobService: KlageJobService

    @Autowired
    private lateinit var klageRepository: KlageRepository

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @MockkBean
    private lateinit var fiksService: FiksService

    @MockkBean
    private lateinit var eventService: EventService

    @MockkBean
    private lateinit var kommuneInfoClient: KommuneInfoClient

    @MockkBean
    private lateinit var pdlClient: PdlClient

    @MockkBean
    private lateinit var uploadClient: UploadClient

    @MockkBean
    private lateinit var fiksKlageClient: FiksKlageClient

    private val digisosId = UUID.randomUUID()
    private val vedtakId = UUID.randomUUID()
    private val annetVedtakId = UUID.randomUUID()
    private lateinit var model: InternalDigisosSoker
    private lateinit var personId: String

    @BeforeEach
    fun setUpDraft() {
        (unleash as FakeUnleash).enableAll()
        val digisosSak = createDigisosSak(digisosId)
        every { digisosSak.originalSoknadNAV } returns null
        coEvery { fiksService.getSoknad(digisosId.toString()) } returns digisosSak
        model =
            InternalDigisosSoker(
                fiksDigisosId = digisosId.toString(),
                soknadsmottaker = Soknadsmottaker(navEnhetsnummer = "12345678", navEnhetsnavn = "Nav Testenhet"),
                saker =
                    mutableListOf(
                        Sak(
                            "saksreferanse",
                            SaksStatus.FERDIGBEHANDLET,
                            tittel = "Testsak",
                            vedtak =
                                listOf(vedtakId, annetVedtakId)
                                    .map {
                                        Vedtak(
                                            it.toString(),
                                            "vedtaksreferanse",
                                            "ny-saksreferanse-$it",
                                            UtfallVedtak.DELVIS_INNVILGET,
                                            vedtaksFilUrl = "",
                                            dato = LocalDate.now(ZoneId.of("Europe/Oslo")),
                                        )
                                    }.toMutableList(),
                            utbetalinger = mutableListOf(),
                        ),
                    ),
            )
        coEvery { eventService.createModel(any()) } returns model
        coEvery { eventService.createSaksoversiktModel(any()) } returns model
        coEvery { kommuneInfoClient.getKommuneInfo("1234") } returns kommuneInfo()
        coEvery { pdlClient.getPerson(any()) } returns createPdlPerson()
        coEvery { uploadClient.getVedleggJson(any(), any()) } returns JsonVedleggSpesifikasjon()
        coEvery { fiksKlageClient.hentKlager(digisosId) } returns emptyList()
        coEvery { fiksKlageClient.sendKlage(any(), any(), any(), any()) } just runs
    }

    @AfterEach
    fun cleanUpDraft() {
        jdbcClient
            .sql("DELETE FROM klage_metadata WHERE digisos_id = :digisosId")
            .param("digisosId", digisosId)
            .update()
        (unleash as FakeUnleash).enableAll()
    }

    @Test
    fun `GET uten utkast gir 404 uten aa opprette klage`() {
        getDraftResponse().expectStatus().isNotFound
        assertThat(metadataRows()).isEmpty()
        assertThat(klageRowsForSak()).isEmpty()
    }

    @Test
    fun `PUT oppretter med tekst og tillater aa tomme begrunnelsen`() {
        val draft =
            putDraft(body = KlageUtkastInput("Uenig"))
                .expectStatus()
                .isCreated
                .expectBody<KlageUtkastDto>()
                .returnResult()
                .responseBody!!
        assertThat(draft.begrunnelse).isEqualTo("Uenig")
        assertThat(getDraftByVedtak(vedtakId)).isEqualTo(draft)

        putDraft().expectStatus().isOk.expectBody().jsonPath("$.begrunnelse").isEqualTo("")
        assertThat(getDraftByVedtak(vedtakId).begrunnelse).isEmpty()
    }

    @Test
    fun `PUT avviser ugyldig type uten aa opprette klage`() {
        putDraft(body = mapOf("begrunnelse" to listOf("tekst"))).expectStatus().isBadRequest
        assertThat(metadataRows()).isEmpty()
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `PUT oppdaterer begge utkaststatuser`(status: KlageStatus) {
        val draft = createDraft()
        if (status == KlageStatus.INNSENDING_FEILET) {
            klageRepository.updateStatus(draft.klageId, status, listOf(KlageStatus.OPPRETTET))
        }
        putDraft(body = KlageUtkastInput("Oppdatert"))
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.klageId")
            .isEqualTo(draft.klageId.toString())
        assertThat(getDraftByVedtak(vedtakId).begrunnelse).isEqualTo("Oppdatert")
        assertThat(metadataRows().single().status).isEqualTo(status)
    }

    @Test
    fun `PUT etter lokal innsending gir 409 og GET gir 404`() {
        val draft = createDraft()
        updateDraft(draft.klageId, "Uenig")
        post("/${draft.klageId}/send").expectStatus().isOk

        putDraft()
            .expectStatus()
            .isEqualTo(409)
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("KLAGE_SUBMITTED")
        getDraftResponse().expectStatus().isNotFound
        assertThat(klageRows(draft.klageId).single().begrunnelse).isEqualTo("Uenig")
    }

    @Test
    fun `utlopt klagefrist gir 422 ved opprettelse og oppdatering`() {
        val vedtak = model.saker.single().vedtak.first()
        vedtak.dato = LocalDate.now(ZoneId.of("Europe/Oslo")).minusWeeks(5)
        putDraft()
            .expectStatus()
            .isEqualTo(422)
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("klagefrist_utlopt")
        assertThat(metadataRows()).isEmpty()

        vedtak.dato = LocalDate.now(ZoneId.of("Europe/Oslo"))
        val draft = createDraft()
        updateDraft(draft.klageId, "Lagret")
        vedtak.dato = vedtak.dato.minusWeeks(5)
        putDraft(body = KlageUtkastInput("Ny tekst")).expectStatus().isEqualTo(422)
        assertThat(getDraftByVedtak(vedtakId).begrunnelse).isEqualTo("Lagret")
    }

    @Test
    fun `manglende vedtaksreferanse gir 422 ved opprettelse og oppdatering`() {
        val draft = createDraft()
        val vedtak = model.saker.single().vedtak.first()
        model.saker.single().vedtak[0] = vedtak.copy(nySakReferanse = " ")
        putDraft(body = KlageUtkastInput("Ny tekst")).expectStatus().isEqualTo(422)
        assertThat(getDraftByVedtak(vedtakId)).isEqualTo(draft)
        post("/${draft.klageId}/slett").expectStatus().isOk
        putDraft().expectStatus().isEqualTo(422)
        assertThat(metadataRows()).isEmpty()
    }

    @Test
    fun `siste dag i klagefristen tillater lagring`() {
        model.saker.single().vedtak.first().dato = LocalDate.now(ZoneId.of("Europe/Oslo")).minusWeeks(4)
        putDraft().expectStatus().isCreated
    }

    @Test
    fun `vedtak viser utkast kun mens klagen er aapen`() {
        fun assertFlag(expected: Boolean) {
            doGet("/api/v1/innsyn/{digisosId}/saksStatus", listOf(digisosId))
                .expectStatus()
                .isOk
                .expectBody()
                .jsonPath("$[0].vedtak[0].hasKlageUtkast")
                .isEqualTo(expected)
                .jsonPath("$[0].vedtak[1].hasKlageUtkast")
                .isEqualTo(false)
            doGet("/api/v1/innsyn/sak/{digisosId}/detaljer", listOf(digisosId))
                .expectStatus()
                .isOk
                .expectBody()
                .jsonPath("$.saker[0].vedtak[0].hasKlageUtkast")
                .isEqualTo(expected)
                .jsonPath("$.saker[0].vedtak[1].hasKlageUtkast")
                .isEqualTo(false)
        }

        assertFlag(false)
        val draft = createDraft()
        assertFlag(true)
        updateDraft(draft.klageId, "Uenig")
        post("/${draft.klageId}/send").expectStatus().isOk
        assertFlag(false)
    }

    @Test
    fun `slettet utkast vises ikke paa vedtak`() {
        val draft = createDraft()
        post("/${draft.klageId}/slett").expectStatus().isOk
        doGet("/api/v1/innsyn/{digisosId}/saksStatus", listOf(digisosId))
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$[0].vedtak[0].hasKlageUtkast")
            .isEqualTo(false)
    }

    @Test
    fun `oppretter henter oppdaterer og sletter utkast via HTTP uten aa endre annet utkast`() {
        val opprettet = createDraft()
        val annetUtkast = createDraft(annetVedtakId)
        val metadata = metadataRows().single { it.klageId == opprettet.klageId }
        val annenMetadata = metadataRows().single { it.klageId == annetUtkast.klageId }
        assertThat(metadataRows()).hasSize(2)
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, null))
        assertThat(klageRows(annetUtkast.klageId)).containsExactly(Klage(annetUtkast.klageId, personId, null))
        assertThat(getDraft(opprettet.klageId))
            .isEqualTo(opprettet)
        getDraftResponse(vedtakId)
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.opprettet")
            .isEqualTo(opprettet.opprettet.toString())
            .jsonPath("$.sistOppdatert")
            .isEqualTo(opprettet.sistOppdatert.toString())
        assertThat(metadataRows()).containsExactlyInAnyOrder(metadata, annenMetadata)

        val forOppdatering = TimestampUtil.nowInstantWithMillis()
        updateDraft(opprettet.klageId, "Uenig i vedtaket")
        updateDraft(opprettet.klageId, "a".repeat(2000))

        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "a".repeat(2000)))
        assertThat(getDraft(opprettet.klageId).begrunnelse).isEqualTo("a".repeat(2000))
        assertThat(getDraft(opprettet.klageId).sistOppdatert).isBetween(forOppdatering, TimestampUtil.nowInstantWithMillis())
        assertThat(getDraft(annetUtkast.klageId).sistOppdatert).isEqualTo(annetUtkast.sistOppdatert)
        assertThat(metadataRows()).containsExactlyInAnyOrder(metadata, annenMetadata)
        assertThat(klageRows(annetUtkast.klageId)).containsExactly(Klage(annetUtkast.klageId, personId, null))

        post("/${opprettet.klageId}/slett").expectStatus().isOk

        assertThat(metadataRows()).containsExactly(annenMetadata)
        assertThat(klageRows(opprettet.klageId)).isEmpty()
        assertThat(klageRows(annetUtkast.klageId)).containsExactly(Klage(annetUtkast.klageId, personId, null))
        getDraftResponse(vedtakId).expectStatus().isNotFound
        assertThat(createDraft().klageId).isNotEqualTo(opprettet.klageId)
    }

    @Test
    fun `innsending via HTTP markerer klagen sendt og beholder begrunnelsen til jobben sletter den`() {
        val opprettet = createDraft()
        val annetUtkast = createDraft(annetVedtakId)
        val metadata = metadataRows().single { it.klageId == opprettet.klageId }
        val annenMetadata = metadataRows().single { it.klageId == annetUtkast.klageId }
        updateDraft(opprettet.klageId, "Uenig i vedtaket")
        val forInnsending = TimestampUtil.nowWithMillis()

        post("/${opprettet.klageId}/send").expectStatus().isOk

        val sendtMetadata = metadataRows().single { it.klageId == opprettet.klageId }
        assertThat(sendtMetadata.sendt).isBetween(forInnsending, TimestampUtil.nowWithMillis())
        assertThat(sendtMetadata).isEqualTo(metadata.copy(status = KlageStatus.SENDT, sendt = sendtMetadata.sendt))
        assertThat(metadataRows()).containsExactlyInAnyOrder(sendtMetadata, annenMetadata)
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Uenig i vedtaket"))
        assertThat(klageRows(annetUtkast.klageId)).containsExactly(Klage(annetUtkast.klageId, personId, null))
        coVerify(exactly = 1) { fiksKlageClient.sendKlage(digisosId, opprettet.klageId, vedtakId, any()) }
    }

    @Test
    fun `mislykket innsending beholder begrunnelse og kan sendes paa nytt via HTTP`() {
        val opprettet = createDraft()
        val metadata = metadataRows().single()
        updateDraft(opprettet.klageId, "Uenig i vedtaket")
        coEvery { fiksKlageClient.sendKlage(digisosId, opprettet.klageId, vedtakId, any()) } throws
            IllegalStateException("Fiks utilgjengelig")

        post("/${opprettet.klageId}/send").expectStatus().is5xxServerError

        assertThat(metadataRows()).containsExactly(metadata.copy(status = KlageStatus.INNSENDING_FEILET))
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Uenig i vedtaket"))
        assertThat(getDraft(opprettet.klageId).begrunnelse).isEqualTo("Uenig i vedtaket")

        coEvery { fiksKlageClient.sendKlage(digisosId, opprettet.klageId, vedtakId, any()) } just runs
        val forInnsending = TimestampUtil.nowWithMillis()

        post("/${opprettet.klageId}/send").expectStatus().isOk

        val sendtMetadata = metadataRows().single()
        assertThat(sendtMetadata.sendt).isBetween(forInnsending, TimestampUtil.nowWithMillis())
        assertThat(sendtMetadata).isEqualTo(metadata.copy(status = KlageStatus.SENDT, sendt = sendtMetadata.sendt))
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Uenig i vedtaket"))
        coVerify(exactly = 2) { fiksKlageClient.sendKlage(digisosId, opprettet.klageId, vedtakId, any()) }
    }

    @Test
    fun `utlopt klagefrist gir 400 ved innsending og beholder utkastet`() {
        val opprettet = createDraft()
        updateDraft(opprettet.klageId, "Lagret begrunnelse")
        val metadata = metadataRows().single()
        model.saker.single().vedtak.first().dato = LocalDate.now(ZoneId.of("Europe/Oslo")).minusWeeks(5)

        post("/${opprettet.klageId}/send")
            .expectStatus()
            .isBadRequest
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("klagefrist_utlopt")

        assertThat(metadataRows()).containsExactly(metadata)
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Lagret begrunnelse"))
        coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
    }

    @Test
    fun `manglende vedtaksreferanse gir 403 ved innsending og beholder utkastet`() {
        val opprettet = createDraft()
        updateDraft(opprettet.klageId, "Lagret begrunnelse")
        val metadata = metadataRows().single()
        val vedtak = model.saker.single().vedtak.first()

        for (referanse in listOf(null, "", "  ")) {
            model.saker.single().vedtak[0] = vedtak.copy(nySakReferanse = referanse)

            post("/${opprettet.klageId}/send")
                .expectStatus()
                .isForbidden
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("klage_ikke_tilgjengelig")

            assertThat(metadataRows()).containsExactly(metadata)
            assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Lagret begrunnelse"))
            coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `innsending uten tekst og vedlegg gir 400 og beholder utkastet uendret`() {
        val opprettet = createDraft()
        val metadata = metadataRows().single()

        post("/${opprettet.klageId}/send")
            .expectStatus()
            .isBadRequest
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("klage_mangler_tekst_og_vedlegg")

        assertThat(metadataRows()).containsExactly(metadata)
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, null))
        coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
    }

    @Test
    fun `begrunnelse med 2001 tegn gir 400 og endrer ikke lagret tekst`() {
        val opprettet = createDraft()
        val metadata = metadataRows().single()
        updateDraft(opprettet.klageId, "Lagret begrunnelse")

        putDraft(vedtakId, KlageUtkastInput("a".repeat(2001)))
            .expectStatus()
            .isBadRequest
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("klage_for_lang_tekst")

        assertThat(metadataRows()).containsExactly(metadata)
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Lagret begrunnelse"))
    }

    @Test
    fun `opprettelse for ukjent vedtak gir 422 uten aa lagre metadata eller klage`() {
        putDraft(UUID.randomUUID()).expectStatus().isEqualTo(422)

        assertThat(metadataRows()).isEmpty()
        assertThat(klageRowsForSak()).isEmpty()
    }

    @Test
    fun `eksisterende utkast returneres uendret`() {
        val opprettet = createDraft()
        updateDraft(opprettet.klageId, "Lagret begrunnelse")
        val metadata = metadataRows().single()

        getDraftResponse(vedtakId)
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.klageId")
            .isEqualTo(opprettet.klageId.toString())
            .jsonPath("$.begrunnelse")
            .isEqualTo("Lagret begrunnelse")

        assertThat(metadataRows()).containsExactly(metadata)
        assertThat(klageRowsForSak()).containsExactly(Klage(opprettet.klageId, personId, "Lagret begrunnelse"))
        assertThat(getDraft(opprettet.klageId).begrunnelse).isEqualTo("Lagret begrunnelse")
        coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
    }

    @Test
    fun `opprettelse med innsendt klage for vedtak hos Fiks gir 409 uten aa lagre utkast`() {
        coEvery { fiksKlageClient.hentKlager(digisosId) } returns
            listOf(createFiksKlageDto(UUID.randomUUID(), vedtakId, digisosId))

        putDraft()
            .expectStatus()
            .isEqualTo(409)
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("KLAGE_SUBMITTED")

        assertThat(metadataRows()).isEmpty()
        assertThat(klageRowsForSak()).isEmpty()
        coVerify(exactly = 1) { fiksKlageClient.hentKlager(digisosId) }
        coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
    }

    @Test
    fun `innsending med innsendt klage for vedtak hos Fiks gir 403 og sletter bare aktuelt utkast`() {
        val opprettet = createDraft()
        val annetUtkast = createDraft(annetVedtakId)
        val annenMetadata = metadataRows().single { it.klageId == annetUtkast.klageId }
        updateDraft(opprettet.klageId, "Lagret begrunnelse")
        coEvery { fiksKlageClient.hentKlager(digisosId) } returns
            listOf(createFiksKlageDto(UUID.randomUUID(), vedtakId, digisosId))

        post("/${opprettet.klageId}/send")
            .expectStatus()
            .isForbidden
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("klage_ikke_tilgjengelig")

        assertThat(metadataRows()).containsExactly(annenMetadata)
        assertThat(klageRows(opprettet.klageId)).isEmpty()
        assertThat(klageRows(annetUtkast.klageId)).containsExactly(Klage(annetUtkast.klageId, personId, null))
        putDraft().expectStatus().isEqualTo(409)
        coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
    }

    @Test
    fun `deaktivert klagetoggle etter opprettelse stopper innsending og beholder utkastet`() {
        val opprettet = createDraft()
        updateDraft(opprettet.klageId, "Lagret begrunnelse")
        val metadata = metadataRows().single()
        (unleash as FakeUnleash).enableAllExcept(KlageTilgangService.KLAGE_TOGGLE)

        post("/${opprettet.klageId}/send")
            .expectStatus()
            .isForbidden
            .expectBody()
            .jsonPath("$.type")
            .isEqualTo("klage_ikke_tilgjengelig")

        assertThat(metadataRows()).containsExactly(metadata)
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Lagret begrunnelse"))
        coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
    }

    @Test
    fun `deaktivert mottak etter opprettelse stopper innsending og beholder utkastet`() {
        val opprettet = createDraft()
        updateDraft(opprettet.klageId, "Lagret begrunnelse")
        val metadata = metadataRows().single()
        val stengtMottak =
            listOf(
                kommuneInfo(kanMottaSoknader = false),
                kommuneInfo(harMidlertidigDeaktivertMottak = true),
            )

        for (kommune in stengtMottak) {
            coEvery { kommuneInfoClient.getKommuneInfo("1234") } returns kommune

            post("/${opprettet.klageId}/send").expectStatus().isEqualTo(503)

            assertThat(metadataRows()).containsExactly(metadata)
            assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, "Lagret begrunnelse"))
            coVerify(exactly = 0) { fiksKlageClient.sendKlage(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `deaktivert klagetoggle gir 422 ved opprettelse og ingen databaserader`() {
        (unleash as FakeUnleash).enableAllExcept(KlageTilgangService.KLAGE_TOGGLE)

        doGet("$BASE_PATH/tilgjengelig", listOf(digisosId))
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.kanSendeKlage")
            .isEqualTo(false)
        putDraft().expectStatus().isEqualTo(422)

        assertThat(metadataRows()).isEmpty()
        assertThat(klageRowsForSak()).isEmpty()
    }

    @Test
    fun `deaktivert mottak gir 503 ved opprettelse og ingen databaserader`() {
        coEvery { kommuneInfoClient.getKommuneInfo("1234") } returns kommuneInfo(kanMottaSoknader = false)

        putDraft().expectStatus().isEqualTo(503)

        assertThat(metadataRows()).isEmpty()
        assertThat(klageRowsForSak()).isEmpty()
    }

    @Test
    fun `ukjent vedtak gir 422 uten aa opprette databaserader`() {
        val ukjentVedtakId = UUID.randomUUID()

        putDraft(ukjentVedtakId).expectStatus().isEqualTo(422)

        assertThat(metadataRows()).isEmpty()
        assertThat(klageRowsForSak()).isEmpty()
    }

    @Test
    fun `lister ingen utkast naar soknaden ikke har klager`() {
        doGet("$BASE_PATH/utkast", listOf(digisosId))
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.length()")
            .isEqualTo(0)

        assertThat(metadataRows()).isEmpty()
        assertThat(klageRowsForSak()).isEmpty()
    }

    @Test
    fun `lister kun apne utkast for soknaden`() {
        val apent = createDraft()
        val sendt = createDraft(annetVedtakId)
        updateDraft(sendt.klageId, "Uenig i vedtaket")
        post("/${sendt.klageId}/send").expectStatus().isOk

        doGet("$BASE_PATH/utkast", listOf(digisosId))
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.length()")
            .isEqualTo(1)
            .jsonPath("$[0].klageId")
            .isEqualTo(apent.klageId.toString())
            .jsonPath("$[0].vedtakId")
            .isEqualTo(vedtakId.toString())
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["MOTTATT_FSL", "MANUELT_KVITTERT_UT"])
    fun `avsluttet klage mister personId og begrunnelse uten aa blokkere andre utkast`(status: KlageStatus) =
        runTest {
            val apent = createDraft()
            val sendt = createDraft(annetVedtakId)
            updateDraft(sendt.klageId, "Uenig i vedtaket")
            post("/${sendt.klageId}/send").expectStatus().isOk
            val sendtMetadata = metadataRows().single { it.klageId == sendt.klageId }

            if (status == KlageStatus.MOTTATT_FSL) {
                klageJobService.setStatusMottatt(sendt.klageId)
            } else {
                klageJobService.avsluttKlage(sendt.klageId, status)
            }

            assertThat(metadataRows().single { it.klageId == sendt.klageId })
                .isEqualTo(sendtMetadata.copy(status = status))
            assertThat(klageRows(sendt.klageId)).isEmpty()
            assertThat(getDraft(apent.klageId).klageId).isEqualTo(apent.klageId)
            doGet("$BASE_PATH/utkast", listOf(digisosId))
                .expectStatus()
                .isOk
                .expectBody()
                .jsonPath("$.length()")
                .isEqualTo(1)
                .jsonPath("$[0].klageId")
                .isEqualTo(apent.klageId.toString())
            putDraft(annetVedtakId).expectStatus().isEqualTo(409)
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["MOTTATT_FSL", "MANUELT_KVITTERT_UT"])
    fun `avslutning ruller tilbake statusendring dersom sletting feiler`(status: KlageStatus) =
        runTest {
            val opprettet = createDraft()
            updateDraft(opprettet.klageId, "Uenig i vedtaket")
            post("/${opprettet.klageId}/send").expectStatus().isOk
            val metadata = metadataRows().single()
            val klage = klageRows(opprettet.klageId).single()
            val repository = spyk(klageRepository)
            every { repository.deleteKlage(opprettet.klageId) } throws IllegalStateException("Sletting feilet")
            val service = KlageJobServiceImpl(transactionTemplate, repository)

            assertThrows<IllegalStateException> { service.avsluttKlage(opprettet.klageId, status) }

            assertThat(metadataRows()).containsExactly(metadata)
            assertThat(klageRows(opprettet.klageId)).containsExactly(klage)
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["MOTTATT_FSL", "MANUELT_KVITTERT_UT"], mode = EnumSource.Mode.EXCLUDE)
    fun `avslutning avviser statuser som ikke er sluttstatuser`(status: KlageStatus) =
        runTest {
            val opprettet = createDraft()
            val metadata = metadataRows().single()
            val klage = klageRows(opprettet.klageId).single()

            assertThrows<IllegalArgumentException> { klageJobService.avsluttKlage(opprettet.klageId, status) }

            assertThat(metadataRows()).containsExactly(metadata)
            assertThat(klageRows(opprettet.klageId)).containsExactly(klage)
        }

    private fun createDraft(vedtakId: UUID = this.vedtakId): KlageUtkastDto {
        val forOpprettelse = TimestampUtil.nowInstantWithMillis()
        val opprettet =
            requireNotNull(
                putDraft(vedtakId)
                    .expectStatus()
                    .isCreated
                    .expectBody<KlageUtkastDto>()
                    .returnResult()
                    .responseBody,
            )
        assertThat(opprettet.vedtakId).isEqualTo(vedtakId)
        assertThat(opprettet.opprettet).isBetween(forOpprettelse, TimestampUtil.nowInstantWithMillis())
        assertThat(opprettet.sistOppdatert).isBetween(forOpprettelse, TimestampUtil.nowInstantWithMillis())
        val lagret = metadataRows().single { it.klageId == opprettet.klageId }
        val klage = klageRows(opprettet.klageId).single()
        assertThat(klage.personId).isNotBlank()
        if (::personId.isInitialized) {
            assertThat(klage.personId).isEqualTo(personId)
        } else {
            personId = klage.personId
        }
        assertThat(lagret)
            .isEqualTo(
                KlageMetadata(
                    opprettet.klageId,
                    digisosId,
                    vedtakId,
                    "1234",
                    LocalDate.now(ZoneId.of("Europe/Oslo")).plusWeeks(4).atTime(23, 59, 59),
                    opprettet.opprettet,
                    null,
                    KlageStatus.OPPRETTET,
                ),
            )
        assertThat(klageRows(opprettet.klageId)).containsExactly(Klage(opprettet.klageId, personId, null))
        return opprettet
    }

    private fun getDraft(klageId: UUID): KlageUtkastDto =
        getDraftByVedtak(metadataRows().single { it.klageId == klageId }.vedtakFilreferanseId)

    private fun getDraftByVedtak(vedtakId: UUID): KlageUtkastDto =
        requireNotNull(
            getDraftResponse(vedtakId)
                .expectStatus()
                .isOk
                .expectBody(KlageUtkastDto::class.java)
                .returnResult()
                .responseBody,
        )

    private fun updateDraft(
        klageId: UUID,
        tekst: String,
    ) {
        val vedtakId = metadataRows().single { it.klageId == klageId }.vedtakFilreferanseId
        putDraft(vedtakId, KlageUtkastInput(tekst)).expectStatus().isOk
    }

    private fun getDraftResponse(vedtakId: UUID = this.vedtakId): WebTestClient.ResponseSpec =
        doGet("/api/v1/innsyn/{digisosId}/$vedtakId/klage/utkast", listOf(digisosId))

    private fun putDraft(
        vedtakId: UUID = this.vedtakId,
        body: Any = emptyMap<String, String>(),
    ): WebTestClient.ResponseSpec = doPut("/api/v1/innsyn/{digisosId}/$vedtakId/klage/utkast", digisosId, body)

    private fun post(
        path: String,
        body: Any = emptyMap<String, String>(),
    ): WebTestClient.ResponseSpec = doPostFullResponse("$BASE_PATH$path", digisosId, body)

    private fun metadataRows(): List<KlageMetadata> =
        jdbcClient
            .sql("SELECT * FROM klage_metadata WHERE digisos_id = :digisosId")
            .param("digisosId", digisosId)
            .query { rs, _ ->
                KlageMetadata(
                    rs.getObject("klage_id", UUID::class.java),
                    rs.getObject("digisos_id", UUID::class.java),
                    rs.getObject("vedtak_filreferanse_id", UUID::class.java),
                    rs.getString("kommunenummer"),
                    rs.getObject("digital_klagefrist", LocalDateTime::class.java),
                    rs.getObject("opprettet", OffsetDateTime::class.java).toInstant(),
                    rs.getObject("sendt", LocalDateTime::class.java),
                    KlageStatus.valueOf(rs.getString("status")),
                )
            }.list()

    private fun klageRows(klageId: UUID): List<Klage> =
        jdbcClient
            .sql("SELECT * FROM klage WHERE id = :klageId")
            .param("klageId", klageId)
            .query { rs, _ -> Klage(rs.getObject("id", UUID::class.java), rs.getString("person_id"), rs.getString("begrunnelse")) }
            .list()

    private fun klageRowsForSak(): List<Klage> =
        jdbcClient
            .sql(
                """
                SELECT k.id, k.person_id, k.begrunnelse
                FROM klage k JOIN klage_metadata m ON k.id = m.klage_id
                WHERE m.digisos_id = :digisosId
                """.trimIndent(),
            ).param("digisosId", digisosId)
            .query { rs, _ -> Klage(rs.getObject("id", UUID::class.java), rs.getString("person_id"), rs.getString("begrunnelse")) }
            .list()

    private fun kommuneInfo(
        kanMottaSoknader: Boolean = true,
        harMidlertidigDeaktivertMottak: Boolean = false,
    ): KommuneInfo =
        KommuneInfo(
            kommunenummer = "1234",
            kanMottaSoknader = kanMottaSoknader,
            kanOppdatereStatus = true,
            harMidlertidigDeaktivertMottak = harMidlertidigDeaktivertMottak,
            harMidlertidigDeaktivertOppdateringer = false,
            kontaktpersoner = null,
            harNksTilgang = true,
            behandlingsansvarlig = null,
        )

    companion object {
        private const val BASE_PATH = "/api/v1/innsyn/{digisosId}/klage"
    }
}
