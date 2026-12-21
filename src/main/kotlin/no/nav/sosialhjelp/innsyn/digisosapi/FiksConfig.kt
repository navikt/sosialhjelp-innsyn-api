package no.nav.sosialhjelp.innsyn.digisosapi

import no.nav.sosialhjelp.innsyn.app.ClientProperties
import no.nav.sosialhjelp.innsyn.utils.IntegrationUtils.HEADER_INTEGRASJON_ID
import no.nav.sosialhjelp.innsyn.utils.IntegrationUtils.HEADER_INTEGRASJON_PASSORD
import no.nav.sosialhjelp.innsyn.utils.sosialhjelpJsonMapper
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.ResolvableType
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ReactiveHttpInputMessage
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.http.codec.json.JacksonJsonDecoder
import org.springframework.http.codec.json.JacksonJsonEncoder
import org.springframework.http.codec.multipart.DefaultPartHttpMessageReader
import org.springframework.http.codec.multipart.Part
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Flux
import reactor.netty.http.client.HttpClient

@Configuration
class FiksConfig(
    private val clientProperties: ClientProperties,
) {
    @Bean
    fun fiksWebClient(
        webClientBuilder: WebClient.Builder,
        fiksHttpClient: HttpClient,
    ): WebClient =
        webClientBuilder
            .clientConnector(ReactorClientHttpConnector(fiksHttpClient))
            .baseUrl(clientProperties.fiksDigisosEndpointUrl)
            .codecs {
                it.defaultCodecs().maxInMemorySize(16 * 1024 * 1024)
                it.defaultCodecs().jacksonJsonEncoder(JacksonJsonEncoder(sosialhjelpJsonMapper))
                it.defaultCodecs().jacksonJsonDecoder(JacksonJsonDecoder(sosialhjelpJsonMapper))
                it.customCodecs().register(MultipartMixedReader())
            }.defaultHeader(HEADER_INTEGRASJON_ID, clientProperties.fiksIntegrasjonId)
            .defaultHeader(HEADER_INTEGRASJON_PASSORD, clientProperties.fiksIntegrasjonpassord)
            .build()
}

/**
 * DefaultPartHttpMessageReader only supports multipart/form-data. This subclass extends it
 * to also accept multipart/mixed, which is used by the Fiks bulk-document endpoint.
 */
internal class MultipartMixedReader(
    private val maxResponseBytes: Int = 16 * 1024 * 1024,
) : DefaultPartHttpMessageReader() {
    private val supportedTypes = super.getReadableMediaTypes() + MediaType.MULTIPART_MIXED

    override fun getReadableMediaTypes(): List<MediaType> = supportedTypes

    override fun canRead(
        elementType: ResolvableType,
        mediaType: MediaType?,
    ): Boolean =
        super.canRead(elementType, mediaType) ||
            (
                super.canRead(elementType, null) &&
                    (mediaType == null || MediaType.MULTIPART_MIXED.isCompatibleWith(mediaType))
            )

    override fun read(
        elementType: ResolvableType,
        message: ReactiveHttpInputMessage,
        hints: Map<String, Any>,
    ): Flux<Part> {
        val contentType = message.headers.contentType
        if (contentType == null || !MediaType.MULTIPART_MIXED.isCompatibleWith(contentType)) {
            return super.read(elementType, message, hints)
        }

        // Spring 7.1.0 and 7.1.1 can fail when a multipart boundary spans buffers.
        val bufferedMessage =
            object : ReactiveHttpInputMessage {
                override fun getHeaders(): HttpHeaders = message.headers

                override fun getBody(): Flux<DataBuffer> =
                    DataBufferUtils
                        .join(message.body, maxResponseBytes)
                        .map<DataBuffer> { joined ->
                            try {
                                val bytes = ByteArray(joined.readableByteCount())
                                joined.read(bytes)
                                DefaultDataBufferFactory.sharedInstance.wrap(bytes)
                            } finally {
                                DataBufferUtils.release(joined)
                            }
                        }.flux()
            }
        return super.read(elementType, bufferedMessage, hints)
    }
}
