package no.nav.sosialhjelp.innsyn.digisossak.soknadsstatus

import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonAvsender
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonDigisosSoker
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonHendelse
import no.nav.sbl.soknadsosialhjelp.digisos.soker.filreferanse.JsonDokumentlagerFilreferanse
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonSaksStatus
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonSoknadsStatus
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonVedtakFattet
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonVedtaksfil
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.digisos.hendelser.domain.Sak
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.fold.FoldResult
import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.digisosapi.FiksService
import no.nav.sosialhjelp.innsyn.domain.SoknadsStatus
import no.nav.sosialhjelp.innsyn.event.HendelseFoldService
import no.nav.sosialhjelp.innsyn.event.InnsynFoldService
import no.nav.sosialhjelp.innsyn.event.InnsynService
import no.nav.sosialhjelp.innsyn.kommuneinfo.KommuneService
import no.nav.sosialhjelp.innsyn.navenhet.NorgClient
import no.nav.sosialhjelp.innsyn.utils.InnsynsfilBuilder
import no.nav.sosialhjelp.innsyn.utils.runTestWithToken
import no.nav.sosialhjelp.innsyn.utils.soknadsalderIMinutter
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.toKotlinInstant
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus as FoldetSoknadsStatus

internal class SoknadsStatusServiceTest {
    private val innsynFoldService: InnsynFoldService = mockk()
    private val fiksService: FiksService = mockk()
    private val kommuneService: KommuneService = mockk()
    private val clientProperties: ClientProperties = mockk(relaxed = true)

    private val service = SoknadsStatusService(innsynFoldService, fiksService, kommuneService, clientProperties)

    private val mockDigisosSak: DigisosSak = mockk()
    private val mockSoknad: Soknad = mockk()

    private val dokumentlagerId = "dokumentlagerId"
    private val navEnhet = "Nav Test"

    @ParameterizedTest
    @CsvSource(
        "2026-04-28T12:14:59.999Z, false",
        "2026-04-28T12:15:00Z, false",
        "2026-04-28T12:15:00.001Z, true",
        "2026-04-29T10:44:59.999Z, true",
        "2026-05-10T10:00:00Z, true",
        "2026-05-13T10:44:59.999Z, true",
        "2026-05-13T10:45:00Z, false",
        "2026-05-13T10:45:00.001Z, false",
        "2026-04-01T10:00:00Z, false",
        "2026-06-01T10:00:00Z, false",
    )
    fun `Skjuler originalsoknad i utvidet innsendingsvindu`(
        sendt: String,
        skjult: Boolean,
    ) {
        assertThat(service.skalSkjuleOriginalSoknad(Instant.parse(sendt).toEpochMilli())).isEqualTo(skjult)
    }

    @Test
    fun `Skjuler originalsoknad med ukjent innsendingstidspunkt`() {
        assertThat(service.skalSkjuleOriginalSoknad(0L)).isTrue()
    }

    @BeforeEach
    fun init() {
        clearAllMocks()
        coEvery { fiksService.getSoknad(any()) } returns mockDigisosSak
        every { mockDigisosSak.originalSoknadNAV } returns
            mockk {
                every { soknadDokument.dokumentlagerDokumentId } returns dokumentlagerId
                every { navEksternRefId } returns "23S"
            }
        every { mockDigisosSak.kommunenummer } returns "123"
        coEvery { innsynFoldService.foldSoknadsStatus(any()) } returns mockk<FoldResult> { every { soknad } returns mockSoknad }
        coEvery { innsynFoldService.mottakerNavn(mockSoknad) } returns navEnhet
    }

    @Test
    fun `Skal returnere nyeste SoknadsStatus - innsyn aktivert`() =
        runTestWithToken {
            val now = LocalDateTime.now().withNano(0)
            every { mockSoknad.avledetStatus } returns FoldetSoknadsStatus.UNDER_BEHANDLING
            every { mockSoknad.tidspunktSendt } returns now.atZone(ZoneId.of("Europe/Oslo")).toInstant().toKotlinInstant()
            val mockSak: Sak =
                mockk {
                    every { referanse } returns "sak"
                    every { tittel } returns "Livsopphold"
                    every { saksStatus } returns SaksStatus.UNDER_BEHANDLING
                }
            every { mockSoknad.saker } returns listOf(mockSak)
            coEvery { kommuneService.erInnsynDeaktivertForKommune(any()) } returns false

            val response = service.hentSoknadsStatus("123")

            assertThat(response).isNotNull
            assertThat(response.status).isEqualTo(SoknadsStatus.UNDER_BEHANDLING)
            assertThat(response.tidspunktSendt).isEqualTo(now)
            assertThat(response.navKontor).isNull()
            assertThat(response.soknadUrl).isNull()
        }

