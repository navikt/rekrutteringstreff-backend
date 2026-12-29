package no.nav.toi.treffgjennomføring

import tools.jackson.databind.JsonNode
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.stubFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import no.nav.toi.*
import no.nav.toi.AzureAdRoller.arbeidsgiverrettet
import no.nav.toi.AzureAdRoller.jobbsøkerrettet
import no.nav.toi.AzureAdRoller.utvikler
import no.nav.toi.arbeidsgiver.ArbeidsgiverTreffId
import no.nav.toi.arbeidsgiver.LeggTilArbeidsgiver
import no.nav.toi.arbeidsgiver.Orgnavn
import no.nav.toi.arbeidsgiver.Orgnr
import no.nav.toi.jobbsoker.Etternavn
import no.nav.toi.jobbsoker.Fornavn
import no.nav.toi.jobbsoker.Fødselsnummer
import no.nav.toi.jobbsoker.LeggTilJobbsøker
import no.nav.toi.jobbsoker.JobbsøkerStatus
import no.nav.toi.jobbsoker.PersonTreffId
import no.nav.toi.jobbsoker.dto.AvtaltIntervjuHendelseDataDto
import no.nav.toi.jobbsoker.sok.JobbsøkerSøkRequest
import no.nav.toi.oppfølging.Vurderingsvalg
import no.nav.toi.rekrutteringstreff.RekrutteringstreffKategori
import no.nav.toi.rekrutteringstreff.TestDatabase
import no.nav.toi.rekrutteringstreff.TreffId
import no.nav.toi.rekrutteringstreff.eier.leggTil
import no.nav.toi.treffgjennomføring.dto.ArbeidsgiverIntervjufordelingDto
import no.nav.toi.treffgjennomføring.dto.TreffgjennomføringDto
import no.nav.toi.treffgjennomføring.matching.ArbeidsgiverIntervjufordeling
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@WireMockTest
class TreffgjennomføringKomponentTest {

    private val db = TestDatabase()
    private val appPort = ubruktPortnrFra10000.ubruktPortnr()
    private val mapper = JacksonConfig.mapper
    private lateinit var infra: TestInfrastructureContext
    private lateinit var ctx: ApplicationContext
    private lateinit var app: App

    private val eier = "A100001"
    private val ikkeEier = "A200002"

    @BeforeAll
    fun setUp(wmInfo: WireMockRuntimeInfo) {
        Flyway.configure().dataSource(db.dataSource).load().migrate()
        infra = TestInfrastructureContext(dataSource = db.dataSource, modiaKlientUrl = wmInfo.httpBaseUrl)
            .also { it.start() }
        ctx = ApplicationContext(infra)
        app = App(ctx = ctx, port = appPort).also { it.start() }
    }

