package cl.faro.vehicle

/**
 * Decodificación offline del VIN: fabricante (WMI), región, año modelo y dígito verificador.
 * La cilindrada y el tipo de motor no se pueden obtener del VIN sin una base de datos del fabricante,
 * por eso la app propone valores y el usuario los confirma una sola vez.
 */
object VinDecoder {

    data class VinInfo(
        val vin: String,
        val valid: Boolean,
        val wmi: String,
        val make: String,
        val family: BrandFamily,
        val tier: BrandTier,
        val region: String,
        val year: Int?,
        val checkDigitOk: Boolean?,
        val problems: List<String>,
    )

    private const val YEAR_CODES = "ABCDEFGHJKLMNPRSTVWXY123456789"

    private data class Maker(val name: String, val family: BrandFamily)

    // WMI de 3 caracteres (prioridad) y de 2 caracteres (respaldo). Enfocado en marcas comunes en Chile.
    private val wmi3 = mapOf(
        // Chevrolet / GM
        "KL1" to Maker("Chevrolet", BrandFamily.GM), "KL8" to Maker("Chevrolet", BrandFamily.GM),
        "KLA" to Maker("Chevrolet", BrandFamily.GM), "9BG" to Maker("Chevrolet", BrandFamily.GM),
        "8AG" to Maker("Chevrolet", BrandFamily.GM), "3G1" to Maker("Chevrolet", BrandFamily.GM),
        "1G1" to Maker("Chevrolet", BrandFamily.GM), "1GC" to Maker("Chevrolet", BrandFamily.GM),
        "LSG" to Maker("Chevrolet", BrandFamily.GM),
        // Hyundai / Kia
        "KMH" to Maker("Hyundai", BrandFamily.HYUNDAI_KIA), "KMF" to Maker("Hyundai", BrandFamily.HYUNDAI_KIA),
        "MAL" to Maker("Hyundai", BrandFamily.HYUNDAI_KIA), "5NP" to Maker("Hyundai", BrandFamily.HYUNDAI_KIA),
        "5NM" to Maker("Hyundai", BrandFamily.HYUNDAI_KIA), "TMA" to Maker("Hyundai", BrandFamily.HYUNDAI_KIA),
        "KNA" to Maker("Kia", BrandFamily.HYUNDAI_KIA), "KND" to Maker("Kia", BrandFamily.HYUNDAI_KIA),
        "KNE" to Maker("Kia", BrandFamily.HYUNDAI_KIA), "KNC" to Maker("Kia", BrandFamily.HYUNDAI_KIA),
        "5XY" to Maker("Kia", BrandFamily.HYUNDAI_KIA), "U5Y" to Maker("Kia", BrandFamily.HYUNDAI_KIA),
        // Toyota / Lexus
        "JTH" to Maker("Lexus", BrandFamily.TOYOTA), "JTJ" to Maker("Lexus", BrandFamily.TOYOTA),
        "MR0" to Maker("Toyota", BrandFamily.TOYOTA), "MR1" to Maker("Toyota", BrandFamily.TOYOTA),
        "MR2" to Maker("Toyota", BrandFamily.TOYOTA), "8AJ" to Maker("Toyota", BrandFamily.TOYOTA),
        "9BR" to Maker("Toyota", BrandFamily.TOYOTA), "AHT" to Maker("Toyota", BrandFamily.TOYOTA),
        "2T1" to Maker("Toyota", BrandFamily.TOYOTA), "4T1" to Maker("Toyota", BrandFamily.TOYOTA),
        "5TD" to Maker("Toyota", BrandFamily.TOYOTA), "5TF" to Maker("Toyota", BrandFamily.TOYOTA),
        "SB1" to Maker("Toyota", BrandFamily.TOYOTA), "NMT" to Maker("Toyota", BrandFamily.TOYOTA),
        // Nissan / Infiniti
        "JNK" to Maker("Infiniti", BrandFamily.NISSAN), "3N1" to Maker("Nissan", BrandFamily.NISSAN),
        "3N6" to Maker("Nissan", BrandFamily.NISSAN), "1N4" to Maker("Nissan", BrandFamily.NISSAN),
        "5N1" to Maker("Nissan", BrandFamily.NISSAN), "94D" to Maker("Nissan", BrandFamily.NISSAN),
        "VSK" to Maker("Nissan", BrandFamily.NISSAN), "SJN" to Maker("Nissan", BrandFamily.NISSAN),
        "MNT" to Maker("Nissan", BrandFamily.NISSAN),
        // Suzuki, Mazda, Mitsubishi, Subaru, Honda
        "MA3" to Maker("Suzuki", BrandFamily.SUZUKI), "TSM" to Maker("Suzuki", BrandFamily.SUZUKI),
        "MBH" to Maker("Suzuki", BrandFamily.SUZUKI),
        "MM0" to Maker("Mazda", BrandFamily.MAZDA), "MM7" to Maker("Mazda", BrandFamily.MAZDA),
        "MMB" to Maker("Mitsubishi", BrandFamily.MITSUBISHI), "MMT" to Maker("Mitsubishi", BrandFamily.MITSUBISHI),
        "JMB" to Maker("Mitsubishi", BrandFamily.MITSUBISHI), "JMY" to Maker("Mitsubishi", BrandFamily.MITSUBISHI),
        "JA3" to Maker("Mitsubishi", BrandFamily.MITSUBISHI), "JA4" to Maker("Mitsubishi", BrandFamily.MITSUBISHI),
        "JA7" to Maker("Mitsubishi", BrandFamily.MITSUBISHI),
        "JM1" to Maker("Mazda", BrandFamily.MAZDA), "JM3" to Maker("Mazda", BrandFamily.MAZDA),
        "JM6" to Maker("Mazda", BrandFamily.MAZDA), "JM7" to Maker("Mazda", BrandFamily.MAZDA), "JMZ" to Maker("Mazda", BrandFamily.MAZDA),
        "4S3" to Maker("Subaru", BrandFamily.SUBARU), "4S4" to Maker("Subaru", BrandFamily.SUBARU),
        "1HG" to Maker("Honda", BrandFamily.HONDA), "2HG" to Maker("Honda", BrandFamily.HONDA),
        "5FN" to Maker("Honda", BrandFamily.HONDA), "5J6" to Maker("Honda", BrandFamily.HONDA),
        "93H" to Maker("Honda", BrandFamily.HONDA), "MRH" to Maker("Honda", BrandFamily.HONDA),
        "SHH" to Maker("Honda", BrandFamily.HONDA), "SHS" to Maker("Honda", BrandFamily.HONDA),
        // Europeos
        "WVW" to Maker("Volkswagen", BrandFamily.VAG), "WV1" to Maker("Volkswagen", BrandFamily.VAG),
        "WV2" to Maker("Volkswagen", BrandFamily.VAG), "WVG" to Maker("Volkswagen", BrandFamily.VAG),
        "9BW" to Maker("Volkswagen", BrandFamily.VAG), "8AW" to Maker("Volkswagen", BrandFamily.VAG),
        "3VW" to Maker("Volkswagen", BrandFamily.VAG), "1VW" to Maker("Volkswagen", BrandFamily.VAG),
        "WAU" to Maker("Audi", BrandFamily.VAG), "WA1" to Maker("Audi", BrandFamily.VAG),
        "TRU" to Maker("Audi", BrandFamily.VAG), "TMB" to Maker("Skoda", BrandFamily.VAG),
        "VSS" to Maker("Seat", BrandFamily.VAG), "WP0" to Maker("Porsche", BrandFamily.PORSCHE),
        "WP1" to Maker("Porsche", BrandFamily.PORSCHE),
        "WBA" to Maker("BMW", BrandFamily.BMW_MINI), "WBS" to Maker("BMW", BrandFamily.BMW_MINI),
        "WBX" to Maker("BMW", BrandFamily.BMW_MINI), "WBY" to Maker("BMW", BrandFamily.BMW_MINI),
        "5UX" to Maker("BMW", BrandFamily.BMW_MINI), "WMW" to Maker("Mini", BrandFamily.BMW_MINI),
        "WDB" to Maker("Mercedes-Benz", BrandFamily.MERCEDES), "WDD" to Maker("Mercedes-Benz", BrandFamily.MERCEDES),
        "WDC" to Maker("Mercedes-Benz", BrandFamily.MERCEDES), "W1K" to Maker("Mercedes-Benz", BrandFamily.MERCEDES),
        "W1N" to Maker("Mercedes-Benz", BrandFamily.MERCEDES), "W1V" to Maker("Mercedes-Benz", BrandFamily.MERCEDES),
        "WDF" to Maker("Mercedes-Benz", BrandFamily.MERCEDES),
        "YV1" to Maker("Volvo", BrandFamily.VOLVO), "YV4" to Maker("Volvo", BrandFamily.VOLVO),
        "SAL" to Maker("Land Rover", BrandFamily.JLR), "SAJ" to Maker("Jaguar", BrandFamily.JLR),
        "VF3" to Maker("Peugeot", BrandFamily.STELLANTIS), "8AD" to Maker("Peugeot", BrandFamily.STELLANTIS),
        "VF7" to Maker("Citroën", BrandFamily.STELLANTIS), "8BC" to Maker("Citroën", BrandFamily.STELLANTIS),
        "VR3" to Maker("Peugeot", BrandFamily.STELLANTIS), "VR7" to Maker("Citroën", BrandFamily.STELLANTIS),
        "VR1" to Maker("DS", BrandFamily.STELLANTIS), "W0L" to Maker("Opel", BrandFamily.STELLANTIS),
        "W0V" to Maker("Opel", BrandFamily.STELLANTIS),
        "VF1" to Maker("Renault", BrandFamily.RENAULT), "93Y" to Maker("Renault", BrandFamily.RENAULT),
        "8A1" to Maker("Renault", BrandFamily.RENAULT), "VF6" to Maker("Renault", BrandFamily.RENAULT),
        "UU1" to Maker("Dacia", BrandFamily.RENAULT), "KNM" to Maker("Renault Samsung", BrandFamily.RENAULT),
        "ZFA" to Maker("Fiat", BrandFamily.FIAT), "9BD" to Maker("Fiat", BrandFamily.FIAT),
        "8AP" to Maker("Fiat", BrandFamily.FIAT), "ZAR" to Maker("Alfa Romeo", BrandFamily.FIAT),
        "ZAC" to Maker("Jeep", BrandFamily.STELLANTIS), "1C4" to Maker("Jeep", BrandFamily.STELLANTIS),
        "1J4" to Maker("Jeep", BrandFamily.STELLANTIS), "1C6" to Maker("RAM", BrandFamily.STELLANTIS),
        "3C6" to Maker("RAM", BrandFamily.STELLANTIS), "1C3" to Maker("Chrysler", BrandFamily.STELLANTIS),
        "2C3" to Maker("Dodge", BrandFamily.STELLANTIS), "3D7" to Maker("RAM", BrandFamily.STELLANTIS),
        // Ford
        "1FA" to Maker("Ford", BrandFamily.FORD), "1FM" to Maker("Ford", BrandFamily.FORD),
        "1FT" to Maker("Ford", BrandFamily.FORD), "3FA" to Maker("Ford", BrandFamily.FORD),
        "WF0" to Maker("Ford", BrandFamily.FORD), "9BF" to Maker("Ford", BrandFamily.FORD),
        "8AF" to Maker("Ford", BrandFamily.FORD), "MPB" to Maker("Ford", BrandFamily.FORD),
        "MAJ" to Maker("Ford", BrandFamily.FORD), "AFA" to Maker("Ford", BrandFamily.FORD),
        // Chinas
        "LVV" to Maker("Chery", BrandFamily.CHINESE), "LVT" to Maker("Chery", BrandFamily.CHINESE),
        "LGW" to Maker("Great Wall / Haval", BrandFamily.CHINESE), "LJ1" to Maker("JAC", BrandFamily.CHINESE),
        "LSJ" to Maker("MG", BrandFamily.CHINESE), "LS5" to Maker("Changan", BrandFamily.CHINESE),
        "LS4" to Maker("Changan", BrandFamily.CHINESE), "L6T" to Maker("Geely", BrandFamily.CHINESE),
        "LB3" to Maker("Geely", BrandFamily.CHINESE), "LGX" to Maker("BYD", BrandFamily.CHINESE),
        "LC0" to Maker("BYD", BrandFamily.CHINESE), "LVZ" to Maker("DFSK", BrandFamily.CHINESE),
        "LSF" to Maker("Maxus", BrandFamily.CHINESE), "LRW" to Maker("Tesla", BrandFamily.TESLA),
        // Otros
        "KPT" to Maker("SsangYong / KGM", BrandFamily.KGM), "MA1" to Maker("Mahindra", BrandFamily.OTHER),
        "MAT" to Maker("Tata", BrandFamily.OTHER), "5YJ" to Maker("Tesla", BrandFamily.TESLA),
        "7SA" to Maker("Tesla", BrandFamily.TESLA), "JAA" to Maker("Isuzu", BrandFamily.OTHER),
        "MPA" to Maker("Isuzu", BrandFamily.OTHER),
    )

