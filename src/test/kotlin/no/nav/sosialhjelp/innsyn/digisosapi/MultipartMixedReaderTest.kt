package no.nav.sosialhjelp.innsyn.digisosapi

import io.netty.buffer.PooledByteBufAllocator
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.core.ResolvableType
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferLimitException
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.core.io.buffer.NettyDataBufferFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.codec.multipart.Part
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import reactor.core.publisher.Flux
import java.time.Duration

internal class MultipartMixedReaderTest {
    private val bufferFactory = NettyDataBufferFactory(PooledByteBufAllocator.DEFAULT)
    private val body =
        (
            jsonPart("one", """{"a":1}""") +
                jsonPart("two", """{"b":2}""") +
                "--example-boundary--\r\n"
        ).toByteArray()

    @Test
    fun `leser begge dokumentene selv om en boundary er delt mellom buffere`() {
        val reader = MultipartMixedReader(maxResponseBytes = body.size)

        for (split in 1 until body.size) {
            val parts =
                reader
                    .read(ResolvableType.forClass(Part::class.java), request(split), emptyMap())
                    .concatMap { part ->
                        DataBufferUtils.join(part.content()).map { content ->
                            try {
                                part.name() to content.toString(Charsets.UTF_8)
                            } finally {
                                DataBufferUtils.release(content)
                            }
                        }
                    }.collectList()
                    .block(Duration.ofSeconds(2))

            assertThat(parts)
                .describedAs("Deling ved byte %s", split)
                .containsExactly("one" to """{"a":1}""", "two" to """{"b":2}""")
        }
    }

    @Test
    fun `avviser svar over grensen før noen dokumenter leveres`() {
        val reader = MultipartMixedReader(maxResponseBytes = body.size - 1)
        val parts = mutableListOf<String>()

        assertThatThrownBy {
            reader
                .read(ResolvableType.forClass(Part::class.java), request(body.size / 2), emptyMap())
                .doOnNext { parts += it.name() }
                .then()
                .block(Duration.ofSeconds(2))
        }.isInstanceOf(DataBufferLimitException::class.java)
        assertThat(parts).isEmpty()
    }

    private fun request(split: Int): MockServerHttpRequest =
        MockServerHttpRequest
            .post("/")
            .header(HttpHeaders.CONTENT_TYPE, "multipart/mixed; boundary=example-boundary")
            .body(
                Flux.just<DataBuffer>(
                    bufferFactory.wrap(body.copyOfRange(0, split)),
                    bufferFactory.wrap(body.copyOfRange(split, body.size)),
                ),
            )

    private fun jsonPart(
        name: String,
        json: String,
    ): String =
        "--example-boundary\r\n" +
            "Content-Disposition: form-data; name=\"$name\"\r\n" +
            "Content-Type: application/json\r\n\r\n" +
            "$json\r\n"
}
