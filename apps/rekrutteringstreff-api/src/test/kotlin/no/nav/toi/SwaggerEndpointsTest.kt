package no.nav.toi

import no.nav.toi.rekrutteringstreff.TestDatabase
import no.nav.toi.ubruktPortnrFra10000.ubruktPortnr
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SwaggerEndpointsTest {

    private val appPort = ubruktPortnr()
    private val infra = TestInfrastructureContext(dataSource = TestDatabase().dataSource)
    private val app = App(
        ctx = ApplicationContext(infra),
        port = appPort,
    )

    @BeforeAll
    fun setUp() {
        app.start()
    }

    @AfterAll
    fun tearDown() {
        app.close()
    }

    @ParameterizedTest
    @ValueSource(strings = ["/swagger", "/openapi"])
    fun `swagger endpoints respond ok`(endpoint: String) {
        val baseUrl = "http://localhost:$appPort"
        val response = httpGet("$baseUrl$endpoint")
        assertThat(response.statusCode()).isEqualTo(200)
    }

    @Test
    fun `409 ved sletting av arbeidsgiver dokumenterer tallene flatt på toppnivå`() {
        val spesifikasjon = JacksonConfig.mapper.readTree(httpGet("http://localhost:$appPort/openapi").body())
        val skjemaRef = spesifikasjon.path("paths").path("/api/rekrutteringstreff/{id}/arbeidsgiver/{arbeidsgiverId}")
            .path("delete").path("responses").path("409").path("content").path("application/json")
            .path("schema").path("\$ref").asString()
        val skjema = spesifikasjon.path("components").path("schemas").path(skjemaRef.substringAfterLast("/"))
        val egenskaper = skjema.path("properties")

        assertThat(egenskaper.propertyNames().toList()).containsExactlyInAnyOrder(
            "type", "title", "status", "detail", "instance", "timestamp", "traceid", "hint", "feil",
            "personerIRom", "interesser", "intervjufordelinger", "vurderinger",
        )
        listOf("personerIRom", "interesser", "intervjufordelinger", "vurderinger").forEach {
            assertThat(egenskaper.path(it).path("type").asString()).isEqualTo("integer")
        }
    }
}
