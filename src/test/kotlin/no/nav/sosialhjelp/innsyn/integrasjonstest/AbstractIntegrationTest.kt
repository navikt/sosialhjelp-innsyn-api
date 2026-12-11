package no.nav.sosialhjelp.innsyn.integrasjonstest

import com.ninjasquad.springmockk.MockkBean
import io.mockk.coEvery
import no.nav.security.mock.oauth2.MockOAuth2Server
import no.nav.sosialhjelp.innsyn.tilgang.pdl.PdlClientOld
import no.nav.sosialhjelp.innsyn.tilgang.pdl.PdlHentPerson
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.util.UUID

@AutoConfigureWebTestClient(timeout = "PT36000S")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles(profiles = ["mock-redis", "test", "local_unleash", "test-containers"])
abstract class AbstractIntegrationTest {
    @Autowired
    private lateinit var webClient: WebTestClient

    @MockkBean
    private lateinit var pdlClientOld: PdlClientOld

    private lateinit var token: String

    @BeforeEach
    fun setUp() {
        token = MockOAuth2ServerHolder.server.issueToken("default").serialize()
        coEvery { pdlClientOld.hentPerson(any(), any()) } returns hentPersonAnswer()
    }

    protected fun doGet(
        uri: String,
        variables: List<UUID>,
    ): WebTestClient.ResponseSpec =
        webClient
            .get()
            .uri(uri, *variables.toTypedArray())
            .accept(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .exchange()

    protected fun doPost(
        uri: String,
        digisosId: UUID,
        body: Any,
    ): WebTestClient.ResponseSpec =
        webClient
            .post()
            .uri(uri, digisosId)
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .bodyValue(body)
            .exchange()
            .expectStatus()
            .isOk

    protected fun doPostFullResponse(
        uri: String,
        digisosId: UUID,
        body: Any,
    ): WebTestClient.ResponseSpec =
        webClient
            .post()
            .uri(uri, digisosId)
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .bodyValue(body)
            .exchange()

    protected fun doPostFiles(
        uri: String,
        body: Any,
    ): WebTestClient.ResponseSpec =
        webClient
            .post()
            .uri(uri)
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .bodyValue(body)
            .exchange()
            .expectStatus()
            .isOk

    protected fun doPut(
        uri: String,
        digisosId: UUID,
        body: Any,
    ): WebTestClient.ResponseSpec =
        webClient
            .put()
            .uri(uri, digisosId)
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .bodyValue(body)
            .exchange()
}

private fun hentPersonAnswer(): PdlHentPerson {
    val resourceAsStream = ClassLoader.getSystemResourceAsStream("pdl/pdlPersonResponse.json")

    assertThat(resourceAsStream).isNotNull

    return jacksonObjectMapper().readValue<PdlHentPerson>(resourceAsStream!!)
}

object MockOAuth2ServerHolder {
    val server = MockOAuth2Server()
    private const val PORT = 12345

    init {
        server.start(PORT)
    }
}
