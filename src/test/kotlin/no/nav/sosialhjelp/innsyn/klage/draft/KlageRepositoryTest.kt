package no.nav.sosialhjelp.innsyn.klage.draft

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import no.nav.sosialhjelp.innsyn.integrasjonstest.AbstractIntegrationTest
import no.nav.sosialhjelp.innsyn.klage.KlageAlleredeSendtException
import no.nav.sosialhjelp.innsyn.klage.TimestampUtil
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

class KlageRepositoryTest : AbstractIntegrationTest() {
    @Autowired
    private lateinit var klageRepository: KlageRepository

    @Autowired
    private lateinit var jdbcClient: JdbcClient

    @Value("\${spring.flyway.url}")
    private lateinit var flywayUrl: String

    @Test
    fun `migrerer eldre tidspunkt fra Oslo til UTC og fyller ut sist oppdatert`() {
        val schema = "migration_" + UUID.randomUUID().toString().replace("-", "")
        val dataSource = DriverManagerDataSource(flywayUrl)

        fun flyway(target: String) = Flyway.configure().dataSource(dataSource).schemas(schema).target(target).cleanDisabled(false).load()
        val gammel = flyway("1.1")
        try {
            gammel.migrate()
            val vinterId = UUID.randomUUID()
            val sommerId = UUID.randomUUID()
            dataSource.connection.use { connection ->
                connection.schema = schema
                connection
                    .prepareStatement(
                        """
                        INSERT INTO klage_metadata (klage_id, digisos_id, vedtak_filreferanse_id, kommunenummer, digital_klagefrist, opprettet, status)
                        VALUES (?, ?, ?, '1234', '2026-12-31 23:59:59', ?, 'OPPRETTET')
                        """.trimIndent(),
                    ).use { statement ->
                        listOf(vinterId to "2026-01-02T12:00:00", sommerId to "2026-07-02T12:00:00").forEach { (id, tidspunkt) ->
                            statement.setObject(1, id)
                            statement.setObject(2, UUID.randomUUID())
                            statement.setObject(3, UUID.randomUUID())
                            statement.setObject(4, LocalDateTime.parse(tidspunkt))
                            statement.executeUpdate()
                        }
                    }
                connection.prepareStatement("INSERT INTO klage (id, person_id) VALUES (?, 'test')").use { statement ->
                    listOf(vinterId, sommerId).forEach { id ->
                        statement.setObject(1, id)
                        statement.executeUpdate()
                    }
                }
            }
            flyway("1.2").migrate()
            dataSource.connection.use { connection ->
                connection.schema = schema
                connection.createStatement().use { statement ->
                    statement
                        .executeQuery(
                            "SELECT m.klage_id, m.opprettet, k.sist_oppdatert FROM klage_metadata m JOIN klage k ON m.klage_id = k.id",
                        ).use { rows ->
                            val values = mutableMapOf<UUID, Pair<Instant, Instant>>()
                            while (rows.next()) {
                                values[rows.getObject(1, UUID::class.java)] =
                                    rows.getObject(2, java.time.OffsetDateTime::class.java).toInstant() to
                                    rows.getObject(3, java.time.OffsetDateTime::class.java).toInstant()
                            }
                            val vinter = Instant.parse("2026-01-02T11:00:00Z")
                            val sommer = Instant.parse("2026-07-02T10:00:00Z")
                            assertThat(values).containsEntry(vinterId, vinter to vinter).containsEntry(sommerId, sommer to sommer)
                        }
                }
            }
        } finally {
            gammel.clean()
        }
    }

    @Test
    fun `personId finnes kun som obligatorisk felt i klage`() {
        assertThat(
            jdbcClient
                .sql(
                    """
                    SELECT table_name FROM information_schema.columns
                    WHERE table_schema = current_schema() AND column_name = 'person_id'
                    """.trimIndent(),
                ).query(String::class.java)
                .list(),
        ).containsExactly("klage")
        assertThat(
            jdbcClient
                .sql(
                    """
                    SELECT is_nullable FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name = 'klage' AND column_name = 'person_id'
                    """.trimIndent(),
                ).query(String::class.java)
                .single(),
        ).isEqualTo("NO")
        assertThat(
            jdbcClient
                .sql(
                    """
                    SELECT is_nullable FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name = 'klage' AND column_name = 'sist_oppdatert'
                    """.trimIndent(),
                ).query(String::class.java)
                .single(),
        ).isEqualTo("NO")
    }

