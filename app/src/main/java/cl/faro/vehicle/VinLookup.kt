package cl.faro.vehicle

/**
 * Ficha técnica obtenida desde el VIN por el backend: registro oficial NHTSA y, para lo que falte, Gemini.
 * [fieldSources] dice de dónde salió cada dato ("nhtsa" o "ai") para mostrarlo con honestidad.
 */
data class VinLookup(
    val make: String?,
    val model: String?,
    val trim: String?,
    val year: Int?,
    val bodyType: String?,
    val engine: String?,
    val displacementL: Double?,
    val cylinders: Int?,
    val fuel: String?,            // GASOLINE | DIESEL | HYBRID | ELECTRIC
    val turbo: Boolean?,
    val transmission: String?,
    val drive: String?,
    val timingDrive: String,
    val plantCountry: String?,
    val fieldSources: Map<String, String>,
    val aiConfidence: String?,
    val sources: List<String>,
) {
    val isElectric: Boolean get() = fuel == "ELECTRIC"
    val hasAnyData: Boolean get() = listOfNotNull(make, model, year, displacementL, cylinders, fuel).isNotEmpty()

    fun sourceOf(field: String): String? = fieldSources[field]

    /**
     * Completa el perfil con la ficha. Si el usuario ya confirmó sus datos, solo rellena lo que esté vacío;
     * nunca pisa una corrección manual.
     */
    fun applyTo(p: VehicleProfile): VehicleProfile {
        val confirmed = p.userConfirmed
        val unknownMake = p.make.isBlank() || p.make == "Vehículo" || p.make == "Fabricante no identificado"
        return p.copy(
            make = if (unknownMake && make != null) prettify(make) else p.make,
            model = if (p.model.isBlank() && model != null) model else p.model,
            year = if ((!confirmed || p.year <= 0) && year != null) year else p.year,
            displacementL = if (!confirmed && displacementL != null) displacementL else p.displacementL,
            cylinders = if (!confirmed && cylinders != null) cylinders else p.cylinders,
            fuel = if (!confirmed) when (fuel) {
                "GASOLINE" -> FuelType.GASOLINE
                "DIESEL" -> FuelType.DIESEL
                "HYBRID" -> FuelType.HYBRID
                else -> p.fuel
            } else p.fuel,
            aspiration = if (!confirmed && turbo != null) (if (turbo) Aspiration.TURBO else Aspiration.NATURAL) else p.aspiration,
            trim = trim ?: p.trim,
            engine = engine ?: p.engine,
            transmission = transmission ?: p.transmission,
            timingDrive = if (timingDrive == "chain" || timingDrive == "belt") timingDrive else p.timingDrive,
        )
    }

    companion object {
        private val keepUpper = setOf("BMW", "KIA", "MG", "BYD", "JAC", "DFSK", "GMC", "RAM", "DS", "KGM", "GAC", "JMC")

        fun prettify(make: String): String = make.trim().split(" ").joinToString(" ") { w ->
            if (w.uppercase() in keepUpper) w.uppercase()
            else w.lowercase().replaceFirstChar { it.titlecase() }
        }
    }
}
