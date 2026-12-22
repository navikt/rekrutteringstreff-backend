package no.nav.toi.treffgjennomføring.møteplan

import io.javalin.http.BadRequestResponse
import no.nav.toi.treffgjennomføring.dto.MøteoppsettRequestDto
import no.nav.toi.treffgjennomføring.dto.RomnavnRequestDto
import java.text.Normalizer
import java.time.LocalTime

object MøteplanValidering {

    private const val MAKS_LENGDE_ROMNAVN = 30
    private val KLOKKESLETT = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    private val MELLOMROM = Regex("\\p{Zs}+")
    private val UGYLDIGE_TEGNTYPER = setOf(
        CharCategory.CONTROL,
        CharCategory.LINE_SEPARATOR,
        CharCategory.PARAGRAPH_SEPARATOR,
    )

    fun møteoppsett(dto: MøteoppsettRequestDto): Møteoppsett {
        if (!KLOKKESLETT.matches(dto.starttidspunkt)) {
            throw BadRequestResponse("starttidspunkt må være på formatet HH:mm i 24-timers format")
        }
        if (dto.varighetPerMøteMinutter < 1) {
            throw BadRequestResponse("varighetPerMøteMinutter må være minst 1")
        }
        return Møteoppsett(LocalTime.parse(dto.starttidspunkt), dto.varighetPerMøteMinutter)
    }

    /**
     * Gir bare rommene som har eget navn. Navnene er fritekst, så feilmeldingene gjengir dem ikke.
     */
    fun romnavn(dto: RomnavnRequestDto, antallRom: Int): Map<Int, String> {
        val rom = dto.romnavn.filterNotNull()
        if (rom.size != dto.romnavn.size || rom.map { it.romnummer }.sorted() != (1..antallRom).toList()) {
            throw BadRequestResponse("romnavn må inneholde alle rom fra 1 til $antallRom, hvert rom én gang")
        }
        val egneNavn = rom.mapNotNull { (romnummer, navn) ->
            egetRomnavn(romnummer, navn)?.let { romnummer to it }
        }.toMap()

        val visteNavn = (1..antallRom).map { (egneNavn[it] ?: standardnavn(it)).lowercase() }
        if (visteNavn.toSet().size != antallRom) {
            throw BadRequestResponse("To rom kan ikke ha samme navn")
        }
        return egneNavn
    }

    /** Null når rommet skal vises med standardnavnet, så navnet følger romnummeret hvis det endres. */
    private fun egetRomnavn(romnummer: Int, navn: String?): String? {
        // NFC gir «å» samme form enten den er skrevet som ett tegn eller som «a» med løst ringtegn.
        // Gjentatte og harde mellomrom vises som ett vanlig mellomrom, så de lagres også slik.
        val trimmet = Normalizer.normalize(navn.orEmpty(), Normalizer.Form.NFC).replace(MELLOMROM, " ").trim()
        if (trimmet.length > MAKS_LENGDE_ROMNAVN) {
            throw BadRequestResponse("Navnet på rom $romnummer kan ikke være lengre enn $MAKS_LENGDE_ROMNAVN tegn")
        }
        if (trimmet.any { it.category in UGYLDIGE_TEGNTYPER }) {
            throw BadRequestResponse("Navnet på rom $romnummer kan ikke ha linjeskift eller kontrolltegn")
        }
        return trimmet.takeUnless { it.isEmpty() || it.equals(standardnavn(romnummer), ignoreCase = true) }
    }

    private fun standardnavn(romnummer: Int) = "Rom $romnummer"
}
