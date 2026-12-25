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
    /** VIN grabado en el módulo (DID F190). null = no lo entrega; "" = responde pero lo tiene vacío. */
    val vin: String? = null,
    val supplier: String? = null,   // DID F18A
    val serial: String? = null,     // DID F18C
) {
    val address: String get() = "%03X".format(requestId)
    /** Nombre para mostrar: el del módulo o uno deducido de su dirección y de sus códigos. */
    val displayName: String get() = name?.takeIf { it.length >= 3 } ?: Uds.guessName(requestId, dtcs)
    val activeDtcs: List<ModuleDtc> get() = dtcs.orEmpty().filter { it.confirmed || it.pending || it.failingNow || it.failedThisCycle }
}

/**
 * Código de falla de un módulo (formato de 3 bytes: código + tipo de falla).
 * [status] = byte de estado ISO 14229; [mask] = qué bits de estado sabe informar ese módulo.
 */
data class ModuleDtc(
    val code: String,
    val ftb: Int,
    val status: Int,
    val mask: Int = 0xFF,
    val history: DtcHistory? = null,
) {
    private fun bit(b: Int) = mask and b != 0 && status and b != 0
    private fun knows(b: Int) = mask and b != 0
    val full: String get() = if (ftb == 0) code else "%s-%02X".format(code, ftb)
    val failingNow: Boolean get() = bit(0x01)
    val failedThisCycle: Boolean get() = bit(0x02)
    val pending: Boolean get() = bit(0x04)
    val confirmed: Boolean get() = bit(0x08)
    val notCheckedSinceClear: Boolean get() = bit(0x10)
    val warningLamp: Boolean get() = bit(0x80)
    /** Falló en este encendido pero no en este instante: va y viene. */
    val intermittent: Boolean get() = failedThisCycle && !failingNow

    val statusLabel: String get() = when {
        failingNow -> "Activo ahora"
        intermittent -> "Intermitente"
        confirmed -> "Guardado"
        pending -> "En observación"
        else -> "Histórico"
    }

    /** El estado explicado en frases simples, solo con los datos que el módulo sí informa. */
    val statusLines: List<String> get() = buildList {
        when {
            failingNow -> add("La falla está presente en este momento.")
            intermittent -> add("Falló durante este encendido, pero ahora no: va y viene.")
            confirmed && knows(0x01) -> add("Quedó guardada de antes; ahora no está presente.")
            pending && !confirmed -> add("El módulo la detectó y la está observando antes de confirmarla.")
        }
        if (warningLamp) add("Pidió encender una luz de advertencia en el tablero.")
        if (notCheckedSinceClear) add("Desde el último borrado de códigos, el módulo todavía no vuelve a revisar este sistema.")
    }

    val description: String get() = Uds.describe(code, ftb)
}

/** Lo que el módulo guardó sobre la falla: contadores (datos extendidos) y la "foto" del momento (snapshot). */
data class DtcHistory(
    val occurrences: Int? = null,      // registro extendido 01 (suele ser el contador de ocurrencias)
    val agingCycles: Int? = null,      // registro extendido 02 (suele contar encendidos sin repetirse)
    val snapshot: List<Pair<String, String>> = emptyList(),
) {
    val isEmpty: Boolean get() = occurrences == null && agingCycles == null && snapshot.isEmpty()

    fun lines(): List<String> = buildList {
        occurrences?.let { add(if (it == 1) "Registrada 1 vez." else "Registrada $it veces.") }
        agingCycles?.let { if (it > 0) add("Lleva $it encendidos sin repetirse.") }
        if (snapshot.isNotEmpty()) add("Cuando apareció: " + snapshot.joinToString(", ") { (k, v) -> "$k $v" } + ".")
    }
}

