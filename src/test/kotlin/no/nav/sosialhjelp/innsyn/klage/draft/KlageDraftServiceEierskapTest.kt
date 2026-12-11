package no.nav.sosialhjelp.innsyn.klage.draft

import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.sosialhjelp.innsyn.app.exceptions.NotFoundException
import no.nav.sosialhjelp.innsyn.app.exceptions.TilgangskontrollException
import no.nav.sosialhjelp.innsyn.app.token.TokenUtils
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.InternalDigisosSoker
import no.nav.sosialhjelp.innsyn.domain.Sak
import no.nav.sosialhjelp.innsyn.domain.Vedtak
import no.nav.sosialhjelp.innsyn.event.EventService
import no.nav.sosialhjelp.innsyn.klage.KlageKanIkkeOpprettesException
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

internal class KlageDraftServiceEierskapTest {
    private val klageRepository = mockk<KlageRepository>(relaxed = true)
    private val fiksService = mockk<FiksService>(relaxed = true)
    private val eventService = mockk<EventService>()
    private val service =
        KlageDraftServiceImpl(fiksService, eventService, klageRepository, mockk<TransactionTemplate>())

    private val digisosId = UUID.randomUUID()
    private val klageId = UUID.randomUUID()
    private val metadata =
        KlageMetadata(
            klageId,
            digisosId,
            UUID.randomUUID(),
            "1234",
            LocalDateTime.of(2026, 1, 30, 23, 59, 59),
            LocalDateTime.of(2026, 1, 2, 3, 4, 5).toInstant(ZoneOffset.UTC),
            null,
            KlageStatus.OPPRETTET,
        )

