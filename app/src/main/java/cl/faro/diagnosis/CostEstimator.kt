package cl.faro.diagnosis

import cl.faro.vehicle.BrandTier
import cl.faro.vehicle.VehicleProfile
import java.util.Locale
import kotlin.math.roundToLong

/** Estima costos en CLP según marca (nivel de precio), antigüedad y probabilidad de cada causa. */
object CostEstimator {

    /** Tarifa hora de mano de obra en talleres independientes (CLP). */
    fun laborRate(tier: BrandTier): LongRange = when (tier) {
        BrandTier.ECONOMY -> 20_000L..32_000L
        BrandTier.STANDARD -> 22_000L..38_000L
        BrandTier.EURO -> 28_000L..48_000L
        BrandTier.PREMIUM -> 40_000L..75_000L
    }

    fun partsFactor(p: VehicleProfile, currentYear: Int): Double {
        val tier = when (p.tier) {
            BrandTier.ECONOMY -> 0.85
            BrandTier.STANDARD -> 1.0
            BrandTier.EURO -> 1.3
            BrandTier.PREMIUM -> 1.9
        }
        val age = if (p.year > 0) currentYear - p.year else 8
        val ageFactor = when {
            age >= 15 -> 0.85   // abundan repuestos alternativos
            age <= 3 -> 1.15    // suele exigirse repuesto original
            else -> 1.0
        }
        return tier * ageFactor
    }

    fun price(item: RepairItem, p: VehicleProfile, currentYear: Int): CostRange {
        val f = partsFactor(p, currentYear)
        val rate = laborRate(p.tier)
        val min = item.partsMin * f + item.laborMinH * rate.first
        val max = item.partsMax * f + item.laborMaxH * rate.last
        return CostRange(round(min), round(max), round(min * 0.55 + max * 0.45))
    }

    /** Precio de una reparación: mercado (IA o cotizaciones) si existe; si no, la referencia local. */
    fun priceFor(key: String, p: VehicleProfile, currentYear: Int, market: Map<String, MarketPrice>): Pair<CostRange, PriceSource> {
        val m = market[key]
        if (m != null && m.source != PriceSource.LOCAL && m.min > 0 && m.max >= m.min) {
            return CostRange(m.min, m.max, round(m.min * 0.55 + m.max * 0.45)) to m.source
        }
        return price(RepairCatalog[key], p, currentYear) to PriceSource.LOCAL
    }

    fun priceFinding(
        finding: Finding,
        p: VehicleProfile,
        currentYear: Int,
        market: Map<String, MarketPrice> = emptyMap(),
    ): PricedFinding {
        if (finding.causes.isEmpty()) return PricedFinding(finding, emptyList(), null)
        val total = finding.causes.sumOf { it.probability }.takeIf { it > 0 } ?: 1.0
        val priced = finding.causes
            .map {
                val item = RepairCatalog[it.repairKey]
                val (cost, source) = priceFor(item.key, p, currentYear, market)
                val m = market[item.key]
                PricedCause(item, it.probability / total, cost, source, m?.parts.orEmpty(), m?.laborHours)
            }
            .sortedByDescending { it.probability }
        val likely = priced.filter { it.probability >= 0.18 }.ifEmpty { priced.take(1) }
        val cost = CostRange(
            min = likely.minOf { it.cost.min },
            max = likely.maxOf { it.cost.max },
            expected = round(priced.sumOf { it.probability * it.cost.expected }),
        )
        return PricedFinding(finding, priced, cost)
    }

    private fun round(v: Double): Long = ((v / 1000.0).roundToLong()) * 1000L

    private val clp: Locale = Locale.forLanguageTag("es-CL")

    fun formatClp(v: Long): String = "$" + String.format(clp, "%,d", v).replace(',', '.')

    fun formatRange(r: CostRange): String =
        if (r.max == r.min) formatClp(r.min) else "${formatClp(r.min)} – ${formatClp(r.max)}"
}