    private val wmi2 = mapOf(
        "JT" to Maker("Toyota", BrandFamily.TOYOTA), "JN" to Maker("Nissan", BrandFamily.NISSAN),
        "JH" to Maker("Honda", BrandFamily.HONDA), "JM" to Maker("Mazda", BrandFamily.MAZDA),
        "JS" to Maker("Suzuki", BrandFamily.SUZUKI), "JA" to Maker("Mitsubishi", BrandFamily.MITSUBISHI),
        "JF" to Maker("Subaru", BrandFamily.SUBARU),
        "KM" to Maker("Hyundai", BrandFamily.HYUNDAI_KIA), "KN" to Maker("Kia", BrandFamily.HYUNDAI_KIA),
        "WB" to Maker("BMW", BrandFamily.BMW_MINI), "WD" to Maker("Mercedes-Benz", BrandFamily.MERCEDES),
        "WV" to Maker("Volkswagen", BrandFamily.VAG), "WA" to Maker("Audi", BrandFamily.VAG),
        "VF" to Maker("Grupo francés (PSA/Renault)", BrandFamily.STELLANTIS), "ZF" to Maker("Fiat", BrandFamily.FIAT),
    )

    fun decode(rawVin: String, currentYear: Int): VinInfo {
        val vin = rawVin.trim().uppercase().replace(" ", "").replace("-", "")
        val problems = mutableListOf<String>()
        if (vin.length != 17) problems += "El VIN debe tener 17 caracteres (tiene ${vin.length})."
        if (vin.any { it == 'I' || it == 'O' || it == 'Q' }) problems += "El VIN no puede contener las letras I, O ni Q."
        if (!vin.all { it.isLetterOrDigit() }) problems += "El VIN solo puede tener letras y números."
        val valid = problems.isEmpty()
        val wmi = vin.take(3)
        val maker = wmi3[wmi] ?: wmi2[vin.take(2)]
        val family = maker?.family ?: BrandFamily.OTHER
        return VinInfo(
            vin = vin,
            valid = valid,
            wmi = wmi,
            make = maker?.name ?: "Fabricante no identificado",
            family = family,
            tier = tierFor(family),
            region = if (vin.isNotEmpty()) regionOf(vin[0]) else "",
            year = if (vin.length == 17) decodeYear(vin, currentYear) else null,
            checkDigitOk = if (valid) checkDigitOk(vin) else null,
            problems = problems,
        )
    }

