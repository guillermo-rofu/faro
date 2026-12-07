package cl.faro.obd

import java.util.Locale

/**
 * Modo 06 (SAE J1979, autos con CAN ≈2008+): resultados de las pruebas que la ECU se hace a sí misma
 * mientras el auto anda — catalizador, sondas O2 y sus calefactores, EGR, fugas EVAP, fallas de encendido por cilindro…
 * Cada prueba trae su valor medido y los límites mínimo/máximo que el fabricante considera aceptables.
 * El veredicto (aprobado/reprobado) se calcula con los valores crudos, así que no depende de la conversión de unidades.
 */
data class TestResult(
    val mid: Int,
    val tid: Int,
    val uasId: Int,
    val rawValue: Int,
    val rawMin: Int,
    val rawMax: Int,
) {
    val passed: Boolean get() = rawValue in rawMin..rawMax
    val signed: Boolean get() = uasId >= 0x80
    val component: String get() = Mode06.midName(mid)
    val testName: String get() = Mode06.tidName(mid, tid)
    val value: Double get() = Mode06.scale(uasId, rawValue)
    val min: Double get() = Mode06.scale(uasId, rawMin)
    val max: Double get() = Mode06.scale(uasId, rawMax)
    val unit: String get() = Mode06.unit(uasId)
    /** Prueba que aún no corre: todo en cero. */
    val notRun: Boolean get() = rawValue == 0 && rawMin == 0 && rawMax == 0

    fun formatted(v: Double): String = when {
        unit == "" && v == Math.floor(v) -> v.toLong().toString()
        kotlin.math.abs(v) >= 100 -> "%.0f".format(Locale.US, v)
        kotlin.math.abs(v) >= 1 -> "%.2f".format(Locale.US, v)
        else -> "%.3f".format(Locale.US, v)
    }
}

object Mode06 {

    /** Parsea la respuesta a "06xx" (CAN): 46 + n × [MID, TID, UASID, valor(2), mín(2), máx(2)]. */
    fun parse(raw: String): List<TestResult> {
        val all = ElmParser.cleanLines(raw).mapNotNull { ElmParser.lineToBytes(it) }.flatMap { it.toList() }
        val out = mutableListOf<TestResult>()
        var i = 0
        while (i < all.size) {
            if (all[i] != 0x46) { i++; continue }
            var j = i + 1
            while (j + 9 <= all.size) {
                val mid = all[j]
                if (mid % 0x20 == 0) break          // los MID 00/20/40… son de soporte, no de prueba
                val uas = all[j + 2]
                fun word(k: Int): Int {
                    val w = all[k] * 256 + all[k + 1]
                    return if (uas >= 0x80) w.toShort().toInt() else w
                }
                out += TestResult(mid, all[j + 1], uas, word(j + 3), word(j + 5), word(j + 7))
                j += 9
                if (j < all.size && all[j] == 0x46) break   // empieza otra respuesta (otra ECU)
            }
            i = j
        }
        return out.distinctBy { Triple(it.mid, it.tid, it.rawValue) }
    }

    /** Respuesta a 0600/0620/…: MID soportados (mismo formato de máscara que los PID). */
    fun parseSupport(raw: String, base: Int): Set<Int>? {
        for (line in ElmParser.cleanLines(raw)) {
            val b = ElmParser.lineToBytes(line) ?: continue
            for (k in 0 until b.size - 5) {
                if (b[k] == 0x46 && b[k + 1] == base) return ElmParser.decodeSupportMask(base, b.copyOfRange(k + 2, k + 6))
            }
        }
        return null
    }

    fun midName(mid: Int): String = when (mid) {
        in 0x01..0x10 -> "Sonda O2 " + o2(mid - 0x01)
        0x21 -> "Catalizador banco 1"
        0x22 -> "Catalizador banco 2"
        0x31 -> "EGR banco 1"
        0x32 -> "EGR banco 2"
        0x33, 0x34, 0x35, 0x36 -> "Distribución variable (VVT)"
        0x39 -> "EVAP: fuga de 0,150\""
        0x3A -> "EVAP: fuga de 0,090\""
        0x3B -> "EVAP: fuga de 0,040\""
        0x3C -> "EVAP: fuga de 0,020\""
        0x3D -> "EVAP: flujo de purga"
        in 0x41..0x50 -> "Calefactor sonda O2 " + o2(mid - 0x41)
        0x61, 0x62 -> "Catalizador calefaccionado"
        in 0x71..0x74 -> "Aire secundario"
        0x81 -> "Sistema de combustible banco 1"
        0x82 -> "Sistema de combustible banco 2"
        0x84 -> "Presión de combustible"
        0x85, 0x86 -> "Control de presión del turbo"
        in 0x90..0x91 -> "Adsorbedor de NOx"
        in 0x98..0x99 -> "Catalizador de NOx"
        0xA1 -> "Fallas de encendido (motor)"
        in 0xA2..0xAD -> "Fallas de encendido cilindro ${mid - 0xA1}"
        0xB0 -> "Filtro de partículas banco 1"
        0xB1 -> "Filtro de partículas banco 2"
        else -> "Componente 0x%02X".format(mid)
    }

