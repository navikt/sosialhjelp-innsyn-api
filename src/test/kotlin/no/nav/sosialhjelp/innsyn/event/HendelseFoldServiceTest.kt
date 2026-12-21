package no.nav.sosialhjelp.innsyn.event

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonAvsender
import no.nav.sbl.soknadsosialhjelp.digisos.soker.JsonDigisosSoker
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonDokumentasjonEtterspurt
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonSaksStatus
import no.nav.sbl.soknadsosialhjelp.digisos.soker.hendelse.JsonSoknadsStatus
import no.nav.sosialhjelp.api.fiks.DigisosSak
import no.nav.sosialhjelp.api.fiks.DokumentInfo
import no.nav.sosialhjelp.api.fiks.OriginalSoknadNAV
import no.nav.sosialhjelp.digisos.hendelser.domain.SaksStatus
import no.nav.sosialhjelp.digisos.hendelser.domain.SoknadsStatus
import no.nav.sosialhjelp.filformat.vedlegg.Vedlegg
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

internal class HendelseFoldServiceTest {
    private fun TestScope.service() = HendelseFoldService(StandardTestDispatcher(testScheduler))

    @Test
    fun `fold fetches required attachments for a recent digital application without document requests`() =
        runTest {
            val digisosSak = digisosSak(Instant.now().toEpochMilli())
            var vedleggFetched = false

            val result =
                service().fold(digisosSak, null, null) {
                    vedleggFetched = true
                    listOf(Vedlegg(type = "faktura", tilleggsinfo = "strom", hendelseReferanse = "ref-1"))
                }

            assertThat(vedleggFetched).isTrue()
            assertThat(result.soknad.dokumentasjonEtterspurt.map { it.tittel }).containsExactly("faktura")
            assertThat(result.soknad.dokumentasjonEtterspurt.map { it.hendelsereferanse }).containsExactly("ref-1")
        }

    @Test
    fun `fold skips fetching attachments when application is older than 30 days`() =
        runTest {
            val digisosSak = digisosSak(Instant.now().minusSeconds(60L * 60 * 24 * 31).toEpochMilli())
            var vedleggFetched = false

            val result =
                service().fold(digisosSak, null, null) {
                    vedleggFetched = true
                    emptyList()
                }

            assertThat(vedleggFetched).isFalse()
            assertThat(result.soknad.dokumentasjonEtterspurt).isEmpty()
        }

    @Test
    fun `fold skips fetching attachments when dokumentasjonEtterspurt event is present`() =
        runTest {
            val digisosSak = digisosSak(Instant.now().toEpochMilli())
            val soker =
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser = listOf(JsonDokumentasjonEtterspurt(emptyList(), "2026-01-01T12:00:00Z")),
                )
            var vedleggFetched = false

            service().fold(digisosSak, soker, null) {
                vedleggFetched = true
                emptyList()
            }

            assertThat(vedleggFetched).isFalse()
        }

    @Test
    fun `fold applies active case override to avledetStatus`() =
        runTest {
            val digisosSak = digisosSak(null)
            val soker =
                JsonDigisosSoker(
                    version = "1",
                    avsender = JsonAvsender("test", "1"),
                    hendelser =
                        listOf(
                            JsonSaksStatus("sak-1", "2026-01-01T10:00:00Z", "Livsopphold", JsonSaksStatus.Status.UNDER_BEHANDLING),
                            JsonSoknadsStatus(JsonSoknadsStatus.Status.FERDIGBEHANDLET, "2026-01-01T11:00:00Z"),
                        ),
                )

            val result = service().fold(digisosSak, soker, null)

            assertThat(result.soknad.status).isEqualTo(SoknadsStatus.FERDIGBEHANDLET)
            assertThat(result.soknad.avledetStatus).isEqualTo(SoknadsStatus.UNDER_BEHANDLING)
            assertThat(result.soknad.saker.single().saksStatus).isEqualTo(SaksStatus.UNDER_BEHANDLING)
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
