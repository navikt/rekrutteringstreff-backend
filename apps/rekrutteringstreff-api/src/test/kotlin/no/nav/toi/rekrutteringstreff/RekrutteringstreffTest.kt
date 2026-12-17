package no.nav.toi.rekrutteringstreff

import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.client.WireMock.*
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import no.nav.toi.*
import no.nav.toi.arbeidsgiver.*
import no.nav.toi.jobbsoker.*
import no.nav.toi.jobbsoker.sok.JobbsøkerSokRepository
import no.nav.toi.rekrutteringstreff.dto.FellesHendelseOutboundDto
import no.nav.toi.rekrutteringstreff.dto.OppdaterRekrutteringstreffDto
import no.nav.toi.rekrutteringstreff.dto.RekrutteringstreffDto
import no.nav.toi.ubruktPortnrFra10000.ubruktPortnr
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.*

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@WireMockTest
class RekrutteringstreffTest {

    val endepunktRekrutteringstreff = "/api/rekrutteringstreff"

    private val mapper = JacksonConfig.mapper
    private val db = TestDatabase()
    private val appPort = ubruktPortnr()

    private lateinit var infra: TestInfrastructureContext

    private lateinit var app: App

    @BeforeAll
    fun setUp(wmInfo: WireMockRuntimeInfo) {
        infra = TestInfrastructureContext(dataSource = db.dataSource, modiaKlientUrl = wmInfo.httpBaseUrl).also { it.start() }
        app = App(ctx = ApplicationContext(infra), port = appPort).also { it.start() }
    }

    @AfterAll
    fun tearDown() {
        infra.stop()
        app.close()
    }

