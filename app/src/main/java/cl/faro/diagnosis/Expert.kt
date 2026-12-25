package cl.faro.diagnosis

import cl.faro.obd.Sensor
import cl.faro.obd.TestResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

/** Opinión del "mecánico experto" (IA) sobre el conjunto de datos de la sesión. */
data class ExpertHypothesis(
    val title: String,
    val system: String,
    val probability: Double,
    val severity: Severity,
    val urgency: String,
    val evidence: List<String>,
    val against: List<String>,
    val confirm: List<String>,
    val repairKeys: List<String>,
)

/** Lo que opina la IA de un patrón cruzado que encontró el teléfono: lo confirma, lo descarta o tiene dudas. */
data class PatternReview(val id: String, val verdict: String, val reason: String)

data class ExpertOpinion(
    val summary: String,
    val overall: String,          // bueno | regular | malo
    val confidence: String,       // alta | media | baja
    val hypotheses: List<ExpertHypothesis>,
    val normalForModel: List<String>,
    val checks: List<String>,
    val suggestedTests: List<String>,
    val dataGaps: List<String>,
    val model: String,
    val createdAt: Long,
    val patternReview: List<PatternReview> = emptyList(),
    /** El diagnóstico contado en palabras simples para el dueño. */
    val story: ExpertStory? = null,
)

/**
 * Resume la sesión como la vería un mecánico en la pantalla del scanner: cada sensor por condición de manejo
 * (frío, ralentí caliente, crucero, alta carga, motor apagado) con promedio, mínimo, máximo y variación,
 * más códigos, autodiagnósticos del auto, pruebas guiadas y lo que ya encontró el motor de reglas.
 * Solo números y textos técnicos: sin VIN ni datos personales.
 */
object ExpertSummary {
    /** Autos del grupo VW: módulos que el gateway espera y no responden, o con fallas guardadas. */
    fun withGateway(summary: JsonObject, g: cl.faro.obd.GatewayList?): JsonObject =
        if (g == null) summary else JsonObject(summary + buildJsonObject { put("gatewayList", g.summary()) })

    /** Agrega los datos propios de la marca (OBDb) y lo que Faro concluyó de ellos. */
    fun withBrand(summary: JsonObject, brand: cl.faro.brand.BrandState?): JsonObject {
        if (brand == null || brand.values.isEmpty()) return summary
        val data = brand.grouped().flatMap { (_, items) -> items }.take(30)
        return JsonObject(summary + buildJsonObject {
            putJsonArray("brandData") { data.forEach { (sg, v) -> add(JsonPrimitive("${sg.group} · ${sg.name}: ${sg.format(v)}")) } }
            putJsonArray("brandFindings") { brand.findings.forEach { f -> add(JsonPrimitive("${f.title}. ${f.detail}")) } }
        })
    }


    private fun r(x: Double) = round(x * 100) / 100

    fun conditions(input: AnalysisInput): Map<String, List<Sample>> {
        val warmT = input.ranges.warmThreshold
        val running = input.samples.filter { (it[Sensor.RPM] ?: 0.0) > 400 }
        val warm = running.filter { (it[Sensor.COOLANT_TEMP] ?: 0.0) >= warmT }
        return linkedMapOf(
            "motor_frio" to running.filter { (it[Sensor.COOLANT_TEMP] ?: 0.0) < warmT },
            "ralenti_caliente" to warm.filter { (it[Sensor.SPEED] ?: 0.0) < 3 && (it[Sensor.THROTTLE] ?: 0.0) < 20 },
            "crucero" to warm.filter { (it[Sensor.SPEED] ?: 0.0) in 35.0..120.0 && (it[Sensor.ENGINE_LOAD] ?: 40.0) in 15.0..75.0 },
            "alta_carga" to warm.filter { (it[Sensor.ENGINE_LOAD] ?: 0.0) >= 70 },
            "motor_apagado" to input.samples.filter { it.v.containsKey(Sensor.RPM) && (it[Sensor.RPM] ?: 0.0) < 100 },
        ).filterValues { it.size >= 5 }
    }

    /** Contadores y datos que no dependen de cómo se maneja: se envían una sola vez. */
    private val GENERAL = setOf(
        Sensor.DIST_MIL, Sensor.DIST_SINCE_CLEAR, Sensor.WARMUPS_SINCE_CLEAR, Sensor.TIME_SINCE_CLEAR, Sensor.TIME_MIL_ON,
        Sensor.FUEL_LEVEL, Sensor.BARO, Sensor.AMBIENT_TEMP, Sensor.ODOMETER, Sensor.TORQUE_REF, Sensor.RUN_TIME, Sensor.ETHANOL,
    )

