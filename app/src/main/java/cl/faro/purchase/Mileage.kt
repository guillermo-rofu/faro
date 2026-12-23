package cl.faro.purchase

import cl.faro.diagnosis.Severity
import java.util.Locale

/** Kilometraje del vehículo y verificaciones de coherencia (clave para compradores de usados). */
data class MileageReport(
    val ecuKm: Int?,          // odómetro leído del computador (PID 01 A6), si el auto lo entrega
    val dashboardKm: Int?,    // lo que el usuario ve en el tablero
    val bestKm: Int?,
    val source: String,
    val flags: List<MileageFlag>,
)

data class MileageFlag(val severity: Severity, val title: String, val detail: String)

object MileageCheck {

    /** Supuesto de uso promedio en Chile para estimar kilometraje cuando no hay dato (ajustable). */
    const val TYPICAL_KM_PER_YEAR = 15_000

    fun evaluate(ecuKm: Double?, dashboardKm: Int?, year: Int, currentYear: Int, ecuSource: String = "Computador del motor"): MileageReport {
        val ecu = ecuKm?.takeIf { it > 0 }?.toInt()
        val flags = mutableListOf<MileageFlag>()
        val age = if (year > 0) (currentYear - year).coerceAtLeast(0) else null

        if (ecu == null) {
            flags += MileageFlag(
                Severity.INFO, "El auto no entregó su kilometraje",
                "Buscamos en el computador del motor por OBD estándar y por UDS (y en el tablero, en Ford y Mazda). Muchas marcas lo guardan en un formato propio; se usa el kilometraje del tablero.",
            )
        }
        if (ecu != null && dashboardKm != null) {
            val diff = kotlin.math.abs(ecu - dashboardKm)
            if (diff > maxOf(500, (ecu * 0.03).toInt())) {
                flags += MileageFlag(
                    Severity.CRITICAL, "El kilometraje del tablero NO coincide con el del computador",
                    "Tablero: ${fmt(dashboardKm)} km · $ecuSource: ${fmt(ecu)} km. Puede indicar odómetro adulterado o tablero cambiado. Exige explicación y documentos.",
                )
            } else {
                flags += MileageFlag(Severity.INFO, "Kilometraje verificado", "El tablero coincide con lo que guarda el auto: $ecuSource, ${fmt(ecu)} km.")
            }
        }
        val best = ecu ?: dashboardKm
        if (best != null && age != null && age >= 3) {
            val perYear = best / age
            if (perYear < 4_000) {
                flags += MileageFlag(
                    Severity.WATCH, "Kilometraje inusualmente bajo para su antigüedad",
                    "${fmt(perYear)} km/año en $age años (lo típico es ~${fmt(TYPICAL_KM_PER_YEAR)}). Pide certificados de revisión técnica y facturas de mantención para confirmarlo.",
                )
            } else if (perYear > 35_000) {
                flags += MileageFlag(
                    Severity.INFO, "Uso intensivo",
                    "${fmt(perYear)} km/año: posible uso como taxi, app de transporte o flota. Revisa desgaste de embrague, suspensión y frenos.",
                )
            }
        }
        return MileageReport(
            ecuKm = ecu,
            dashboardKm = dashboardKm,
            bestKm = best,
            source = when {
                ecu != null -> ecuSource
                dashboardKm != null -> "Tablero (ingresado)"
                else -> "Desconocido"
            },
            flags = flags,
        )
    }

    fun estimateFromAge(year: Int, currentYear: Int): Int? =
        if (year > 0) ((currentYear - year).coerceAtLeast(1) * TYPICAL_KM_PER_YEAR) else null

    fun fmt(n: Int): String = String.format(Locale.forLanguageTag("es-CL"), "%,d", n).replace(',', '.')
}
