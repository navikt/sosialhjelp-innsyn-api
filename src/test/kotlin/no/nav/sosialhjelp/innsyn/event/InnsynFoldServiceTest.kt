package no.nav.sosialhjelp.innsyn.event

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonAvsender
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonDigisosSoker
import no.nav.sbl.soknadsosialhjelp.digisos.soker.filreferanse.JsonDokumentlagerFilreferanse
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonDokumentasjonEtterspurt
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonDokumenter
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonSaksStatus
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonUtbetaling
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonVedtakFattet
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonVedtaksfil
import no.nav.sbl.soknadsosialhjelp.soknad.JsonSoknad
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.api.fiks.DokumentInfo
import no.nav.sosialhjelp.api.fiks.OriginalSoknadNAV
import no.nav.sosialhjelp.digisos.hendelser.domain.NavEnhet
import no.nav.sosialhjelp.digisos.hendelser.domain.NavKontorTildeling
import no.nav.sosialhjelp.digisos.hendelser.domain.Soknad
import no.nav.sosialhjelp.digisos.hendelser.domain.hendelse.UtbetalingEndret
import no.nav.sosialhjelp.innsyn.digisossak.utbetalinger2.toDto
import no.nav.sosialhjelp.innsyn.navenhet.NorgClient
import no.nav.sosialhjelp.innsyn.vedlegg.InternalVedlegg
import no.nav.sosialhjelp.innsyn.vedlegg.VEDLEGG_KREVES_STATUS
import no.nav.sosialhjelp.innsyn.vedlegg.VedleggService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDateTime
import kotlin.coroutines.cancellation.CancellationException

internal class InnsynFoldServiceTest {
    private val innsynService: InnsynService = mockk()
    private val vedleggService: VedleggService = mockk()
    private val norgClient: NorgClient = mockk()

    @Test
    fun `fold preserves original recipient when sent timestamp is zero`() =
        runTest {
            val sak = digisosSak(0L)
            val original: JsonSoknad = mockk()
            every { original.mottaker.enhetsnummer } returns "1234"
            every { original.mottaker.navEnhetsnavn } returns "Nav Test"
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns null
            coEvery { innsynService.hentOriginalSoknad(sak) } returns original
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val soknad = service.fold(sak).soknad

            assertThat(soknad.mottaker?.enhetsnummer).isEqualTo("1234")
            assertThat(soknad.mottaker?.navn).isEqualTo("Nav Test")
            assertThat(soknad.tidspunktSendt).isNull()
            coVerify(exactly = 0) { vedleggService.hentSoknadVedleggMedStatus(any(), any()) }
        }

    @Test
    fun `full fold parses named zones and emits payment history only for status changes`() =
        runTest {
            val sak = digisosSak(null)
            val first = UTBETALING.copy(hendelsestidspunkt = "2026-01-02T12:00:00+01:00[Europe/Oslo]")
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser =
                        listOf(
                            first,
                            first.copy(hendelsestidspunkt = "2026-01-02T12:01:00+01:00[Europe/Oslo]", beskrivelse = "endret"),
                            first.copy(
                                hendelsestidspunkt = "2026-01-02T12:02:00+01:00[Europe/Oslo]",
                                status = JsonUtbetaling.Status.STOPPET,
                            ),
                        ),
                )
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val result = service.fold(sak)
            val history = result.hendelser.filterIsInstance<UtbetalingEndret>()

