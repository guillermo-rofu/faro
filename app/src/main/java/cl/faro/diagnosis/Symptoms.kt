package cl.faro.diagnosis

import cl.faro.obd.Sensor

/**
 * Lo que el dueño nota en el auto ("chilla al doblar", "pierde fuerza"). Cada síntoma dice qué sensores vigilar más seguido,
 * qué pruebas guiadas lo confirman o descartan, qué hallazgos y códigos calzan con él y qué no puede ver un escáner.
 */
data class Symptom(
    val id: String,
    val label: String,
    val tests: List<String> = emptyList(),
    val focus: List<Sensor> = emptyList(),
    val findings: Set<String> = emptySet(),
    val codePrefixes: List<String> = emptyList(),
    /** Lo que conviene saber o revisar fuera del escáner. */
    val tip: String,
)

enum class CheckStatus { CONFIRMED, NOT_SEEN, PENDING }

/** Lo que Faro entendió de la descripción del dueño. */
data class SymptomTriage(
    val ids: List<String>,
    val summary: String,
    val questions: List<String> = emptyList(),
    val outside: String = "",
    val urgent: Boolean = false,
    val fromAi: Boolean = false,
)

data class SymptomCheck(val symptom: Symptom, val status: CheckStatus, val lines: List<String>)

object Symptoms {