    @Test
    fun `Skal returnere nyeste SoknadsStatus - innsyn deaktivert`() =
        runTestWithToken {
            val now = LocalDateTime.now().withNano(0)
            every { mockSoknad.avledetStatus } returns FoldetSoknadsStatus.UNDER_BEHANDLING
            every { mockSoknad.tidspunktSendt } returns now.atZone(ZoneId.of("Europe/Oslo")).toInstant().toKotlinInstant()
            val mockSak: Sak =
                mockk {
                    every { referanse } returns "sak"
                    every { tittel } returns "Livsopphold"
                    every { saksStatus } returns SaksStatus.UNDER_BEHANDLING
                }
            every { mockSoknad.saker } returns listOf(mockSak)
            coEvery { kommuneService.erInnsynDeaktivertForKommune(any()) } returns true

            val response = service.hentSoknadsStatus("123")

            assertThat(response).isNotNull
            assertThat(response.status).isEqualTo(SoknadsStatus.UNDER_BEHANDLING)
            assertThat(response.tidspunktSendt).isEqualTo(now)
            assertThat(response.navKontor).isEqualTo(navEnhet)
            assertThat(response.soknadUrl?.link).contains(dokumentlagerId)
        }

    @Test
    fun `Skal regne soknadens alder`() {
        val tidspunktSendt =
            LocalDateTime.now().minusDays(1).plusHours(2).minusMinutes(3) // (24-2)h * 60 m/h - 3 = 22*60-3 =
        val response = soknadsalderIMinutter(tidspunktSendt)

        assertThat(response).isEqualTo(1323) // (24-2)h * 60 m/h + 3 = 22*60+3
    }

    @Test
    fun `Tittel skal settes sammen av sakstitler`() =
        runTest {
            val now = LocalDateTime.now().withNano(0)
            every { mockSoknad.avledetStatus } returns FoldetSoknadsStatus.UNDER_BEHANDLING
            every { mockSoknad.tidspunktSendt } returns now.atZone(ZoneId.of("Europe/Oslo")).toInstant().toKotlinInstant()
            val mockSak1: Sak =
                mockk {
                    every { referanse } returns "sak-1"
                    every { tittel } returns "Livsopphold"
                    every { saksStatus } returns SaksStatus.UNDER_BEHANDLING
                }
            val mockSak2: Sak =
                mockk {
                    every { referanse } returns "sak-2"
                    every { tittel } returns "Tannlege"
                    every { saksStatus } returns SaksStatus.UNDER_BEHANDLING
                }
            every { mockSoknad.saker } returns listOf(mockSak1, mockSak2)
            coEvery { kommuneService.erInnsynDeaktivertForKommune(any()) } returns true

            val response = service.hentSoknadsStatus("123")

            assertThat(response).isNotNull
            assertThat(response.tittel).isNotNull
            assertThat(response.tittel).isEqualTo("Livsopphold, Tannlege")
        }

    @Test
    fun `Tittel skal settes bli null hvis det ikke finnes saker som ikke er feilregistrert`() =
        runTest {
            val now = LocalDateTime.now().withNano(0)
            every { mockSoknad.avledetStatus } returns FoldetSoknadsStatus.UNDER_BEHANDLING
            every { mockSoknad.tidspunktSendt } returns now.atZone(ZoneId.of("Europe/Oslo")).toInstant().toKotlinInstant()
            val mockSak: Sak =
                mockk {
                    every { referanse } returns "sak"
                    every { tittel } returns "Livsopphold"
                    every { saksStatus } returns SaksStatus.FEILREGISTRERT
                }
            every { mockSoknad.saker } returns listOf(mockSak)
            coEvery { kommuneService.erInnsynDeaktivertForKommune(any()) } returns true

            val response = service.hentSoknadsStatus("123")

            assertThat(response).isNotNull
            assertThat(response.tittel).isNull()
        }