    @BeforeEach
    fun setUp() {
        clearAllMocks()
        mockkObject(TokenUtils)
        coEvery { TokenUtils.getUserIdFromToken() } returns PERSON_ID
        every { klageRepository.getMetadata(klageId) } returns metadata
        every { klageRepository.getKlage(klageId) } returns Klage(klageId, PERSON_ID, "Begrunnelse", metadata.opprettet)
        every { klageRepository.getKlager(listOf(klageId)) } returns listOf(Klage(klageId, PERSON_ID, "Begrunnelse", metadata.opprettet))
        every {
            klageRepository.hentMetadataForDigisosId(digisosId, listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
        } returns listOf(metadata)
        every { klageRepository.slettAlleMetadata(any(), any()) } returns 1
    }

    @AfterEach
    fun tearDown() = unmockkObject(TokenUtils)

    @ParameterizedTest
    @ValueSource(ints = [0, 27, 28, 29])
    fun `vedtak kan paaklages til og med siste fristdag`(daysAgo: Int) =
        runTest {
            val vedtak = mockk<Vedtak>()
            val sak = mockk<Sak>()
            val model = mockk<InternalDigisosSoker>()
            every { model.saker } returns mutableListOf(sak)
            every { sak.vedtak } returns mutableListOf(vedtak)
            every { vedtak.id } returns metadata.vedtakFilreferanseId.toString()
            every { vedtak.nySakReferanse } returns "referanse"
            every { vedtak.dato } returns TimestampUtil.nowWithMillis().toLocalDate().minusDays(daysAgo.toLong())
            coEvery { eventService.createModel(any()) } returns model

            if (daysAgo <= 28) {
                service.validerVedtakForKlage(digisosId, metadata.vedtakFilreferanseId)
            } else {
                assertThat(
                    assertThrows<KlageKanIkkeOpprettesException> {
                        service.validerVedtakForKlage(digisosId, metadata.vedtakFilreferanseId)
                    }.reason,
                ).isEqualTo(KlageKanIkkeOpprettesException.Reason.KLAGEFRIST_UTLOPT)
            }
            verify(exactly = 0) { klageRepository.createKlageMetadata(any(), any(), any(), any()) }
        }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = [" "])
    fun `vedtak uten referanse kan ikke paaklages`(reference: String?) =
        runTest {
            val vedtak = mockk<Vedtak>()
            val sak = mockk<Sak>()
            val model = mockk<InternalDigisosSoker>()
            every { model.saker } returns mutableListOf(sak)
            every { sak.vedtak } returns mutableListOf(vedtak)
            every { vedtak.id } returns metadata.vedtakFilreferanseId.toString()
            every { vedtak.nySakReferanse } returns reference
            coEvery { eventService.createModel(any()) } returns model

            assertThat(
                assertThrows<KlageKanIkkeOpprettesException> {
                    service.validerVedtakForKlage(digisosId, metadata.vedtakFilreferanseId)
                }.reason,
            ).isEqualTo(KlageKanIkkeOpprettesException.Reason.IKKE_TILGJENGELIG)
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class)
    fun `alle innsendte statuser blokkerer upsert kun for samme sak og vedtak`(status: KlageStatus) =
        runTest {
            val lagret = metadata.copy(status = status, sendt = TimestampUtil.nowWithMillis())
            every { klageRepository.hentMetadataForVedtakId(metadata.vedtakFilreferanseId) } returns listOf(lagret)
            assertThat(service.hasSubmittedKlage(digisosId, metadata.vedtakFilreferanseId))
                .isEqualTo(status !in listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
            assertThat(service.hasSubmittedKlage(UUID.randomUUID(), metadata.vedtakFilreferanseId)).isFalse()
        }

    @Test
    fun `lagret eier kan bruke utkast uten oppslag hos Fiks`() =
        runTest {
            coEvery { fiksService.getSoknad(digisosId.toString()) } throws TilgangskontrollException("Annen brukers sak")

            assertThat(service.getDraft(klageId, digisosId))
                .isEqualTo(metadata to Klage(klageId, PERSON_ID, "Begrunnelse", metadata.opprettet))
            service.updateDraft(klageId, digisosId, "Tekst")
            service.deleteDraft(klageId, digisosId)

            coVerify(exactly = 0) { fiksService.getSoknad(any()) }
            verify(exactly = 1) {
                klageRepository.updateKlage(klageId, "Tekst", listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
            }
            verify(exactly = 1) { klageRepository.slettAlleMetadata(listOf(klageId), UTKASTSTATUSER) }
        }

    @Test
    fun `eier far hente utkast`() =
        runTest {
            service.getDraft(klageId, digisosId)

            verify(exactly = 1) { klageRepository.getKlage(klageId) }
        }

    @Test
    fun `oppslag per vedtak krever riktig eier`() =
        runTest {
            every { klageRepository.hentAapentUtkastForVedtak(digisosId, metadata.vedtakFilreferanseId) } returns metadata
            assertThat(service.getDraftForVedtak(digisosId, metadata.vedtakFilreferanseId))
                .isEqualTo(metadata to Klage(klageId, PERSON_ID, "Begrunnelse", metadata.opprettet))
            coEvery { TokenUtils.getUserIdFromToken() } returns ANNEN_PERSON_ID
            assertThrows<TilgangskontrollException> { service.getDraftForVedtak(digisosId, metadata.vedtakFilreferanseId) }
            coVerify(exactly = 0) { fiksService.getSoknad(any()) }
        }

    @Test
    fun `oppslag per vedtak returnerer null for ukjent kombinasjon`() =
        runTest {
            every { klageRepository.hentAapentUtkastForVedtak(digisosId, metadata.vedtakFilreferanseId) } returns null
            assertThat(service.getDraftForVedtak(digisosId, metadata.vedtakFilreferanseId)).isNull()
            verify(exactly = 0) { klageRepository.getKlage(any()) }
        }

    @Test
    fun `annen bruker far ikke hente utkast`() =
        runTest {
            coEvery { TokenUtils.getUserIdFromToken() } returns ANNEN_PERSON_ID

            assertThrows<TilgangskontrollException> { service.getDraft(klageId, digisosId) }

            verify(exactly = 1) { klageRepository.getKlage(klageId) }
        }

    @Test
    fun `utkast kan ikke hentes med digisosId som ikke tilhorer klagen`() =
        runTest {
            assertThrows<NotFoundException> { service.getDraft(klageId, UUID.randomUUID()) }

            verify(exactly = 0) { klageRepository.getKlage(any()) }
        }

    @Test
    fun `annen bruker far ikke oppdatere utkast`() =
        runTest {
            coEvery { TokenUtils.getUserIdFromToken() } returns ANNEN_PERSON_ID

            assertThrows<TilgangskontrollException> { service.updateDraft(klageId, digisosId, "Ny tekst") }

            verify(exactly = 0) { klageRepository.updateKlage(any(), any(), any()) }
        }

    @Test
    fun `utkast kan ikke oppdateres med digisosId som ikke tilhorer klagen`() =
        runTest {
            assertThrows<NotFoundException> { service.updateDraft(klageId, UUID.randomUUID(), "Ny tekst") }

            verify(exactly = 0) { klageRepository.updateKlage(any(), any(), any()) }
        }

    @Test
    fun `annen bruker far ikke slette utkast`() =
        runTest {
            coEvery { TokenUtils.getUserIdFromToken() } returns ANNEN_PERSON_ID

            assertThrows<TilgangskontrollException> { service.deleteDraft(klageId, digisosId) }

            verify(exactly = 0) { klageRepository.slettAlleMetadata(any(), any()) }
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `oppdatering av utkast sender forventede statuser uten separat statusoppslag`(status: KlageStatus) =
        runTest {
            every { klageRepository.getMetadata(klageId) } returns metadata.copy(status = status)

            service.updateDraft(klageId, digisosId, "Ny tekst")

            verify(exactly = 1) { klageRepository.getMetadata(klageId) }
            verify(exactly = 1) {
                klageRepository.updateKlage(klageId, "Ny tekst", listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
            }
        }

    @Test
    fun `statuskonflikt ved oppdatering av utkast videreformidles`() =
        runTest {
            val feil = IllegalStateException("Status er endret")
            every {
                klageRepository.updateKlage(klageId, "Ny tekst", listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
            } throws feil

            assertThat(assertThrows<IllegalStateException> { service.updateDraft(klageId, digisosId, "Ny tekst") })
                .hasMessage(feil.message)
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `markering som sendt sender forventede statuser uten separat statusoppslag`(status: KlageStatus) =
        runTest {
            every { klageRepository.getMetadata(klageId) } returns metadata.copy(status = status)

            service.setStatusSendt(klageId, digisosId)

            verify(exactly = 1) { klageRepository.getMetadata(klageId) }
            verify(exactly = 1) { klageRepository.markAsSent(klageId, any(), UTKASTSTATUSER) }
        }

    @Test
    fun `statuskonflikt ved markering som sendt videreformidles`() =
        runTest {
            val feil = IllegalStateException("Status er endret")
            every { klageRepository.markAsSent(klageId, any(), UTKASTSTATUSER) } throws feil

            assertThat(assertThrows<IllegalStateException> { service.setStatusSendt(klageId, digisosId) })
                .hasMessage(feil.message)
        }

    @Test
    fun `utkast kan ikke slettes med digisosId som ikke tilhorer klagen`() =
        runTest {
            assertThrows<NotFoundException> { service.deleteDraft(klageId, UUID.randomUUID()) }

            verify(exactly = 0) { klageRepository.slettAlleMetadata(any(), any()) }
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `eier far slette utkast uten separat statusoppslag`(status: KlageStatus) =
        runTest {
            every { klageRepository.getMetadata(klageId) } returns metadata.copy(status = status)

            service.deleteDraft(klageId, digisosId)

            verify(exactly = 1) { klageRepository.getMetadata(klageId) }
            verify(exactly = 1) { klageRepository.slettAlleMetadata(listOf(klageId), UTKASTSTATUSER) }
        }

    @Test
    fun `sletting feiler naar klagen ikke lenger har utkaststatus`() =
        runTest {
            every { klageRepository.slettAlleMetadata(listOf(klageId), UTKASTSTATUSER) } returns 0

            assertThrows<IllegalStateException> { service.deleteDraft(klageId, digisosId) }
        }

    @Test
    fun `ukjent klage gir feil uten tilgang til data`() =
        runTest {
            every { klageRepository.getMetadata(klageId) } returns null

            assertThrows<NotFoundException> { service.getDraft(klageId, digisosId) }
        }

    @Test
    fun `annen bruker far ikke endre status`() =
        runTest {
            coEvery { TokenUtils.getUserIdFromToken() } returns ANNEN_PERSON_ID

            assertThrows<TilgangskontrollException> { service.setStatusSendt(klageId, digisosId) }
            assertThrows<TilgangskontrollException> { service.setStatusFeilet(klageId, digisosId) }

            verify(exactly = 0) { klageRepository.markAsSent(any(), any(), any()) }
            verify(exactly = 0) { klageRepository.updateStatus(any(), any(), any()) }
        }

    @Test
    fun `annen bruker far ikke liste utkast for saken`() =
        runTest {
            coEvery { TokenUtils.getUserIdFromToken() } returns ANNEN_PERSON_ID

            assertThrows<TilgangskontrollException> { service.getOpenDrafts(digisosId) }
        }

    @Test
    fun `ber repository filtrere paa statuser for apne utkast`() =
        runTest {
            assertThat(service.getOpenDrafts(digisosId)).containsExactly(metadata)

            verify {
                klageRepository.hentMetadataForDigisosId(digisosId, listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
            }
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `eier far liste apne utkast`(status: KlageStatus) =
        runTest {
            val utkast = metadata.copy(status = status)
            every {
                klageRepository.hentMetadataForDigisosId(digisosId, listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
            } returns listOf(utkast)

            assertThat(service.getOpenDrafts(digisosId)).containsExactly(utkast)
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `manglende klagerad for aktiv klage gir feil`(status: KlageStatus) =
        runTest {
            every { klageRepository.getMetadata(klageId) } returns metadata.copy(status = status)
            every {
                klageRepository.hentMetadataForDigisosId(digisosId, listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET))
            } returns listOf(metadata.copy(status = status))
            every { klageRepository.getKlage(klageId) } returns null
            every { klageRepository.getKlager(listOf(klageId)) } returns emptyList()

            assertThrows<IllegalStateException> { service.getDraft(klageId, digisosId) }
            assertThrows<IllegalStateException> { service.getOpenDrafts(digisosId) }
            assertThrows<IllegalStateException> { service.updateDraft(klageId, digisosId, "Tekst") }
            assertThrows<IllegalStateException> { service.deleteDraft(klageId, digisosId) }
            assertThrows<IllegalStateException> { service.setStatusSendt(klageId, digisosId) }
            assertThrows<IllegalStateException> { service.setStatusFeilet(klageId, digisosId) }

            verify(exactly = 0) { klageRepository.updateKlage(any(), any(), any()) }
            verify(exactly = 0) { klageRepository.slettAlleMetadata(any(), any()) }
            verify(exactly = 0) { klageRepository.markAsSent(any(), any(), any()) }
            verify(exactly = 0) { klageRepository.updateStatus(any(), any(), any()) }
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `feilet innsending oppdateres bare fra forventede utkaststatuser`(status: KlageStatus) =
        runTest {
            every { klageRepository.getMetadata(klageId) } returns metadata.copy(status = status)

            service.setStatusFeilet(klageId, digisosId)

            verify(exactly = 1) {
                klageRepository.updateStatus(
                    klageId,
                    KlageStatus.INNSENDING_FEILET,
                    listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET),
                )
            }
        }

    @Test
    fun `statuskonflikt ved oppdatering til feilet videreformidles`() =
        runTest {
            val feil = IllegalStateException("Status er endret")
            every {
                klageRepository.updateStatus(
                    klageId,
                    KlageStatus.INNSENDING_FEILET,
                    listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET),
                )
            } throws feil

            assertThat(assertThrows<IllegalStateException> { service.setStatusFeilet(klageId, digisosId) })
                .hasMessage(feil.message)
        }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["MOTTATT_FSL", "MANUELT_KVITTERT_UT"])
    fun `avsluttet klage kan ikke brukes som utkast`(status: KlageStatus) =
        runTest {
            every { klageRepository.getMetadata(klageId) } returns
                metadata.copy(status = status, sendt = LocalDateTime.ofInstant(metadata.opprettet, ZoneOffset.UTC))
            every { klageRepository.getKlage(klageId) } returns null

            assertThrows<IllegalStateException> { service.getDraft(klageId, digisosId) }
            assertThrows<IllegalStateException> { service.updateDraft(klageId, digisosId, "Tekst") }
            assertThrows<IllegalStateException> { service.deleteDraft(klageId, digisosId) }

            verify(exactly = 0) { klageRepository.getKlage(any()) }
            verify(exactly = 0) { klageRepository.updateKlage(any(), any(), any()) }
            verify(exactly = 0) { klageRepository.slettAlleMetadata(any(), any()) }
        }

    private companion object {
        val UTKASTSTATUSER = listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET)
        const val PERSON_ID = "11111111111"
        const val ANNEN_PERSON_ID = "22222222222"
    }
}
