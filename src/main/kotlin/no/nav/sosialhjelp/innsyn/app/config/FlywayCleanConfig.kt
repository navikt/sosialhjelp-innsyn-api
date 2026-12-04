package no.nav.sosialhjelp.innsyn.app.config

import no.nav.sosialhjelp.innsyn.utils.logger
import org.springframework.beans.factory.annotation.Value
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
    @Value("\${innsyn.flyway.clean-on-startup:false}") cleanPreprod: Boolean,
) {
    private val cleanOnStartup =
        if (environment.matchesProfiles("preprod")) {
            cleanPreprod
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
        private val log by logger()
    }
}
