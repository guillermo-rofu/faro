package cl.faro.brand

import kotlin.math.abs

enum class BrandLevel { INFO, WARN, CRIT }

data class BrandFinding(val id: String, val level: BrandLevel, val title: String, val detail: String)

/** Datos propios de la marca en la sesión: qué comandos respondió el auto, sus últimos valores y lo que Faro concluye. */
data class BrandState(
    val brand: String = "",
    val supported: List<BrandCommand> = emptyList(),
    val values: Map<String, Double> = emptyMap(),
    val findings: List<BrandFinding> = emptyList(),
    val exploring: Boolean = false,
    val credit: String = "",
) {
    /** Valores con nombre y unidad, agrupados (Motor, Caja, Kilometraje…), sin repetir el mismo dato leído de dos formas. */
    fun grouped(): List<Pair<String, List<Pair<BrandSignal, Double>>>> {
        val sigs = supported.flatMap { it.signals }.distinctBy { it.id }
        return sigs.mapNotNull { sg -> values[sg.id]?.let { sg to it } }
            .distinctBy { it.first.name.substringBefore(" (lectura").substringBefore(" (variante") }
            .groupBy { it.first.group }.toList()
    }
}

/**
 * Reglas prudentes sobre los datos de fábrica, por ROL (no por marca). Son datos "experimentales": un mismo
 * comando puede significar otra cosa en otro modelo, así que solo se juzgan valores creíbles y con márgenes amplios.
 */
object BrandRules {
    private val WHEEL_ORDER = listOf("FL", "FR", "RL", "RR")
    private val WHEEL_NAME = mapOf("FL" to "delantera izquierda", "FR" to "delantera derecha", "RL" to "trasera izquierda", "RR" to "trasera derecha")

    private fun byRole(values: Map<String, Double>, sigs: Map<String, BrandSignal>, role: String) =
        values.mapNotNull { (id, v) -> sigs[id]?.takeIf { it.role == role }?.let { it to v } }

    /** Kilometrajes que entrega el auto, uno por origen (más el del motor por OBD estándar si existe). */
    fun odometers(values: Map<String, Double>, sigs: Map<String, BrandSignal>, obdKm: Int? = null): List<Pair<String, Int>> {
        val brand = values.mapNotNull { (id, v) ->
            val r = sigs[id]?.role ?: return@mapNotNull null
            if (!r.startsWith("odo:") || v !in 1.0..2_000_000.0) null else r.removePrefix("odo:") to v.toInt()
        }.distinctBy { it.first }
        return brand + listOfNotNull(obdKm?.takeIf { it > 0 }?.let { "el computador del motor" to it })
    }

    /** Lectura actual de las 4 ruedas (km/h), en orden FL, FR, RL, RR. */
    fun wheels(values: Map<String, Double>, sigs: Map<String, BrandSignal>): List<Double>? {
        val byWheel = WHEEL_ORDER.associateWith { w -> byRole(values, sigs, "wheel:$w").map { it.second } }
        if (byWheel.values.any { it.isEmpty() }) return null
        return WHEEL_ORDER.map { byWheel.getValue(it).first() }
    }