    /** Familia de fabricante desde el nombre de la marca (padrón / catálogo): "Mitsubishi" → MITSUBISHI. */
    fun familyForMake(make: String): BrandFamily? {
        val k = make.uppercase().replace(Regex("[^A-Z]"), "")
        if (k.isEmpty()) return null
        val makers = (wmi3.values + wmi2.values).filter { it.family != BrandFamily.OTHER }
        makers.firstOrNull { it.name.uppercase().replace(Regex("[^A-Z]"), "") == k }?.let { return it.family }
        return makers.firstOrNull { val n = it.name.uppercase().replace(Regex("[^A-Z]"), ""); n.length >= 3 && (k.startsWith(n) || n.startsWith(k)) }?.family
    }

    fun tierFor(family: BrandFamily): BrandTier = when (family) {
        BrandFamily.CHINESE, BrandFamily.SUZUKI -> BrandTier.ECONOMY
        BrandFamily.VAG, BrandFamily.STELLANTIS, BrandFamily.RENAULT, BrandFamily.FIAT -> BrandTier.EURO
        BrandFamily.BMW_MINI, BrandFamily.MERCEDES, BrandFamily.VOLVO, BrandFamily.JLR,
        BrandFamily.PORSCHE, BrandFamily.TESLA -> BrandTier.PREMIUM
        else -> BrandTier.STANDARD
    }

