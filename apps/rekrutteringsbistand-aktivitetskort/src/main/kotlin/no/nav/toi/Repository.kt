package no.nav.toi

import no.nav.arbeidsgiver.toi.logging.TeamLogLogger
import no.nav.arbeidsgiver.toi.logging.log
import no.nav.toi.aktivitetskort.*
import no.nav.toi.rekrutteringsbistand.formaterSvarfrist
import org.flywaydb.core.Flyway
import java.sql.Statement
import java.sql.Timestamp
import java.sql.Types.VARCHAR
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.*

class Repository(
    databaseConfig: DatabaseConfig,
    private val minsideRekrutteringstreffUrl: String,
    private val minsideStillingUrl: String,
    private val veilederStillingUrl: String
) {
    private val dataSource = databaseConfig.lagDatasource()
    private val teamLog = TeamLogLogger.teamlog(log)

    init {
        Flyway.configure()
            .loggers("slf4j")
            .dataSource(dataSource)
            .load()
            .migrate()
    }

    fun opprettRekrutteringstreffInvitasjon(
        fnr: String,
        rekrutteringstreffId: UUID,
        tittel: String,
        startDato: LocalDate,
        sluttDato: LocalDate,
        tid: String,
        endretAv: String,
        gateAdresse: String,
        postnummer: String,
        poststed: String,
        aktivitetskortType: AktivitetskortType = RekrutteringstreffType,
    ): UUID? {
        val aktivitetskortId = UUID.randomUUID()
        dataSource.connection.use { connection ->
            try {
                connection.autoCommit = false

                val endredeLinjer = connection.prepareStatement(
                    """
                    INSERT INTO rekrutteringstreff (
                        aktivitetskort_id, fnr, rekrutteringstreff_id
                    ) VALUES (?, ?, ?)
                    ON CONFLICT (fnr, rekrutteringstreff_id) DO NOTHING
                    """.trimIndent()
                ).apply {
                    setObject(1, aktivitetskortId)
                    setString(2, fnr)
                    setObject(3, rekrutteringstreffId)
                }.executeUpdate()

                if (endredeLinjer == 0) {
                    connection.rollback()
                    log.error("Prøvde å opprette aktivitetskort for person på treff som allerede har aktivitetskort: $rekrutteringstreffId")
                    return null
                } else {
                    val messageId = UUID.randomUUID()

                    connection.prepareStatement(
                        """
                    INSERT INTO aktivitetskort (
                        fnr, tittel, beskrivelse, start_dato, slutt_dato, 
                        message_id, aktivitetskort_id, aktivitets_status,
                        endret_av, endret_av_type, endret_tidspunkt,
                        detaljer, handlinger, etiketter, oppgave, action_type, avtalt_med_nav, aktivitetskort_type
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, '${AktivitetsStatus.FORSLAG.name}', ?, '${EndretAvType.NAVIDENT.name}', ?, ?::json, ?::json, ?::json, ?::json, '${ActionType.UPSERT_AKTIVITETSKORT_V1.name}', false, ?)
                    """.trimIndent()
                    ).apply {
                        setString(1, fnr)
                        setString(2, tittel)
                        setString(3, aktivitetskortType.beskrivelse)
                        setObject(4, startDato)
                        setObject(5, sluttDato)
                        setObject(6, messageId)
                        setObject(7, aktivitetskortId)
                        setString(8, endretAv)
                        setTimestamp(9, Timestamp.valueOf(LocalDateTime.now()))
                        setString(
                            10, rekrutteringstreffDetaljerJson(tid, gateAdresse, postnummer, poststed)
                        )
                        setString(
                            11,
                            jackson3ObjectMapper.writeValueAsString(
                                listOf(
                                    AktivitetskortHandling(
                                        aktivitetskortType.handlingTittel,
                                        aktivitetskortType.handlingSubtekst,
                                        "$minsideRekrutteringstreffUrl/$rekrutteringstreffId",
                                        LenkeType.FELLES
                                    )
                                )
                            )
                        )
                        setString(
                            12,
                            jackson3ObjectMapper.writeValueAsString(emptyList<AktivitetskortEtikett>())
                        )
                        setNull(13, VARCHAR)
                        setString(14, aktivitetskortType.dbType)
                    }.executeUpdate()

                    connection.commit()
                }
            } catch (e: Exception) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }
        return aktivitetskortId
    }

    fun hentUsendteAktivitetskortHendelser() = dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
            SELECT *
            FROM aktivitetskort
            WHERE sendt_tidspunkt IS NULL
            ORDER BY endret_tidspunkt ASC, db_id ASC
            """.trimIndent()
        ).executeQuery().use { resultSet ->
            generateSequence {
                if (resultSet.next()) {
                    Aktivitetskort(
                        messageId = resultSet.getObject("message_id", UUID::class.java).toString(),
                        aktivitetskortId = resultSet.getObject("aktivitetskort_id", UUID::class.java).toString(),
                        fnr = resultSet.getString("fnr"),
                        tittel = resultSet.getString("tittel"),
                        beskrivelse = resultSet.getString("beskrivelse"),
                        startDato = resultSet.getTimestamp("start_dato")?.toLocalDateTime()?.toLocalDate(),
                        sluttDato = resultSet.getTimestamp("slutt_dato")?.toLocalDateTime()?.toLocalDate(),
                        actionType = resultSet.getString("action_type").let(::enumValueOf),
                        endretAv = resultSet.getString("endret_av"),
                        endretAvType = resultSet.getString("endret_av_type").let(::enumValueOf),
                        endretTidspunkt = resultSet.getTimestamp("endret_tidspunkt").toInstant().atOslo(),
                        aktivitetsStatus = resultSet.getString("aktivitets_status").let(::enumValueOf),
                        detaljer = AktivitetskortDetalj.fraAkaasJson(resultSet.getString("detaljer")),
                        handlinger = AktivitetskortHandling.fraAkaasJson(resultSet.getString("handlinger")),
                        etiketter = AktivitetskortEtikett.fraAkaasJson(resultSet.getString("etiketter")),
                        oppgave = resultSet.getString("oppgave")?.let { AktivitetskortOppgave.fraAkaasJson(it) },
                        aktivitetskortType = resultSet.getString("aktivitetskort_type").let(AktivitetskortType::fraDbKode)
                    )
                } else {
                    null
                }
            }.toList()
        }
    }

    fun markerAktivitetskorthendelseSomSendt(messageId: String) {
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                UPDATE aktivitetskort 
                SET sendt_tidspunkt = CURRENT_TIMESTAMP
                WHERE message_id = ?
                """.trimIndent()
            ).apply {
                setObject(1, UUID.fromString(messageId))
            }.executeUpdate()
        }
    }

    fun markerFeilkøhendelseSomSendt(messageId: String) {
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                UPDATE aktivitetskort_hendelse_feil 
                SET sendt_tidspunkt = CURRENT_TIMESTAMP
                WHERE message_id = ?
                """.trimIndent()
            ).apply {
                setObject(1, UUID.fromString(messageId))
            }.executeUpdate()
        }
    }

    fun hentUsendteFeilkøHendelser(): List<AktivitetskortFeil> =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
            SELECT
                af.message_id,
                af.error_message,
                af.error_type,
                a.aktivitetskort_id,
                a.fnr,
                a.endret_av,
                a.aktivitetskort_type,
                rt.rekrutteringstreff_id,
                ds.stilling_id
            FROM aktivitetskort_hendelse_feil af
            JOIN aktivitetskort a ON af.message_id = a.message_id
            LEFT JOIN rekrutteringstreff rt ON a.aktivitetskort_id = rt.aktivitetskort_id
            LEFT JOIN delt_stilling ds ON a.aktivitetskort_id = ds.aktivitetskort_id
            WHERE af.sendt_tidspunkt IS NULL
            """.trimIndent()
            ).executeQuery().use { resultSet ->
                generateSequence {
                    if (resultSet.next()) {
                        val messageId = resultSet.getObject("message_id", UUID::class.java).toString()
                        val aktivitetskortId = resultSet.getObject("aktivitetskort_id", UUID::class.java).toString()
                        val fnr = resultSet.getString("fnr")
                        val endretAv = resultSet.getString("endret_av")
                        val errorMessage = resultSet.getString("error_message")
                        val errorType = resultSet.getString("error_type")
                        val aktivitetskortType = resultSet.getString("aktivitetskort_type")

                        val fellesMeldingsfelter = FellesMeldingsfelter(
                            messageId = messageId,
                            fnr = fnr,
                            aktivitetskortId = aktivitetskortId,
                            endretAv = endretAv,
                            errorMessage = errorMessage,
                            errorType = errorType,
                            aktivitetskortType = aktivitetskortType,
                            timestamp = ZonedDateTime.now().toString()
                        )
                        AktivitetskortType.fraDbKode(aktivitetskortType).tilFeil(fellesMeldingsfelter, resultSet, aktivitetskortId)
                    } else {
                        null
                    }
                }.toList()
            }
        }

    fun lagreFeilkøHendelse(messageId: UUID, failingMessage: String, errorMessage: String, errorType: ErrorType) =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                    INSERT INTO aktivitetskort_hendelse_feil (
                        message_id, failing_Message, error_message, error_type, timestamp
                    ) VALUES (?, ?, ?, ?, ?)
                    """.trimIndent()
            ).apply {
                setObject(1, messageId)
                setString(2, failingMessage)
                setString(3, errorMessage)
                setString(4, errorType.name)
                setTimestamp(5, Timestamp.valueOf(ZonedDateTime.now().toLocalDateTime()))
            }.executeUpdate()
        }

    fun hentAktivitetskortId(fnr: String, rekrutteringstreffId: UUID) = dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
                SELECT aktivitetskort_id FROM rekrutteringstreff
                WHERE fnr = ? AND rekrutteringstreff_id = ?
            """.trimIndent()
        ).apply {
            setString(1, fnr)
            setObject(2, rekrutteringstreffId)
        }.executeQuery().use { resultSet ->
            if (!resultSet.next()) {
                return@use null
            }
            resultSet.getString("aktivitetskort_id")?.let { UUID.fromString(it) }
        }
    }

    fun hentAktivitetskortIdForDeltStilling(fnr: String, stillingId: UUID) = dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
                SELECT aktivitetskort_id FROM delt_stilling
                WHERE fnr = ? AND stilling_id = ?
            """.trimIndent()
        ).apply {
            setString(1, fnr)
            setObject(2, stillingId)
        }.executeQuery().use { resultSet ->
            if (!resultSet.next()) {
                return@use null
            }
            resultSet.getString("aktivitetskort_id")?.let(UUID::fromString)
        }
    }

    fun hentSisteAktivitetsstatus(aktivitetskortId: UUID): AktivitetsStatus? = dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
                SELECT aktivitets_status
                FROM aktivitetskort
                WHERE aktivitetskort_id = ?
                ORDER BY endret_tidspunkt DESC, db_id DESC
                LIMIT 1
            """.trimIndent()
        ).apply {
            setObject(1, aktivitetskortId)
        }.executeQuery().use { resultSet ->
            if (!resultSet.next()) {
                return@use null
            }
            resultSet.getString("aktivitets_status").let(::enumValueOf)
        }
    }

    fun veilederLukkerKandidatliste(
        stillingId: UUID,
        fnr: List<String>,
        endretAv: String,
    ) {
        val unikeFnr = fnr.distinct()
        if (unikeFnr.isEmpty()) return

        dataSource.connection.use { connection ->
            try {
                connection.autoCommit = false

                val aktivitetskortIder = connection.prepareStatement(
                    """
                    SELECT DISTINCT delt_stilling.aktivitetskort_id
                    FROM delt_stilling
                    JOIN LATERAL (
                        SELECT aktivitets_status
                        FROM aktivitetskort
                        WHERE aktivitetskort_id = delt_stilling.aktivitetskort_id
                        ORDER BY endret_tidspunkt DESC, db_id DESC
                        LIMIT 1
                    ) siste_aktivitetskort ON true
                    WHERE delt_stilling.stilling_id = ?
                      AND delt_stilling.fnr = ANY (?)
                      AND siste_aktivitetskort.aktivitets_status = ?
                    """.trimIndent()
                ).use { statement ->
                    statement.setObject(1, stillingId)
                    connection.createArrayOf("text", unikeFnr.toTypedArray()).let { fnrArray ->
                        try {
                            statement.setArray(2, fnrArray)
                            statement.setString(3, AktivitetsStatus.GJENNOMFORES.name)
                            statement.executeQuery().use { resultSet ->
                                generateSequence {
                                    if (resultSet.next()) resultSet.getObject("aktivitetskort_id", UUID::class.java) else null
                                }.toList()
                            }
                        } finally {
                            fnrArray.free()
                        }
                    }
                }

                if (aktivitetskortIder.isNotEmpty()) {
                    val endretTidspunkt = Timestamp.valueOf(LocalDateTime.now())
                    connection.prepareStatement(
                        """
                        INSERT INTO aktivitetskort
                        (message_id, aktivitetskort_id, fnr, tittel, aktivitets_status, beskrivelse, start_dato,
                        slutt_dato, detaljer, handlinger, etiketter, oppgave, action_type, avtalt_med_nav, endret_av,
                        endret_av_type, endret_tidspunkt, aktivitetskort_type)
                        SELECT
                            ?,
                            siste_aktivitetskort.aktivitetskort_id,
                            siste_aktivitetskort.fnr,
                            siste_aktivitetskort.tittel,
                            ?,
                            siste_aktivitetskort.beskrivelse,
                            siste_aktivitetskort.start_dato,
                            siste_aktivitetskort.slutt_dato,
                            ?::json,
                            siste_aktivitetskort.handlinger,
                            ?::json,
                            siste_aktivitetskort.oppgave,
                            siste_aktivitetskort.action_type,
                            siste_aktivitetskort.avtalt_med_nav,
                            ?,
                            ?,
                            ?,
                            siste_aktivitetskort.aktivitetskort_type
                        FROM (
                            SELECT *
                            FROM aktivitetskort
                            WHERE aktivitetskort_id = ?
                            ORDER BY endret_tidspunkt DESC, db_id DESC
                            LIMIT 1
                        ) siste_aktivitetskort
                        WHERE siste_aktivitetskort.aktivitets_status = ?
                        """.trimIndent()
                    ).use { statement ->
                        aktivitetskortIder.forEach { aktivitetskortId ->
                            statement.setObject(1, UUID.randomUUID())
                            statement.setString(2, AktivitetsStatus.FULLFORT.name)
                            statement.setString(3, jackson3ObjectMapper.writeValueAsString(emptyList<AktivitetskortDetalj>()))
                            statement.setString(4, jackson3ObjectMapper.writeValueAsString(
                                listOf(
                                    AktivitetskortEtikett(
                                        "Ikke fått jobben",
                                        Sentiment.NEUTRAL,
                                        null
                                    )
                                )
                            ))
                            statement.setString(5, endretAv)
                            statement.setString(6, EndretAvType.NAVIDENT.name)
                            statement.setTimestamp(7, endretTidspunkt)
                            statement.setObject(8, aktivitetskortId)
                            statement.setString(9, AktivitetsStatus.GJENNOMFORES.name)
                            statement.addBatch()
                        }

                        statement.executeBatch().forEach { rowsUpdated ->
                            check(rowsUpdated == 0 || rowsUpdated == 1 || rowsUpdated == Statement.SUCCESS_NO_INFO) {
                                "$rowsUpdated rader oppdatert ved lukking av kandidatliste, forventet maksimalt 1 rad"
                            }
                        }
                    }
                }

                connection.commit()
            } catch (e: Exception) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }
    }

    fun oppdaterAktivitetsstatus(
        aktivitetskortId: UUID,
        aktivitetsStatus: AktivitetsStatus,
        endretAv: String,
        endretAvType: EndretAvType,
        forventetSisteAktivitetsstatus: List<AktivitetsStatus>? = null,
        etiketter: List<AktivitetskortEtikett>? = null,
        handlinger: List<AktivitetskortHandling>? = null,
        detaljer: List<AktivitetskortDetalj>? = null,
        kunHvisNyereEnn: ZonedDateTime? = null,
    ) {
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO aktivitetskort
                (message_id, aktivitetskort_id, fnr, tittel, aktivitets_status, beskrivelse, start_dato, 
                slutt_dato, detaljer, handlinger, etiketter, oppgave, action_type, avtalt_med_nav, endret_av, 
                endret_av_type, endret_tidspunkt, aktivitetskort_type)
                SELECT
                    ?,
                    siste_aktivitetskort.aktivitetskort_id,
                    siste_aktivitetskort.fnr,
                    siste_aktivitetskort.tittel,
                    ?,
                    siste_aktivitetskort.beskrivelse,
                    siste_aktivitetskort.start_dato,
                    siste_aktivitetskort.slutt_dato,
                    ${if(detaljer == null) "siste_aktivitetskort.detaljer" else "?::json" },
                    ${if(handlinger == null) "siste_aktivitetskort.handlinger" else "?::json" },
                    ${if(etiketter == null) "siste_aktivitetskort.etiketter" else "?::json" },
                    siste_aktivitetskort.oppgave,
                    siste_aktivitetskort.action_type,
                    siste_aktivitetskort.avtalt_med_nav,
                    ?,
                    ?,
                    ?,
                    siste_aktivitetskort.aktivitetskort_type
                FROM (
                    SELECT *
                    FROM aktivitetskort
                    WHERE aktivitetskort_id = ?
                    ORDER BY endret_tidspunkt DESC, db_id DESC
                    LIMIT 1
                ) siste_aktivitetskort
                WHERE (siste_aktivitetskort.aktivitets_status IS DISTINCT FROM ?
                   OR siste_aktivitetskort.endret_av IS DISTINCT FROM ?
                   OR siste_aktivitetskort.endret_av_type IS DISTINCT FROM ?
                   ${if (etiketter != null) "OR siste_aktivitetskort.etiketter::jsonb IS DISTINCT FROM ?::jsonb" else ""})
                   OR siste_aktivitetskort.endret_av_type IS DISTINCT FROM ?
                   ${if (detaljer == null) "" else "OR siste_aktivitetskort.detaljer::jsonb IS DISTINCT FROM ?::jsonb"})
                """.trimIndent() + if (forventetSisteAktivitetsstatus != null) {
                    " AND siste_aktivitetskort.aktivitets_status = ANY(?)"
                } else {
                    ""
                } + if (kunHvisNyereEnn != null) {
                    " AND siste_aktivitetskort.endret_tidspunkt < ?"
                } else {
                    ""
                }
            ).apply {
                var indexOffset = 1
                setObject(indexOffset++, UUID.randomUUID())
                setString(indexOffset++, aktivitetsStatus.name)
                if(detaljer != null) {
                    setString(indexOffset++, jackson3ObjectMapper.writeValueAsString(detaljer))
                }
                if(handlinger != null) {
                    setString(indexOffset++, jackson3ObjectMapper.writeValueAsString(handlinger))
                }
                if(etiketter != null) {
                    setString(indexOffset++, jackson3ObjectMapper.writeValueAsString(etiketter))
                }
                setString(indexOffset++, endretAv)
                setString(indexOffset++, endretAvType.name)
                setTimestamp(indexOffset++, Timestamp.valueOf(ZonedDateTime.now().toLocalDateTime()))
                setObject(indexOffset++, aktivitetskortId)
                setString(indexOffset++, aktivitetsStatus.name)
                setString(indexOffset++, endretAv)
                setString(indexOffset++, endretAvType.name)
                if (etiketter != null) {
                    setString(indexOffset++, jackson3ObjectMapper.writeValueAsString(etiketter))
                }
                if (detaljer != null) {
                    setString(indexOffset++, jackson3ObjectMapper.writeValueAsString(detaljer))
                }
                if (forventetSisteAktivitetsstatus != null) {
                    setArray(
                        indexOffset++,
                        connection.createArrayOf("text", forventetSisteAktivitetsstatus.map { it.name }.toTypedArray())
                    )
                }
                if (kunHvisNyereEnn != null) {
                    setObject(indexOffset++, kunHvisNyereEnn.toOffsetDateTime())
                }
            }.executeUpdate()
        }.let { rowsUpdated ->
            if (rowsUpdated == 0) {
                teamLog.warn("Aktivitetskort $aktivitetskortId ble ikke oppdatert til $aktivitetsStatus: har allerede samme status og endretAv, har ikke forventet status, eller hendelsen er eldre enn siste endring")
            } else if (rowsUpdated != 1) {
                teamLog.error("$rowsUpdated rader oppdatert i aktivitetskort for aktivitetskortId: $aktivitetskortId, aktivitetsstatus: $aktivitetsStatus, forventet 1 rad oppdatert")
            } else {
                teamLog.info("Oppdaterte aktivitetsstatus for aktivitetskortId: $aktivitetskortId til $aktivitetsStatus")
            }
        }
    }

    fun oppdaterRekrutteringstreffAktivitetskort(
        fnr: String,
        rekrutteringstreffId: UUID,
        tittel: String,
        startDato: LocalDate,
        sluttDato: LocalDate,
        tid: String,
        gateAdresse: String,
        postnummer: String,
        poststed: String
    ) {
        val aktivitetskortId = hentAktivitetskortId(fnr, rekrutteringstreffId)
            ?: throw IllegalStateException("Fant ikke aktivitetskort for rekrutteringstreff $rekrutteringstreffId og fnr")

        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO aktivitetskort
                (message_id, aktivitetskort_id, fnr, tittel, aktivitets_status, beskrivelse, start_dato, 
                slutt_dato, detaljer, handlinger, etiketter, oppgave, action_type, avtalt_med_nav, endret_av, 
                endret_av_type, endret_tidspunkt, aktivitetskort_type)
                SELECT
                    ?,
                    aktivitetskort_id,
                    fnr,
                    ?,
                    aktivitets_status,
                    beskrivelse,
                    ?,
                    ?,
                    ?::json,
                    handlinger,
                    etiketter,
                    oppgave,
                    action_type,
                    avtalt_med_nav,
                    ?,
                    ?,
                    ?,
                    aktivitetskort_type
                FROM aktivitetskort
                WHERE aktivitetskort_id = ?
                ORDER BY endret_tidspunkt DESC
                LIMIT 1
                """.trimIndent()
            ).apply {
                setObject(1, UUID.randomUUID())
                setString(2, tittel)
                setObject(3, startDato)
                setObject(4, sluttDato)
                setString(
                    5, rekrutteringstreffDetaljerJson(tid, gateAdresse, postnummer, poststed)
                )
                setString(6, EndretAvType.SYSTEM.name)
                setString(7, EndretAvType.SYSTEM.name)
                setTimestamp(8, Timestamp.valueOf(ZonedDateTime.now().toLocalDateTime()))
                setObject(9, aktivitetskortId)
            }.executeUpdate()
        }.let { rowsUpdated ->
            if (rowsUpdated != 1) {
                teamLog.error("$rowsUpdated rader oppdatert i aktivitetskort for rekrutteringstreff $rekrutteringstreffId, forventet 1 rad oppdatert")
            } else {
                teamLog.info("Oppdaterte aktivitetskort for rekrutteringstreff $rekrutteringstreffId")
            }
        }
    }

    fun selvbetjentDeltStillingHandlinger(stillingId: String) = listOf(
        AktivitetskortHandling(
            DeleCvMedArbeidsgiverType.handlingTittel,
            "Sjekk ut stillingen og status på samtykke",
            "$minsideStillingUrl/$stillingId",
            LenkeType.EKSTERN
        ),
        AktivitetskortHandling(
            DeleCvMedArbeidsgiverType.handlingTittel,
            "Sjekk ut stillingen og status på samtykke",
            "$veilederStillingUrl/$stillingId",
            LenkeType.INTERN
        )
    )

    private fun rekrutteringstreffDetaljerJson(
        tid: String,
        gateAdresse: String,
        postnummer: String,
        poststed: String,
    ): String = jackson3ObjectMapper.writeValueAsString(
        listOf(
            AktivitetskortDetalj("Tid", tid),
            AktivitetskortDetalj("Sted", "$gateAdresse, $postnummer $poststed"),
        )
    )

    fun opprettDeltStillingForSelvbetjent(
        fnr: String,
        stillingId: String,
        tittel: String,
        opprettetAv: String,
        messageId: UUID
    ): UUID? = opprettDeltStilling(
        fnr = fnr,
        stillingId = stillingId,
        tittel = tittel,
        opprettetAv = opprettetAv,
        messageId = messageId,
        aktivitetsStatus = AktivitetsStatus.GJENNOMFORES,
        endretAvType = EndretAvType.PERSONBRUKERIDENT,
        handlinger = selvbetjentDeltStillingHandlinger(stillingId),
        etiketter = listOf(AktivitetskortEtikett("Venter på å bli kontaktet", Sentiment.POSITIVE)),
    )

    fun opprettDeltStilling(
        fnr: String,
        stillingId: String,
        tittel: String,
        opprettetAv: String,
        messageId: UUID,
        svarfrist: ZonedDateTime
    ): UUID? = opprettDeltStilling(
        fnr = fnr,
        stillingId = stillingId,
        tittel = tittel,
        opprettetAv = opprettetAv,
        messageId = messageId,
        aktivitetsStatus = AktivitetsStatus.FORSLAG,
        endretAvType = EndretAvType.NAVIDENT,
        handlinger = forespurtDeltStillingHandlinger(stillingId),
        etiketter = forespurtDeltStillingEtiketter,
        detaljer = forespurtDeltStillingDetaljer(svarfrist),
    )

    fun flyttDeltStillingTilForslag(
        aktivitetskortId: UUID,
        stillingId: String,
        endretAv: String,
        svarfrist: ZonedDateTime,
        forespurtTidspunkt: ZonedDateTime,
    ) = oppdaterAktivitetsstatus(
        aktivitetskortId = aktivitetskortId,
        aktivitetsStatus = AktivitetsStatus.FORSLAG,
        endretAv = endretAv,
        endretAvType = EndretAvType.NAVIDENT,
        forventetSisteAktivitetsstatus = listOf(
            AktivitetsStatus.FORSLAG,
            AktivitetsStatus.GJENNOMFORES,
            AktivitetsStatus.FULLFORT,
            AktivitetsStatus.AVBRUTT,
        ),
        etiketter = forespurtDeltStillingEtiketter,
        handlinger = forespurtDeltStillingHandlinger(stillingId),
        detaljer = forespurtDeltStillingDetaljer(svarfrist),
        kunHvisNyereEnn = forespurtTidspunkt,
    )

    private fun forespurtDeltStillingHandlinger(stillingId: String) = listOf(
        AktivitetskortHandling(
            DeleCvMedArbeidsgiverType.handlingTittel,
            DeleCvMedArbeidsgiverType.handlingSubtekst,
            "$minsideStillingUrl/$stillingId",
            LenkeType.EKSTERN,
        ),
        AktivitetskortHandling(
            DeleCvMedArbeidsgiverType.handlingTittel,
            DeleCvMedArbeidsgiverType.handlingSubtekst,
            "$veilederStillingUrl/$stillingId",
            LenkeType.INTERN,
        ))
    )

    private val forespurtDeltStillingEtiketter =
        listOf(AktivitetskortEtikett("Venter på svar fra deg", Sentiment.NEUTRAL))

    private fun forespurtDeltStillingDetaljer(svarfrist: ZonedDateTime) =
        listOf(AktivitetskortDetalj("Svarfrist", formaterSvarfrist(svarfrist)))

    private fun opprettDeltStilling(
        fnr: String,
        stillingId: String,
        tittel: String,
        opprettetAv: String,
        messageId: UUID,
        aktivitetsStatus: AktivitetsStatus,
        endretAvType: EndretAvType,
        handlinger: List<AktivitetskortHandling>,
        etiketter: List<AktivitetskortEtikett>,
        detaljer: List<AktivitetskortDetalj> = emptyList(),
    ): UUID? {
        val aktivitetskortId = UUID.randomUUID()

        dataSource.connection.use { connection ->
            try {
                connection.autoCommit = false

                val endredeLinjer = connection.prepareStatement(
                    """
                    INSERT INTO delt_stilling (aktivitetskort_id, fnr, stilling_id)
                    VALUES (?, ?, ?)
                    ON CONFLICT (stilling_id, fnr) DO NOTHING
                    """.trimIndent()
                ).use { statement ->
                    statement.setObject(1, aktivitetskortId)
                    statement.setString(2, fnr)
                    statement.setObject(3, UUID.fromString(stillingId))
                    statement.executeUpdate()
                }

                if (endredeLinjer == 0) {
                    connection.rollback()
                    teamLog.info("Aktivitetskort finnes allerede for stilling $stillingId og fnr")
                    return null
                }

                connection.prepareStatement(
                    """
                    INSERT INTO aktivitetskort (
                        fnr, tittel, beskrivelse, message_id, aktivitetskort_id, aktivitets_status,
                        endret_av, endret_av_type, endret_tidspunkt, detaljer, handlinger, etiketter,
                        oppgave, action_type, avtalt_med_nav, aktivitetskort_type
                    ) VALUES (
                        ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?::json, ?::json, ?::json,
                        ?::json, '${ActionType.UPSERT_AKTIVITETSKORT_V1.name}', false, '${DeleCvMedArbeidsgiverType.dbType}'
                    )
                    """.trimIndent()
                ).use { statement ->
                    statement.setString(1, fnr)
                    statement.setString(2, tittel)
                    statement.setString(3, DeleCvMedArbeidsgiverType.beskrivelse)
                    statement.setObject(4, messageId)
                    statement.setObject(5, aktivitetskortId)
                    statement.setString(6, aktivitetsStatus.name)
                    statement.setString(7, opprettetAv)
                    statement.setString(8, endretAvType.name)
                    statement.setObject(9, ZonedDateTime.now().toLocalDateTime())
                    statement.setString(10, jackson3ObjectMapper.writeValueAsString(detaljer))
                    statement.setString(11, jackson3ObjectMapper.writeValueAsString(handlinger))
                    statement.setString(12, jackson3ObjectMapper.writeValueAsString(etiketter))
                    statement.setNull(13, VARCHAR)
                    statement.executeUpdate()
                }

                connection.commit()
            } catch (e: Exception) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }

        return aktivitetskortId
    }
}