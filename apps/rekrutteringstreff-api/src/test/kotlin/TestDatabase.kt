package no.nav.toi.rekrutteringstreff

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import no.nav.toi.*
import no.nav.toi.arbeidsgiver.*
import no.nav.toi.exception.RekrutteringstreffIkkeFunnetException
import no.nav.toi.formidling.Formidling
import no.nav.toi.formidling.FormidlingRepository
import no.nav.toi.jobbsoker.*
import no.nav.toi.jobbsoker.dto.JobbsøkerHendelse
import no.nav.toi.rekrutteringstreff.dto.OppdaterRekrutteringstreffDto
import no.nav.toi.rekrutteringstreff.dto.OpprettRekrutteringstreffInternalDto
import no.nav.toi.rekrutteringstreff.eier.EierRepository
import no.nav.toi.rekrutteringstreff.eier.leggTil
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.*
import javax.sql.DataSource

class TestDatabase {

    private val rekrutteringstreffRepository by lazy { RekrutteringstreffRepository(dataSource) }
    private val eierRepository by lazy { EierRepository(dataSource) }
    private val jobbsøkerRepository by lazy { JobbsøkerRepository(dataSource, JacksonConfig.mapper) }
    private val arbeidsgiverRepository by lazy { ArbeidsgiverRepository(dataSource, JacksonConfig.mapper) }
    private val formidlingRepository by lazy { FormidlingRepository(dataSource) }

    /**
     * Legger til jobbsøkere med OPPRETTET-hendelse via repository.
     */
    fun leggTilJobbsøkereMedHendelse(
        jobbsøkere: List<LeggTilJobbsøker>,
        treffId: TreffId,
        opprettetAv: String = "testperson",
        lagtTilAvNavn: String? = null
    ): List<PersonTreffId> {
        return dataSource.executeInTransaction { connection ->
            val now = Instant.now()
            val opprettedeJobbsøkere = jobbsøkerRepository.leggTil(connection, jobbsøkere, treffId)
            val personTreffIder = opprettedeJobbsøkere.map { it.personTreffId }
            jobbsøkerRepository.leggTilOpprettetHendelser(connection, personTreffIder, opprettetAv, now, lagtTilAvNavn)
            personTreffIder
        }
    }

    /**
     * Inviterer jobbsøkere via repository - legger til INVITERT-hendelse og oppdaterer status.
     */
    fun inviterJobbsøkere(personTreffIds: List<PersonTreffId>, treffId: TreffId, inviterende: String = "testperson") {
        dataSource.connection.use { connection ->
            jobbsøkerRepository.leggTilHendelserForJobbsøkere(
                connection,
                JobbsøkerHendelsestype.INVITERT,
                personTreffIds,
                inviterende,
                AktørType.ARRANGØR
            )
            personTreffIds.forEach { personTreffId ->
                jobbsøkerRepository.endreStatus(connection, personTreffId, JobbsøkerStatus.INVITERT)
            }
        }
    }

    /**
     * Registrerer svar ja via repository - legger til hendelse og oppdaterer status.
     */
    fun svarJaTilInvitasjon(fnr: Fødselsnummer, treffId: TreffId, svarAv: String) {
        dataSource.connection.use { connection ->
            val personTreffId = jobbsøkerRepository.hentPersonTreffId(treffId, fnr)
                ?: throw IllegalArgumentException("Jobbsøker ikke funnet for fnr og treffId")
            jobbsøkerRepository.leggTilHendelserForJobbsøkere(
                connection,
                JobbsøkerHendelsestype.SVART_JA_TIL_INVITASJON,
                listOf(personTreffId),
                svarAv,
                AktørType.JOBBSØKER
            )
            jobbsøkerRepository.endreStatus(connection, personTreffId, JobbsøkerStatus.SVART_JA)
        }
    }

    /**
     * Registrerer svar nei via repository - legger til hendelse og oppdaterer status.
     */
    fun svarNeiTilInvitasjon(fnr: Fødselsnummer, treffId: TreffId, svarAv: String) {
        dataSource.connection.use { connection ->
            val personTreffId = jobbsøkerRepository.hentPersonTreffId(treffId, fnr)
                ?: throw IllegalArgumentException("Jobbsøker ikke funnet for fnr og treffId")
            jobbsøkerRepository.leggTilHendelserForJobbsøkere(
                connection,
                JobbsøkerHendelsestype.SVART_NEI_TIL_INVITASJON,
                listOf(personTreffId),
                svarAv,
                AktørType.JOBBSØKER
            )
            jobbsøkerRepository.endreStatus(connection, personTreffId, JobbsøkerStatus.SVART_NEI)
        }
    }

    /**
     * Henter jobbsøkere via repository.
     */
    fun hentJobbsøkereViaRepository(treffId: TreffId): List<Jobbsøker> {
        return jobbsøkerRepository.hentJobbsøkere(treffId)
    }

