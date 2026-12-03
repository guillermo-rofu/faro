package cl.faro.vehicle

import java.text.Normalizer

/** Una línea reconocida por el OCR con su caja en la imagen (pixeles). */
data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

/** Datos leídos del padrón (Certificado de Inscripción). La patente y el nombre del dueño no se leen ni se guardan. */
data class PadronData(
    val vin: String? = null,
    val make: String? = null,
    val model: String? = null,
    val year: Int? = null,
    val vehicleType: String? = null,
    val vinCorrected: Boolean = false,   // se corrigieron confusiones típicas del OCR (O→0, I→1…)
) {
    val isUseful: Boolean get() = make != null || model != null || vin != null
}

/** Resultado de comparar el VIN del padrón con el que entregó el scanner. */
enum class VinCheck { MATCH, OCR_TYPO, MISMATCH, ONLY_PADRON, ONLY_SCANNER, NONE }

object PadronParser {

    private val VIN_CHARS = Regex("^[A-HJ-NPR-Z0-9]{17}$")

    // Etiquetas del padrón chileno (normalizadas: mayúsculas, sin tildes, Ñ→N)
    private val LABELS = linkedMapOf(
        "vin" to listOf("NRO. VIN", "NRO VIN", "N° VIN", "NO. VIN", "N VIN", "VIN"),
        "chasis" to listOf("NRO. CHASIS", "NRO CHASIS", "N° CHASIS", "CHASIS"),
        "serie" to listOf("NRO. SERIE", "NRO SERIE", "N° SERIE", "SERIE"),
        "motor" to listOf("NRO. MOTOR", "NRO MOTOR", "N° MOTOR", "MOTOR"),
        "tipo" to listOf("TIPO VEHICULO", "TIPO DE VEHICULO", "TIPO VEH"),
        "marca" to listOf("MARCA"),
        "modelo" to listOf("MODELO"),
        "anio" to listOf("ANO FABRICACION", "ANO FAB", "ANO", "AÑO"),
        "color" to listOf("COLOR"),
        "inscripcion" to listOf("INSCRIPCION", "PATENTE", "PPU"),
        "otros" to listOf("COMBUSTIBLE", "PESO", "ASIENTOS", "PUERTAS", "CARGA", "FECHA", "NOMBRE", "RUT", "DOMICILIO", "COMUNA"),
    )
    private val ALL_LABELS = LABELS.values.flatten().map { norm(it) }.distinct().sortedByDescending { it.length }

