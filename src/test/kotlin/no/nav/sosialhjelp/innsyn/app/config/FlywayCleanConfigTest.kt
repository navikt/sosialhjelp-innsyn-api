package no.nav.sosialhjelp.innsyn.app.config

import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy
import org.springframework.boot.test.context.runner.ApplicationContextRunner

internal class FlywayCleanConfigTest {
    private val contextRunner = ApplicationContextRunner().withUserConfiguration(FlywayCleanConfig::class.java)

    @ParameterizedTest
    @CsvSource(
        "mock-alt,true",
        "dev,true",
        "preprod,false",
    )
    fun `clean styres av profil og flagg`(
        profile: String,
        expectClean: Boolean,
    ) {
        contextRunner
            .withPropertyValues("spring.profiles.active=$profile")
            .run { context ->
                assertThat(context).hasNotFailed()
                val configuration = Flyway.configure()
                context.getBean(FlywayConfigurationCustomizer::class.java).customize(configuration)
                assertThat(configuration.isCleanDisabled).isEqualTo(!expectClean)

                val flyway = mockk<Flyway>(relaxed = true)
                context.getBean(FlywayMigrationStrategy::class.java).migrate(flyway)

                verify(exactly = if (expectClean) 1 else 0) { flyway.clean() }
                verify(exactly = 1) { flyway.migrate() }
                if (expectClean) {
                    verifyOrder {
                        flyway.clean()
                        flyway.migrate()
                    }
                }
            }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "prodgcp",
            "local",
            "prodgcp,dev",
            "prodgcp,mock-alt",
            "prodgcp,preprod",
            "prodgcp,preprod,dev,mock-alt",
        ],
    )
    fun `andre profiler registrerer ingen clean-konfigurasjon`(profile: String) {
        contextRunner
            .withPropertyValues("spring.profiles.active=$profile")
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context).doesNotHaveBean(FlywayConfigurationCustomizer::class.java)
                assertThat(context).doesNotHaveBean(FlywayMigrationStrategy::class.java)
                assertThat(Flyway.configure().isCleanDisabled).isTrue()
            }
    }
}
