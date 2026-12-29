package no.nav.toi.treffgjennomføring

import io.javalin.http.Context
import io.javalin.http.bodyAsClass
import io.javalin.openapi.HttpMethod
import io.javalin.openapi.OpenApi
import io.javalin.openapi.OpenApiContent
import io.javalin.openapi.OpenApiParam
import io.javalin.openapi.OpenApiRequestBody
import io.javalin.openapi.OpenApiResponse
import io.javalin.openapi.OpenApiSecurity
import io.javalin.router.JavalinDefaultRoutingApi
import no.nav.toi.AuditLog
import no.nav.toi.ProblemDetails
import no.nav.toi.RuteRegistrerer
import no.nav.toi.jobbsoker.PersonTreffId
import no.nav.toi.jobbsoker.oppmøte.OppmøteService
import no.nav.toi.rekrutteringstreff.TreffId
import no.nav.toi.rekrutteringstreff.eier.EierService
import no.nav.toi.rekrutteringstreff.eier.krevEierEllerUtvikler
import no.nav.toi.treffgjennomføring.dto.ArbeidsgiverIntervjufordelingDto
import no.nav.toi.treffgjennomføring.dto.FlyttJobbsøkerRomRequestDto
import no.nav.toi.treffgjennomføring.dto.GjennomføringJobbsøkereRequestDto
import no.nav.toi.treffgjennomføring.dto.GjennomføringJobbsøkersideDto
import no.nav.toi.treffgjennomføring.dto.InteresseRequestDto
import no.nav.toi.treffgjennomføring.dto.MøteoppsettRequestDto
import no.nav.toi.treffgjennomføring.dto.OppmøteRequestDto
import no.nav.toi.treffgjennomføring.dto.RomnavnRequestDto
import no.nav.toi.treffgjennomføring.dto.StegRequestDto
import no.nav.toi.treffgjennomføring.dto.TreffgjennomføringDto
import no.nav.toi.treffgjennomføring.matching.MatchingService
import no.nav.toi.treffgjennomføring.møteplan.MøteplanService
import java.util.*