    fun norm(s: String): String =
        Normalizer.normalize(s.uppercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('º', '°')

    /**
     * El OCR entrega bloques en cualquier orden (a veces todas las etiquetas y luego todos los valores).
     * Se reconstruyen las filas del documento juntando las líneas que están a la misma altura, de izquierda a derecha.
     */
    fun rows(lines: List<OcrLine>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val sorted = lines.filter { it.text.isNotBlank() }.sortedBy { it.centerY }
        val rows = mutableListOf<MutableList<OcrLine>>()
        for (l in sorted) {
            val row = rows.lastOrNull()
            val ref = row?.let { r -> r.sumOf { it.centerY } / r.size }
            val tol = (row?.maxOf { it.height } ?: l.height).coerceAtLeast(l.height) / 2
            if (row != null && ref != null && kotlin.math.abs(l.centerY - ref) <= tol) row += l else rows += mutableListOf(l)
        }
        return rows.map { r -> r.sortedBy { it.left }.joinToString(" ") { it.text.trim() } }
    }

    fun parse(lines: List<OcrLine>, currentYear: Int): PadronData = parseText(rows(lines).joinToString("\n"), currentYear)

    fun parseText(text: String, currentYear: Int): PadronData {
        val rows = text.lines().map { norm(it).trim() }.filter { it.isNotEmpty() }
        val vinRaw = valueOf(rows, "vin") ?: valueOf(rows, "chasis") ?: valueOf(rows, "serie")
        val vinFromLabel = vinRaw?.let { findVin(it) }
        val vinAnywhere = if (vinFromLabel == null) rows.firstNotNullOfOrNull { findVin(it) } else null
        val vin = vinFromLabel ?: vinAnywhere
        val year = valueOf(rows, "anio")?.let { Regex("(19[5-9]\\d|20\\d\\d)").find(it)?.value?.toInt() }
            ?.takeIf { it in 1950..(currentYear + 1) }
        return PadronData(
            vin = vin?.first,
            make = valueOf(rows, "marca")?.let { clean(it) }?.takeIf { it.length >= 2 },
            model = valueOf(rows, "modelo")?.let { clean(it) }?.takeIf { it.isNotEmpty() },
            year = year,
            vehicleType = valueOf(rows, "tipo")?.let { clean(it) }?.takeIf { it.length >= 3 },
            vinCorrected = vin?.second == true,
        )
    }

    /** Valor de una etiqueta: lo que sigue en la misma fila (hasta la siguiente etiqueta) o, si no hay, la fila siguiente. */
    private fun valueOf(rows: List<String>, key: String): String? {
        val labels = LABELS.getValue(key).map { norm(it) }
        for ((i, row) in rows.withIndex()) {
            for (label in labels) {
                val idx = labelIndex(row, label) ?: continue
                val after = cutAtNextLabel(row.substring(idx + label.length).trimStart(' ', ':', '.', '-', '°'))
                if (after.isNotBlank()) return after.trim()
                val next = rows.getOrNull(i + 1)?.let { cutAtNextLabel(it) }
                if (!next.isNullOrBlank() && labelAtStart(next) == null) return next.trim()
                return null
            }
        }
        return null
    }

    /** Posición de la etiqueta como palabra completa ("ANO" no debe calzar dentro de "MANO"). */
    private fun labelIndex(row: String, label: String): Int? {
        var from = 0
        while (true) {
            val i = row.indexOf(label, from)
            if (i < 0) return null
            val beforeOk = i == 0 || !row[i - 1].isLetterOrDigit()
            val end = i + label.length
            val afterOk = end >= row.length || !row[end].isLetterOrDigit()
            if (beforeOk && afterOk) return i
            from = i + 1
        }
    }

    private fun labelAtStart(row: String): String? = ALL_LABELS.firstOrNull { labelIndex(row, it) == 0 }

    private fun cutAtNextLabel(value: String): String {
        var end = value.length
        for (l in ALL_LABELS) {
            val i = labelIndex(value, l) ?: continue
            // una etiqueta seguida de ":" o al menos a 2 caracteres del inicio corta el valor (fila con dos columnas)
            if (i in 1 until end) end = i
        }
        return value.substring(0, end).trim()
    }

    private fun clean(v: String): String = v.replace(Regex("^[:.\\-\\s]+"), "").replace(Regex("\\s{2,}"), " ").trim()

    /**
     * Busca un VIN de 17 caracteres en un texto. Corrige las confusiones típicas del OCR
     * (O→0, Q→0, I→1) porque esas letras no existen en un VIN. Devuelve (vin, ¿se corrigió?).
     */
    fun findVin(text: String): Pair<String, Boolean>? {
        val compact = norm(text).replace(Regex("[^A-Z0-9 ]"), " ")
        val tokens = compact.split(' ').filter { it.isNotEmpty() }
        // un VIN puede venir partido por un espacio del OCR: se prueban también pares de tokens consecutivos
        val candidates = tokens + tokens.zipWithNext { a, b -> a + b }
        for (t in candidates) {
            if (t.length != 17) continue
            val fixed = t.replace('O', '0').replace('Q', '0').replace('I', '1')
            if (VIN_CHARS.matches(fixed) && fixed.any { it.isDigit() } && fixed.any { it.isLetter() }) return fixed to (fixed != t)
        }
        return null
    }

    fun compareVin(padronVin: String?, scannerVin: String?): VinCheck {
        val p = padronVin?.takeIf { it.length == 17 }
        val s = scannerVin?.takeIf { it.length == 17 }
        return when {
            p == null && s == null -> VinCheck.NONE
            p == null -> VinCheck.ONLY_SCANNER
            s == null -> VinCheck.ONLY_PADRON
            p == s -> VinCheck.MATCH
            p.zip(s).count { (a, b) -> a != b } == 1 -> VinCheck.OCR_TYPO   // un carácter mal leído
            else -> VinCheck.MISMATCH
        }
    }
}

/** Versión del catálogo oficial de homologación propuesta para el auto. */
data class CatalogCandidate(
    val catalogoId: Int,
    val make: String,
    val model: String,
    val version: String,
    val bodyStyle: String?,
    val fuel: String?,             // GASOLINE | DIESEL | ELECTRIC | PHEV | GAS_DUAL
    val displacementL: Double?,
    val transmission: String?,
    val drive: String?,
    val homologationYear: Int?,
    val score: Double,
) {
    val subtitle: String
        get() = listOfNotNull(
            displacementL?.let { "%.1f L".format(java.util.Locale.US, it) },
            when (fuel) { "DIESEL" -> "Diésel"; "GASOLINE" -> "Bencina"; "ELECTRIC" -> "Eléctrico"; "PHEV" -> "Híbrido enchufable"; else -> null },
            transmission, drive?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")

    /** Aplica la versión elegida al perfil: el padrón es un documento oficial, así que queda como dato confirmado. */
    fun applyTo(p: VehicleProfile, year: Int?, vin: String?): VehicleProfile {
        val family = VinDecoder.familyForMake(make) ?: p.family
        return p.copy(
            vin = vin ?: p.vin,
            make = make, model = model, trim = version,
            year = year ?: p.year,
            family = family, tier = VinDecoder.tierFor(family),
            displacementL = displacementL ?: p.displacementL,
            fuel = when (fuel) { "DIESEL" -> FuelType.DIESEL; "PHEV" -> FuelType.HYBRID; "GASOLINE", "GAS_DUAL" -> FuelType.GASOLINE; else -> p.fuel },
            transmission = transmission ?: p.transmission,
            bodyStyle = bodyStyle ?: p.bodyStyle,
            catalogoId = catalogoId,
            identifiedBy = "padron",
            userConfirmed = true,
        )
    }

    companion object {
        /** ¿La primera opción es claramente mejor? Entonces se preselecciona. */
        fun clearWinner(list: List<CatalogCandidate>): CatalogCandidate? {
            val a = list.getOrNull(0) ?: return null
            val b = list.getOrNull(1) ?: return a
            return a.takeIf { it.score - b.score >= 0.08 }
        }
    }
}

data class VoteResult(val votes: Int, val total: Int, val confirmed: Boolean)
