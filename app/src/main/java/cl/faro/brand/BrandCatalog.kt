package cl.faro.brand

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Datos propios de cada marca (servicios de LECTURA 21 y 22), tomados de OBDb (https://github.com/OBDb),
 * con licencia CC BY-SA 4.0. Hoy: Mitsubishi. La selección y la traducción están en resources/obdb/.
 */
data class BrandSignal(
    val id: String,
    val name: String,
    val group: String,
    val unit: String,
    val conv: String?,
    val bix: Int,
    val len: Int,
    val mul: Double,
    val div: Double,
    val add: Double,
    val min: Double,
    val max: Double,
    val sign: Boolean,
    val blsb: Boolean,
    val nullmin: Double?,
) {
    /** Valor físico desde los bytes de datos (los que vienen después de "61 PID" o "62 DID"); null si no es creíble. */
    fun decode(data: IntArray): Double? {
        if (bix + len > data.size * 8 || len <= 0 || len > 48) return null
        var raw = 0L
        if (blsb && bix % 8 == 0 && len % 8 == 0) {
            for (k in (len / 8 - 1) downTo 0) raw = (raw shl 8) or data[bix / 8 + k].toLong()
        } else {
            for (k in 0 until len) {
                val bit = bix + k
                raw = (raw shl 1) or ((data[bit / 8] shr (7 - bit % 8)) and 1).toLong()
            }
        }
        if (sign && raw and (1L shl (len - 1)) != 0L) raw -= 1L shl len
        var v = raw * mul / div + add
        if (nullmin != null && v <= nullmin) return null
        if (v < min - 1e-6 || v > max + 1e-6) return null
        if (conv == "psi_bar") v *= 0.0689476
        return v
    }

    fun format(v: Double): String {
        val num = when {
            unit == "bar" -> "%.2f".format(v)
            unit == "V" || unit == "g/l" -> "%.1f".format(v)
            kotlin.math.abs(v) >= 100 || v == kotlin.math.floor(v) -> "%,.0f".format(v).replace(',', '.')
            else -> "%.1f".format(v)
        }
        return if (unit.isBlank()) num else "$num $unit"
    }
}

data class BrandCommand(
    val header: Int,
    val responseId: Int?,
    val service: Int,           // 0x21 o 0x22
    val pid: String,            // "02", "AD", "0E01"…
    val freq: Double,           // cada cuántos segundos vale la pena leerlo (según OBDb)
    val signals: List<BrandSignal>,
) {
    val request: String get() = "%02X%s".format(service, pid)
    val key: String get() = "%03X:%s".format(header, request)
    private val pidBytes: IntArray get() = IntArray(pid.length / 2) { pid.substring(it * 2, it * 2 + 2).toInt(16) }

    /** Busca la respuesta positiva (61 PID … / 62 DID …) y decodifica sus datos. */
    fun decode(bytes: IntArray): Map<String, Double> {
        val p = pidBytes
        val i = (0..bytes.size - 1 - p.size).firstOrNull { s ->
            bytes[s] == service + 0x40 && p.indices.all { bytes[s + 1 + it] == p[it] }
        } ?: return emptyMap()
        val data = bytes.copyOfRange(i + 1 + p.size, bytes.size)
        return signals.mapNotNull { sg -> sg.decode(data)?.let { sg.id to it } }.toMap()
    }
}

object BrandCatalog {
    const val CREDIT = "Datos propios de Mitsubishi: OBDb (github.com/OBDb), licencia CC BY-SA 4.0."

    private val WMI_MITSUBISHI = setOf("JA3", "JA4", "JA7", "JMB", "JMY", "JMA", "4A3", "4A4", "6MM", "ML3", "MMA", "MMB", "MMC", "MMT", "MMM")

    fun isMitsubishi(make: String?, vin: String?): Boolean =
        make.orEmpty().uppercase().contains("MITSUBISHI") || vin.orEmpty().uppercase().take(3) in WMI_MITSUBISHI

    val mitsubishi: List<BrandCommand> by lazy {
        val text = BrandCatalog::class.java.getResourceAsStream("/obdb/mitsubishi.json")?.bufferedReader()?.use { it.readText() }
        if (text == null) emptyList() else parse(text)
    }

    fun parse(text: String): List<BrandCommand> {
        val root = Json.parseToJsonElement(text).jsonObject
        return root["commands"]?.jsonArray.orEmpty().mapNotNull { e ->
            val c = e as? JsonObject ?: return@mapNotNull null
            val hdr = c.str("hdr")?.toIntOrNull(16) ?: return@mapNotNull null
            val svc = c.str("svc")?.toIntOrNull(16) ?: return@mapNotNull null
            BrandCommand(
                header = hdr,
                responseId = c.str("rax")?.toIntOrNull(16),
                service = svc,
                pid = c.str("pid") ?: return@mapNotNull null,
                freq = (c["freq"] as? JsonPrimitive)?.doubleOrNull ?: 1.0,
                signals = (c["signals"] as? JsonArray).orEmpty().mapNotNull { s -> (s as? JsonObject)?.let(::signal) },
            )
        }
    }

    private fun signal(o: JsonObject) = BrandSignal(
        id = o.str("id") ?: "", name = o.str("name") ?: "", group = o.str("group") ?: "Otros", unit = o.str("unit") ?: "",
        conv = o.str("conv"), bix = o.int("bix") ?: 0, len = o.int("len") ?: 8,
        mul = o.dbl("mul") ?: 1.0, div = o.dbl("div") ?: 1.0, add = o.dbl("add") ?: 0.0,
        min = o.dbl("min") ?: 0.0, max = o.dbl("max") ?: Double.MAX_VALUE,
        sign = (o["sign"] as? JsonPrimitive)?.booleanOrNull ?: false, blsb = (o["blsb"] as? JsonPrimitive)?.booleanOrNull ?: false,
        nullmin = o.dbl("nullmin"),
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.dbl(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull

    fun signal(id: String): BrandSignal? = mitsubishi.asSequence().flatMap { it.signals }.firstOrNull { it.id == id }

    /** Comandos que entregan algún kilometraje (tablero, ABS, control de tracción). */
    fun odometerCommands(): List<BrandCommand> = mitsubishi.filter { c -> c.signals.any { it.group == "Kilometraje" } }
}