class TreffgjennomføringController(
    private val treffgjennomføringService: TreffgjennomføringService,
    private val møteplanService: MøteplanService,
    private val matchingService: MatchingService,
    private val oppmøteService: OppmøteService,
    private val eierService: EierService,
) : RuteRegistrerer {

    companion object {
        private const val basis = "/api/rekrutteringstreff/{id}"
        private const val lesPath = "$basis/treffgjennomforing-og-oppfolging"
        private const val skrivPath = "$basis/treffgjennomforing"

        const val OPPMØTE = "$skrivPath/oppmote"
        const val MØTEOPPSETT = "$skrivPath/moteoppsett"
        const val FLYTT_JOBBSØKER_ROM = "$skrivPath/romfordeling/{personTreffId}"
        const val FORDEL_ROM = "$skrivPath/romfordeling/fordel"
        const val ROMNAVN = "$skrivPath/romnavn"
        const val INTERESSE = "$skrivPath/interesse"
        const val INTERVJUFORDELING = "$skrivPath/intervjufordeling"
        const val FORDEL_INTERVJUER = "$INTERVJUFORDELING/fordel"
        const val STEG = "$skrivPath/steg"
        const val HENT = lesPath
        const val JOBBSØKERE = "$lesPath/jobbsokere"

        private const val PERSON_ID = "11111111-1111-1111-1111-111111111111"
        private const val ARBEIDSGIVER_ID = "22222222-2222-2222-2222-222222222222"

        const val AGGREGAT_EKSEMPEL = """{
              "rekrutteringstreffId": "33333333-3333-3333-3333-333333333333",
              "gjeldendeSteg": "VURDERING",
              "antallRom": 1,
              "starttidspunkt": "09:00",
              "varighetPerMøteMinutter": 15,
              "oppmøte": ["$PERSON_ID"],
              "deltakernummer": [{"personTreffId": "$PERSON_ID", "deltakernummer": 1}],
              "rom": [{"romnummer": 1, "navn": "Fjorden", "jobbsøkere": ["$PERSON_ID"]}],
              "arbeidsgiverRekkefølge": [{"arbeidsgiverTreffId": "$ARBEIDSGIVER_ID", "førsteRomnummer": 1}],
              "interesser": [{"personTreffId": "$PERSON_ID", "arbeidsgiverTreffId": "$ARBEIDSGIVER_ID"}],
              "intervjufordelinger": [{
                "arbeidsgiverTreffId": "$ARBEIDSGIVER_ID",
                "inkludertePersonTreffIder": ["$PERSON_ID"],
                "ekskludertePersonTreffIder": []
              }],
              "vurderinger": [{
                "personTreffId": "$PERSON_ID",
                "arbeidsgiverTreffId": "$ARBEIDSGIVER_ID",
                "vurderingsstatus": "AKTUELL",
                "vurderingsnotat": ["AG_GODT_INNTRYKK"],
                "avtaltIntervju": true,
                "avtaltIntervjuDato": "2026-09-01",
                "jobbtilbud": false
              }]
            }"""
    }

    override fun registrer(routes: JavalinDefaultRoutingApi) {
        routes.get(HENT, hentHandler())
        routes.post(JOBBSØKERE, hentJobbsøkereHandler())
        routes.put(OPPMØTE, oppmøteHandler())
        routes.put(MØTEOPPSETT, møteoppsettHandler())
        routes.put(FLYTT_JOBBSØKER_ROM, flyttJobbsøkerRomHandler())
        routes.post(FORDEL_ROM, fordelRomHandler())
        routes.put(ROMNAVN, romnavnHandler())
        routes.put(INTERESSE, interesseHandler())
        routes.put(INTERVJUFORDELING, intervjufordelingHandler())
        routes.post(FORDEL_INTERVJUER, fordelIntervjuerHandler())
        routes.put(STEG, stegHandler())
    }

    private fun Context.treffId() = TreffId(pathParam("id"))

    private fun skrivHandler(
        operasjon: (ctx: Context, treffId: TreffId, navIdent: String) -> TreffgjennomføringDto,
    ): (Context) -> Unit = { ctx ->
        val treffId = ctx.treffId()
        val navIdent = ctx.krevEierEllerUtvikler(eierService, treffId)
        ctx.status(200).json(operasjon(ctx, treffId, navIdent))
    }

    @OpenApi(
        summary = "Hent hele treffgjennomføringen og oppfølgingen for et rekrutteringstreff",
        description = "Rent lesende. Finnes ingen lagret treffgjennomføring returneres et tomt aggregat med 200.",
        operationId = "hentTreffgjennomforing",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        responses = [
            OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)]),
            OpenApiResponse(status = "403", description = "Bruker er ikke eier av treffet."),
        ],
        path = lesPath,
        methods = [HttpMethod.GET],
    )
    private fun hentHandler(): (Context) -> Unit = { ctx ->
        val treffId = ctx.treffId()
        val navIdent = ctx.krevEierEllerUtvikler(eierService, treffId)
        val dto = treffgjennomføringService.hent(treffId)
        AuditLog.loggVisningAvJobbsøkereTilhørendesRekrutteringstreff(navIdent, treffId)
        ctx.status(200).json(dto)
    }

    @OpenApi(
        summary = "Hent jobbsøkerne i treffgjennomføringen",
        description = "Gir bare id, navn, status og fødselsnummer, sortert på navn. På WorkOp tas usynlige med, " +
            "men uten fødselsnummer. Slettede og personer med adressebeskyttelse tas aldri med. " +
            "antallPerStatus teller alle som vises, uavhengig av statusfilteret.",
        operationId = "hentTreffgjennomforingJobbsokere",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(
            from = GjennomføringJobbsøkereRequestDto::class,
            example = """{"status": ["MØTT_OPP", "FÅTT_JOBB"], "side": 1, "antallPerSide": 100}""",
        )]),
        responses = [
            OpenApiResponse(status = "200", content = [OpenApiContent(
                from = GjennomføringJobbsøkersideDto::class,
                example = """{
                  "totalt": 1,
                  "side": 1,
                  "antallPerStatus": {"MØTT_OPP": 1, "SVART_JA": 2},
                  "jobbsøkere": [{"personTreffId": "$PERSON_ID", "fornavn": "Test", "etternavn": "Testesen", "status": "MØTT_OPP", "fødselsnummer": null}]
                }""",
            )]),
            OpenApiResponse(status = "400", description = "Ugyldig side eller antallPerSide."),
            OpenApiResponse(status = "403", description = "Bruker er ikke eier eller utvikler."),
        ],
        path = JOBBSØKERE,
        methods = [HttpMethod.POST],
    )
    private fun hentJobbsøkereHandler(): (Context) -> Unit = { ctx ->
        val treffId = ctx.treffId()
        val navIdent = ctx.krevEierEllerUtvikler(eierService, treffId)
        val request = ctx.bodyAsClass<GjennomføringJobbsøkereRequestDto>()
        if (request.side < 1) throw IllegalArgumentException("side må være 1 eller høyere")
        if (request.antallPerSide !in 1..100) throw IllegalArgumentException("antallPerSide må være mellom 1 og 100")
        val dto = treffgjennomføringService.hentJobbsøkere(treffId, request)
        AuditLog.loggVisningAvJobbsøkereTilhørendesRekrutteringstreff(navIdent, treffId)
        ctx.status(200).json(dto)
    }

    @OpenApi(
        summary = "Registrer eller angre oppmøte for én jobbsøker",
        description = "På WorkOp-treff med minst én arbeidsgiver starter første innsjekk romfordelingen og arbeidsgiverrotasjonen, " +
            "så jobbsøkeren får rom med en gang. Senere fremmøtte legges i rommet med færrest, uten at andre bytter rom. " +
            "Oppmøtet kan bare fjernes når jobbsøkeren ikke har interesser, intervjufordelinger eller vurderinger, ellers 409.",
        operationId = "oppdaterOppmote",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(
            from = OppmøteRequestDto::class,
            example = """{"personTreffId": "$PERSON_ID", "møtt": true}""",
        )]),
        responses = [
            OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)]),
            OpenApiResponse(
                status = "409",
                description = "Jobbsøkeren har registreringer som må ryddes før oppmøtet kan fjernes.",
                content = [OpenApiContent(
                    from = ProblemDetails::class,
                    example = """{"title": "OppmøteKanIkkeFjernesException", "status": 409, "feil": "Jobbsøkeren har registreringer og oppmøtet kan derfor ikke fjernes.", "hint": "Fjern registrerte intervjufordelinger først."}""",
                )],
            ),
        ],
        path = OPPMØTE,
        methods = [HttpMethod.PUT],
    )
    private fun oppmøteHandler() = skrivHandler { ctx, treffId, navIdent ->
        oppmøteService.oppdaterOppmøte(treffId, ctx.bodyAsClass<OppmøteRequestDto>(), navIdent)
    }

    @OpenApi(
        summary = "Sett møtetidene. Kun WorkOp",
        description = "Romfordelingen og arbeidsgiverrotasjonen opprettes ved første innsjekk. Første lagring av møteoppsettet " +
            "beholder den eksisterende fordelingen og gjør den fast, så ingen bytter rom. Finnes ingen fordeling, opprettes den her.",
        operationId = "lagreMoteoppsett",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(from = MøteoppsettRequestDto::class, example = """{"starttidspunkt": "09:00", "varighetPerMøteMinutter": 15}""")]),
        responses = [OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)])],
        path = MØTEOPPSETT,
        methods = [HttpMethod.PUT],
    )
    private fun møteoppsettHandler() = skrivHandler { ctx, treffId, navIdent ->
        møteplanService.lagreMøteoppsett(treffId, ctx.bodyAsClass<MøteoppsettRequestDto>(), navIdent)
    }

    @OpenApi(
        summary = "Flytt én jobbsøker til et rom. Kun WorkOp",
        description = "Flytter valgt jobbsøker til angitt romnummer basert på fersk servertilstand. Overskriver ikke andre endringer.",
        operationId = "flyttJobbsøkerRom",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [
            OpenApiParam(name = "id", type = UUID::class, required = true),
            OpenApiParam(name = "personTreffId", type = UUID::class, required = true),
        ],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(
            from = FlyttJobbsøkerRomRequestDto::class,
            example = """{"romnummer": 2}""",
        )]),
        responses = [
            OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)]),
            OpenApiResponse(status = "400", description = "Ugyldig person eller målrom, manglende oppmøte eller møteoppsett, eller treffet er ikke WorkOp."),
            OpenApiResponse(status = "403", description = "Bruker er ikke eier eller utvikler."),
        ],
        path = FLYTT_JOBBSØKER_ROM,
        methods = [HttpMethod.PUT],
    )
    private fun flyttJobbsøkerRomHandler() = skrivHandler { ctx, treffId, _ ->
        val personTreffId = PersonTreffId(ctx.pathParam("personTreffId"))
        val dto = ctx.bodyAsClass<FlyttJobbsøkerRomRequestDto>()
        møteplanService.flyttJobbsøkerTilRom(treffId, personTreffId, dto.romnummer)
    }

    @OpenApi(
        summary = "Fordel fremmøtte jobbsøkere på rom på nytt. Kun WorkOp",
        description = "Tom body. Fordeler alle fremmøtte jevnt på treffets rom og erstatter romfordelingen.",
        operationId = "fordelRomPåNytt",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        responses = [
            OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)]),
            OpenApiResponse(status = "400", description = "Møteoppsettet mangler, eller treffet er ikke WorkOp."),
        ],
        path = FORDEL_ROM,
        methods = [HttpMethod.POST],
    )
    private fun fordelRomHandler() = skrivHandler { _, treffId, _ ->
        møteplanService.fordelRomPåNytt(treffId)
    }

    @OpenApi(
        summary = "Gi rommene egne navn. Kun WorkOp",
        description = "Erstatter alle romnavnene samlet. Lista må ha alle treffets rom, hvert rom én gang. " +
            "Navn kan ha maks 30 tegn. Tomt navn eller null gir standardnavnet «Rom N». To rom kan ikke vises med samme navn. " +
            "Rommene finnes fra første innsjekk, og møteoppsettet trenger ikke å være lagret.",
        operationId = "lagreRomnavn",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(
            from = RomnavnRequestDto::class,
            example = """{"romnavn": [{"romnummer": 1, "navn": "Fjorden"}, {"romnummer": 2, "navn": null}]}""",
        )]),
        responses = [
            OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)]),
            OpenApiResponse(status = "400", description = "Ugyldig navn eller romliste, treffet har ingen rom, eller treffet er ikke WorkOp."),
            OpenApiResponse(status = "403", description = "Bruker er ikke eier eller utvikler."),
        ],
        path = ROMNAVN,
        methods = [HttpMethod.PUT],
    )
    private fun romnavnHandler() = skrivHandler { ctx, treffId, _ ->
        møteplanService.lagreRomnavn(treffId, ctx.bodyAsClass<RomnavnRequestDto>())
    }

    @OpenApi(
        summary = "Sett eller fjern ett interessepar",
        operationId = "settInteresse",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(from = InteresseRequestDto::class, example = """{"personTreffId": "$PERSON_ID", "arbeidsgiverTreffId": "$ARBEIDSGIVER_ID", "interessert": true}""")]),
        responses = [OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)])],
        path = INTERESSE,
        methods = [HttpMethod.PUT],
    )
    private fun interesseHandler() = skrivHandler { ctx, treffId, _ ->
        matchingService.settInteresse(treffId, ctx.bodyAsClass<InteresseRequestDto>())
    }

    @OpenApi(
        summary = "Flytt gjeldende steg framover. Brukes når arrangøren går videre til et steg som ikke skriver data",
        operationId = "settGjeldendeSteg",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(from = StegRequestDto::class, example = """{"steg": "OPPSUMMERING"}""")]),
        responses = [OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)])],
        path = STEG,
        methods = [HttpMethod.PUT],
    )
    private fun stegHandler() = skrivHandler { ctx, treffId, _ ->
        treffgjennomføringService.settGjeldendeSteg(treffId, ctx.bodyAsClass<StegRequestDto>().steg)
    }

    @OpenApi(
        summary = "Lagre intervjurekkefølgen for én arbeidsgiver. Kun WorkOp",
        operationId = "lagreIntervjufordeling",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(
            from = ArbeidsgiverIntervjufordelingDto::class,
            example = """{"arbeidsgiverTreffId": "$ARBEIDSGIVER_ID", "inkludertePersonTreffIder": ["$PERSON_ID"], "ekskludertePersonTreffIder": []}""",
        )]),
        responses = [OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)])],
        path = INTERVJUFORDELING,
        methods = [HttpMethod.PUT],
    )
    private fun intervjufordelingHandler() = skrivHandler { ctx, treffId, _ ->
        matchingService.lagreIntervjufordeling(treffId, ctx.bodyAsClass<ArbeidsgiverIntervjufordelingDto>())
    }

    @OpenApi(
        summary = "Fordel intervjuene på nytt. Kun WorkOp",
        description = "Tom body — alt som trengs er allerede lagret. Erstatter hele fordelingen i én transaksjon.",
        operationId = "fordelIntervjuer",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = "id", type = UUID::class, required = true)],
        responses = [OpenApiResponse(status = "200", content = [OpenApiContent(from = TreffgjennomføringDto::class, example = AGGREGAT_EKSEMPEL)])],
        path = FORDEL_INTERVJUER,
        methods = [HttpMethod.POST],
    )
    private fun fordelIntervjuerHandler() = skrivHandler { _, treffId, navIdent ->
        matchingService.fordelIntervjuer(treffId, navIdent)
    }
}