    @Test
    fun `uses default title for a case created by a decision`() =
        runTest {
            val sak: Sak = mockk()
            every { sak.referanse } returns "sak"
            every { sak.tittel } returns null
            every { sak.saksStatus } returns null
            every { sak.vedtak } returns listOf(mockk())
            every { mockSoknad.saker } returns listOf(sak)
            every { mockSoknad.avledetStatus } returns FoldetSoknadsStatus.FERDIGBEHANDLET
            every { mockSoknad.tidspunktSendt } returns null
            coEvery { kommuneService.erInnsynDeaktivertForKommune(any()) } returns false

            val response = service.hentSoknadsStatus("123")

            assertThat(response.tittel).isEqualTo("default_sak_tittel")
        }

    @Test
    fun `maps a real folded decision to the legacy default title`() =
        runTest {
            val sak: DigisosSak = mockk()
            every { sak.fiksDigisosId } returns "123"
            every { sak.kommunenummer } returns "0301"
            every { sak.digisosSoker } returns null
            every { sak.sistEndret } returns 0L
            every { sak.originalSoknadNAV } returns null
            val innsynService: InnsynService = mockk()
            coEvery { fiksService.getSoknad("123") } returns sak
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                InnsynsfilBuilder().addVedtakFattetHendelse(saksreferanse = "sak-1").build()
            coEvery { kommuneService.erInnsynDeaktivertForKommune("123") } returns false
            val foldService =
                InnsynFoldService(
                    innsynService,
                    mockk<VedleggService>(),
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    mockk(),
                )
            val service = SoknadsStatusService(foldService, fiksService, kommuneService, clientProperties)

            val response = service.hentSoknadsStatus("123")

            assertThat(response.tittel).isEqualTo("default_sak_tittel")
        }

    @Test
    fun `real fold preserves titles for blank and default case references`() =
        runTest {
            val sak: DigisosSak = mockk()
            every { sak.fiksDigisosId } returns "123"
            every { sak.kommunenummer } returns "0301"
            every { sak.digisosSoker } returns null
            every { sak.sistEndret } returns 0L
            every { sak.originalSoknadNAV } returns null
            val innsynService: InnsynService = mockk()
            coEvery { fiksService.getSoknad("123") } returns sak
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            coEvery { kommuneService.erInnsynDeaktivertForKommune("123") } returns false
            val foldService =
                InnsynFoldService(
                    innsynService,
                    mockk<VedleggService>(),
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    mockk(),
                )
            val service = SoknadsStatusService(foldService, fiksService, kommuneService, clientProperties)

            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                InnsynsfilBuilder().addVedtakFattetHendelse(saksreferanse = "").build()
            assertThat(service.hentSoknadsStatus("123").tittel).isEqualTo("default_sak_tittel")

            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                InnsynsfilBuilder()
                    .addSaksstatus(JsonSaksStatus.Status.UNDER_BEHANDLING, "default", "Livsopphold")
                    .addVedtakFattetHendelse(saksreferanse = "annen-sak")
                    .build()
            assertThat(service.hentSoknadsStatus("123").tittel).isEqualTo("Livsopphold")
        }

