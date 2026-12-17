package no.nav.toi.rekrutteringstreff

import tools.jackson.module.kotlin.readValue
import io.javalin.http.NotFoundResponse
import no.nav.toi.AktørType
import no.nav.toi.JacksonConfig
import no.nav.toi.RekrutteringstreffHendelsestype
import no.nav.toi.JobbsøkerHendelsestype
import no.nav.toi.atOslo
import no.nav.toi.jobbsoker.dto.HendelseDataDto
import no.nav.toi.jobbsoker.dto.parseHendelseData
import no.nav.toi.rekrutteringstreff.dto.FellesHendelseOutboundDto
import no.nav.toi.rekrutteringstreff.dto.OppdaterRekrutteringstreffDto
import no.nav.toi.rekrutteringstreff.dto.OpprettRekrutteringstreffInternalDto
import no.nav.toi.rekrutteringstreff.dto.RekrutteringstreffDto
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant
import java.time.ZonedDateTime
import java.util.*
import javax.sql.DataSource

data class RekrutteringstreffHendelse(
    val id: UUID,
    val tidspunkt: ZonedDateTime,
    val hendelsestype: RekrutteringstreffHendelsestype,
    val opprettetAvAktørType: AktørType,
    val aktørIdentifikasjon: String?
)

data class RekrutteringstreffHendelseOutboundDto(
    val id: String,
    val tidspunkt: ZonedDateTime,
    val hendelsestype: String,
    val opprettetAvAktørType: String,
    val aktørIdentifikasjon: String?
)

data class RekrutteringstreffDetaljOutboundDto(
    val rekrutteringstreff: RekrutteringstreffDto,
    val hendelser: List<RekrutteringstreffHendelseOutboundDto>
)

enum class HendelseRessurs {
    REKRUTTERINGSTREFF, JOBBSØKER, ARBEIDSGIVER, FORMIDLING
}