    /**
     * @param wheelHistory lecturas recientes de las 4 ruedas (km/h), para no juzgar por una sola muestra.
     */
    fun evaluate(
        values: Map<String, Double>,
        sigs: Map<String, BrandSignal>,
        obdKm: Int? = null,
        wheelHistory: List<List<Double>> = emptyList(),
    ): List<BrandFinding> {
        val out = mutableListOf<BrandFinding>()

        // 1) Kilometrajes que no coinciden entre computadores: señal clásica de tablero cambiado o adulterado
        val odo = odometers(values, sigs, obdKm)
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

        // 2) Códigos borrados o batería desconectada hace muy poco: típico antes de vender para esconder fallas
        byRole(values, sigs, "dtc_clear_km").map { it.second }.filter { it in 0.0..65_000.0 }.minOrNull()?.let { d ->
            if (d < 200) out += BrandFinding(
                "dtc_cleared", BrandLevel.WARN, "Los códigos de falla se borraron hace solo ${d.toInt()} km",
                "Al borrar los códigos se apaga la luz de falla y los autodiagnósticos vuelven a cero. Si estás comprando, pregunta por qué se borraron y vuelve a escanear después de manejar unos días.",
            )
        }
        byRole(values, sigs, "bat_disc_km").map { it.second }.filter { it in 0.0..65_000.0 }.minOrNull()?.let { d ->
            if (d < 100) out += BrandFinding(
                "bat_disconnected", BrandLevel.WARN, "La batería se desconectó hace solo ${d.toInt()} km",
                "Desconectar la batería también borra memorias del motor. Puede ser un cambio de batería normal, pero si estás comprando, pregunta.",
            )
        }

        // 3) Aceite de la caja muy caliente (si dos lecturas no concuerdan, no se juzga: alguna no aplica a este modelo)
        val atf = byRole(values, sigs, "atf").map { it.second }.filter { it in -30.0..170.0 }
        if (atf.isNotEmpty() && atf.max() - atf.min() <= 25) {
            val t = atf.max()
            if (t >= 110) out += BrandFinding(
                "atf_hot", if (t >= 125) BrandLevel.CRIT else BrandLevel.WARN,
                "El aceite de la caja está muy caliente (${t.toInt()} °C)",
                "Lo normal es 70–100 °C. Si sigue subiendo, baja la exigencia (menos carga o remolque) y revisa nivel y estado del aceite de la caja.",
            )
        }

        // 4) Aceite de caja CVT gastado (contador de desgaste de las cajas CVT Jatco)
        byRole(values, sigs, "cvt_oil").map { it.second }.firstOrNull { it in 1.0..262_140.0 }?.let { d ->
            if (d >= 210_000) out += BrandFinding(
                "cvt_oil", BrandLevel.WARN, "El aceite de la caja CVT llegó a su límite de desgaste",
                "El contador de la caja marca ${"%,.0f".format(d).replace(',', '.')}; sobre 210.000 se suele recomendar el cambio de aceite CVT.",
            )
        }

        // 5) Un cilindro acumula muchas más fallas de encendido que los demás
        val misfires = values.mapNotNull { (id, v) ->
            val r = sigs[id]?.role ?: return@mapNotNull null
            if (!r.startsWith("misfire:") || v !in 0.0..254.0) null else r.removePrefix("misfire:").toIntOrNull()?.let { it to v }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
        if (misfires.size >= 3) {
            val (cyl, n) = misfires.maxBy { it.value }
            val others = misfires.filterKeys { it != cyl }.values.sorted()
            val median = others[others.size / 2]
            if (n >= 30 && n >= 3 * maxOf(median, 3.0)) out += BrandFinding(
                "misfire_cyl", BrandLevel.WARN, "El cilindro $cyl tiene fallas de encendido",
                "El motor contó ${n.toInt()} fallas en el cilindro $cyl, muchas más que en los demás. Lo típico es una bujía, una bobina o un inyector de ese cilindro.",
            )
        }

        // 6) Una rueda gira distinto que las demás (poco aire, neumático distinto o rodamiento)
        wheelDeviation(wheelHistory)?.let { (idx, pct) ->
            out += BrandFinding(
                "wheel_dev", BrandLevel.WARN, "La rueda ${WHEEL_NAME.getValue(WHEEL_ORDER[idx])} gira distinto que las demás",
                "En recta y a velocidad pareja gira un %.1f%% distinto. Suele ser poca presión, un neumático de otra medida o muy gastado; si además suena, revisa el rodamiento.".format(pct),
            )
        }

        // 7) Neumáticos con presiones muy distintas entre sí (sensores de presión de fábrica)
        val tires = byRole(values, sigs, "tire").map { it.second }.filter { it in 10.0..60.0 }
        if (tires.size >= 4 && tires.max() - tires.min() >= 5) {
            out += BrandFinding(
                "tire_pressure", BrandLevel.WARN, "Los neumáticos tienen presiones muy distintas",
                "Van de ${tires.min().toInt()} a ${tires.max().toInt()} psi. Revisa con un medidor y ajusta a lo que indica la etiqueta de la puerta del conductor.",
            )
        }

        // 8) Filtro de partículas casi lleno
        byRole(values, sigs, "dpf_charge").map { it.second }.firstOrNull { it in 80.0..101.0 }?.let { c ->
            out += BrandFinding(
                "dpf_full", BrandLevel.INFO, "El filtro de partículas está casi lleno (${c.toInt()}%)",
                "Un tramo de carretera a velocidad constante (20 minutos sobre 80 km/h) ayuda a que se limpie solo.",
            )
        }

        // 9) Mantención cerca
        byRole(values, sigs, "service_km").map { it.second }.firstOrNull { it in 0.0..30_000.0 }?.let { d ->
            if (d <= 500) out += BrandFinding(
                "service_due", BrandLevel.INFO, "Toca la mantención",
                "El auto indica que faltan ${km(d.toInt())} para la próxima mantención o cambio de aceite.",
            )
        }
        return out
    }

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