    @Test
    fun `status and titles match legacy grouping for blank and default references`() =
        runTest {
            fun status(
                referanse: String,
                tidspunkt: String,
                tittel: String,
            ) = JsonSaksStatus(referanse, tidspunkt, tittel, JsonSaksStatus.Status.UNDER_BEHANDLING)

            fun vedtak(
                referanse: String,
                tidspunkt: String,
            ) = JsonVedtakFattet(
                saksreferanse = referanse,
                vedtaksreferanse = "vedtak",
                vedtaksfil = JsonVedtaksfil(JsonDokumentlagerFilreferanse("cbc62f21-4283-4d9b-b308-a6aff5554256")),
                hendelsestidspunkt = tidspunkt,
                utfall = JsonVedtakFattet.Utfall.INNVILGET,
            )

            val ferdig = JsonSoknadsStatus(JsonSoknadsStatus.Status.FERDIGBEHANDLET, "2026-01-01T10:04:00Z")
            val tidspunkt1 = "2026-01-01T10:00:00Z"
            val tidspunkt2 = "2026-01-01T10:01:00Z"
            val tidspunkt3 = "2026-01-01T10:02:00Z"
            val scenarioer: List<Triple<List<JsonHendelse>, SoknadsStatus, String?>> =
                listOf(
                    Triple(listOf(vedtak("", tidspunkt1), ferdig), SoknadsStatus.FERDIGBEHANDLET, "default_sak_tittel"),
                    Triple(
                        listOf(status("default", tidspunkt1, "Standard"), vedtak("annen", tidspunkt2), ferdig),
                        SoknadsStatus.FERDIGBEHANDLET,
                        "Standard",
                    ),
                    Triple(
                        listOf(
                            status("annen", tidspunkt1, "Annen"),
                            status("default", tidspunkt2, "Standard"),
                            vedtak("annen", tidspunkt3),
                            ferdig,
                        ),
                        SoknadsStatus.UNDER_BEHANDLING,
                        "Annen, Standard",
                    ),
                    Triple(
                        listOf(
                            status("default", tidspunkt1, "Standard"),
                            status("annen", tidspunkt2, "Annen"),
                            vedtak("annen", tidspunkt3),
                            ferdig,
                        ),
                        SoknadsStatus.UNDER_BEHANDLING,
                        "Standard, Annen",
                    ),
                    Triple(
                        listOf(vedtak("default", tidspunkt1), status("annen", tidspunkt2, "Annen"), vedtak("annen", tidspunkt3), ferdig),
                        SoknadsStatus.UNDER_BEHANDLING,
                        "default_sak_tittel, Annen",
                    ),
                    Triple(
                        listOf(vedtak("", tidspunkt1), status("", tidspunkt2, "Tom referanse"), ferdig),
                        SoknadsStatus.FERDIGBEHANDLET,
                        "Tom referanse",
                    ),
                    Triple(
                        listOf(vedtak("", tidspunkt1), vedtak(" ", tidspunkt2), ferdig),
                        SoknadsStatus.FERDIGBEHANDLET,
                        "default_sak_tittel, default_sak_tittel",
                    ),
                    Triple(
                        listOf(status("__innsyn_tom_saksreferanse__", tidspunkt1, "Ekte referanse"), vedtak("", tidspunkt2), ferdig),
                        SoknadsStatus.UNDER_BEHANDLING,
                        "Ekte referanse, default_sak_tittel",
                    ),
                    Triple(
                        listOf(status("default", tidspunkt1, "Standard"), vedtak("annen", tidspunkt1), ferdig),
                        SoknadsStatus.FERDIGBEHANDLET,
                        "Standard",
                    ),
                    Triple(
                        listOf(vedtak("annen", tidspunkt1), status("default", tidspunkt1, "Standard"), ferdig),
                        SoknadsStatus.UNDER_BEHANDLING,
                        "default_sak_tittel, Standard",
                    ),
                    Triple(
                        listOf(
                            JsonSaksStatus("default", tidspunkt1, "Feilregistrert", JsonSaksStatus.Status.FEILREGISTRERT),
                            vedtak("annen", tidspunkt2),
                            ferdig,
                        ),
                        SoknadsStatus.FERDIGBEHANDLET,
                        null,
                    ),
                    Triple(
                        listOf(vedtak("", tidspunkt1), JsonSaksStatus("", tidspunkt2, "Oppdatert", null), ferdig),
                        SoknadsStatus.FERDIGBEHANDLET,
                        "Oppdatert",
                    ),
                )
            val sak: DigisosSak = mockk()
            every { sak.fiksDigisosId } returns "7f657409-6628-4a02-bc0f-4e051299234c"
            every { sak.kommunenummer } returns "0301"
            every { sak.digisosSoker } returns null
            every { sak.sistEndret } returns 0L
            every { sak.originalSoknadNAV } returns null
            val innsynService: InnsynService = mockk()
            val vedleggService: VedleggService = mockk()
            val norgClient: NorgClient = mockk()
            val properties = ClientProperties().apply { fiksDokumentlagerEndpointUrl = "https://example.test" }
            val hendelseFoldService = HendelseFoldService(StandardTestDispatcher(testScheduler))
            val foldService = InnsynFoldService(innsynService, vedleggService, hendelseFoldService, norgClient)
            val service = SoknadsStatusService(foldService, fiksService, kommuneService, properties)
            coEvery { fiksService.getSoknad(any()) } returns sak
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            coEvery { kommuneService.erInnsynDeaktivertForKommune(any()) } returns false

            scenarioer.forEachIndexed { index, (hendelser, forventetStatus, forventetTittel) ->
                coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                    JsonDigisosSoker(version = "1", avsender = JsonAvsender("test", "1"), hendelser = hendelser)

                val actual = service.hentSoknadsStatus(sak.fiksDigisosId)

                assertThat(actual.status).describedAs("scenario %s", index).isEqualTo(forventetStatus)
                assertThat(actual.tittel).describedAs("scenario %s", index).isEqualTo(forventetTittel)
            }
        }
}