    @BeforeEach
    fun stubModia() {
        stubFor(
            get(urlPathEqualTo("/api/context/v2/aktivenhet")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"aktivEnhet": "1234"}""")
            )
        )
    }

    @AfterAll
    fun tearDown() {
        infra.stop()
        app.close()
    }

    @AfterEach
    fun reset() {
        db.slettAlt()
    }

    @Test
    fun `eier får hele aggregatet, ikke-eier får 403`() {
        val treff = workOpTreff()

        assertThat(hent(treff, eier).statusCode()).isEqualTo(200)
        assertThat(hent(treff, ikkeEier).statusCode()).isEqualTo(403)
    }

    @Test
    fun `utvikler får tilgang uten å være eier`() {
        val treff = workOpTreff()

        val respons = hent(treff, ikkeEier, listOf(arbeidsgiverrettet, utvikler))

        assertThat(respons.statusCode()).isEqualTo(200)
    }

    @Test
    fun `jobbsøkerrettet rolle alene gir ikke tilgang`() {
        val treff = workOpTreff()

        val respons = hent(treff, eier, listOf(jobbsøkerrettet))

        assertThat(respons.statusCode()).isEqualTo(403)
    }

    @Test
    fun `lesing har ingen sideeffekt - tomt aggregat og fortsatt ingen lagret rad`() {
        val treff = workOpTreff()

        val første = aggregat(treff)

        assertThat(første["gjeldendeSteg"].asString()).isEqualTo("OPPMØTE")
        assertThat(første["starttidspunkt"].asString()).isEqualTo("10:00")
        assertThat(første["varighetPerMøteMinutter"].asInt()).isEqualTo(10)
        assertThat(første["oppmøte"]).isEmpty()
        assertThat(første["rom"]).isEmpty()
        assertThat(første["interesser"]).isEmpty()
        assertThat(første["intervjufordelinger"]).isEmpty()
        assertThat(første["vurderinger"]).isEmpty()
        assertThat(antallTreffgjennomføringsrader()).isZero()

        hent(treff, eier)
        assertThat(antallTreffgjennomføringsrader()).isZero()
    }

    @Test
    fun `aggregatet viser data fra alle tabellene`() {
        val s = fulltScenario()

        val aggregat = mapper.treeToValue(aggregat(s.treff), TreffgjennomføringDto::class.java)

        assertThat(aggregat.rekrutteringstreffId).isEqualTo(s.treff.somString)
        assertThat(aggregat.gjeldendeSteg).isEqualTo(TreffgjennomføringSteg.VURDERING)
        assertThat(aggregat.antallRom).isEqualTo(2)
        assertThat(aggregat.starttidspunkt).isEqualTo("09:00")
        assertThat(aggregat.varighetPerMøteMinutter).isEqualTo(15)
        assertThat(aggregat.oppmøte).containsExactlyInAnyOrder(s.p1.somString, s.p2.somString)
        assertThat(aggregat.deltakernummer.map { it.deltakernummer }).containsExactly(1, 2)
        assertThat(aggregat.rom.map { it.romnummer }).containsExactly(1, 2)
        assertThat(aggregat.rom.flatMap { it.jobbsøkere }).containsExactlyInAnyOrder(s.p1.somString, s.p2.somString)
        assertThat(aggregat.arbeidsgiverRekkefølge.map { it.arbeidsgiverTreffId })
            .containsExactly(s.ag1.somString, s.ag2.somString)
        assertThat(aggregat.arbeidsgiverRekkefølge.map { it.førsteRomnummer }).containsExactly(1, 2)
        assertThat(aggregat.interesser.map { it.arbeidsgiverTreffId }).containsExactly(s.ag1.somString, s.ag1.somString)

        val fordeling = aggregat.intervjufordelinger.single()
        assertThat(fordeling.arbeidsgiverTreffId).isEqualTo(s.ag1.somString)
        assertThat(fordeling.inkludertePersonTreffIder).containsExactly(s.p1.somString)
        assertThat(fordeling.ekskludertePersonTreffIder).containsExactly(s.p2.somString)

        val vurdering = aggregat.vurderinger.single()
        assertThat(vurdering.personTreffId).isEqualTo(s.p1.somString)
        assertThat(vurdering.arbeidsgiverTreffId).isEqualTo(s.ag1.somString)
        assertThat(vurdering.vurderingsstatus).isEqualTo(Vurderingsvalg.AKTUELL)
        assertThat(vurdering.vurderingsnotat).containsExactlyInAnyOrder("AG_GODT_INNTRYKK", "JS_POSITIV")
        assertThat(vurdering.avtaltIntervju).isTrue()
        assertThat(vurdering.avtaltIntervjuDato).isEqualTo("2026-09-01")
        assertThat(vurdering.jobbtilbud).isTrue()
    }

    @Test
    fun `skriveoperasjon returnerer samme aggregat som en etterfølgende lesing`() {
        val s = fulltScenario()

        val fraSkriving = mapper.readTree(interesse(s.treff, s.p2, s.ag2, interessert = true).body())

        assertThat(fraSkriving).isEqualTo(aggregat(s.treff))
    }

    @Test
    fun `antall rom følger antall arbeidsgivere, og er minst 1`() {
        val utenArbeidsgivere = workOpTreff(antallArbeidsgivere = 0)
        val medTre = workOpTreff(antallArbeidsgivere = 3)

        assertThat(aggregat(utenArbeidsgivere)["antallRom"].asInt()).isEqualTo(1)
        assertThat(aggregat(medTre)["antallRom"].asInt()).isEqualTo(3)
    }

    @Test
    fun `oppmøte kan registreres, angres og registreres igjen`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)

        assertThat(oppmøte(treff, person, møtt = true).statusCode()).isEqualTo(200)
        assertThat(oppmøteliste(treff)).containsExactly(person.somString)

        oppmøte(treff, person, møtt = false)
        assertThat(oppmøteliste(treff)).isEmpty()

        oppmøte(treff, person, møtt = true)
        assertThat(oppmøteliste(treff)).containsExactly(person.somString)
    }

    @Test
    fun `svar etter oppmøte endrer svaret, mens status, visning og filtrering følger oppmøtet`() {
        val treff = workOpTreff()
        val fnr = "00000000025"
        val person = jobbsøker(treff, fnr)
        ctx.jobbsøkerService.inviter(listOf(person), treff, eier)
        ctx.jobbsøkerService.svarPåVegneAvJobbsøker(person, treff, eier, true)

        oppmøte(treff, person, møtt = true)
        ctx.jobbsøkerService.svarPåVegneAvJobbsøker(person, treff, eier, false)

        assertThat(db.hentJobbsøkerStatus(person)).isEqualTo(JobbsøkerStatus.MØTT_OPP)
        assertThat(gjeldendeSvar(treff, fnr)).isFalse()
        assertThat(oppmøteliste(treff)).containsExactly(person.somString)
        assertThat(gjennomføringsstatus(treff, "MØTT_OPP")).containsExactly(person.somString to "MØTT_OPP")
        assertThat(søkMedStatus(treff, JobbsøkerStatus.MØTT_OPP)).containsExactly(person.somString)
        assertThat(søkMedStatus(treff, JobbsøkerStatus.SVART_NEI)).isEmpty()

        oppmøte(treff, person, møtt = false)

        assertThat(db.hentJobbsøkerStatus(person)).isEqualTo(JobbsøkerStatus.SVART_NEI)
        assertThat(gjeldendeSvar(treff, fnr)).isFalse()
        assertThat(oppmøteliste(treff)).isEmpty()
        assertThat(søkMedStatus(treff, JobbsøkerStatus.SVART_NEI)).containsExactly(person.somString)
        assertThat(søkMedStatus(treff, JobbsøkerStatus.MØTT_OPP)).isEmpty()

        ctx.jobbsøkerService.svarPåVegneAvJobbsøker(person, treff, eier, true)
        oppmøte(treff, person, møtt = true)

        assertThat(db.hentJobbsøkerStatus(person)).isEqualTo(JobbsøkerStatus.MØTT_OPP)
        assertThat(gjeldendeSvar(treff, fnr)).isTrue()
    }

    @Test
    fun `gjentatt svar etter oppmøte gir ingen ny svarhendelse`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        ctx.jobbsøkerService.inviter(listOf(person), treff, eier)
        ctx.jobbsøkerService.svarPåVegneAvJobbsøker(person, treff, eier, true)
        oppmøte(treff, person, møtt = true)

        ctx.jobbsøkerService.svarPåVegneAvJobbsøker(person, treff, eier, true)

        assertThat(antallHendelser(treff, "SVART_JA_TIL_INVITASJON_AV_EIER")).isEqualTo(1)
    }

    @Test
    fun `usynlig jobbsøker kan registreres som møtt`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        db.settSynlighet(person, false)

        assertThat(oppmøte(treff, person, møtt = true).statusCode()).isEqualTo(200)

        assertThat(oppmøteliste(treff)).containsExactly(person.somString)
        assertThat(deltakernummer(treff)[person.somString]).isEqualTo(1)
    }

    @Test
    fun `usynlig jobbsøker på WorkOp får rom og kan registrere interesse`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        db.settSynlighet(person, false)
        oppmøte(treff, person, møtt = true)

        assertThat(møteoppsett(treff).statusCode()).isEqualTo(200)
        assertThat(interesse(treff, person, ag, interessert = true).statusCode()).isEqualTo(200)

        val svar = aggregat(treff)
        assertThat(svar["rom"].flatMap { it["jobbsøkere"] }.map { it.asText() }).containsExactly(person.somString)
        assertThat(svar["interesser"]).hasSize(1)
    }

    @Test
    fun `synlighetsendring etter romfordeling beholder rom og interesse`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        interesse(treff, person, ag, interessert = true)

        db.settSynlighet(person, false)

        val svar = aggregat(treff)
        assertThat(svar["rom"].flatMap { it["jobbsøkere"] }.map { it.asText() }).containsExactly(person.somString)
        assertThat(svar["interesser"]).hasSize(1)
    }

    @Test
    fun `usynlig jobbsøker på WorkOp vises i jobbsøkerlisten uten fødselsnummer`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        db.settSynlighet(person, false)

        val jobbsøkere = gjennomføringsjobbsøkere(treff)

        assertThat(jobbsøkere.map { it["personTreffId"].asText() }).containsExactly(person.somString)
        assertThat(jobbsøkere.single()["fødselsnummer"]?.isNull ?: true).isTrue()
    }

    @ParameterizedTest
    @CsvSource(
        "WORKOP, false",
        "WORKOP, true",
        "REKRUTTERINGSTREFF, true",
    )
    fun `sperret jobbsøker vises aldri i jobbsøkerlisten for gjennomføringen`(
        kategori: RekrutteringstreffKategori,
        erSynlig: Boolean,
    ) {
        val treff = treff(kategori, antallArbeidsgivere = 1)
        val sperret = jobbsøker(treff, "00000000022")
        val vanlig = jobbsøker(treff, "00000000036")
        db.settSperret(sperret, true)
        db.settSynlighet(sperret, erSynlig)

        val jobbsøkere = gjennomføringsjobbsøkere(treff)

        assertThat(jobbsøkere.map { it["personTreffId"].asText() }).containsExactly(vanlig.somString)
    }

    @Test
    fun `gjentatt registrering av samme oppmøte gir ingen ny hendelse`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)

        oppmøte(treff, person, møtt = true)
        oppmøte(treff, person, møtt = true)

        assertThat(antallHendelser(treff, "REGISTRERT_OPPMØTE")).isEqualTo(1)
    }

    @Test
    fun `deltakernummer deles ut på WorkOp og blir ledig når oppmøtet fjernes`() {
        val treff = workOpTreff()
        val første = jobbsøker(treff, "00000000022")
        val andre = jobbsøker(treff, "00000000036")

        oppmøte(treff, første, møtt = true)
        assertThat(deltakernummer(treff)).containsExactlyEntriesOf(mapOf(første.somString to 1))

        oppmøte(treff, første, møtt = false)
        assertThat(deltakernummer(treff)).isEmpty()

        // Nummeret til en feilregistrert person gis til neste som møter.
        oppmøte(treff, andre, møtt = true)
        assertThat(deltakernummer(treff)).containsExactlyEntriesOf(mapOf(andre.somString to 1))

        oppmøte(treff, første, møtt = true)
        assertThat(deltakernummer(treff)).containsExactlyInAnyOrderEntriesOf(
            mapOf(andre.somString to 1, første.somString to 2),
        )
    }

    @Test
    fun `alle hendelser for treffet tar med detaljene for jobbsøkerhendelser`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff, "00000000022")
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)
        assertThat(
            vurderingFor(treff, person, ag, ""","vurderingsstatus":"AKTUELL","vurderingsnotat":["AG_GODT_INNTRYKK"]""").statusCode()
        ).isEqualTo(200)

        val respons = send(HttpRequest.newBuilder().GET(), "/api/rekrutteringstreff/${treff.somString}/allehendelser", eier, listOf(arbeidsgiverrettet))
        assertThat(respons.statusCode()).isEqualTo(200)
        val hendelser = mapper.readTree(respons.body())
        fun data(type: String) = hendelser.single { it["hendelsestype"].asString() == type }["hendelseData"]

        assertThat(data("REGISTRERT_OPPMØTE")["deltakernummer"].asInt()).isEqualTo(1)
        assertThat(data("VURDERT")["vurdering"].asString()).isEqualTo("AKTUELL")
        assertThat(data("VURDERT")["arbeidsgiverTreffId"].asString()).isEqualTo(ag.somString)
        assertThat(data("NOTAT_LAGT_TIL")["notat"].asString()).isEqualTo("AG_GODT_INNTRYKK")
        assertThat(hendelser.filter { it["ressurs"].asString() != "JOBBSØKER" })
            .allSatisfy { assertThat(it["hendelseData"]?.isNull ?: true).isTrue() }
    }

    @Test
    fun `vurdering skriver hendelser bare på jobbsøkeren, ikke på arbeidsgiveren`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)
        val førJobbsøker = antallJobbsøkerhendelser(treff)
        val førArbeidsgiver = antallArbeidsgiverhendelser(treff)

        assertThat(
            vurderingFor(treff, person, ag, ""","vurderingsstatus":"AKTUELL","vurderingsnotat":["AG_GODT_INNTRYKK"]""").statusCode()
        ).isEqualTo(200)

        assertThat(antallJobbsøkerhendelser(treff)).isGreaterThan(førJobbsøker)
        assertThat(antallArbeidsgiverhendelser(treff)).isEqualTo(førArbeidsgiver)
    }

    @Test
    fun `alle hendelser for vanlige treff er uendret og har ingen detaljer`() {
        val treff = vanligTreff()
        val person = jobbsøker(treff, "00000000022")
        oppmøte(treff, person, møtt = true)

        val respons = send(HttpRequest.newBuilder().GET(), "/api/rekrutteringstreff/${treff.somString}/allehendelser", eier, listOf(arbeidsgiverrettet))
        assertThat(respons.statusCode()).isEqualTo(200)
        val hendelser = mapper.readTree(respons.body())
        assertThat(hendelser.values().map { it["hendelsestype"].asString() }).contains("REGISTRERT_OPPMØTE")
        assertThat(hendelser).allSatisfy { assertThat(it["hendelseData"]?.isNull ?: true).isTrue() }
    }

    @Test
    fun `vanlig treff får ikke deltakernummer`() {
        val treff = vanligTreff()
        val person = jobbsøker(treff)

        oppmøte(treff, person, møtt = true)

        assertThat(oppmøteliste(treff)).containsExactly(person.somString)
        assertThat(deltakernummer(treff)).isEmpty()
    }

    @Test
    fun `første oppmøte på WorkOp-treff gir rom og rotasjon med en gang`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val (ag1, ag2) = aktiveArbeidsgivere(treff)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        val p3 = jobbsøker(treff, "00000000042")

        oppmøte(treff, p1, møtt = true)
        assertThat(lagredeRom(treff)).isEqualTo(mapOf(p1.somString to 1))
        assertThat(lagretRotasjon(treff)).isEqualTo(mapOf(ag1.somString to 1, ag2.somString to 2))

        oppmøte(treff, p2, møtt = true)
        oppmøte(treff, p3, møtt = true)
        assertThat(lagredeRom(treff)).isEqualTo(mapOf(p1.somString to 1, p2.somString to 2, p3.somString to 1))

        val svar = aggregat(treff)
        assertThat(svar["gjeldendeSteg"].asString()).isEqualTo("OPPMØTE")
        assertThat(svar["rom"].first { it["romnummer"].asInt() == 1 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p1.somString, p3.somString)
        assertThat(antallTreffHendelser(treff, "TREFFGJENNOMFØRING_OPPRETTET")).isZero()
    }

    @Test
    fun `oppmøte gir ikke rom på vanlig treff eller på WorkOp-treff uten arbeidsgiver`() {
        val vanlig = vanligTreff(antallArbeidsgivere = 2)
        val utenArbeidsgiver = workOpTreff(antallArbeidsgivere = 0)

        listOf(vanlig, utenArbeidsgiver).forEach { treff ->
            oppmøte(treff, jobbsøker(treff), møtt = true)
            assertThat(lagredeRom(treff)).isEmpty()
            assertThat(lagretRotasjon(treff)).isEmpty()
            assertThat(aggregat(treff)["rom"]).isEmpty()
        }
    }

    @Test
    fun `møteoppsett beholder romfordelingen fra innsjekken`() {
        val treff = workOpTreff(antallArbeidsgivere = 1)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        val p3 = jobbsøker(treff, "00000000042")
        oppmøte(treff, p1, møtt = true)
        oppmøte(treff, p2, møtt = true)
        opprettArbeidsgiverViaApi(treff, "999999992")
        oppmøte(treff, p3, møtt = true)
        // En jevn fordeling ville gitt p1 og p3 i rom 1 og p2 i rom 2.
        val romFraInnsjekk = lagredeRom(treff)
        assertThat(romFraInnsjekk).isEqualTo(mapOf(p1.somString to 1, p2.somString to 1, p3.somString to 2))
        val rotasjon = lagretRotasjon(treff)
        assertThat(rotasjon.values).containsExactlyInAnyOrder(1, 2)

        assertThat(møteoppsett(treff).statusCode()).isEqualTo(200)

        assertThat(lagredeRom(treff)).isEqualTo(romFraInnsjekk)
        assertThat(lagretRotasjon(treff)).isEqualTo(rotasjon)
        assertThat(aggregat(treff)["gjeldendeSteg"].asString()).isEqualTo("ROM")
        assertThat(antallTreffHendelser(treff, "TREFFGJENNOMFØRING_OPPRETTET")).isEqualTo(1)
    }

    @Test
    fun `arbeidsgiver med personer i startrommet kan slettes før møteoppsettet er lagret`() {
        val treff = workOpTreff(antallArbeidsgivere = 3)
        val (ag1, ag2, ag3) = aktiveArbeidsgivere(treff)
        val (p1, p2, p3, p4, p5) = listOf("00000000022", "00000000036", "00000000042", "00000000025", "00000000045")
            .map { jobbsøker(treff, it) }
        listOf(p1, p2, p3, p4, p5).forEach { oppmøte(treff, it, møtt = true) }
        assertThat(lagredeRom(treff)).isEqualTo(
            mapOf(p1.somString to 1, p2.somString to 2, p3.somString to 3, p4.somString to 1, p5.somString to 2)
        )

        assertThat(slettArbeidsgiver(treff, ag1).statusCode()).isEqualTo(204)

        // Rom 2 og 3 blir rom 1 og 2. p1 går til rommet med færrest, p4 til laveste romnummer ved likt antall.
        assertThat(lagredeRom(treff)).isEqualTo(
            mapOf(p2.somString to 1, p5.somString to 1, p3.somString to 2, p1.somString to 2, p4.somString to 1)
        )
        assertThat(lagretRotasjon(treff)).isEqualTo(mapOf(ag2.somString to 1, ag3.somString to 2))
        val svar = aggregat(treff)
        assertThat(svar["antallRom"].asInt()).isEqualTo(2)
        assertThat(svar["arbeidsgiverRekkefølge"].associate { it["arbeidsgiverTreffId"].asString() to it["førsteRomnummer"].asInt() })
            .isEqualTo(mapOf(ag2.somString to 1, ag3.somString to 2))
        assertThat(svar["rom"].first { it["romnummer"].asInt() == 1 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p2.somString, p4.somString, p5.somString)

        // Ligger alle fremmøtte i rommet som fjernes, fordeles de på nytt fra tomme rom.
        listOf(p2, p4, p5).forEach { assertThat(oppmøte(treff, it, møtt = false).statusCode()).isEqualTo(200) }
        assertThat(lagredeRom(treff)).isEqualTo(mapOf(p3.somString to 2, p1.somString to 2))
        assertThat(slettArbeidsgiver(treff, ag3).statusCode()).isEqualTo(204)
        assertThat(lagredeRom(treff)).isEqualTo(mapOf(p1.somString to 1, p3.somString to 1))
        assertThat(lagretRotasjon(treff)).isEqualTo(mapOf(ag2.somString to 1))
    }

    @Test
    fun `arbeidsgiver med personer i startrommet kan ikke slettes etter at møteoppsettet er lagret`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val (ag1, _) = aktiveArbeidsgivere(treff)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        møteoppsett(treff)
        val romFør = lagredeRom(treff)
        val rotasjonFør = lagretRotasjon(treff)

        val blokkert = slettArbeidsgiver(treff, ag1)

        assertThat(blokkert.statusCode()).isEqualTo(409)
        assertThat(mapper.readTree(blokkert.body())["hint"].asString()).isEqualTo("Flytt personene ut av arbeidsgiverens rom først.")
        assertThat(lagredeRom(treff)).isEqualTo(romFør)
        assertThat(lagretRotasjon(treff)).isEqualTo(rotasjonFør)
    }

    @Test
    fun `arbeidsgiver lagt til etter innsjekk får et tomt rom før møteoppsettet er lagret`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        val p3 = jobbsøker(treff, "00000000042")
        listOf(p1, p2, p3).forEach { oppmøte(treff, it, møtt = true) }
        val romFør = lagredeRom(treff)

        val ny = opprettArbeidsgiverViaApi(treff, "000000001")

        assertThat(lagredeRom(treff)).isEqualTo(romFør)
        assertThat(lagretRotasjon(treff)[ny.somString]).isEqualTo(3)
        val rom = aggregat(treff)["rom"]
        assertThat(rom).hasSize(3)
        assertThat(rom.first { it["romnummer"].asInt() == 3 }["jobbsøkere"]).isEmpty()

        val p4 = jobbsøker(treff, "00000000025")
        oppmøte(treff, p4, møtt = true)
        assertThat(lagredeRom(treff)).isEqualTo(romFør + (p4.somString to 3))
    }

    @Test
    fun `innsjekk etter at alle oppmøter er angret beholder startrommene til arbeidsgiverne`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val (ag1, ag2) = aktiveArbeidsgivere(treff)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        assertThat(slettArbeidsgiver(treff, ag1).statusCode()).isEqualTo(204)
        assertThat(opprettArbeidsgiverViaApi(treff, "999999991", medBehov = true)).isEqualTo(ag1)
        // Den reaktiverte arbeidsgiveren får det ledige rommet, ikke rommet etter rekkefølgen på intern id.
        val rotasjon = mapOf(ag2.somString to 1, ag1.somString to 2)
        assertThat(lagretRotasjon(treff)).isEqualTo(rotasjon)

        assertThat(oppmøte(treff, p1, møtt = false).statusCode()).isEqualTo(200)
        assertThat(lagredeRom(treff)).isEmpty()
        assertThat(lagretRotasjon(treff)).isEqualTo(rotasjon)

        assertThat(oppmøte(treff, p1, møtt = true).statusCode()).isEqualTo(200)

        assertThat(lagretRotasjon(treff)).isEqualTo(rotasjon)
        assertThat(lagredeRom(treff)).isEqualTo(mapOf(p1.somString to 1))
        assertThat(aggregat(treff)["arbeidsgiverRekkefølge"]
            .associate { it["arbeidsgiverTreffId"].asString() to it["førsteRomnummer"].asInt() })
            .isEqualTo(rotasjon)
    }

    @Test
    fun `ugyldig lagret rotasjon gir samme startrom ved lesing, oppretting og lagring av møteoppsett`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val (ag1, ag2) = aktiveArbeidsgivere(treff)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        assertThat(oppmøte(treff, p1, møtt = false).statusCode()).isEqualTo(200)
        assertThat(lagredeRom(treff)).isEmpty()
        val gyldig = mapOf(ag1.somString to 1, ag2.somString to 2)
        val duplikat = mapOf(ag1.somString to 1, ag2.somString to 1)

        // Lesing: to arbeidsgivere med startrom 1 vises ikke i samme rom.
        settStartrom(ag2, 1)
        assertThat(lagretRotasjon(treff)).isEqualTo(duplikat)
        assertThat(visteStartrom(treff)).isEqualTo(gyldig)

        // Oppretting ved innsjekk gir det samme som lesingen viste.
        assertThat(oppmøte(treff, p1, møtt = true).statusCode()).isEqualTo(200)
        assertThat(lagretRotasjon(treff)).isEqualTo(gyldig)
        assertThat(visteStartrom(treff)).isEqualTo(gyldig)

        // Første lagring av møteoppsettet skriver ikke duplikatet tilbake.
        settStartrom(ag2, 1)
        assertThat(visteStartrom(treff)).isEqualTo(gyldig)
        assertThat(møteoppsett(treff).statusCode()).isEqualTo(200)
        assertThat(lagretRotasjon(treff)).isEqualTo(gyldig)
        assertThat(visteStartrom(treff)).isEqualTo(gyldig)
    }

    @Test
    fun `møteoppsett oppretter romfordeling og rotasjon første gang`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        oppmøte(treff, p1, møtt = true)
        oppmøte(treff, p2, møtt = true)

        assertThat(møteoppsett(treff).statusCode()).isEqualTo(200)

        val svar = aggregat(treff)
        assertThat(svar["gjeldendeSteg"].asString()).isEqualTo("ROM")
        assertThat(svar["starttidspunkt"].asString()).isEqualTo("09:00")
        assertThat(svar["rom"]).hasSize(2)
        assertThat(svar["rom"].flatMap { it["jobbsøkere"] }.map { it.asString() })
            .containsExactly(p1.somString, p2.somString)
        assertThat(svar["arbeidsgiverRekkefølge"].values().map { it["førsteRomnummer"].asInt() }).containsExactly(1, 2)
    }

    @Test
    fun `endret møteoppsett beholder romfordelingen`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        val romFørst = aggregat(treff)["rom"].toString()

        assertThat(møteoppsett(treff, start = "11:30", varighet = 20).statusCode()).isEqualTo(200)

        val etter = aggregat(treff)
        assertThat(etter["starttidspunkt"].asString()).isEqualTo("11:30")
        assertThat(etter["varighetPerMøteMinutter"].asInt()).isEqualTo(20)
        assertThat(etter["rom"].toString()).isEqualTo(romFørst)
    }

    @Test
    fun `møteoppsett kan endres selv om alle oppmøter er fjernet`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        oppmøte(treff, person, møtt = false)

        assertThat(møteoppsett(treff, start = "12:00").statusCode()).isEqualTo(200)

        assertThat(aggregat(treff)["starttidspunkt"].asString()).isEqualTo("12:00")
        assertThat(antallTreffHendelser(treff, "TREFFGJENNOMFØRING_OPPRETTET")).isEqualTo(1)
        assertThat(antallTreffHendelser(treff, "TREFFGJENNOMFØRING_OPPSETT_ENDRET")).isEqualTo(1)
    }

    @Test
    fun `uendret møteoppsett skriver ingen ny hendelse`() {
        val treff = workOpTreff()
        oppmøte(treff, jobbsøker(treff), møtt = true)
        møteoppsett(treff)

        assertThat(møteoppsett(treff).statusCode()).isEqualTo(200)

        assertThat(antallTreffHendelser(treff, "TREFFGJENNOMFØRING_OPPRETTET")).isEqualTo(1)
        assertThat(antallTreffHendelser(treff, "TREFFGJENNOMFØRING_OPPSETT_ENDRET")).isEqualTo(0)
    }

    @Test
    fun `møteoppsett avvises på et vanlig treff`() {
        val treff = vanligTreff()
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)

        assertThat(møteoppsett(treff).statusCode()).isEqualTo(400)
    }

    @Test
    fun `møteoppsett krever minst én fremmøtt`() {
        val treff = workOpTreff()

        assertThat(møteoppsett(treff).statusCode()).isEqualTo(400)
    }

    @Test
    fun `møteoppsett krever minst én arbeidsgiver, og én arbeidsgiver gir ett rom`() {
        val treff = workOpTreff(antallArbeidsgivere = 0)
        oppmøte(treff, jobbsøker(treff), møtt = true)

        assertThat(møteoppsett(treff).statusCode()).isEqualTo(400)
        assertThat(aggregat(treff)["rom"]).isEmpty()

        arbeidsgiver(treff)
        assertThat(møteoppsett(treff).statusCode()).isEqualTo(200)
        val svar = aggregat(treff)
        assertThat(svar["antallRom"].asInt()).isEqualTo(1)
        assertThat(svar["arbeidsgiverRekkefølge"]).hasSize(1)
    }

    @Test
    fun `ugyldig starttidspunkt avvises`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)

        assertThat(møteoppsett(treff, start = "25:00").statusCode()).isEqualTo(400)
        assertThat(møteoppsett(treff, varighet = 0).statusCode()).isEqualTo(400)
    }

    @Test
    fun `arbeidsgiver lagt til etter møteoppsett får rom og posisjon ved lesing`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)

        arbeidsgiver(treff, "999999999")

        val svar = aggregat(treff)
        assertThat(svar["antallRom"].asInt()).isEqualTo(3)
        assertThat(svar["rom"]).hasSize(3)
        assertThat(svar["arbeidsgiverRekkefølge"]).hasSize(3)
        assertThat(svar["arbeidsgiverRekkefølge"].values().map { it["førsteRomnummer"].asInt() }.toSet()).hasSize(3)
    }

    @Test
    fun `fjerning av oppmøte med registreringer gir 409 og ingen sideeffekt`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)

        val respons = oppmøte(treff, person, møtt = false)

        assertThat(respons.statusCode()).isEqualTo(409)
        val feil = mapper.readTree(respons.body())
        assertThat(feil["title"].asString()).isEqualTo("OppmøteKanIkkeFjernesException")
        assertThat(feil["hint"].asString()).isEqualTo("Fjern registrerte interesser først.")
        assertThat(oppmøteliste(treff)).containsExactly(person.somString)
        assertThat(aggregat(treff)["interesser"]).hasSize(1)
    }

    @Test
    fun `registreringene må ryddes nedenfra og opp før oppmøtet kan fjernes, og de andre beholder sine`() {
        val s = fulltScenario()
        assertThat(interesse(s.treff, s.p2, s.ag2, interessert = true).statusCode()).isEqualTo(200)

        assertThat(oppmøte(s.treff, s.p1, møtt = false).statusCode()).isEqualTo(409)
        assertThat(interesse(s.treff, s.p1, s.ag1, interessert = false).statusCode()).isEqualTo(409)

        assertThat(nullstillVurdering(s.treff, s.p1, s.ag1).statusCode()).isEqualTo(200)
        assertThat(interesse(s.treff, s.p1, s.ag1, interessert = false).statusCode()).isEqualTo(200)
        assertThat(oppmøte(s.treff, s.p1, møtt = false).statusCode()).isEqualTo(200)

        val etter = aggregat(s.treff)
        val p1 = s.p1.somString
        val p2 = s.p2.somString
        val fordelte = etter["intervjufordelinger"].flatMap {
            it["inkludertePersonTreffIder"] + it["ekskludertePersonTreffIder"]
        }.map { it.asString() }
        assertThat(etter["gjeldendeSteg"].asString()).isEqualTo("VURDERING")
        assertThat(etter["oppmøte"].values().map { it.asString() }).containsExactly(p2)
        assertThat(etter["interesser"].values().map { it["personTreffId"].asString() }).containsOnly(p2).hasSize(2)
        assertThat(fordelte).containsOnly(p2).hasSize(2)
        assertThat(etter["vurderinger"]).isEmpty()
        assertThat(etter["rom"].flatMap { it["jobbsøkere"] }.map { it.asString() }).containsExactly(p2)
    }

    @Test
    fun `oppmøtet kan fjernes etter at interessen er ryddet, og gir kun oppmøtehendelsen`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)

        assertThat(interesse(treff, person, ag, interessert = false).statusCode()).isEqualTo(200)
        assertThat(oppmøte(treff, person, møtt = false).statusCode()).isEqualTo(200)

        val svar = aggregat(treff)
        assertThat(svar["oppmøte"]).isEmpty()
        assertThat(svar["interesser"]).isEmpty()
        assertThat(antallHendelser(treff, "REGISTRERT_OPPMØTE_FJERNET")).isEqualTo(1)
    }

    @Test
    fun `interesse endrer gjeldende steg uten å skrive hendelser`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        val førJobbsøker = antallJobbsøkerhendelser(treff)
        val førArbeidsgiver = antallArbeidsgiverhendelser(treff)

        assertThat(interesse(treff, person, ag, interessert = true).statusCode()).isEqualTo(200)

        assertThat(aggregat(treff)["gjeldendeSteg"].asString()).isEqualTo("INTERESSE")
        assertThat(aggregat(treff)["interesser"]).hasSize(1)
        assertThat(antallJobbsøkerhendelser(treff)).isEqualTo(førJobbsøker)
        assertThat(antallArbeidsgiverhendelser(treff)).isEqualTo(førArbeidsgiver)

        assertThat(interesse(treff, person, ag, interessert = false).statusCode()).isEqualTo(200)

        assertThat(aggregat(treff)["interesser"]).isEmpty()
        assertThat(antallJobbsøkerhendelser(treff)).isEqualTo(førJobbsøker)
        assertThat(antallArbeidsgiverhendelser(treff)).isEqualTo(førArbeidsgiver)
    }

    @Test
    fun `interesse er idempotent ved gjentakelse`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)

        interesse(treff, person, ag, interessert = true)
        interesse(treff, person, ag, interessert = true)

        assertThat(aggregat(treff)["interesser"]).hasSize(1)
    }

    @Test
    fun `bare fremmøtte kan registrere interesse`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)

        assertThat(interesse(treff, person, ag, interessert = true).statusCode()).isEqualTo(400)
    }

    @Test
    fun `fordel erstatter hele fordelingen`() {
        val treff = workOpTreff()
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        val ag = aktivArbeidsgiver(treff)
        listOf(p1, p2).forEach { oppmøte(treff, it, møtt = true) }
        listOf(p1, p2).forEach { interesse(treff, it, ag, interessert = true) }

        assertThat(post(treff, "/treffgjennomforing/intervjufordeling/fordel").statusCode()).isEqualTo(200)

        val fordelinger = aggregat(treff)["intervjufordelinger"]
        assertThat(fordelinger).hasSize(1)
        assertThat(fordelinger[0]["inkludertePersonTreffIder"].values().map { it.asString() })
            .containsExactlyInAnyOrder(p1.somString, p2.somString)
        assertThat(aggregat(treff)["gjeldendeSteg"].asString()).isEqualTo("FORDELING")
    }

    @Test
    fun `interesse registrert etter fordelingen speiles inn i eksisterende og ny fordeling`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        val (ag1, ag2) = aktiveArbeidsgivere(treff)

        listOf(p1, p2).forEach { oppmøte(treff, it, møtt = true) }
        interesse(treff, p1, ag1, interessert = true)

        assertThat(post(treff, "/treffgjennomforing/intervjufordeling/fordel").statusCode()).isEqualTo(200)

        val fordelingerFør = aggregat(treff)["intervjufordelinger"]
        assertThat(fordelingerFør).hasSize(1)
        assertThat(fordelingerFør[0]["arbeidsgiverTreffId"].asString()).isEqualTo(ag1.somString)

        assertThat(interesse(treff, p2, ag1, interessert = true).statusCode()).isEqualTo(200)
        assertThat(interesse(treff, p2, ag2, interessert = true).statusCode()).isEqualTo(200)

        val fordelingerEtter = aggregat(treff)["intervjufordelinger"]
        val ag1Fordeling = fordelingerEtter.single { it["arbeidsgiverTreffId"].asString() == ag1.somString }
        assertThat(ag1Fordeling["inkludertePersonTreffIder"].values().map { it.asString() })
            .containsExactly(p1.somString, p2.somString)
        val ag2Fordeling = fordelingerEtter.firstOrNull { it["arbeidsgiverTreffId"].asString() == ag2.somString }
        assertThat(ag2Fordeling).isNotNull
        assertThat(ag2Fordeling!!["inkludertePersonTreffIder"].values().map { it.asString() })
            .containsExactly(p2.somString)

        assertThat(interesse(treff, p2, ag2, interessert = false).statusCode()).isEqualTo(200)

        val fordelingerEtterFjernet = aggregat(treff)["intervjufordelinger"]
        val ag2FordelingEtterFjernet = fordelingerEtterFjernet.firstOrNull { it["arbeidsgiverTreffId"].asString() == ag2.somString }
        assertThat(ag2FordelingEtterFjernet?.get("inkludertePersonTreffIder")).isNullOrEmpty()
    }

    @Test
    fun `interesse for arbeidsgiver lagt til etter fordelingen speiles inn i fordelingen`() {
        // Som i testkjøringen: fem arbeidsgivere er fordelt før den sjette legges til.
        val treff = workOpTreff(antallArbeidsgivere = 5)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        listOf(p1, p2).forEach { oppmøte(treff, it, møtt = true) }
        møteoppsett(treff)
        aktiveArbeidsgivere(treff).forEach { interesse(treff, p1, it, interessert = true) }
        assertThat(post(treff, "/treffgjennomforing/intervjufordeling/fordel").statusCode()).isEqualTo(200)

        val ny = opprettArbeidsgiverViaApi(treff, "000000001")
        assertThat(interesse(treff, p2, ny, interessert = true).statusCode()).isEqualTo(200)

        val nyFordeling = aggregat(treff)["intervjufordelinger"]
            .single { it["arbeidsgiverTreffId"].asString() == ny.somString }
        assertThat(nyFordeling["inkludertePersonTreffIder"].values().map { it.asString() }).containsExactly(p2.somString)
    }

    @Test
    fun `interesse for gjeninnlagt arbeidsgiver speiles inn i fordelingen`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        val (ag1, ag2) = aktiveArbeidsgivere(treff)
        // p2 møter etter slettingen. Ellers står p2 i startrommet til ag2, og slettingen avvises.
        oppmøte(treff, p1, møtt = true)
        interesse(treff, p1, ag1, interessert = true)
        assertThat(post(treff, "/treffgjennomforing/intervjufordeling/fordel").statusCode()).isEqualTo(200)
        // Klienten kan ha lagret en tom fordeling for arbeidsgiveren før den ble fjernet.
        assertThat(intervjufordeling(treff, ag2).statusCode()).isEqualTo(200)
        assertThat(slettArbeidsgiver(treff, ag2).statusCode()).isEqualTo(204)
        val gjeninnlagt = opprettArbeidsgiverViaApi(treff, "999999992", true)
        assertThat(gjeninnlagt).isEqualTo(ag2)
        oppmøte(treff, p2, møtt = true)

        assertThat(interesse(treff, p2, gjeninnlagt, interessert = true).statusCode()).isEqualTo(200)

        val fordeling = aggregat(treff)["intervjufordelinger"]
            .single { it["arbeidsgiverTreffId"].asString() == gjeninnlagt.somString }
        assertThat(fordeling["inkludertePersonTreffIder"].values().map { it.asString() }).containsExactly(p2.somString)
    }

    @Test
    fun `vanlig treff får ingen intervjufordeling når interesse registreres etter vurderingen`() {
        val treff = vanligTreff()
        val første = jobbsøker(treff, "00000000022")
        val andre = jobbsøker(treff, "00000000036")
        val ag = aktivArbeidsgiver(treff)
        listOf(første, andre).forEach { oppmøte(treff, it, møtt = true) }
        interesse(treff, første, ag, interessert = true)
        assertThat(vurderingFor(treff, første, ag, ""","vurderingsstatus":"AKTUELL"""").statusCode()).isEqualTo(200)
        assertThat(aggregat(treff)["gjeldendeSteg"].asString()).isEqualTo("VURDERING")

        assertThat(interesse(treff, andre, ag, interessert = true).statusCode()).isEqualTo(200)

        val svar = aggregat(treff)
        assertThat(svar["interesser"]).hasSize(2)
        assertThat(svar["intervjufordelinger"]).isEmpty()
    }

    @Test
    fun `vurdering lagres, og en tom rad slettes`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)

        assertThat(vurderingFor(treff, person, ag, ""","vurderingsstatus":"AKTUELL","jobbtilbud":true""").statusCode())
            .isEqualTo(200)

        val lagret = aggregat(treff)["vurderinger"]
        assertThat(lagret).hasSize(1)
        assertThat(lagret[0]["vurderingsstatus"].asString()).isEqualTo("AKTUELL")

        vurderingFor(treff, person, ag, ""","vurderingsstatus":null,"jobbtilbud":false""")
        assertThat(aggregat(treff)["vurderinger"]).isEmpty()
    }

    @Test
    fun `vurdering skriver én hendelse per endret felt, også når datoen for 2 intervju endres`() {
        val treff = vanligTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        val felles = ""","vurderingsstatus":"AKTUELL","vurderingsnotat":["AG_GODT_INNTRYKK"],"jobbtilbud":true"""

        assertThat(vurderingFor(treff, person, ag, """$felles,"avtaltIntervju":true""").statusCode()).isEqualTo(200)
        assertThat(oppfølgingshendelser(treff)).containsExactlyInAnyOrder(
            "VURDERT", "NOTAT_LAGT_TIL", "AVTALT_INTERVJU", "JOBBTILBUD_GITT",
        )

        vurderingFor(treff, person, ag, """$felles,"avtaltIntervju":true,"avtaltIntervjuDato":"2026-09-01"""")
        vurderingFor(treff, person, ag, """$felles,"avtaltIntervju":true,"avtaltIntervjuDato":"2026-09-02"""")
        vurderingFor(treff, person, ag, """$felles,"avtaltIntervju":true,"avtaltIntervjuDato":"2026-09-02"""")
        vurderingFor(treff, person, ag, """$felles,"avtaltIntervju":false""")

        assertThat(oppfølgingshendelser(treff).drop(4)).containsExactly(
            "AVTALT_INTERVJU_DATO_ENDRET", "AVTALT_INTERVJU_DATO_ENDRET", "AVTALT_INTERVJU_ANGRET",
        )
        val datoer = db.hentJobbsøkerHendelser(treff)
            .filter { it.hendelsestype == JobbsøkerHendelsestype.AVTALT_INTERVJU_DATO_ENDRET }
            .map { (it.hendelseData as AvtaltIntervjuHendelseDataDto).dato }
        assertThat(datoer).containsExactly("2026-09-01", "2026-09-02")
    }

    @Test
    fun `vurdering krever at jobbsøkeren har møtt opp`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)

        assertThat(vurderingFor(treff, person, ag, ""","vurderingsstatus":"AKTUELL"""").statusCode()).isEqualTo(400)
        assertThat(aggregat(treff)["vurderinger"]).isEmpty()
    }

    @Test
    fun `vurderingen beholdes når jobbsøkeren tas ut av intervjufordelingen`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)
        assertThat(post(treff, "/treffgjennomforing/intervjufordeling/fordel").statusCode()).isEqualTo(200)
        assertThat(vurderingFor(treff, person, ag, ""","vurderingsnotat":["AG_IKKE_RIKTIG_MATCH"]""").statusCode()).isEqualTo(200)

        assertThat(intervjufordeling(treff, ag, ekskluderte = listOf(person)).statusCode()).isEqualTo(200)

        val vurdering = aggregat(treff)["vurderinger"].single()
        assertThat(vurdering["vurderingsnotat"].values().map { it.asString() }).containsExactly("AG_IKKE_RIKTIG_MATCH")
    }

    @Test
    fun `notater som ikke lenger finnes hoppes over ved lesing`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)
        assertThat(vurderingFor(treff, person, ag, ""","vurderingsnotat":["AG_GODT_INNTRYKK"]""").statusCode()).isEqualTo(200)
        db.dataSource.connection.use { connection ->
            connection.prepareStatement(
                "UPDATE vurdering SET vurderingsnotat = ARRAY['AG_VIL_MØTE_FLERE', 'AG_GODT_INNTRYKK', 'JS_HELSE_KAPASITET']"
            ).use { it.executeUpdate() }
        }

        val vurdering = aggregat(treff)["vurderinger"].single()
        assertThat(vurdering["vurderingsnotat"].values().map { it.asString() }).containsExactly("AG_GODT_INNTRYKK")

        val førJobbsøker = antallJobbsøkerhendelser(treff)
        assertThat(vurderingFor(treff, person, ag, ""","vurderingsnotat":["AG_GODT_INNTRYKK"]""").statusCode()).isEqualTo(200)
        assertThat(antallJobbsøkerhendelser(treff)).isEqualTo(førJobbsøker)
    }

    @Test
    fun `fjernede notater avvises ved lagring`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)

        assertThat(vurderingFor(treff, person, ag, ""","vurderingsnotat":["JS_HELSE_KAPASITET"]""").statusCode()).isEqualTo(400)
        assertThat(aggregat(treff)["vurderinger"]).isEmpty()
    }

    @Test
    fun `dato for avtalt intervju uten avkryssing avvises`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)

        val felter = ""","avtaltIntervju":false,"avtaltIntervjuDato":"2026-09-01""""
        assertThat(vurderingFor(treff, person, ag, felter).statusCode()).isEqualTo(400)
    }

    @Test
    fun `vanlig treff kan registrere oppmøte, interesse og vurdering uten møteoppsett`() {
        val treff = vanligTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)

        oppmøte(treff, person, møtt = true)
        assertThat(interesse(treff, person, ag, interessert = true).statusCode()).isEqualTo(200)

        assertThat(vurderingFor(treff, person, ag, ""","vurderingsstatus":"KANSKJE"""").statusCode()).isEqualTo(200)

        val svar = aggregat(treff)
        assertThat(svar["gjeldendeSteg"].asString()).isEqualTo("VURDERING")
        assertThat(svar["rom"]).isEmpty()
        assertThat(svar["intervjufordelinger"]).isEmpty()
        assertThat(svar["vurderinger"]).hasSize(1)
    }

    @Test
    fun `flytting til annet rom flytter personen og bevarer andre`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        oppmøte(treff, p1, møtt = true)
        oppmøte(treff, p2, møtt = true)
        møteoppsett(treff)

        val flyttP2TilRom1 = """{"romnummer":1}"""
        assertThat(put(treff, "/treffgjennomforing/romfordeling/${p2.somString}", flyttP2TilRom1).statusCode()).isEqualTo(200)

        val rom = aggregat(treff)["rom"]
        assertThat(rom.first { it["romnummer"].asInt() == 1 }["jobbsøkere"].values().map { it.asString() })
            .containsExactlyInAnyOrder(p1.somString, p2.somString)
        assertThat(rom.first { it["romnummer"].asInt() == 2 }["jobbsøkere"]).isEmpty()
    }

    @Test
    fun `flytting til samme rom er idempotent`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        møteoppsett(treff)

        assertThat(flyttTilRom(treff, p1, 2).statusCode()).isEqualTo(200)
        val førsteFordeling = aggregat(treff)["rom"]
        assertThat(flyttTilRom(treff, p1, 2).statusCode()).isEqualTo(200)
        val gjentattFordeling = aggregat(treff)["rom"]
        assertThat(gjentattFordeling).isEqualTo(førsteFordeling)
        assertThat(gjentattFordeling.first { it["romnummer"].asInt() == 2 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p1.somString)
    }

    @Test
    fun `flytting avviser person fra et annet treff og manglende møteoppsett`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff, "00000000022")
        val annetTreff = workOpTreff()
        val annenPerson = jobbsøker(annetTreff, "00000000036")
        oppmøte(treff, person, møtt = true)
        oppmøte(annetTreff, annenPerson, møtt = true)

        assertThat(flyttTilRom(treff, person, 2).statusCode()).isEqualTo(400)
        møteoppsett(treff)
        val før = aggregat(treff)["rom"]
        assertThat(flyttTilRom(treff, annenPerson, 2).statusCode()).isEqualTo(400)
        assertThat(aggregat(treff)["rom"]).isEqualTo(før)
    }

    @Test
    fun `rom beholdes når siste oppmøte fjernes og ny fremmøtt kan flyttes`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff, "00000000022")
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        oppmøte(treff, person, møtt = false)

        val tommeRom = aggregat(treff)["rom"]
        assertThat(tommeRom).hasSize(2)
        assertThat(tommeRom.flatMap { it["jobbsøkere"].toList() }).isEmpty()

        val nyPerson = jobbsøker(treff, "00000000036")
        oppmøte(treff, nyPerson, møtt = true)
        assertThat(flyttTilRom(treff, nyPerson, 2).statusCode()).isEqualTo(200)
        val rom = aggregat(treff)["rom"]
        assertThat(rom.first { it["romnummer"].asInt() == 2 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(nyPerson.somString)
    }

    @Test
    fun `fordeling av rom på nytt krever møteoppsett`() {
        val treff = workOpTreff()
        oppmøte(treff, jobbsøker(treff), møtt = true)
        val romFraInnsjekk = lagredeRom(treff)

        assertThat(post(treff, "/treffgjennomforing/romfordeling/fordel").statusCode()).isEqualTo(400)
        assertThat(lagredeRom(treff)).isEqualTo(romFraInnsjekk)
    }

    @Test
    fun `flytting avvises med ugyldig romnummer`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)

        val ugyldigRom = """{"romnummer":99}"""
        assertThat(put(treff, "/treffgjennomforing/romfordeling/${person.somString}", ugyldigRom).statusCode()).isEqualTo(400)
    }

    @Test
    fun `flytting avviser person som ikke er fremmøtt`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff)
        val hjemme = jobbsøker(treff, "00000000036")
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)

        val flyttHjemme = """{"romnummer":1}"""
        assertThat(put(treff, "/treffgjennomforing/romfordeling/${hjemme.somString}", flyttHjemme).statusCode()).isEqualTo(400)
    }

    @Test
    fun `flytting av nylig fremmøtt uten lagret romrad bevarer beregnet plassering for andre`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        oppmøte(treff, p1, møtt = true)
        oppmøte(treff, p2, møtt = true)
        møteoppsett(treff)

        val p3 = jobbsøker(treff, "00000000042")
        val p4 = jobbsøker(treff, "00000000045")
        oppmøte(treff, p3, møtt = true)
        oppmøte(treff, p4, møtt = true)

        val før = aggregat(treff)["rom"]
        assertThat(før.first { it["romnummer"].asInt() == 1 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p1.somString, p3.somString)
        assertThat(før.first { it["romnummer"].asInt() == 2 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p2.somString, p4.somString)
        assertThat(flyttTilRom(treff, p3, 2).statusCode()).isEqualTo(200)

        val rom = aggregat(treff)["rom"]
        assertThat(rom.first { it["romnummer"].asInt() == 1 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p1.somString)
        assertThat(rom.first { it["romnummer"].asInt() == 2 }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p2.somString, p3.somString, p4.somString)
    }

    @Test
    fun `fordelRomPåNytt fordeler alle fremmøtte jevnt på rom`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        val p3 = jobbsøker(treff, "00000000042")
        oppmøte(treff, p1, møtt = true)
        oppmøte(treff, p2, møtt = true)
        oppmøte(treff, p3, møtt = true)
        møteoppsett(treff)

        // Manuelt flytt p2 og p3 til rom 1
        assertThat(put(treff, "/treffgjennomforing/romfordeling/${p2.somString}", """{"romnummer":1}""").statusCode()).isEqualTo(200)
        assertThat(put(treff, "/treffgjennomforing/romfordeling/${p3.somString}", """{"romnummer":1}""").statusCode()).isEqualTo(200)

        // Kall fordel på nytt
        val respons = post(treff, "/treffgjennomforing/romfordeling/fordel", "{}")
        assertThat(respons.statusCode()).isEqualTo(200)

        val rom = aggregat(treff)["rom"]
        val r1 = rom.first { it["romnummer"].asInt() == 1 }["jobbsøkere"].values().map { it.asString() }
        val r2 = rom.first { it["romnummer"].asInt() == 2 }["jobbsøkere"].values().map { it.asString() }
        assertThat(r1).hasSize(2)
        assertThat(r2).hasSize(1)
        assertThat(r1 + r2).containsExactlyInAnyOrder(p1.somString, p2.somString, p3.somString)
    }

    @Test
    fun `romnavn kan lagres før møteoppsettet, også på tomt rom, og to rom kan bytte navn`() {
        val treff = workOpTreff(antallArbeidsgivere = 3)
        oppmøte(treff, jobbsøker(treff), møtt = true)
        assertThat(aggregat(treff)["rom"].values()).allSatisfy { rom ->
            assertThat(rom.has("navn")).isTrue()
            assertThat(rom["navn"].isNull).isTrue()
        }

        val svar = romnavn(treff, "  Fjorden ", "Rom 201", null)

        assertThat(svar.statusCode()).withFailMessage(svar.body()).isEqualTo(200)
        assertThat(visteRomnavn(mapper.readTree(svar.body()))).containsExactly("Fjorden", "Rom 201", null)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Fjorden", "Rom 201", null)

        assertThat(romnavn(treff, "Rom 201", "Fjorden", null).statusCode()).isEqualTo(200)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Rom 201", "Fjorden", null)
    }

    @Test
    fun `blankt romnavn lagres ikke som eget navn`() {
        val treff = workOpTreff(antallArbeidsgivere = 3)
        oppmøte(treff, jobbsøker(treff), møtt = true)
        assertThat(romnavn(treff, "Fjorden", "Vidda", "Skogen").statusCode()).isEqualTo(200)

        assertThat(romnavn(treff, "", "   ", null).statusCode()).isEqualTo(200)

        assertThat(visteRomnavn(aggregat(treff))).containsExactly(null, null, null)
    }

    @Test
    fun `eget navn som er likt standardnavnet, beholdes når rommet får nytt nummer`() {
        val treff = workOpTreff(antallArbeidsgivere = 3)
        oppmøte(treff, jobbsøker(treff), møtt = true)
        assertThat(romnavn(treff, "Vest", "Øst", "Rom 2").statusCode()).isEqualTo(200)

        assertThat(slettArbeidsgiver(treff, aktiveArbeidsgivere(treff)[0]).statusCode()).isEqualTo(204)
        assertThat(romnavn(treff, "Østfløy", "Rom 2").statusCode()).isEqualTo(200)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Østfløy", "Rom 2")

        assertThat(slettArbeidsgiver(treff, aktiveArbeidsgivere(treff)[0]).statusCode()).isEqualTo(204)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Rom 2")
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig romnavn som er for langt"},{"romnummer":2,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig\nnavn"},{"romnummer":2,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig\u0000navn"},{"romnummer":2,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig\u2028navn"},{"romnummer":2,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig\u2029navn"},{"romnummer":2,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig"},{"romnummer":2,"navn":"HEMMELIG"}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"rom 2"},{"romnummer":2,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig"}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig"},{"romnummer":1,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig"},{"romnummer":3,"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig"},{"navn":null}]}""",
            """{"romnavn":[{"romnummer":1,"navn":"Hemmelig"},null]}""",
            """{"romnavn":[]}""",
            """{"romnavn":null}""",
            "{}",
            "",
            "ikke json",
        ]
    )
    fun `ugyldige romnavn avvises uten endring og uten å gjengi navnet`(body: String) {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        oppmøte(treff, jobbsøker(treff), møtt = true)
        assertThat(romnavn(treff, "Fjorden", "Vidda").statusCode()).isEqualTo(200)

        val svar = put(treff, "/treffgjennomforing/romnavn", body)

        assertThat(svar.statusCode()).withFailMessage(svar.body()).isEqualTo(400)
        assertThat(svar.body()).doesNotContainIgnoringCase("hemmelig")
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Fjorden", "Vidda")
    }

