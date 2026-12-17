package no.nav.toi.treffgjennomføring.møteplan

import no.nav.toi.jobbsoker.oppmøte.OppmøteRepository
import no.nav.toi.rekrutteringstreff.TreffId
import no.nav.toi.treffgjennomføring.Treffkontekst
import no.nav.toi.treffgjennomføring.TreffkontekstRepository
import no.nav.toi.treffgjennomføring.krevKontekst
import java.sql.Connection

/**
 * Holder lagret romfordeling og rotasjon i takt når fremmøtte eller arbeidsgivere endres.
 *
 * Plasseringer for nye fremmøtte og nye arbeidsgivere beregnes ved lesing. Lagres møteplanen både
 * før og etter en endring, blir beregnede plasseringer faste. Da bytter ingen rom fordi antall rom
 * eller fremmøtte endret seg. Treff uten møteplan hoppes over etter én eksistenssjekk.
 */
class Møteplansynk(
    private val kontekstRepository: TreffkontekstRepository,
    private val møteplanRepository: MøteplanRepository,
    private val oppmøteRepository: OppmøteRepository,
) {

    fun <T> medLagretMøteplan(connection: Connection, treffId: TreffId, endring: () -> T): T {
        if (!møteplanRepository.harMøteplan(connection, treffId)) return endring()
        lagre(connection, treffId)
        return endring().also { lagre(connection, treffId) }
    }

    /**
     * Starter romfordeling og rotasjon på WorkOp-treff med arbeidsgivere når treffet ikke har møteplan
     * ennå, så de fremmøtte får rom med en gang. Når fordelingen finnes, holder [medLagretMøteplan] den i takt.
     */
    fun startRomfordelingVedBehov(connection: Connection, kontekst: Treffkontekst) {
        if (!kontekst.erWorkOp || kontekst.arbeidsgivere.isEmpty()) return
        if (møteplanRepository.harMøteplan(connection, kontekst.treffId)) return
        val oppmøte = oppmøteRepository.hentFremmøtteJobbsøkere(connection, kontekst.treffDbId)
        if (oppmøte.isEmpty()) return
        møteplanRepository.opprettRomfordeling(connection, kontekst, oppmøte)
    }

    /** For endringer som rydder møteplanen selv etterpå, som sletting av en arbeidsgiver. */
    fun lagreFørEndring(connection: Connection, treffId: TreffId) {
        if (møteplanRepository.harMøteplan(connection, treffId)) lagre(connection, treffId)
    }

    /**
     * Plasserer fremmøtte som mistet rommet sitt da en arbeidsgiver ble slettet før møteoppsettet var lagret.
     * De legges i rommet med færrest, i rekkefølge etter deltakernummer. Andre beholder rommet sitt.
     */
    fun plasserFremmøtteUtenRom(connection: Connection, treffId: TreffId) {
        if (møteplanRepository.harMøteplan(connection, treffId)) return lagre(connection, treffId)
        val kontekst = kontekstRepository.krevKontekst(connection, treffId)
        val oppmøte = oppmøteRepository.hentFremmøtteJobbsøkere(connection, kontekst.treffDbId)
        val tommeRom = (1..kontekst.antallRom).map { Rom(it, emptyList()) }
        møteplanRepository.erstattRomfordeling(connection, kontekst, Romfordeler.oppdaterEtterOppmøte(tommeRom, oppmøte))
    }

    private fun lagre(connection: Connection, treffId: TreffId) {
        val kontekst = kontekstRepository.krevKontekst(connection, treffId)
        val oppmøte = oppmøteRepository.hentFremmøtteJobbsøkere(connection, kontekst.treffDbId)
        val møteplan = møteplanRepository.hentMøteplan(connection, kontekst, oppmøte)
        møteplanRepository.lagreMøteplan(connection, kontekst, møteplan)
    }
}