    private fun o2(idx: Int): String {
        // MID 01–04 banco 1 sensores 1–4; 05–08 banco 2
        val bank = idx / 4 + 1
        val sensor = idx % 4 + 1
        val where = if (sensor == 1) "antes del catalizador" else "después del catalizador"
        return "B$bank-S$sensor ($where)"
    }

    fun tidName(mid: Int, tid: Int): String = when {
        mid in 0xA1..0xAD && tid == 0x0B -> "Promedio últimos 10 ciclos"
        mid in 0xA1..0xAD && tid == 0x0C -> "Fallas en el último ciclo"
        mid in 0x01..0x10 -> when (tid) {
            0x01 -> "Umbral rico→pobre"; 0x02 -> "Umbral pobre→rico"
            0x05 -> "Tiempo de cambio rico→pobre"; 0x06 -> "Tiempo de cambio pobre→rico"
            0x07 -> "Voltaje mínimo"; 0x08 -> "Voltaje máximo"; 0x09 -> "Tiempo entre transiciones"
            else -> "Prueba 0x%02X".format(tid)
        }
        tid >= 0x80 -> "Prueba del fabricante 0x%02X".format(tid)
        else -> "Prueba 0x%02X".format(tid)
    }

    /** Escala por UASID (SAE J1979 anexo E). Las no listadas se muestran en valor crudo. */
    fun scale(uas: Int, raw: Int): Double = raw * when (uas and 0x7F) {
        0x01 -> 1.0; 0x02 -> 0.1; 0x03 -> 0.01; 0x04 -> 0.001; 0x05 -> 0.0000305; 0x06 -> 0.000305
        0x07 -> 0.25; 0x08 -> 0.01; 0x09 -> 1.0; 0x0A -> 0.122; 0x0B -> 0.001; 0x0C -> 0.01
        0x0E -> 0.001; 0x0F -> 0.01; 0x10 -> 1.0; 0x11 -> 100.0; 0x12 -> 1.0; 0x16 -> 0.1
        0x1C -> 0.01; 0x1D -> 0.5; 0x1E -> 0.0000305; 0x1F -> 0.05; 0x20 -> 0.0039062
        0x24 -> 1.0; 0x25 -> 1.0; 0x27 -> 0.01; 0x28 -> 1.0; 0x2F -> 0.01
        else -> 1.0
    } + if ((uas and 0x7F) == 0x16) -40.0 else 0.0

    fun unit(uas: Int): String = when (uas and 0x7F) {
        0x07 -> "rpm"; 0x08, 0x09 -> "km/h"; 0x0A -> "mV"; 0x0B, 0x0C -> "V"; 0x0E, 0x0F -> "A"
        0x10 -> "ms"; 0x11 -> "ms"; 0x12 -> "s"; 0x16 -> "°C"; 0x1C, 0x1D -> "°"; 0x1E -> "λ"
        0x1F -> "A/F"; 0x24 -> "cuentas"; 0x25 -> "km"; 0x27, 0x28 -> "g/s"; 0x2F -> "%"
        else -> ""
    }
}

/** Información de la ECU (modo 09): código de calibración (software) y CVN (huella del software). */
data class EcuInfo(val calibrationIds: List<String>, val cvns: List<String>, val ecuNames: List<String>)

object Mode09 {
    /** Textos ASCII de largo fijo (CALID = 16, nombre de ECU = 20) en respuestas CAN multi-trama. */
    fun parseAscii(raw: String, infoType: Int, itemLen: Int): List<String> {
        val all = ElmParser.cleanLines(raw).mapNotNull { ElmParser.lineToBytes(it) }.flatMap { it.toList() }
        val out = mutableListOf<String>()
        var i = 0
        while (i < all.size - 2) {
            if (all[i] == 0x49 && all[i + 1] == infoType) {
                val n = all[i + 2].coerceIn(0, 8)
                val data = all.drop(i + 3).take(n * itemLen)
                data.chunked(itemLen).forEach { chunk ->
                    val s = chunk.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()
                    if (s.length >= 3) out += s
                }
                i += 3 + n * itemLen
            } else i++
        }
        return out.distinct()
    }

    fun parseCvn(raw: String): List<String> {
        val all = ElmParser.cleanLines(raw).mapNotNull { ElmParser.lineToBytes(it) }.flatMap { it.toList() }
        val out = mutableListOf<String>()
        var i = 0
        while (i < all.size - 2) {
            if (all[i] == 0x49 && all[i + 1] == 0x06) {
                val n = all[i + 2].coerceIn(0, 8)
                all.drop(i + 3).take(n * 4).chunked(4).filter { it.size == 4 }
                    .forEach { c -> out += c.joinToString("") { "%02X".format(it) } }
                i += 3 + n * 4
            } else i++
        }
        return out.distinct()
    }
}