/** Resultado de comparar el VIN que guarda cada módulo con el del auto. */
data class VinCheck(
    val reference: String?,
    val matching: List<EcuModule>,
    val mismatched: List<EcuModule>,
    val blank: List<EcuModule>,
) {
    val checked: Int get() = matching.size + mismatched.size
    val hasIssue: Boolean get() = mismatched.isNotEmpty()

    fun summary(): String = when {
        reference == null || checked == 0 -> "Ningún módulo entregó su VIN: no se pudo comparar."
        mismatched.isEmpty() -> "Los $checked módulos que guardan VIN coinciden con el del auto."
        else -> mismatched.joinToString("; ") { "${it.displayName} tiene grabado otro VIN (…${it.vin!!.takeLast(6)})" } +
            ". Puede ser una pieza de otro auto (usada o reemplazada); si es el tablero, revisa bien el kilometraje."
    }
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
        val mask = b.getOrNull(i + 2) ?: 0xFF
        var j = i + 3
        while (j + 4 <= b.size) {
            val hi = b[j]; val mid = b[j + 1]; val low = b[j + 2]; val st = b[j + 3]
            if (hi or mid or low != 0) out += ModuleDtc(code(hi, mid), low, st, mask.takeIf { it != 0 } ?: 0xFF)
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

    /** Los 3 bytes del código (para pedir su historia): P0302-00 → 03 02 00. */
    fun dtcBytes(d: ModuleDtc): IntArray? {
        if (d.code.length != 5) return null
        val letter = "PCBU".indexOf(d.code[0]).takeIf { it >= 0 } ?: return null
        val n = d.code.substring(1).toIntOrNull(16) ?: return null
        val hi = (letter shl 6) or ((n shr 8) and 0x3F)
        return intArrayOf(hi, n and 0xFF, d.ftb)
    }

    /** VIN grabado en un módulo (62 F1 90 …). "" si responde pero está vacío (ceros, FF o espacios). */
    fun parseModuleVin(b: IntArray): String? {
        val d = parseDidBytes(b, 0xF190) ?: return null
        if (d.all { it == 0x00 || it == 0xFF || it == 0x20 }) return ""
        val txt = d.filter { it in 0x30..0x5A }.map { it.toChar() }.joinToString("")
        return if (txt.length >= 17) txt.takeLast(17) else ""
    }

    /** Compara el VIN de cada módulo con el del auto (o, si no se conoce, con el del motor o el más repetido). */
    fun vinCheck(modules: List<EcuModule>, carVin: String?): VinCheck {
        val withVin = modules.filter { !it.vin.isNullOrEmpty() }
        val reference = carVin?.uppercase()?.takeIf { it.length == 17 }
            ?: withVin.firstOrNull { it.requestId == 0x7E0 }?.vin
            ?: withVin.groupingBy { it.vin }.eachCount().maxByOrNull { it.value }?.key
        val matching = withVin.filter { it.vin == reference }
        val mismatched = if (reference == null) emptyList() else withVin.filter { it.vin != reference }
        return VinCheck(reference, matching, mismatched, modules.filter { it.vin == "" })
    }

    /** Datos extendidos de un código: 59 06 <DTC×3> <estado> <registro> <datos…>. Devuelve el valor numérico. */
    fun parseExtendedRecord(b: IntArray, dtc: IntArray, record: Int): Int? {
        val i = (0..b.size - 7).firstOrNull {
            b[it] == 0x59 && b[it + 1] == 0x06 && b[it + 2] == dtc[0] && b[it + 3] == dtc[1] && b[it + 4] == dtc[2] && b[it + 6] == record
        } ?: return null
        val data = b.copyOfRange(i + 7, b.size)
        if (data.isEmpty() || data.size > 2) return null      // largos raros = formato propio de la marca, mejor no adivinar
        val v = data.fold(0) { acc, x -> (acc shl 8) or x }
        return v.takeIf { it != 0xFF && it != 0xFFFF }
    }

    /** Datos estándar (DID F4xx = PID del modo 01) que suelen ir en la "foto" de una falla. */
    private val SNAPSHOT_PIDS: Map<Int, Triple<String, Int, (IntArray) -> String>> = mapOf(
        0x04 to Triple("carga", 1) { d -> "${d[0] * 100 / 255}%" },
        0x05 to Triple("temperatura del motor", 1) { d -> "${d[0] - 40} °C" },
        0x0B to Triple("presión de admisión", 1) { d -> "${d[0]} kPa" },
        0x0C to Triple("revoluciones", 2) { d -> "${((d[0] shl 8) or d[1]) / 4} rpm" },
        0x0D to Triple("velocidad", 1) { d -> "${d[0]} km/h" },
        0x0F to Triple("aire de admisión", 1) { d -> "${d[0] - 40} °C" },
        0x11 to Triple("acelerador", 1) { d -> "${d[0] * 100 / 255}%" },
        0x1F to Triple("tiempo encendido", 2) { d -> "${(d[0] shl 8) or d[1]} s" },
        0x21 to Triple("km con luz de falla", 2) { d -> "${(d[0] shl 8) or d[1]}" },
        0x31 to Triple("km desde el último borrado", 2) { d -> "${(d[0] shl 8) or d[1]}" },
        0x42 to Triple("batería", 2) { d -> "%.1f V".format(((d[0] shl 8) or d[1]) / 1000.0) },
        0x46 to Triple("temperatura exterior", 1) { d -> "${d[0] - 40} °C" },
    )

    /**
     * "Foto" de una falla: 59 04 <DTC×3> <estado> [<n° registro> <cantidad> (<DID alto> <DID bajo> <datos>)…]…
     * Solo se traducen los datos estándar (F4xx); al primer dato propio de la marca se detiene, porque su largo es desconocido.
     */
    fun parseSnapshot(b: IntArray, dtc: IntArray): List<Pair<String, String>> {
        val i = (0..b.size - 6).firstOrNull {
            b[it] == 0x59 && b[it + 1] == 0x04 && b[it + 2] == dtc[0] && b[it + 3] == dtc[1] && b[it + 4] == dtc[2]
        } ?: return emptyList()
        val out = linkedMapOf<String, String>()
        var j = i + 6
        while (j + 2 <= b.size) {
            val count = b[j + 1]; j += 2
            repeat(count) {
                if (j + 2 > b.size) return out.toList()
                val did = (b[j] shl 8) or b[j + 1]
                val pid = SNAPSHOT_PIDS[did - 0xF400].takeIf { did shr 8 == 0xF4 } ?: return out.toList()
                val (label, len, fmt) = pid
                if (j + 2 + len > b.size) return out.toList()
                out.putIfAbsent(label, fmt(b.copyOfRange(j + 2, j + 2 + len)))
                j += 2 + len
            }
            break   // con el primer registro basta: es el momento en que apareció
        }
        return out.toList()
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

/**
 * Lista de instalación del gateway del grupo Volkswagen (VW, Audi, Seat, Skoda, Cupra): qué módulos
 * están codificados, cuáles responden en la red y cuáles tienen fallas guardadas. Se lee con 22 (solo lectura).
 * Fuente del método: bri3d/mcd-diag-rs (licencia BSD-3), que lo dedujo de las bases de datos de diagnóstico de VW.
 */
data class GatewayList(
    val present: Set<Int>,     // nodos que responden en la red (DID 2A26)
    val coded: Set<Int>,       // nodos que el gateway espera encontrar (DID 04A3)
    val faults: Set<Int>,      // nodos con fallas guardadas (DID 2A28)
) {
    /** Codificados pero sin responder: el clásico "sin comunicación" con un módulo. */
    val missing: Set<Int> get() = if (coded.isEmpty()) emptySet() else coded - present
    /** Responden pero nadie los codificó en el gateway (módulo agregado o cambiado). */
    val uncoded: Set<Int> get() = if (coded.isEmpty()) emptySet() else present - coded

    fun summary(): String = buildString {
        append("El gateway ve ${present.size} módulos")
        if (coded.isNotEmpty()) append(" y espera ${coded.size}")
        append(".")
        if (missing.isNotEmpty()) append(" No responden: ${missing.sorted().joinToString { Vag.label(it) }}.")
        if (uncoded.isNotEmpty()) append(" Responden sin estar registrados: ${uncoded.sorted().joinToString { Vag.label(it) }}.")
        if (faults.isNotEmpty()) append(" Con fallas guardadas: ${faults.sorted().joinToString { Vag.label(it) }}.")
    }
}

object Vag {
    const val GATEWAY_REQ = 0x710
    const val DID_PRESENT = 0x2A26
    const val DID_CODED = 0x04A3
    const val DID_FAULTS = 0x2A28

    private val WMI = setOf("WVW", "WV1", "WV2", "WVG", "WAU", "WA1", "WUA", "TRU", "VSS", "VSE", "TMB", "TMP", "3VW", "1VW", "9BW", "8AW", "AAV")

    fun isVag(make: String?, vin: String?): Boolean {
        val m = make.orEmpty().uppercase()
        return listOf("VOLKSWAGEN", "VW", "AUDI", "SEAT", "SKODA", "ŠKODA", "CUPRA").any { m == it || m.startsWith("$it ") } ||
            vin.orEmpty().uppercase().take(3) in WMI
    }

    /** En VAG la respuesta llega en pedido + 0x6A (0x710 → 0x77A), salvo la ventana OBD 7E0–7E7 (+8). */
    fun responseFor(req: Int): Int = if (req in 0x7E0..0x7E7) req + 8 else req + 0x6A

    /** Direcciones VAG con respuesta de 11 bits: 0x700–0x795 más la ventana OBD. */
    val SCAN_IDS: List<Int> = (0x700..0x795).toList() + (0x7E0..0x7E7)

    /** Número de nodo del gateway → dirección de pedido (solo las de 11 bits). */
    fun requestFor(node: Int): Int? = when (node) {
        in 0x76..0x7F -> 0x7E0 + (node - 0x76)
        in 0x01..0x09, in 0xE0..0xF7 -> null                     // solo existen en 29 bits
        else -> (0x700 + node).takeIf { responseFor(it) <= 0x7FF }
    }

    fun label(node: Int): String = requestFor(node)?.let { "%03X".format(it) } ?: "nodo %02X".format(node)

    /**
     * Tabla de nodos: 32 bytes = un bit por nodo (el bit 0 del byte 0 es el nodo 0);
     * 256 bytes = un byte por nodo (distinto de 0 = sí). Otro largo: formato desconocido, null.
     */
    fun parseNodeTable(b: IntArray, did: Int): Set<Int>? {
        val d = Uds.parseDidBytes(b, did) ?: return null
        return when (d.size) {
            32 -> (0 until 256).filter { n -> (d[n / 8] shr (n % 8)) and 1 == 1 }.toSet()
            256 -> d.indices.filter { d[it] != 0 }.toSet()
            else -> null
        }
    }
}