    @Test
    fun `oppretter klage med metadata og uten begrunnelse`() {
        val digisosId = UUID.randomUUID()
        val vedtakId = UUID.randomUUID()
        val forOppretting = TimestampUtil.nowInstantWithMillis()

        val klageId = klageRepository.createKlageMetadata(digisosId, vedtakId, KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        klageRepository.createKlage(klageId, PERSON_ID)

        val etterOppretting = TimestampUtil.nowInstantWithMillis()
        val metadata = requireNotNull(klageRepository.getMetadata(klageId))
        assertThat(metadata.klageId).isEqualTo(klageId)
        assertThat(metadata.kommunenummer).isEqualTo(KOMMUNENUMMER)
        assertThat(metadata.digitalKlagefrist).isEqualTo(DIGITAL_KLAGEFRIST)
        assertThat(metadata.digisosId).isEqualTo(digisosId)
        assertThat(metadata.vedtakFilreferanseId).isEqualTo(vedtakId)
        assertThat(metadata.opprettet).isBetween(forOppretting, etterOppretting)
        assertThat(metadata.sendt).isNull()
        assertThat(metadata.status).isEqualTo(KlageStatus.OPPRETTET)
        assertKlage(klageId, null)
        assertThat(klageRepository.getKlage(klageId)!!.sistOppdatert).isBetween(forOppretting, etterOppretting)
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET"], mode = EnumSource.Mode.EXCLUDE)
    fun `oppretter ikke klagerad naar metadata har annen status enn OPPRETTET`(status: KlageStatus) {
        val klageId =
            klageRepository.createKlageMetadata(UUID.randomUUID(), UUID.randomUUID(), KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        val sendt = TimestampUtil.nowWithMillis()
        jdbcClient
            .sql("UPDATE klage_metadata SET status = :status, sendt = :sendt WHERE klage_id = :klageId")
            .params(mapOf("klageId" to klageId, "status" to status.name, "sendt" to sendt))
            .update()
        val metadata = klageRepository.getMetadata(klageId)

        assertThrows<IllegalStateException> { klageRepository.createKlage(klageId, PERSON_ID) }

        assertThat(klageRepository.getKlage(klageId)).isNull()
        assertThat(klageRepository.getMetadata(klageId)).isEqualTo(metadata)
    }

    @Test
    fun `hindrer flere apne utkast for samme sak og vedtak`() {
        val digisosId = UUID.randomUUID()
        val vedtakId = UUID.randomUUID()

        val forsteKlageId = klageRepository.createKlageMetadata(digisosId, vedtakId, KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        assertThrows<DuplicateKeyException> {
            klageRepository.createKlageMetadata(digisosId, vedtakId, KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        }
        assertThat(klageRepository.hentAapentUtkastForVedtak(digisosId, vedtakId)?.klageId).isEqualTo(forsteKlageId)
        assertThat(klageRepository.hentAapentUtkastForVedtak(UUID.randomUUID(), vedtakId)).isNull()
        assertThat(klageRepository.hentAapentUtkastForVedtak(digisosId, UUID.randomUUID())).isNull()
        klageRepository.updateStatus(forsteKlageId, KlageStatus.INNSENDING_FEILET, listOf(KlageStatus.OPPRETTET))
        assertThat(klageRepository.hentAapentUtkastForVedtak(digisosId, vedtakId)?.klageId).isEqualTo(forsteKlageId)
        klageRepository.markAsSent(forsteKlageId, TimestampUtil.nowWithMillis(), listOf(KlageStatus.INNSENDING_FEILET))
        assertThat(klageRepository.hentAapentUtkastForVedtak(digisosId, vedtakId)).isNull()
        assertThat(klageRepository.createKlageMetadata(digisosId, vedtakId, KOMMUNENUMMER, DIGITAL_KLAGEFRIST))
            .isNotEqualTo(forsteKlageId)
    }

    @Test
    fun `oppdaterer bare begrunnelsen til valgt klage`() {
        val klageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        val annenKlageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        lagreBegrunnelse(klageId)
        lagreBegrunnelse(annenKlageId)
        val metadata = klageRepository.getMetadata(klageId)

        klageRepository.updateKlage(klageId, "Oppdatert begrunnelse", listOf(KlageStatus.OPPRETTET))

        assertKlage(klageId, "Oppdatert begrunnelse")
        assertKlage(annenKlageId, "Uenig i vedtaket")
        assertThat(klageRepository.getMetadata(klageId)).isEqualTo(metadata)
    }

    @Test
    fun `lagrer og oppdaterer begrunnelse paa nytt utkast`() {
        val klageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        klageRepository.createKlage(klageId, PERSON_ID)
        assertKlage(klageId, null)

        klageRepository.updateKlage(klageId, "Ny begrunnelse", listOf(KlageStatus.OPPRETTET))
        assertKlage(klageId, "Ny begrunnelse")

        klageRepository.updateKlage(klageId, "Oppdatert begrunnelse", listOf(KlageStatus.OPPRETTET))
        assertKlage(klageId, "Oppdatert begrunnelse")
    }

    @Test
    fun `lagring oppdaterer tidspunktet og lar andre klager vaere uendret`() {
        val klageId = klageRepository.createKlageMetadata(UUID.randomUUID(), UUID.randomUUID(), KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        val annenId = klageRepository.createKlageMetadata(UUID.randomUUID(), UUID.randomUUID(), KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        klageRepository.createKlage(klageId, PERSON_ID)
        klageRepository.createKlage(annenId, PERSON_ID)
        val annen = klageRepository.getKlage(annenId)
        val forste = Instant.parse("2030-01-02T03:04:05.123Z")
        val andre = forste.plusSeconds(1)

        mockkObject(TimestampUtil)
        try {
            every { TimestampUtil.nowInstantWithMillis() } returnsMany listOf(forste, andre)
            klageRepository.updateKlage(klageId, "tekst", listOf(KlageStatus.OPPRETTET))
            assertThat(klageRepository.getKlage(klageId)?.sistOppdatert).isEqualTo(forste)
            klageRepository.updateKlage(klageId, "tekst", listOf(KlageStatus.OPPRETTET))
            assertThat(klageRepository.getKlage(klageId)?.sistOppdatert).isEqualTo(andre)
            assertThat(klageRepository.getKlage(annenId)).isEqualTo(annen)
        } finally {
            unmockkObject(TimestampUtil)
        }
    }

    @Test
    fun `sletter klageraden til valgt klage og beholder metadata`() {
        val klageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        val annenKlageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        lagreBegrunnelse(klageId)
        lagreBegrunnelse(annenKlageId)
        val metadata = klageRepository.getMetadata(klageId)

        klageRepository.slettBegrunnelse(klageId)

        assertThat(klageRepository.getKlage(klageId)).isNull()
        assertThat(klageRepository.getMetadata(klageId)).isEqualTo(metadata)
        assertKlage(annenKlageId, "Uenig i vedtaket")
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class)
    fun `oppdaterer begrunnelse med status tillatt av kalleren`(status: KlageStatus) {
        val metadata = nyMetadata().copy(status = status, sendt = TimestampUtil.nowWithMillis())
        lagreMetadata(metadata)
        lagreBegrunnelse(metadata.klageId)

        klageRepository.updateKlage(metadata.klageId, "Ny tekst", listOf(status))

        assertKlage(metadata.klageId, "Ny tekst")
        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata)
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"], mode = EnumSource.Mode.EXCLUDE)
    fun `oppdaterer ikke begrunnelse naar klagen har blitt sendt eller avsluttet`(status: KlageStatus) {
        val metadata = nyMetadata()
        lagreMetadata(metadata)
        lagreBegrunnelse(metadata.klageId)
        val forventedeStatuser = listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET)
        assertThat(klageRepository.getMetadata(metadata.klageId)?.status).isIn(forventedeStatuser)
        val sendt = TimestampUtil.nowWithMillis()
        klageRepository.markAsSent(metadata.klageId, sendt, listOf(KlageStatus.OPPRETTET))
        if (status != KlageStatus.SENDT) {
            klageRepository.updateStatus(metadata.klageId, status, listOf(KlageStatus.SENDT))
        }

        assertThrows<KlageAlleredeSendtException> {
            klageRepository.updateKlage(metadata.klageId, "Ny tekst", forventedeStatuser)
        }

        assertKlage(metadata.klageId, "Uenig i vedtaket")
        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata.copy(status = status, sendt = sendt))
    }

    @Test
    fun `oppdatering av begrunnelse krever minst en forventet status`() {
        val metadata = nyMetadata()
        lagreMetadata(metadata)
        lagreBegrunnelse(metadata.klageId)

        assertThrows<IllegalArgumentException> {
            klageRepository.updateKlage(metadata.klageId, "Ny tekst", emptyList())
        }

        assertKlage(metadata.klageId, "Uenig i vedtaket")
    }

    @Test
    fun `oppdatering av begrunnelse feiler for ukjent klage`() {
        assertThrows<IllegalStateException> {
            klageRepository.updateKlage(UUID.randomUUID(), "Ny tekst", listOf(KlageStatus.OPPRETTET))
        }
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["SENDT", "MOTTATT_FSL"], mode = EnumSource.Mode.EXCLUDE)
    fun `oppdaterer bare status til valgt klage`(status: KlageStatus) {
        val klageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        val annenKlageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        lagreBegrunnelse(klageId)
        if (status.erAvsluttet) {
            klageRepository.markAsSent(klageId, TimestampUtil.nowWithMillis(), listOf(KlageStatus.OPPRETTET))
        }
        val metadata = requireNotNull(klageRepository.getMetadata(klageId))
        val annenMetadata = klageRepository.getMetadata(annenKlageId)

        klageRepository.updateStatus(klageId, status, listOf(metadata.status))

        val oppdatert = requireNotNull(klageRepository.getMetadata(klageId))
        assertThat(oppdatert).isEqualTo(metadata.copy(status = status))
        assertThat(klageRepository.getMetadata(annenKlageId)).isEqualTo(annenMetadata)
        assertKlage(klageId, "Uenig i vedtaket")
    }

    @Test
    fun `markerer klage sendt og beholder begrunnelsen`() {
        val klageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        val annenKlageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        klageRepository.createKlage(klageId, PERSON_ID)
        klageRepository.updateKlage(klageId, "Uenig i vedtaket", listOf(KlageStatus.OPPRETTET))
        lagreBegrunnelse(annenKlageId)
        val metadata = requireNotNull(klageRepository.getMetadata(klageId))
        val annenMetadata = klageRepository.getMetadata(annenKlageId)
        val sendt = TimestampUtil.nowWithMillis()
        assertKlage(klageId, "Uenig i vedtaket")

        klageRepository.markAsSent(klageId, sendt, listOf(KlageStatus.OPPRETTET))

        assertThat(klageRepository.getMetadata(klageId)).isEqualTo(metadata.copy(status = KlageStatus.SENDT, sendt = sendt))
        assertKlage(klageId, "Uenig i vedtaket")
        assertThat(klageRepository.getMetadata(annenKlageId)).isEqualTo(annenMetadata)
        assertKlage(annenKlageId, "Uenig i vedtaket")
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"], mode = EnumSource.Mode.EXCLUDE)
    fun `markerer ikke klage sendt naar status ikke er forventet`(status: KlageStatus) {
        val sendt = LocalDateTime.of(2026, 1, 2, 3, 4, 5)
        val metadata = nyMetadata().copy(status = status, sendt = sendt)
        lagreMetadata(metadata)
        lagreBegrunnelse(metadata.klageId)

        assertThrows<IllegalStateException> {
            klageRepository.markAsSent(
                metadata.klageId,
                TimestampUtil.nowWithMillis(),
                listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET),
            )
        }

        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata)
        assertKlage(metadata.klageId, "Uenig i vedtaket")
    }

    @Test
    fun `markering som sendt krever minst en forventet status`() {
        val metadata = nyMetadata()
        lagreMetadata(metadata)

        assertThrows<IllegalArgumentException> {
            klageRepository.markAsSent(metadata.klageId, TimestampUtil.nowWithMillis(), emptyList())
        }

        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata)
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["MOTTATT_FSL", "MANUELT_KVITTERT_UT"])
    fun `oppdatering til sluttstatus beholder klagerad og sendetidspunkt`(status: KlageStatus) {
        val klageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        val annenKlageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        lagreBegrunnelse(klageId)
        lagreBegrunnelse(annenKlageId)
        val sendt = LocalDateTime.of(2026, 1, 2, 3, 4, 5)
        klageRepository.markAsSent(klageId, sendt, listOf(KlageStatus.OPPRETTET))
        val metadata = requireNotNull(klageRepository.getMetadata(klageId))
        val annenMetadata = klageRepository.getMetadata(annenKlageId)

        klageRepository.updateStatus(klageId, status, listOf(KlageStatus.SENDT, status))
        klageRepository.updateStatus(klageId, status, listOf(KlageStatus.SENDT, status))

        assertThat(klageRepository.getMetadata(klageId)).isEqualTo(metadata.copy(status = status))
        assertThat(klageRepository.getMetadata(annenKlageId)).isEqualTo(annenMetadata)
        assertKlage(klageId, "Uenig i vedtaket")
        assertKlage(annenKlageId, "Uenig i vedtaket")
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"], mode = EnumSource.Mode.EXCLUDE)
    fun `utdatert statuskontroll kan ikke overskrive sendt eller avsluttet klage med feilet`(status: KlageStatus) {
        val metadata = nyMetadata()
        lagreMetadata(metadata)
        lagreBegrunnelse(metadata.klageId)
        val forventedeStatuser = listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET)
        assertThat(klageRepository.getMetadata(metadata.klageId)?.status).isIn(forventedeStatuser)
        val sendt = TimestampUtil.nowWithMillis()
        klageRepository.markAsSent(metadata.klageId, sendt, listOf(KlageStatus.OPPRETTET))
        if (status != KlageStatus.SENDT) {
            klageRepository.updateStatus(metadata.klageId, status, listOf(KlageStatus.SENDT))
        }

        assertThrows<IllegalStateException> {
            klageRepository.updateStatus(metadata.klageId, KlageStatus.INNSENDING_FEILET, forventedeStatuser)
        }

        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata.copy(status = status, sendt = sendt))
        assertKlage(metadata.klageId, "Uenig i vedtaket")
    }

    @Test
    fun `statusoppdatering krever minst en forventet status`() {
        val metadata = nyMetadata()
        lagreMetadata(metadata)

        assertThrows<IllegalArgumentException> {
            klageRepository.updateStatus(metadata.klageId, KlageStatus.INNSENDING_FEILET, emptyList())
        }

        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata)
    }

    @Test
    fun `henter bare metadata for valgt digisosId sortert etter opprettet`() {
        val digisosId = UUID.randomUUID()
        val eldste = nyMetadata(digisosId = digisosId)
        val nyeste = nyMetadata(digisosId = digisosId, opprettet = eldste.opprettet.plus(1, ChronoUnit.DAYS))
        lagreMetadata(nyeste)
        lagreMetadata(nyMetadata())
        lagreMetadata(eldste)

        assertThat(klageRepository.hentMetadataForDigisosId(digisosId, listOf(KlageStatus.OPPRETTET)))
            .containsExactly(eldste, nyeste)
    }

    @Test
    fun `henter bare metadata med valgte statuser for valgt digisosId sortert etter opprettet`() {
        val digisosId = UUID.randomUUID()
        val metadata =
            KlageStatus.entries.mapIndexed { index, status ->
                val opprettet = LocalDateTime.of(2026, 1, 2, 3, 4, 5).plusDays(index.toLong())
                nyMetadata(digisosId = digisosId, opprettet = opprettet.toInstant(ZoneOffset.UTC)).copy(status = status, sendt = opprettet)
            }
        metadata.reversed().forEach { lagreMetadata(it) }
        lagreMetadata(nyMetadata())
        val statuser = listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET)

        assertThat(klageRepository.hentMetadataForDigisosId(digisosId, statuser))
            .containsExactlyElementsOf(metadata.filter { it.status in statuser })
        assertThat(klageRepository.hentMetadataForDigisosId(digisosId, listOf(KlageStatus.SENDT)))
            .containsExactlyElementsOf(metadata.filter { it.status == KlageStatus.SENDT })
        assertThat(klageRepository.hentMetadataForDigisosId(UUID.randomUUID(), statuser)).isEmpty()
    }