    @BeforeEach
    fun setUpStubs() {
        stubFor(
            get(urlPathEqualTo("/api/context/v2/aktivenhet"))
                .willReturn(
                    WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                            {
                                "aktivEnhet": "1234"
                            }
                            """.trimIndent()
                        )
                )
        )
    }

    @AfterEach
    fun reset() {
        db.slettAlt()
    }

    @Test
    fun opprettRekrutteringstreff() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val gyldigStatus = RekrutteringstreffStatus.UTKAST
        val response = httpPost(
            "http://localhost:$appPort/api/rekrutteringstreff",
            "{}",
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(201)
        val json = mapper.readTree(response.body())
        val postId = json.get("id").asString()
        assertThat(postId).isNotEmpty()

        val rekrutteringstreff = db.hentAlleRekrutteringstreff().first()
        assertThat(rekrutteringstreff.tittel).isEqualTo("Nytt rekrutteringstreff")
        assertThat(rekrutteringstreff.kategori).isEqualTo(RekrutteringstreffKategori.REKRUTTERINGSTREFF)
        assertThat(rekrutteringstreff.beskrivelse).isNull()
        assertThat(rekrutteringstreff.fraTid).isNull()
        assertThat(rekrutteringstreff.tilTid).isNull()
        assertThat(rekrutteringstreff.svarfrist).isNull()
        assertThat(rekrutteringstreff.gateadresse).isNull()
        assertThat(rekrutteringstreff.postnummer).isNull()
        assertThat(rekrutteringstreff.poststed).isNull()
        assertThat(rekrutteringstreff.status.name).isEqualTo(gyldigStatus.name)
        assertThat(rekrutteringstreff.opprettetAvNavkontorEnhetId).isEqualTo("1234")
        assertThat(rekrutteringstreff.opprettetAvPersonNavident).isEqualTo(navIdent)
        assertThat(rekrutteringstreff.id.somString).isEqualTo(postId)
        assertThat(rekrutteringstreff.sistEndretAv).isEqualTo(navIdent)
        assertThat(rekrutteringstreff.synligISøk).isTrue()
    }

    @Test
    fun `opprett rekrutteringstreff med synligISøk false lagres som synlig i søk`() {
        val token = infra.authServer.lagToken(infra.authPort, navIdent = "A123456")

        val response = httpPost(
            "http://localhost:$appPort/api/rekrutteringstreff",
            """{"kategori":"REKRUTTERINGSTREFF","synligISøk":false}""",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(201)
        assertThat(db.hentAlleRekrutteringstreff().single().synligISøk).isTrue()
    }

    @Test
    fun `opprett rekrutteringstreff med ugyldig request body gir 400`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)

        val response = httpPost(
            "http://localhost:$appPort/api/rekrutteringstreff",
            """ikke json i det hele tatt""",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(400)
    }

    @Test
    fun `opprett rekrutteringstreff med ugyldig JSON gir 400`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)

        val response = httpPost(
            "http://localhost:$appPort/api/rekrutteringstreff",
            """{opprettetAvNavkontorEnhetId: "mangler quotes på nøkkel"}""",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(400)
    }

    @Test
    fun hentRekrutteringstreff() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val originalTittel = "Spesifikk Tittel"

        db.opprettRekrutteringstreffIDatabase(
            navIdent,
            tittel = originalTittel,
        )
        val opprettetRekrutteringstreff = db.hentAlleRekrutteringstreff().first()
        val response = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${opprettetRekrutteringstreff.id}",
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(200)
        val rekrutteringstreff = mapper.readValue(response.body(), RekrutteringstreffDto::class.java)
        assertThat(rekrutteringstreff.tittel).isEqualTo(originalTittel)
    }

    @Test
    fun `henting av skjult eller slettet treff skal gi 410`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val originalTittel = "Spesifikk Tittel"

        val slettetTreffId = db.opprettRekrutteringstreffMedAlleFelter(
            navIdent,
            tittel = originalTittel,
            status = RekrutteringstreffStatus.SLETTET
        )
        val skjultTreffId = db.opprettRekrutteringstreffMedAlleFelter(
            navIdent,
            tittel = originalTittel,
            status = RekrutteringstreffStatus.SKJULT
        )
        val responseForSlettetTreff = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${slettetTreffId}",
            token.serialize()
        )
        val responseForSkjultTreff = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${skjultTreffId}",
            token.serialize()
        )
        assertThat(responseForSlettetTreff.statusCode()).isEqualTo(410)
        assertThat(responseForSkjultTreff.statusCode()).isEqualTo(410)
    }

    @Test
    fun `eier skal kunne hente eget workop`() {
        val eier = "A123456"
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = eier,
            kategori = RekrutteringstreffKategori.WORKOP,
        )
        val token = infra.authServer.lagToken(infra.authPort, navIdent = eier)

        val response = httpGet("http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somString}", token.serialize())

        assertThat(response.statusCode()).isEqualTo(200)
    }

    private fun workOpLesetilgangCases() = listOf(
        Arguments.of(AzureAdRoller.arbeidsgiverrettet, 200),
        Arguments.of(AzureAdRoller.jobbsøkerrettet, 200),
        Arguments.of(AzureAdRoller.utvikler, 200),
        Arguments.of(AzureAdRoller.modiaGenerell, 403),
        Arguments.of(AzureAdRoller.modiaOppfølging, 403),
    )

    @ParameterizedTest
    @MethodSource("workOpLesetilgangCases")
    fun `direkte oppslag paa WorkOp krever rolle men ikke eierskap`(rolle: UUID, forventetStatus: Int) {
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = "SYNTETISK-EIER",
            tittel = "Syntetisk WorkOp",
            kategori = RekrutteringstreffKategori.WORKOP,
        )
        val token = infra.authServer.lagToken(
            infra.authPort, navIdent = "SYNTETISK-IKKE-EIER", groups = listOf(rolle),
        )

        val response = httpGet("http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somString}", token.serialize())

        assertThat(response.statusCode()).isEqualTo(forventetStatus)
        if (forventetStatus == 200) {
            val treff = mapper.readValue(response.body(), RekrutteringstreffDto::class.java)
            assertThat(treff.id).isEqualTo(treffId.somUuid)
            assertThat(treff.tittel).isEqualTo("Syntetisk WorkOp")
            assertThat(treff.eierOgKontor.map { it.navIdent }).containsExactly("SYNTETISK-EIER")
        }
    }

    @Test
    fun `WorkOp via direkte lenke gir eiertilgang foerst etter selvinnmelding`() {
        val eier = "SYNTETISK-EIER"
        val medeier = "SYNTETISK-MEDEIER"
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = eier, tittel = "Syntetisk WorkOp", kategori = RekrutteringstreffKategori.WORKOP, synligISøk = false
        )
        val token = infra.authServer.lagToken(
            infra.authPort, navIdent = medeier, groups = listOf(AzureAdRoller.arbeidsgiverrettet),
        ).serialize()
        val url = "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somString}"
        val sokUrl = "http://localhost:$appPort$endepunktRekrutteringstreff/sok?visning=alle&kategorier=WORKOP"
        val gjennomforingUrl = "$url/treffgjennomforing-og-oppfolging"
        val stegUrl = "$url/treffgjennomforing/steg"
        val stegBody = """{"steg":"OPPSUMMERING"}"""

        val oppslag = httpGet(url, token)
        assertThat(oppslag.statusCode()).isEqualTo(200)
        val treff = mapper.readValue(oppslag.body(), RekrutteringstreffDto::class.java)
        val oppdatering = mapper.writeValueAsString(
            OppdaterRekrutteringstreffDto.opprettFra(treff).copy(beskrivelse = "Syntetisk oppdatert beskrivelse")
        )
        val sokFor = httpGet(sokUrl, token)
        assertThat(sokFor.statusCode()).isEqualTo(200)
        assertThat(mapper.readTree(sokFor.body())["treff"].size()).isZero()
        assertThat(httpGet(gjennomforingUrl, token).statusCode()).isEqualTo(403)
        assertThat(httpPut(stegUrl, stegBody, token).statusCode()).isEqualTo(403)
        assertThat(httpPut(url, oppdatering, token).statusCode()).isEqualTo(403)

        assertThat(httpPut("$url/eiere/meg", """{"eierNavn":"Syntetisk Testmedarbeider"}""", token).statusCode())
            .isEqualTo(200)
        val etterInnmelding = httpGet(url, token)
        assertThat(etterInnmelding.statusCode()).isEqualTo(200)
        val oppdatertTreff = mapper.readValue(etterInnmelding.body(), RekrutteringstreffDto::class.java)
        assertThat(oppdatertTreff.eierOgKontor.map { it.navIdent }).containsExactlyInAnyOrder(eier, medeier)
        assertThat(httpGet(gjennomforingUrl, token).statusCode()).isEqualTo(200)
        assertThat(httpPut(stegUrl, stegBody, token).statusCode()).isEqualTo(200)
        assertThat(httpPut(url, oppdatering, token).statusCode()).isEqualTo(200)
        val sokEtter = httpGet(sokUrl, token)
        assertThat(sokEtter.statusCode()).isEqualTo(200)
        assertThat(mapper.readTree(sokEtter.body())["treff"].values().map { it["id"].asString() })
            .containsExactly(treffId.somString)
        val lagret = httpGet(url, token)
        assertThat(lagret.statusCode()).isEqualTo(200)
        assertThat(mapper.readTree(lagret.body())["beskrivelse"].asString()).isEqualTo("Syntetisk oppdatert beskrivelse")
    }

    @Test
    fun `jobbsokerrettet kan lese WorkOp men ikke melde seg inn som eier`() {
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = "SYNTETISK-EIER", tittel = "Syntetisk WorkOp", kategori = RekrutteringstreffKategori.WORKOP,
        )
        val token = infra.authServer.lagToken(
            infra.authPort, navIdent = "SYNTETISK-IKKE-EIER", groups = listOf(AzureAdRoller.jobbsøkerrettet),
        ).serialize()
        val url = "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somString}"

        assertThat(httpGet(url, token).statusCode()).isEqualTo(200)
        assertThat(httpPut("$url/eiere/meg", "{}", token).statusCode()).isEqualTo(403)
        assertThat(db.hentEierrader(treffId).map { it.navIdent }).containsExactly("SYNTETISK-EIER")
        assertThat(httpGet("$url/treffgjennomforing-og-oppfolging", token).statusCode()).isEqualTo(403)
    }

    @Test
    fun `veileder uten eierskap skal fortsatt se ordinaert rekrutteringstreff`() {
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = "A123456",
            kategori = RekrutteringstreffKategori.REKRUTTERINGSTREFF,
        )
        val token = infra.authServer.lagToken(infra.authPort, navIdent = "B654321")

        val response = httpGet("http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somString}", token.serialize())

        assertThat(response.statusCode()).isEqualTo(200)
    }

    @Test
    fun `borger skal kunne hente WorkOp`() {
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = "A123456",
            kategori = RekrutteringstreffKategori.WORKOP,
        )
        val token = infra.authServer.lagTokenBorger(infra.authPort)

        val response = httpGet("http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somString}", token.serialize())

        assertThat(response.statusCode()).isEqualTo(200)
    }

    @Test
    fun oppdaterRekrutteringstreff() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        db.opprettRekrutteringstreffIDatabase(navIdent)
        val created = db.hentAlleRekrutteringstreff().first()
        val updateDto = OppdaterRekrutteringstreffDto(
            tittel = "Original Tittel",
            beskrivelse = "Oppdatert beskrivelse",
            fraTid = nowOslo().minusHours(2),
            tilTid = nowOslo().plusHours(3),
            svarfrist = nowOslo().minusDays(1),
            gateadresse = "Oppdatert Gateadresse",
            postnummer = "1234",
            poststed = "Oslo",
            kommune = "Oppdatert Kommune",
            kommunenummer = "0301",
            fylke = "Oppdatert fylke",
            fylkesnummer = "03",
            synligISøk = true
        )
        val response = httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${created.id}",
            mapper.writeValueAsString(updateDto),
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(200)
        val updatedDto = mapper.readValue(response.body(), RekrutteringstreffDto::class.java)
        assertThat(updatedDto.tittel).isEqualTo(updateDto.tittel)
        assertThat(updatedDto.beskrivelse).isEqualTo(updateDto.beskrivelse)
        assertThat(updatedDto.fraTid).isEqualTo(updateDto.fraTid)
        assertThat(updatedDto.tilTid).isEqualTo(updateDto.tilTid)
        assertThat(updatedDto.svarfrist).isEqualTo(updateDto.svarfrist)
        assertThat(updatedDto.gateadresse).isEqualTo(updateDto.gateadresse)
        assertThat(updatedDto.postnummer).isEqualTo(updateDto.postnummer)
        assertThat(updatedDto.poststed).isEqualTo(updateDto.poststed)
        assertThat(updatedDto.sistEndretAv).isEqualTo(navIdent)
        assertThat(created.sistEndret).isBefore(updatedDto.sistEndret)
    }

    @Test
    fun `eier kan endre synligISøk på WorkOp og utelatt felt beholder lagret verdi`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent).serialize()
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = navIdent, kategori = RekrutteringstreffKategori.WORKOP, synligISøk = false
        )
        val url = "http://localhost:$appPort/api/rekrutteringstreff/${treffId.somString}"
        val treff = mapper.readValue(httpGet(url, token).body(), RekrutteringstreffDto::class.java)
        assertThat(treff.synligISøk).isFalse()

        val slåPå = httpPut(
            url,
            mapper.writeValueAsString(OppdaterRekrutteringstreffDto.opprettFra(treff).copy(synligISøk = true)),
            token
        )
        assertThat(slåPå.statusCode()).isEqualTo(200)
        assertThat(mapper.readValue(slåPå.body(), RekrutteringstreffDto::class.java).synligISøk).isTrue()

        val utenFelt = httpPut(
            url,
            mapper.writeValueAsString(OppdaterRekrutteringstreffDto.opprettFra(treff).copy(synligISøk = null)),
            token
        )
        assertThat(utenFelt.statusCode()).isEqualTo(200)
        assertThat(mapper.readValue(utenFelt.body(), RekrutteringstreffDto::class.java).synligISøk).isTrue()

        val slåAv = httpPut(
            url,
            mapper.writeValueAsString(OppdaterRekrutteringstreffDto.opprettFra(treff).copy(synligISøk = false)),
            token
        )
        assertThat(slåAv.statusCode()).isEqualTo(200)
        assertThat(mapper.readValue(slåAv.body(), RekrutteringstreffDto::class.java).synligISøk).isFalse()
    }

    @Test
    fun `oppdater rekrutteringstreff med synligISøk false lagres som synlig i søk`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent).serialize()
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = navIdent, kategori = RekrutteringstreffKategori.REKRUTTERINGSTREFF
        )
        val url = "http://localhost:$appPort/api/rekrutteringstreff/${treffId.somString}"
        val treff = mapper.readValue(httpGet(url, token).body(), RekrutteringstreffDto::class.java)

        val response = httpPut(
            url,
            mapper.writeValueAsString(OppdaterRekrutteringstreffDto.opprettFra(treff).copy(synligISøk = false)),
            token
        )

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(mapper.readValue(response.body(), RekrutteringstreffDto::class.java).synligISøk).isTrue()
    }

    @Test
    fun `ikke-eier kan ikke endre synligISøk på WorkOp`() {
        val treffId = db.opprettRekrutteringstreffMedEierOgKontor(
            navIdent = "A123456", kategori = RekrutteringstreffKategori.WORKOP, synligISøk = false
        )
        val token = infra.authServer.lagToken(infra.authPort, navIdent = "B654321").serialize()
        val url = "http://localhost:$appPort/api/rekrutteringstreff/${treffId.somString}"
        val treff = mapper.readValue(httpGet(url, token).body(), RekrutteringstreffDto::class.java)

        val response = httpPut(
            url,
            mapper.writeValueAsString(OppdaterRekrutteringstreffDto.opprettFra(treff).copy(synligISøk = true)),
            token
        )

        assertThat(response.statusCode()).isEqualTo(403)
        assertThat(db.hentAlleRekrutteringstreff().single().synligISøk).isFalse()
    }

    @Test
    fun `oppdater rekrutteringstreff med endret tittel uten kiLoggId gir 422`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        db.opprettRekrutteringstreffIDatabase(navIdent, tittel = "Gammel tittel")
        val created = db.hentAlleRekrutteringstreff().first()
        val updateDto = OppdaterRekrutteringstreffDto(
            tittel = "Ny tittel", // Endrer tittel uten å oppgi kiLoggId
            beskrivelse = null,
            fraTid = null,
            tilTid = null,
            svarfrist = null,
            gateadresse = null,
            postnummer = null,
            poststed = null,
            kommune = null,
            kommunenummer = null,
            fylke = null,
            fylkesnummer = null,
            synligISøk = null
        )
        val response = httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${created.id}",
            mapper.writeValueAsString(updateDto),
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(422)
        assertThat(response.body()).contains("KI_VALIDERING_MANGLER")
    }

    @Test
    fun `oppdater rekrutteringstreff med endret tittel og gyldig kiLoggId gir 200`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent, tittel = "Gammel tittel")
        val created = db.hentAlleRekrutteringstreff().first()

        // Opprett KI-logg for den nye tittelen
        val kiLoggRepository = no.nav.toi.rekrutteringstreff.ki.KiLoggRepository(db.dataSource)
        val loggId = kiLoggRepository.insert(
            no.nav.toi.rekrutteringstreff.ki.KiLoggInsert(
                treffId = treffId.somUuid,
                feltType = "tittel",
                spørringFraFrontend = "Ny tittel",
                spørringFiltrert = "Ny tittel",
                systemprompt = "prompt",
                ekstraParametreJson = null,
                bryterRetningslinjer = false,
                begrunnelse = "OK",
                kiNavn = "azure-openai",
                kiVersjon = "test",
                svartidMs = 100
            )
        )

        val updateDto = OppdaterRekrutteringstreffDto(
            tittel = "Ny tittel",
            beskrivelse = null,
            fraTid = null,
            tilTid = null,
            svarfrist = null,
            gateadresse = null,
            postnummer = null,
            poststed = null,
            kommune = null,
            kommunenummer = null,
            fylke = null,
            fylkesnummer = null,
            tittelKiLoggId = loggId.toString(),
            synligISøk = true
        )
        val response = httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${created.id}",
            mapper.writeValueAsString(updateDto),
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(200)
        val updatedDto = mapper.readValue(response.body(), RekrutteringstreffDto::class.java)
        assertThat(updatedDto.tittel).isEqualTo("Ny tittel")
    }

    @Test
    fun `oppdater rekrutteringstreff med kiLoggId for feil treff gir 422`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        db.opprettRekrutteringstreffIDatabase(navIdent, tittel = "Gammel tittel")
        val annetTreffId = db.opprettRekrutteringstreffIDatabase(navIdent, tittel = "Annet treff")
        val created = db.hentAlleRekrutteringstreff().first { it.tittel == "Gammel tittel" }

        // Opprett KI-logg for et ANNET treff
        val kiLoggRepository = no.nav.toi.rekrutteringstreff.ki.KiLoggRepository(db.dataSource)
        val loggId = kiLoggRepository.insert(
            no.nav.toi.rekrutteringstreff.ki.KiLoggInsert(
                treffId = annetTreffId.somUuid,
                feltType = "tittel",
                spørringFraFrontend = "Ny tittel",
                spørringFiltrert = "Ny tittel",
                systemprompt = "prompt",
                ekstraParametreJson = null,
                bryterRetningslinjer = false,
                begrunnelse = "OK",
                kiNavn = "azure-openai",
                kiVersjon = "test",
                svartidMs = 100
            )
        )

        val updateDto = OppdaterRekrutteringstreffDto(
            tittel = "Ny tittel",
            beskrivelse = null,
            fraTid = null,
            tilTid = null,
            svarfrist = null,
            gateadresse = null,
            postnummer = null,
            poststed = null,
            kommune = null,
            kommunenummer = null,
            fylke = null,
            fylkesnummer = null,
            tittelKiLoggId = loggId.toString(),
            synligISøk = true
        )
        val response = httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${created.id}",
            mapper.writeValueAsString(updateDto),
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(422)
        assertThat(response.body()).contains("KI_FEIL_TREFF")
    }

    @Test
    fun `oppdater rekrutteringstreff med bryterRetningslinjer og uten lagreLikevel gir 422 KI_KREVER_BEKREFTELSE`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent, tittel = "Gammel tittel")
        val created = db.hentAlleRekrutteringstreff().first()
        val kiLoggRepository = no.nav.toi.rekrutteringstreff.ki.KiLoggRepository(db.dataSource)
        val loggId = kiLoggRepository.insert(
            no.nav.toi.rekrutteringstreff.ki.KiLoggInsert(
                treffId = treffId.somUuid,
                feltType = "tittel",
                spørringFraFrontend = "Diskriminerende tittel",
                spørringFiltrert = "Diskriminerende tittel",
                systemprompt = "prompt",
                ekstraParametreJson = null,
                bryterRetningslinjer = true,
                begrunnelse = "Diskriminerende innhold",
                kiNavn = "azure-openai",
                kiVersjon = "test",
                svartidMs = 100
            )
        )
        val updateDto = OppdaterRekrutteringstreffDto(
            tittel = "Diskriminerende tittel",
            beskrivelse = null,
            fraTid = null,
            tilTid = null,
            svarfrist = null,
            gateadresse = null,
            postnummer = null,
            poststed = null,
            kommune = null,
            kommunenummer = null,
            fylke = null,
            fylkesnummer = null,
            tittelKiLoggId = loggId.toString(),
            lagreLikevel = false,
            synligISøk = null
        )
        val response = httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${created.id}",
            mapper.writeValueAsString(updateDto),
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(422)
        assertThat(response.body()).contains("KI_KREVER_BEKREFTELSE")
    }

    @Test
    fun `oppdater rekrutteringstreff med ukjent kiLoggId gir 422 KI_LOGG_ID_UGYLDIG`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        db.opprettRekrutteringstreffIDatabase(navIdent, tittel = "Gammel tittel")
        val created = db.hentAlleRekrutteringstreff().first()
        val updateDto = OppdaterRekrutteringstreffDto(
            tittel = "Ny tittel",
            beskrivelse = null,
            fraTid = null,
            tilTid = null,
            svarfrist = null,
            gateadresse = null,
            postnummer = null,
            poststed = null,
            kommune = null,
            kommunenummer = null,
            fylke = null,
            fylkesnummer = null,
            tittelKiLoggId = UUID.randomUUID().toString(),
            synligISøk = null
        )
        val response = httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${created.id}",
            mapper.writeValueAsString(updateDto),
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(422)
        assertThat(response.body()).contains("KI_LOGG_ID_UGYLDIG")
    }

    @Test
    fun `oppdater rekrutteringstreff med endret tekst etter validering gir 422 KI_TEKST_ENDRET`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent, tittel = "Gammel tittel")
        val created = db.hentAlleRekrutteringstreff().first()
        val kiLoggRepository = no.nav.toi.rekrutteringstreff.ki.KiLoggRepository(db.dataSource)
        val loggId = kiLoggRepository.insert(
            no.nav.toi.rekrutteringstreff.ki.KiLoggInsert(
                treffId = treffId.somUuid,
                feltType = "tittel",
                spørringFraFrontend = "Validert tittel",
                spørringFiltrert = "Validert tittel",
                systemprompt = "prompt",
                ekstraParametreJson = null,
                bryterRetningslinjer = false,
                begrunnelse = "OK",
                kiNavn = "azure-openai",
                kiVersjon = "test",
                svartidMs = 100
            )
        )
        val updateDto = OppdaterRekrutteringstreffDto(
            tittel = "Endret tittel etter validering",
            beskrivelse = null,
            fraTid = null,
            tilTid = null,
            svarfrist = null,
            gateadresse = null,
            postnummer = null,
            poststed = null,
            kommune = null,
            kommunenummer = null,
            fylke = null,
            fylkesnummer = null,
            tittelKiLoggId = loggId.toString(),
            synligISøk = null
        )
        val response = httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${created.id}",
            mapper.writeValueAsString(updateDto),
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(422)
        assertThat(response.body()).contains("KI_TEKST_ENDRET")
    }

    @Test
    fun slettRekrutteringstreffMedUpublisertedata() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        db.opprettRekrutteringstreffIDatabase(navIdent)
        val opprettetRekrutteringstreff = db.hentAlleRekrutteringstreff().first()
        val response = httpDelete(
            "http://localhost:$appPort/api/rekrutteringstreff/${opprettetRekrutteringstreff.id}",
            token.serialize()
        )
        assertThat(response.statusCode()).isEqualTo(200)
        val remaining = db.hentAlleRekrutteringstreffSomIkkeErSlettet()
        assertThat(remaining).isEmpty()
    }

    @Test
    fun `slett rekrutteringstreff feiler (409) hvis treffet er publisert og har jobbsøkerinformasjon`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)

        db.opprettRekrutteringstreffIDatabase(navIdent)
        val treff = db.hentAlleRekrutteringstreff().first()

        db.leggTilJobbsøkere(
            listOf(
                Jobbsøker(
                    personTreffId = PersonTreffId(UUID.randomUUID()),
                    treffId = treff.id,
                    fødselsnummer = Fødselsnummer("00000000007"),
                    fornavn = Fornavn("Kari"),
                    etternavn = Etternavn("Nordmann"),
                    kontor = null,
                    veilederNavn = null,
                    veilederNavIdent = null,
                    status = JobbsøkerStatus.LAGT_TIL,
                )
            )
        )
        db.leggTilArbeidsgivere(
            listOf(
                Arbeidsgiver(
                    arbeidsgiverTreffId = ArbeidsgiverTreffId(UUID.randomUUID()),
                    treffId = treff.id,
                    orgnr = Orgnr("999888777"),
                    orgnavn = Orgnavn("Testbedrift AS"),
                    status = ArbeidsgiverStatus.AKTIV,
                    gateadresse = "Fyrstikkalleen 1",
                    postnummer = "0661",
                    poststed = "Oslo",
                )
            )
        )

        assertThat(db.hentAlleJobbsøkere()).isNotEmpty
        assertThat(db.hentAlleArbeidsgivere()).isNotEmpty

        val response = httpDelete(
            "http://localhost:$appPort/api/rekrutteringstreff/${treff.id}",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(409)
        // Verifiser at data står igjen når sletting avvises
        assertThat(db.hentAlleRekrutteringstreff()).isNotEmpty
        assertThat(db.hentAlleJobbsøkere()).isNotEmpty
        assertThat(db.hentAlleArbeidsgivere()).isNotEmpty
    }

    @Test
    fun `publiser rekrutteringstreff endrer status fra UTKAST til PUBLISERT`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)

        // Opprett treff - opprettes automatisk med UTKAST-status
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Verifiser at status er UTKAST før publisering
        val getResBeforePublish = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${treffId.somUuid}",
            token.serialize()
        )
        assertThat(getResBeforePublish.statusCode()).isEqualTo(200)
        val treffFørPublisering = mapper.readValue(getResBeforePublish.body(), RekrutteringstreffDto::class.java)
        assertThat(treffFørPublisering.status).isEqualTo(RekrutteringstreffStatus.UTKAST)

        // Publiser treffet
        val pubRes = httpPost(
            "http://localhost:$appPort/api/rekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )
        assertThat(pubRes.statusCode()).isEqualTo(200)

        // Verifiser at status er PUBLISERT etter publisering
        val getResAfterPublish = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${treffId.somUuid}",
            token.serialize()
        )
        assertThat(getResAfterPublish.statusCode()).isEqualTo(200)
        val treffEtterPublisering = mapper.readValue(getResAfterPublish.body(), RekrutteringstreffDto::class.java)
        assertThat(treffEtterPublisering.status).isEqualTo(RekrutteringstreffStatus.PUBLISERT)

        // Verifiser at PUBLISERT-hendelse ble registrert
        val hendelser = db.hentHendelser(treffId)
        assertThat(hendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.PUBLISERT)
        assertThat(hendelser.first { it.hendelsestype == RekrutteringstreffHendelsestype.PUBLISERT }.aktørIdentifikasjon)
            .isEqualTo(navIdent)
    }

    @Test
    fun `slett rekrutteringstreff feiler (409) etter publisering uansett hvilke data den har`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        db.opprettRekrutteringstreffIDatabase(navIdent)
        val treff = db.hentAlleRekrutteringstreff().first()

        // Publiser treffet
        val pubRes = httpPost(
            "http://localhost:$appPort/api/rekrutteringstreff/${treff.id}/publiser",
            "",
            token.serialize()
        )
        assertThat(pubRes.statusCode()).isEqualTo(200)

        // Forsøk å slette
        val delRes = httpDelete(
            "http://localhost:$appPort/api/rekrutteringstreff/${treff.id}",
            token.serialize()
        )
        assertThat(delRes.statusCode()).isEqualTo(409)

        // Treffet skal fortsatt eksistere
        assertThat(db.hentAlleRekrutteringstreffSomIkkeErSlettet()).isNotEmpty
    }

    fun tokenVarianter() = UautentifiserendeTestCase.somStrømAvArgumenter()

    @Test
    fun `GET hendelser gir 200 og sortert liste`() {
        val token = infra.authServer.lagToken(infra.authPort, navIdent = "A123456")
        val id = db.opprettRekrutteringstreffIDatabase("A123456")
        httpPut(
            "http://localhost:$appPort/api/rekrutteringstreff/${id.somUuid}",
            """{
                "tittel":"Original Tittel","beskrivelse":null,"fraTid":"${nowOslo()}",
                "tilTid":"${nowOslo()}","svarfrist":"${nowOslo().minusDays(1)}","gateadresse":"y","postnummer":"1234","poststed":"Bergen",
                "synligISøk":true
            }""",
            token.serialize()
        )

        val res = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${id.somUuid}/hendelser",
            token.serialize()
        )

        assertThat(res.statusCode()).isEqualTo(200)
        val type = mapper.typeFactory.constructCollectionType(
            List::class.java, RekrutteringstreffHendelseOutboundDto::class.java
        )
        val list: List<RekrutteringstreffHendelseOutboundDto> = mapper.readValue(res.body(), type)
        assertThat(list.map { it.hendelsestype }).containsExactly("OPPDATERT", "OPPRETTET")
    }

    @Test
    fun `hent alle hendelser returnerer sortert kombinert liste`() {
        val token = infra.authServer.lagToken(infra.authPort, navIdent = "A123456")
        val treff = db.opprettRekrutteringstreffIDatabase("A123456")

        db.leggTilJobbsøkere(
            listOf(
                Jobbsøker(
                    personTreffId = PersonTreffId(UUID.randomUUID()),
                    treffId = treff,
                    fødselsnummer = Fødselsnummer("00000000022"),
                    fornavn = Fornavn("Ola"),
                    etternavn = Etternavn("N"),
                    kontor = null,
                    veilederNavn = null,
                    veilederNavIdent = null,
                    status = JobbsøkerStatus.LAGT_TIL,
                )
            )
        )

        db.leggTilArbeidsgivere(
            listOf(
                Arbeidsgiver(
                    arbeidsgiverTreffId = ArbeidsgiverTreffId(UUID.randomUUID()),
                    treff,
                    Orgnr("999888777"),
                    Orgnavn("Test AS"),
                    ArbeidsgiverStatus.AKTIV,
                    "Fyrstikkalleen 1",
                    "0661",
                    "Oslo",
                )
            )
        )

        db.leggTilRekrutteringstreffHendelse(treff, RekrutteringstreffHendelsestype.OPPDATERT, "A123456")

        val res = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${treff.somUuid}/allehendelser",
            token.serialize()
        )

        assertThat(res.statusCode()).isEqualTo(200)
        val type = mapper.typeFactory.constructCollectionType(
            List::class.java,
            FellesHendelseOutboundDto::class.java
        )
        val list: List<FellesHendelseOutboundDto> = mapper.readValue(res.body(), type)
        assertThat(list).hasSize(4)
        assertThat(list).isSortedAccordingTo(compareByDescending<FellesHendelseOutboundDto> { it.tidspunkt })
        assertThat(list.map { it.ressurs }).containsExactlyInAnyOrder(
            HendelseRessurs.REKRUTTERINGSTREFF,
            HendelseRessurs.REKRUTTERINGSTREFF,
            HendelseRessurs.JOBBSØKER,
            HendelseRessurs.ARBEIDSGIVER
        )
        assertThat(list.map { it.hendelsestype }).containsExactlyInAnyOrder("OPPRETTET", "OPPRETTET", "OPPRETTET", "OPPDATERT")

        // Verifiser subjektId og subjektNavn for jobbsøker-hendelser
        val jobbsøkerHendelse = list.find { it.ressurs == HendelseRessurs.JOBBSØKER }
        assertThat(jobbsøkerHendelse?.subjektId).isEqualTo("00000000022")
        assertThat(jobbsøkerHendelse?.subjektNavn).isEqualTo("Ola N")

        // Verifiser subjektId og subjektNavn for arbeidsgiver-hendelser
        val arbeidsgiverHendelse = list.find { it.ressurs == HendelseRessurs.ARBEIDSGIVER }
        assertThat(arbeidsgiverHendelse?.subjektId).isEqualTo("999888777")
        assertThat(arbeidsgiverHendelse?.subjektNavn).isEqualTo("Test AS")

        // Verifiser at rekrutteringstreff-hendelser har null for subjektId og subjektNavn
        val treffHendelser = list.filter { it.ressurs == HendelseRessurs.REKRUTTERINGSTREFF }
        assertThat(treffHendelser).allSatisfy {
            assertThat(it.subjektId).isNull()
            assertThat(it.subjektNavn).isNull()
        }
    }

    @Test
    fun `hent alle hendelser inkluderer formidlingshendelser med jobbsøker som subjekt`() {
        val token = infra.authServer.lagToken(infra.authPort, navIdent = "A123456")
        val treff = db.opprettRekrutteringstreffIDatabase("A123456")

        val personTreffId = PersonTreffId(UUID.randomUUID())
        db.leggTilJobbsøkere(
            listOf(
                Jobbsøker(
                    personTreffId = personTreffId,
                    treffId = treff,
                    fødselsnummer = Fødselsnummer("00000000022"),
                    fornavn = Fornavn("Ola"),
                    etternavn = Etternavn("Nordmann"),
                    kontor = null,
                    veilederNavn = null,
                    veilederNavIdent = null,
                    status = JobbsøkerStatus.LAGT_TIL,
                )
            )
        )

        val arbeidsgiverTreffId = db.leggTilArbeidsgiverMedHendelse(
            LeggTilArbeidsgiver(
                Orgnr("999888777"),
                Orgnavn("Test AS"),
                emptyList(),
                "Fyrstikkalleen 1",
                "0661",
                "Oslo",
            ),
            treff,
            "A123456",
        )

        val formidlingId = db.opprettFormidling(
            treffId = treff,
            personTreffId = personTreffId,
            arbeidsgiverTreffId = arbeidsgiverTreffId,
            stillingId = UUID.randomUUID(),
            kandidatlisteId = null,
        )
        db.leggTilFormidlingHendelse(formidlingId, FormidlingHendelsestype.OPPRETTET, aktøridentifikasjon = "A123456")

        val res = httpGet(
            "http://localhost:$appPort/api/rekrutteringstreff/${treff.somUuid}/allehendelser",
            token.serialize()
        )

        assertThat(res.statusCode()).isEqualTo(200)
        val type = mapper.typeFactory.constructCollectionType(
            List::class.java,
            FellesHendelseOutboundDto::class.java
        )
        val list: List<FellesHendelseOutboundDto> = mapper.readValue(res.body(), type)

        val formidlingHendelse = list.find { it.ressurs == HendelseRessurs.FORMIDLING }
        assertThat(formidlingHendelse).isNotNull
        assertThat(formidlingHendelse?.hendelsestype).isEqualTo(FormidlingHendelsestype.OPPRETTET.name)
        assertThat(formidlingHendelse?.subjektId).isEqualTo("00000000022")
        assertThat(formidlingHendelse?.subjektNavn).isEqualTo("Ola Nordmann")
        assertThat(list).isSortedAccordingTo(compareByDescending<FellesHendelseOutboundDto> { it.tidspunkt })
    }

    @ParameterizedTest
    @MethodSource("tokenVarianter")
    fun autentiseringOpprett(autentiseringstest: UautentifiserendeTestCase) {
        val response = autentiseringstest.utførPost("http://localhost:${appPort}/api/rekrutteringstreff", "", infra.authServer, infra.authPort)
        assertThat(response.statusCode()).isEqualTo(401)
    }

    @ParameterizedTest
    @MethodSource("tokenVarianter")
    fun autentiseringHentEnkelt(autentiseringstest: UautentifiserendeTestCase) {
        val anyId = UUID.randomUUID()
        val response = autentiseringstest.utførGet("http://localhost:${appPort}/api/rekrutteringstreff/$anyId", infra.authServer, infra.authPort)
        assertThat(response.statusCode()).isEqualTo(401)
    }

    @ParameterizedTest
    @MethodSource("tokenVarianter")
    fun autentiseringOppdater(autentiseringstest: UautentifiserendeTestCase) {
        val anyId = UUID.randomUUID()
        val response = autentiseringstest.utførPut("http://localhost:${appPort}/api/rekrutteringstreff/$anyId", "", infra.authServer, infra.authPort)
        assertThat(response.statusCode()).isEqualTo(401)
    }

    @ParameterizedTest
    @MethodSource("tokenVarianter")
    fun autentiseringSlett(autentiseringstest: UautentifiserendeTestCase) {
        val anyId = UUID.randomUUID()
        val response = autentiseringstest.utførDelete("http://localhost:${appPort}/api/rekrutteringstreff/$anyId", infra.authServer, infra.authPort)
        assertThat(response.statusCode()).isEqualTo(401)
    }

    private fun hendelseEndepunktVarianter() = listOf(
        Arguments.of("publiser", RekrutteringstreffHendelsestype.PUBLISERT),
        Arguments.of("gjenapn", RekrutteringstreffHendelsestype.GJENÅPNET),
        Arguments.of("avlys", RekrutteringstreffHendelsestype.AVLYST),
        Arguments.of("avpubliser", RekrutteringstreffHendelsestype.AVPUBLISERT),
        Arguments.of("fullfor", RekrutteringstreffHendelsestype.FULLFØRT)
    )

    @ParameterizedTest
    @MethodSource("hendelseEndepunktVarianter")
    fun `Endepunkter som kun legger til hendelse`(
        path: String,
        forventetHendelsestype: RekrutteringstreffHendelsestype
    ) {
        val navIdent = "Z999999"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent = navIdent)

        if (path == "fullfor") {
            // For å kunne fullføre må treffet være publisert først
            db.endreTilTidTilPassert(treffId, navIdent)
            db.publiser(treffId, navIdent)
        } else if (path == "gjenapn") {
            // For å kunne gjenåpne må treffet være avlyst først
            db.publiser(treffId, navIdent)
            db.avlys(treffId, navIdent)
        }

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/$path",
            "",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(200)

        val hendelser = db.hentHendelser(treffId)
        if (path == "fullfor") {
            assertThat(hendelser).hasSize(4)
        } else if (path == "gjenapn") {
            // OPPRETTET + PUBLISERT + AVLYST + GJENÅPNET
            assertThat(hendelser).hasSize(4)
        } else {
            assertThat(hendelser).hasSize(2)
        }
        assertThat(hendelser.first().hendelsestype).isEqualTo(forventetHendelsestype)
        assertThat(hendelser.first().aktørIdentifikasjon).isEqualTo(navIdent)
        assertThat(hendelser.last().hendelsestype).isEqualTo(RekrutteringstreffHendelsestype.OPPRETTET)
    }

    @Test
    fun `avlys oppretter hendelse for rekrutteringstreff og alle jobbsøkere med aktivt svar ja`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        val jobbsøkerRepository = JobbsøkerRepository(db.dataSource, mapper)
        val jobbsøkerService = JobbsøkerService(db.dataSource, jobbsøkerRepository, JobbsøkerSokRepository(db.dataSource))

        // Legg til tre jobbsøkere
        val jobbsøker1 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000025"),
            fornavn = Fornavn("Ola"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        val jobbsøker2 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000037"),
            fornavn = Fornavn("Kari"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        val jobbsøker3 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000043"),
            fornavn = Fornavn("Per"),
            etternavn = Etternavn("Hansen"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        db.leggTilJobbsøkere(listOf(jobbsøker1, jobbsøker2, jobbsøker3))

        // Jobbsøker1 og jobbsøker2 svarer ja
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker1.fødselsnummer, treffId, jobbsøker1.fødselsnummer.asString)
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker2.fødselsnummer, treffId, jobbsøker2.fødselsnummer.asString)

        // Jobbsøker3 svarer ja og så nei (ombestemt seg)
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker3.fødselsnummer, treffId, jobbsøker3.fødselsnummer.asString)
        jobbsøkerService.svarNeiTilInvitasjon(jobbsøker3.fødselsnummer, treffId, jobbsøker3.fødselsnummer.asString)

        // Avlys treffet via endpoint
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/avlys",
            "",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(200)

        // Verifiser at rekrutteringstreff har AVLYST hendelse
        val treffHendelser = db.hentHendelser(treffId)
        assertThat(treffHendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.AVLYST)

        // Verifiser at kun jobbsøker1 og jobbsøker2 har SVART_JA_TREFF_AVLYST hendelse
        val alleJobbsøkerHendelser = db.hentJobbsøkerHendelser(treffId)
        val jobbsøker1Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker1.fødselsnummer
        }
        val jobbsøker2Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker2.fødselsnummer
        }
        val jobbsøker3Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker3.fødselsnummer
        }

        assertThat(jobbsøker1Hendelser.map { it.hendelsestype }).contains(JobbsøkerHendelsestype.SVART_JA_TREFF_AVLYST)
        assertThat(jobbsøker2Hendelser.map { it.hendelsestype }).contains(JobbsøkerHendelsestype.SVART_JA_TREFF_AVLYST)
        assertThat(jobbsøker3Hendelser.map { it.hendelsestype }).doesNotContain(JobbsøkerHendelsestype.SVART_JA_TREFF_AVLYST)
    }

    @Test
    fun `fullfor oppretter hendelse for rekrutteringstreff og alle jobbsøkere med aktivt svar ja`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        val jobbsøkerRepository = JobbsøkerRepository(db.dataSource, mapper)
        val jobbsøkerService = JobbsøkerService(db.dataSource, jobbsøkerRepository, JobbsøkerSokRepository(db.dataSource))

        // Legg til to jobbsøkere
        val jobbsøker1 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000025"),
            fornavn = Fornavn("Ola"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        val jobbsøker2 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000037"),
            fornavn = Fornavn("Kari"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        db.leggTilJobbsøkere(listOf(jobbsøker1, jobbsøker2))
        jobbsøkerService.inviter(listOf(jobbsøker1.personTreffId, jobbsøker2.personTreffId), treffId, navIdent)

        // Begge svarer ja
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker1.fødselsnummer, treffId, jobbsøker1.fødselsnummer.asString)
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker2.fødselsnummer, treffId, jobbsøker2.fødselsnummer.asString)

        // Publiser treffet
        db.publiser(treffId, "navIdent")
        db.endreTilTidTilPassert(treffId, "navIdent")

        // Fullfør treffet via endpoint
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/fullfor",
            "",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(200)

        // Verifiser at rekrutteringstreff har FULLFØRT hendelse
        val treffHendelser = db.hentHendelser(treffId)
        assertThat(treffHendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.FULLFØRT)

        // Verifiser at begge jobbsøkere har SVART_JA_TREFF_FULLFØRT hendelse
        val alleJobbsøkerHendelser = db.hentJobbsøkerHendelser(treffId)
        val jobbsøker1Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker1.fødselsnummer
        }
        val jobbsøker2Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker2.fødselsnummer
        }

        assertThat(jobbsøker1Hendelser.map { it.hendelsestype }).contains(JobbsøkerHendelsestype.SVART_JA_TREFF_FULLFØRT)
        assertThat(jobbsøker2Hendelser.map { it.hendelsestype }).contains(JobbsøkerHendelsestype.SVART_JA_TREFF_FULLFØRT)
    }

    @Test
    fun `avlys oppretter kun rekrutteringstreff-hendelse når ingen jobbsøkere har aktivt svar ja`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Legg til en jobbsøker som ikke svarer
        val jobbsøker1 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000025"),
            fornavn = Fornavn("Ola"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        db.leggTilJobbsøkere(listOf(jobbsøker1))

        // Avlys treffet via endpoint
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/avlys",
            "",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(200)

        // Verifiser at rekrutteringstreff har AVLYST hendelse
        val treffHendelser = db.hentHendelser(treffId)
        assertThat(treffHendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.AVLYST)

        // Verifiser at jobbsøkeren IKKE har SVART_JA_TREFF_AVLYST hendelse
        val alleJobbsøkerHendelser = db.hentJobbsøkerHendelser(treffId)
        val jobbsøker1Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker1.fødselsnummer
        }
        assertThat(jobbsøker1Hendelser.map { it.hendelsestype }).doesNotContain(JobbsøkerHendelsestype.SVART_JA_TREFF_AVLYST)
    }

    @Test
    fun `fullfor oppretter kun rekrutteringstreff-hendelse når ingen jobbsøkere har aktivt svar ja`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Publiser treffet
        db.endreTilTidTilPassert(treffId, navIdent)
        db.publiser(treffId, navIdent)

        // Fullfør treffet uten jobbsøkere via endpoint
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/fullfor",
            "",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(200)

        // Verifiser at rekrutteringstreff har FULLFØRT hendelse
        val treffHendelser = db.hentHendelser(treffId)
        assertThat(treffHendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.FULLFØRT)
    }


    @Test
    fun `registrer endring oppretter hendelser for publisert treff med inviterte jobbsøkere`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        val jobbsøkerRepository = JobbsøkerRepository(db.dataSource, mapper)
        val jobbsøkerService = JobbsøkerService(db.dataSource, jobbsøkerRepository, JobbsøkerSokRepository(db.dataSource))

        // Legg til jobbsøkere
        val jobbsøker1 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000025"),
            fornavn = Fornavn("Ola"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        val jobbsøker2 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000037"),
            fornavn = Fornavn("Kari"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        db.leggTilJobbsøkere(listOf(jobbsøker1, jobbsøker2))

        // Inviter jobbsøkerne
        jobbsøkerService.inviter(listOf(jobbsøker1.personTreffId, jobbsøker2.personTreffId), treffId, navIdent)

        // Publiser treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        // Registrer endringer
        val endringer = """
            {
                "endredeFelter": ["${Endringsfelttype.NAVN.tekst}", "${Endringsfelttype.STED.tekst}"]
            }
        """.trimIndent()

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/endringer",
            endringer,
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(201)

        // Verifiser at rekrutteringstreff har TREFF_ENDRET_ETTER_PUBLISERING hendelse
        val treffHendelser = db.hentHendelser(treffId)
        assertThat(treffHendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING)

        // Verifiser at jobbsøker ikke har TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON hendelse
        val alleJobbsøkerHendelser = db.hentJobbsøkerHendelser(treffId)
        val jobbsøker1Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker1.fødselsnummer
        }
        val jobbsøker2Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker2.fødselsnummer
        }

        assertThat(jobbsøker1Hendelser.map { it.hendelsestype }).doesNotContain(JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON)
        assertThat(jobbsøker2Hendelser.map { it.hendelsestype }).doesNotContain(JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON)
    }

    @Test
    fun `registrer endring oppretter hendelser for publisert treff med jobbsøkere som har svart ja`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        val jobbsøkerRepository = JobbsøkerRepository(db.dataSource, mapper)
        val jobbsøkerService = JobbsøkerService(db.dataSource, jobbsøkerRepository, JobbsøkerSokRepository(db.dataSource))

        // Legg til jobbsøkere
        val jobbsøker1 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000025"),
            fornavn = Fornavn("Ola"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        val jobbsøker2 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000037"),
            fornavn = Fornavn("Kari"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        db.leggTilJobbsøkere(listOf(jobbsøker1, jobbsøker2))

        // Inviter og svar ja
        jobbsøkerService.inviter(listOf(jobbsøker1.personTreffId, jobbsøker2.personTreffId), treffId, navIdent)
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker1.fødselsnummer, treffId, jobbsøker1.fødselsnummer.asString)
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker2.fødselsnummer, treffId, jobbsøker2.fødselsnummer.asString)

        // Publiser treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        // Registrer endringer
        val endringer = """
            {
                "endredeFelter": ["${Endringsfelttype.NAVN.tekst}", "${Endringsfelttype.STED.tekst}"]
            }
        """.trimIndent()

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/endringer",
            endringer,
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(201)

        // Verifiser at rekrutteringstreff har TREFF_ENDRET_ETTER_PUBLISERING hendelse
        val treffHendelser = db.hentHendelser(treffId)
        assertThat(treffHendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING)

        // Verifiser at begge jobbsøkere har TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON hendelse
        val alleJobbsøkerHendelser = db.hentJobbsøkerHendelser(treffId)
        val jobbsøker1Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker1.fødselsnummer
        }
        val jobbsøker2Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker2.fødselsnummer
        }

        assertThat(jobbsøker1Hendelser.map { it.hendelsestype }).contains(JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON)
        assertThat(jobbsøker2Hendelser.map { it.hendelsestype }).contains(JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON)
    }

    @Test
    fun `registrer endring varsler ikke jobbsøkere som har svart nei`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        val jobbsøkerRepository = JobbsøkerRepository(db.dataSource, mapper)
        val jobbsøkerService = JobbsøkerService(db.dataSource, jobbsøkerRepository, JobbsøkerSokRepository(db.dataSource))

        // Legg til tre jobbsøkere
        val jobbsøker1 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000025"),
            fornavn = Fornavn("Ola"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        val jobbsøker2 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000037"),
            fornavn = Fornavn("Kari"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        val jobbsøker3 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000043"),
            fornavn = Fornavn("Per"),
            etternavn = Etternavn("Hansen"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        db.leggTilJobbsøkere(listOf(jobbsøker1, jobbsøker2, jobbsøker3))

        // Inviter alle
        jobbsøkerService.inviter(
            listOf(jobbsøker1.personTreffId, jobbsøker2.personTreffId, jobbsøker3.personTreffId),
            treffId,
            navIdent
        )

        // Jobbsøker1 svarer ja
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker1.fødselsnummer, treffId, jobbsøker1.fødselsnummer.asString)

        // Jobbsøker2 svarer ja og så nei (ombestemt seg)
        jobbsøkerService.svarJaTilInvitasjon(jobbsøker2.fødselsnummer, treffId, jobbsøker2.fødselsnummer.asString)
        jobbsøkerService.svarNeiTilInvitasjon(jobbsøker2.fødselsnummer, treffId, jobbsøker2.fødselsnummer.asString)

        // Publiser treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        // Registrer endringer
        val endringer = """
            {
                "endredeFelter": ["${Endringsfelttype.TIDSPUNKT.tekst}"]
            }
        """.trimIndent()

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/endringer",
            endringer,
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(201)

        // Verifiser at kun jobbsøker1 og jobbsøker3 (invitert) får notifikasjon
        val alleJobbsøkerHendelser = db.hentJobbsøkerHendelser(treffId)
        val jobbsøker1Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker1.fødselsnummer
        }
        val jobbsøker2Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker2.fødselsnummer
        }
        val jobbsøker3Hendelser = alleJobbsøkerHendelser.filter {
            db.hentFødselsnummerForJobbsøkerHendelse(it.id) == jobbsøker3.fødselsnummer
        }

        assertThat(jobbsøker1Hendelser.map { it.hendelsestype }).contains(JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON)
        assertThat(jobbsøker2Hendelser.map { it.hendelsestype }).doesNotContain(JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON)
        assertThat(jobbsøker3Hendelser.map { it.hendelsestype }).doesNotContain(JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON)
    }

    @Test
    fun `registrer endring avvises for upubliserte treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        val jobbsøkerRepository = JobbsøkerRepository(db.dataSource, mapper)
        val jobbsøkerService = JobbsøkerService(db.dataSource, jobbsøkerRepository, JobbsøkerSokRepository(db.dataSource))

        // Legg til jobbsøker
        val jobbsøker1 = Jobbsøker(
            personTreffId = PersonTreffId(UUID.randomUUID()),
            treffId = treffId,
            fødselsnummer = Fødselsnummer("00000000025"),
            fornavn = Fornavn("Ola"),
            etternavn = Etternavn("Nordmann"),
            kontor = Kontor(kontornummer = "0318", kontornavn = null),
            veilederNavn = VeilederNavn("Veileder"),
            veilederNavIdent = VeilederNavIdent(navIdent),
            status = JobbsøkerStatus.LAGT_TIL,
        )
        db.leggTilJobbsøkere(listOf(jobbsøker1))
        jobbsøkerService.inviter(listOf(jobbsøker1.personTreffId), treffId, navIdent)

        // Prøv å registrere endringer på upublisert treff (skal avvises)
        val endringer = """
            {
                "endredeFelter": ["${Endringsfelttype.INTRODUKSJON.tekst}"]
            }
        """.trimIndent()

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/endringer",
            endringer,
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet ikke er publisert
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `registrer endring avvises for fullførte treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        db.endreTilTidTilPassert(treffId, navIdent)

        // Publiser og fullfør treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/fullfor",
            "",
            token.serialize()
        )

        // Prøv å registrere endringer på fullført treff (skal avvises)
        val endringer = """
            {
                "endredeFelter": ["${Endringsfelttype.NAVN.tekst}"]
            }
        """.trimIndent()

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/endringer",
            endringer,
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet er fullført
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `registrer endring avvises for avlyste treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Publiser og avlys treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/avlys",
            "",
            token.serialize()
        )

        // Prøv å registrere endringer på avlyst treff (skal avvises)
        val endringer = """
            {
                "endredeFelter": ["${Endringsfelttype.NAVN.tekst}"]
            }
        """.trimIndent()

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/endringer",
            endringer,
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet er avlyst
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `registrer endring oppretter kun rekrutteringstreff-hendelse når ingen jobbsøkere skal varsles`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        val endringer = """
            {
                "endredeFelter": ["${Endringsfelttype.NAVN.tekst}"]
            }
        """.trimIndent()

        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/endringer",
            endringer,
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(201)

        val treffHendelser = db.hentHendelser(treffId)
        assertThat(treffHendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING)

        val alleJobbsøkerHendelser = db.hentJobbsøkerHendelser(treffId)
        assertThat(alleJobbsøkerHendelser).isEmpty()
    }

    // --- TILSTANDSOVERGANGER ---

    @Test
    fun `fullfor feiler når treffet ikke er passert i tid`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Publiser treffet (men ikke sett tilTid til passert)
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        // Forsøk å fullføre uten at tilTid er passert
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/fullfor",
            "",
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet ikke er passert i tid
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `fullfor feiler for AVLYST treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        db.endreTilTidTilPassert(treffId, navIdent)

        // Publiser og avlys treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/avlys",
            "",
            token.serialize()
        )

        // Forsøk å fullføre et avlyst treff
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/fullfor",
            "",
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet allerede er avlyst
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `avlys feiler for FULLFØRT treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)
        db.endreTilTidTilPassert(treffId, navIdent)

        // Publiser og fullfør treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/fullfor",
            "",
            token.serialize()
        )

        // Forsøk å avlyse et fullført treff
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/avlys",
            "",
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet allerede er fullført
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `gjenapn feiler for UTKAST treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Forsøk å gjenåpne et utkast-treff (som aldri har vært avlyst)
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/gjenapn",
            "",
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet ikke er avlyst
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `gjenapn feiler for PUBLISERT treff som ikke er avlyst`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Publiser treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        // Forsøk å gjenåpne et publisert treff som ikke er avlyst
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/gjenapn",
            "",
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet ikke er avlyst
        assertThat(response.statusCode()).isEqualTo(409)
    }

    @Test
    fun `gjenapn fungerer for AVLYST treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Publiser og avlys treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/avlys",
            "",
            token.serialize()
        )

        // Gjenåpne treffet
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/gjenapn",
            "",
            token.serialize()
        )

        assertThat(response.statusCode()).isEqualTo(200)

        // Verifiser at GJENÅPNET-hendelse ble registrert
        val hendelser = db.hentHendelser(treffId)
        assertThat(hendelser.map { it.hendelsestype }).contains(RekrutteringstreffHendelsestype.GJENÅPNET)
    }

    @Test
    fun `publiser feiler for allerede PUBLISERT treff`() {
        val navIdent = "A123456"
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent)
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent)

        // Publiser treffet
        httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        // Forsøk å publisere igjen
        val response = httpPost(
            "http://localhost:$appPort$endepunktRekrutteringstreff/${treffId.somUuid}/publiser",
            "",
            token.serialize()
        )

        // Skal returnere 409 Conflict fordi treffet allerede er publisert
        assertThat(response.statusCode()).isEqualTo(409)
    }
}
