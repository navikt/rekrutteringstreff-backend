package no.nav.toi

import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import no.nav.toi.aktivitetskort.AktivitetsStatus
import no.nav.toi.aktivitetskort.AktivitetskortType
import no.nav.toi.aktivitetskort.EndretAvType
import no.nav.toi.aktivitetskort.RekrutteringstreffType
import no.nav.toi.aktivitetskort.WorkOpType
import no.nav.toi.ubruktPortnrFra11000.ubruktPortnr
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.clients.consumer.internals.AutoOffsetResetStrategy.StrategyType
import org.apache.kafka.clients.producer.MockProducer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.*

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RekrutteringstreffSvarOgStatusLytterTest {
    private val localEnv = mutableMapOf<String, String>(
        "NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_DATABASE" to "test",
        "NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_USERNAME" to "test",
        "NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_PASSWORD" to "test"
    )
    private val meterRegistry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
    private val localPostgres = PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
        .waitingFor(Wait.forListeningPort())
        .apply { start() }
        .also { localConfig ->
            localEnv["NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_HOST"] = localConfig.host
            localEnv["NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_PORT"] = localConfig.getMappedPort(5432).toString()
        }

    private val appPort = ubruktPortnr()
    private val rapid = TestRapid()
    private val databaseConfig = DatabaseConfig(localEnv, meterRegistry)
    private val testRepository = TestRepository(databaseConfig)
    private val repository = Repository(databaseConfig, "http://url", "http://url/stilling", "http://url/veileder/stilling")
    private val app = App(
        port = appPort,
        rapidsConnection = rapid,
        repository = repository,
        dabAktivitetskortTopic = "topic",
        producer = MockProducer(),
        consumer = MockConsumer(StrategyType.EARLIEST.toString()),
        dabAktivitetskortFeilTopic = "topic",
        leaderElection = LeaderElectionMock(),
        meterRegistry = meterRegistry,
        isRunning = { true },
        isReady = { true }
    )

    @BeforeAll
    fun oppstart() {
        app.start()
    }

    @BeforeEach
    fun setup() {
        rapid.reset()
        testRepository.slettAlt()
    }

    @AfterAll
    fun teardown() {
        localPostgres.close()
        app.stop()
    }

    // Tests for user responses (svar)
    @Test
    fun `svar ja fra personbruker skal flytte aktivitetskort til gjennomføres`() {
        testSvar(
            svar = true,
            forventetAktivitetsStatus = AktivitetsStatus.GJENNOMFORES,
            forventetEndretAvType = EndretAvType.PERSONBRUKERIDENT,
            endretAvPersonbruker = true
        )
    }

    @Test
    fun `svar nei fra personbruker skal flytte aktivitetskort til avbrutt`() {
        testSvar(
            svar = false,
            forventetAktivitetsStatus = AktivitetsStatus.AVBRUTT,
            forventetEndretAvType = EndretAvType.PERSONBRUKERIDENT,
            endretAvPersonbruker = true
        )
    }

    @Test
    fun `Om personbruker har svart men aktivitetskort ikke er opprettet skal vi ignorere melding`() {
        rapid.sendTestMessage(
            rapidMelding(
                fnr = "00000000029",
                rekrutteringstreffId = UUID.randomUUID(),
                svar = true,
                treffstatus = null,
                endretAv = "00000000029",
                endretAvPersonbruker = true
            )
        )
        val rekrutteringstreffHendelser = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(rekrutteringstreffHendelser).hasSize(0)
        val inspektør = rapid.inspektør
        assertThat(inspektør.size).isEqualTo(0)
    }

    // Tests for users who answered yes and status changed
    @Test
    fun `fullført treffstatus for bruker som har svart ja skal flytte aktivitetskort til fullført`() {
        testSvarOgStatus(
            svar = true,
            treffstatus = "fullført",
            forventetAktivitetsStatus = AktivitetsStatus.FULLFORT,
            forventetEndretAvType = EndretAvType.PERSONBRUKERIDENT,
            endretAvPersonbruker = true
        )
    }

    @Test
    fun `avlyst treffstatus for bruker som har svart ja skal flytte aktivitetskort til avbrutt`() {
        testSvarOgStatus(
            svar = true,
            treffstatus = "avlyst",
            forventetAktivitetsStatus = AktivitetsStatus.AVBRUTT,
            forventetEndretAvType = EndretAvType.PERSONBRUKERIDENT,
            endretAvPersonbruker = true
        )
    }

    // Tests for users who haven't answered and status changed
    @Test
    fun `fullført treffstatus for bruker som ikke har svart skal flytte aktivitetskort til avbrutt med NAVIDENT som endrer`() {
        testTreffstatus(
            treffstatus = "fullført",
            forventetAktivitetsStatus = AktivitetsStatus.AVBRUTT,
            forventetEndretAvType = EndretAvType.NAVIDENT,
            endretAvPersonbruker = false
        )
    }

    @Test
    fun `avlyst treffstatus for bruker som ikke har svart skal flytte aktivitetskort til avbrutt med NAVIDENT som endrer`() {
        testTreffstatus(
            treffstatus = "avlyst",
            forventetAktivitetsStatus = AktivitetsStatus.AVBRUTT,
            forventetEndretAvType = EndretAvType.NAVIDENT,
            endretAvPersonbruker = false
        )
    }

    @Test
    fun `Om treffstatus endres for bruker som ikke har svart men aktivitetskort ikke finnes skal vi ikke feile`() {
        rapid.sendTestMessage(
            rapidMelding(
                fnr = "00000000029",
                rekrutteringstreffId = UUID.randomUUID(),
                svar = null,
                treffstatus = "avlyst",
                endretAv = "Z123456",
                endretAvPersonbruker = false
            )
        )
        val rekrutteringstreffHendelser = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(rekrutteringstreffHendelser).hasSize(0)
        val inspektør = rapid.inspektør
        assertThat(inspektør.size).isEqualTo(0)
    }

    @Test
    fun `workopSvarOgStatus med svar ja skal flytte WorkOp-kort til gjennomføres`() {
        testWorkOpSvarOgStatus(
            svar = true,
            treffstatus = null,
            forventetAktivitetsStatus = AktivitetsStatus.GJENNOMFORES,
            forventetEndretAvType = EndretAvType.PERSONBRUKERIDENT,
            endretAvPersonbruker = true
        )
    }

    @Test
    fun `workopSvarOgStatus med svar nei skal flytte WorkOp-kort til avbrutt`() {
        testWorkOpSvarOgStatus(
            svar = false,
            treffstatus = null,
            forventetAktivitetsStatus = AktivitetsStatus.AVBRUTT,
            forventetEndretAvType = EndretAvType.PERSONBRUKERIDENT,
            endretAvPersonbruker = true
        )
    }

    @Test
    fun `workopSvarOgStatus fullført for bruker som har svart ja skal flytte WorkOp-kort til fullført`() {
        testWorkOpSvarOgStatus(
            svar = true,
            treffstatus = "fullført",
            forventetAktivitetsStatus = AktivitetsStatus.FULLFORT,
            forventetEndretAvType = EndretAvType.PERSONBRUKERIDENT,
            endretAvPersonbruker = true
        )
    }

    @Test
    fun `workopSvarOgStatus avlyst for bruker som ikke har svart skal flytte WorkOp-kort til avbrutt`() {
        testWorkOpSvarOgStatus(
            svar = null,
            treffstatus = "avlyst",
            forventetAktivitetsStatus = AktivitetsStatus.AVBRUTT,
            forventetEndretAvType = EndretAvType.NAVIDENT,
            endretAvPersonbruker = false
        )
    }

    private fun testSvar(
        svar: Boolean,
        forventetAktivitetsStatus: AktivitetsStatus,
        forventetEndretAvType: EndretAvType,
        endretAvPersonbruker: Boolean
    ) {
        val fnr = "00000000006"
        val rekrutteringstreffId = UUID.randomUUID()
        val tittel = "Test Rekrutteringstreff"
        val fraTid = ZonedDateTime.of(2025, 10, 1, 8, 0, 0, 0, ZoneId.of("Europe/Oslo"))
        val tilTid = fraTid.plusHours(2)
        val opprettetAv = "testuser"
        val gateadresse = "Test Sted"
        val postnummer = "1234"
        val poststed = "Test Poststed"
        val endretAv = if (endretAvPersonbruker) fnr else "Z123456"

        repository.opprettRekrutteringstreffInvitasjon(
            fnr,
            rekrutteringstreffId,
            tittel,
            fraTid.toLocalDate(),
            tilTid.toLocalDate(),
            "formatertTid",
            opprettetAv,
            gateadresse,
            postnummer,
            poststed
        )

        val nowFørSendTestmessage = ZonedDateTime.now()
        rapid.sendTestMessage(
            rapidMelding(
                fnr = fnr,
                rekrutteringstreffId = rekrutteringstreffId,
                svar = svar,
                treffstatus = null,
                endretAv = endretAv,
                endretAvPersonbruker = endretAvPersonbruker
            )
        )

        val rekrutteringstreffHendelser = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(rekrutteringstreffHendelser).hasSize(2)
        val inspektør = rapid.inspektør
        assertThat(inspektør.size).isEqualTo(0)

        val expectedDetaljer = """[{"label":"Tid","verdi":"formatertTid"},{"label":"Sted","verdi":"Test Sted, 1234 Test Poststed"}]"""
        rekrutteringstreffHendelser.sortedBy { it.opprettetTidspunkt }.apply {
            assertThat(this[1].tittel).isEqualTo(this[0].tittel)
            assertThat(this[1].beskrivelse).isEqualTo(this[0].beskrivelse)
            assertThat(this[1].fnr).isEqualTo(fnr)
            assertThat(this[1].fraTid).isEqualTo(fraTid.toLocalDate())
            assertThat(this[1].tilTid).isEqualTo(tilTid.toLocalDate())
            assertThat(this[1].detaljer).isEqualToIgnoringWhitespace(expectedDetaljer)
            assertThat(this[1].aktivitetskortId).isEqualTo(this[0].aktivitetskortId)
            assertThat(this[1].rekrutteringstreffId).isEqualTo(rekrutteringstreffId)
            assertThat(this[1].aktivitetsStatus).isEqualTo(forventetAktivitetsStatus.name)
            assertThat(this[1].aktivitetsType).isEqualTo(RekrutteringstreffType.dbType)
            assertThat(this[1].opprettetAv).isEqualTo(endretAv)
            assertThat(this[1].opprettetAvType).isEqualTo(forventetEndretAvType.name)
            assertThat(this[1].opprettetTidspunkt).isCloseTo(nowFørSendTestmessage, within(100, ChronoUnit.MILLIS))
        }
    }

    private fun testSvarOgStatus(
        svar: Boolean,
        treffstatus: String,
        forventetAktivitetsStatus: AktivitetsStatus,
        forventetEndretAvType: EndretAvType,
        endretAvPersonbruker: Boolean
    ) {
        val fnr = "00000000006"
        val rekrutteringstreffId = UUID.randomUUID()
        val tittel = "Test Rekrutteringstreff"
        val fraTid = ZonedDateTime.of(2025, 10, 1, 8, 0, 0, 0, ZoneId.of("Europe/Oslo"))
        val tilTid = fraTid.plusHours(2)
        val opprettetAv = "testuser"
        val gateadresse = "Test Sted"
        val postnummer = "1234"
        val poststed = "Test Poststed"
        val endretAv = if (endretAvPersonbruker) fnr else "Z123456"

        repository.opprettRekrutteringstreffInvitasjon(
            fnr,
            rekrutteringstreffId,
            tittel,
            fraTid.toLocalDate(),
            tilTid.toLocalDate(),
            "formatertTid",
            opprettetAv,
            gateadresse,
            postnummer,
            poststed
        )

        val nowFørSendTestmessage = ZonedDateTime.now()
        rapid.sendTestMessage(
            rapidMelding(
                fnr = fnr,
                rekrutteringstreffId = rekrutteringstreffId,
                svar = svar,
                treffstatus = treffstatus,
                endretAv = endretAv,
                endretAvPersonbruker = endretAvPersonbruker
            )
        )

        val rekrutteringstreffHendelser = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(rekrutteringstreffHendelser).hasSize(2)
        val inspektør = rapid.inspektør
        assertThat(inspektør.size).isEqualTo(0)

        val expectedDetaljer = """[{"label":"Tid","verdi":"formatertTid"},{"label":"Sted","verdi":"Test Sted, 1234 Test Poststed"}]"""
        rekrutteringstreffHendelser.sortedBy { it.opprettetTidspunkt }.apply {
            assertThat(this[1].tittel).isEqualTo(this[0].tittel)
            assertThat(this[1].beskrivelse).isEqualTo(this[0].beskrivelse)
            assertThat(this[1].fnr).isEqualTo(fnr)
            assertThat(this[1].fraTid).isEqualTo(fraTid.toLocalDate())
            assertThat(this[1].tilTid).isEqualTo(tilTid.toLocalDate())
            assertThat(this[1].detaljer).isEqualToIgnoringWhitespace(expectedDetaljer)
            assertThat(this[1].aktivitetskortId).isEqualTo(this[0].aktivitetskortId)
            assertThat(this[1].rekrutteringstreffId).isEqualTo(rekrutteringstreffId)
            assertThat(this[1].aktivitetsStatus).isEqualTo(forventetAktivitetsStatus.name)
            assertThat(this[1].aktivitetsType).isEqualTo(RekrutteringstreffType.dbType)
            assertThat(this[1].opprettetAv).isEqualTo(endretAv)
            assertThat(this[1].opprettetAvType).isEqualTo(forventetEndretAvType.name)
            assertThat(this[1].opprettetTidspunkt).isCloseTo(nowFørSendTestmessage, within(100, ChronoUnit.MILLIS))
        }
    }

    private fun testTreffstatus(
        treffstatus: String,
        forventetAktivitetsStatus: AktivitetsStatus,
        forventetEndretAvType: EndretAvType,
        endretAvPersonbruker: Boolean
    ) {
        val fnr = "00000000006"
        val rekrutteringstreffId = UUID.randomUUID()
        val tittel = "Test Rekrutteringstreff"
        val fraTid = ZonedDateTime.of(2025, 10, 1, 8, 0, 0, 0, ZoneId.of("Europe/Oslo"))
        val tilTid = fraTid.plusHours(2)
        val opprettetAv = "testuser"
        val gateadresse = "Test Sted"
        val postnummer = "1234"
        val poststed = "Test Poststed"
        val endretAv = if (endretAvPersonbruker) fnr else "Z123456"

        repository.opprettRekrutteringstreffInvitasjon(
            fnr,
            rekrutteringstreffId,
            tittel,
            fraTid.toLocalDate(),
            tilTid.toLocalDate(),
            "formatertTid",
            opprettetAv,
            gateadresse,
            postnummer,
            poststed
        )

        val nowFørSendTestmessage = ZonedDateTime.now()
        rapid.sendTestMessage(
            rapidMelding(
                fnr = fnr,
                rekrutteringstreffId = rekrutteringstreffId,
                svar = null,
                treffstatus = treffstatus,
                endretAv = endretAv,
                endretAvPersonbruker = endretAvPersonbruker
            )
        )

        val rekrutteringstreffHendelser = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(rekrutteringstreffHendelser).hasSize(2)
        val inspektør = rapid.inspektør
        assertThat(inspektør.size).isEqualTo(0)

        val expectedDetaljer = """[{"label":"Tid","verdi":"formatertTid"},{"label":"Sted","verdi":"Test Sted, 1234 Test Poststed"}]"""
        rekrutteringstreffHendelser.sortedBy { it.opprettetTidspunkt }.apply {
            assertThat(this[1].tittel).isEqualTo(this[0].tittel)
            assertThat(this[1].beskrivelse).isEqualTo(this[0].beskrivelse)
            assertThat(this[1].fnr).isEqualTo(fnr)
            assertThat(this[1].fraTid).isEqualTo(fraTid.toLocalDate())
            assertThat(this[1].tilTid).isEqualTo(tilTid.toLocalDate())
            assertThat(this[1].detaljer).isEqualToIgnoringWhitespace(expectedDetaljer)
            assertThat(this[1].aktivitetskortId).isEqualTo(this[0].aktivitetskortId)
            assertThat(this[1].rekrutteringstreffId).isEqualTo(rekrutteringstreffId)
            assertThat(this[1].aktivitetsStatus).isEqualTo(forventetAktivitetsStatus.name)
            assertThat(this[1].aktivitetsType).isEqualTo(RekrutteringstreffType.dbType)
            assertThat(this[1].opprettetAv).isEqualTo(endretAv)
            assertThat(this[1].opprettetAvType).isEqualTo(forventetEndretAvType.name)
            assertThat(this[1].opprettetTidspunkt).isCloseTo(nowFørSendTestmessage, within(100, ChronoUnit.MILLIS))
        }
    }

    private fun testWorkOpSvarOgStatus(
        svar: Boolean?,
        treffstatus: String?,
        forventetAktivitetsStatus: AktivitetsStatus,
        forventetEndretAvType: EndretAvType,
        endretAvPersonbruker: Boolean
    ) {
        val fnr = "00000000006"
        val rekrutteringstreffId = UUID.randomUUID()
        val fraTid = ZonedDateTime.of(2025, 10, 1, 8, 0, 0, 0, ZoneId.of("Europe/Oslo"))
        val endretAv = if (endretAvPersonbruker) fnr else "Z123456"

        repository.opprettRekrutteringstreffInvitasjon(
            fnr,
            rekrutteringstreffId,
            "Test WorkOp",
            fraTid.toLocalDate(),
            fraTid.plusHours(2).toLocalDate(),
            "formatertTid",
            "testuser",
            "Test Sted",
            "1234",
            "Test Poststed",
            aktivitetskortType = WorkOpType,
        )

        rapid.sendTestMessage(
            rapidMelding(
                fnr = fnr,
                rekrutteringstreffId = rekrutteringstreffId,
                svar = svar,
                treffstatus = treffstatus,
                endretAv = endretAv,
                endretAvPersonbruker = endretAvPersonbruker,
                eventName = "workopSvarOgStatus"
            )
        )

        val aktivitetskort = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(aktivitetskort).hasSize(2)
        assertThat(rapid.inspektør.size).isEqualTo(0)

        aktivitetskort.sortedBy { it.opprettetTidspunkt }.apply {
            assertThat(this[1].aktivitetskortId).isEqualTo(this[0].aktivitetskortId)
            assertThat(this[1].aktivitetsStatus).isEqualTo(forventetAktivitetsStatus.name)
            assertThat(this[1].aktivitetsType).isEqualTo(WorkOpType.dbType)
            assertThat(this[1].beskrivelse).isEqualTo(WorkOpType.beskrivelse)
            assertThat(this[1].opprettetAv).isEqualTo(endretAv)
            assertThat(this[1].opprettetAvType).isEqualTo(forventetEndretAvType.name)
        }
    }

    private fun rapidMelding(
        fnr: String,
        rekrutteringstreffId: UUID,
        svar: Boolean?,
        treffstatus: String?,
        endretAv: String,
        endretAvPersonbruker: Boolean,
        eventName: String = "rekrutteringstreffSvarOgStatus"
    ): String {
        val svarJson = if (svar != null) """"svar": $svar,""" else ""
        val treffstatusJson = if (treffstatus != null) """"treffstatus": "$treffstatus",""" else ""

        return """
        {
          "@event_name": "$eventName",
          "fnr": "$fnr",
          "rekrutteringstreffId": "$rekrutteringstreffId",
          $svarJson
          $treffstatusJson
          "endretAv": "$endretAv",
          "endretAvPersonbruker": $endretAvPersonbruker,
          "aktørId": "Dummy aktørId"
        }
        """.trimIndent()
    }
}