    @Test
    fun `henter bare metadata for valgt vedtakId sortert etter opprettet`() {
        val vedtakId = UUID.randomUUID()
        val eldste = nyMetadata(vedtakId = vedtakId)
        val nyeste = nyMetadata(vedtakId = vedtakId, opprettet = eldste.opprettet.plus(1, ChronoUnit.DAYS))
        lagreMetadata(nyeste)
        lagreMetadata(nyMetadata(digisosId = eldste.digisosId))
        lagreMetadata(eldste)

        assertThat(klageRepository.hentMetadataForVedtakId(vedtakId)).containsExactly(eldste, nyeste)
    }

    @Test
    @Transactional
    fun `oppslag per sak og vedtak bruker indekser uten separat sortering`() {
        jdbcClient
            .sql(
                """
                INSERT INTO klage_metadata (klage_id, digisos_id, vedtak_filreferanse_id, kommunenummer, digital_klagefrist, opprettet, status)
                SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), '1234', localtimestamp + interval '28 days', localtimestamp, 'OPPRETTET'
                FROM generate_series(1, 10000)
                """.trimIndent(),
            ).update()
        val metadata = nyMetadata()
        lagreMetadata(metadata)
        jdbcClient.sql("ANALYZE klage_metadata").update()

        val sakPlan =
            jdbcClient
                .sql(
                    """
                    EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)
                    SELECT * FROM klage_metadata WHERE digisos_id = :digisosId ORDER BY opprettet
                    """.trimIndent(),
                ).param("digisosId", metadata.digisosId)
                .query(String::class.java)
                .list()
                .joinToString("\n")
        val vedtakPlan =
            jdbcClient
                .sql(
                    """
                    EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)
                    SELECT * FROM klage_metadata WHERE vedtak_filreferanse_id = :vedtakId ORDER BY opprettet
                    """.trimIndent(),
                ).param("vedtakId", metadata.vedtakFilreferanseId)
                .query(String::class.java)
                .list()
                .joinToString("\n")
        val utkastPlan =
            jdbcClient
                .sql(
                    """
                    EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)
                    SELECT * FROM klage_metadata
                    WHERE digisos_id = :digisosId AND vedtak_filreferanse_id = :vedtakId
                      AND status IN ('OPPRETTET', 'INNSENDING_FEILET')
                    """.trimIndent(),
                ).param("digisosId", metadata.digisosId)
                .param("vedtakId", metadata.vedtakFilreferanseId)
                .query(String::class.java)
                .list()
                .joinToString("\n")

        assertThat(sakPlan)
            .contains("Index Scan using idx_klage_metadata_digisos_id_opprettet")
            .doesNotContain("Sort ")
        assertThat(vedtakPlan)
            .contains("Index Scan using idx_klage_metadata_vedtak_filreferanse_id_opprettet")
            .doesNotContain("Sort ")
        assertThat(utkastPlan).contains("idx_klage_metadata_digisos_id_vedtak_id_open")
    }