    val all = listOf(
        Symptom("squeal_turn", "Chillido al doblar o al acelerar", listOf("steering", "charging"),
            listOf(Sensor.BATTERY_VOLTAGE, Sensor.RPM), setOf("charging_low"),
            tip = "Lo más común es la correa de accesorios o el líquido de dirección bajo. En un 4x4, en pavimento usa 2H o 4H (no 4HLc)."),
        Symptom("click_turn", "Golpeteo (tac-tac) al doblar",
            tip = "Suele ser una homocinética del eje delantero. El escáner no la ve: un mecánico la revisa en minutos con el auto levantado."),
        Symptom("slipping", "Sube de revoluciones pero no avanza", listOf("gearbox"),
            listOf(Sensor.RPM, Sensor.SPEED, Sensor.THROTTLE), codePrefixes = listOf("P07", "P08", "P09"),
            tip = "En una caja manual suele ser el embrague; en una automática, el aceite de la caja o desgaste interno."),
        Symptom("harsh_shift", "Cambios bruscos o que se demoran", listOf("gearbox"),
            listOf(Sensor.RPM, Sensor.SPEED, Sensor.THROTTLE), codePrefixes = listOf("P07"),
            tip = "En una automática, revisa el nivel y el color del aceite de la caja: debe ser rojizo y sin olor a quemado."),
        Symptom("low_power", "Pierde fuerza o le cuesta en las subidas", listOf("rail", "vacuum", "pedal"),
            listOf(Sensor.MAP, Sensor.BOOST_ACTUAL, Sensor.BOOST_CMD, Sensor.FUEL_RAIL, Sensor.FUEL_RAIL_ABS, Sensor.MAF, Sensor.ENGINE_LOAD, Sensor.THROTTLE),
            setOf("underboost", "boost_under", "rail_low", "rail_no_build", "trend_rail", "maf_low", "dpf_loaded", "egr_error", "lean", "timing_retard", "misfire_cyl", "rough_idle"),
            listOf("P0299", "P0087", "P0093", "P0401", "P2002", "P2463", "P010", "P030"),
            tip = "Si además sale humo negro, apunta al turbo, al filtro de aire o a los inyectores."),
        Symptom("hard_start", "Le cuesta partir", listOf("cranking", "battery", "rail"),
            listOf(Sensor.BATTERY_VOLTAGE, Sensor.RPM, Sensor.COOLANT_TEMP), setOf("battery_weak", "charging_low", "trend_battery", "rail_low"),
            listOf("P0335", "P0340", "P038", "P067", "P0087"),
            tip = "En un diésel que cuesta en las mañanas frías, también pueden ser las bujías de precalentamiento."),
        Symptom("rough_idle", "Tiembla cuando está detenido", listOf("vacuum", "o2"),
            listOf(Sensor.RPM, Sensor.STFT_B1, Sensor.LTFT_B1, Sensor.MAF, Sensor.MAP), setOf("rough_idle", "misfire_cyl", "lean", "rich", "egr_error"),
            listOf("P030", "P0505", "P0506", "P0507", "P0171", "P0172", "P040"),
            tip = "Si tiembla solo con el aire acondicionado encendido, puede ser el control de ralentí o un soporte de motor gastado."),
        Symptom("high_fuel", "Gasta más combustible que antes", listOf("vacuum", "o2"),
            listOf(Sensor.STFT_B1, Sensor.LTFT_B1, Sensor.COOLANT_TEMP, Sensor.MAF, Sensor.FUEL_RATE),
            setOf("rich", "thermostat_open", "trend_warmup", "o2_upstream", "catalyst", "dpf_loaded"), listOf("P0172", "P0128", "P013", "P2463"),
            tip = "Revisa también la presión de los neumáticos y el filtro de aire: son causas baratas y comunes."),
        Symptom("smoke", "Sale humo por el escape", listOf("rail"),
            listOf(Sensor.FUEL_RAIL, Sensor.BOOST_ACTUAL, Sensor.MAF, Sensor.EGT_B1S1, Sensor.DPF_DELTA_P),
            setOf("rich", "dpf_loaded", "egr_error", "underboost"), listOf("P2002", "P2463", "P040"),
            tip = "Negro: exceso de combustible o falta de aire. Azul: quema aceite. Blanco espeso con olor dulce: posible refrigerante, revisar pronto."),
        Symptom("overheat", "Sube la temperatura del motor", emptyList(),
            listOf(Sensor.COOLANT_TEMP, Sensor.INTAKE_TEMP, Sensor.OIL_TEMP, Sensor.RPM), setOf("overheat"), listOf("P0217", "P0118", "P0480", "P0128"),
            tip = "Si la aguja llega al rojo, detente y apaga el motor. Revisa el nivel de refrigerante solo con el motor frío."),
        Symptom("battery", "La batería se descarga o se enciende su luz", listOf("battery", "cranking", "charging"),
            listOf(Sensor.BATTERY_VOLTAGE), setOf("battery_weak", "charging_low", "trend_battery"), listOf("P0562", "P0563", "P0620"),
            tip = "Si se descarga tras varios días detenido, puede haber un consumo escondido: se mide con un amperímetro en el taller."),
        Symptom("vibration", "Vibra a cierta velocidad",
            tip = "Casi siempre es el balanceo de las ruedas, un neumático deformado o el cardán. El escáner no lo ve."),
        Symptom("brake_noise", "Ruido al frenar",
            tip = "Son pastillas o discos, y el escáner no los ve. Si es un chirrido metálico, revísalo pronto."),
        Symptom("warning_light", "Se encendió una luz en el tablero", codePrefixes = listOf("P", "C", "B", "U"),
            tip = "Escanea también los otros computadores en En vivo, Módulos: algunas luces (ABS, airbag) no vienen del motor."),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** Palabras que delatan cada síntoma, para entender la descripción sin internet. */
    private val KEYWORDS: Map<String, List<String>> = mapOf(
        "squeal_turn" to listOf("chill", "rechin", "chirri", "silb", "correa"),
        "click_turn" to listOf("tac", "golpete", "clic", "clac", "homocin"),
        "slipping" to listOf("patin", "revoluciona", "no avanza", "se acelera solo", "embrague"),
        "harsh_shift" to listOf("cambio", "caja", "brusco", "tirón", "tiron", "pega"),
        "low_power" to listOf("fuerza", "potencia", "subida", "no tira", "lento", "debil", "débil"),
        "hard_start" to listOf("partir", "arranca", "arrancar", "parte mal", "no parte"),
        "rough_idle" to listOf("tiembla", "ralent", "detenido vibra", "inestable"),
        "high_fuel" to listOf("gasta", "consumo", "rinde", "bencina", "petróleo", "petroleo"),
        "smoke" to listOf("humo", "humea"),
        "overheat" to listOf("temperatura", "calienta", "hierve", "recalienta"),
        "battery" to listOf("bater", "descarga", "alternador"),
        "vibration" to listOf("vibra", "volante tiembla", "balance"),
        "brake_noise" to listOf("fren"),
        "warning_light" to listOf("luz", "testigo", "check", "tablero"),
    )

    /** Respaldo sin internet: busca palabras clave en lo que escribió el dueño. */
    fun match(text: String): SymptomTriage {
        val t = text.lowercase()
        val ids = KEYWORDS.filter { (_, words) -> words.any { it in t } }.keys.toMutableList()
        if ("squeal_turn" in ids && "brake_noise" in ids && "fren" !in t.replace("frenos", "fren")) ids -= "brake_noise"
        if ("vibration" in ids && "rough_idle" in ids && "detenid" !in t) ids -= "rough_idle"
        return SymptomTriage(ids.take(4), if (ids.isEmpty()) "No reconocimos síntomas conocidos en lo que escribiste." else "Entendimos: " + ids.mapNotNull { byId(it)?.label?.lowercase() }.joinToString(", ") + ".")
    }

    /** Sensores a leer en cada vuelta por los síntomas marcados. */
    fun focusSensors(ids: Collection<String>): Set<Sensor> = ids.mapNotNull(::byId).flatMap { it.focus }.toSet()

    /** Pruebas guiadas que confirman o descartan los síntomas marcados, en orden de prioridad. */
    fun recommendedTests(ids: Collection<String>, available: List<GuidedTest>): List<GuidedTest> {
        val wanted = ids.mapNotNull(::byId).flatMap { it.tests }.distinct()
        return wanted.mapNotNull { id -> available.firstOrNull { it.id == id } }
    }

    /** Cruza cada síntoma con lo que vio el escáner: lo confirma, no lo ve o falta una prueba. */
    fun check(ids: Collection<String>, analysis: AnalysisResult?, guided: Map<String, TestVerdict>, available: List<GuidedTest>): List<SymptomCheck> =
        ids.mapNotNull(::byId).map { s ->
            val lines = mutableListOf<String>()
            var confirmed = false
            var cleared = false
            val matches = analysis?.findings.orEmpty().filter { pf ->
                val f = pf.finding
                f.id in s.findings || (f.dtc != null && s.codePrefixes.any { f.dtc.startsWith(it) })
            }
            matches.take(3).forEach { pf ->
                confirmed = true
                lines += "Coincide con lo que vio Faro: ${PlainLanguage.translate(pf).title}."
            }
            for (tid in s.tests) {
                val v = guided[tid] ?: continue
                val title = GuidedTests.byId(tid)?.title ?: tid
                when (v.level) {
                    TestLevel.WARN, TestLevel.FAIL -> { confirmed = true; lines += "Prueba $title: ${v.headline}." }
                    TestLevel.OK -> { cleared = true; lines += "Prueba $title: salió bien (${v.headline.replaceFirstChar { it.lowercase() }})." }
                    TestLevel.INCONCLUSIVE -> {}
                }
            }
            val pending = s.tests.filter { it !in guided && available.any { a -> a.id == it } }
            if (!confirmed && pending.isNotEmpty()) {
                lines += "Para confirmarlo o descartarlo: prueba ${pending.joinToString(" y ") { GuidedTests.byId(it)?.title ?: it }} (en Pruebas)."
            }
            lines += s.tip
            val status = when {
                confirmed -> CheckStatus.CONFIRMED
                cleared || (analysis != null && s.tests.isEmpty() && s.findings.isNotEmpty()) -> CheckStatus.NOT_SEEN
                else -> CheckStatus.PENDING
            }
            SymptomCheck(s, status, lines)
        }
}
