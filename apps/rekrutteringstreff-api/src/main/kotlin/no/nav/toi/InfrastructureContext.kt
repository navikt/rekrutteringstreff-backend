package no.nav.toi

import com.github.navikt.tbd_libs.rapids_and_rivers_api.RapidsConnection
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import no.nav.arbeidsgiver.toi.logging.opprettRapidHvisJvmIkkeAvslutter
import no.nav.helse.rapids_rivers.RapidApplication
import no.nav.toi.formidling.KandidatKlient
import no.nav.toi.formidling.StillingKlient
import no.nav.toi.kandidatsok.KandidatsøkKlient
import no.nav.toi.rekrutteringstreff.ki.OpenAiClient
import no.nav.toi.rekrutteringstreff.ki.client.DefaultOpenAiClient
import no.nav.toi.rekrutteringstreff.ki.client.OpenAiProperties
import no.nav.toi.rekrutteringstreff.tilgangsstyring.ModiaKlient
import java.net.http.HttpClient
import java.util.*
import javax.sql.DataSource
import kotlin.getValue

@Suppress("MemberVisibilityCanBePrivate")
open class InfrastructureContext(
    private val env: Map<String, String> = System.getenv()
) {
    private fun getenv(key: String): String =
        env[key] ?: throw IllegalStateException("Det finnes ingen miljøvariabel med navn [$key]")

    open val miljø: Miljø by lazy { Miljø.fraClusterNavn(env["NAIS_CLUSTER_NAME"]) }

    open val dataSource: DataSource by lazy {
        HikariConfig().apply {
            val base = getenv("NAIS_DATABASE_REKRUTTERINGSTREFF_API_REKRUTTERINGSTREFF_API_JDBC_URL")
            jdbcUrl = "$base&reWriteBatchedInserts=true"
            username = getenv("NAIS_DATABASE_REKRUTTERINGSTREFF_API_REKRUTTERINGSTREFF_API_USERNAME")
            password = getenv("NAIS_DATABASE_REKRUTTERINGSTREFF_API_REKRUTTERINGSTREFF_API_PASSWORD")
            driverClassName = "org.postgresql.Driver"
            maximumPoolSize = 15
            minimumIdle = 3
            isAutoCommit = true
            transactionIsolation = READ_COMMITTED
            initializationFailTimeout = 10_000
            connectionTimeout = 30_000
            idleTimeout = 600_000
            maxLifetime = 1_800_000
            leakDetectionThreshold = 60_000
            poolName = "RekrutteringstreffPool"
            validate()
        }.let(::HikariDataSource)
    }

    open val rapidsConnection: RapidsConnection by lazy {
        opprettRapidHvisJvmIkkeAvslutter { RapidApplication.create(env, builder = { withHttpPort(9000) }) }
            ?: throw JvmAvslutterUnderOppstartException()
    }

    open val authConfigs: List<AuthenticationConfiguration> by lazy {
        listOfNotNull(
            AuthenticationConfiguration(
                audience = getenv("AZURE_APP_CLIENT_ID"),
                issuer = getenv("AZURE_OPENID_CONFIG_ISSUER"),
                jwksUri = getenv("AZURE_OPENID_CONFIG_JWKS_URI")
            ),
            AuthenticationConfiguration(
                audience = getenv("TOKEN_X_CLIENT_ID"),
                issuer = getenv("TOKEN_X_ISSUER"),
                jwksUri = getenv("TOKEN_X_JWKS_URI")
            ),
            if (env["NAIS_CLUSTER_NAME"] == "dev-gcp")
                AuthenticationConfiguration(
                    audience = "dev-gcp:toi:rekrutteringstreff-api",
                    issuer = "https://fakedings.intern.dev.nav.no/fake",
                    jwksUri = "https://fakedings.intern.dev.nav.no/fake/jwks",
                ) else null
        )
    }

    open val rolleUuidSpesifikasjon: RolleUuidSpesifikasjon by lazy {
        RolleUuidSpesifikasjon(
            jobbsøkerrettet = UUID.fromString(getenv("REKRUTTERINGSBISTAND_JOBBSOKERRETTET")),
            arbeidsgiverrettet = UUID.fromString(getenv("REKRUTTERINGSBISTAND_ARBEIDSGIVERRETTET")),
            utvikler = UUID.fromString(getenv("REKRUTTERINGSBISTAND_UTVIKLER")),
            modiaGenerell = UUID.fromString(getenv("REKRUTTERINGSBISTAND_MODIA_GENERELL")),
            modiaOppfølging = UUID.fromString(getenv("REKRUTTERINGSBISTAND_MODIA_OPPFOLGING")),
        )
    }

    open val workOpPilotkontorer: List<String> by lazy {
        getenv("WORKOP_PILOTKONTORER").split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }
    open val leaderElection: LeaderElectionInterface by lazy { LeaderElection() }

    open val httpClient: HttpClient by lazy {
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build()
    }

    open val accessTokenClient: AccessTokenClient by lazy {
        AccessTokenClient(
            secret = getenv("AZURE_APP_CLIENT_SECRET"),
            clientId = getenv("AZURE_APP_CLIENT_ID"),
            azureUrl = getenv("AZURE_OPENID_CONFIG_TOKEN_ENDPOINT"),
            httpClient = httpClient
        )
    }

    open val modiaKlient: ModiaKlient by lazy {
        ModiaKlient(
            modiaContextHolderUrl = getenv("MODIACONTEXTHOLDER_URL"),
            modiaContextHolderScope = getenv("MODIACONTEXTHOLDER_SCOPE"),
            accessTokenClient = accessTokenClient,
            httpClient = httpClient,
        )
    }

    open val kandidatsøkKlient: KandidatsøkKlient by lazy {
        KandidatsøkKlient(
            kandidatsokApiUrl = getenv("KANDIDATSOK_API_URL"),
            kandidatsokScope = getenv("KANDIDATSOK_API_SCOPE"),
            accessTokenClient = accessTokenClient,
            httpClient = httpClient
        )
    }

    open val openAiProperties: OpenAiProperties by lazy {
        OpenAiProperties(
            apiUrl = getenv("OPENAI_API_URL"),
            apiKey = getenv("OPENAI_API_KEY"),
            kiVersjon = getenv("OPENAI_DEPLOYMENT")
        )
    }

    open val openAiKlient: OpenAiClient by lazy {
        DefaultOpenAiClient(httpClient, openAiProperties)
    }

    open val stillingKlient: StillingKlient by lazy {
        StillingKlient(
            stillingApiUrl = getenv("STILLING_API_URL"),
            stillingScope = getenv("STILLING_API_SCOPE"),
            accessTokenClient = accessTokenClient,
            httpClient = httpClient
        )
    }

    open val kandidatKlient: KandidatKlient by lazy {
        KandidatKlient(
            kandidatApiUrl = getenv("KANDIDAT_API_URL"),
            kandidatApiScope = getenv("KANDIDAT_API_SCOPE"),
            accessTokenClient = accessTokenClient,
            httpClient = httpClient,
        )
    }
}

/**
 * Kastes når rapiden ikke kan opprettes fordi JVM-en allerede avslutter. Fanges i main slik at oppstarten
 * avbrytes uten å logge en feil. Shutdown hooken lukker det som allerede er startet.
 */
class JvmAvslutterUnderOppstartException : RuntimeException("JVM-en avslutter allerede, så appen startes ikke")