    /**
     * Legger til arbeidsgiver med OPPRETTET-hendelse via repository.
     */
    fun leggTilArbeidsgiverMedHendelse(
        input: LeggTilArbeidsgiver,
        treffId: TreffId,
        opprettetAv: String = "testperson"
    ): ArbeidsgiverTreffId {
        dataSource.connection.use { connection ->
            val arbeidsgiverTreffId = arbeidsgiverRepository.opprettArbeidsgiver(connection, input, treffId)
            arbeidsgiverRepository.leggTilNaringskoder(connection, arbeidsgiverTreffId, input.næringskoder)
            arbeidsgiverRepository.leggTilHendelse(
                connection,
                arbeidsgiverTreffId,
                ArbeidsgiverHendelsestype.OPPRETTET,
                AktørType.ARRANGØR,
                opprettetAv
            )
            return arbeidsgiverTreffId
        }
    }

    /**
     * Markerer arbeidsgiver som slettet via repository.
     */
    fun markerArbeidsgiverSlettet(arbeidsgiverId: UUID, treffId: TreffId, navIdent: String = "testperson"): Boolean {
        val arbeidsgiver = arbeidsgiverRepository.hentArbeidsgivere(treffId)
            .find { it.arbeidsgiverTreffId.somUuid == arbeidsgiverId }
            ?: return false

        dataSource.connection.use { connection ->
            val arbeidsgiverTreffId = ArbeidsgiverTreffId(arbeidsgiverId)
            arbeidsgiverRepository.markerSlettet(connection, arbeidsgiverId)
            arbeidsgiverRepository.leggTilHendelse(
                connection,
                arbeidsgiverTreffId,
                ArbeidsgiverHendelsestype.SLETTET,
                AktørType.ARRANGØR,
                navIdent
            )
        }
        return true
    }

    fun opprettRekrutteringstreffIDatabase(
        navIdent: String = "Original navident",
        tittel: String = "Original Tittel",
        kategori: RekrutteringstreffKategori = RekrutteringstreffKategori.REKRUTTERINGSTREFF,
        opprettetAvNavkontorEnhetId: String = "Original Kontor",
        opprettetAvTidspunkt: ZonedDateTime = nowOslo().minusDays(10),
        synligISøk: Boolean = true,
    ): TreffId {
        return dataSource.connection.use { connection ->
            val (id, _) = rekrutteringstreffRepository.opprett(
                connection,
                OpprettRekrutteringstreffInternalDto(
                    tittel = tittel,
                    kategori = kategori,
                    opprettetAvNavkontorEnhetId = opprettetAvNavkontorEnhetId,
                    opprettetAvPersonNavident = navIdent,
                    opprettetAvTidspunkt = opprettetAvTidspunkt,
                    synligISøk = synligISøk
                )
            )
            rekrutteringstreffRepository.leggTilHendelseForTreff(
                connection, id, RekrutteringstreffHendelsestype.OPPRETTET, navIdent
            )
            id
        }
    }

    fun opprettRekrutteringstreffMedAlleFelter(
        navIdent: String = "Z999999",
        tittel: String = "Et komplett rekrutteringstreff",
        beskrivelse: String = "En fin beskrivelse av treffet",
        fraTid: ZonedDateTime = nowOslo().plusDays(7),
        tilTid: ZonedDateTime = nowOslo().plusDays(7).plusHours(2),
        svarfrist: ZonedDateTime = nowOslo().plusDays(3),
        gateadresse: String = "Testgata 123",
        postnummer: String = "0484",
        poststed: String = "OSLO",
        kommune: String = "Oslo",
        kommunenummer: String = "0301",
        fylke: String = "Oslo",
        fylkesnummer: String = "03",
        status: RekrutteringstreffStatus = RekrutteringstreffStatus.PUBLISERT,
        kategori: RekrutteringstreffKategori = RekrutteringstreffKategori.REKRUTTERINGSTREFF,
        synligISøk: Boolean = true,
        opprettetAvNavkontorEnhetId: String = "0315",
        opprettetAvTidspunkt: ZonedDateTime = nowOslo().minusDays(10),
    ): TreffId {
        val treffId = opprettRekrutteringstreffIDatabase(
            navIdent = navIdent,
            tittel = tittel,
            kategori = kategori,
            opprettetAvNavkontorEnhetId = opprettetAvNavkontorEnhetId,
            opprettetAvTidspunkt = opprettetAvTidspunkt,
        )

        dataSource.connection.use { connection ->
            rekrutteringstreffRepository.oppdater(
                connection,
                treffId,
                OppdaterRekrutteringstreffDto(
                    tittel = tittel,
                    beskrivelse = beskrivelse,
                    fraTid = fraTid,
                    tilTid = tilTid,
                    svarfrist = svarfrist,
                    gateadresse = gateadresse,
                    postnummer = postnummer,
                    poststed = poststed,
                    kommune = kommune,
                    kommunenummer = kommunenummer,
                    fylke = fylke,
                    fylkesnummer = fylkesnummer,
                    synligISøk = synligISøk
                ),
                navIdent
            )
            rekrutteringstreffRepository.leggTilHendelseForTreff(
                connection, treffId, RekrutteringstreffHendelsestype.OPPDATERT, navIdent
            )

            // Status oppdateres via repository
            if (status != RekrutteringstreffStatus.UTKAST) {
                rekrutteringstreffRepository.endreStatus(connection, treffId, status)
            }
        }

        return treffId
    }