            assertThat(history.map { it.tidspunkt.toString() }).containsExactly("2026-01-02T11:00:00Z", "2026-01-02T11:02:00Z")
            assertThat(result.soknad.utbetalingerUtenSak.single().stoppetDato.toString()).isEqualTo("2026-01-02")
        }

    @Test
    fun `fold uses assigned office from the event stream`() =
        runTest {
            val sak = digisosSak(null)
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser = listOf(TILDELT_NAV_KONTOR.copy(navKontor = "1234", hendelsestidspunkt = "2026-01-01T12:00:00Z")),
                )
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val result = service.fold(sak)

            assertThat(result.soknad.mottaker?.enhetsnummer).isEqualTo("1234")
            coVerify(exactly = 0) { vedleggService.hentSoknadVedleggMedStatus(any(), any()) }
        }

    @Test
    fun `fold preserves vedtaksreferanse for decisions`() =
        runTest {
            val sak = digisosSak(null)
            val vedtak =
                JsonVedtakFattet(
                    saksreferanse = "sak-1",
                    vedtaksreferanse = "vedtak-1",
                    vedtaksfil = JsonVedtaksfil(JsonDokumentlagerFilreferanse("cbc62f21-4283-4d9b-b308-a6aff5554256")),
                    hendelsestidspunkt = "2026-01-01T12:00:00Z",
                    utfall = JsonVedtakFattet.Utfall.INNVILGET,
                )
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(version = "1", avsender = JsonAvsender("test", "1"), hendelser = listOf(vedtak))
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val result = service.fold(sak)

            assertThat(result.soknad.saker.single().vedtak.single().vedtaksreferanse).isEqualTo("vedtak-1")
        }

    @Test
    fun `blank case reference is grouped differently from legacy fold`() =
        runTest {
            val sak = digisosSak(null)
            val vedtak =
                SAK1_VEDTAK_FATTET_INNVILGET.copy(
                    saksreferanse = "",
                    hendelsestidspunkt = "2026-01-01T12:00:00Z",
                    vedtaksfil = JsonVedtaksfil(JsonDokumentlagerFilreferanse("cbc62f21-4283-4d9b-b308-a6aff5554256")),
                )
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(version = "1", avsender = JsonAvsender("test", "1"), hendelser = listOf(vedtak))
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val folded = service.fold(sak).soknad

            assertThat(folded.saker).isEmpty()
            assertThat(folded.vedtakUtenSak).hasSize(1)

            val adapted = service.foldSoknadsStatus(sak).soknad
            assertThat(adapted.saker.single().vedtak).hasSize(1)
            assertThat(adapted.vedtakUtenSak).isEmpty()
            assertThat(service.fold(sak).soknad.vedtakUtenSak).hasSize(1)
        }

    @Test
    fun `default case handles decisions differently from legacy fold`() =
        runTest {
            val sak = digisosSak(null)
            val status = JsonSaksStatus("default", "2026-01-01T10:00:00Z", "sak", JsonSaksStatus.Status.UNDER_BEHANDLING)
            val vedtak =
                SAK1_VEDTAK_FATTET_INNVILGET.copy(
                    saksreferanse = "annen-sak",
                    hendelsestidspunkt = "2026-01-01T12:00:00Z",
                    vedtaksfil = JsonVedtaksfil(JsonDokumentlagerFilreferanse("cbc62f21-4283-4d9b-b308-a6aff5554256")),
                )
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(version = "1", avsender = JsonAvsender("test", "1"), hendelser = listOf(status, vedtak))
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val folded = service.fold(sak).soknad

            assertThat(folded.saker.map { it.referanse }).containsExactly("default", "annen-sak")
            assertThat(folded.saker.single { it.referanse == "annen-sak" }.vedtak).hasSize(1)

            val adapted = service.foldSoknadsStatus(sak).soknad
            assertThat(adapted.saker.single().referanse).isEqualTo("default")
            assertThat(adapted.saker.single().vedtak).hasSize(1)
            assertThat(service.fold(sak).soknad.saker).hasSize(2)
        }

    @Test
    fun `fold preserves references for otherwise identical document requests`() =
        runTest {
            val sak = digisosSak(null)
            val dokumenter =
                listOf("ref-1", "ref-2").map { referanse ->
                    JsonDokumenter(
                        dokumenttype = "faktura",
                        innsendelsesfrist = "2026-02-01T10:00:00Z",
                        dokumentreferanse = referanse,
                    )
                }
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser = listOf(JsonDokumentasjonEtterspurt(dokumenter, "2026-01-01T12:00:00Z")),
                )
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            assertThat(service.fold(sak).soknad.dokumentasjonEtterspurt.map { it.hendelsereferanse })
                .containsExactly("ref-1", "ref-2")
        }

    @Test
    fun `payment fold ignores other events and hides account for missing recipient flag`() =
        runTest {
            val sak = digisosSak(null)
            val soker =
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser =
                        listOf(
                            SAK1_VEDTAK_FATTET_INNVILGET.copy(hendelsestidspunkt = "2026-01-01T11:00:00Z"),
                            UTBETALING.copy(
                                hendelsestidspunkt = "2026-01-01T12:00:00Z",
                                annenMottaker = null,
                                kontonummer = "12345678901",
                            ),
                        ),
                )
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns soker
            coEvery { innsynService.hentJsonDigisosSokerBulk(listOf(sak)) } returns mapOf(sak.fiksDigisosId to soker)
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val single = service.foldUtbetalinger(sak).soknad.utbetalingerUtenSak.single()
            val bulk = service.foldUtbetalingerBulk(listOf(sak)).single().second.soknad.utbetalingerUtenSak.single()

            assertThat(single.annenMottaker).isTrue()
            assertThat(single.kontonummer).isNull()
            assertThat(single.toDto(sak.fiksDigisosId).belop).isEqualByComparingTo("1234.56")
            assertThat(bulk.annenMottaker).isTrue()
            assertThat(bulk.kontonummer).isNull()
            coVerify(exactly = 0) { innsynService.hentOriginalSoknad(any()) }
            coVerify(exactly = 0) { vedleggService.hentSoknadVedleggMedStatus(any(), any()) }
        }

    @Test
    fun `payment fold preserves event time with a named time zone`() =
        runTest {
            val sak = digisosSak(null)
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser =
                        listOf(
                            UTBETALING.copy(
                                hendelsestidspunkt = "2026-01-02T12:00:00+01:00[Europe/Oslo]",
                                status = JsonUtbetaling.Status.STOPPET,
                            ),
                        ),
                )
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val utbetaling = service.foldUtbetalinger(sak).soknad.utbetalingerUtenSak.single()

            assertThat(utbetaling.stoppetDato.toString()).isEqualTo("2026-01-02")
        }

    @Test
    fun `payment fold keeps case status when a later update has no status`() =
        runTest {
            val sak = digisosSak(null)
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser =
                        listOf(
                            JsonSaksStatus("sak-1", "2026-01-01T10:00:00Z", "sak", JsonSaksStatus.Status.FEILREGISTRERT),
                            JsonSaksStatus("sak-1", "2026-01-02T10:00:00Z", "ny tittel", null),
                        ),
                )
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val result = service.foldUtbetalinger(sak)

            assertThat(result.soknad.saker.single().saksStatus?.name).isEqualTo("FEILREGISTRERT")
            assertThat(result.soknad.saker.single().tittel).isEqualTo("ny tittel")
        }

    @Test
    fun `payment fold orders mixed offsets differently from legacy fold`() =
        runTest {
            val sak = digisosSak(null)
            val hendelser =
                listOf(
                    JsonSaksStatus("sak-1", "2026-01-01T10:00:00+01:00", "tidlig", JsonSaksStatus.Status.FEILREGISTRERT),
                    JsonSaksStatus("sak-1", "2026-01-01T09:30:00Z", "sen", JsonSaksStatus.Status.UNDER_BEHANDLING),
                )
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns
                JsonDigisosSoker(version = "1", avsender = JsonAvsender("test", "1"), hendelser = hendelser)
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            assertThat(service.foldUtbetalinger(sak).soknad.saker.single().saksStatus?.name).isEqualTo("UNDER_BEHANDLING")
        }

    @Test
    fun `fold fetches required attachments for a recent digital application`() =
        runTest {
            val sak = digisosSak(System.currentTimeMillis())
            coEvery { innsynService.hentJsonDigisosSoker(sak) } returns null
            coEvery { innsynService.hentOriginalSoknad(sak) } returns null
            coEvery { vedleggService.hentSoknadVedleggMedStatus(VEDLEGG_KREVES_STATUS, sak) } returns
                listOf(InternalVedlegg("faktura", "strom", null, "vedlegg-ref", mutableListOf(), LocalDateTime.now(), null))
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            val result = service.fold(sak)

            assertThat(result.soknad.dokumentasjonEtterspurt.map { it.tittel }).containsExactly("faktura")
            assertThat(result.soknad.dokumentasjonEtterspurt.map { it.hendelsereferanse }).containsExactly("vedlegg-ref")
            coVerify(exactly = 1) { vedleggService.hentSoknadVedleggMedStatus(VEDLEGG_KREVES_STATUS, sak) }
        }

    @Test
    fun `uses fallback when assigned office lookup fails`() =
        runTest {
            val soknad: Soknad = mockk()
            every { soknad.mottaker } returns NavEnhet("1234", null)
            every { soknad.navKontorHistorikk } returns listOf(mockk<NavKontorTildeling>())
            coEvery { norgClient.hentNavEnhet("1234") } throws IllegalStateException("Norg failed")
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            assertThat(service.mottakerNavn(soknad)).isEqualTo("et annet Nav-kontor")
        }

    @Test
    fun `does not replace a missing original office name`() =
        runTest {
            val soknad: Soknad = mockk()
            every { soknad.mottaker } returns NavEnhet("1234", null)
            every { soknad.navKontorHistorikk } returns emptyList()
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            assertThat(service.mottakerNavn(soknad)).isNull()
            coVerify(exactly = 0) { norgClient.hentNavEnhet(any()) }
        }

    @Test
    fun `propagates cancellation when looking up an assigned office`() =
        runTest {
            val soknad: Soknad = mockk()
            every { soknad.mottaker } returns NavEnhet("1234", null)
            every { soknad.navKontorHistorikk } returns listOf(mockk<NavKontorTildeling>())
            coEvery { norgClient.hentNavEnhet("1234") } throws CancellationException("cancelled")
            val service =
                InnsynFoldService(
                    innsynService,
                    vedleggService,
                    HendelseFoldService(StandardTestDispatcher(testScheduler)),
                    norgClient,
                )

            assertThrows<CancellationException> { service.mottakerNavn(soknad) }
        }

    private fun digisosSak(timestampSendt: Long?): DigisosSak =
        mockk {
            every { fiksDigisosId } returns "7f657409-6628-4a02-bc0f-4e051299234c"
            every { kommunenummer } returns "0301"
            every { digisosSoker } returns null
            every { sistEndret } returns 0L
            every { originalSoknadNAV } returns
                timestampSendt?.let {
                    OriginalSoknadNAV(
                        navEksternRefId = "ref",
                        metadata = "metadata",
                        vedleggMetadata = "vedlegg-metadata",
                        soknadDokument = DokumentInfo("soknad.pdf", "cbc62f21-4283-4d9b-b308-a6aff5554256", 0),
                        vedlegg = emptyList(),
                        timestampSendt = it,
                    )
                }
        }
}
