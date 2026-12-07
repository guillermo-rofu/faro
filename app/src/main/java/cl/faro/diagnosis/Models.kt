package cl.faro.diagnosis

import cl.faro.obd.MonitorStatus
import cl.faro.obd.Sensor
import cl.faro.vehicle.RangeProfile
import cl.faro.vehicle.VehicleProfile

enum class Severity(val label: String, val penalty: Double) {
    INFO("Informativo", 0.0),
    WATCH("Vigilar", 6.0),
    WARNING("Atención", 16.0),
    CRITICAL("Crítico", 38.0),
}

enum class VehicleSystem(val label: String, val weight: Double) {
    ENGINE("Motor", 0.25),
    FUEL_AIR("Aire y combustible", 0.20),
    COOLING("Refrigeración", 0.20),
    ELECTRICAL("Sistema eléctrico", 0.15),
    EMISSIONS("Emisiones", 0.20),
}

/** Causa probable con su probabilidad (0..1) y la clave de reparación en [RepairCatalog]. */
data class Cause(val repairKey: String, val probability: Double)

data class Finding(
    val id: String,
    val title: String,
    val system: VehicleSystem,
    val severity: Severity,
    val confidence: Double,
    val evidence: List<String>,
    val causes: List<Cause>,
    val recommendation: String,
    val dtc: String? = null,
    /** Códigos que confirman este hallazgo; si aparecen, se fusionan en vez de duplicarse. */
    val relatedDtcs: Set<String> = emptySet(),
)

/** Una lectura completa (últimos valores conocidos de cada sensor) en un instante. */
data class Sample(val t: Long, val v: Map<Sensor, Double>) {
    operator fun get(s: Sensor): Double? = v[s]
}

data class AnalysisInput(
    val samples: List<Sample>,
    val storedDtcs: List<String>,
    val pendingDtcs: List<String>,
    val monitor: MonitorStatus?,
    val profile: VehicleProfile,
    val ranges: RangeProfile,
    /** Modo 0A: códigos que el auto mantiene hasta comprobar que la falla se reparó (no se pueden borrar con un scanner). */
    val permanentDtcs: List<String> = emptyList(),
)

data class CostRange(val min: Long, val max: Long, val expected: Long)

/** De dónde viene un precio: tabla local, IA con búsqueda web (Gemini) o cotizaciones reales de talleres. */
enum class PriceSource(val label: String) { LOCAL("Referencia local"), AI("IA + búsqueda web"), QUOTES("Cotizaciones reales") }

/**
 * Repuesto publicado en una tienda chilena, encontrado por la búsqueda web.
 * [verified] = la tienda aparece entre las páginas que la búsqueda realmente consultó.
 */
data class PartOffer(
    val name: String,
    val brand: String,
    val partNumber: String,
    val priceClp: Long,
    val store: String,
    val url: String,
    val verified: Boolean,
)

/** Precio de mercado para una reparación de un vehículo concreto (llega desde el backend). */
data class MarketPrice(
    val key: String,
    val min: Long,
    val max: Long,
    val source: PriceSource,
    val confidence: String = "",
    val notes: String = "",
    val sources: List<String> = emptyList(),
    val laborHours: Double? = null,
    val parts: List<PartOffer> = emptyList(),
)

data class PricedCause(
    val repair: RepairItem,
    val probability: Double,
    val cost: CostRange,
    val source: PriceSource = PriceSource.LOCAL,
    val offers: List<PartOffer> = emptyList(),
    val laborHours: Double? = null,
)

data class PricedFinding(val finding: Finding, val causes: List<PricedCause>, val cost: CostRange?)

enum class DataConfidence(val label: String, val hint: String) {
    LOW("Baja", "Deja el motor llegar a temperatura y conduce unos minutos para un análisis confiable."),
    MEDIUM("Media", "Falta manejo en carretera o ciudad a velocidad constante para completar el análisis."),
    HIGH("Alta", "Hay suficientes datos en ralentí y en marcha."),
}

data class HealthReport(
    val score: Int,
    val label: String,
    val bySystem: Map<VehicleSystem, Int>,
    val confidence: DataConfidence,
)

data class AnalysisResult(
    val timestamp: Long,
    val findings: List<PricedFinding>,
    val health: HealthReport,
    val nextRepair: PricedFinding?,
    val totalExpected: CostRange?,
    val sampleCount: Int,
)
