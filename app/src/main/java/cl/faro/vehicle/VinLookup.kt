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
    val aiStatus: String = "not_needed",   // ok | not_needed | motivo del fallo
    val bodyStyle: String? = null,         // carrocería Faro (catálogo chileno)
    val catalogoId: Int? = null,           // versión exacta, cuando padrones de otros usuarios ya confirmaron este VIN
) {
    /** El modelo salió del catálogo oficial chileno gracias a padrones confirmados. */
    val fromCatalog: Boolean get() = catalogoId != null && fieldSources["model"] == "catalogo"

    /** Motivo legible si la IA debía completar datos y no pudo; null si todo bien. */
    val aiProblem: String? get() = aiStatus.takeIf { it != "ok" && it != "not_needed" && it.isNotBlank() }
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
            // El año del perfil viene del decodificador local, que acierta también en autos no norteamericanos
            year = if (p.year <= 0 && year != null) year else p.year,
            displacementL = if (!confirmed && displacementL != null) displacementL else p.displacementL,
            cylinders = if (!confirmed && cylinders != null) cylinders else p.cylinders,
            fuel = if (!confirmed) when (fuel) {
                "GASOLINE" -> FuelType.GASOLINE
                "DIESEL" -> FuelType.DIESEL
                "HYBRID" -> FuelType.HYBRID
                else -> p.fuel
            } else p.fuel,
            aspiration = if (!confirmed && turbo != null) (if (turbo) Aspiration.TURBO else Aspiration.NATURAL) else p.aspiration,
            // la versión y transmisión elegidas desde el padrón (catálogo oficial) mandan sobre NHTSA/Gemini
            trim = if (p.identifiedBy == "padron" && p.trim.isNotBlank()) p.trim else trim ?: p.trim,
            engine = engine ?: p.engine,
            transmission = if (p.identifiedBy == "padron" && p.transmission.isNotBlank()) p.transmission else transmission ?: p.transmission,
            timingDrive = if (timingDrive == "chain" || timingDrive == "belt") timingDrive else p.timingDrive,
            bodyStyle = if (p.identifiedBy == "padron" && p.bodyStyle.isNotBlank()) p.bodyStyle else bodyStyle ?: p.bodyStyle,
            catalogoId = if (p.catalogoId == 0 && catalogoId != null) catalogoId else p.catalogoId,
            identifiedBy = p.identifiedBy.ifBlank { if (fromCatalog) "catalogo" else "vin" },
        ).let { if (fromCatalog && !confirmed) it.copy(model = model ?: it.model, trim = trim ?: it.trim) else it }
    }

    companion object {
        private val keepUpper = setOf("BMW", "KIA", "MG", "BYD", "JAC", "DFSK", "GMC", "RAM", "DS", "KGM", "GAC", "JMC")

        /** Texto en MAYÚSCULAS del registro → "Título" legible (KIA y siglas se mantienen). */
        fun display(v: String?): String? = v?.let { if (it == it.uppercase() && it.length > 3) prettify(it) else if (it.uppercase() in keepUpper) it.uppercase() else it }

        fun prettify(make: String): String = make.trim().split(" ").joinToString(" ") { w ->
            if (w.uppercase() in keepUpper) w.uppercase()
            else w.lowercase().replaceFirstChar { it.titlecase() }
        }
    }
}
