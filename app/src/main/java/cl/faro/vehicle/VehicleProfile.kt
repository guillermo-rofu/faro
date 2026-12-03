package cl.faro.vehicle

import kotlinx.serialization.Serializable

@Serializable
enum class FuelType(val label: String) { GASOLINE("Bencina"), DIESEL("Diésel"), HYBRID("Híbrido") }

@Serializable
enum class Aspiration(val label: String) { NATURAL("Atmosférico"), TURBO("Turbo") }

/** Nivel de precio de repuestos/mano de obra en Chile según marca. */
@Serializable
enum class BrandTier(val label: String) {
    ECONOMY("Económico"), STANDARD("Estándar"), EURO("Europeo"), PREMIUM("Premium")
}

/** Familias de fabricantes: ajustan rangos de sensores (termostatos, carga inteligente, etc.). */
@Serializable
enum class BrandFamily {
    VAG, BMW_MINI, MERCEDES, VOLVO, JLR, PORSCHE, STELLANTIS, RENAULT, FIAT, FORD, GM,
    TOYOTA, HONDA, NISSAN, MAZDA, SUBARU, MITSUBISHI, SUZUKI, HYUNDAI_KIA, KGM, CHINESE, TESLA, OTHER
}

@Serializable
data class VehicleProfile(
    val vin: String = "",
    val make: String = "Vehículo",
    val model: String = "",
    val year: Int = 0,
    val region: String = "",
    val family: BrandFamily = BrandFamily.OTHER,
    val tier: BrandTier = BrandTier.STANDARD,
    val displacementL: Double = 1.6,
    val cylinders: Int = 4,
    val fuel: FuelType = FuelType.GASOLINE,
    val aspiration: Aspiration = Aspiration.NATURAL,
    val userConfirmed: Boolean = false,
    // Completados desde la ficha del VIN (NHTSA / IA)
    val trim: String = "",
    val engine: String = "",
    val transmission: String = "",
    val timingDrive: String = "unknown",   // chain | belt | unknown
    // Identificación oficial (catálogo de homologación, vía padrón o VIN aprendido)
    val bodyStyle: String = "",            // código de BodyStyle: SUV, Sedan, Pickup, 4x4…
    val catalogoId: Int = 0,
    val identifiedBy: String = "",         // padron | catalogo | vin | manual
) {
    val displayName: String
        get() = listOf(make, model, if (year > 0) year.toString() else "").filter { it.isNotBlank() }.joinToString(" ")
}
