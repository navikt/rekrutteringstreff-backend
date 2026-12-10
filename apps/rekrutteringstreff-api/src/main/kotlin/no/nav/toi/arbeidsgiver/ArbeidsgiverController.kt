package no.nav.toi.arbeidsgiver

import io.javalin.http.Context
import io.javalin.http.ForbiddenResponse
import io.javalin.http.NotFoundResponse
import io.javalin.http.bodyAsClass
import io.javalin.openapi.*
import io.javalin.router.JavalinDefaultRoutingApi
import no.nav.toi.AuthenticatedUser.Companion.extractNavIdent
import no.nav.toi.ArbeidsgiverKanIkkeSlettesProblemDetailsDokumentasjon
import no.nav.toi.RuteRegistrerer
import no.nav.toi.Rolle
import no.nav.toi.arbeidsgiver.dto.*
import no.nav.toi.authenticatedUser
import no.nav.toi.rekrutteringstreff.RekrutteringstreffService
import no.nav.toi.rekrutteringstreff.TreffId
import no.nav.toi.rekrutteringstreff.eier.EierService
import java.util.*

class ArbeidsgiverController(
    private val arbeidsgiverService: ArbeidsgiverService,
    private val eierService: EierService,
    private val rekrutteringstreffService: RekrutteringstreffService,
) : RuteRegistrerer {

    companion object {
        private const val endepunktRekrutteringstreff = "/api/rekrutteringstreff"
        private const val pathParamTreffId = "id"
        private const val arbeidsgiverPath = "$endepunktRekrutteringstreff/{$pathParamTreffId}/arbeidsgiver"
        private const val arbeidsgiverMedBehovPath = "$endepunktRekrutteringstreff/{$pathParamTreffId}/arbeidsgiver-med-behov"
        private const val hendelserArbeidsgiverPath = "$endepunktRekrutteringstreff/{$pathParamTreffId}/arbeidsgiver/hendelser"
        private const val pathParamArbeidsgiverId = "arbeidsgiverId"
        private const val arbeidsgiverItemPath = "$endepunktRekrutteringstreff/{$pathParamTreffId}/arbeidsgiver/{$pathParamArbeidsgiverId}"
        private const val arbeidsgiversBehovPath = "$endepunktRekrutteringstreff/{$pathParamTreffId}/arbeidsgiver/{$pathParamArbeidsgiverId}/behov"
        private const val behovMetadataPath = "/api/rekrutteringstreff/arbeidsgiver-behov-metadata"
    }

    private fun krevEierskap(ctx: Context, treff: TreffId): String {
        val navIdent = ctx.extractNavIdent()
        if (!eierService.erEierEllerUtvikler(treffId = treff, navIdent = navIdent, context = ctx)) {
            throw ForbiddenResponse("Bruker er ikke eier av rekrutteringstreff med id ${treff.somString}")
        }
        return navIdent
    }

    override fun registrer(routes: JavalinDefaultRoutingApi) {
        routes.post(arbeidsgiverPath, leggTilArbeidsgiverHandler())
        routes.post(arbeidsgiverMedBehovPath, leggTilArbeidsgiverMedBehovHandler())
        routes.get(arbeidsgiverPath, hentArbeidsgivereHandler())
        routes.get(arbeidsgiverMedBehovPath, hentArbeidsgivereMedBehovHandler())
        routes.get(hendelserArbeidsgiverPath, hentArbeidsgiverHendelserHandler())
        routes.delete(arbeidsgiverItemPath, slettArbeidsgiverHandler())
        routes.put(arbeidsgiversBehovPath, oppdaterBehovHandler())
        routes.get(behovMetadataPath, hentBehovMetadataHandler())
    }

    @OpenApi(
        summary = "Legg til ny arbeidsgiver til et rekrutteringstreff",
        operationId = "leggTilArbeidsgiver",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(
            name = pathParamTreffId,
            type = UUID::class,
            required = true,
            description = "Rekrutteringstreffets unike identifikator (UUID)"
        )],
        requestBody = OpenApiRequestBody(
            content = [OpenApiContent(
                from = LeggTilArbeidsgiverDto::class,
                example = """{"organisasjonsnummer": "123456789", "navn": "Example Company", næringskoder: [{"kode": "47.111", "beskrivelse": "Detaljhandel med bredt varesortiment uten salg av drivstoff"}]}"""
            )]
        ),
        responses = [OpenApiResponse(
            status = "201",
            description = "Arbeidsgiver opprettet"
        )],
        path = arbeidsgiverPath,
        methods = [HttpMethod.POST]
    )
    private fun leggTilArbeidsgiverHandler(): (Context) -> Unit = { ctx ->
        ctx.authenticatedUser().verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET)
        val dto: LeggTilArbeidsgiverDto = ctx.bodyAsClass()
        val treff = TreffId(ctx.pathParam(pathParamTreffId))
        val navIdent = krevEierskap(ctx, treff)
        arbeidsgiverService.leggTilArbeidsgiver(dto.somLeggTilArbeidsgiver(), treff, navIdent)
        ctx.status(201)
    }

    @OpenApi(
        summary = "Hent alle arbeidsgivere for et rekrutteringstreff",
        description = "Borgere får en tom liste for WorkOp, uavhengig av invitasjon og påmelding. Ansattes tilgang er uendret.",
        operationId = "hentArbeidsgivere",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(
            name = pathParamTreffId,
            type = UUID::class,
            required = true,
            description = "Rekrutteringstreffets unike identifikator (UUID)"
        )],
        responses = [OpenApiResponse(
            status = "200",
            content = [OpenApiContent(
                from = Array<ArbeidsgiverOutboundDto>::class,
                example = """[
                {
                    "arbeidsgiverTreffId": "any-uuid",
                    "organisasjonsnummer": "123456789",
                    "navn": "Example Company",
                    "status": "AKTIV"
                },
                {
                    "arbeidsgiverTreffId": "any-uuid",
                    "organisasjonsnummer": "987654321",
                    "navn": "Another Company",
                    "status": "SLETTET"
                }
            ]"""
            )]
        )],
        path = arbeidsgiverPath,
        methods = [HttpMethod.GET]
    )
    private fun hentArbeidsgivereHandler(): (Context) -> Unit = { ctx ->
        val bruker = ctx.authenticatedUser()
        bruker.verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET, Rolle.JOBBSØKER_RETTET, Rolle.BORGER)
        val treff = TreffId(ctx.pathParam(pathParamTreffId))
        val skjermArbeidsgivere = bruker.erBorger && bruker.skalSkjermeArbeidsgivere(
            requireNotNull(rekrutteringstreffService.hentRekrutteringstreff(treff)) {
                "Kan ikke hente arbeidsgivere; treff med id $treff finnes ikke."
            }.kategori
        )
        val arbeidsgivere = if (skjermArbeidsgivere) emptyList() else arbeidsgiverService.hentArbeidsgivere(treff)
        ctx.status(200).json(arbeidsgivere.toOutboundDto())
    }

    private fun List<Arbeidsgiver>.toOutboundDto(): List<ArbeidsgiverOutboundDto> =
        map { arbeidsgiver ->
            ArbeidsgiverOutboundDto(
                arbeidsgiverTreffId = arbeidsgiver.arbeidsgiverTreffId.somString,
                organisasjonsnummer = arbeidsgiver.orgnr.asString,
                navn = arbeidsgiver.orgnavn.asString,
                status = arbeidsgiver.status.name,
                gateadresse = arbeidsgiver.gateadresse,
                postnummer = arbeidsgiver.postnummer,
                poststed = arbeidsgiver.poststed,
            )
        }

    @OpenApi(
        summary = "Hent alle arbeidsgiverhendelser med tilhørende data for et rekrutteringstreff, sortert med nyeste først",
        operationId = "hentArbeidsgiverHendelserMedData",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(
            name = pathParamTreffId,
            type = UUID::class,
            required = true,
            description = "Rekrutteringstreffets unike identifikator (UUID)"
        )],
        responses = [OpenApiResponse(
            status = "200",
            content = [OpenApiContent(
                from = Array<ArbeidsgiverHendelseMedArbeidsgiverDataOutboundDto>::class,
                example = """[
                {
                    "id": "any-uuid",
                    "tidspunkt": "2025-04-14T10:38:41Z",
                    "hendelsestype": "OPPRETTET",
                    "opprettetAvAktørType": "ARRANGØR",
                    "aktøridentifikasjon": "testperson",
                    "orgnr": "123456789",
                    "orgnavn": "Example Company",
                }
            ]"""
            )]
        )],
        path = hendelserArbeidsgiverPath,
        methods = [HttpMethod.GET]
    )
    private fun hentArbeidsgiverHendelserHandler(): (Context) -> Unit = { ctx ->
        ctx.authenticatedUser().verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET)
        val treff = TreffId(ctx.pathParam(pathParamTreffId))
        krevEierskap(ctx, treff)
        val hendelser = arbeidsgiverService.hentArbeidsgiverHendelser(treff)
        ctx.status(200).json(hendelser.map { h ->
            ArbeidsgiverHendelseMedArbeidsgiverDataOutboundDto(
                id = h.id.toString(),
                tidspunkt = h.tidspunkt,
                hendelsestype = h.hendelsestype.toString(),
                opprettetAvAktørType = h.opprettetAvAktørType.toString(),
                aktøridentifikasjon = h.aktøridentifikasjon,
                orgnr = h.orgnr.asString,
                orgnavn = h.orgnavn.asString,
            )
        })
    }

    @OpenApi(
        summary = "Slett en arbeidsgiver",
        operationId = "slettArbeidsgiver",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [
            OpenApiParam(name = pathParamTreffId, type = UUID::class, required = true),
            OpenApiParam(name = pathParamArbeidsgiverId, type = UUID::class, required = true)
        ],
        responses = [
            OpenApiResponse(status = "204"),
            OpenApiResponse(
                status = "409",
                description = "Arbeidsgiveren kan ikke slettes. Tallene viser hva som stopper slettingen. De mangler når det er den siste arbeidsgiveren.",
                content = [OpenApiContent(
                    from = ArbeidsgiverKanIkkeSlettesProblemDetailsDokumentasjon::class,
                    example = """{"type": "about:blank", "title": "ArbeidsgiverKanIkkeSlettesException", "status": 409, "detail": "Arbeidsgiveren har registreringer i treffgjennomføringen og kan derfor ikke slettes.", "instance": "/api/rekrutteringstreff/d3b07384-d9a0-4c9b-8f1e-2b6a5c1e7f01/arbeidsgiver/7c9e6679-7425-40de-944b-e07fc1f90ae7", "timestamp": "2026-12-10T13:45:00.123", "traceid": "4bf92f3577b34da6a3ce929d0e0e4736", "hint": "Flytt personene ut av arbeidsgiverens rom først.", "feil": "Arbeidsgiveren har registreringer i treffgjennomføringen og kan derfor ikke slettes.", "personerIRom": 1, "interesser": 0, "intervjufordelinger": 0, "vurderinger": 0}""",
                )],
            )
        ],
        path = arbeidsgiverItemPath,
        methods = [HttpMethod.DELETE]
    )
    private fun slettArbeidsgiverHandler(): (Context) -> Unit = { ctx ->
        ctx.authenticatedUser().verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET)
        val id = UUID.fromString(ctx.pathParam(pathParamArbeidsgiverId))
        val treffId = TreffId(ctx.pathParam(pathParamTreffId))
        val navIdent = krevEierskap(ctx, treffId)
        if (arbeidsgiverService.markerArbeidsgiverSlettet(id, treffId, navIdent)) ctx.status(204) else throw NotFoundResponse()
    }

    @OpenApi(
        summary = "Legg til arbeidsgiver med behov atomisk",
        operationId = "leggTilArbeidsgiverMedBehov",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = pathParamTreffId, type = UUID::class, required = true)],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(
            from = LeggTilArbeidsgiverMedBehovDto::class,
            example = """{
              "organisasjonsnummer": "123456789",
              "navn": "Example Company",
              "næringskoder": [{"kode": "47.111", "beskrivelse": "Detaljhandel"}],
              "gateadresse": "Storgata 1",
              "postnummer": "0155",
              "poststed": "Oslo",
              "behov": {
                "samledeKvalifikasjoner": [{"label": "Kokk", "kategori": "YRKESTITTEL", "konseptId": 175819}],
                "arbeidssprak": ["Norsk", "Engelsk"],
                "antall": 3,
                "ansettelsesformer": ["Fast", "Vikariat"],
                "personligeEgenskaper": [{"label": "Kundebehandler", "kategori": "PERSONLIG_EGENSKAP", "konseptId": 700005}]
              }
            }"""
        )]),
        responses = [OpenApiResponse(status = "201", description = "Arbeidsgiver med behov opprettet")],
        path = arbeidsgiverMedBehovPath,
        methods = [HttpMethod.POST]
    )
    private fun leggTilArbeidsgiverMedBehovHandler(): (Context) -> Unit = { ctx ->
        ctx.authenticatedUser().verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET)
        val treff = TreffId(ctx.pathParam(pathParamTreffId))
        val navIdent = krevEierskap(ctx, treff)
        val dto: LeggTilArbeidsgiverMedBehovDto = ctx.bodyAsClass()
        arbeidsgiverService.leggTilArbeidsgiverMedBehov(
            arbeidsgiver = dto.somLeggTilArbeidsgiver(),
            behov = dto.behov.somArbeidsgiversBehov(),
            treffId = treff,
            navIdent = navIdent,
        )
        ctx.status(201)
    }

    @OpenApi(
        summary = "Hent alle arbeidsgivere med behov for et rekrutteringstreff",
        operationId = "hentArbeidsgivereMedBehov",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [OpenApiParam(name = pathParamTreffId, type = UUID::class, required = true)],
        responses = [OpenApiResponse(
            status = "200",
            content = [OpenApiContent(
                from = Array<ArbeidsgiverMedBehovDto>::class,
                example = """[
  {
    "arbeidsgiverTreffId": "any-uuid",
    "organisasjonsnummer": "123456789",
        "navn": "Example Company",
        "behov": {
          "samledeKvalifikasjoner": [{"label": "Kokk", "kategori": "YRKESTITTEL", "konseptId": 175819}],
          "arbeidssprak": ["Norsk"],
          "antall": 3,
          "ansettelsesformer": ["Fast"],
          "personligeEgenskaper": []
        }
      }
    ]"""
            )]
        )],
        path = arbeidsgiverMedBehovPath,
        methods = [HttpMethod.GET]
    )
    private fun hentArbeidsgivereMedBehovHandler(): (Context) -> Unit = { ctx ->
        ctx.authenticatedUser().verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET)
        val treff = TreffId(ctx.pathParam(pathParamTreffId))
        krevEierskap(ctx, treff)
        val resultat = arbeidsgiverService.hentArbeidsgivereMedBehov(treff)
            .map { ArbeidsgiverMedBehovDto.fra(it) }
        ctx.status(200).json(resultat)
    }

    @OpenApi(
        summary = "Upsert behov for en eksisterende arbeidsgiver i treffet",
        operationId = "oppdaterArbeidsgiversBehov",
        security = [OpenApiSecurity(name = "BearerAuth")],
        pathParams = [
            OpenApiParam(name = pathParamTreffId, type = UUID::class, required = true),
            OpenApiParam(name = pathParamArbeidsgiverId, type = UUID::class, required = true)
        ],
        requestBody = OpenApiRequestBody(content = [OpenApiContent(
            from = ArbeidsgiversBehovDto::class,
            example = """{
          "samledeKvalifikasjoner": [{"label": "Kokk", "kategori": "YRKESTITTEL", "konseptId": 175819}],
          "arbeidssprak": ["Norsk", "Engelsk"],
          "antall": 5,
          "ansettelsesformer": ["Fast"],
          "personligeEgenskaper": []
        }"""
        )]),
        responses = [OpenApiResponse(
            status = "200",
            content = [OpenApiContent(
                from = ArbeidsgiverMedBehovDto::class,
                example = """{
              "arbeidsgiverTreffId": "any-uuid",
              "organisasjonsnummer": "123456789",
              "navn": "Example Company",
              "behov": {
                "samledeKvalifikasjoner": [{"label": "Kokk", "kategori": "YRKESTITTEL", "konseptId": 175819}],
                "arbeidssprak": ["Norsk", "Engelsk"],
                "antall": 5,
                "ansettelsesformer": ["Fast"],
                "personligeEgenskaper": []
              }
            }"""
            )]
        )],
        path = arbeidsgiversBehovPath,
        methods = [HttpMethod.PUT]
    )
    private fun oppdaterBehovHandler(): (Context) -> Unit = { ctx ->
        ctx.authenticatedUser().verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET)
        val treff = TreffId(ctx.pathParam(pathParamTreffId))
        val arbeidsgiverTreffId = ArbeidsgiverTreffId(UUID.fromString(ctx.pathParam(pathParamArbeidsgiverId)))
        val navIdent = krevEierskap(ctx, treff)
        val dto: ArbeidsgiversBehovDto = ctx.bodyAsClass()
        val oppdatert = arbeidsgiverService.oppdaterBehov(
            arbeidsgiverTreffId = arbeidsgiverTreffId,
            treffId = treff,
            behov = dto.somArbeidsgiversBehov(),
            navIdent = navIdent,
        ) ?: throw NotFoundResponse("Arbeidsgiver ${arbeidsgiverTreffId.somString} finnes ikke i treff ${treff.somString}")
        ctx.status(200).json(ArbeidsgiverMedBehovDto.fra(oppdatert))
    }

    @OpenApi(
        summary = "Hent metadata for behov-feltene (lukkede lister)",
        operationId = "hentArbeidsgiversBehovMetadata",
        security = [OpenApiSecurity(name = "BearerAuth")],
        responses = [OpenApiResponse(
            status = "200",
            content = [OpenApiContent(
                from = BehovMetadataDto::class,
                example = """{
              "ansettelsesformer": ["Fast", "Vikariat", "Engasjement", "Prosjekt", "Åremål", "Sesong", "Feriejobb", "Trainee", "Lærling", "Selvstendig næringsdrivende"],
              "arbeidssprak": ["Norsk", "Engelsk", "Tysk", "Polsk", "Arabisk"]
            }"""
            )]
        )],
        path = behovMetadataPath,
        methods = [HttpMethod.GET]
    )
    private fun hentBehovMetadataHandler(): (Context) -> Unit = { ctx ->
        ctx.authenticatedUser().verifiserAutorisasjon(Rolle.ARBEIDSGIVER_RETTET, Rolle.JOBBSØKER_RETTET)
        ctx.status(200).json(
            BehovMetadataDto(
                ansettelsesformer = Ansettelsesform.entries.filter { it != Ansettelsesform.ANNET }.map { it.apiNavn },
                arbeidssprak = Arbeidssprak.verdier,
            )
        )
    }
}
