package no.nav.toi

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonUnwrapped
import tools.jackson.core.exc.StreamReadException
import tools.jackson.databind.DatabindException
import io.javalin.http.Context
import io.javalin.http.ForbiddenResponse
import io.javalin.http.HttpStatus
import io.javalin.openapi.OpenApiDescription
import io.javalin.openapi.OpenApiNullable
import io.javalin.router.JavalinDefaultRoutingApi
import io.opentelemetry.api.trace.Span
import no.nav.arbeidsgiver.toi.logging.TeamLogLogger.Companion.teamlog
import no.nav.arbeidsgiver.toi.logging.log
import no.nav.toi.arbeidsgiver.ArbeidsgiverKanIkkeSlettesException
import no.nav.toi.arbeidsgiver.SisteArbeidsgiverKanIkkeSlettesException
import no.nav.toi.exception.*
import no.nav.toi.jobbsoker.oppmøte.OppmøteKanIkkeFjernesException
import no.nav.toi.treffgjennomføring.matching.InteresseKanIkkeFjernesException
import java.sql.SQLException
import java.time.LocalDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProblemDetails(
    val type: String,
    val title: String,
    val status: Int,
    val detail: String,
    val instance: String,
    val timestamp: LocalDateTime,
    val traceid: String?,
    // for bakoverkompatibilitet:
    val hint: String?,
    val feil: String?,
    val feilkode: String?
) {

    companion object {

        fun fromThrowable(
            throwable: Throwable,
            status: HttpStatus,
            ctx: Context,
            timestamp: LocalDateTime = LocalDateTime.now(),
            type: String = "about:blank",
            traceid: String = traceIdFraOpenTelemetry(),
            hint: String? = null,
            feil: String? = null,
            feilkode: String? = null,
            melding: String? = null
        ): ProblemDetails {
            return ProblemDetails(
                type = type,
                title = throwable.javaClass.simpleName, // Tas fra exceptionen eller statusen??
                status = status.code,
                detail = melding ?: status.message,
                instance = ctx.req().requestURI.toString(),
                timestamp = timestamp,
                traceid = traceid,
                hint = hint,
                feil = feil,
                feilkode = feilkode,
            )
        }

        private fun traceIdFraOpenTelemetry(): String = Span.current().spanContext.traceId
    }
}

/** Problemsvaret når en arbeidsgiver ikke kan slettes, med tallene som stopper slettingen på toppnivå. */
data class ArbeidsgiverKanIkkeSlettesProblemDetails(
    @get:JsonUnwrapped val problem: ProblemDetails,
    val personerIRom: Int,
    val interesser: Int,
    val intervjufordelinger: Int,
    val vurderinger: Int,
)

/**
 * Brukes bare i OpenAPI for 409 ved sletting av arbeidsgiver. Generatoren forstår ikke `@JsonUnwrapped`,
 * så feltene i [ArbeidsgiverKanIkkeSlettesProblemDetails] er gjentatt flatt her.
 * Tallene mangler når den siste arbeidsgiveren ikke kan slettes.
 */
data class ArbeidsgiverKanIkkeSlettesProblemDetailsDokumentasjon(
    val type: String,
    val title: String,
    val status: Int,
    val detail: String,
    val instance: String,
    val timestamp: LocalDateTime,
    val traceid: String?,
    val hint: String?,
    val feil: String?,
    @get:OpenApiNullable(false)
    @get:OpenApiDescription("Personer i arbeidsgiverens startrom som stopper slettingen. 0 før møteoppsettet er lagret.")
    val personerIRom: Int?,
    @get:OpenApiNullable(false)
    @get:OpenApiDescription("Antall registrerte interesser for arbeidsgiveren.")
    val interesser: Int?,
    @get:OpenApiNullable(false)
    @get:OpenApiDescription("Antall intervjufordelinger for arbeidsgiveren.")
    val intervjufordelinger: Int?,
    @get:OpenApiNullable(false)
    @get:OpenApiDescription("Antall vurderinger for arbeidsgiveren.")
    val vurderinger: Int?,
)

object ExceptionMapping {

