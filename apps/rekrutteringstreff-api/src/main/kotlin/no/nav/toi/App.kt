package no.nav.toi

import com.zaxxer.hikari.HikariDataSource
import io.javalin.Javalin
import io.javalin.config.JavalinConfig
import io.javalin.json.JavalinJackson3
import io.javalin.openapi.plugin.OpenApiPlugin
import io.javalin.openapi.plugin.swagger.SwaggerPlugin
import no.nav.arbeidsgiver.toi.logging.log
import no.nav.toi.ExceptionMapping.exceptionMapping
import no.nav.toi.rekrutteringstreff.tilgangsstyring.leggTilWorkOpPilotkontorsjekk
import org.flywaydb.core.Flyway
import java.time.Instant
import java.time.ZoneId.of
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit.MILLIS
import javax.sql.DataSource
import kotlin.system.exitProcess

class App(
    private val ctx: ApplicationContext,
    private val port: Int = 8080,
) {
    private lateinit var javalin: Javalin

    fun start() {
        startJavalin()
        startSchedulere()
        startRR()
        log.info("Hele applikasjonen er startet og klar til å motta forespørsler.")
    }

    private fun startJavalin() {
        log.info("Starting Javalin on port $port")
        kjørFlywayMigreringer(ctx.dataSource)

        javalin = Javalin.create { config ->
            config.jsonMapper(JavalinJackson3(JacksonConfig.mapper))
            configureOpenApi(config)

            config.routes.apply {
                exceptionMapping()

                registrer(ctx.healthController)
                leggTilAutensieringPåRekrutteringstreffEndepunkt(
                    authConfigs = ctx.authConfigs,
                    rolleUuidSpesifikasjon = ctx.rolleUuidSpesifikasjon,
                    modiaKlient = ctx.modiaKlient,
                )
                leggTilWorkOpPilotkontorsjekk(
                    workOpPilottilgang = ctx.workOpPilottilgang,
                    rekrutteringstreffRepository = ctx.rekrutteringstreffRepository,
                )

                registrer(ctx.sokController)
                registrer(ctx.arbeidsgiverController)
                registrer(ctx.rekrutteringstreffController)
                registrer(ctx.innleggController)
                registrer(ctx.eierController)
                registrer(ctx.jobbsøkerController)
                registrer(ctx.jobbsøkerInnloggetBorgerController)
                registrer(ctx.jobbsøkerOutboundController)
                registrer(ctx.kiController)
                registrer(ctx.formidlingController)
                registrer(ctx.statistikkController)
                registrer(ctx.treffgjennomføringController)
                registrer(ctx.oppfølgingController)
            }
        }

        javalin.start(port)
    }

    fun startRR() {
        log.info("Starting RapidsConnection")
        ctx.registerLyttere()
        Thread {
            try {
                ctx.rapidsConnection.start()
            } catch (e: Exception) {
                log.error("RapidsConnection feilet, avslutter applikasjonen", e)
                close()
                exitProcess(1)
            }
        }.start()
    }

    fun startSchedulere() {
        ctx.startSchedulere()
    }

    fun close() {
        log.info("Shutting down application")
        try {
            ctx.stopSchedulere()
            if (::javalin.isInitialized) javalin.stop()
            ctx.stoppRapidsConnectionHvisOpprettet()
        } finally {
            (ctx.dataSource as? HikariDataSource)?.close()
        }
        log.info("Application shutdown complete")
    }
}

fun main() {
    val ctx = ApplicationContext()
    val app = App(ctx)
    Runtime.getRuntime().addShutdownHook(Thread { app.close() })
    try {
        app.start()
    } catch (_: JvmAvslutterUnderOppstartException) {
        // Podden fikk SIGTERM under oppstart. Det er allerede logget på info-nivå, og shutdown hooken lukker resten.
    }
}


private fun kjørFlywayMigreringer(dataSource: DataSource) {
    Flyway.configure()
        .dataSource(dataSource)
        .load()
        .migrate()
}

private fun configureOpenApi(config: JavalinConfig) {
    val openApiPlugin = OpenApiPlugin { openApiConfig ->
        openApiConfig.withDefinitionConfiguration { _, schema ->
            schema.info { info ->
                info.title("Rekrutteringstreff API")
                info.version("1.0.0")
            }
            schema.withBearerAuth()
        }
    }
    config.registerPlugin(openApiPlugin)
    config.registerPlugin(SwaggerPlugin { swaggerConfiguration ->
        swaggerConfiguration.validatorUrl = null
    })
}

/**
 * Tidspunkt uten nanosekunder, for å unngå at to like tidspunkter blir ulike pga at database og Microsoft Windws håndterer nanos annerledes enn Mac og Linux.
 */
fun nowOslo(): ZonedDateTime = ZonedDateTime.now().atOslo()

fun ZonedDateTime.atOslo(): ZonedDateTime = this.withZoneSameInstant(of("Europe/Oslo")).truncatedTo(MILLIS)

fun Instant.atOslo(): ZonedDateTime = this.atZone(of("Europe/Oslo")).truncatedTo(MILLIS)
