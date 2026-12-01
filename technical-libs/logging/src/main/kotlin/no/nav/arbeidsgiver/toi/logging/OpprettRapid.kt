package no.nav.arbeidsgiver.toi.logging

private val log = noClassLogger()

/**
 * RapidApplication registrerer en shutdown hook i konstruktøren. Får podden SIGTERM under oppstart, kaster
 * Runtime.addShutdownHook IllegalStateException("Shutdown in progress"). Det er ufarlig siden podden skal avsluttes
 * uansett, så vi returnerer null i stedet for å logge en feil.
 */
fun <T> opprettRapidHvisJvmIkkeAvslutter(opprettRapid: () -> T): T? =
    try {
        opprettRapid()
    } catch (e: IllegalStateException) {
        if (e.message != "Shutdown in progress") throw e
        log.info("JVM-en avslutter allerede under oppstart, så appen startes ikke.")
        null
    }
