package no.nav.toi.rekrutteringstreff

import no.nav.toi.jobbsoker.aktivitetskort.AktivitetskortOppdatering
import no.nav.toi.jobbsoker.aktivitetskort.AktivitetskortTreffstatus
import no.nav.toi.jobbsoker.aktivitetskort.Aktivitetskortinvitasjon
import no.nav.toi.jobbsoker.aktivitetskort.RekrutteringstreffSvarOgStatus
import no.nav.toi.rekrutteringstreff.dto.EierOgKontorDto
import no.nav.toi.rekrutteringstreff.dto.RekrutteringstreffDto
import java.time.ZonedDateTime
import java.util.*

class Rekrutteringstreff(
    val id: TreffId,
    val tittel: String,
    val beskrivelse: String?,
    val fraTid: ZonedDateTime?,
    val tilTid: ZonedDateTime?,
    val svarfrist: ZonedDateTime?,
    val gateadresse: String?,
    val postnummer: String?,
    val poststed: String?,
    val kommune: String?,
    val kommunenummer: String?,
    val fylke: String?,
    val fylkesnummer: String?,
    val kategori: RekrutteringstreffKategori,
    val status: RekrutteringstreffStatus,
    val opprettetAvPersonNavident: String,
    val opprettetAvNavkontorEnhetId: String,
    val opprettetAvTidspunkt: ZonedDateTime,
    val eiere: List<String>,
    val kontorer: List<String>,
    val eierOgKontor: List<EierOgKontorDto>,
    val sistEndret: ZonedDateTime,
    val sistEndretAv: String,
    val synligISøk: Boolean,
) {
    fun tilRekrutteringstreffDto(antallArbeidsgivere: Int, antallJobbsøkere: Int, antallJobbsøkereSvartJa: Int, antallJobbsøkereFåttJobb: Int) = RekrutteringstreffDto(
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
        status = status,
        kategori = kategori,
        opprettetAvPersonNavident = opprettetAvPersonNavident,
        opprettetAvNavkontorEnhetId = opprettetAvNavkontorEnhetId,
        opprettetAvTidspunkt = opprettetAvTidspunkt,
        id = id.somUuid,
        antallArbeidsgivere = antallArbeidsgivere,
        antallJobbsøkere = antallJobbsøkere,
        antallJobbsøkereSvartJa = antallJobbsøkereSvartJa,
        antallJobbsøkereFåttJobb = antallJobbsøkereFåttJobb,
        eierOgKontor = eierOgKontor,
        sistEndret = sistEndret,
        sistEndretAv = sistEndretAv,
        synligISøk = synligISøk
    )
    fun aktivitetskortInvitasjonFor(fnr: String, hendelseId: UUID, avsenderNavident: String?) = Aktivitetskortinvitasjon.opprett(
        fnr = fnr,
        rekrutteringstreffId = id,
        hendelseId = hendelseId,
        kategori = kategori,
        tittel = tittel,
        fraTid = fraTid,
        tilTid = tilTid,
        opprettetAv = avsenderNavident ?: opprettetAvPersonNavident,
        opprettetTidspunkt = opprettetAvTidspunkt,
        gateadresse = gateadresse,
        postnummer = postnummer,
        poststed = poststed,
        svarfrist = svarfrist
    )
    fun aktivitetskortSvarOgStatusFor(
        fnr: String,
        hendelseId: UUID,
        endretAvPersonbruker: Boolean,
        svar: Boolean? = null,
        treffstatus: AktivitetskortTreffstatus? = null,
        endretAv: String? = null,
    ) = RekrutteringstreffSvarOgStatus(
        fnr = fnr,
        rekrutteringstreffId = id,
        endretAv = endretAv ?: if (endretAvPersonbruker) fnr else opprettetAvPersonNavident,
        endretAvPersonbruker = endretAvPersonbruker,
        hendelseId = hendelseId,
        kategori = kategori,
        svar = svar,
        treffstatus = treffstatus,
    )

    fun aktivitetskortOppdateringFor(
        fnr: String,
        hendelseId: UUID,
        avsenderNavident: String?,
        endredeFelter: List<Endringsfelttype>? = null
    ) = AktivitetskortOppdatering(
        fnr = fnr,
        rekrutteringstreffId = id,
        hendelseId = hendelseId,
        kategori = kategori,
        tittel = tittel,
        fraTid = fraTid!!,
        tilTid = tilTid!!,
        gateadresse = gateadresse!!,
        postnummer = postnummer!!,
        poststed = poststed!!,
        endretAv = avsenderNavident,
        endredeFelter = endredeFelter
    )
}

data class TreffId(private val id: UUID) {
    companion object {
        fun erGyldigId(uuid: String): Boolean {
            return try {
                UUID.fromString(uuid)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
        }
    }

    constructor(uuid: String) : this(UUID.fromString(uuid))

    val somUuid = id
    val somString = id.toString()
    override fun toString() = somString

}
