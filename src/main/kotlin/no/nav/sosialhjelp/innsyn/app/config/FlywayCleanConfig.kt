package no.nav.sosialhjelp.innsyn.app.config

import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment

@Configuration
@Profile("!prodgcp & (mock-alt | dev | preprod)")
class FlywayCleanConfig(
    environment: Environment,
) {
    private val cleanOnStartup =
        if (environment.matchesProfiles("preprod")) {
            CLEAN_PREPROD
        } else {
            true
        }

    @Bean
    fun flywayCleanEnabler() = FlywayConfigurationCustomizer { it.cleanDisabled(!cleanOnStartup) }

    @Bean
    fun cleanMigrateStrategy() =
        FlywayMigrationStrategy { flyway ->
            if (cleanOnStartup) {
                log.warn("Sletter databaseobjekter før Flyway-migrering")
                flyway.clean()
            }
            flyway.migrate()
        }

    companion object {
        private const val CLEAN_PREPROD = false
        private val log by logger()
    }
}
