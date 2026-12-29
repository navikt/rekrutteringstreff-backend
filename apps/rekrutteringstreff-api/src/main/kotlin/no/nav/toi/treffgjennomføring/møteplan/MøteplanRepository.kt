package no.nav.toi.treffgjennomføring.møteplan

import no.nav.toi.arbeidsgiver.ArbeidsgiverTreffId
import no.nav.toi.jobbsoker.PersonTreffId
import no.nav.toi.rekrutteringstreff.TreffId
import no.nav.toi.tilListe
import no.nav.toi.treffgjennomføring.Treffkontekst
import java.sql.Connection
import java.time.LocalTime

class MøteplanRepository {

    /**
     * Sann når treffet har møteoppsett eller lagrede romplasseringer.
     */
    fun harMøteplan(connection: Connection, treffId: TreffId): Boolean {
        val sql = """
            SELECT EXISTS (
                SELECT 1 FROM moteoppsett m
                JOIN treffgjennomforing t ON t.treffgjennomforing_id = m.treffgjennomforing_id
                WHERE t.rekrutteringstreff_id = rt.rekrutteringstreff_id
            ) OR EXISTS (
                SELECT 1 FROM jobbsoker_romtildeling r
                JOIN jobbsoker j ON j.jobbsoker_id = r.jobbsoker_id
                WHERE r.rekrutteringstreff_id = rt.rekrutteringstreff_id AND j.status != 'SLETTET'
            )
            FROM rekrutteringstreff rt WHERE rt.id = ?
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setObject(1, treffId.somUuid)
            stmt.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
        }
    }

    fun hentMøteplan(connection: Connection, treffkontekst: Treffkontekst, oppmøte: List<PersonTreffId>): Møteplan {
        val møteoppsett = hentMøteoppsett(connection, treffkontekst.treffDbId)
        val lagretRom = hentRom(connection, treffkontekst.treffDbId)
        return Møteplan(
            møteoppsett = møteoppsett ?: Møteoppsett.standard(),
            rom = if (møteoppsett == null && lagretRom.isEmpty()) emptyList()
                else normaliserRom(lagretRom, oppmøte, treffkontekst.antallRom),
            arbeidsgiverRekkefølge = hentArbeidsgiverRotasjon(connection, treffkontekst, møteoppsett != null),
            romnavn = hentRomnavn(connection, treffkontekst.treffDbId),
        )
    }

    private fun normaliserRom(rom: List<Rom>, oppmøte: List<PersonTreffId>, antallRom: Int): List<Rom> =
        Romfordeler.oppdaterEtterOppmøte(Romfordeler.normaliser(rom, antallRom), oppmøte)

    fun hentMøteoppsett(connection: Connection, treffDbId: Long): Møteoppsett? {
        val sql = """
            SELECT m.starttidspunkt, m.varighet_min
            FROM moteoppsett m
            JOIN treffgjennomforing t ON t.treffgjennomforing_id = m.treffgjennomforing_id
            WHERE t.rekrutteringstreff_id = ?
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.executeQuery().use { rs ->
                if (rs.next()) Møteoppsett(rs.getTime(1).toLocalTime(), rs.getInt(2)) else null
            }
        }
    }

    private fun hentRom(connection: Connection, treffDbId: Long): List<Rom> {
        val sql = """
            SELECT r.romnummer, j.id::text
            FROM jobbsoker_romtildeling r
            JOIN jobbsoker j ON j.jobbsoker_id = r.jobbsoker_id
            LEFT JOIN deltakernummer d
                ON d.jobbsoker_id = r.jobbsoker_id AND d.rekrutteringstreff_id = r.rekrutteringstreff_id
            WHERE r.rekrutteringstreff_id = ? AND j.status != 'SLETTET'
            ORDER BY r.romnummer, d.deltakernummer NULLS LAST, j.jobbsoker_id
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.executeQuery().use { rs ->
                rs.tilListe { it.getInt(1) to PersonTreffId(it.getString(2)) }
                    .groupBy({ it.first }, { it.second })
                    .map { (romnummer, jobbsøkere) -> Rom(romnummer, jobbsøkere) }
                    .sortedBy { it.romnummer }
            }
        }
    }

    fun hentRomnavn(connection: Connection, treffDbId: Long): Map<Int, String> {
        val sql = """
            SELECT n.romnummer, n.navn
            FROM romnavn n
            JOIN treffgjennomforing t ON t.treffgjennomforing_id = n.treffgjennomforing_id
            WHERE t.rekrutteringstreff_id = ?
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.executeQuery().use { rs -> rs.tilListe { it.getInt(1) to it.getString(2) }.toMap() }
        }
    }

    /** Erstatter alle navnene samlet, så to rom kan bytte navn. */
    fun erstattRomnavn(connection: Connection, treffgjennomføringId: Long, romnavn: Map<Int, String>) {
        connection.prepareStatement("DELETE FROM romnavn WHERE treffgjennomforing_id = ?").use { stmt ->
            stmt.setLong(1, treffgjennomføringId)
            stmt.executeUpdate()
        }
        connection.prepareStatement(
            "INSERT INTO romnavn (treffgjennomforing_id, romnummer, navn) VALUES (?, ?, ?)"
        ).use { stmt ->
            romnavn.forEach { (romnummer, navn) ->
                stmt.setLong(1, treffgjennomføringId)
                stmt.setInt(2, romnummer)
                stmt.setString(3, navn)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    private fun hentArbeidsgiverRotasjon(
        connection: Connection,
        kontekst: Treffkontekst,
        harMøteoppsett: Boolean,
    ): List<ArbeidsgiverRotasjon> {
        val lagret = hentLagretRotasjon(connection, kontekst.treffDbId)
        // Før rotasjonen er startet og møteoppsettet lagret, viser treffet ingen rotasjon.
        if (lagret.isEmpty() && !harMøteoppsett) return emptyList()
        return gjeldendeRotasjon(lagret, kontekst)
    }

    private fun hentLagretRotasjon(connection: Connection, treffDbId: Long): Map<ArbeidsgiverTreffId, Int> {
        val sql = """
            SELECT a.id::text, r.forste_romnummer
            FROM arbeidsgiver_rotasjon r
            JOIN arbeidsgiver a ON a.arbeidsgiver_id = r.arbeidsgiver_id
            WHERE a.rekrutteringstreff_id = ? AND a.status = 'AKTIV'
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.executeQuery().use { rs ->
                rs.tilListe { ArbeidsgiverTreffId(it.getString(1)) to it.getInt(2) }.toMap()
            }
        }
    }

    /**
     * Felles regel for lesing og oppretting. Er de lagrede startrommene gyldige, beholdes de, og
     * arbeidsgivere uten startrom får det laveste ledige romnummeret. Ellers starter arbeidsgiver nr. i i rom i.
     */
    private fun gjeldendeRotasjon(lagret: Map<ArbeidsgiverTreffId, Int>, kontekst: Treffkontekst): List<ArbeidsgiverRotasjon> {
        if (!erGyldigRotasjon(lagret, kontekst)) {
            return kontekst.arbeidsgiverTreffIder.mapIndexed { indeks, arbeidsgiver ->
                ArbeidsgiverRotasjon(arbeidsgiver, førsteRomnummer = indeks + 1)
            }
        }
        val brukteRomnumre = lagret.values.toMutableSet()
        return kontekst.arbeidsgiverTreffIder.map { arbeidsgiver ->
            val romnummer = lagret[arbeidsgiver] ?: generateSequence(1) { it + 1 }.first { it !in brukteRomnumre }
            brukteRomnumre.add(romnummer)
            ArbeidsgiverRotasjon(arbeidsgiver, romnummer)
        }
    }

    /** Lagrede startrom er gyldige når de finnes, er ulike og ligger innenfor rommene treffet har. */
    private fun erGyldigRotasjon(lagret: Map<ArbeidsgiverTreffId, Int>, kontekst: Treffkontekst): Boolean =
        lagret.isNotEmpty() &&
            lagret.values.toSet().size == lagret.size &&
            lagret.values.all { it in 1..kontekst.antallRom }

    /** Sann når treffet har lagrede romplasseringer, uavhengig av møteoppsettet. */
    fun harRomfordeling(connection: Connection, treffDbId: Long): Boolean {
        val sql = """
            SELECT 1 FROM jobbsoker_romtildeling r
            JOIN jobbsoker j ON j.jobbsoker_id = r.jobbsoker_id
            WHERE r.rekrutteringstreff_id = ? AND j.status != 'SLETTET'
            LIMIT 1
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.executeQuery().use { it.next() }
        }
    }

    /**
     * Fordeler de fremmøtte jevnt på rommene og lagrer rotasjonen sammen med rommene, så slettevernet
     * for startrom gjelder med en gang. En lagret rotasjon beholdes, for eksempel når alle oppmøter er
     * angret før møteoppsettet er lagret. Rotasjonen følger samme regel som ved lesing, se [gjeldendeRotasjon].
     */
    fun opprettRomfordeling(connection: Connection, kontekst: Treffkontekst, oppmøte: List<PersonTreffId>) {
        erstattRomfordeling(connection, kontekst, Romfordeler.fordelJevnt(oppmøte, kontekst.antallRom))
        val rotasjon = gjeldendeRotasjon(hentLagretRotasjon(connection, kontekst.treffDbId), kontekst)
        lagreArbeidsgiverRotasjon(connection, rotasjon, kontekst)
    }

    fun lagreMøteplan(connection: Connection, kontekst: Treffkontekst, møteplan: Møteplan) {
        if (møteplan.rom.isEmpty()) return
        erstattRomfordeling(connection, kontekst, møteplan.rom)
        lagreArbeidsgiverRotasjon(connection, møteplan.arbeidsgiverRekkefølge, kontekst)
    }

    /** Personer i rommet arbeidsgiveren starter i. Rommet forsvinner når arbeidsgiveren slettes. */
    fun tellPersonerIStartrom(connection: Connection, arbeidsgiverId: Long, treffDbId: Long): Int =
        connection.prepareStatement(
            """
            SELECT COUNT(*)
            FROM jobbsoker_romtildeling r
            JOIN jobbsoker j ON j.jobbsoker_id = r.jobbsoker_id
            JOIN arbeidsgiver_rotasjon a ON a.forste_romnummer = r.romnummer
            WHERE r.rekrutteringstreff_id = ? AND a.arbeidsgiver_id = ? AND j.status != 'SLETTET'
            """.trimIndent()
        ).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.setLong(2, arbeidsgiverId)
            stmt.executeQuery().use { it.next(); it.getInt(1) }
        }

    fun fjernArbeidsgiverOgKompakter(connection: Connection, arbeidsgiverId: Long, treffDbId: Long) {
        val førsteRomnummer = connection.prepareStatement(
            "DELETE FROM arbeidsgiver_rotasjon WHERE arbeidsgiver_id = ? RETURNING forste_romnummer"
        ).use { stmt ->
            stmt.setLong(1, arbeidsgiverId)
            stmt.executeQuery().use { if (it.next()) it.getInt(1) else null }
        } ?: return

        // Personer i rommet som fjernes, mister plassen. De må plasseres på nytt etterpå.
        connection.prepareStatement(
            "DELETE FROM jobbsoker_romtildeling WHERE rekrutteringstreff_id = ? AND romnummer = ?"
        ).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.setInt(2, førsteRomnummer)
            stmt.executeUpdate()
        }

        connection.prepareStatement(
            "UPDATE jobbsoker_romtildeling SET romnummer = romnummer - 1 WHERE rekrutteringstreff_id = ? AND romnummer > ?"
        ).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.setInt(2, førsteRomnummer)
            stmt.executeUpdate()
        }

        connection.prepareStatement(
            """
            UPDATE arbeidsgiver_rotasjon
            SET forste_romnummer = forste_romnummer - 1
            WHERE arbeidsgiver_id IN (
                SELECT arbeidsgiver_id FROM arbeidsgiver WHERE rekrutteringstreff_id = ?
            ) AND forste_romnummer > ?
            """.trimIndent()
        ).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.setInt(2, førsteRomnummer)
            stmt.executeUpdate()
        }

        fjernRomnavnOgKompakter(connection, førsteRomnummer, treffDbId)
    }

    /** Navnet følger det fysiske rommet når rommene over får nytt nummer. */
    private fun fjernRomnavnOgKompakter(connection: Connection, romnummer: Int, treffDbId: Long) {
        val forTreffet = """
            treffgjennomforing_id = (
                SELECT treffgjennomforing_id FROM treffgjennomforing WHERE rekrutteringstreff_id = ?
            )
        """.trimIndent()
        listOf(
            "DELETE FROM romnavn WHERE $forTreffet AND romnummer = ?",
            "UPDATE romnavn SET romnummer = romnummer - 1 WHERE $forTreffet AND romnummer > ?",
        ).forEach { sql ->
            connection.prepareStatement(sql).use { stmt ->
                stmt.setLong(1, treffDbId)
                stmt.setInt(2, romnummer)
                stmt.executeUpdate()
            }
        }
    }

    fun harMøteoppsett(connection: Connection, treffgjennomføringId: Long): Boolean =
        connection.prepareStatement("SELECT 1 FROM moteoppsett WHERE treffgjennomforing_id = ?").use { stmt ->
            stmt.setLong(1, treffgjennomføringId)
            stmt.executeQuery().use { it.next() }
        }

    fun lagreMøteoppsett(connection: Connection, treffgjennomføringId: Long, møteoppsett: Møteoppsett) {
        val sql = """
            INSERT INTO moteoppsett (treffgjennomforing_id, starttidspunkt, varighet_min)
            VALUES (?, ?, ?)
            ON CONFLICT (treffgjennomforing_id)
            DO UPDATE SET starttidspunkt = EXCLUDED.starttidspunkt, varighet_min = EXCLUDED.varighet_min
        """.trimIndent()
        connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffgjennomføringId)
            stmt.setTime(2, møteoppsett.starttidspunkt.tilSqlTime())
            stmt.setInt(3, møteoppsett.varighetPerMøteMinutter)
            stmt.executeUpdate()
        }
    }

    fun erstattRomfordeling(connection: Connection, kontekst: Treffkontekst, rom: List<Rom>) {
        val treffDbId = kontekst.treffDbId
        connection.prepareStatement("DELETE FROM jobbsoker_romtildeling WHERE rekrutteringstreff_id = ?").use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.executeUpdate()
        }
        val sql = """
            INSERT INTO jobbsoker_romtildeling (rekrutteringstreff_id, jobbsoker_id, romnummer)
            VALUES (?, ?, ?)
        """.trimIndent()
        connection.prepareStatement(sql).use { stmt ->
            rom.forEach { r ->
                r.jobbsøkere.forEach { person ->
                    val jobbsøkerId = kontekst.jobbsøkerId(person) ?: return@forEach
                    stmt.setLong(1, treffDbId)
                    stmt.setLong(2, jobbsøkerId)
                    stmt.setInt(3, r.romnummer)
                    stmt.addBatch()
                }
            }
            stmt.executeBatch()
        }
    }

    fun lagreArbeidsgiverRotasjon(connection: Connection, rotasjoner: List<ArbeidsgiverRotasjon>, kontekst: Treffkontekst) {
        val sql = """
            INSERT INTO arbeidsgiver_rotasjon (arbeidsgiver_id, forste_romnummer)
            VALUES (?, ?)
            ON CONFLICT (arbeidsgiver_id) DO UPDATE SET forste_romnummer = EXCLUDED.forste_romnummer
        """.trimIndent()
        connection.prepareStatement(sql).use { stmt ->
            rotasjoner.forEach { rotasjon ->
                val arbeidsgiverId = kontekst.arbeidsgiverId(rotasjon.arbeidsgiverTreffId) ?: return@forEach
                stmt.setLong(1, arbeidsgiverId)
                stmt.setInt(2, rotasjon.førsteRomnummer)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    fun slettRomForJobbsøker(connection: Connection, jobbsøkerId: Long) {
        connection.prepareStatement("DELETE FROM jobbsoker_romtildeling WHERE jobbsoker_id = ?").use { stmt ->
            stmt.setLong(1, jobbsøkerId)
            stmt.executeUpdate()
        }
    }
}

private fun LocalTime.tilSqlTime(): java.sql.Time = java.sql.Time.valueOf(this)