    fun decodeYear(vin: String, currentYear: Int): Int? {
        val idx = YEAR_CODES.indexOf(vin[9])
        if (idx < 0) return null
        val northAmerica = vin[0] in '1'..'5'
        if (northAmerica) return if (vin[6].isLetter()) 2010 + idx else 1980 + idx
        return listOf(1980 + idx, 2010 + idx, 2040 + idx).filter { it <= currentYear + 1 }.maxOrNull()
    }

    /** El dígito verificador (posición 9) es obligatorio en Norteamérica; en otros mercados es opcional. */
    fun checkDigitOk(vin: String): Boolean {
        val weights = intArrayOf(8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2)
        var sum = 0
        for (i in 0 until 17) sum += transliterate(vin[i]) * weights[i]
        val r = sum % 11
        val expected = if (r == 10) 'X' else ('0' + r)
        return vin[8] == expected
    }

    private fun transliterate(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        'A', 'J' -> 1; 'B', 'K', 'S' -> 2; 'C', 'L', 'T' -> 3; 'D', 'M', 'U' -> 4
        'E', 'N', 'V' -> 5; 'F', 'W' -> 6; 'G', 'P', 'X' -> 7; 'H', 'Y' -> 8; 'R', 'Z' -> 9
        else -> 0
    }

    private fun regionOf(c: Char): String = when (c) {
        in 'A'..'H' -> "África"
        in 'J'..'R' -> "Asia"
        in 'S'..'Z' -> "Europa"
        in '1'..'5' -> "Norteamérica"
        '6', '7' -> "Oceanía"
        '8', '9' -> "Sudamérica"
        else -> ""
    }

    /** Construye un perfil a partir del VIN, conservando lo que el usuario ya confirmó si es el mismo auto. */
    fun toProfile(info: VinInfo, previous: VehicleProfile?): VehicleProfile {
        val same = previous != null && previous.vin == info.vin
        val base = if (same) previous!! else VehicleProfile()
        return base.copy(
            vin = info.vin,
            make = if (same && base.userConfirmed) base.make else info.make,
            year = if (same && base.userConfirmed && base.year > 0) base.year else (info.year ?: base.year),
            region = info.region,
            family = info.family,
            tier = info.tier,
        )
    }
}
