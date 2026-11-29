package no.nav.toi

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import no.nav.toi.aktivitetskort.*
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.clients.consumer.internals.AutoOffsetResetStrategy.StrategyType
import org.apache.kafka.clients.producer.MockProducer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.serialization.StringSerializer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.slf4j.LoggerFactory
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AktivitetskortTest {
    private val localEnv = mutableMapOf<String, String>(
        "NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_DATABASE" to "test",
        "NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_USERNAME" to "test",
        "NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_PASSWORD" to "test"
    )
    private val localPostgres = PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
        .waitingFor(Wait.forListeningPort())
        .apply { start() }
        .also { localConfig ->
            localEnv["NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_HOST"] = localConfig.host
            localEnv["NAIS_DATABASE_REKRUTTERINGSBISTAND_AKTIVITETSKORT_AKTIVITETSKORT_DB_PORT"] = localConfig.getMappedPort(5432).toString()
        }
    private val meterRegistry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
    private val databaseConfig = DatabaseConfig(localEnv, meterRegistry)
    private val testRepository = TestRepository(databaseConfig)
    private val repository = Repository(databaseConfig, "http://url/rekrutteringstreff", "http://url/stilling", "http://url/veileder/stilling")
    private val objectMapper = jacksonMapperBuilder().build()

    @BeforeEach
    fun setup() {
        testRepository.slettAlt()
    }

    @AfterAll
    fun teardown() {
        localPostgres.close()
    }

    @Test
    fun `bestill rekrutteringstreff-aktivitetskort`() {
        val producer = MockProducer(true, null, StringSerializer(), StringSerializer())
        val expectedFnr = "00000000029"
        val expectedRekrutteringstreffId = UUID.randomUUID()
        val expectedTittel = "Test Rekrutteringstreff"
        val expectedBeskrivelse = RekrutteringstreffType.beskrivelse
        val expectedStartDato = LocalDate.now().plusDays(1)
        val expectedSluttDato = LocalDate.now().plusDays(2)
        val expectedEndretAv = "testuser"
        val expectedGateAdresse = "Test Sted"
        val expectedPostnummer = "1234"
        val expectedPoststed = "Test Poststed"
        val expectedTid = "18.08.25 kl 08:00-10:00"
        val expectedAktivitetskortId = repository.opprettRekrutteringstreffInvitasjon(
            fnr = expectedFnr,
            rekrutteringstreffId = expectedRekrutteringstreffId,
            tittel = expectedTittel,
            startDato = expectedStartDato,
            sluttDato = expectedSluttDato,
            tid = expectedTid,
            endretAv = expectedEndretAv,
            gateAdresse = expectedGateAdresse,
            postnummer = expectedPostnummer,
            poststed = expectedPoststed
        )

        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()
        assertThat(producer.history()).hasSize(1)
        val record = producer.history().first()
        assertThat(record.topic()).isEqualTo("topic")
        assertThat(record.key()).isEqualTo(expectedAktivitetskortId.toString())
        record.value().let (objectMapper::readTree).apply {
            assertThat(this["messageId"].asString()).isNotBlank()
            assertThat(this["source"].asString()).isEqualTo("REKRUTTERINGSBISTAND")
            assertThat(this["aktivitetskortType"].asString()).isEqualTo("REKRUTTERINGSTREFF")
            assertThat(this["actionType"].asString()).isEqualTo("UPSERT_AKTIVITETSKORT_V1")
            assertThat(this["aktivitetskort"]["id"].asString()).isEqualTo(expectedAktivitetskortId.toString())
            assertThat(this["aktivitetskort"]["personIdent"].asString()).isEqualTo(expectedFnr)
            assertThat(this["aktivitetskort"]["tittel"].asString()).isEqualTo(expectedTittel)
            assertThat(this["aktivitetskort"]["aktivitetStatus"].asString()).isEqualTo("FORSLAG")
            assertThat(this["aktivitetskort"]["startDato"].asString()).isEqualTo(expectedStartDato.toString())
            assertThat(this["aktivitetskort"]["sluttDato"].asString()).isEqualTo(expectedSluttDato.toString())
            assertThat(this["aktivitetskort"]["beskrivelse"].asString()).isEqualTo(expectedBeskrivelse)
            assertThat(this["aktivitetskort"]["endretAv"]["ident"].asString()).isEqualTo(expectedEndretAv)
            assertThat(this["aktivitetskort"]["avtaltMedNav"].asBoolean()).isFalse
            assertThat(this["aktivitetskort"]["detaljer"].isArray).isTrue()
            val expectedDetaljer = objectMapper.readTree("""[{"label":"Sted","verdi":"$expectedGateAdresse, $expectedPostnummer $expectedPoststed"},{"label":"Tid","verdi":"$expectedTid"}]""")
            assertThat(this["aktivitetskort"]["detaljer"]).containsExactlyInAnyOrder(*expectedDetaljer.toList().toTypedArray())
            assertThat(this["aktivitetskort"]["etiketter"].isArray).isTrue()
            assertThat(this["aktivitetskort"]["etiketter"]).isEmpty()
            assertThat(this["aktivitetskort"]["handlinger"].isArray).isTrue()
            assertThat(this["aktivitetskort"]["handlinger"]).hasSize(1)
            assertThat(this["aktivitetskort"]["handlinger"][0]["tekst"].asString()).isEqualTo("Sjekk ut treffet")
            assertThat(this["aktivitetskort"]["handlinger"][0]["subtekst"].asString()).isEqualTo("Sjekk ut treffet og svar")
            assertThat(this["aktivitetskort"]["handlinger"][0]["url"].asString()).isEqualTo("http://url/rekrutteringstreff/$expectedRekrutteringstreffId")
            assertThat(this["aktivitetskort"]["handlinger"][0]["lenkeType"].asString()).isEqualTo("FELLES")
            assertThat(this["aktivitetskort"]["oppgave"].isNull).isTrue()
        }
    }

    @Test
    fun `bestill aktivitetskort for delt stilling`() {
        val producer = MockProducer(true, null, StringSerializer(), StringSerializer())
        val expectedFnr = "00000000029"
        val expectedStillingId = UUID.randomUUID()
        val expectedTittel = "Teststilling"
        val expectedOpprettetAv = "testuser"
        val svarfrist = ZonedDateTime.parse("2026-11-27T00:59:59.999+01:00[Europe/Oslo]")

        val expectedAktivitetskortId = repository.opprettDeltStilling(
            fnr = expectedFnr,
            stillingId = expectedStillingId.toString(),
            tittel = expectedTittel,
            opprettetAv = expectedOpprettetAv,
            messageId = UUID.randomUUID(),
            svarfrist = svarfrist,
        )

        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()

        assertThat(expectedAktivitetskortId).isNotNull()
        assertThat(producer.history()).hasSize(1)
        val record = producer.history().first()
        record.value().let(objectMapper::readTree).apply {
            assertThat(this["messageId"].asString()).isNotBlank()
            assertThat(this["source"].asString()).isEqualTo("REKRUTTERINGSBISTAND")
            assertThat(this["aktivitetskortType"].asString()).isEqualTo("DELE_CV_MED_ARBEIDSGIVER")
            assertThat(this["actionType"].asString()).isEqualTo("UPSERT_AKTIVITETSKORT_V1")
            assertThat(this["aktivitetskort"]["id"].asString()).isEqualTo(expectedAktivitetskortId.toString())
            assertThat(this["aktivitetskort"]["personIdent"].asString()).isEqualTo(expectedFnr)
            assertThat(this["aktivitetskort"]["tittel"].asString()).isEqualTo(expectedTittel)
            assertThat(this["aktivitetskort"]["aktivitetStatus"].asString()).isEqualTo("FORSLAG")
            assertThat(this["aktivitetskort"]["startDato"].isNull).isTrue()
            assertThat(this["aktivitetskort"]["detaljer"].isArray).isTrue()
            assertThat(this["aktivitetskort"]["detaljer"]).hasSize(1)
            assertThat(this["aktivitetskort"]["detaljer"][0]["label"].asString()).isEqualTo("Svarfrist")
            assertThat(this["aktivitetskort"]["detaljer"][0]["verdi"].asString()).isEqualTo("26.\u00A0november\u00A02026")
            assertThat(this["aktivitetskort"]["sluttDato"].isNull).isTrue()
            assertThat(this["aktivitetskort"]["beskrivelse"].asString()).isEqualTo(
                "Nav hjelper en arbeidsgiver med å finne kandidater til en stilling, og tror den kan passe for deg."
            )
            assertThat(this["aktivitetskort"]["endretAv"]["ident"].asString()).isEqualTo(expectedOpprettetAv)
            assertThat(this["aktivitetskort"]["endretAv"]["identType"].asString()).isEqualTo("NAVIDENT")
            assertThat(this["aktivitetskort"]["endretTidspunkt"].isString).isTrue()
            assertThat(ZonedDateTime.parse(this["aktivitetskort"]["endretTidspunkt"].asString())).isNotNull()
            assertThat(this["aktivitetskort"]["avtaltMedNav"].asBoolean()).isFalse
            assertThat(this["aktivitetskort"]["etiketter"].isArray).isTrue()
            assertThat(this["aktivitetskort"]["etiketter"][0]["tekst"].asString()).isEqualTo("Venter på svar fra deg")
            assertThat(this["aktivitetskort"]["etiketter"][0]["sentiment"].asString()).isEqualTo("NEUTRAL")
            assertThat(this["aktivitetskort"]["etiketter"][0].has("kode")).isFalse()
            assertThat(this["aktivitetskort"]["handlinger"].isArray).isTrue()
            val handlinger = this["aktivitetskort"]["handlinger"].toList()
            assertThat(handlinger).hasSize(2)
            assertThat(handlinger.map { it["lenkeType"].asString() }).containsExactlyInAnyOrder("EKSTERN", "INTERN")
            handlinger.forEach {
                assertThat(it["tekst"].asString()).isEqualTo("Sjekk ut stillingen")
                assertThat(it["subtekst"].asString()).isEqualTo("Sjekk ut stillingen og svar")
            }
            assertThat(handlinger.single { it["lenkeType"].asString() == "EKSTERN" }["url"].asString())
                .isEqualTo("http://url/stilling/$expectedStillingId")
            assertThat(handlinger.single { it["lenkeType"].asString() == "INTERN" }["url"].asString())
                .isEqualTo("http://url/veileder/stilling/$expectedStillingId")
            assertThat(this["aktivitetskort"]["oppgave"].isNull).isTrue()
        }
    }

    @Test
    fun `workop skal gi type WORKOP og tilpassede tekster paa aktivitetskortet`() {
        val producer = MockProducer(true, null, StringSerializer(), StringSerializer())
        repository.opprettRekrutteringstreffInvitasjon(
            fnr = "00000000029",
            rekrutteringstreffId = UUID.randomUUID(),
            tittel = "Test WorkOp",
            startDato = LocalDate.now().plusDays(1),
            sluttDato = LocalDate.now().plusDays(2),
            tid = "18.08.25 kl 08:00-10:00",
            endretAv = "testuser",
            gateAdresse = "Test Sted",
            postnummer = "1234",
            poststed = "Test Poststed",
            aktivitetskortType = WorkOpType
        )

        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()

        val tree = producer.history().first().value().let(objectMapper::readTree)
        assertThat(tree["aktivitetskortType"].asString()).isEqualTo("WORKOP")
        assertThat(tree["aktivitetskort"]["beskrivelse"].asString()).isEqualTo(WorkOpType.beskrivelse)

        val etiketter = tree["aktivitetskort"]["etiketter"]
        assertThat(etiketter).isEmpty()

        val handlinger = tree["aktivitetskort"]["handlinger"]
        assertThat(handlinger).hasSize(1)
        assertThat(handlinger[0]["tekst"].asString()).isEqualTo("Sjekk ut WorkOp-en")
        assertThat(handlinger[0]["subtekst"].asString()).isEqualTo("Sjekk ut WorkOp-en og svar")
    }

    @Test
    fun `tittel med spesialtegn skal gi gyldig json og bevares uendret`() {
        val producer = MockProducer(true, null, StringSerializer(), StringSerializer())
        val expectedFnr = "00000000029"
        val expectedRekrutteringstreffId = UUID.randomUUID()
        val expectedTittel = "Jobbtreff og mulighet for jobb deltid\\fulltid\\sommer \"kvelder\"\nog\u00A0helger"
        val expectedAktivitetskortId = repository.opprettRekrutteringstreffInvitasjon(
            fnr = expectedFnr,
            rekrutteringstreffId = expectedRekrutteringstreffId,
            tittel = expectedTittel,
            startDato = LocalDate.now().plusDays(1),
            sluttDato = LocalDate.now().plusDays(2),
            tid = "18.08.25 kl 08:00-10:00",
            endretAv = "testuser",
            gateAdresse = "Test Sted",
            postnummer = "1234",
            poststed = "Test Poststed"
        )

        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()

        assertThat(producer.history()).hasSize(1)
        val record = producer.history().first()
        record.value().let(objectMapper::readTree).apply {
            assertThat(this["aktivitetskort"]["id"].asString()).isEqualTo(expectedAktivitetskortId.toString())
            assertThat(this["aktivitetskort"]["tittel"].asString()).isEqualTo(expectedTittel)
        }
    }

    @Test
    fun `To kjøringer av AktivitetsJobb skal ikke gi duplikater`() {
        val producer = MockProducer(true, null, StringSerializer(), StringSerializer())

        repository.opprettRekrutteringstreffInvitasjon(
            fnr = "00000000029",
            rekrutteringstreffId = UUID.randomUUID(),
            tittel = "Test Rekrutteringstreff",
            startDato = LocalDate.now().plusDays(1),
            sluttDato = LocalDate.now().plusDays(2),
            tid = "Whatever",
            endretAv = "testuser",
            gateAdresse = "Test Sted",
            postnummer = "1234",
            poststed = "Test Poststed"
        )

        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()
        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()

        assertThat(producer.history()).hasSize(1)
    }

    @Test
    fun `manglende Kafka-kvittering skal beholde hendelsen for ny sending`() {
        repository.opprettTestRekrutteringstreffInvitasjon()
        val messageId = testRepository.hentAlleRekrutteringstreffInvitasjoner().single().messageId.toString()
        val producerMedFeil = object : MockProducer<String, String>(true, null, StringSerializer(), StringSerializer()) {
            override fun send(record: ProducerRecord<String, String>): Future<RecordMetadata> =
                CompletableFuture.failedFuture(IllegalStateException("Kafka-kvittering feilet"))
        }

        AktivitetskortJobb(repository, producerMedFeil, LeaderElectionMock(), "topic").run()

        assertThat(repository.hentUsendteAktivitetskortHendelser()).hasSize(1)

        val producer = MockProducer(true, null, StringSerializer(), StringSerializer())
        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()

        assertThat(producer.history()).hasSize(1)
        val melding = objectMapper.readTree(producer.history().single().value())
        assertThat(melding["messageId"].asString()).isEqualTo(messageId)
        assertThat(repository.hentUsendteAktivitetskortHendelser()).isEmpty()
    }

    @Test
    fun `AktivitetsJobb skal ikke feile ved tom database`() {
        val producer = MockProducer(true, null, StringSerializer(), StringSerializer())
        AktivitetskortJobb(repository, producer, LeaderElectionMock(), "topic").run()
        assertThat(producer.history()).isEmpty()
    }

    @Test
    fun `feil ved bestilling av aktivitetskort skal logges`() {
        val logger = LoggerFactory.getLogger(AktivitetskortFeilJobb::class.java.name) as Logger
        val listAppender = ListAppender<ILoggingEvent>()
        listAppender.start()
        logger.addAppender(listAppender)

        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        val topicPartition = org.apache.kafka.common.TopicPartition("feil-kø", 0)
        consumer.assign(listOf(topicPartition))
        consumer.updateBeginningOffsets(mapOf(topicPartition to 0L))

        repository.opprettTestRekrutteringstreffInvitasjon()
        val invitasjon = testRepository.hentAlleRekrutteringstreffInvitasjoner()[0]
        val messageId = invitasjon.messageId

        val jobb = AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø", {_,_->})
        val value = """
            {
              "key": "${UUID.randomUUID()}",
              "source": "REKRUTTERINGSBISTAND",
              "timestamp": "2019-08-24T14:15:22Z",
              "failingMessage": "{\"messageId\":\"$messageId\"}",
              "errorMessage": "DuplikatMeldingFeil Melding allerede handtert, ignorer",
              "errorType": "AKTIVITET_IKKE_FUNNET"
            }
        """.trimIndent()
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 0, UUID.randomUUID().toString(), value))
        jobb.run()
        assertThat(listAppender.list).hasSize(7)
        assertThat(listAppender.list[0].message).contains("Kjører AktivitetskortFeilJobb")
        assertThat(listAppender.list[1].message).contains("Mottok 1 meldinger fra feil-kø")
        assertThat(listAppender.list[2].message).contains("Feil ved bestilling av aktivitetskort: (se securelog)")
        assertThat(listAppender.list[3].message).contains("Feil ved bestilling av aktivitetskort: $value")
        assertThat(listAppender.list[4].message).contains("Skal lagre feil ved bestilling av aktivitetskort i databasen")
        assertThat(listAppender.list[5].message).contains("Lagret feil med bestilling av aktivitetskort")
        assertThat(listAppender.list[6].message).contains("Skal sende usendte feilKøHendelser på rapid")
    }

    @Test
    fun `ikke-relaterte feil i feil-kø skal ikke logges`() {
        val logger = LoggerFactory.getLogger(AktivitetskortFeilJobb::class.java.name) as Logger
        val listAppender = ListAppender<ILoggingEvent>()
        listAppender.start()
        logger.addAppender(listAppender)

        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        val topicPartition = org.apache.kafka.common.TopicPartition("feil-kø", 0)
        consumer.assign(listOf(topicPartition))
        consumer.updateBeginningOffsets(mapOf(topicPartition to 0L))

        repository.opprettTestRekrutteringstreffInvitasjon()
        val messageId = testRepository.hentAlleRekrutteringstreffInvitasjoner()[0].messageId

        val jobb = AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø", {_,_->})
        val value = """
            {
              "key": "$messageId",
              "source": "ARENA_TILTAK_AKTIVITET_ACL",
              "timestamp": "2019-08-24T14:15:22Z",
              "failingMessage": "string",
              "errorMessage": "DuplikatMeldingFeil Melding allerede handtert, ignorer",
              "errorType": "AKTIVITET_IKKE_FUNNET"
            }
        """.trimIndent()
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 0, UUID.randomUUID().toString(), value))
        jobb.run()
        assertThat(listAppender.list).hasSize(4)
        assertThat(listAppender.list[0].message).contains("Kjører AktivitetskortFeilJobb")
        assertThat(listAppender.list[1].message).contains("Mottok 1 meldinger fra feil-kø")
        assertThat(listAppender.list[2].message).contains("Hendelse med source ARENA_TILTAK_AKTIVITET_ACL ignoreres.")
        assertThat(listAppender.list[3].message).contains("Skal sende usendte feilKøHendelser på rapid")
    }

    @Test
    fun `feil ved bestilling skal lagres i db`() {
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        val topicPartition = org.apache.kafka.common.TopicPartition("feil-kø", 0)
        consumer.assign(listOf(topicPartition))
        consumer.updateBeginningOffsets(mapOf(topicPartition to 0L))
        repository.opprettTestRekrutteringstreffInvitasjon()
        val messageId = testRepository.hentAlleRekrutteringstreffInvitasjoner()[0].messageId
        val timestamp = ZonedDateTime.now()
        val failingMessage = """{"messageId":"$messageId"}"""
        val errorMessage = "DuplikatMeldingFeil Melding allerede handtert, ignorer"
        val errorType = ErrorType.DUPLIKATMELDINGFEIL

        val jobb = AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø") { _, _ -> }
        val value = """
        {
          "key": "${UUID.randomUUID()}",
          "source": "REKRUTTERINGSBISTAND",
          "timestamp": "$timestamp",
          "failingMessage": "${failingMessage.replace("\"", "\\\"")}",
          "errorMessage": "$errorMessage",
          "errorType": "$errorType"
        }
    """.trimIndent()
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 0, UUID.randomUUID().toString(), value))
        jobb.run()
        val meldinger = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(meldinger).hasSize(1)
        assertThat(meldinger[0].feil).isNotNull
        meldinger[0].feil!!.apply {
            assertThat(this.timestamp).isCloseTo(timestamp, within(10, ChronoUnit.MILLIS))
            assertThat(this.failingMessage).isEqualTo(failingMessage)
            assertThat(this.errorMessage).isEqualTo(errorMessage)
            assertThat(this.errorType).isEqualTo(errorType)
        }
    }

    @Test
    fun `Urelaterte feil skal ikke lagres i db`() {
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        val topicPartition = org.apache.kafka.common.TopicPartition("feil-kø", 0)
        consumer.assign(listOf(topicPartition))
        consumer.updateBeginningOffsets(mapOf(topicPartition to 0L))
        repository.opprettTestRekrutteringstreffInvitasjon()
        val messageId = testRepository.hentAlleRekrutteringstreffInvitasjoner()[0].messageId

        val jobb = AktivitetskortFeilJobb(repository,consumer, LeaderElectionMock(), "feil-kø", {_,_->})
        val value = """
            {
              "key": "$messageId",
              "source": "ARENA_TILTAK_AKTIVITET_ACL",
              "timestamp": "2019-08-24T14:15:22Z",
              "failingMessage": "string",
              "errorMessage": "DuplikatMeldingFeil Melding allerede handtert, ignorer",
              "errorType": "AKTIVITET_IKKE_FUNNET"
            }
        """.trimIndent()
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 0, UUID.randomUUID().toString(), value))
        jobb.run()
        val meldinger = testRepository.hentAlleRekrutteringstreffInvitasjoner()
        assertThat(meldinger).hasSize(1)
        assertThat(meldinger[0].feil).isNull()
    }

    @Test
    fun `feilkø-hendelse for rekrutteringstreffinvitasjon skal føre til melding på rapid`() {
        repository.opprettTestRekrutteringstreffInvitasjon()
        val invitasjon = testRepository.hentAlleRekrutteringstreffInvitasjoner().first()
        val errorMessage = "Duplikat prøvd opprettet"
        val errorType = ErrorType.DUPLIKATMELDINGFEIL
        repository.lagreFeilkøHendelse(invitasjon.messageId, "{}", errorMessage, errorType)

        val rapid = TestRapid()
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø", rapid::publish).run()
        assertThat(rapid.inspektør.size).isEqualTo(1)
        rapid.inspektør.message(0).apply {
            assertThat(this["@event_name"].asString()).isEqualTo("aktivitetskort-feil-rekrutteringstreff")
            assertThat(this["fnr"].asString()).isEqualTo(invitasjon.fnr)
            assertThat(this["aktivitetskortId"].asString()).isEqualTo(invitasjon.aktivitetskortId.toString())
            assertThat(this["aktivitetskortType"].asString()).isEqualTo(RekrutteringstreffType.akaasType)
            assertThat(this.has("stillingId")).isFalse()
            assertThat(this["rekrutteringstreffId"].asString()).isEqualTo(invitasjon.rekrutteringstreffId.toString())
            assertThat(this["endretAv"].asString()).isEqualTo(invitasjon.endretAv)
            assertThat(this["messageId"].asString()).isEqualTo(invitasjon.messageId.toString())
            assertThat(this["errorMessage"].asString()).isEqualTo(errorMessage)
            assertThat(this["errorType"].asString()).isEqualTo(errorType.name)
            assertThat(this["timestamp"].asString().let(ZonedDateTime::parse)).isCloseTo(ZonedDateTime.now(), within(1, ChronoUnit.SECONDS))
        }
    }

    @Test
    fun `feilkø-hendelse for delt stilling skal føre til melding på rapid`() {
        val stillingId = UUID.randomUUID()
        repository.opprettDeltStilling(
            fnr = "00000000029",
            stillingId = stillingId.toString(),
            tittel = "Teststilling",
            opprettetAv = "testuser",
            messageId = UUID.randomUUID(),
            svarfrist = ZonedDateTime.now().plusDays(2),
        )
        val deltStilling = testRepository.hentAlleRekrutteringsbistandStillinger().single()
        val errorMessage = "Aktivitetskortet ble avvist"
        val errorType = ErrorType.ULOVLIG_ENDRING
        repository.lagreFeilkøHendelse(deltStilling.messageId, "{}", errorMessage, errorType)

        val rapid = TestRapid()
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø", rapid::publish).run()

        assertThat(rapid.inspektør.size).isEqualTo(1)
        rapid.inspektør.message(0).apply {
            assertThat(this["@event_name"].asString()).isEqualTo("aktivitetskort-feil-deltstilling")
            assertThat(this["fnr"].asString()).isEqualTo(deltStilling.fnr)
            assertThat(this["aktivitetskortId"].asString()).isEqualTo(deltStilling.aktivitetskortId.toString())
            assertThat(this["aktivitetskortType"].asString()).isEqualTo(DeleCvMedArbeidsgiverType.dbType)
            assertThat(this["stillingId"].asString()).isEqualTo(stillingId.toString())
            assertThat(this.has("rekrutteringstreffId")).isFalse()
            assertThat(this["endretAv"].asString()).isEqualTo(deltStilling.endretAv)
            assertThat(this["messageId"].asString()).isEqualTo(deltStilling.messageId.toString())
            assertThat(this["errorMessage"].asString()).isEqualTo(errorMessage)
            assertThat(this["errorType"].asString()).isEqualTo(errorType.name)
        }
    }

    @Test
    fun `feilkø-hendelse skal bare sendes 1 gang på rapid`() {
        repository.opprettTestRekrutteringstreffInvitasjon()
        val invitasjon = testRepository.hentAlleRekrutteringstreffInvitasjoner().first()
        val errorMessage = "Duplikat prøvd opprettet"
        val errorType = ErrorType.DUPLIKATMELDINGFEIL
        repository.lagreFeilkøHendelse(invitasjon.messageId, "{}", errorMessage, errorType)

        val rapid = TestRapid()
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø", rapid::publish).apply {
            run()
            run()
        }
        assertThat(rapid.inspektør.size).isEqualTo(1)
    }

    @Test
    fun `ved feil midt i en batch skal kun offset for prosesserte meldinger committes`() {
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        val topicPartition = org.apache.kafka.common.TopicPartition("feil-kø", 0)
        consumer.assign(listOf(topicPartition))
        consumer.updateBeginningOffsets(mapOf(topicPartition to 0L))

        repository.opprettTestRekrutteringstreffInvitasjon()
        val messageId = testRepository.hentAlleRekrutteringstreffInvitasjoner()[0].messageId

        val gyldigMelding = """
            {
              "key": "${UUID.randomUUID()}",
              "source": "REKRUTTERINGSBISTAND",
              "timestamp": "2019-08-24T14:15:22Z",
              "failingMessage": "{\"messageId\":\"$messageId\"}",
              "errorMessage": "DuplikatMeldingFeil Melding allerede handtert, ignorer",
              "errorType": "DUPLIKATMELDINGFEIL"
            }
        """.trimIndent()
        val ugyldigMelding = "{ dette er ikke gyldig json"

        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 0, UUID.randomUUID().toString(), gyldigMelding))
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 1, UUID.randomUUID().toString(), ugyldigMelding))
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 2, UUID.randomUUID().toString(), gyldigMelding))

        AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø") { _, _ -> }.run()

        val committedOffset = consumer.committed(setOf(topicPartition))[topicPartition]?.offset()
        assertThat(committedOffset).isEqualTo(1L)

        val lagredeFeilmeldinger = testRepository.hentAlleRekrutteringstreffInvitasjoner().mapNotNull { it.feil }
        assertThat(lagredeFeilmeldinger).hasSize(1)
    }

    @Test
    fun `ved suksess skal committed offset peke forbi siste prosesserte melding`() {
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        val topicPartition = org.apache.kafka.common.TopicPartition("feil-kø", 0)
        consumer.assign(listOf(topicPartition))
        consumer.updateBeginningOffsets(mapOf(topicPartition to 0L))

        repository.opprettTestRekrutteringstreffInvitasjon()
        val messageId = testRepository.hentAlleRekrutteringstreffInvitasjoner()[0].messageId

        val gyldigMelding = """
            {
              "key": "${UUID.randomUUID()}",
              "source": "REKRUTTERINGSBISTAND",
              "timestamp": "2019-08-24T14:15:22Z",
              "failingMessage": "{\"messageId\":\"$messageId\"}",
              "errorMessage": "DuplikatMeldingFeil Melding allerede handtert, ignorer",
              "errorType": "DUPLIKATMELDINGFEIL"
            }
        """.trimIndent()

        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 0, UUID.randomUUID().toString(), gyldigMelding))
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 1, UUID.randomUUID().toString(), gyldigMelding))
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 2, UUID.randomUUID().toString(), gyldigMelding))

        AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø") { _, _ -> }.run()

        val committedOffset = consumer.committed(setOf(topicPartition))[topicPartition]?.offset()
        assertThat(committedOffset).isEqualTo(3L)
    }

    @Test
    fun `ved feil på første melding skal offset ikke flyttes forbi den`() {
        val consumer = MockConsumer<String, String>(StrategyType.EARLIEST.toString())
        val topicPartition = org.apache.kafka.common.TopicPartition("feil-kø", 0)
        consumer.assign(listOf(topicPartition))
        consumer.updateBeginningOffsets(mapOf(topicPartition to 0L))

        val ugyldigMelding = "{ dette er ikke gyldig json"

        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 0, UUID.randomUUID().toString(), ugyldigMelding))
        consumer.addRecord(ConsumerRecord(topicPartition.topic(), topicPartition.partition(), 1, UUID.randomUUID().toString(), ugyldigMelding))

        AktivitetskortFeilJobb(repository, consumer, LeaderElectionMock(), "feil-kø") { _, _ -> }.run()

        val committedOffset = consumer.committed(setOf(topicPartition))[topicPartition]?.offset()
        assertThat(committedOffset).isEqualTo(0L)

        val lagredeFeilmeldinger = testRepository.hentAlleRekrutteringstreffInvitasjoner().mapNotNull { it.feil }
        assertThat(lagredeFeilmeldinger).isEmpty()
    }
}

private fun Repository.opprettTestRekrutteringstreffInvitasjon() {
    opprettRekrutteringstreffInvitasjon(
        fnr = "00000000029",
        rekrutteringstreffId = UUID.randomUUID(),
        tittel = "Test Rekrutteringstreff",
        startDato = LocalDate.now().plusDays(1),
        sluttDato = LocalDate.now().plusDays(2),
        tid = "Whatever",
        endretAv = "testuser",
        gateAdresse = "Test Sted",
        postnummer = "1234",
        poststed = "Test Poststed"
    )
}