    fun JavalinDefaultRoutingApi.exceptionMapping() {
        // TODO exceptions kan også skje steder hvor disse feilmeldingene ikke gir mening.
        exception(StreamReadException::class.java) { e, ctx ->
            ctx.status(400).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.BAD_REQUEST,
                    ctx = ctx,
                    feil = "Ugyldig JSON i request-body.",
                    hint = "Sett Content-Type: application/json, bruk gyldig JSON med \"-siterte feltnavn og ISO-8601 dato/tid med tidsone (f.eks. 2025-09-10T08:00:00+02:00)."
                )
            )
        }
        exception(DatabindException::class.java) { e, ctx ->
            ctx.status(400).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.BAD_REQUEST,
                    ctx = ctx,
                    feil = "Klarte ikke å lese request-body til forventet format.",
                    hint = "Body må være JSON som matcher skjemaet for endepunktet. Dato/tid må inkludere tidsone (f.eks. +02:00)."
                )
            )
        }
        // I enkelte Javalin-versjoner pakkes Jackson-feil i JsonMapperException
        try {
            @Suppress("UNCHECKED_CAST")
            val k = Class.forName("io.javalin.json.JsonMapperException") as Class<out Exception>
            exception(k) { e, ctx ->
                ctx.status(400).json(
                    ProblemDetails.fromThrowable(
                        throwable = e,
                        status = HttpStatus.BAD_REQUEST,
                        ctx = ctx,
                        feil = "Ugyldig request-body (JSON).",
                        hint = "Sett Content-Type: application/json og bruk ISO-8601 dato/tid med tidsone på alle datoer."
                    )
                )
            }
        } catch (_: ClassNotFoundException) {
            // Ignorer – typen finnes ikke i denne Javalin-versjonen
        }

        exception(SQLException::class.java) { e, ctx ->
            if (e.sqlState == "23503") {
                ctx.status(409).json(
                    ProblemDetails.fromThrowable(
                        throwable = e,
                        status = HttpStatus.CONFLICT,
                        ctx = ctx,
                        feil = "Kan ikke slette rekrutteringstreff fordi avhengige rader finnes. Slett barn først."
                    )
                )
            } else {
                teamlog(log).error("SQL-feil", e)
                ctx.status(500).json(
                    ProblemDetails.fromThrowable(
                        throwable = e,
                        status = HttpStatus.INTERNAL_SERVER_ERROR,
                        ctx = ctx,
                        feil = "En databasefeil oppstod på serveren."
                    )
                )
            }
        }
        exception(UlovligSlettingException::class.java) { e, ctx ->
            ctx.status(409).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.CONFLICT,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(OppmøteKanIkkeFjernesException::class.java) { e, ctx ->
            ctx.status(409).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.CONFLICT,
                    ctx = ctx,
                    feil = "Jobbsøkeren har registreringer og oppmøtet kan derfor ikke fjernes.",
                    hint = e.registreringer.lagHint(),
                )
            )
        }

        exception(ArbeidsgiverKanIkkeSlettesException::class.java) { e, ctx ->
            val registreringer = e.registreringer
            ctx.status(409).json(
                ArbeidsgiverKanIkkeSlettesProblemDetails(
                    problem = ProblemDetails.fromThrowable(
                        throwable = e,
                        status = HttpStatus.CONFLICT,
                        ctx = ctx,
                        melding = e.message,
                        feil = e.message,
                        hint = e.lagHint(),
                    ),
                    personerIRom = registreringer.personerIRom,
                    interesser = registreringer.treffregistreringer.interesser,
                    intervjufordelinger = registreringer.treffregistreringer.intervjufordelinger,
                    vurderinger = registreringer.treffregistreringer.vurderinger,
                )
            )
        }

        exception(SisteArbeidsgiverKanIkkeSlettesException::class.java) { e, ctx ->
            ctx.status(409).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.CONFLICT,
                    ctx = ctx,
                    melding = e.message,
                    feil = e.message,
                )
            )
        }

        exception(InteresseKanIkkeFjernesException::class.java) { e, ctx ->
            ctx.status(409).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.CONFLICT,
                    ctx = ctx,
                    feil = "Jobbsøkeren har en registrert vurdering hos arbeidsgiveren, og interessen kan derfor ikke fjernes.",
                    hint = "Nullstill vurderingen av jobbsøkeren hos denne arbeidsgiveren først.",
                )
            )
        }

        exception(UlovligOppdateringException::class.java) { e, ctx ->
            ctx.status(409).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.CONFLICT,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(IllegalArgumentException::class.java) { e, ctx ->
            ctx.status(400).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.BAD_REQUEST,
                    ctx = ctx,
                    feil = e.message ?: "Ugyldig input"
                )
            )
        }

        exception(SvarfristUtløptException::class.java) { e, ctx ->
            ctx.status(400).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.BAD_REQUEST,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(RekrutteringstreffIkkeFunnetException::class.java) { e, ctx ->
            ctx.status(404).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.NOT_FOUND,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(JobbsøkerIkkeFunnetException::class.java) { e, ctx ->
            ctx.status(404).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.NOT_FOUND,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(JobbsøkerIkkeSynligException::class.java) { e, ctx ->
            ctx.status(403).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.FORBIDDEN,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(JobbsøkerSperretException::class.java) { e, ctx ->
            ctx.status(403).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.FORBIDDEN,
                    ctx = ctx,
                    feil = e.message,
                    hint = "Jobbsøkeren har adressebeskyttelse og kan ikke formidles."
                )
            )
        }

        exception(KiValideringsException::class.java) { e, ctx ->
            ctx.status(422).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.UNPROCESSABLE_CONTENT,
                    ctx = ctx,
                    feilkode = e.feilkode,
                    melding = e.melding
                )
            )
        }

        exception(KandidatsokOppslagFeiletException::class.java) { e, ctx ->
            ctx.status(502).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.BAD_GATEWAY,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(KandidatsokTilgangAvvistException::class.java) { e, ctx ->
            ctx.status(403).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.FORBIDDEN,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(ModiaOppslagFeiletException::class.java) { e, ctx ->
            ctx.status(502).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.BAD_GATEWAY,
                    ctx = ctx,
                    feil = e.message
                )
            )
        }

        exception(AktivEnhetManglerException::class.java) { e, ctx ->
            ctx.status(400).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.BAD_REQUEST,
                    ctx = ctx,
                    feil = e.message,
                    melding = e.message,
                    feilkode = "AKTIV_ENHET_MANGLER"
                )
            )
        }

        exception(ForbiddenResponse::class.java) { e, ctx ->
            ctx.status(403).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.FORBIDDEN,
                    ctx = ctx,
                    feil = e.message ?: "Ingen tilgang"
                )
            )
        }

        exception(Exception::class.java) { e, ctx ->
            log.error("Uventet feil", e)
            ctx.status(500).json(
                ProblemDetails.fromThrowable(
                    throwable = e,
                    status = HttpStatus.INTERNAL_SERVER_ERROR,
                    ctx = ctx,
                    feil = "En ukjent feil oppstod på serveren.",
                )
            )
        }
    }
}
