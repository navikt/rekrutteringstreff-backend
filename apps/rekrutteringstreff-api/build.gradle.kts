plugins {
    id("toi.rapids-and-rivers-med-ktor")
    kotlin("kapt")
    id("io.github.ben-manes.versions") version "0.67.0"
}

application {
    mainClass.set("no.nav.toi.AppKt")
}

val javalinVersion = "7.3.0"
val mockOAuth2ServerVersion = "8.1.0"
val flywayVersion = "13.14.0"
val postgresVersion = "42.7.15"
val hikariVersion = "7.1.0"
val testContainerVersion = "2.0.5"
val swaggerParserVersion = "2.1.49"
val nimbusVersion = "10.11.1"
val wiremockVersion = "3.13.2"
val jacksonVersion = "3.3.0"
// Jackson 2 kommer kun transitivt (auth0, javalin-openapi, kapt). Løftes til nyeste patch.
val jackson2Version = "2.23.0"
val resilience4jVersion = "2.4.0"
val navCommonVersion = "4.2026.12.02_07.46-685e4d5ddb15"
val openTelemetryVersion = "1.69.0" // Følg SDK-versjonen til Nais-agenten, se https://doc.nais.io/observability/reference/auto-config/
val opentelemetryLogbackMdcVersion = "2.28.1-alpha" // Følg agentversjonen til Nais
val openTelemetryAnnotationsVersion = "2.34.0" // Følg agentversjonen til Nais
val kotestVersion = "6.2.7"

dependencies {
    implementation(project(":technical-libs:logging"))
    implementation("org.flywaydb:flyway-core:$flywayVersion")
    implementation("org.flywaydb:flyway-database-postgresql:$flywayVersion")
    implementation("org.postgresql:postgresql:$postgresVersion")
    implementation("com.zaxxer:HikariCP:$hikariVersion")
    implementation(platform("tools.jackson:jackson-bom:$jacksonVersion"))
    implementation("tools.jackson.core:jackson-databind")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation(platform("com.fasterxml.jackson:jackson-bom:$jackson2Version"))
    implementation("io.javalin:javalin:$javalinVersion")

    kapt("io.javalin.community.openapi:openapi-annotation-processor:$javalinVersion")
    implementation("io.javalin.community.openapi:javalin-openapi-plugin:$javalinVersion")
    implementation("io.javalin.community.openapi:javalin-swagger-plugin:$javalinVersion")
    implementation("io.javalin.community.openapi:openapi-specification:$javalinVersion")
    implementation("com.auth0:java-jwt:4.6.2")
    implementation("com.auth0:jwks-rsa:0.24.2")
    kapt("io.swagger.parser.v3:swagger-parser:$swaggerParserVersion")
    kapt(platform("com.fasterxml.jackson:jackson-bom:$jackson2Version"))
    implementation("com.nimbusds:nimbus-jose-jwt:$nimbusVersion")
    implementation("org.ehcache:ehcache:3.12.0")
    implementation("io.github.resilience4j:resilience4j-retry:$resilience4jVersion")
    implementation("no.nav.common:audit-log:$navCommonVersion")
    implementation("io.opentelemetry:opentelemetry-api:$openTelemetryVersion")
    implementation("io.opentelemetry.instrumentation:opentelemetry-instrumentation-annotations:$openTelemetryAnnotationsVersion")
    implementation("io.opentelemetry.instrumentation:opentelemetry-logback-mdc-1.0:${opentelemetryLogbackMdcVersion}")

    testImplementation("org.testcontainers:testcontainers:$testContainerVersion")
    testImplementation("org.testcontainers:testcontainers-postgresql:$testContainerVersion")
    testImplementation("no.nav.security:mock-oauth2-server:$mockOAuth2ServerVersion")
    testImplementation("org.wiremock:wiremock-standalone:$wiremockVersion")
    testImplementation("io.mockk:mockk:1.14.13")
    testImplementation("io.kotest:kotest-assertions-json-jvm:$kotestVersion")
}

tasks.test {
    // Hver fork starter sin egen Postgres-container (se TestDatabase), så testklasser i ulike forks deler ikke database.
    maxParallelForks = 3
}