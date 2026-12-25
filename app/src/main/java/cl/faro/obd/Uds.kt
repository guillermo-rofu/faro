package cl.faro.obd

/** Una computadora (módulo) del auto encontrada en el escaneo. */
data class EcuModule(
    val requestId: Int,
    val responseId: Int,
    val name: String?,          // nombre que entrega el propio módulo (DID F197), si lo entrega
    val partNumber: String?,
    val software: String?,
    val protocol: String,       // UDS | KWP2000
    val dtcs: List<ModuleDtc>?, // null = no se pudieron leer
    val note: String = "",
) {
    val address: String get() = "%03X".format(requestId)
    /** Nombre para mostrar: el del módulo o uno deducido de su dirección y de sus códigos. */
    val displayName: String get() = name?.takeIf { it.length >= 3 } ?: Uds.guessName(requestId, dtcs)
    val activeDtcs: List<ModuleDtc> get() = dtcs.orEmpty().filter { it.confirmed || it.pending || it.failingNow }
}

/** Código de falla de un módulo (formato de 3 bytes: código + tipo de falla). */
data class ModuleDtc(val code: String, val ftb: Int, val status: Int) {
    val full: String get() = if (ftb == 0) code else "%s-%02X".format(code, ftb)
    val failingNow: Boolean get() = status and 0x01 != 0
    val pending: Boolean get() = status and 0x04 != 0
    val confirmed: Boolean get() = status and 0x08 != 0
    val warningLamp: Boolean get() = status and 0x80 != 0
    val statusLabel: String get() = when {
        failingNow && confirmed -> "Activo"
        confirmed -> "Confirmado"
        pending -> "Pendiente"
        else -> "Histórico"
    }
    val description: String get() = Uds.describe(code, ftb)
}

/** ISO 14229 (UDS) y KWP2000: parsers y textos. Solo lectura. */
object Uds {

    /** ¿Hay respuesta positiva (sid + 0x40) que no sea el código de una respuesta negativa "7F sid NRC"? */
    fun positive(b: IntArray, sid: Int): Boolean =
        b.indices.any { i -> b[i] == sid + 0x40 && !(i >= 2 && b[i - 2] == 0x7F && b[i - 1] == sid) }

    /** Código de respuesta negativa (7F sid NRC), o null. */
    fun negative(b: IntArray, sid: Int): Int? {
        for (i in 0 until b.size - 2) if (b[i] == 0x7F && b[i + 1] == sid) return b[i + 2]
        return null
    }

    fun nrcText(nrc: Int?): String = when (nrc) {
        null -> "El módulo no entregó sus códigos."
        0x11 -> "Responde, pero no entrega sus códigos con los métodos genéricos (usa el protocolo propio de la marca)."
        0x12, 0x31 -> "El módulo no acepta el formato de lectura genérico."
        0x22 -> "El módulo no está listo (prueba con el motor apagado y contacto en ON)."
        0x33 -> "El módulo requiere acceso de seguridad del fabricante."
        0x7F -> "El módulo exige una sesión especial del fabricante."
        else -> "El módulo respondió con el código %02X.".format(nrc)
    }

    /** 59 02 <máscara> [DTC alto, medio, bajo, estado]… */
    fun parseUdsDtcs(b: IntArray): List<ModuleDtc> {
        val i = (0 until b.size - 1).firstOrNull { b[it] == 0x59 && b[it + 1] == 0x02 } ?: return emptyList()
        val out = mutableListOf<ModuleDtc>()
        var j = i + 3
        while (j + 4 <= b.size) {
            val hi = b[j]; val mid = b[j + 1]; val low = b[j + 2]; val st = b[j + 3]
            if (hi or mid or low != 0) out += ModuleDtc(code(hi, mid), low, st)
            j += 4
        }
        return out.distinctBy { it.full }
    }

    /** KWP2000: 58 <n> [DTC alto, bajo, estado]… */
    fun parseKwpDtcs(b: IntArray): List<ModuleDtc> {
        val i = b.indexOf(0x58).takeIf { it >= 0 && it + 1 < b.size } ?: return emptyList()
        val n = b[i + 1]
        val out = mutableListOf<ModuleDtc>()
        var j = i + 2
        repeat(n) {
            if (j + 3 > b.size) return out
            val hi = b[j]; val lo = b[j + 1]; val st = b[j + 2]
            // estado KWP: bit 6 = presente ahora, bits 5-6 = almacenado
            val udsLike = (if (st and 0x40 != 0) 0x09 else 0x08)
            if (hi or lo != 0) out += ModuleDtc(code(hi, lo), 0, udsLike)
            j += 3
        }
        return out.distinctBy { it.full }
    }

    /** 62 <DID alto> <DID bajo> <texto ASCII> */
    fun parseDidAscii(b: IntArray, did: Int): String? {
        val hi = did shr 8; val lo = did and 0xFF
        val i = (0 until b.size - 2).firstOrNull { b[it] == 0x62 && b[it + 1] == hi && b[it + 2] == lo } ?: return null
        val txt = b.drop(i + 3).filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()
        return txt.takeIf { it.length >= 2 }
    }

    /** Bytes de datos de una respuesta positiva a 22 (62 hi lo …), o null. */
    fun parseDidBytes(b: IntArray, did: Int): IntArray? {
        val hi = did shr 8; val lo = did and 0xFF
        val i = (0 until b.size - 2).firstOrNull { b[it] == 0x62 && b[it + 1] == hi && b[it + 2] == lo } ?: return null
        return b.copyOfRange(i + 3, b.size).takeIf { it.isNotEmpty() }
    }