    @Test
    fun `romnavn på 30 tegn godtas, og romnavn avvises når treffet ikke har rom`() {
        val treff = workOpTreff()
        assertThat(romnavn(treff, "Fjorden").statusCode()).isEqualTo(400)

        oppmøte(treff, jobbsøker(treff), møtt = true)
        val langtNavn = "a".repeat(30)
        assertThat(romnavn(treff, langtNavn).statusCode()).isEqualTo(200)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly(langtNavn)
    }

    @Test
    fun `å skrevet med løst ringtegn lagres som vanlig å og regnes som samme romnavn`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        oppmøte(treff, jobbsøker(treff), møtt = true)

        assertThat(romnavn(treff, "Bla\u030a", "a".repeat(29) + "a\u030a").statusCode()).isEqualTo(200)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Bl\u00e5", "a".repeat(29) + "\u00e5")

        assertThat(romnavn(treff, "Bl\u00e5", "Bla\u030a").statusCode()).isEqualTo(400)
    }

    @Test
    fun `gjentatte og harde mellomrom i romnavn lagres som ett vanlig mellomrom`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        oppmøte(treff, jobbsøker(treff), møtt = true)

        assertThat(romnavn(treff, "Store  \u00a0 salen", "Rom  2").statusCode()).isEqualTo(200)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Store salen", "Rom 2")

        assertThat(romnavn(treff, "Rom  2", null).statusCode()).isEqualTo(400)
        assertThat(romnavn(treff, "Rom\u00a02", null).statusCode()).isEqualTo(400)
    }

    @Test
    fun `romnavn beholdes ved nytt møteoppsett, flytting, angret oppmøte og ny romfordeling`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        listOf(p1, p2).forEach { oppmøte(treff, it, møtt = true) }
        assertThat(romnavn(treff, "Fjorden", "Vidda").statusCode()).isEqualTo(200)

        listOf(
            møteoppsett(treff),
            møteoppsett(treff, start = "12:00"),
            flyttTilRom(treff, p1, 2),
            oppmøte(treff, p2, møtt = false),
            post(treff, "/treffgjennomforing/romfordeling/fordel"),
        ).forEach { svar ->
            assertThat(svar.statusCode()).withFailMessage(svar.body()).isEqualTo(200)
            assertThat(visteRomnavn(mapper.readTree(svar.body()))).containsExactly("Fjorden", "Vidda")
        }
    }

    @Test
    fun `romnavn følger rommet når en arbeidsgiver i midten slettes, og nytt rom får ikke navn`() {
        val treff = workOpTreff(antallArbeidsgivere = 5)
        val annetTreff = workOpTreff(antallArbeidsgivere = 5)
        listOf(treff, annetTreff).forEach {
            oppmøte(it, jobbsøker(it), møtt = true)
            assertThat(romnavn(it, "Fjorden", "Vidda", "Skogen", "Elva", "Toppen").statusCode()).isEqualTo(200)
        }

        assertThat(slettArbeidsgiver(treff, aktiveArbeidsgivere(treff)[1]).statusCode()).isEqualTo(204)
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Fjorden", "Skogen", "Elva", "Toppen")

        opprettArbeidsgiverViaApi(treff, "000000001")
        assertThat(visteRomnavn(aggregat(treff))).containsExactly("Fjorden", "Skogen", "Elva", "Toppen", null)
        assertThat(visteRomnavn(aggregat(annetTreff))).containsExactly("Fjorden", "Vidda", "Skogen", "Elva", "Toppen")
    }

    @Test
    fun `intervjufordeling må inneholde nøyaktig de interesserte`() {
        val treff = workOpTreff()
        val interessert = jobbsøker(treff, "00000000022")
        val utenInteresse = jobbsøker(treff, "00000000036")
        val ikkeMøtt = jobbsøker(treff, "00000000042")
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, interessert, møtt = true)
        oppmøte(treff, utenInteresse, møtt = true)
        assertThat(interesse(treff, interessert, ag, true).statusCode()).isEqualTo(200)
        val før = aggregat(treff)

        assertThat(intervjufordeling(treff, ag).statusCode()).isEqualTo(409)
        assertThat(intervjufordeling(treff, ag, inkluderte = listOf(interessert, utenInteresse)).statusCode()).isEqualTo(409)
        assertThat(intervjufordeling(treff, ag, inkluderte = listOf(interessert, ikkeMøtt)).statusCode()).isEqualTo(409)
        assertThat(aggregat(treff)).isEqualTo(før)

        assertThat(intervjufordeling(treff, ag, ekskluderte = listOf(interessert)).statusCode()).isEqualTo(200)
    }

    @Test
    fun `intervjufordeling avviser person som er både inkludert og ekskludert`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)

        val overlapp = """
            {"arbeidsgiverTreffId":"${ag.somString}","inkludertePersonTreffIder":["${person.somString}"],"ekskludertePersonTreffIder":["${person.somString}"]}
        """.trimIndent()
        assertThat(put(treff, "/treffgjennomforing/intervjufordeling", overlapp).statusCode()).isEqualTo(400)
    }

    @Test
    fun `gjeldende steg går bare framover`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        interesse(treff, person, ag, interessert = true)

        interesse(treff, person, ag, interessert = false)

        assertThat(aggregat(treff)["gjeldendeSteg"].asString()).isEqualTo("INTERESSE")
    }

    @Test
    fun `arbeidsgiver lagt til etter møteoppsett får tomt rom som personer kan flyttes til og fordeles til`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        møteoppsett(treff)

        val ag3 = arbeidsgiver(treff, "999999999")

        val etterTillegg = aggregat(treff)
        assertThat(etterTillegg["antallRom"].asInt()).isEqualTo(3)
        assertThat(etterTillegg["rom"]).hasSize(3)
        val ag3Rotasjon = etterTillegg["arbeidsgiverRekkefølge"].first { it["arbeidsgiverTreffId"].asString() == ag3.somString }
        val ag3Romnummer = ag3Rotasjon["førsteRomnummer"].asInt()
        assertThat(etterTillegg["rom"].first { it["romnummer"].asInt() == ag3Romnummer }["jobbsøkere"]).isEmpty()

        // Kan flytte person til ag3 sitt rom
        assertThat(flyttTilRom(treff, p1, ag3Romnummer).statusCode()).isEqualTo(200)
        val etterFlytt = aggregat(treff)["rom"]
        assertThat(etterFlytt.first { it["romnummer"].asInt() == ag3Romnummer }["jobbsøkere"].values().map { it.asString() })
            .containsExactly(p1.somString)

        // Kan registrere interesse for ag3
        assertThat(interesse(treff, p1, ag3, interessert = true).statusCode()).isEqualTo(200)
        assertThat(aggregat(treff)["interesser"]).hasSize(1)
    }

    @Test
    fun `sletting av arbeidsgiver med personer i rom avvises med ProblemDetails og 409`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        møteoppsett(treff)

        val agg = aggregat(treff)
        val ag1Id = agg["arbeidsgiverRekkefølge"].first { it["førsteRomnummer"].asInt() == 1 }["arbeidsgiverTreffId"].asString()
        val ag1 = ArbeidsgiverTreffId(ag1Id)

        // p1 starter i rom 1 (arbeidsgiver 1 sitt rom)
        val slettRespons = slettArbeidsgiver(treff, ag1)
        assertThat(slettRespons.statusCode()).isEqualTo(409)
        val feil = mapper.readTree(slettRespons.body())
        val problem = mapper.treeToValue(feil, ProblemDetails::class.java)
        assertThat(problem.type).isEqualTo("about:blank")
        assertThat(problem.title).isEqualTo("ArbeidsgiverKanIkkeSlettesException")
        assertThat(problem.status).isEqualTo(409)
        assertThat(problem.detail).isEqualTo("Arbeidsgiveren har registreringer i treffgjennomføringen og kan derfor ikke slettes.")
        assertThat(problem.feil).isEqualTo(problem.detail)
        assertThat(problem.hint).isEqualTo("Flytt personene ut av arbeidsgiverens rom først.")
        assertThat(problem.instance).isEqualTo("/api/rekrutteringstreff/${treff.somString}/arbeidsgiver/${ag1.somString}")
        assertThat(problem.timestamp).isNotNull()
        assertThat(problem.traceid).isNotBlank()
        assertThat(feil.propertyNames().asSequence().toSet()).containsExactlyInAnyOrder(
            "type", "title", "status", "detail", "instance", "timestamp", "traceid", "hint", "feil",
            "personerIRom", "interesser", "intervjufordelinger", "vurderinger",
        )
        assertThat(feil["personerIRom"].isInt).isTrue()
        assertThat(listOf("personerIRom", "interesser", "intervjufordelinger", "vurderinger").map { feil[it].asInt() })
            .containsExactly(1, 0, 0, 0)

        // Arbeidsgiver er ikke slettet
        assertThat(aggregat(treff)["antallRom"].asInt()).isEqualTo(2)
    }

    @Test
    fun `sletting av arbeidsgiver med interesser avvises med 409`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        møteoppsett(treff)

        // Flytt p1 til rom 2 slik at rom 1 blir tomt
        assertThat(flyttTilRom(treff, p1, 2).statusCode()).isEqualTo(200)

        val agg = aggregat(treff)
        val ag1Id = agg["arbeidsgiverRekkefølge"].first { it["førsteRomnummer"].asInt() == 1 }["arbeidsgiverTreffId"].asString()
        val ag1 = ArbeidsgiverTreffId(ag1Id)

        // Legg til interesse for ag1
        assertThat(interesse(treff, p1, ag1, interessert = true).statusCode()).isEqualTo(200)

        val slettRespons = slettArbeidsgiver(treff, ag1)
        assertThat(slettRespons.statusCode()).isEqualTo(409)
        val feil = mapper.readTree(slettRespons.body())
        assertThat(feil["hint"].asString()).isEqualTo("Fjern registrerte interesser først.")
        assertThat(listOf("personerIRom", "interesser", "intervjufordelinger", "vurderinger").map { feil[it].asInt() })
            .containsExactly(0, 1, 0, 0)
    }

    @Test
    fun `sletting av arbeidsgiver med vurdering avvises med 409`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        møteoppsett(treff)

        // Flytt p1 til rom 2 slik at rom 1 blir tomt
        assertThat(flyttTilRom(treff, p1, 2).statusCode()).isEqualTo(200)

        val agg = aggregat(treff)
        val ag1Id = agg["arbeidsgiverRekkefølge"].first { it["førsteRomnummer"].asInt() == 1 }["arbeidsgiverTreffId"].asString()
        val ag1 = ArbeidsgiverTreffId(ag1Id)

        assertThat(vurderingFor(treff, p1, ag1, ""","vurderingsstatus":"AKTUELL"""").statusCode()).isEqualTo(200)

        val slettRespons = slettArbeidsgiver(treff, ag1)
        assertThat(slettRespons.statusCode()).isEqualTo(409)
        val feil = mapper.readTree(slettRespons.body())
        assertThat(feil["hint"].asString()).isEqualTo("Nullstill registrerte vurderinger først.")
    }

    @Test
    fun `sletting av arbeidsgiver i tomt rom tillates selv med formidling og kompakterer møteplan`() {
        val treff = workOpTreff(antallArbeidsgivere = 3)
        val p1 = jobbsøker(treff, "00000000022")
        oppmøte(treff, p1, møtt = true)
        møteoppsett(treff)

        val aggFør = aggregat(treff)
        val ag2Id = aggFør["arbeidsgiverRekkefølge"].first { it["førsteRomnummer"].asInt() == 2 }["arbeidsgiverTreffId"].asString()
        val ag3Id = aggFør["arbeidsgiverRekkefølge"].first { it["førsteRomnummer"].asInt() == 3 }["arbeidsgiverTreffId"].asString()
        val ag2 = ArbeidsgiverTreffId(ag2Id)

        // p1 er i rom 3 (ag3 sitt rom)
        assertThat(flyttTilRom(treff, p1, 3).statusCode()).isEqualTo(200)

        // Opprett en formidling for ag2
        db.opprettFormidling(treff, p1, ag2, UUID.randomUUID(), UUID.randomUUID())

        // Slett ag2 (som har tomt rom 2 og kun formidling)
        val slettRespons = slettArbeidsgiver(treff, ag2)
        assertThat(slettRespons.statusCode()).isEqualTo(204)

        // Verifiser at møteplan er komprimert: antall rom er nå 2, ag3 har nå rom 2, og p1 er nå i rom 2
        val aggEtter = aggregat(treff)
        assertThat(aggEtter["antallRom"].asInt()).isEqualTo(2)
        assertThat(aggEtter["rom"]).hasSize(2)
        val nyAg3Rotasjon = aggEtter["arbeidsgiverRekkefølge"].first { it["arbeidsgiverTreffId"].asString() == ag3Id }
        assertThat(nyAg3Rotasjon["førsteRomnummer"].asInt()).isEqualTo(2)
        val rom2 = aggEtter["rom"].first { it["romnummer"].asInt() == 2 }
        assertThat(rom2["jobbsøkere"].values().map { it.asString() }).containsExactly(p1.somString)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `tillegg lagrer tomt rom uten å flytte sent fremmøtte`(medBehov: Boolean) {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        oppmøte(treff, p1, møtt = true)
        oppmøte(treff, p2, møtt = true)
        møteoppsett(treff)
        val sen = jobbsøker(treff, "00000000042")
        oppmøte(treff, sen, møtt = true)
        val romFør = lagredeRom(treff)
        assertThat(romFør[sen.somString]).isEqualTo(1)

        val ny = opprettArbeidsgiverViaApi(treff, "000000001", medBehov)

        assertThat(lagretRotasjon(treff)[ny.somString]).isEqualTo(3)
        assertThat(lagredeRom(treff)).isEqualTo(romFør)
        val etter = aggregat(treff)
        assertThat(etter["rom"].last()["jobbsøkere"]).isEmpty()
        assertThat(flyttTilRom(treff, sen, 3).statusCode()).isEqualTo(200)
        assertThat(post(treff, "/treffgjennomforing/romfordeling/fordel").statusCode()).isEqualTo(200)
        assertThat(aggregat(treff)["rom"].values().map { it["jobbsøkere"].size() }).containsExactly(1, 1, 1)
        assertThat(interesse(treff, sen, ny, true).statusCode()).isEqualTo(200)
        assertThat(post(treff, "/treffgjennomforing/intervjufordeling/fordel").statusCode()).isEqualTo(200)
        assertThat(vurderingFor(treff, sen, ny, ""","vurderingsstatus":"AKTUELL"""").statusCode()).isEqualTo(200)
    }

    @Test
    fun `sent oppmøte lagres i rom og blokkerer sletting frem til oppmøtet fjernes`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val første = jobbsøker(treff, "00000000022")
        oppmøte(treff, første, møtt = true)
        møteoppsett(treff)
        val sen = jobbsøker(treff, "00000000036")
        oppmøte(treff, sen, møtt = true)
        val arbeidsgiver = ArbeidsgiverTreffId(lagretRotasjon(treff).entries.single { it.value == 2 }.key)

        assertThat(lagredeRom(treff)[sen.somString]).isEqualTo(2)
        val blokkert = slettArbeidsgiver(treff, arbeidsgiver)
        assertThat(blokkert.statusCode()).isEqualTo(409)
        assertThat(mapper.readTree(blokkert.body())["hint"].asString()).isEqualTo("Flytt personene ut av arbeidsgiverens rom først.")

        assertThat(oppmøte(treff, sen, møtt = false).statusCode()).isEqualTo(200)
        assertThat(lagredeRom(treff)).doesNotContainKey(sen.somString)
        assertThat(slettArbeidsgiver(treff, arbeidsgiver).statusCode()).isEqualTo(204)
    }

    @Test
    fun `eldre beregnet romplassering blokkerer sletting uten lagring ved avvisning`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val første = jobbsøker(treff, "00000000022")
        oppmøte(treff, første, møtt = true)
        møteoppsett(treff)
        val sen = jobbsøker(treff, "00000000036")
        oppmøte(treff, sen, møtt = true)
        fjernLagretRom(sen)
        val arbeidsgiver = ArbeidsgiverTreffId(lagretRotasjon(treff).entries.single { it.value == 2 }.key)
        val før = aggregat(treff)

        assertThat(slettArbeidsgiver(treff, arbeidsgiver).statusCode()).isEqualTo(409)

        assertThat(aggregat(treff)).isEqualTo(før)
        assertThat(lagredeRom(treff)).doesNotContainKey(sen.somString)
    }

    @Test
    fun `eldre beregnede plasseringer bevares når arbeidsgiver legges til eller fjernes`() {
        val treff = workOpTreff(antallArbeidsgivere = 3)
        val første = jobbsøker(treff, "00000000022")
        oppmøte(treff, første, møtt = true)
        møteoppsett(treff)
        flyttTilRom(treff, første, 3)
        val sen = jobbsøker(treff, "00000000036")
        oppmøte(treff, sen, møtt = true)
        fjernLagretRom(sen)
        val tomArbeidsgiver = ArbeidsgiverTreffId(lagretRotasjon(treff).entries.single { it.value == 2 }.key)

        assertThat(slettArbeidsgiver(treff, tomArbeidsgiver).statusCode()).isEqualTo(204)
        assertThat(lagredeRom(treff)).containsEntry(sen.somString, 1).containsEntry(første.somString, 2)
        fjernLagretRom(sen)
        val ny = opprettArbeidsgiverViaApi(treff, "000000001")
        assertThat(lagredeRom(treff)).containsEntry(sen.somString, 1).containsEntry(første.somString, 2)
        assertThat(lagretRotasjon(treff)[ny.somString]).isEqualTo(3)
        assertThat(aggregat(treff)["rom"].last()["jobbsøkere"]).isEmpty()
    }

    @Test
    fun `GET beregner eldre møteplan uten å skrive til databasen`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        fjernLagretRom(person)
        val ny = arbeidsgiver(treff, "000000001")
        val rotasjonFør = lagretRotasjon(treff)

        db.dataSource.connection.use { connection ->
            connection.isReadOnly = true
            connection.autoCommit = false
            val kontekst = ctx.treffkontekstRepository.krevKontekst(connection, treff)
            val dto = ctx.treffgjennomføringReader.les(connection, kontekst)
            assertThat(dto.arbeidsgiverRekkefølge.map { it.arbeidsgiverTreffId }).contains(ny.somString)
            connection.commit()
        }

        assertThat(hent(treff, eier).statusCode()).isEqualTo(200)
        assertThat(lagretRotasjon(treff)).isEqualTo(rotasjonFør)
        assertThat(lagredeRom(treff)).isEmpty()
    }

    @Test
    fun `siste arbeidsgiver kan ikke fjernes, heller ikke fra tom møteplan`() {
        val treff = workOpTreff(antallArbeidsgivere = 0)
        val ag = opprettArbeidsgiverViaApi(treff, "000000001", true)
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        oppmøte(treff, person, møtt = false)
        val før = aggregat(treff)

        val respons = slettArbeidsgiver(treff, ag)

        assertThat(respons.statusCode()).isEqualTo(409)
        assertThat(mapper.readTree(respons.body())["feil"].asString())
            .isEqualTo("Treffet må alltid ha en arbeidsgiver som deltar. Legg til en ny arbeidsgiver først.")
        assertThat(lagretRotasjon(treff)).containsExactlyEntriesOf(mapOf(ag.somString to 1))
        assertThat(aggregat(treff)).isEqualTo(før)
    }

    @Test
    fun `arbeidsgiver kan fjernes fra tom møteplan og reaktiveres med rom igjen`() {
        val treff = workOpTreff(antallArbeidsgivere = 1)
        val ag = opprettArbeidsgiverViaApi(treff, "000000001", true)
        val person = jobbsøker(treff)
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        oppmøte(treff, person, møtt = false)

        assertThat(slettArbeidsgiver(treff, ag).statusCode()).isEqualTo(204)
        assertThat(lagretRotasjon(treff)).doesNotContainKey(ag.somString)
        val reaktivert = opprettArbeidsgiverViaApi(treff, "000000001", true)
        assertThat(reaktivert).isEqualTo(ag)
        assertThat(lagretRotasjon(treff)).containsEntry(ag.somString, 2)
        assertThat(aggregat(treff)["rom"].last()["jobbsøkere"]).isEmpty()
    }

    @Test
    fun `sletting av arbeidsgiver fra et annet treff avvises`() {
        val treff = workOpTreff()
        val annet = workOpTreff()
        val ag = aktivArbeidsgiver(annet)
        assertThat(slettArbeidsgiver(treff, ag).statusCode()).isEqualTo(404)
        assertThat(ctx.arbeidsgiverService.hentArbeidsgivere(annet)).hasSize(1)
    }

    @Test
    fun `eldre romplasseringer uten møteoppsett bevares ved tillegg og sletting`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff, "00000000000")
        oppmøte(treff, person, møtt = true)
        møteoppsett(treff)
        flyttTilRom(treff, person, 2)
        val tomArbeidsgiver = ArbeidsgiverTreffId(lagretRotasjon(treff).entries.single { it.value == 1 }.key)
        db.dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                DELETE FROM moteoppsett WHERE treffgjennomforing_id IN (
                    SELECT t.treffgjennomforing_id FROM treffgjennomforing t
                    JOIN rekrutteringstreff rt ON rt.rekrutteringstreff_id = t.rekrutteringstreff_id
                    WHERE rt.id = ?
                )
                """.trimIndent()
            ).use { stmt ->
                stmt.setObject(1, treff.somUuid)
                assertThat(stmt.executeUpdate()).isEqualTo(1)
            }
        }

        val ny = opprettArbeidsgiverViaApi(treff, "000000001")
        assertThat(lagredeRom(treff)).containsExactlyEntriesOf(mapOf(person.somString to 2))
        assertThat(lagretRotasjon(treff)[ny.somString]).isEqualTo(3)
        assertThat(slettArbeidsgiver(treff, tomArbeidsgiver).statusCode()).isEqualTo(204)
        assertThat(lagredeRom(treff)).containsExactlyEntriesOf(mapOf(person.somString to 1))
        assertThat(lagretRotasjon(treff)[ny.somString]).isEqualTo(2)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `registreringer blokkerer sletting på vanlig treff uten møteplan`(medVurdering: Boolean) {
        val treff = vanligTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff, "00000000000")
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        val registrert = if (medVurdering) {
            vurderingFor(treff, person, ag, ""","vurderingsstatus":"AKTUELL"""")
        } else {
            interesse(treff, person, ag, true)
        }
        assertThat(registrert.statusCode()).isEqualTo(200)
        assertThat(aggregat(treff)["rom"]).isEmpty()

        val respons = slettArbeidsgiver(treff, ag)

        assertThat(respons.statusCode()).isEqualTo(409)
        val forventetHint = if (medVurdering) "Nullstill registrerte vurderinger først." else "Fjern registrerte interesser først."
        assertThat(mapper.readTree(respons.body())["hint"].asString()).isEqualTo(forventetHint)
        assertThat(ctx.arbeidsgiverService.hentArbeidsgivere(treff)).hasSize(2)
    }

    @ParameterizedTest
    @CsvSource("true,false", "false,false", "true,true", "false,true")
    fun `intervjufordeling telles separat og blokkerer både arbeidsgiversletting og fjerning av oppmøte`(
        inkludert: Boolean,
        medInteresse: Boolean,
    ) {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff, "00000000000")
        // Personen får rom 1 ved innsjekk. Arbeidsgiveren med tomt startrom gir bare hintet for registreringene.
        val ag = aktiveArbeidsgivere(treff).last()
        oppmøte(treff, person, møtt = true)
        val inkluderte = if (inkludert) listOf(person) else emptyList()
        val ekskluderte = if (inkludert) emptyList() else listOf(person)
        if (medInteresse) {
            assertThat(interesse(treff, person, ag, true).statusCode()).isEqualTo(200)
            assertThat(intervjufordeling(treff, ag, inkluderte, ekskluderte).statusCode()).isEqualTo(200)
        } else {
            // APIet krever interesse, men eldre data kan ha fordeling uten interesse.
            lagreIntervjufordelingDirekte(treff, ArbeidsgiverIntervjufordeling(ag, inkluderte, ekskluderte))
        }
        val før = aggregat(treff)
        val forventetHint = if (medInteresse) {
            "Fjern registrerte interesser og fjern registrerte intervjufordelinger først."
        } else {
            "Fjern registrerte intervjufordelinger først."
        }

        val sletting = slettArbeidsgiver(treff, ag)
        assertThat(sletting.statusCode()).isEqualTo(409)
        val arbeidsgiverFeil = mapper.readTree(sletting.body())
        assertThat(arbeidsgiverFeil["hint"].asString()).isEqualTo(forventetHint)
        assertThat(listOf("personerIRom", "interesser", "intervjufordelinger", "vurderinger").map { arbeidsgiverFeil[it].asInt() })
            .containsExactly(0, if (medInteresse) 1 else 0, 1, 0)

        val oppmøteSvar = oppmøte(treff, person, møtt = false)
        assertThat(oppmøteSvar.statusCode()).isEqualTo(409)
        assertThat(mapper.readTree(oppmøteSvar.body())["hint"].asString()).isEqualTo(forventetHint)
        // Tallene gjelder bare 409-svaret for sletting av arbeidsgiver.
        assertThat(mapper.readTree(oppmøteSvar.body()).has("interesser")).isFalse()
        assertThat(aggregat(treff)).isEqualTo(før)

        // Når interessen fjernes, forsvinner personen også fra fordelingen.
        if (medInteresse) assertThat(interesse(treff, person, ag, false).statusCode()).isEqualTo(200)
        else assertThat(intervjufordeling(treff, ag).statusCode()).isEqualTo(200)
        assertThat(aggregat(treff)["intervjufordelinger"]).isEmpty()
        assertThat(oppmøte(treff, person, møtt = false).statusCode()).isEqualTo(200)
        assertThat(slettArbeidsgiver(treff, ag).statusCode()).isEqualTo(204)
    }

    @ParameterizedTest
    @ValueSource(strings = ["interesse", "intervjufordeling", "vurdering"])
    fun `vanlig jobbsøkersletting blokkeres av registreringer også med status LAGT_TIL`(type: String) {
        val treff = workOpTreff()
        val person = jobbsøker(treff, "00000000000")
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        when (type) {
            "interesse" -> assertThat(interesse(treff, person, ag, true).statusCode()).isEqualTo(200)
            "intervjufordeling" ->
                lagreIntervjufordelingDirekte(treff, ArbeidsgiverIntervjufordeling(ag, listOf(person), emptyList()))
            else -> assertThat(vurderingFor(treff, person, ag, ""","vurderingsstatus":"AKTUELL"""").statusCode())
                .isEqualTo(200)
        }
        db.dataSource.connection.use { ctx.jobbsøkerRepository.endreStatus(it, person, JobbsøkerStatus.LAGT_TIL) }
        val før = aggregat(treff)
        val hendelserFør = antallJobbsøkerhendelser(treff)

        assertThat(slettJobbsøker(treff, person).statusCode()).isEqualTo(422)
        assertThat(aggregat(treff)).isEqualTo(før)
        assertThat(antallJobbsøkerhendelser(treff)).isEqualTo(hendelserFør)
        assertThat(ctx.jobbsøkerService.hentJobbsøkere(treff).single().status).isEqualTo(JobbsøkerStatus.LAGT_TIL)
    }

    @Test
    fun `lovlig jobbsøkersletting rydder egen gammel romplassering uten å flytte andre`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val første = jobbsøker(treff, "00000000000")
        val andre = jobbsøker(treff, "00000000001")
        oppmøte(treff, første, møtt = true)
        oppmøte(treff, andre, møtt = true)
        møteoppsett(treff)
        val romFør = lagredeRom(treff)
        assertThat(oppmøte(treff, første, møtt = false).statusCode()).isEqualTo(200)

        assertThat(slettJobbsøker(treff, første).statusCode()).isEqualTo(200)
        assertThat(lagredeRom(treff)).isEqualTo(romFør - første.somString)
        assertThat(slettJobbsøker(treff, første).statusCode()).isEqualTo(404)
        assertThat(ctx.jobbsøkerService.hentJobbsøkerHendelser(treff).count { it.hendelsestype == JobbsøkerHendelsestype.SLETTET })
            .isEqualTo(1)
    }

    @Test
    fun `jobbsøkersletting avviser feil treff selv om samme person finnes på begge treff`() {
        val førsteTreff = workOpTreff()
        val andreTreff = workOpTreff()
        val første = jobbsøker(førsteTreff, "00000000000")
        jobbsøker(andreTreff, "00000000000")

        assertThat(slettJobbsøker(andreTreff, første).statusCode()).isEqualTo(404)
        assertThat(ctx.jobbsøkerService.hentJobbsøkere(førsteTreff)).hasSize(1)
        assertThat(ctx.jobbsøkerService.hentJobbsøkere(andreTreff)).hasSize(1)
    }

    @Test
    fun `ukjent treff avvises for alle skriveoperasjoner i gjennomføringen`() {
        val ukjent = TreffId(UUID.randomUUID())
        val person = UUID.randomUUID().toString()
        val ag = UUID.randomUUID().toString()
        val kall = listOf(
            "/treffgjennomforing/oppmote" to """{"personTreffId":"$person","møtt":true}""",
            "/treffgjennomforing/romfordeling/$person" to """{"romnummer":1}""",
            "/treffgjennomforing/romnavn" to """{"romnavn":[{"romnummer":1,"navn":"Fjorden"}]}""",
            "/treffgjennomforing/interesse" to """{"personTreffId":"$person","arbeidsgiverTreffId":"$ag","interessert":true}""",
            "/treffgjennomforing/intervjufordeling" to """{"arbeidsgiverTreffId":"$ag","inkludertePersonTreffIder":["$person"]}""",
            "/oppfolging/vurderinger" to """{"personTreffId":"$person","arbeidsgiverTreffId":"$ag","vurderingsstatus":"AKTUELL"}""",
        )

        kall.forEach { (sti, body) ->
            val respons = send(
                HttpRequest.newBuilder().PUT(HttpRequest.BodyPublishers.ofString(body)),
                "/api/rekrutteringstreff/${ukjent.somString}$sti",
                eier,
                listOf(arbeidsgiverrettet, utvikler),
            )
            assertThat(respons.statusCode()).withFailMessage("$sti ga ${respons.statusCode()}").isEqualTo(404)
        }
        assertThat(antallTreffgjennomføringsrader()).isZero()
    }

    @Test
    fun `person og arbeidsgiver fra et annet treff avvises uten endring i noen av treffene`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val person = jobbsøker(treff, "00000000022")
        val ag = aktivArbeidsgiver(treff)
        val annet = workOpTreff(antallArbeidsgivere = 2)
        val annenPerson = jobbsøker(annet, "00000000036")
        val annenAg = aktivArbeidsgiver(annet)
        listOf(treff to person, annet to annenPerson).forEach { (t, p) -> oppmøte(t, p, møtt = true) }
        listOf(treff, annet).forEach { møteoppsett(it) }
        val førTreff = aggregat(treff)
        val førAnnet = aggregat(annet)
        val hendelserFør = antallJobbsøkerhendelser(treff) to antallJobbsøkerhendelser(annet)

        val svar = listOf(
            oppmøte(treff, annenPerson, møtt = false),
            flyttTilRom(treff, annenPerson, 2),
            interesse(treff, annenPerson, ag, interessert = true),
            interesse(treff, person, annenAg, interessert = true),
            intervjufordeling(treff, annenAg),
            intervjufordeling(treff, ag, inkluderte = listOf(annenPerson)),
            vurderingFor(treff, annenPerson, ag, ""","vurderingsstatus":"AKTUELL""""),
            vurderingFor(treff, person, annenAg, ""","vurderingsstatus":"AKTUELL""""),
        )

        assertThat(svar.map { it.statusCode() }).containsOnly(400)
        assertThat(aggregat(treff)).isEqualTo(førTreff)
        assertThat(aggregat(annet)).isEqualTo(førAnnet)
        assertThat(antallJobbsøkerhendelser(treff) to antallJobbsøkerhendelser(annet)).isEqualTo(hendelserFør)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            ""","vurderingsnotat":["AG_GODT_INNTRYKK","FINNES_IKKE"]""",
            ""","avtaltIntervju":true,"avtaltIntervjuDato":"2026-02-30"""",
            ""","avtaltIntervju":true,"avtaltIntervjuDato":"01.09.2026"""",
            ""","avtaltIntervju":false,"avtaltIntervjuDato":"2026-09-01"""",
        ]
    )
    fun `ugyldig vurdering avvises uten delvis lagring`(ugyldigeFelter: String) {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        val hendelserFør = antallJobbsøkerhendelser(treff)

        val felter = ""","vurderingsstatus":"AKTUELL","jobbtilbud":true$ugyldigeFelter"""
        assertThat(vurderingFor(treff, person, ag, felter).statusCode()).isEqualTo(400)

        assertThat(aggregat(treff)["vurderinger"]).isEmpty()
        assertThat(antallJobbsøkerhendelser(treff)).isEqualTo(hendelserFør)
    }

    @Test
    fun `identisk vurdering sendt på nytt gir ingen nye hendelser`() {
        val treff = workOpTreff()
        val person = jobbsøker(treff)
        val ag = aktivArbeidsgiver(treff)
        oppmøte(treff, person, møtt = true)
        val felter = """
            ,"vurderingsstatus":"AKTUELL","vurderingsnotat":["AG_GODT_INNTRYKK"],
            "avtaltIntervju":true,"avtaltIntervjuDato":"2026-09-01","jobbtilbud":true
        """.trimIndent()
        assertThat(vurderingFor(treff, person, ag, felter).statusCode()).isEqualTo(200)
        val hendelserFør = antallJobbsøkerhendelser(treff)

        assertThat(vurderingFor(treff, person, ag, felter).statusCode()).isEqualTo(200)

        assertThat(aggregat(treff)["vurderinger"]).hasSize(1)
        assertThat(antallJobbsøkerhendelser(treff)).isEqualTo(hendelserFør)
    }

    @Test
    fun `slettet jobbsøker kan ikke endres eller slettes på nytt via gamle id-er`() {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val ag = aktivArbeidsgiver(treff)
        val fremmøtt = jobbsøker(treff, "00000000022")
        val slettet = jobbsøker(treff, "00000000036")
        oppmøte(treff, fremmøtt, møtt = true)
        møteoppsett(treff)
        interesse(treff, fremmøtt, ag, interessert = true)
        assertThat(slettJobbsøker(treff, slettet).statusCode()).isEqualTo(200)
        val før = aggregat(treff)
        val hendelserFør = db.hentJobbsøkerHendelser(treff).size

        val svar = mapOf(
            "oppmøte" to oppmøte(treff, slettet, møtt = true),
            "rom" to flyttTilRom(treff, slettet, 2),
            "interesse" to interesse(treff, slettet, ag, interessert = true),
            "intervjufordeling" to intervjufordeling(treff, ag, inkluderte = listOf(fremmøtt, slettet)),
            "vurdering" to vurderingFor(treff, slettet, ag, ""","vurderingsstatus":"AKTUELL""""),
            "ny sletting" to slettJobbsøker(treff, slettet),
        ).mapValues { it.value.statusCode() }

        assertThat(svar.filterValues { it in 200..299 }).isEmpty()
        assertThat(aggregat(treff)).isEqualTo(før)
        assertThat(db.hentJobbsøkerHendelser(treff).size).isEqualTo(hendelserFør)
        assertThat(ctx.jobbsøkerService.hentJobbsøkere(treff).map { it.personTreffId }).containsExactly(fremmøtt)
    }

    // --- hjelpere -------------------------------------------------------------

    private fun slettJobbsøker(treff: TreffId, person: PersonTreffId): HttpResponse<String> = send(
        HttpRequest.newBuilder().DELETE(),
        "/api/rekrutteringstreff/${treff.somString}/jobbsoker/${person.somString}/slett",
        eier,
        listOf(arbeidsgiverrettet),
    )

    private fun lagreIntervjufordelingDirekte(treff: TreffId, fordeling: ArbeidsgiverIntervjufordeling) =
        db.dataSource.connection.use { connection ->
            ctx.matchingRepository.erstattIntervjufordelinger(
                connection, listOf(fordeling), ctx.treffkontekstRepository.krevKontekst(connection, treff),
            )
        }

    private fun intervjufordeling(
        treff: TreffId,
        arbeidsgiver: ArbeidsgiverTreffId,
        inkluderte: List<PersonTreffId> = emptyList(),
        ekskluderte: List<PersonTreffId> = emptyList(),
    ): HttpResponse<String> = put(
        treff,
        "/treffgjennomforing/intervjufordeling",
        mapper.writeValueAsString(
            ArbeidsgiverIntervjufordelingDto(
                arbeidsgiver.somString, inkluderte.map { it.somString }, ekskluderte.map { it.somString },
            )
        ),
    )

    private fun opprettArbeidsgiverViaApi(
        treff: TreffId,
        orgnr: String,
        medBehov: Boolean = false,
    ): ArbeidsgiverTreffId {
        val behov = if (medBehov) """,
            "behov": {
                "samledeKvalifikasjoner": [{"label":"Testyrke","kategori":"YRKESTITTEL","konseptId":1}],
                "arbeidssprak":["Norsk"],"antall":1,"ansettelsesformer":["Fast"],"personligeEgenskaper":[]
            }
        """ else ""
        val sti = if (medBehov) "/arbeidsgiver-med-behov" else "/arbeidsgiver"
        val respons = post(treff, sti, """{"organisasjonsnummer":"$orgnr","navn":"Fiktiv testbedrift","næringskoder":[]$behov}""")
        assertThat(respons.statusCode()).withFailMessage(respons.body()).isEqualTo(201)
        return ctx.arbeidsgiverService.hentArbeidsgiver(treff, Orgnr(orgnr))!!.arbeidsgiverTreffId
    }

    private fun lagredeRom(treff: TreffId): Map<String, Int> = db.dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
            SELECT j.id::text, r.romnummer FROM jobbsoker_romtildeling r
            JOIN jobbsoker j ON j.jobbsoker_id = r.jobbsoker_id
            JOIN rekrutteringstreff t ON t.rekrutteringstreff_id = r.rekrutteringstreff_id
            WHERE t.id = ?
            """.trimIndent()
        ).use { stmt ->
            stmt.setObject(1, treff.somUuid)
            stmt.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getInt(2)) } }
        }
    }

    private fun lagretRotasjon(treff: TreffId): Map<String, Int> = db.dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
            SELECT a.id::text, r.forste_romnummer FROM arbeidsgiver_rotasjon r
            JOIN arbeidsgiver a ON a.arbeidsgiver_id = r.arbeidsgiver_id
            JOIN rekrutteringstreff t ON t.rekrutteringstreff_id = a.rekrutteringstreff_id
            WHERE t.id = ?
            """.trimIndent()
        ).use { stmt ->
            stmt.setObject(1, treff.somUuid)
            stmt.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getInt(2)) } }
        }
    }

    private fun settStartrom(arbeidsgiver: ArbeidsgiverTreffId, romnummer: Int) = db.dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
            UPDATE arbeidsgiver_rotasjon SET forste_romnummer = ?
            WHERE arbeidsgiver_id = (SELECT arbeidsgiver_id FROM arbeidsgiver WHERE id = ?)
            """.trimIndent()
        ).use { stmt ->
            stmt.setInt(1, romnummer)
            stmt.setObject(2, arbeidsgiver.somUuid)
            assertThat(stmt.executeUpdate()).isEqualTo(1)
        }
    }

    private fun visteStartrom(treff: TreffId): Map<String, Int> =
        aggregat(treff)["arbeidsgiverRekkefølge"].associate { it["arbeidsgiverTreffId"].asString() to it["førsteRomnummer"].asInt() }

    private fun fjernLagretRom(person: PersonTreffId) = db.dataSource.connection.use { connection ->
        connection.prepareStatement(
            "DELETE FROM jobbsoker_romtildeling WHERE jobbsoker_id = (SELECT jobbsoker_id FROM jobbsoker WHERE id = ?)"
        ).use { stmt ->
            stmt.setObject(1, person.somUuid)
            stmt.executeUpdate()
        }
    }

    private fun aktivArbeidsgiver(treffId: TreffId): ArbeidsgiverTreffId = aktiveArbeidsgivere(treffId).first()

    /** I samme rekkefølge som treffgjennomføringen bruker, etter intern id. */
    private fun aktiveArbeidsgivere(treffId: TreffId): List<ArbeidsgiverTreffId> = db.dataSource.connection.use { conn ->
        val sql = """
            SELECT a.id::text
            FROM arbeidsgiver a
            JOIN rekrutteringstreff rt ON rt.rekrutteringstreff_id = a.rekrutteringstreff_id
            WHERE rt.id = ? AND a.status = 'AKTIV'
            ORDER BY a.arbeidsgiver_id
        """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.setObject(1, treffId.somUuid)
            stmt.executeQuery().use { rs ->
                buildList { while (rs.next()) add(ArbeidsgiverTreffId(rs.getString(1))) }
            }
        }
    }

    private data class Scenario(
        val treff: TreffId,
        val p1: PersonTreffId,
        val p2: PersonTreffId,
        val ag1: ArbeidsgiverTreffId,
        val ag2: ArbeidsgiverTreffId,
    )

    /**
     * Data i alle tabellene: to fremmøtte i hvert sitt rom, begge interessert i første arbeidsgiver,
     * fordelt over og under sperrelinjen, og en fullstendig vurdering av den første.
     */
    private fun fulltScenario(): Scenario {
        val treff = workOpTreff(antallArbeidsgivere = 2)
        val (ag1, ag2) = aktiveArbeidsgivere(treff)
        val p1 = jobbsøker(treff, "00000000022")
        val p2 = jobbsøker(treff, "00000000036")
        listOf(p1, p2).forEach { assertThat(oppmøte(treff, it, møtt = true).statusCode()).isEqualTo(200) }
        assertThat(møteoppsett(treff).statusCode()).isEqualTo(200)
        listOf(p1, p2).forEach { assertThat(interesse(treff, it, ag1, interessert = true).statusCode()).isEqualTo(200) }
        assertThat(intervjufordeling(treff, ag1, inkluderte = listOf(p1), ekskluderte = listOf(p2)).statusCode())
            .isEqualTo(200)
        val fullVurdering = """
            ,"vurderingsstatus":"AKTUELL","vurderingsnotat":["AG_GODT_INNTRYKK","JS_POSITIV"],
            "avtaltIntervju":true,"avtaltIntervjuDato":"2026-09-01","jobbtilbud":true
        """.trimIndent()
        assertThat(vurderingFor(treff, p1, ag1, fullVurdering).statusCode()).isEqualTo(200)
        return Scenario(treff, p1, p2, ag1, ag2)
    }

    private fun nullstillVurdering(treffId: TreffId, person: PersonTreffId, arbeidsgiver: ArbeidsgiverTreffId) =
        vurderingFor(treffId, person, arbeidsgiver, ""","vurderingsstatus":null,"avtaltIntervju":false,"jobbtilbud":false""")

    /** Jobbsøkerhendelsene fra vurderingssteget, i den rekkefølgen de ble skrevet. */
    private fun oppfølgingshendelser(treffId: TreffId): List<String> =
        db.hentJobbsøkerHendelser(treffId).map { it.hendelsestype.name }
            .filterNot { it == "OPPRETTET" || it == "REGISTRERT_OPPMØTE" }


    private fun møteoppsett(treffId: TreffId, start: String = "09:00", varighet: Int = 15) =
        put(treffId, "/treffgjennomforing/moteoppsett", """{"starttidspunkt":"$start","varighetPerMøteMinutter":$varighet}""")

    private fun interesse(treffId: TreffId, person: PersonTreffId, arbeidsgiver: ArbeidsgiverTreffId, interessert: Boolean) =
        put(
            treffId, "/treffgjennomforing/interesse",
            """{"personTreffId":"${person.somString}","arbeidsgiverTreffId":"${arbeidsgiver.somString}","interessert":$interessert}""",
        )

    private fun vurdering(treffId: TreffId, body: String) = put(treffId, "/oppfolging/vurderinger", body)

    /** Bygger hele bodyen, slik at testene slipper å skjøte sammen JSON-fragmenter. */
    private fun vurderingFor(
        treffId: TreffId,
        person: PersonTreffId,
        arbeidsgiver: ArbeidsgiverTreffId,
        felter: String,
    ) = vurdering(
        treffId,
        """{"personTreffId":"${person.somString}","arbeidsgiverTreffId":"${arbeidsgiver.somString}"$felter}""",
    )

    /**
     * Feiler med statuskode og body framfor en NullPointerException på et felt
     * som mangler. Uten dette forteller en 403 deg bare at `get(...)` ga null.
     */
    private fun aggregat(treffId: TreffId): JsonNode {
        val respons = hent(treffId, eier)
        assertThat(respons.statusCode())
            .withFailMessage("Forventet 200 fra treffgjennomføringen, fikk %d. Body: %s", respons.statusCode(), respons.body())
            .isEqualTo(200)
        return mapper.readTree(respons.body())
    }

    private fun antallArbeidsgiverhendelser(treffId: TreffId): Int =
        db.hentArbeidsgiverHendelser(treffId).size

    private fun antallJobbsøkerhendelser(treffId: TreffId): Int =
        db.hentJobbsøkerHendelser(treffId).size

    private fun antallTreffHendelser(treffId: TreffId, hendelsestype: String): Int =
        db.hentHendelser(treffId).count { it.hendelsestype.name == hendelsestype }

    private fun workOpTreff(antallArbeidsgivere: Int = 1): TreffId =
        treff(RekrutteringstreffKategori.WORKOP, antallArbeidsgivere)

    private fun vanligTreff(antallArbeidsgivere: Int = 1): TreffId =
        treff(RekrutteringstreffKategori.REKRUTTERINGSTREFF, antallArbeidsgivere)

    private fun treff(kategori: RekrutteringstreffKategori, antallArbeidsgivere: Int): TreffId {
        val treffId = db.opprettRekrutteringstreffIDatabase(navIdent = eier, kategori = kategori)
        ctx.eierRepository.leggTil(treffId, eier, "0315")
        repeat(antallArbeidsgivere) { arbeidsgiver(treffId, "99999999${it + 1}") }
        return treffId
    }

    private fun arbeidsgiver(treffId: TreffId, orgnr: String = "999999991"): ArbeidsgiverTreffId =
        db.leggTilArbeidsgiverMedHendelse(
            LeggTilArbeidsgiver(Orgnr(orgnr), Orgnavn("Testbedrift $orgnr"), emptyList(), null, null, null),
            treffId,
        )

    private fun jobbsøker(treffId: TreffId, fnr: String = "00000000025"): PersonTreffId =
        db.leggTilJobbsøkereMedHendelse(
            listOf(LeggTilJobbsøker(Fødselsnummer(fnr), Fornavn("Test"), Etternavn("Testesen"))),
            treffId,
        ).first()

    private fun gjeldendeSvar(treffId: TreffId, fnr: String): Boolean? =
        ctx.jobbsøkerService.hentJobbsøker(treffId, Fødselsnummer(fnr))!!.gjeldendeSvar()

    private fun søkMedStatus(treffId: TreffId, status: JobbsøkerStatus): List<String> =
        ctx.jobbsøkerService.søkJobbsøkere(treffId, JobbsøkerSøkRequest(status = listOf(status)))
            .jobbsøkere.map { it.personTreffId }

    private fun gjennomføringsstatus(treffId: TreffId, vararg status: String): List<Pair<String, String>> {
        val body = """{"status":[${status.joinToString(",") { "\"$it\"" }}]}"""
        val svar = post(treffId, "/treffgjennomforing-og-oppfolging/jobbsokere", body)
        assertThat(svar.statusCode()).isEqualTo(200)
        return mapper.readTree(svar.body())["jobbsøkere"].values().map { it["personTreffId"].asString() to it["status"].asString() }
    }

    private fun gjennomføringsjobbsøkere(treffId: TreffId): List<JsonNode> {
        val svar = post(treffId, "/treffgjennomforing-og-oppfolging/jobbsokere", "{}")
        assertThat(svar.statusCode()).isEqualTo(200)
        return mapper.readTree(svar.body())["jobbsøkere"].toList()
    }

    private fun oppmøteliste(treffId: TreffId): List<String> =
        aggregat(treffId)["oppmøte"].values().map { it.asString() }

    private fun deltakernummer(treffId: TreffId): Map<String, Int> =
        aggregat(treffId)["deltakernummer"]
            .associate { it["personTreffId"].asString() to it["deltakernummer"].asInt() }

    private fun antallTreffgjennomføringsrader(): Int = db.dataSource.connection.use { conn ->
        conn.prepareStatement("SELECT COUNT(*) FROM treffgjennomforing").executeQuery().use {
            it.next(); it.getInt(1)
        }
    }

    private fun antallHendelser(treffId: TreffId, hendelsestype: String): Int =
        db.hentJobbsøkerHendelser(treffId).count { it.hendelsestype.name == hendelsestype }

    private fun hent(
        treffId: TreffId,
        navIdent: String,
        grupper: List<UUID> = listOf(arbeidsgiverrettet),
    ): HttpResponse<String> = send(
        HttpRequest.newBuilder().GET(),
        "/api/rekrutteringstreff/${treffId.somString}/treffgjennomforing-og-oppfolging",
        navIdent,
        grupper,
    )

    private fun oppmøte(
        treffId: TreffId,
        personTreffId: PersonTreffId,
        møtt: Boolean,
    ): HttpResponse<String> = put(
        treffId, "/treffgjennomforing/oppmote",
        """{"personTreffId":"${personTreffId.somString}","møtt":$møtt}""",
    )

    private fun flyttTilRom(treffId: TreffId, personTreffId: PersonTreffId, romnummer: Int): HttpResponse<String> =
        put(treffId, "/treffgjennomforing/romfordeling/${personTreffId.somString}", """{"romnummer":$romnummer}""")

    /** Navnene gjelder rom 1, 2, 3 og så videre. */
    private fun romnavn(treffId: TreffId, vararg navn: String?): HttpResponse<String> {
        val rom = navn.mapIndexed { indeks, verdi -> mapOf("romnummer" to indeks + 1, "navn" to verdi) }
        return put(treffId, "/treffgjennomforing/romnavn", mapper.writeValueAsString(mapOf("romnavn" to rom)))
    }

    private fun visteRomnavn(aggregat: JsonNode): List<String?> =
        aggregat["rom"].values().map { rom -> rom["navn"].takeUnless { it.isNull }?.asString() }

    private fun slettArbeidsgiver(treffId: TreffId, arbeidsgiverTreffId: ArbeidsgiverTreffId): HttpResponse<String> = send(
        HttpRequest.newBuilder().DELETE(),
        "/api/rekrutteringstreff/${treffId.somString}/arbeidsgiver/${arbeidsgiverTreffId.somString}",
        eier,
        listOf(arbeidsgiverrettet),
    )

    private fun put(treffId: TreffId, sti: String, body: String): HttpResponse<String> = send(
        HttpRequest.newBuilder().PUT(HttpRequest.BodyPublishers.ofString(body)),
        "/api/rekrutteringstreff/${treffId.somString}$sti",
        eier,
        listOf(arbeidsgiverrettet),
    )

    private fun post(treffId: TreffId, sti: String, body: String = "{}"): HttpResponse<String> = send(
        HttpRequest.newBuilder().POST(HttpRequest.BodyPublishers.ofString(body)),
        "/api/rekrutteringstreff/${treffId.somString}$sti",
        eier,
        listOf(arbeidsgiverrettet),
    )

    private fun send(
        builder: HttpRequest.Builder,
        sti: String,
        navIdent: String,
        grupper: List<UUID>,
    ): HttpResponse<String> {
        val token = infra.authServer.lagToken(infra.authPort, navIdent = navIdent, groups = grupper)
        val request = builder
            .uri(URI.create("http://localhost:$appPort$sti"))
            .header("Authorization", "Bearer ${token.serialize()}")
            .header("Content-Type", "application/json")
            .build()
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    }
}
