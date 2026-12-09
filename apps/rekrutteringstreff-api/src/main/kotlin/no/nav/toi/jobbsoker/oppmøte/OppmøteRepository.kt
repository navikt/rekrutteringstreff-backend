package no.nav.toi.jobbsoker.oppmøte

import no.nav.toi.JobbsøkerHendelsestype
import no.nav.toi.jobbsoker.JobbsøkerStatus
import no.nav.toi.jobbsoker.PersonTreffId
import no.nav.toi.tilListe
import java.sql.Connection

data class Deltakernummer(val personTreffId: PersonTreffId, val deltakernummer: Int)

class OppmøteRepository {

    fun erFremmøtt(connection: Connection, jobbsøkerId: Long): Boolean {
        val sql = """
            SELECT j.status != ?
              AND (
                  SELECT jh.hendelsestype
                  FROM jobbsoker_hendelse jh
                  WHERE jh.jobbsoker_id = j.jobbsoker_id
                    AND jh.hendelsestype IN (?, ?)
                  ORDER BY jh.tidspunkt DESC, jh.jobbsoker_hendelse_id DESC
                  LIMIT 1
              ) = ?
            FROM jobbsoker j
            WHERE j.jobbsoker_id = ?
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setString(1, JobbsøkerStatus.SLETTET.name)
            stmt.setString(2, JobbsøkerHendelsestype.REGISTRERT_OPPMØTE.name)
            stmt.setString(3, JobbsøkerHendelsestype.REGISTRERT_OPPMØTE_FJERNET.name)
            stmt.setString(4, JobbsøkerHendelsestype.REGISTRERT_OPPMØTE.name)
            stmt.setLong(5, jobbsøkerId)
            stmt.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
        }
    }

    fun hentFremmøtteJobbsøkere(connection: Connection, treffDbId: Long): List<PersonTreffId> {
        val sql = """
            SELECT j.id::text
            FROM jobbsoker j
            LEFT JOIN deltakernummer d
                ON d.jobbsoker_id = j.jobbsoker_id AND d.rekrutteringstreff_id = j.rekrutteringstreff_id
            WHERE j.rekrutteringstreff_id = ?
              AND j.status != ?
              AND (
                  SELECT jh.hendelsestype
                  FROM jobbsoker_hendelse jh
                  WHERE jh.jobbsoker_id = j.jobbsoker_id
                    AND jh.hendelsestype IN (?, ?)
                  ORDER BY jh.tidspunkt DESC, jh.jobbsoker_hendelse_id DESC
                  LIMIT 1
              ) = ?
            ORDER BY d.deltakernummer NULLS LAST, j.jobbsoker_id
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.setString(2, JobbsøkerStatus.SLETTET.name)
            stmt.setString(3, JobbsøkerHendelsestype.REGISTRERT_OPPMØTE.name)
            stmt.setString(4, JobbsøkerHendelsestype.REGISTRERT_OPPMØTE_FJERNET.name)
            stmt.setString(5, JobbsøkerHendelsestype.REGISTRERT_OPPMØTE.name)
            stmt.executeQuery().use { rs -> rs.tilListe { PersonTreffId(it.getString(1)) } }
        }
    }

    fun hentDeltakernumre(connection: Connection, treffDbId: Long): List<Deltakernummer> {
        val sql = """
            SELECT j.id::text, d.deltakernummer
            FROM deltakernummer d
            JOIN jobbsoker j ON j.jobbsoker_id = d.jobbsoker_id
            WHERE d.rekrutteringstreff_id = ? AND j.status != 'SLETTET'
            ORDER BY d.deltakernummer
        """.trimIndent()
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.executeQuery().use { rs ->
                rs.tilListe { Deltakernummer(PersonTreffId(it.getString(1)), it.getInt(2)) }
            }
        }
    }

    /**
     * Gir jobbsøkeren det laveste ledige nummeret i treffet. Et nummer blir ledig når oppmøtet
     * fjernes, se [frigiDeltakernummer]. Har jobbsøkeren allerede et nummer, beholdes det.
     * Må kalles under trefflåsen, ellers kan to samtidige registreringer velge samme nummer.
     */
    fun tildelDeltakernummer(connection: Connection, treffDbId: Long, jobbsøkerId: Long): Int {
        val sql = """
            INSERT INTO deltakernummer (rekrutteringstreff_id, jobbsoker_id, deltakernummer)
            SELECT ?, ?, MIN(kandidat.nummer)
            FROM generate_series(
                1,
                (SELECT COALESCE(MAX(deltakernummer), 0) + 1 FROM deltakernummer WHERE rekrutteringstreff_id = ?)
            ) AS kandidat(nummer)
            WHERE NOT EXISTS (
                SELECT 1 FROM deltakernummer d
                WHERE d.rekrutteringstreff_id = ? AND d.deltakernummer = kandidat.nummer
            )
            ON CONFLICT (rekrutteringstreff_id, jobbsoker_id) DO NOTHING
            RETURNING deltakernummer
        """.trimIndent()
        val nytt = connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.setLong(2, jobbsøkerId)
            stmt.setLong(3, treffDbId)
            stmt.setLong(4, treffDbId)
            stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else null }
        }
        return nytt ?: hentDeltakernummerFor(connection, treffDbId, jobbsøkerId)
    }

    /** Gjør nummeret ledig igjen når oppmøtet fjernes. Neste som registreres, kan få det. */
    fun frigiDeltakernummer(connection: Connection, jobbsøkerId: Long) {
        connection.prepareStatement("DELETE FROM deltakernummer WHERE jobbsoker_id = ?").use { stmt ->
            stmt.setLong(1, jobbsøkerId)
            stmt.executeUpdate()
        }
    }

    private fun hentDeltakernummerFor(connection: Connection, treffDbId: Long, jobbsøkerId: Long): Int {
        val sql = "SELECT deltakernummer FROM deltakernummer WHERE rekrutteringstreff_id = ? AND jobbsoker_id = ?"
        return connection.prepareStatement(sql).use { stmt ->
            stmt.setLong(1, treffDbId)
            stmt.setLong(2, jobbsøkerId)
            stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }
    }
}