    /**
     * Odómetro desde una respuesta UDS. F4A6 = PID A6 pedido por UDS (4 bytes, décimas de km).
     * DD01 = odómetro de Ford/Mazda (3 bytes, km). Descarta valores imposibles.
     */
    fun parseOdometer(b: IntArray, did: Int): Int? {
        val d = parseDidBytes(b, did) ?: return null
        val km = when (did) {
            0xF4A6 -> if (d.size >= 4) ((d[0].toLong() shl 24) or (d[1].toLong() shl 16) or (d[2].toLong() shl 8) or d[3].toLong()) / 10.0 else return null
            0xDD01 -> if (d.size >= 3) ((d[0] shl 16) or (d[1] shl 8) or d[2]).toDouble() else return null
            else -> return null
        }
        return km.toInt().takeIf { it in 1..2_000_000 }
    }

    /** Dos bytes SAE J2012 → P/C/B/U + 4 caracteres. */
    fun code(hi: Int, lo: Int): String {
        val letter = "PCBU"[(hi shr 6) and 0x03]
        return "%c%d%X%02X".format(letter, (hi shr 4) and 0x03, hi and 0x0F, lo)
    }

    fun system(code: String): String = when (code.firstOrNull()) {
        'P' -> "Motor y transmisión"
        'C' -> "Chasis (ABS, frenos, dirección, suspensión)"
        'B' -> "Carrocería (airbag, luces, puertas, climatización, tablero)"
        'U' -> "Red de comunicación entre módulos"
        else -> ""
    }

    private val COMMON = mapOf(
        "U0001" to "Bus CAN de alta velocidad con falla", "U0073" to "Bus de comunicación del módulo apagado (bus off)",
        "U0100" to "Sin comunicación con el computador del motor", "U0101" to "Sin comunicación con la transmisión",
        "U0102" to "Sin comunicación con el control de tracción 4x4", "U0121" to "Sin comunicación con el ABS",
        "U0122" to "Sin comunicación con el control de estabilidad", "U0126" to "Sin comunicación con el sensor de dirección",
        "U0140" to "Sin comunicación con el módulo de carrocería (BCM)", "U0151" to "Sin comunicación con el airbag",
        "U0155" to "Sin comunicación con el tablero", "U0164" to "Sin comunicación con el aire acondicionado",
        "U0184" to "Sin comunicación con la radio", "U0401" to "Dato inválido recibido del computador del motor",
        "U0415" to "Dato inválido recibido del ABS",
    )

    /** Tipo de falla (FTB, SAE J2012 / ISO 15031-6): qué le pasa al circuito o componente. */
    private val FTB = mapOf(
        0x01 to "falla eléctrica general", 0x02 to "falla de señal general", 0x04 to "falla interna del sistema",
        0x11 to "cortocircuito a masa", 0x12 to "cortocircuito a batería", 0x13 to "circuito abierto",
        0x14 to "corto a masa o circuito abierto", 0x15 to "corto a batería o circuito abierto",
        0x16 to "voltaje bajo el umbral", 0x17 to "voltaje sobre el umbral", 0x1C to "voltaje fuera de rango",
        0x1D to "corriente fuera de rango", 0x1E to "resistencia fuera de rango", 0x24 to "señal intermitente",
        0x29 to "señal inválida", 0x2F to "señal errática", 0x31 to "sin señal", 0x36 to "frecuencia muy baja",
        0x38 to "frecuencia incorrecta", 0x41 to "error de memoria (checksum)", 0x42 to "error de memoria",
        0x44 to "error de memoria de datos", 0x45 to "error de memoria de programa", 0x46 to "error de calibración",
        0x47 to "falla del watchdog", 0x49 to "falla electrónica interna", 0x4B to "sobretemperatura",
        0x51 to "no programado", 0x54 to "falta calibración", 0x55 to "no configurado", 0x62 to "comparación de señal fallida",
        0x64 to "señal no plausible", 0x68 to "contador de eventos excedido", 0x71 to "actuador trabado",
        0x72 to "actuador trabado abierto", 0x73 to "actuador trabado cerrado", 0x77 to "posición no alcanzable",
        0x81 to "dato inválido recibido", 0x82 to "contador de mensaje incorrecto", 0x83 to "error de verificación del mensaje",
        0x86 to "señal inválida recibida", 0x87 to "mensaje faltante", 0x88 to "bus apagado", 0x92 to "rendimiento incorrecto",
        0x96 to "falla interna del componente", 0x97 to "componente obstruido o bloqueado", 0x98 to "sobretemperatura del componente",
    )

    fun describe(code: String, ftb: Int): String {
        val base = COMMON[code] ?: if (code.startsWith("P")) null else when {
            code.length >= 2 && code[1] == '0' -> "Código estándar de ${system(code).lowercase()}"
            else -> "Código propio del fabricante (${system(code).lowercase()})"
        }
        val type = FTB[ftb]
        return listOfNotNull(base, type?.replaceFirstChar { it.uppercase() }).joinToString(" · ").ifBlank { system(code) }
    }

    /** Nombre aproximado cuando el módulo no dice cómo se llama. */
    fun guessName(req: Int, dtcs: List<ModuleDtc>?): String {
        val known = when (req) {
            0x7E0 -> "Motor (ECM)"
            0x7E1 -> "Transmisión (TCM)"
            0x7E2 -> "Módulo híbrido / auxiliar"
            else -> null
        }
        if (known != null) return known
        val letters = dtcs.orEmpty().map { it.code.first() }.toSet()
        val kind = when {
            letters == setOf('C') -> "chasis/ABS"
            letters == setOf('B') -> "carrocería"
            else -> null
        }
        return if (kind != null) "Módulo de $kind (%03X)".format(req) else "Módulo %03X".format(req)
    }
}

/** Kilometraje leído del auto y de qué computador salió. */
data class OdometerReading(val km: Int, val source: String)
