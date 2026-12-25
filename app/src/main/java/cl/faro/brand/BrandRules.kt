package cl.faro.brand

import kotlin.math.abs

enum class BrandLevel { INFO, WARN, CRIT }

data class BrandFinding(val id: String, val level: BrandLevel, val title: String, val detail: String)

/** Datos propios de la marca en la sesión: qué comandos respondió el auto, sus últimos valores y lo que Faro concluye. */
data class BrandState(
    val supported: List<BrandCommand> = emptyList(),
    val values: Map<String, Double> = emptyMap(),
    val findings: List<BrandFinding> = emptyList(),
    val exploring: Boolean = false,
) {
    /** Valores con nombre y unidad, agrupados (Motor, Caja, Kilometraje…), en el orden del catálogo. */
    fun grouped(): List<Pair<String, List<Pair<BrandSignal, Double>>>> {
        val sigs = supported.flatMap { it.signals }.distinctBy { it.id }
        return sigs.mapNotNull { sg -> values[sg.id]?.let { sg to it } }.groupBy { it.first.group }.toList()
    }
}

/**
 * Reglas prudentes sobre los datos propios de la marca. Son datos "experimentales": un mismo comando puede
 * significar otra cosa en un modelo distinto, así que solo se juzgan valores creíbles y con márgenes amplios.
 */
object BrandRules {
    private val ATF = listOf("MITSUBISHI_ATF_T", "MITSUBISHI_AT_ATF_T", "MITSUBISHI_T_M_T")
    private val ODOMETERS = listOf(
        "MITSUBISHI_ODO" to "el tablero",
        "MITSUBISHI_ODO_784" to "el ABS",
        "MITSUBISHI_CROSS_AWC_ODO" to "el control de tracción",
    )
    private val WHEELS = listOf(
        "MITSUBISHI_ABS_FL_VSS" to "delantera izquierda", "MITSUBISHI_ABS_FR_VSS" to "delantera derecha",
        "MITSUBISHI_ABS_RL_VSS" to "trasera izquierda", "MITSUBISHI_ABS_RR_VSS" to "trasera derecha",
    )

    /** Kilometrajes que entrega el auto, con su origen (incluye el del motor por OBD si existe). */
    fun odometers(values: Map<String, Double>, obdKm: Int? = null): List<Pair<String, Int>> =
        ODOMETERS.mapNotNull { (id, who) -> values[id]?.takeIf { it in 1.0..2_000_000.0 }?.let { who to it.toInt() } } +
            listOfNotNull(obdKm?.takeIf { it > 0 }?.let { "el computador del motor" to it })

    /**
     * @param wheelHistory lecturas recientes de las 4 ruedas (km/h), para no juzgar por una sola muestra.
     */
    fun evaluate(values: Map<String, Double>, obdKm: Int? = null, wheelHistory: List<List<Double>> = emptyList()): List<BrandFinding> {
        val out = mutableListOf<BrandFinding>()

        // 1) Kilometrajes que no coinciden entre módulos: señal clásica de tablero cambiado o adulterado
        val odo = odometers(values, obdKm)
        if (odo.size >= 2) {
            val hi = odo.maxBy { it.second }
            val lo = odo.minBy { it.second }
            val gap = hi.second - lo.second
            if (gap > maxOf(1_000, (hi.second * 0.02).toInt())) {
                out += BrandFinding(
                    "odo_mismatch", BrandLevel.CRIT, "Los kilometrajes del auto no coinciden",
                    "Según ${lo.first}: ${km(lo.second)}; según ${hi.first}: ${km(hi.second)} (diferencia de ${km(gap)}). " +
                        "Puede ser un tablero cambiado o un kilometraje adulterado: pide el historial de mantenciones.",
                )
            }
        }

        // 2) Aceite de la caja muy caliente
        val atf = ATF.mapNotNull { values[it] }.filter { it in -30.0..170.0 }.maxOrNull()
        if (atf != null && atf >= 110) {
            out += BrandFinding(
                "atf_hot", if (atf >= 125) BrandLevel.CRIT else BrandLevel.WARN,
                "El aceite de la caja está muy caliente (${atf.toInt()} °C)",
                "Lo normal es 70–100 °C. Si sigue subiendo, baja la exigencia (menos carga o remolque) y revisa nivel y estado del aceite de la caja.",
            )
        }

        // 3) Aceite de caja CVT gastado (contador de desgaste de las cajas CVT Jatco que usa Mitsubishi)
        values["MITSUBISHI_CVT_OIL_DEGRADATION"]?.takeIf { it in 1.0..65_535.0 * 4 }?.let { d ->
            if (d >= 210_000) out += BrandFinding(
                "cvt_oil", BrandLevel.WARN, "El aceite de la caja CVT llegó a su límite de desgaste",
                "El contador de la caja marca ${"%,.0f".format(d).replace(',', '.')}; sobre 210.000 se suele recomendar el cambio de aceite CVT.",
            )
        }

        // 4) Una rueda gira distinto que las demás (poco aire, neumático distinto o rodamiento)
        val dev = wheelDeviation(wheelHistory)
        if (dev != null) {
            val (idx, pct) = dev
            out += BrandFinding(
                "wheel_dev", BrandLevel.WARN, "La rueda ${WHEELS[idx].second} gira distinto que las demás",
                "En recta y a velocidad pareja gira un %.1f%% distinto. Suele ser poca presión, un neumático de otra medida o muy gastado; si además suena, revisa el rodamiento.".format(pct),
            )
        }

        // 5) Filtro de partículas casi lleno
        values["MITSUBISHI_DPF_CHARGE"]?.takeIf { it in 80.0..101.0 }?.let { c ->
            out += BrandFinding(
                "dpf_full", BrandLevel.INFO, "El filtro de partículas está casi lleno (${c.toInt()}%)",
                "Un tramo de carretera a velocidad constante (20 minutos sobre 80 km/h) ayuda a que se limpie solo.",
            )
        }
        return out
    }

    /** Lectura actual de las 4 ruedas (km/h) si están todas, en orden FL, FR, RL, RR. */
    fun wheels(values: Map<String, Double>): List<Double>? = WHEELS.map { values[it.first] ?: return null }

    /**
     * ¿Hay una rueda que, en al menos 5 lecturas a más de 30 km/h, gira más de 2,5% distinto que la mediana de las otras?
     * Devuelve (índice de la rueda, desviación media en %).
     */
    fun wheelDeviation(history: List<List<Double>>): Pair<Int, Double>? {
        val usable = history.filter { w -> w.size == 4 && w.all { it > 30 } && (w.max() - w.min()) / w.average() < 0.08 }
        if (usable.size < 5) return null
        for (i in 0 until 4) {
            val devs = usable.map { w ->
                val others = w.filterIndexed { j, _ -> j != i }.sorted()
                (w[i] - others[1]) / others[1] * 100
            }
            val mean = devs.average()
            if (abs(mean) > 2.5 && devs.count { abs(it) > 2.0 } >= usable.size * 0.8) return i to abs(mean)
        }
        return null
    }

    private fun km(v: Int) = "%,d km".format(v).replace(',', '.')
}
