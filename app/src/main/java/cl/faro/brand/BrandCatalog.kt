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
 * con licencia CC BY-SA 4.0. La selección y la traducción están en resources/obdb/ (tools/obdb_brands.py).
 */
data class BrandSignal(
    val id: String,
    val name: String,
    val group: String,
    /** Qué significa el dato para las reglas: "atf", "odo:el tablero", "wheel:FL", "tire"… (null = solo se muestra). */
    val role: String?,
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
    val nullmax: Double? = null,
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
        if (nullmax != null && v >= nullmax) return null
        if (v < min - 1e-6 || v > max + 1e-6) return null
        when (conv) {
            "psi_bar" -> v *= 0.0689476
            "bar_psi" -> v *= 14.5038
        }
        return v
    }

    fun format(v: Double): String {
        val num = when {
            unit == "bar" -> "%.2f".format(v)
            unit == "V" || unit == "psi" -> "%.1f".format(v)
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
    val pid: String,            // "02", "AD", "DD01"…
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

/** Catálogo de una marca: sus comandos de fábrica y cómo reconocer sus autos. */
data class BrandProfile(
    val name: String,
    val commands: List<BrandCommand>,
    private val makes: List<String>,
    private val wmi: Set<String>,
) {
    val credit: String get() = "Datos propios de $name: OBDb (github.com/OBDb), licencia CC BY-SA 4.0."
    val signals: Map<String, BrandSignal> by lazy { commands.flatMap { it.signals }.associateBy { it.id } }

    /** ¿Es de esta marca? Por la marca de la ficha (palabra completa) o por el comienzo del VIN (2 o 3 caracteres). */
    fun matches(make: String?, vin: String?): Boolean {
        val m = make.orEmpty().uppercase().trim()
        val v = vin.orEmpty().uppercase()
        return makes.any { mk -> mk.isNotBlank() && Regex("(^|[^A-ZÀ-Ý])" + Regex.escape(mk.trim()) + "($|[^A-ZÀ-Ý])").containsMatchIn(m) } ||
            (v.length >= 3 && wmi.any { v.startsWith(it) })
    }

    fun signal(id: String): BrandSignal? = signals[id]

    /** Comandos que entregan algún kilometraje (tablero, ABS, estabilidad…). */
    fun odometerCommands(): List<BrandCommand> = commands.filter { c -> c.signals.any { it.role?.startsWith("odo:") == true } }
}

object BrandCatalog {
    val mitsubishi: BrandProfile by lazy {
        BrandProfile(
            "Mitsubishi", load("mitsubishi"), listOf("MITSUBISHI"),
            setOf("JA3", "JA4", "JA7", "JMB", "JMY", "JMA", "4A3", "4A4", "6MM", "ML3", "MMA", "MMB", "MMC", "MMT", "MMM"),
        )
    }

    val suzuki: BrandProfile by lazy {
        BrandProfile(
            "Suzuki", load("suzuki"), listOf("SUZUKI", "MARUTI"),
            setOf("JS2", "JS3", "JSA", "JSK", "TSM", "MA3", "MBH", "MHY", "2S3", "LMC", "KL5"),
        )
    }

    /** Marcas con selección automática (tools/obdb_brands.py → resources/obdb/index.json). */
    private val indexed: List<BrandProfile> by lazy {
        val text = BrandCatalog::class.java.getResourceAsStream("/obdb/index.json")?.bufferedReader()?.use { it.readText() }
            ?: return@lazy emptyList()
        Json.parseToJsonElement(text).jsonObject["brands"]?.jsonArray.orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val key = o.str("key") ?: return@mapNotNull null
            BrandProfile(
                o.str("name") ?: key, load(key),
                (o["makes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content },
                (o["wmi"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet(),
            )
        }
    }

    val all: List<BrandProfile> by lazy { listOf(mitsubishi, suzuki) + indexed }

    /** El catálogo de la marca del auto, si hay uno. */
    fun forVehicle(make: String?, vin: String?): BrandProfile? = all.firstOrNull { it.matches(make, vin) && it.commands.isNotEmpty() }

    private fun load(key: String): List<BrandCommand> {
        val text = BrandCatalog::class.java.getResourceAsStream("/obdb/$key.json")?.bufferedReader()?.use { it.readText() }
        return if (text == null) emptyList() else parse(text)
    }

    fun parse(text: String): List<BrandCommand> {
        val root = Json.parseToJsonElement(text).jsonObject
        return root["commands"]?.jsonArray.orEmpty().mapNotNull { e ->
            val c = e as? JsonObject ?: return@mapNotNull null
            val hdr = c.str("hdr")?.toIntOrNull(16) ?: return@mapNotNull null
            val svc = c.str("svc")?.toIntOrNull(16) ?: return@mapNotNull null
            if (svc != 0x21 && svc != 0x22) return@mapNotNull null          // solo servicios de lectura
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
        id = o.str("id") ?: "", name = o.str("name") ?: "", group = o.str("group") ?: "Otros", role = o.str("role"),
        unit = o.str("unit") ?: "", conv = o.str("conv"), bix = o.int("bix") ?: 0, len = o.int("len") ?: 8,
        mul = o.dbl("mul") ?: 1.0, div = o.dbl("div") ?: 1.0, add = o.dbl("add") ?: 0.0,
        min = o.dbl("min") ?: 0.0, max = o.dbl("max") ?: Double.MAX_VALUE,
        sign = (o["sign"] as? JsonPrimitive)?.booleanOrNull ?: false, blsb = (o["blsb"] as? JsonPrimitive)?.booleanOrNull ?: false,
        nullmin = o.dbl("nullmin"), nullmax = o.dbl("nullmax"),
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.dbl(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
}
