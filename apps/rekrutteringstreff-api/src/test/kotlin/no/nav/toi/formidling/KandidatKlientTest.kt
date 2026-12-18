package no.nav.toi.formidling

import com.github.tomakehurst.wiremock.client.MappingBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.put
import com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.stubFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.verify
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import com.github.tomakehurst.wiremock.stubbing.Scenario
import no.nav.toi.AccessTokenClient
import no.nav.toi.httpClient
import no.nav.toi.jobbsoker.Etternavn
import no.nav.toi.jobbsoker.Fornavn
import no.nav.toi.jobbsoker.Fødselsnummer
import no.nav.toi.jobbsoker.Jobbsøker
import no.nav.toi.jobbsoker.JobbsøkerStatus
import no.nav.toi.jobbsoker.PersonTreffId
import no.nav.toi.rekrutteringstreff.TreffId
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Kandidat-api svarer 409 uten body når kandidaten finnes fra før, og 409 med `ProblemDetails` ved versjonskonflikt
 * på lista. Bare konflikten prøves på nytt, og en konflikt som varer, er en feil.
 */
@WireMockTest
class KandidatKlientTest {
    private val kandidatlisteId = UUID.randomUUID()
    private val formidlingSti = "/kandidatlister/$kandidatlisteId/formidlingeravusynligkandidat"
    private val fødselsnummer = Fødselsnummer("00000000001")

    @BeforeEach
    fun stubToken() {
        stubFor(
            post(urlPathEqualTo("/token")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"access_token":"test-token","expires_in":3600}"""),
            ),
        )
    }

    @Test
    fun `versjonskonflikt ved formidling gir nytt forsøk som lagrer kandidaten`(wireMock: WireMockRuntimeInfo) {
        stubFørstKonfliktSå({ post(urlPathEqualTo(formidlingSti)) }, 201)

        assertThatCode { leggTil(wireMock) }.doesNotThrowAnyException()

        verify(2, postRequestedFor(urlPathEqualTo(formidlingSti)))
    }

    @Test
    fun `kandidat som allerede er på lista gir 409 uten body og regnes som lagt til uten nytt forsøk`(wireMock: WireMockRuntimeInfo) {
        stubFor(post(urlPathEqualTo(formidlingSti)).willReturn(aResponse().withStatus(409)))

        assertThatCode { leggTil(wireMock) }.doesNotThrowAnyException()

        verify(1, postRequestedFor(urlPathEqualTo(formidlingSti)))
    }

    @Test
    fun `versjonskonflikt i alle forsøk ved formidling gir feil`(wireMock: WireMockRuntimeInfo) {
        stubFor(post(urlPathEqualTo(formidlingSti)).willReturn(versjonskonflikt()))

        assertThatThrownBy { leggTil(wireMock) }.isInstanceOf(KandidatKlientException::class.java)

        verify(3, postRequestedFor(urlPathEqualTo(formidlingSti)))
    }

    @Test
    fun `versjonskonflikt ved endring av utfall gir nytt forsøk`(wireMock: WireMockRuntimeInfo) {
        stubFørstKonfliktSå({ put(urlPathEqualTo("$formidlingSti/utfall")) }, 204)

        assertThatCode {
            klient(wireMock).endreUtfall(kandidatlisteId, fødselsnummer, KandidatUtfall.PRESENTERT, "1234", "innkommende-token")
        }.doesNotThrowAnyException()

        verify(2, putRequestedFor(urlPathEqualTo("$formidlingSti/utfall")))
    }

    private fun stubFørstKonfliktSå(
        lagForespørsel: () -> MappingBuilder,
        status: Int,
    ) {
        stubFor(
            lagForespørsel().inScenario("konflikt").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(versjonskonflikt())
                .willSetStateTo("løst"),
        )
        stubFor(
            lagForespørsel().inScenario("konflikt").whenScenarioStateIs("løst")
                .willReturn(aResponse().withStatus(status)),
        )
    }

    private fun versjonskonflikt() = aResponse()
        .withStatus(409)
        .withHeader("Content-Type", "application/problem+json")
        .withBody("""{"status":409,"feil":"Noen andre har endret kandidatlisten. Last inn siden på nytt og prøv igjen."}""")

    private fun leggTil(wireMock: WireMockRuntimeInfo) =
        klient(wireMock).leggTilPersonerPåKandidatliste(
            kandidatlisteId = kandidatlisteId,
            stillingId = UUID.randomUUID(),
            jobbsøker = Jobbsøker(
                personTreffId = PersonTreffId(UUID.randomUUID()),
                treffId = TreffId(UUID.randomUUID()),
                fødselsnummer = fødselsnummer,
                fornavn = Fornavn("Testperson"),
                etternavn = Etternavn("Testesen"),
                kontor = null,
                veilederNavn = null,
                veilederNavIdent = null,
                status = JobbsøkerStatus.LAGT_TIL,
            ),
            navKontorVeileder = "1234",
            userToken = "innkommende-token",
        )

    private fun klient(wireMock: WireMockRuntimeInfo) = KandidatKlient(
        kandidatApiUrl = wireMock.httpBaseUrl,
        kandidatApiScope = "api://kandidat-api/.default",
        accessTokenClient = AccessTokenClient(
            secret = "secret",
            clientId = "client-id",
            azureUrl = "${wireMock.httpBaseUrl}/token",
            httpClient = httpClient,
        ),
        httpClient = httpClient,
    )
}