    @Test
    fun `sletting av metadata sletter klagen uten aa slette andre klager`() {
        val digisosId = UUID.randomUUID()
        val vedtakId = UUID.randomUUID()
        val klageId = klageRepository.createKlageMetadata(digisosId, vedtakId, KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        val annenKlageId = klageRepository.createKlageMetadata(digisosId, UUID.randomUUID(), KOMMUNENUMMER, DIGITAL_KLAGEFRIST)
        lagreBegrunnelse(klageId)
        lagreBegrunnelse(annenKlageId)
        val annenMetadata = klageRepository.getMetadata(annenKlageId)

        assertThat(klageRepository.delete(klageId)).isTrue()

        assertThat(klageRepository.getMetadata(klageId)).isNull()
        assertThat(klageRepository.getKlage(klageId)).isNull()
        assertThat(klageRepository.getMetadata(annenKlageId)).isEqualTo(annenMetadata)
        assertKlage(annenKlageId, "Uenig i vedtaket")
    }

    @Test
    fun `sletting av klage beholder metadata og andre klager`() {
        val klageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        val annenKlageId =
            klageRepository.createKlageMetadata(
                UUID.randomUUID(),
                UUID.randomUUID(),
                KOMMUNENUMMER,
                DIGITAL_KLAGEFRIST,
            )
        lagreBegrunnelse(klageId)
        lagreBegrunnelse(annenKlageId)
        val metadata = klageRepository.getMetadata(klageId)

        assertThat(klageRepository.deleteKlage(klageId)).isTrue()

        assertThat(klageRepository.getKlage(klageId)).isNull()
        assertThat(klageRepository.getMetadata(klageId)).isEqualTo(metadata)
        assertKlage(annenKlageId, "Uenig i vedtaket")
        assertThat(klageRepository.deleteKlage(klageId)).isFalse()
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class)
    @Transactional
    fun `sletter bare mottatt eller manuelt kvittert metadata eldre enn datogrensen`(status: KlageStatus) {
        val dato = Instant.parse("2026-01-02T03:04:05Z")
        val metadata =
            listOf(dato.minusNanos(1_000_000), dato, dato.plusNanos(1_000_000)).map { opprettet ->
                nyMetadata(opprettet = opprettet).copy(status = status, sendt = LocalDateTime.ofInstant(opprettet, ZoneOffset.UTC))
            }
        metadata.forEach {
            lagreMetadata(it)
            lagreBegrunnelse(it.klageId)
        }

        klageRepository.slettMetadataMottattEldreEnn(dato)

        metadata.forEach {
            if (it.opprettet < dato && status in listOf(KlageStatus.MOTTATT_FSL, KlageStatus.MANUELT_KVITTERT_UT)) {
                assertThat(klageRepository.getMetadata(it.klageId)).isNull()
                assertThat(klageRepository.getKlage(it.klageId)).isNull()
            } else {
                assertThat(klageRepository.getMetadata(it.klageId)).isEqualTo(it)
                assertKlage(it.klageId, "Uenig i vedtaket")
            }
        }
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class)
    fun `sletter bare valgte metadata med status tillatt av kalleren`(status: KlageStatus) {
        val metadata = nyMetadata().copy(status = status, sendt = TimestampUtil.nowWithMillis())
        val annenMetadata = metadata.copy(klageId = UUID.randomUUID(), vedtakFilreferanseId = UUID.randomUUID())
        listOf(metadata, annenMetadata).forEach {
            lagreMetadata(it)
            lagreBegrunnelse(it.klageId)
        }

        assertThat(klageRepository.slettAlleMetadata(listOf(metadata.klageId), listOf(status))).isEqualTo(1)

        assertThat(klageRepository.getMetadata(metadata.klageId)).isNull()
        assertThat(klageRepository.getKlage(metadata.klageId)).isNull()
        assertThat(klageRepository.getMetadata(annenMetadata.klageId)).isEqualTo(annenMetadata)
        assertThat(klageRepository.getKlage(annenMetadata.klageId)).isNotNull()
    }

    @ParameterizedTest
    @EnumSource(KlageStatus::class, names = ["OPPRETTET", "INNSENDING_FEILET"])
    fun `utdatert utvalg sletter ikke en klage som har blitt sendt`(status: KlageStatus) {
        val digisosId = UUID.randomUUID()
        val metadata = nyMetadata(digisosId = digisosId).copy(status = status)
        val annetUtkast = nyMetadata(digisosId = digisosId)
        listOf(metadata, annetUtkast).forEach {
            lagreMetadata(it)
            lagreBegrunnelse(it.klageId)
        }
        val tillatteStatuser = listOf(KlageStatus.OPPRETTET, KlageStatus.INNSENDING_FEILET)
        val utvalg = klageRepository.hentMetadataForDigisosId(digisosId, tillatteStatuser).map { it.klageId }
        val sendt = TimestampUtil.nowWithMillis()
        klageRepository.markAsSent(metadata.klageId, sendt, tillatteStatuser)

        assertThat(klageRepository.slettAlleMetadata(utvalg, tillatteStatuser)).isEqualTo(1)

        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata.copy(status = KlageStatus.SENDT, sendt = sendt))
        assertKlage(metadata.klageId, "Uenig i vedtaket")
        assertThat(klageRepository.getMetadata(annetUtkast.klageId)).isNull()
        assertThat(klageRepository.getKlage(annetUtkast.klageId)).isNull()
    }