    fun build(
        input: AnalysisInput,
        result: AnalysisResult?,
        selfTests: List<TestResult>?,
        guided: Map<String, TestVerdict>,
        protocol: String,
        modules: List<cl.faro.obd.EcuModule>? = null,
        symptoms: List<String> = emptyList(),
        symptomsText: String = "",
    ): JsonObject = buildJsonObject {
        if (symptoms.isNotEmpty()) putJsonArray("symptoms") { symptoms.forEach { add(JsonPrimitive(it)) } }
        if (symptomsText.isNotBlank()) put("symptomsText", symptomsText.take(600))
        val running = input.samples.filter { (it[Sensor.RPM] ?: 0.0) > 400 }
        val minutes = if (running.size >= 2) (running.last().t - running.first().t) / 60_000.0 else 0.0
        put("runMinutes", r(minutes))
        put("samples", input.samples.size)
        put("protocol", protocol)
        putJsonObject("conditions") {
            val general = GENERAL.mapNotNull { s -> input.samples.lastOrNull { it.v.containsKey(s) }?.get(s)?.let { s to it } }
            if (general.isNotEmpty()) putJsonObject("datos_generales") {
                for ((s, v) in general) putJsonObject(s.label) {
                    put("unit", s.unit); put("mean", r(v)); put("min", r(v)); put("max", r(v)); put("sd", 0.0); put("n", 1)
                }
            }
            for ((cond, list) in conditions(input)) {
                putJsonObject(cond) {
                    val sensors = list.flatMap { it.v.keys }.toSet().filter { it.describe == null && it !in GENERAL }.sortedBy { it.ordinal }
                    for (s in sensors) {
                        val vals = list.mapNotNull { it[s] }
                        if (vals.size < 3) continue
                        val mean = vals.average()
                        val sd = sqrt(vals.sumOf { (it - mean) * (it - mean) } / max(1, vals.size - 1))
                        putJsonObject(s.label) {
                            put("unit", s.unit)
                            put("mean", r(mean)); put("min", r(vals.min())); put("max", r(vals.max())); put("sd", r(sd))
                            put("n", vals.size)
                        }
                    }
                    // lazo cerrado: porcentaje del tiempo en que la ECU corrige la mezcla con la sonda O2
                    val fs = list.mapNotNull { it[Sensor.FUEL_SYSTEM] }
                    if (fs.size >= 5) putJsonObject("Lazo cerrado (% del tiempo)") {
                        val pct = fs.count { it.toInt() == 2 } * 100.0 / fs.size
                        put("unit", "%"); put("mean", r(pct)); put("min", r(pct)); put("max", r(pct)); put("sd", 0.0); put("n", fs.size)
                    }
                }
            }
        }
        putJsonObject("dtcs") {
            putJsonArray("stored") { input.storedDtcs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
            putJsonArray("pending") { input.pendingDtcs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
            putJsonArray("permanent") { input.permanentDtcs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        }
        input.monitor?.let { m ->
            putJsonObject("monitors") { put("milOn", m.milOn); put("available", m.monitorsAvailable); put("incomplete", m.monitorsIncomplete) }
        }
        putJsonArray("selfTests") {
            selfTests.orEmpty().filter { !it.notRun }.sortedBy { it.passed }.take(40).forEach { t ->
                addJsonObject {
                    put("component", t.component); put("test", t.testName); put("value", r(t.value)); put("min", r(t.min)); put("max", r(t.max))
                    put("unit", t.unit); put("passed", t.passed)
                }
            }
        }
        putJsonArray("guided") {
            guided.forEach { (id, v) ->
                addJsonObject {
                    put("test", id); put("level", v.level.name); put("headline", v.headline)
                    putJsonArray("details") { v.details.take(3).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                }
            }
        }
        // Autos del grupo VW: lo que dice la lista de instalación del gateway se agrega en withGateway()
        // ¿Algún módulo tiene grabado el VIN de otro auto? (pieza usada, reemplazada o tablero cambiado)
        modules?.let { cl.faro.obd.Uds.vinCheck(it, null) }?.takeIf { it.hasIssue }?.let { put("moduleVinCheck", it.summary()) }
        // Otros módulos del auto (ABS, airbag, carrocería, transmisión…) con sus códigos
        putJsonArray("modules") {
            modules.orEmpty().take(20).forEach { m ->
                addJsonObject {
                    put("name", m.displayName); put("address", m.address)
                    putJsonArray("dtcs") {
                        m.dtcs.orEmpty().take(10).forEach { d ->
                            addJsonObject {
                                put("code", d.full); put("status", d.statusLabel); put("description", d.description)
                                val detail = d.statusLines + d.history?.lines().orEmpty()
                                if (detail.isNotEmpty()) put("detail", detail.joinToString(" "))
                            }
                        }
                    }
                }
            }
        }
        putJsonArray("localFindings") {
            result?.findings.orEmpty().take(14).forEach { pf ->
                addJsonObject {
                    put("id", pf.finding.id); put("kind", pf.finding.kind.name); put("system", pf.finding.system.name)
                    put("severity", pf.finding.severity.name); put("title", pf.finding.title)
                    putJsonArray("evidence") { pf.finding.evidence.take(4).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                }
            }
        }
        // Puntaje integral: nota final, nota por sistema y cobertura (la IA lo comenta, no lo cambia)
        result?.health?.let { h ->
            putJsonObject("health") {
                put("score", h.score); put("explanation", h.explanation)
                h.coverage?.let { put("coverage", it.text()) }
                putJsonArray("systems") {
                    h.systems.forEach { sh ->
                        addJsonObject {
                            put("system", sh.system.name); put("label", sh.system.label)
                            sh.score?.let { put("score", it) }
                            put("coverage", r(sh.coverage)); put("reason", sh.reason)
                        }
                    }
                }
            }
        }
    }
}