    fun opprettRekrutteringstreffMedEierOgKontor(
        navIdent: String = "A123456",
        tittel: String = "TestTreff",
        beskrivelse: String = "En fin beskrivelse av treffet",
        status: RekrutteringstreffStatus = RekrutteringstreffStatus.PUBLISERT,
        kategori: RekrutteringstreffKategori = RekrutteringstreffKategori.REKRUTTERINGSTREFF,
        kontorId: String = "0315",
        kommunenummer: String = "0301",
        fylkesnummer: String = "03",
        synligISøk: Boolean = true
    ): TreffId {
        val treffId = opprettRekrutteringstreffMedAlleFelter(
            navIdent = navIdent,
            tittel = tittel,
            beskrivelse = beskrivelse,
            kategori = kategori,
            status = status,
            opprettetAvNavkontorEnhetId = kontorId,
            kommunenummer = kommunenummer,
            fylkesnummer = fylkesnummer,
            synligISøk = synligISøk
        )

        eierRepository.leggTil(treffId, navIdent, kontorId)

        return treffId
    }

    data class Eierrad(
        val id: UUID,
        val navIdent: String,
        val kontorEnhetId: String?,
        val eierNavn: String?,
        val lagtTilAv: String?,
        val lagtTilTidspunkt: Instant,
    )