class RekrutteringstreffRepository(
    private val dataSource: DataSource,
) {
    companion object {
        private const val tabellnavn = "rekrutteringstreff"
        private const val id = "id"
        private const val tittel = "tittel"
        private const val beskrivelse = "beskrivelse"
        private const val kategori = "kategori"
        private const val status = "status"
        private const val opprettetAvPersonNavident = "opprettet_av_person_navident"
        private const val opprettetAvKontorEnhetid = "opprettet_av_kontor_enhetid"
        private const val opprettetAvTidspunkt = "opprettet_av_tidspunkt"
        private const val fratid = "fratid"
        private const val tiltid = "tiltid"
        private const val svarfrist = "svarfrist"
        private const val eiere = "eiere"
        private const val kontorer = "kontorer"
        private const val innlegg = "innlegg"
        private const val gateadresse = "gateadresse"
        private const val postnummer = "postnummer"
        private const val poststed = "poststed"
        private const val kommune = "kommune"
        private const val kommunenummer = "kommunenummer"
        private const val fylke = "fylke"
        private const val fylkesnummer = "fylkesnummer"
        private const val sistEndret = "sist_endret"
        private const val sistEndretAv = "sist_endret_av"
        private const val synligISøk = "synlig_i_sok"
        private const val selectTreff = """
            SELECT rt.id, rt.tittel, rt.beskrivelse, rt.kategori, rt.status,
                   rt.opprettet_av_person_navident, rt.opprettet_av_kontor_enhetid,
                   rt.opprettet_av_tidspunkt, rt.fratid, rt.tiltid, rt.svarfrist,
                   rt.gateadresse, rt.postnummer, rt.poststed, rt.kommune, rt.kommunenummer,
                   rt.fylke, rt.fylkesnummer, rt.sist_endret, rt.sist_endret_av, rt.synlig_i_sok,
                   COALESCE((SELECT array_agg(DISTINCT e.nav_ident)
                             FROM rekrutteringstreff_eier e
                             WHERE e.rekrutteringstreff_id = rt.rekrutteringstreff_id), '{}'::text[]) AS eiere,
                   COALESCE((SELECT array_agg(DISTINCT e.kontor_enhetid)
                             FROM rekrutteringstreff_eier e
                             WHERE e.rekrutteringstreff_id = rt.rekrutteringstreff_id), '{}'::text[]) AS kontorer,
                   COALESCE((SELECT jsonb_agg(jsonb_build_object(
                                 'navIdent', e.nav_ident,
                                 'eierNavn', e.eier_navn,
                                 'kontorEnhetId', e.kontor_enhetid
                             ) ORDER BY e.rekrutteringstreff_eier_id)
                             FROM rekrutteringstreff_eier e
                             WHERE e.rekrutteringstreff_id = rt.rekrutteringstreff_id), '[]'::jsonb) AS eier_og_kontor
            FROM rekrutteringstreff rt
        """
    }

    fun opprett(connection: Connection, dto: OpprettRekrutteringstreffInternalDto): Pair<TreffId, Long> {
        require(dto.opprettetAvNavkontorEnhetId.isNotBlank()) { "Eier må ha kontortilknytning" }
        require(dto.opprettetAvPersonNavident.isNotBlank()) { "Eier må ha Nav-ident" }
        val nyTreffId = TreffId(UUID.randomUUID())
        val dbId = connection.prepareStatement(
            """
            WITH nytt_treff AS (
                INSERT INTO $tabellnavn($id,$tittel,$kategori,$status,$opprettetAvPersonNavident,
                                         $opprettetAvKontorEnhetid,$opprettetAvTidspunkt,$sistEndret,$sistEndretAv, $synligISøk)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                RETURNING rekrutteringstreff_id, $opprettetAvPersonNavident, $opprettetAvKontorEnhetid, $opprettetAvTidspunkt
            )
            INSERT INTO rekrutteringstreff_eier (rekrutteringstreff_id, nav_ident, kontor_enhetid, lagt_til_tidspunkt, lagt_til_av, eier_navn)
            SELECT rekrutteringstreff_id, $opprettetAvPersonNavident, $opprettetAvKontorEnhetid, $opprettetAvTidspunkt, $opprettetAvPersonNavident, ?
            FROM nytt_treff
            RETURNING rekrutteringstreff_id
            """
        ).apply {
            var i = 0
            setObject(++i, nyTreffId.somUuid)
            setString(++i, dto.tittel)
            setString(++i, dto.kategori.name)
            setString(++i, RekrutteringstreffStatus.UTKAST.name)
            setString(++i, dto.opprettetAvPersonNavident)
            setString(++i, dto.opprettetAvNavkontorEnhetId)
            setTimestamp(++i, Timestamp.from(Instant.now()))
            setTimestamp(++i, Timestamp.from(Instant.now()))
            setString(++i, dto.opprettetAvPersonNavident)
            setBoolean(++i, dto.synligISøk ?: (dto.kategori != RekrutteringstreffKategori.WORKOP))
            setString(++i, dto.opprettetAvPersonNavn)
        }.executeQuery().run { next(); getLong(1) }

        return Pair(nyTreffId, dbId)
    }

    fun oppdater(connection: Connection, treff: TreffId, dto: OppdaterRekrutteringstreffDto, oppdatertAv: String) {
        connection.prepareStatement(
            """
                UPDATE $tabellnavn
                SET $tittel=?, $beskrivelse=?, $fratid=?, $tiltid=?, $svarfrist=?, $gateadresse=?, $postnummer=?, $poststed=?, $kommune=?, $kommunenummer=?, $fylke=?, $fylkesnummer=?, $synligISøk=COALESCE(?, $synligISøk), $sistEndret=?, $sistEndretAv=?
                WHERE $id=?
                """
        ).apply {
            var i = 0
            setString(++i, dto.tittel)
            setString(++i, dto.beskrivelse)
            setTimestamp(++i, if(dto.fraTid != null)  Timestamp.from(dto.fraTid.toInstant()) else null)
            setTimestamp(++i, if(dto.tilTid != null) Timestamp.from(dto.tilTid.toInstant()) else null)
            setTimestamp(++i, if(dto.svarfrist != null) Timestamp.from(dto.svarfrist.toInstant()) else null)
            setString(++i, dto.gateadresse)
            setString(++i, dto.postnummer)
            setString(++i, dto.poststed)
            setString(++i, dto.kommune)
            setString(++i, dto.kommunenummer)
            setString(++i, dto.fylke)
            setString(++i, dto.fylkesnummer)
            setObject(++i, dto.synligISøk, Types.BOOLEAN)
            setTimestamp(++i, Timestamp.from(Instant.now()))
            setString(++i, oppdatertAv)
            setObject(++i, treff.somUuid)
        }.executeUpdate()
    }

    fun hentAlle(): List<Rekrutteringstreff> =
        dataSource.connection.use { c ->
            c.prepareStatement(selectTreff).use { s ->
                s.executeQuery().let { rs ->
                    generateSequence {
                        if (rs.next()) rs.tilRekrutteringstreff() else null
                    }.toList()
                }
            }
        }

    fun hentPubliserteTreffHvorTilTidErPassert(): List<Rekrutteringstreff> =
        dataSource.connection.use { c ->
            c.prepareStatement("$selectTreff WHERE $status = ? AND $tiltid < now()").use { s ->
                s.setObject(1, RekrutteringstreffStatus.PUBLISERT.name)
                s.executeQuery().let { rs ->
                    generateSequence {
                        if (rs.next()) rs.tilRekrutteringstreff() else null
                    }.toList()
                }
            }
        }

    fun hentFullførteOgAvlysteTreffHvorTilTidErPassertMedAngittTid(måneder: Long, dager: Long): List<Rekrutteringstreff> {
        val tidsgrense = ZonedDateTime.now()
            .minusMonths(måneder)
            .minusDays(dager)

        val tidsgrenseSomOffsetDateTime = tidsgrense.toOffsetDateTime()

        return dataSource.connection.use { c ->
            c.prepareStatement("$selectTreff WHERE $status IN (?, ?) AND $tiltid < ?").use { s ->
                var i = 0
                s.setObject(++i, RekrutteringstreffStatus.FULLFØRT.name)
                s.setObject(++i, RekrutteringstreffStatus.AVLYST.name)
                s.setObject(++i, tidsgrenseSomOffsetDateTime)
                s.executeQuery().let { rs ->
                    generateSequence {
                        if (rs.next()) rs.tilRekrutteringstreff() else null
                    }.toList()
                }
            }
        }
    }

    fun hent(treff: TreffId): Rekrutteringstreff? =
        dataSource.connection.use { c -> hent(c, treff) }

    fun hent(c: Connection, treff: TreffId): Rekrutteringstreff? =
        c.prepareStatement("$selectTreff WHERE $id = ?").use { s ->
            s.setObject(1, treff.somUuid)
            s.executeQuery().use { rs -> if (rs.next()) rs.tilRekrutteringstreff() else null }
        }


    fun hentKategori(treff: TreffId): RekrutteringstreffKategori? =
        dataSource.connection.use { c ->
            c.prepareStatement("SELECT kategori FROM $tabellnavn WHERE $id = ?").use { s ->
                s.setObject(1, treff.somUuid)
                s.executeQuery().use { rs ->
                    if (rs.next()) RekrutteringstreffKategori.valueOf(rs.getString(1)) else null
                }
            }
        }

    /**
     * Liste over hendelser for gitt treffId – nyeste først
     */
    fun hentHendelser(treff: TreffId): List<RekrutteringstreffHendelse> =
        dataSource.connection.use { c ->
            c.prepareStatement(
                """
                SELECT  h.id                  AS hendelse_id,
                        h.tidspunkt           AS tidspunkt,
                        h.hendelsestype       AS hendelsestype,
                        h.opprettet_av_aktortype AS aktørtype,
                        h.aktøridentifikasjon AS ident
                FROM    rekrutteringstreff_hendelse h
                JOIN    rekrutteringstreff r ON h.rekrutteringstreff_id = r.rekrutteringstreff_id
                WHERE   r.id = ?
                ORDER BY h.tidspunkt DESC
                """
            ).use { s ->
                s.setObject(1, treff.somUuid)
                s.executeQuery().let { rs ->
                    generateSequence {
                        if (rs.next()) RekrutteringstreffHendelse(
                            id = UUID.fromString(rs.getString("hendelse_id")),
                            tidspunkt = rs.getTimestamp("tidspunkt").toInstant().atOslo(),
                            hendelsestype = RekrutteringstreffHendelsestype.valueOf(rs.getString("hendelsestype")),
                            opprettetAvAktørType = AktørType.valueOf(rs.getString("aktørtype")),
                            aktørIdentifikasjon = rs.getString("ident")
                        ) else null
                    }.toList()
                }
            }
        }

    /**
     * På WorkOp tar hendelsene også med usynlige jobbsøkere, men ikke usynlige som er slettet (WO-14). Synlige som er
     * slettet, vises som på vanlige treff, slik at det går an å se hvem som slettet dem. Fødselsnummeret vises bare
     * for synlige uten adressebeskyttelse, og navnet bare uten adressebeskyttelse. Vanlige treff er uendret.
     */
    private val jobbsøkerVises =
        "(js.er_synlig = TRUE OR (r.kategori = 'WORKOP' AND js.status != 'SLETTET'))"
    private val fødselsnummerVises = "(r.kategori != 'WORKOP' OR (js.er_synlig AND NOT js.sperret))"
    private val jobbsøkerSubjekt = """
        CASE WHEN $fødselsnummerVises THEN js.fodselsnummer END AS subjekt_id,
        CASE WHEN r.kategori != 'WORKOP' OR NOT js.sperret THEN js.fornavn || ' ' || js.etternavn END AS subjekt_navn
    """.trimIndent()

    /** Når jobbsøkeren selv har svart, er aktøren fødselsnummeret, og det skal skjermes på samme måte. */
    private fun jobbsøkerAktør(hendelse: String) = """
        CASE WHEN NOT $fødselsnummerVises
                  AND ($hendelse.opprettet_av_aktortype = '${AktørType.JOBBSØKER.name}' OR $hendelse.aktøridentifikasjon = js.fodselsnummer)
             THEN NULL ELSE $hendelse.aktøridentifikasjon END AS aktøridentifikasjon
    """.trimIndent()

    fun hentAlleHendelser(treff: TreffId): List<FellesHendelseOutboundDto> =
        dataSource.connection.use { c ->
            c.prepareStatement(
                """
            SELECT id, tidspunkt, hendelsestype, opprettet_av_aktortype, aktøridentifikasjon, ressurs, subjekt_id, subjekt_navn, hendelse_data
            FROM (
                SELECT h.id,
                       '${HendelseRessurs.REKRUTTERINGSTREFF.name}' AS ressurs,
                       h.tidspunkt,
                       h.hendelsestype,
                       h.opprettet_av_aktortype,
                       h.aktøridentifikasjon,
                       h.subjekt_id,
                       h.subjekt_navn,
                       NULL::text AS hendelse_data
                FROM   rekrutteringstreff_hendelse h
                JOIN   rekrutteringstreff r ON r.rekrutteringstreff_id = h.rekrutteringstreff_id
                WHERE  r.id = ?

                UNION ALL

                SELECT jh.id,
                       '${HendelseRessurs.JOBBSØKER.name}' AS ressurs,
                       jh.tidspunkt,
                       jh.hendelsestype,
                       jh.opprettet_av_aktortype,
                       ${jobbsøkerAktør("jh")},
                       $jobbsøkerSubjekt,
                       CASE WHEN r.kategori = 'WORKOP' THEN jh.hendelse_data::text END AS hendelse_data
                FROM   jobbsoker_hendelse jh
                JOIN   jobbsoker js        ON js.jobbsoker_id = jh.jobbsoker_id
                JOIN   rekrutteringstreff r ON r.rekrutteringstreff_id = js.rekrutteringstreff_id
                WHERE  r.id = ? AND $jobbsøkerVises

                UNION ALL

                SELECT ah.id,
                       '${HendelseRessurs.ARBEIDSGIVER.name}' AS ressurs,
                       ah.tidspunkt,
                       ah.hendelsestype,
                       ah.opprettet_av_aktortype,
                       ah.aktøridentifikasjon,
                       ag.orgnr AS subjekt_id,
                       ag.orgnavn AS subjekt_navn,
                       NULL::text AS hendelse_data
                FROM   arbeidsgiver_hendelse ah
                JOIN   arbeidsgiver ag      ON ag.arbeidsgiver_id = ah.arbeidsgiver_id
                JOIN   rekrutteringstreff r ON r.rekrutteringstreff_id = ag.rekrutteringstreff_id
                WHERE  r.id = ?

                UNION ALL

                SELECT fh.id,
                       '${HendelseRessurs.FORMIDLING.name}' AS ressurs,
                       fh.tidspunkt,
                       fh.hendelsestype,
                       fh.opprettet_av_aktortype,
                       ${jobbsøkerAktør("fh")},
                       $jobbsøkerSubjekt,
                       NULL::text AS hendelse_data
                FROM   formidling_hendelse fh
                JOIN   formidling f         ON f.formidling_id = fh.formidling_id
                JOIN   jobbsoker js         ON js.jobbsoker_id = f.jobbsoker_id
                JOIN   rekrutteringstreff r ON r.rekrutteringstreff_id = f.rekrutteringstreff_id
                WHERE  r.id = ? AND $jobbsøkerVises
            ) AS union_hendelser
            ORDER BY tidspunkt DESC
            """
            ).use { s ->
                repeat(4) { idx -> s.setObject(idx + 1, treff.somUuid) }
                s.executeQuery().let { rs ->
                    generateSequence {
                        if (rs.next()) {
                            FellesHendelseOutboundDto(
                                id = rs.getString("id"),
                                tidspunkt = rs.getTimestamp("tidspunkt").toInstant().atOslo(),
                                hendelsestype = rs.getString("hendelsestype"),
                                opprettetAvAktørType = rs.getString("opprettet_av_aktortype"),
                                aktørIdentifikasjon = rs.getString("aktøridentifikasjon"),
                                ressurs = HendelseRessurs.valueOf(rs.getString("ressurs")),
                                subjektId = rs.getString("subjekt_id"),
                                subjektNavn = rs.getString("subjekt_navn"),
                                hendelseData = jobbsøkerHendelseData(
                                    rs.getString("ressurs"),
                                    rs.getString("hendelsestype"),
                                    rs.getString("hendelse_data"),
                                ),
                            )
                        } else null
                    }.toList()
                }
            }
        }


    private val hendelsetyperMedDetaljer = setOf(
        JobbsøkerHendelsestype.REGISTRERT_OPPMØTE,
        JobbsøkerHendelsestype.VURDERT,
        JobbsøkerHendelsestype.NOTAT_LAGT_TIL,
        JobbsøkerHendelsestype.NOTAT_FJERNET,
        JobbsøkerHendelsestype.AVTALT_INTERVJU,
        JobbsøkerHendelsestype.AVTALT_INTERVJU_DATO_ENDRET,
        JobbsøkerHendelsestype.JOBBTILBUD_GITT,
        JobbsøkerHendelsestype.ANGRE_JOBBTILBUD_GITT,
    )

    private fun jobbsøkerHendelseData(ressurs: String, hendelsestype: String, json: String?): HendelseDataDto? {
        if (ressurs != HendelseRessurs.JOBBSØKER.name || json == null) return null
        val type = hendelsetyperMedDetaljer.firstOrNull { it.name == hendelsestype } ?: return null
        return parseHendelseData(JacksonConfig.mapper, type, json)
    }

    fun leggTilHendelseForTreff(
        connection: Connection,
        treff: TreffId,
        hendelsestype: RekrutteringstreffHendelsestype,
        ident: String,
        subjektId: String? = null,
        subjektNavn: String? = null,
        hendelseData: String? = null,
    ) {
        val dbId = connection.prepareStatement("SELECT rekrutteringstreff_id FROM $tabellnavn WHERE $id=?")
            .apply { setObject(1, treff.somUuid) }
            .executeQuery()
            .let { rs -> if (rs.next()) rs.getLong(1) else throw NotFoundResponse("Treff med id ${treff.somUuid} finnes ikke") }

        leggTilHendelse(connection, dbId, hendelsestype, AktørType.ARRANGØR, ident, subjektId, subjektNavn, hendelseData)
    }

    fun hentRekrutteringstreffDbId(c: Connection, treff: TreffId): Long {
        return c.prepareStatement("SELECT rekrutteringstreff_id FROM $tabellnavn WHERE $id=?")
            .apply { setObject(1, treff.somUuid) }
            .executeQuery()
            .let { rs ->
                if (rs.next()) rs.getLong(1)
                else throw NotFoundResponse("Treff med id ${treff.somUuid} finnes ikke")
            }
    }

    fun leggTilHendelse(
        c: Connection,
        treffDbId: Long,
        type: RekrutteringstreffHendelsestype,
        aktørType: AktørType,
        ident: String,
        subjektId: String? = null,
        subjektNavn: String? = null,
        hendelseData: String? = null,
    ) {
        c.prepareStatement(
            """
            INSERT INTO rekrutteringstreff_hendelse
                   (id, rekrutteringstreff_id, tidspunkt,
                    hendelsestype, opprettet_av_aktortype, aktøridentifikasjon,
                    subjekt_id, subjekt_navn, hendelse_data)
            VALUES (?, ?, now(), ?, ?, ?, ?, ?, ?::jsonb)
            """
        ).use { s ->
            s.setObject(1, UUID.randomUUID())
            s.setLong(2, treffDbId)
            s.setString(3, type.name)
            s.setString(4, aktørType.name)
            s.setString(5, ident)
            s.setString(6, subjektId)
            s.setString(7, subjektNavn)
            s.setString(8, hendelseData)
            s.executeUpdate()
        }
    }

    fun endreStatus(treffId: TreffId, rekrutteringstreffStatus: RekrutteringstreffStatus) {
        dataSource.connection.use { connection ->
            endreStatus(connection, treffId, rekrutteringstreffStatus)
        }
    }

    fun endreStatus(connection: Connection, treffId: TreffId, rekrutteringstreffStatus: RekrutteringstreffStatus) {
            connection.prepareStatement(
                """
                UPDATE $tabellnavn
                SET $status=?
                WHERE $id=?
                """
            ).apply {
                var i = 0
                setString(++i, rekrutteringstreffStatus.name)
                setObject(++i, treffId.somUuid)
            }.executeUpdate()
    }

    fun endreStatusBatch(connection: Connection, treffIder: List<TreffId>, rekrutteringstreffStatus: RekrutteringstreffStatus): Int {
        if (treffIder.isEmpty()) return 0
        val uuidArray = connection.createArrayOf("uuid", treffIder.map { it.somUuid }.toTypedArray())
        return connection.prepareStatement(
            """
                UPDATE $tabellnavn
                SET $status=?
                WHERE $id=any(?)
                """
        ).use { s ->
            var i = 0
            s.setString(++i, rekrutteringstreffStatus.name)
            s.setArray(++i, uuidArray)
            s.executeUpdate()
        }
    }

    private fun ResultSet.tilRekrutteringstreff() = Rekrutteringstreff(
        id = TreffId(getObject(id, UUID::class.java)),
        tittel = getString(tittel),
        beskrivelse = getString(beskrivelse),
        fraTid = getTimestamp(fratid)?.toInstant()?.atOslo(),
        tilTid = getTimestamp(tiltid)?.toInstant()?.atOslo(),
        svarfrist = getTimestamp(svarfrist)?.toInstant()?.atOslo(),
        gateadresse = getString(gateadresse),
        postnummer = getString(postnummer),
        poststed = getString(poststed),
        kommune = getString(kommune),
        kommunenummer = getString(kommunenummer),
        fylke = getString(fylke),
        fylkesnummer = getString(fylkesnummer),
        kategori = RekrutteringstreffKategori.valueOf(getString(kategori)),
        status = RekrutteringstreffStatus.valueOf(getString(status)),
        opprettetAvPersonNavident = getString(opprettetAvPersonNavident),
        opprettetAvNavkontorEnhetId = getString(opprettetAvKontorEnhetid),
        opprettetAvTidspunkt = getTimestamp(opprettetAvTidspunkt).toInstant().atOslo(),
        eiere = (getArray(eiere).array as Array<*>).map { it.toString() },
        kontorer = (getArray(kontorer).array as Array<*>).map { it.toString() },
        eierOgKontor = JacksonConfig.mapper.readValue(getString("eier_og_kontor")),
        sistEndret = getTimestamp(sistEndret).toInstant().atOslo(),
        sistEndretAv = getString(sistEndretAv) ?: "Ukjent",
        synligISøk = getBoolean(synligISøk)
    )
}