    @Test
    fun `tomme ider eller tillatte statuser sletter ingenting`() {
        val metadata = nyMetadata()
        lagreMetadata(metadata)
        lagreBegrunnelse(metadata.klageId)

        assertThat(klageRepository.slettAlleMetadata(emptyList(), listOf(KlageStatus.OPPRETTET))).isZero()
        assertThat(klageRepository.slettAlleMetadata(listOf(metadata.klageId), emptyList())).isZero()

        assertThat(klageRepository.getMetadata(metadata.klageId)).isEqualTo(metadata)
        assertThat(klageRepository.getKlage(metadata.klageId)).isNotNull()
    }

    @Test
    fun `henter null for ukjent klage`() {
        assertThat(klageRepository.getMetadata(UUID.randomUUID())).isNull()
        assertThat(klageRepository.getKlage(UUID.randomUUID())).isNull()
        assertThat(klageRepository.hentMetadataForDigisosId(UUID.randomUUID(), listOf(KlageStatus.OPPRETTET))).isEmpty()
        assertThat(klageRepository.hentMetadataForVedtakId(UUID.randomUUID())).isEmpty()
        assertThat(klageRepository.delete(UUID.randomUUID())).isFalse()
        assertThat(klageRepository.deleteKlage(UUID.randomUUID())).isFalse()
    }