    fun hentEierrader(treffId: TreffId): List<Eierrad> = dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
            SELECT e.*
            FROM rekrutteringstreff_eier e
            JOIN rekrutteringstreff rt ON rt.rekrutteringstreff_id = e.rekrutteringstreff_id
            WHERE rt.id = ?
            ORDER BY e.nav_ident
            """.trimIndent()
        ).use { stmt ->
            stmt.setObject(1, treffId.somUuid)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(Eierrad(
                            id = rs.getObject("id", UUID::class.java),
                            navIdent = rs.getString("nav_ident"),
                            kontorEnhetId = rs.getString("kontor_enhetid"),
                            eierNavn = rs.getString("eier_navn"),
                            lagtTilAv = rs.getString("lagt_til_av"),
                            lagtTilTidspunkt = rs.getTimestamp("lagt_til_tidspunkt").toInstant(),
                        ))
                    }
                }
            }
        }
    }

    /**
     * Tømmer alle tabeller i public-skjemaet. Funksjonen er komplisert for å oppnå to ting:
     * 1) Bedre ytelse/høyere hastighet i teardown av ytelsestester med mye data
     * 2) Nye tabeller som opprettes i framtida skal også bli slettet, uten at vi trenger å hardkode dem inn i noen
     * liste over tabeller som skal slettes.
     *
     * Tabellista utledes fra skjemaet via pg_tables i stedet for å være hardkodet, fordi en
     * hardkodet liste drifter fra skjemaet: V14 la til åtte tabeller som aldri ble lagt inn her,
     * og fem av dem har fremmednøkkel mot jobbsoker.
     * Første test som tar dem i bruk ville fått FK-brudd (Foreign Key, fremmednøkkel).
     */
    fun slettAlt() = dataSource.connection.use { conn ->
        /**
         * En «slett alt» som utleder tabellene fra skjemaet er farligere enn en hardkodet liste hvis
         * dataSource noen gang peker et annet sted enn Testcontainers.
         */
        fun krevTestdatabase(conn: Connection) {
            val url = conn.metaData.url
            require("localhost" in url || "127.0.0.1" in url) {
                "slettAlt() nektet: forventet testdatabase, men jdbcUrl var $url"
            }
        }

        /*
         * Utenfor en transaksjon er SET LOCAL en stille no-op — Postgres gir bare en WARNING,
         * som JDBC svelger. Da ville slettingen blitt rekkefølgeavhengig igjen og feilet med
         * uforklarlige FK-brudd. Les tilbake verdien så det feiler her i stedet.
         */
        fun verifiserReplicaModusSatt(conn: Connection) {
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SHOW session_replication_role").use { rs ->
                    rs.next()
                    check(rs.getString(1) == "replica") {
                        "session_replication_role ble ikke satt. Kjører slettAlt() utenfor en transaksjon?"
                    }
                }
            }
        }

        fun hentAlleTabellnavn(conn: Connection): List<String> =
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    """
                    SELECT tablename
                    FROM pg_tables
                    WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'
                    """.trimIndent()
                ).use { rs ->
                    generateSequence { if (rs.next()) rs.getString("tablename") else null }.toList()
                }
            }

        krevTestdatabase(conn)
        val opprinneligAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            /*
             * session_replication_role='replica' slår av fremmednøkkel-triggerne for denne
             * transaksjonen. Det gir to ting:
             *   1. Slettingen blir rekkefølgeuavhengig, som er det som gjør det mulig å utlede
             *      tabellista fra skjemaet i det hele tatt.
             *   2. Postgres slipper å kjøre én RI-sjekk per rad per fremmednøkkel. jobbsoker
             *      har sju barnetabeller, så 600 000 rader ga 4,2 millioner trigger-kall.
             *
             * SET LOCAL — ikke SET — er kritisk: verdien nullstilles automatisk ved COMMIT eller
             * ROLLBACK. Med vanlig SET ville «replica» blitt liggende igjen på tilkoblingen når
             * HikariCP resirkulerer den, og neste test ville kjørt uten fremmednøkkelsjekk uten
             * at noen merket det. Krever superbruker, som Testcontainers-brukeren er.
             */
            conn.createStatement().use { it.execute("SET LOCAL session_replication_role = 'replica'") }
            verifiserReplicaModusSatt(conn)

            val tabeller = hentAlleTabellnavn(conn)

            conn.createStatement().use { stmt ->
                tabeller.forEach {
                    stmt.addBatch("""DELETE FROM "$it"""")
                }
                stmt.executeBatch()
            }
            conn.commit()
        } catch (e: Exception) {
            conn.rollback()
            throw e
        } finally {
            conn.autoCommit = opprinneligAutoCommit
        }
    }

    fun settSynlighet(personTreffId: PersonTreffId, erSynlig: Boolean) = dataSource.connection.use { conn ->
        conn.prepareStatement("UPDATE jobbsoker SET er_synlig = ? WHERE id = ?").apply {
            setBoolean(1, erSynlig)
            setObject(2, personTreffId.somUuid)
        }.executeUpdate()
    }

    fun settSperret(personTreffId: PersonTreffId, sperret: Boolean) = dataSource.connection.use { conn ->
        conn.prepareStatement("UPDATE jobbsoker SET sperret = ? WHERE id = ?").apply {
            setBoolean(1, sperret)
            setObject(2, personTreffId.somUuid)
        }.executeUpdate()
    }

    fun settJobbsøkerStatus(personTreffId: PersonTreffId, status: JobbsøkerStatus) = dataSource.connection.use { conn ->
        conn.prepareStatement("UPDATE jobbsoker SET status = ? WHERE id = ?").apply {
            setString(1, status.name)
            setObject(2, personTreffId.somUuid)
        }.executeUpdate()
    }

    fun settAktuellForTreffStatus(personTreffId: PersonTreffId, aktuellForTreffStatus: AktuellForTreffStatus) =
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE jobbsoker SET aktuell_for_treff_status = ? WHERE id = ?").apply {
                setString(1, aktuellForTreffStatus.name)
                setObject(2, personTreffId.somUuid)
            }.executeUpdate()
        }

    fun leggTilMinsideHendelse(personTreffId: PersonTreffId, hendelseData: String) {
        dataSource.connection.use { connection ->
            jobbsøkerRepository.leggTilHendelserForJobbsøkere(
                connection,
                JobbsøkerHendelsestype.MOTTATT_SVAR_FRA_MINSIDE,
                listOf(personTreffId),
                "system",
                AktørType.SYSTEM,
                hendelseData
            )
        }
    }

    fun hentJobbsøkerStatus(personTreffId: PersonTreffId): JobbsøkerStatus? = dataSource.connection.use { conn ->
        conn.prepareStatement("SELECT status FROM jobbsoker WHERE id = ?").apply {
            setObject(1, personTreffId.somUuid)
        }.executeQuery().use { rs ->
            if (rs.next()) JobbsøkerStatus.valueOf(rs.getString("status")) else null
        }
    }

    fun oppdaterRekrutteringstreff(
        id: TreffId,
        tittel: String? = null,
        beskrivelse: String? = null,
        fraTid: ZonedDateTime? = null,
        tilTid: ZonedDateTime? = null,
        gateadresse: String? = null,
        postnummer: String? = null,
        poststed: String? = null,
        synligISøk: Boolean? = null
    ) {
        // Hent gjeldende verdier
        val gjeldende = rekrutteringstreffRepository.hent(id)
            ?: throw IllegalArgumentException("Treff $id finnes ikke")

        // Bruk repository.oppdater med merge av nye og gamle verdier
        dataSource.connection.use { connection ->
            rekrutteringstreffRepository.oppdater(
                connection,
                id,
                OppdaterRekrutteringstreffDto(
                    tittel = tittel ?: gjeldende.tittel,
                    beskrivelse = beskrivelse ?: gjeldende.beskrivelse,
                    fraTid = fraTid ?: gjeldende.fraTid,
                    tilTid = tilTid ?: gjeldende.tilTid,
                    svarfrist = gjeldende.svarfrist,
                    gateadresse = gateadresse ?: gjeldende.gateadresse,
                    postnummer = postnummer ?: gjeldende.postnummer,
                    poststed = poststed ?: gjeldende.poststed,
                    kommune = gjeldende.kommune,
                    kommunenummer = gjeldende.kommunenummer,
                    fylke = gjeldende.fylke,
                    fylkesnummer = gjeldende.fylkesnummer,
                    synligISøk = synligISøk ?: gjeldende.synligISøk
                ),
                "test"
            )
            rekrutteringstreffRepository.leggTilHendelseForTreff(
                connection, id, RekrutteringstreffHendelsestype.OPPDATERT, "test"
            )
        }
    }

    fun registrerTreffEndretHendelse(
        treffId: TreffId,
        fnr: Fødselsnummer,
        endringer: Rekrutteringstreffendringer? = null,
    ) = dataSource.connection.use { conn ->
        // Hent jobbsøker_id
        val jobbsøkerId = conn.prepareStatement(
            """
            SELECT js.jobbsoker_id
            FROM jobbsoker js
            JOIN rekrutteringstreff rt ON js.rekrutteringstreff_id = rt.rekrutteringstreff_id
            WHERE rt.id = ? AND js.fodselsnummer = ?
            """
        ).apply {
            setObject(1, treffId.somUuid)
            setString(2, fnr.asString)
        }.executeQuery().let {
            if (it.next()) it.getLong(1) else error("Fant ikke jobbsøker for treff $treffId og fnr")
        }

        var hendelsestype = JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING.name
        var hendelsedata: String? = null

        if (endringer != null) {
            hendelsestype = JobbsøkerHendelsestype.TREFF_ENDRET_ETTER_PUBLISERING_NOTIFIKASJON.name
            hendelsedata = JacksonConfig.mapper.writeValueAsString(endringer)
        }

        conn.prepareStatement(
            """
        INSERT INTO jobbsoker_hendelse
          (id, jobbsoker_id, tidspunkt, hendelsestype, opprettet_av_aktortype, aktøridentifikasjon, hendelse_data)
        VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
        """
        ).apply {
            setObject(1, UUID.randomUUID())
            setLong(2, jobbsøkerId)
            setTimestamp(3, Timestamp.from(nowOslo().toInstant()))
            setString(4, hendelsestype)
            setString(5, AktørType.ARRANGØR.name)
            setString(6, "Z123456")
            setString(7, hendelsedata)
        }.executeUpdate()
    }

    fun hentAlleRekrutteringstreff(): List<Rekrutteringstreff> = rekrutteringstreffRepository.hentAlle()

    fun hentAlleRekrutteringstreffSomIkkeErSlettet(): List<Rekrutteringstreff> =
        hentAlleRekrutteringstreff().filter { it.status != RekrutteringstreffStatus.SLETTET }

    fun hentEiere(id: TreffId): List<String> =
        rekrutteringstreffRepository.hent(id)?.eiere ?: emptyList()

    fun hentAlleArbeidsgivere(): List<Arbeidsgiver> = dataSource.connection.use {
        // Bruker SQL her fordi repository.hentArbeidsgivere() filtrerer bort slettede
        val sql = """
            SELECT ag.id, ag.orgnr, ag.orgnavn, ag.status, ag.gateadresse, ag.postnummer, ag.poststed, rt.id as treff_id
              FROM arbeidsgiver ag
              JOIN rekrutteringstreff rt ON ag.rekrutteringstreff_id = rt.rekrutteringstreff_id
             ORDER BY ag.arbeidsgiver_id
        """.trimIndent()
        val rs = it.prepareStatement(sql).executeQuery()
        generateSequence {
            if (rs.next()) Arbeidsgiver(
                arbeidsgiverTreffId = ArbeidsgiverTreffId(rs.getObject("id", UUID::class.java)),
                treffId = TreffId(rs.getString("treff_id")),
                orgnr = Orgnr(rs.getString("orgnr")),
                orgnavn = Orgnavn(rs.getString("orgnavn")),
                status = ArbeidsgiverStatus.valueOf(rs.getString("status")),
                gateadresse = rs.getString("gateadresse"),
                postnummer = rs.getString("postnummer"),
                poststed = rs.getString("poststed"),
            ) else null
        }.toList()
    }

    fun hentJobbsøkerHendelser(treff: TreffId): List<JobbsøkerHendelse> =
        jobbsøkerRepository.hentJobbsøkere(treff)
            .flatMap { it.hendelser }
            .sortedBy { it.tidspunkt }

    fun hentHendelseDataFørste(hendelsestype: String): String? =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT hendelse_data::text
                  FROM arbeidsgiver_hendelse
                 WHERE hendelsestype = ?
                 ORDER BY tidspunkt
                 LIMIT 1
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, hendelsestype)
                ps.executeQuery().use { rs ->
                    if (rs.next()) rs.getString(1) else null
                }
            }
        }

    fun hentArbeidsgiverHendelser(treff: TreffId): List<ArbeidsgiverHendelse> =
        dataSource.connection.use { connection ->
            val sql = """
            SELECT ah.id,
                   ah.tidspunkt,
                   ah.hendelsestype,
                   ah.opprettet_av_aktortype,
                   ah.aktøridentifikasjon
              FROM arbeidsgiver_hendelse ah
              JOIN arbeidsgiver ag ON ah.arbeidsgiver_id = ag.arbeidsgiver_id
              JOIN rekrutteringstreff rt ON ag.rekrutteringstreff_id = rt.rekrutteringstreff_id
             WHERE rt.id = ?
             ORDER BY ah.tidspunkt
        """.trimIndent()
            connection.prepareStatement(sql).use { stmt ->
                stmt.setObject(1, treff.somUuid)
                stmt.executeQuery().use { rs ->
                    generateSequence {
                        if (rs.next()) ArbeidsgiverHendelse(
                            id = UUID.fromString(rs.getString("id")),
                            tidspunkt = rs.getTimestamp("tidspunkt").toInstant().atZone(ZoneId.of("Europe/Oslo")),
                            hendelsestype = ArbeidsgiverHendelsestype.valueOf(rs.getString("hendelsestype")),
                            opprettetAvAktørType = AktørType.valueOf(rs.getString("opprettet_av_aktortype")),
                            aktøridentifikasjon = rs.getString("aktøridentifikasjon")
                        ) else null
                    }.toList()
                }
            }
        }

    fun hentAlleJobbsøkere(): List<Jobbsøker> =
        hentAlleRekrutteringstreff().flatMap { jobbsøkerRepository.hentJobbsøkere(it.id) }

    fun hentJobbsøkereForTreff(treffId: TreffId): List<Jobbsøker> = jobbsøkerRepository.hentJobbsøkere(treffId)

    fun hentNæringskodeForArbeidsgiverPåTreff(treffId: TreffId, orgnr: Orgnr): List<Næringskode> =
        dataSource.connection.use {
            val sql = """
            SELECT nk.kode, nk.beskrivelse
              FROM naringskode nk
              JOIN arbeidsgiver ag ON ag.arbeidsgiver_id = nk.arbeidsgiver_id
              JOIN rekrutteringstreff rt ON ag.rekrutteringstreff_id = rt.rekrutteringstreff_id
             WHERE rt.id = ? AND ag.orgnr = ?
             ORDER BY nk.naringskode_id
        """.trimIndent()
            val ps = it.prepareStatement(sql).apply {
                setObject(1, treffId.somUuid)
                setString(2, orgnr.asString)
            }
            val rs = ps.executeQuery()
            generateSequence { if (rs.next()) konverterTilNæringskoder(rs) else null }.toList()
        }

    private fun konverterTilNæringskoder(rs: ResultSet) = Næringskode(
        kode = rs.getString("kode"),
        beskrivelse = rs.getString("beskrivelse")
    )

    fun leggTilArbeidsgivere(
        arbeidsgivere: List<Arbeidsgiver>,
        næringskoderPerOrgnr: Map<Orgnr, List<Næringskode>> = emptyMap()
    ) {
        arbeidsgivere.forEach { ag ->
            val næringskoder = næringskoderPerOrgnr[ag.orgnr].orEmpty()
            leggTilArbeidsgiverMedHendelse(
                LeggTilArbeidsgiver(
                    ag.orgnr,
                    ag.orgnavn,
                    næringskoder,
                    ag.gateadresse,
                    ag.postnummer,
                    ag.poststed
                ),
                ag.treffId,
                "testperson"
            )
        }
    }

    fun leggTilJobbsøkere(jobbsøkere: List<Jobbsøker>) {
        dataSource.connection.use { c ->
            jobbsøkere.forEach { js ->
                val treffDbId = c.prepareStatement("SELECT rekrutteringstreff_id FROM rekrutteringstreff WHERE id = ?")
                    .apply { setObject(1, js.treffId.somUuid) }
                    .executeQuery().let {
                        if (it.next()) it.getLong(1) else error("Treff ${js.treffId} finnes ikke")
                    }

                val jobbsøkerDbId = c.prepareStatement(
                    """
                    INSERT INTO jobbsoker
                      (id, rekrutteringstreff_id, fodselsnummer, fornavn, etternavn,
                       kontornavn, veileder_navn, veileder_navident, status,
                       alder, innsatsgruppe, kontornummer, aktuell_for_treff_status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    RETURNING jobbsoker_id
                    """.trimIndent()
                ).apply {
                    setObject(1, js.personTreffId.somUuid)
                    setLong(2, treffDbId)
                    setString(3, js.fødselsnummer.asString)
                    setString(4, js.fornavn.asString)
                    setString(5, js.etternavn.asString)
                    setString(6, js.kontor?.kontornavn)
                    setString(7, js.veilederNavn?.asString)
                    setString(8, js.veilederNavIdent?.asString)
                    setString(9, js.status.name)
                    setObject(10, js.alder)
                    setString(11, js.innsatsgruppe?.asString)
                    setString(12, js.kontor?.kontornummer)
                    setString(13, js.aktuellForTreffStatus.name)
                }.executeQuery().let {
                    if (it.next()) it.getLong(1) else error("Kunne ikke legge til jobbsøker")
                }

                c.prepareStatement(
                    """
                    INSERT INTO jobbsoker_hendelse
                      (id, jobbsoker_id, tidspunkt, hendelsestype, opprettet_av_aktortype, aktøridentifikasjon)
                    VALUES (?, ?, now(), ?, ?, ?)
                    """.trimIndent()
                ).apply {
                    setObject(1, UUID.randomUUID())
                    setLong(2, jobbsøkerDbId)
                    setString(3, JobbsøkerHendelsestype.OPPRETTET.name)
                    setString(4, AktørType.ARRANGØR.name)
                    setString(5, "testperson")
                }.executeUpdate()
            }
        }
    }

    fun leggTilRekrutteringstreffHendelse(
        treffId: TreffId,
        hendelsestype: RekrutteringstreffHendelsestype,
        aktørIdent: String
    ) = dataSource.connection.use { connection ->
        rekrutteringstreffRepository.leggTilHendelseForTreff(connection, treffId, hendelsestype, aktørIdent)
    }

    fun hentFødselsnummerForJobbsøkerHendelse(hendelseId: UUID): Fødselsnummer? =
        dataSource.connection.use { c ->
            c.prepareStatement(
                """
            SELECT js.fodselsnummer
              FROM jobbsoker_hendelse jh
              JOIN jobbsoker js ON jh.jobbsoker_id = js.jobbsoker_id
             WHERE jh.id = ?
            """
            ).use { ps ->
                ps.setObject(1, hendelseId)
                ps.executeQuery().use { rs ->
                    if (rs.next()) Fødselsnummer(rs.getString(1)) else null
                }
            }
        }

    companion object {
        private var lokalPostgres: PostgreSQLContainer? = null
        private fun getLokalPostgres(): PostgreSQLContainer =
            lokalPostgres ?: PostgreSQLContainer(DockerImageName.parse("postgres:17.2-alpine"))
                .withDatabaseName("dbname")
                .withUsername("username")
                .withPassword("pwd")
                .also { it.start(); lokalPostgres = it }
    }

    val dataSource: DataSource = HikariDataSource(
        HikariConfig().apply {
            val pg = getLokalPostgres()
            jdbcUrl = pg.jdbcUrl
            username = pg.username
            password = pg.password
            driverClassName = "org.postgresql.Driver"
            minimumIdle = 1
            maximumPoolSize = 10
            transactionIsolation = READ_COMMITTED
            initializationFailTimeout = 5_000
            validate()
        }
    )

    fun hentHendelser(treff: TreffId): List<RekrutteringstreffHendelse> =
        rekrutteringstreffRepository.hentHendelser(treff)

    fun endreTilTidTilPassert(treffId: TreffId, navIdent: String) {
        val rekrutteringstreff = rekrutteringstreffRepository.hent(treffId)
            ?: throw RekrutteringstreffIkkeFunnetException("Treff $treffId finnes ikke")
        val oppdaterRekrutteringstreffTilTidPassert = OppdaterRekrutteringstreffDto.opprettFra(
            rekrutteringstreff.tilRekrutteringstreffDto(1, 1, 1, 1)
        ).copy(
            tilTid = nowOslo().minusDays(1)
        )
        dataSource.connection.use { connection ->
            rekrutteringstreffRepository.oppdater(
                connection,
                treffId,
                oppdaterRekrutteringstreffTilTidPassert,
                navIdent
            )
            rekrutteringstreffRepository.leggTilHendelseForTreff(
                connection, treffId, RekrutteringstreffHendelsestype.OPPDATERT, navIdent
            )
        }
    }

    fun publiser(treffId: TreffId, navIdent: String) {
        dataSource.connection.use { connection ->
            rekrutteringstreffRepository.leggTilHendelseForTreff(
                connection, treffId, RekrutteringstreffHendelsestype.PUBLISERT, navIdent
            )
            rekrutteringstreffRepository.endreStatus(connection, treffId, RekrutteringstreffStatus.PUBLISERT)
        }
    }

    fun avlys(treffId: TreffId, navIdent: String) {
        dataSource.connection.use { connection ->
            rekrutteringstreffRepository.leggTilHendelseForTreff(
                connection, treffId, RekrutteringstreffHendelsestype.AVLYST, navIdent
            )
            rekrutteringstreffRepository.endreStatus(connection, treffId, RekrutteringstreffStatus.AVLYST)
        }
    }

    fun opprettKiLogg(kiLoggTestInsert: KiLoggTestInsert): UUID =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
            insert into ki_spørring_logg(
                opprettet_tidspunkt,
                treff_id,
                felt_type,
                spørring_fra_frontend,
                spørring_filtrert,
                systemprompt,
                ekstra_parametre,
                bryter_retningslinjer,
                begrunnelse,
                ki_navn,
                ki_versjon,
                svartid_ms,
                lagret
            ) values (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?, ?, false)
            returning id
            """.trimIndent()
            ).use { preparedStatement ->
                var i = 0
                preparedStatement.setObject(++i, OffsetDateTime.from(kiLoggTestInsert.opprettetTidspunkt))
                preparedStatement.setObject(++i, kiLoggTestInsert.treffId)
                preparedStatement.setString(++i, kiLoggTestInsert.feltType)
                preparedStatement.setString(++i, kiLoggTestInsert.spørringFraFrontend)
                preparedStatement.setString(++i, kiLoggTestInsert.spørringFiltrert)
                preparedStatement.setString(++i, kiLoggTestInsert.systemprompt)
                preparedStatement.setString(++i, kiLoggTestInsert.ekstraParametreJson)
                preparedStatement.setBoolean(++i, kiLoggTestInsert.bryterRetningslinjer)
                preparedStatement.setString(++i, kiLoggTestInsert.begrunnelse)
                preparedStatement.setString(++i, kiLoggTestInsert.kiNavn)
                preparedStatement.setString(++i, kiLoggTestInsert.kiVersjon)
                preparedStatement.setInt(++i, kiLoggTestInsert.svartidMs)

                preparedStatement.executeQuery().use { resultSet ->
                    resultSet.next()
                    resultSet.getObject(1, UUID::class.java)
                }
            }
        }

    /**
     * Oppretter en formidling via repository.
     */
    fun opprettFormidling(
        treffId: TreffId,
        personTreffId: PersonTreffId,
        arbeidsgiverTreffId: ArbeidsgiverTreffId,
        stillingId: UUID,
        kandidatlisteId: UUID?,
        yrkestittel: String? = null,
        janzzKonseptId: String? = null,
        opprettetAvNavIdent: String? = null
    ): Long {
        return dataSource.executeInTransaction { connection ->
            formidlingRepository.opprett(
                connection,
                treffId,
                personTreffId,
                arbeidsgiverTreffId,
                stillingId,
                kandidatlisteId,
                yrkestittel = yrkestittel,
                janzzKonseptId = janzzKonseptId,
                opprettetAvNavIdent = opprettetAvNavIdent
            )
        }
    }

    /**
     * Henter formidling via repository.
     */
    fun hentFormidling(formidlingId: Long): Formidling? {
        return formidlingRepository.hent(formidlingId)
    }

    /**
     * Legger til en hendelse på en formidling via repository.
     */
    fun leggTilFormidlingHendelse(
        formidlingId: Long,
        hendelsestype: FormidlingHendelsestype,
        opprettetAvAktørType: AktørType = AktørType.ARRANGØR,
        aktøridentifikasjon: String? = "testperson",
    ) = dataSource.executeInTransaction { connection ->
        formidlingRepository.leggTilHendelseForFormidling(
            connection, formidlingId, hendelsestype, opprettetAvAktørType, aktøridentifikasjon,
        )
    }

    fun hentFormidlingKontor(treffId: TreffId): Pair<String?, String?> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT f.kontornummer, f.kontornavn
                FROM formidling f
                JOIN rekrutteringstreff rt ON f.rekrutteringstreff_id = rt.rekrutteringstreff_id
                WHERE rt.id = ?
                """.trimIndent()
            ).use { stmt ->
                stmt.setObject(1, treffId.somUuid)
                stmt.executeQuery().use { rs ->
                    rs.next()
                    rs.getString("kontornummer") to rs.getString("kontornavn")
                }
            }
        }

    fun hentFormidlingHendelser(formidlingId: Long): List<FormidlingHendelseRad> =
        hentFormidlingHendelserMed("fh.formidling_id = ?") { it.setLong(1, formidlingId) }

    fun hentFormidlingHendelserForUuid(formidlingUuid: UUID): List<FormidlingHendelseRad> =
        hentFormidlingHendelserMed("f.id = ?") { it.setObject(1, formidlingUuid) }

    private fun hentFormidlingHendelserMed(
        whereClause: String,
        settParam: (java.sql.PreparedStatement) -> Unit,
    ): List<FormidlingHendelseRad> = dataSource.connection.use { conn ->
        conn.prepareStatement(
            """
            SELECT fh.hendelsestype, fh.opprettet_av_aktortype, fh.aktøridentifikasjon, fh.hendelse_data
            FROM formidling_hendelse fh
            JOIN formidling f ON fh.formidling_id = f.formidling_id
            WHERE $whereClause
            ORDER BY fh.tidspunkt, fh.formidling_hendelse_id
            """.trimIndent()
        ).use { stmt ->
            settParam(stmt)
            stmt.executeQuery().use { rs ->
                val res = mutableListOf<FormidlingHendelseRad>()
                while (rs.next()) {
                    res += FormidlingHendelseRad(
                        hendelsestype = rs.getString("hendelsestype"),
                        opprettetAvAktortype = rs.getString("opprettet_av_aktortype"),
                        aktøridentifikasjon = rs.getString("aktøridentifikasjon"),
                        hendelseData = rs.getString("hendelse_data"),
                    )
                }
                res
            }
        }
    }
}

data class FormidlingHendelseRad(
    val hendelsestype: String,
    val opprettetAvAktortype: String,
    val aktøridentifikasjon: String?,
    val hendelseData: String?,
)

data class KiLoggTestInsert( //Brukes for i testene for å legge inn logger med opprettetTidspunkt tilbake i tid
    val treffId: UUID?,
    val opprettetTidspunkt: ZonedDateTime,
    val feltType: String,
    val spørringFraFrontend: String,
    val spørringFiltrert: String,
    val systemprompt: String?,
    val ekstraParametreJson: String?,
    val bryterRetningslinjer: Boolean,
    val begrunnelse: String?,
    val kiNavn: String,
    val kiVersjon: String,
    val svartidMs: Int
)