    private fun assertKlage(
        klageId: UUID,
        begrunnelse: String?,
    ) {
        assertThat(klageRepository.getKlage(klageId))
            .usingRecursiveComparison()
            .ignoringFields("sistOppdatert")
            .isEqualTo(Klage(klageId, PERSON_ID, begrunnelse, Instant.EPOCH))
    }

    private fun lagreBegrunnelse(klageId: UUID) {
        jdbcClient
            .sql("INSERT INTO klage (id, person_id, begrunnelse, sist_oppdatert) VALUES (:id, :personId, :begrunnelse, :sistOppdatert)")
            .params(Klage(klageId, PERSON_ID, "Uenig i vedtaket", Instant.EPOCH).toSqlParams())
            .update()
    }

    private fun lagreMetadata(metadata: KlageMetadata) {
        jdbcClient
            .sql(
                """
                INSERT INTO klage_metadata (klage_id, digisos_id, vedtak_filreferanse_id, kommunenummer, digital_klagefrist, opprettet, sendt, status)
                VALUES (:klageId, :digisosId, :vedtakFilreferanseId, :kommunenummer, :digitalKlagefrist, :opprettet, :sendt, :status)
                """.trimIndent(),
            ).params(metadata.toSqlParams())
            .update()
    }

    private fun nyMetadata(
        digisosId: UUID = UUID.randomUUID(),
        vedtakId: UUID = UUID.randomUUID(),
        opprettet: Instant = Instant.parse("2026-01-02T03:04:05Z"),
    ): KlageMetadata =
        KlageMetadata(
            klageId = UUID.randomUUID(),
            digisosId = digisosId,
            vedtakFilreferanseId = vedtakId,
            kommunenummer = KOMMUNENUMMER,
            digitalKlagefrist = DIGITAL_KLAGEFRIST,
            opprettet = opprettet,
            sendt = null,
            status = KlageStatus.OPPRETTET,
        )

    private companion object {
        const val PERSON_ID = "12345678910"
        const val KOMMUNENUMMER = "1234"
        val DIGITAL_KLAGEFRIST: LocalDateTime = LocalDateTime.of(2026, 2, 3, 23, 59, 59)
    }
}
