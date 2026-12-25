package cl.faro.diagnosis

import cl.faro.obd.EcuModule
import kotlin.math.abs
import kotlin.math.roundToInt

/** Semáforo del auto: lo primero que ve el dueño. */
enum class Light(val label: String, val advice: String) {
    GREEN("Todo bien", "Sigue con tus mantenciones normales."),
    YELLOW("Revisar pronto", "No es una emergencia, pero conviene llevarlo al taller en las próximas semanas."),
    RED("Ve al taller hoy", "Evita manejarlo hasta que lo revise un mecánico."),
}

/** Partes del auto que se iluminan en el dibujo según el problema. */
enum class CarZone(val label: String) {
    ENGINE("Motor"),
    COOLING("Radiador y temperatura"),
    BATTERY("Batería y carga"),
    FUEL("Combustible"),
    TURBO("Turbo"),
    EXHAUST("Escape"),
    TRANSMISSION("Caja de cambios"),
    BRAKES("Frenos y ABS"),
    AIRBAG("Airbag"),
    BODY("Carrocería y luces"),
    NETWORK("Comunicación entre computadores"),
}

enum class StorySource { LOCAL, AI }

/** Un chequeo guardado, lo justo para contar la historia del auto. */
data class HistoryEntry(val timestamp: Long, val score: Int, val codes: List<String>, val metrics: Map<String, Double>)

/**
 * El diagnóstico contado como lo haría un mecánico de confianza, en cinco partes:
 * cómo está el auto, qué notamos, qué significa, qué pasa si no se hace nada y qué recomendamos.
 */
data class Story(
    val light: Light,
    val headline: String,
    val noticed: String,
    val meaning: String,
    val risk: String,
    val advice: String,
    val cost: String?,
    val zones: Set<CarZone>,
    val others: List<String>,
    val source: StorySource = StorySource.LOCAL,
) {
    /** Texto corrido para compartir por WhatsApp. */
    fun text(): String = buildString {
        appendLine("${light.label}: $headline")
        if (noticed.isNotBlank()) appendLine(noticed)
        if (meaning.isNotBlank()) appendLine(meaning)
        if (risk.isNotBlank()) appendLine(risk)
        if (advice.isNotBlank()) appendLine("Recomendación: $advice")
        others.forEach { appendLine("• $it") }
    }
}

/** Lo que devuelve la IA para el relato (todo en palabras simples). */
data class ExpertStory(
    val headline: String,
    val noticed: String,
    val meaning: String,
    val risk: String,
    val advice: String,
    val light: String,   // verde | amarillo | rojo
)

object StoryTeller {

    /** Qué notamos y qué significa, con una comparación de todos los días. Lo que no está aquí se arma con [PlainLanguage]. */
    private data class Tale(val noticed: String, val meaning: String)

    private val TALES: Map<String, Tale> = mapOf(
        "lean" to Tale(
            "el computador del motor está agregando combustible extra todo el rato para compensar",
            "Es como una receta a la que le falta harina y hay que ir corrigiendo a ojo: le está entrando aire por donde no debe o le llega poco combustible.",
        ),
        "rich" to Tale(
            "el motor está quemando más combustible del que necesita",
            "Es como una llave de agua que gotea: no se ve grave, pero se nota en la cuenta, en este caso de la bencina.",
        ),
        "rough_idle" to Tale(
            "el motor tiembla cuando el auto está detenido, como si tosiera",
            "Es como un equipo de remo donde uno no rema al ritmo de los demás: el bote avanza, pero a tirones.",
        ),
        "misfire_cyl" to Tale(
            "uno de los cilindros del motor no está haciendo bien su trabajo",
            "Es como un equipo de remo donde uno no rema al ritmo de los demás: el bote avanza, pero a tirones.",
        ),
        "maf_low" to Tale(
            "el sensor que mide el aire que entra al motor está marcando menos de lo normal",
            "Es como una balanza descalibrada: el motor calcula mal cuánto combustible poner.",
        ),
        "overheat" to Tale(
            "el motor está llegando a temperaturas demasiado altas",
            "Es como una olla a presión sin válvula: si sigue subiendo, se pueden deformar piezas internas muy caras.",
        ),
        "thermostat_open" to Tale(
            "el motor no logra llegar a su temperatura normal de trabajo",
            "El termostato es como la puerta de una pieza con calefacción: si queda abierta, la pieza nunca se entibia.",
        ),
        "trend_warmup" to Tale(
            "el motor cada semana se demora un poco más en calentarse",
            "El termostato es como la puerta de una pieza con calefacción: si queda entreabierta, la pieza tarda más en entibiarse.",
        ),
        "charging_low" to Tale(
            "mientras el motor está andando, la batería no recibe toda la carga que debería",
            "El alternador es como el cargador del celular del auto: si carga poco, la batería se va vaciando de a poco hasta que un día no arranca.",
        ),
        "battery_weak" to Tale(
            "la batería tiene poco voltaje con el motor apagado",
            "Es como el celular con 15 % de batería: todavía funciona, pero cualquier exigencia, como el frío de la mañana, lo puede dejar apagado.",
        ),
        "trend_battery" to Tale(
            "el voltaje de la batería viene bajando de una semana a otra",
            "Es como un celular que cada mes aguanta un poco menos: todavía sirve, pero se está poniendo viejo.",
        ),
        "catalyst" to Tale(
            "los dos sensores del escape marcan casi lo mismo, cuando deberían ser distintos",
            "El catalizador es el filtro que limpia los gases. Si ambos sensores marcan igual, es como un colador al que se le rompió la malla: deja pasar todo.",
        ),
        "catalyst_confirmed" to Tale(
            "el propio computador del auto probó el catalizador y salió bajo el mínimo",
            "El catalizador es el filtro que limpia los gases; ya no está limpiando lo suficiente.",
        ),
        "o2_upstream" to Tale(
            "el sensor que mide los gases del escape responde lento",
            "Es como un termómetro que se demora en marcar: el motor ajusta el combustible tarde y gasta más.",
        ),
        "dpf_loaded" to Tale(
            "el filtro de hollín del escape se está llenando",
            "Es como la bolsa de la aspiradora: cuando se llena, el motor tiene que esforzarse más para botar los gases.",
        ),
        "egr_error" to Tale(
            "una válvula que recircula gases del motor no está abriendo como debería",
            "Es como una ventana trabada con hollín: hay que limpiarla para que vuelva a abrir bien.",
        ),
        "rail_low" to Tale(
            "la bomba de petróleo tiene que esforzarse más de lo normal para darle presión al motor",
            "Es como tomar un jugo espeso con una bombilla delgada: se puede, pero cuesta.",
        ),
        "rail_no_build" to Tale(
            "cuando aceleras, la presión del petróleo no sube todo lo que el motor pide",
            "Es como tomar un jugo espeso con una bombilla delgada: se puede, pero cuesta.",
        ),
        "trend_rail" to Tale(
            "la presión del petróleo viene bajando de a poco entre un escaneo y otro",
            "Es como una bombilla que se va tapando: todavía pasa el jugo, pero cada vez cuesta más.",
        ),
        "underboost" to Tale(
            "el turbo no está llegando a la presión que el motor le pide",
            "Es como inflar un globo con un hoyito: soplas fuerte, pero se escapa parte del aire.",
        ),
        "boost_under" to Tale(
            "el turbo no está llegando a la presión que el motor le pide",
            "Es como inflar un globo con un hoyito: soplas fuerte, pero se escapa parte del aire.",
        ),
        "timing_retard" to Tale(
            "el computador está atrasando la chispa para proteger el motor de golpeteos",
            "Es como un corredor que baja el ritmo porque siente una molestia: se cuida, pero rinde menos.",
        ),
        "trend_fuel_trim" to Tale(
            "el motor viene corrigiendo la mezcla un poco más cada semana",
            "Es como una receta a la que cada vez hay que agregarle un poco más de harina: algo se está desajustando de a poco.",
        ),
        "exhaust_temp" to Tale(
            "la señal del sensor que mide la temperatura del escape se salió de lo normal",
            "Es como un termómetro con el cable suelto: el sensor o su cable mandan una lectura imposible, y el computador ya no sabe qué tan caliente está el escape. Casi nunca es el escape en sí.",
        ),
        "codes_cleared" to Tale(
            "alguien borró hace poco los avisos de falla del computador",
            "Es como borrar el historial del celular: no significa que haya algo malo, pero vale la pena preguntar por qué.",
        ),
        "permanent_dtc" to Tale(
            "el computador recuerda una falla aunque alguien borró los avisos",
            "Algunos avisos no se pueden borrar con un escáner: quedan hasta que el auto comprueba que la falla se reparó.",
        ),
    )

    /** Códigos de falla comunes → el hallazgo equivalente, para contarlos igual de simple. */
    private fun idForCode(dtc: String?): String? {
        val c = dtc?.uppercase() ?: return null
        return when {
            c.startsWith("P030") -> "misfire_cyl"
            c == "P0171" || c == "P0174" -> "lean"
            c == "P0172" || c == "P0175" -> "rich"
            c == "P0420" || c == "P0430" -> "catalyst"
            c == "P0128" -> "thermostat_open"
            c == "P0217" || c == "P0118" -> "overheat"
            c == "P0562" || c == "P0620" -> "charging_low"
            c == "P0087" || c == "P0093" -> "rail_low"
            c == "P0299" -> "underboost"
            c.startsWith("P040") -> "egr_error"
            c in setOf("P0425", "P0426", "P0427", "P0428", "P0435", "P0437", "P0438", "P0544", "P0545", "P0546", "P2032", "P2033") -> "exhaust_temp"
            c == "P2002" || c.startsWith("P244") || c == "P2463" -> "dpf_loaded"
            c == "P0101" || c == "P0102" -> "maf_low"
            else -> null
        }
    }

    private fun zonesOf(f: Finding): Set<CarZone> = when {
        f.kind == FindingKind.CODE && idForCode(f.dtc) != null -> zonesOf(f.copy(id = idForCode(f.dtc)!!, kind = FindingKind.RULE))
        f.id.startsWith("rail") || f.id == "trend_rail" || f.id == "lean" || f.id == "rich" -> setOf(CarZone.FUEL, CarZone.ENGINE)
        f.id.contains("boost") || f.id == "underboost" || f.id == "intercooler_hot" -> setOf(CarZone.TURBO)
        f.id.startsWith("dpf") || f.id.startsWith("cat") || f.id.startsWith("o2") || f.id == "catalyst" -> setOf(CarZone.EXHAUST)
        else -> when (f.system) {
            VehicleSystem.ENGINE -> setOf(CarZone.ENGINE)
            VehicleSystem.COOLING -> setOf(CarZone.COOLING)
            VehicleSystem.ELECTRICAL -> setOf(CarZone.BATTERY)
            VehicleSystem.EMISSIONS -> setOf(CarZone.EXHAUST)
            VehicleSystem.DIESEL_TURBO -> setOf(CarZone.TURBO, CarZone.FUEL)
        }
    }

    /** Zona de un módulo según su nombre o sus códigos. */
    fun zoneOf(m: EcuModule): CarZone? {
        val n = m.displayName.uppercase()
        val codes = m.activeDtcs.map { it.code.first() }
        return when {
            "ABS" in n || "ESP" in n || "FRENO" in n || "BRAKE" in n || "CHASIS" in n -> CarZone.BRAKES
            "AIRBAG" in n || "SRS" in n -> CarZone.AIRBAG
            "TRANSM" in n || "TCM" in n -> CarZone.TRANSMISSION
            "MOTOR" in n || "ENGINE" in n || "ECM" in n -> CarZone.ENGINE
            'B' in codes -> CarZone.BODY
            'C' in codes -> CarZone.BRAKES
            'U' in codes -> CarZone.NETWORK
            'P' in codes -> CarZone.ENGINE
            else -> null
        }
    }

    /** Módulos con avisos que el dueño debería conocer (no motor: ese ya está en el análisis). */
    private fun moduleIssues(modules: List<EcuModule>?): List<Pair<EcuModule, CarZone>> =
        modules.orEmpty().filter { it.activeDtcs.isNotEmpty() && it.requestId != 0x7E0 }
            .mapNotNull { m -> zoneOf(m)?.let { m to it } }

    fun light(a: AnalysisResult, modules: List<EcuModule>? = null): Light {
        val worst = a.findings.maxOfOrNull { it.finding.severity }
        val modIssues = moduleIssues(modules)
        return when {
            a.health.driveWarning || worst == Severity.CRITICAL -> Light.RED
            worst == Severity.WARNING -> Light.YELLOW
            modIssues.any { (m, z) -> z == CarZone.AIRBAG || z == CarZone.BRAKES || m.activeDtcs.any { it.failingNow } } -> Light.YELLOW
            a.findings.any { it.finding.kind == FindingKind.CODE && it.finding.severity >= Severity.WATCH } -> Light.YELLOW
            else -> Light.GREEN
        }
    }

    private fun lower(s: String) = s.replaceFirstChar { it.lowercase() }
    private fun upper(s: String) = s.replaceFirstChar { it.uppercase() }
    private fun period(s: String) = s.trim().let { if (it.endsWith(".") || it.endsWith("!") || it.endsWith("?")) it else "$it." }

    /** El relato armado en el teléfono, sin internet. */
    fun tell(
        a: AnalysisResult, carName: String, modules: List<EcuModule>? = null, driving: Boolean = true, carVin: String? = null,
        brandFindings: List<cl.faro.brand.BrandFinding> = emptyList(),
    ): Story {
        val st = tellInner(a, carName, modules, driving)
        // piezas con el VIN de otro auto: no es una falla mecánica, pero el dueño (o el comprador) debe saberlo
        val vin = modules?.let { cl.faro.obd.Uds.vinCheck(it, carVin) }
        val extra = listOfNotNull(vin?.takeIf { it.hasIssue }?.summary()) +
            brandFindings.filter { it.level != cl.faro.brand.BrandLevel.INFO }.map { it.title }
        return if (extra.isEmpty()) st else st.copy(others = st.others + extra)
    }

    private fun tellInner(a: AnalysisResult, carName: String, modules: List<EcuModule>?, driving: Boolean): Story {
        val car = carName.ifBlank { "auto" }
        val light = light(a, modules)
        val relevant = a.findings.filter { it.finding.severity >= Severity.WATCH }
            .sortedWith(compareByDescending<PricedFinding> { it.finding.severity }.thenByDescending { it.cost?.expected ?: 0L })
        val future = a.findings.filter { it.finding.kind == FindingKind.TREND || it.finding.id.startsWith("selftest_near") }
        val modIssues = moduleIssues(modules)
        val zones = (relevant.flatMap { zonesOf(it.finding) } + modIssues.map { it.second }).toSet()
        val others = mutableListOf<String>()

        val main = relevant.firstOrNull()
        if (main == null && modIssues.isEmpty()) {
            val headline = if (future.isEmpty()) "Tu $car está sano." else "Tu $car está bien. Hay ${if (future.size == 1) "una cosa" else "${future.size} cosas"} que vamos siguiendo."
            val noticed = "Revisamos ${a.health.coverage?.text() ?: "los sensores que entrega tu auto"} y todo está dentro de lo normal para tu modelo."
            val meaning = if (future.isEmpty()) "No hay ninguna pieza dando señales de desgaste por ahora."
            else "Nada está fallando, pero ${lower(PlainLanguage.translate(future.first()).title)}. Es algo para mirar con calma."
            future.drop(1).take(3).forEach { others += PlainLanguage.translate(it).title }
            return Story(
                light = Light.GREEN, headline = headline, noticed = period(noticed), meaning = period(meaning),
                risk = "", advice = if (future.isEmpty()) "Sigue con tus mantenciones normales y vuelve a escanear en una semana."
                else "No hace falta ir al taller. Escanea una vez por semana para ver si mejora o empeora.",
                cost = null, zones = future.flatMap { zonesOf(it.finding) }.toSet(), others = others,
            )
        }

        if (main == null) {
            // el motor está bien, pero otro módulo tiene avisos
            val (m, zone) = modIssues.first()
            val d = m.activeDtcs.first()
            val (meaning, risk) = moduleTale(zone)
            modIssues.drop(1).forEach { (mm, zz) -> others += moduleLine(mm, zz) }
            return Story(
                light = light,
                headline = "El motor de tu $car está bien, pero ${zoneShort(zone)} tiene un aviso.",
                noticed = period("Al revisar las otras computadoras del auto, ${m.displayName} guarda un aviso ${lower(d.statusLabel)}: ${lower(d.description)} (${d.full})") +
                    d.history?.lines().orEmpty().take(2).joinToString("") { " $it" },
                meaning = period(meaning), risk = period(risk),
                advice = "Llévalo a un taller con escáner de ${zone.label.lowercase()} en las próximas semanas; con el código ${d.full} saben por dónde empezar.",
                cost = null, zones = zones, others = others,
            )
        }

        val item = PlainLanguage.translate(main)
        val codeId = if (main.finding.kind == FindingKind.CODE) idForCode(main.finding.dtc) else null
        val tale = TALES[codeId ?: main.finding.id]
        val why = codeId?.let { PlainLanguage.known(it)?.second }
            ?: if (main.finding.kind == FindingKind.CODE) "la falla puede empezar a dañar otras piezas y la reparación se encarece." else item.why
        val top = main.causes.firstOrNull()
        val moment = if (driving) "Mientras el motor estaba encendido" else "Al revisar tu auto"
        val noticed = when {
            main.finding.kind == FindingKind.CODE && tale != null -> "El computador del auto guardó un aviso de falla (${main.finding.dtc}): ${tale.noticed}"
            tale != null -> "$moment, notamos que ${tale.noticed}"
            main.finding.kind == FindingKind.CODE -> "El computador del auto guardó un aviso de falla (${main.finding.dtc ?: "código"}): ${lower(item.title.substringAfter(": ", item.title))}"
            else -> "$moment, notamos que ${lower(item.title)}"
        }
        val meaning = buildString {
            if (tale != null) append(tale.meaning).append(' ')
            if (top != null && top.repair.key == "general_diag") {
                append("Faro todavía no tiene este código en su biblioteca, así que no podemos decirte la causa más probable: un mecánico tiene que medirlo en el auto.")
            } else if (top != null) {
                val inTen = (top.probability * 10).roundToInt().coerceIn(1, 10)
                append("Lo más probable ($inTen de cada 10 casos) es que sea ${lower(top.repair.name)}.")
            } else if (tale == null) {
                append(period(why))
            }
        }
        val risk = "Si lo dejas pasar: ${lower(period(why))}"
        val urgency = when (item.urgency) {
            PlainLanguage.Urgency.STOP -> "Llévalo al taller hoy y evita manejarlo hasta que lo revisen."
            PlainLanguage.Urgency.SOON -> "Revísalo en las próximas 2 o 3 semanas."
            PlainLanguage.Urgency.NEXT_SERVICE -> "Pide que lo revisen en tu próxima mantención."
            PlainLanguage.Urgency.WATCH -> "Por ahora no hace falta hacer nada; lo seguimos mirando."
        }
        val advice = buildString {
            append(urgency)
            if (top != null && main.cost != null) {
                if (top.repair.key == "general_diag") append(" Un diagnóstico en taller cuesta entre ${CostEstimator.formatRange(main.cost)}.")
                else append(" ${upper(top.repair.name)} cuesta entre ${CostEstimator.formatRange(main.cost)} con mano de obra.")
            }
        }
        relevant.drop(1).take(3).forEach { others += PlainLanguage.translate(it).title }
        modIssues.take(3).forEach { (m, z) -> others += moduleLine(m, z) }

        val headline = when (light) {
            Light.RED -> "Tu $car tiene un problema que hay que ver hoy."
            Light.YELLOW -> "Tu $car anda, pero hay algo que conviene revisar pronto."
            Light.GREEN -> "Tu $car está bien, con un detalle para tu próxima mantención."
        }
        return Story(
            light = light, headline = headline, noticed = period(noticed), meaning = meaning.trim(), risk = risk,
            advice = advice, cost = main.cost?.let { CostEstimator.formatRange(it) }, zones = zones, others = others,
        )
    }

    /** Relato de la IA, con el semáforo y las zonas del teléfono. Nunca baja el semáforo local (la seguridad manda). */
    fun withExpert(local: Story, ai: ExpertStory?): Story {
        if (ai == null || ai.headline.isBlank()) return local
        val aiLight = when (ai.light) { "rojo" -> Light.RED; "amarillo" -> Light.YELLOW; else -> Light.GREEN }
        return local.copy(
            light = maxOf(local.light, aiLight),
            headline = ai.headline, noticed = ai.noticed, meaning = ai.meaning, risk = ai.risk,
            advice = ai.advice.ifBlank { local.advice }, source = StorySource.AI,
        )
    }

    private fun moduleLine(m: EcuModule, z: CarZone): String {
        val n = m.activeDtcs.size
        return "${upper(zoneShort(z))} guarda ${if (n == 1) "un aviso" else "$n avisos"} (${m.activeDtcs.take(2).joinToString { it.full }})"
    }

    private fun zoneShort(z: CarZone) = when (z) {
        CarZone.ENGINE -> "el motor"
        CarZone.BRAKES -> "el sistema de frenos (ABS)"
        CarZone.AIRBAG -> "el sistema de airbag"
        CarZone.TRANSMISSION -> "la caja de cambios"
        CarZone.BODY -> "la carrocería"
        CarZone.NETWORK -> "la comunicación entre computadores"
        else -> lowerLabel(z)
    }

    private fun lowerLabel(z: CarZone) = "el sistema de ${z.label.lowercase()}"

    private fun moduleTale(z: CarZone): Pair<String, String> = when (z) {
        CarZone.BRAKES -> "El ABS es lo que evita que las ruedas se bloqueen cuando frenas fuerte. Los frenos normales siguen funcionando, pero esa ayuda puede no estar disponible." to
            "Si lo dejas pasar: en una frenada de emergencia, sobre todo con lluvia, el auto podría patinar."
        CarZone.AIRBAG -> "El sistema de airbag se revisa solo cada vez que enciendes el auto, y encontró algo que no está bien." to
            "Si lo dejas pasar: en un choque, el airbag podría no abrirse."
        CarZone.TRANSMISSION -> "La caja de cambios tiene su propio computador, y guardó un aviso." to
            "Si lo dejas pasar: los cambios pueden empezar a sentirse bruscos y la reparación crece."
        CarZone.BODY -> "Las luces, alzavidrios, cierres y otros equipos los maneja el computador de carrocería, y guardó un aviso." to
            "Si lo dejas pasar: normalmente no afecta la seguridad, pero algún equipo podría dejar de funcionar."
        CarZone.NETWORK -> "Los computadores del auto conversan entre sí por un cable común, y uno dejó de escuchar a otro." to
            "Si lo dejas pasar: pueden aparecer luces en el tablero o funciones que fallan de vez en cuando."
        else -> "Uno de los computadores del auto guardó un aviso." to "Si lo dejas pasar: podría empeorar con el tiempo."
    }

    // ---------------- Historial contado ----------------

    /** El historial del auto como un relato corto: cómo viene su nota y qué cambió entre chequeos. */
    fun history(records: List<HistoryEntry>, now: Long): List<String> {
        val recs = records.sortedBy { it.timestamp }
        if (recs.isEmpty()) return listOf("Todavía no guardamos ningún chequeo de este auto. Conéctalo unos minutos y quedará el primero.")
        val out = mutableListOf<String>()
        val first = recs.first(); val last = recs.last()
        val days = ((last.timestamp - first.timestamp) / DAY).toInt()
        if (recs.size == 1) {
            out += "Este es el primer chequeo que guardamos de tu auto (nota ${last.score}). Con un escaneo por semana podremos contarte cómo evoluciona."
        } else {
            val span = when {
                days < 14 -> "$days días"
                days < 60 -> "${days / 7} semanas"
                else -> "${days / 30} meses"
            }
            val delta = last.score - first.score
            out += "Llevamos ${recs.size} chequeos en $span. " + when {
                abs(delta) <= 3 -> "Tu nota se ha mantenido estable (${last.score} de 100)."
                delta > 0 -> "Tu nota subió de ${first.score} a ${last.score}: el auto está mejor que al principio."
                else -> "Tu nota bajó de ${first.score} a ${last.score}."
            }
        }
        fun metric(key: String) = recs.mapNotNull { r -> r.metrics[key]?.let { r.timestamp to it } }
        metric(SessionMetrics.RESTING_V).takeIf { it.size >= 2 }?.let { s ->
            val a = s.first().second; val b = s.last().second
            when {
                b < a - 0.15 && b >= 12.2 -> out += "La batería en reposo bajó de ${v(a)} a ${v(b)} V: sigue bien, pero está envejeciendo."
                b < a - 0.15 -> out += "La batería en reposo bajó de ${v(a)} a ${v(b)} V: conviene medirla en un taller antes del invierno."
                else -> out += "La batería se mantiene sana (${v(b)} V en reposo)."
            }
        }
        metric(SessionMetrics.LTFT_B1).takeIf { it.size >= 2 }?.let { s ->
            val a = s.first().second; val b = s.last().second
            if (abs(b) > abs(a) + 3) out += "El motor viene corrigiendo más la mezcla (de ${pct(a)} a ${pct(b)}): puede ser una entrada de aire o un sensor sucio."
        }
        metric(SessionMetrics.MAX_COOLANT).takeIf { it.size >= 2 }?.let { s ->
            val a = s.first().second; val b = s.last().second
            if (b > a + 4) out += "El motor está trabajando más caliente que antes (de ${a.roundToInt()} a ${b.roundToInt()} °C)."
        }
        metric(SessionMetrics.WARMUP_MIN).takeIf { it.size >= 2 }?.let { s ->
            val a = s.first().second; val b = s.last().second
            if (b > a * 1.3 && b - a > 2) out += "Ahora se demora ${b.roundToInt()} minutos en calentarse (antes ${a.roundToInt()}): puede ser el termostato."
        }
        metric(SessionMetrics.IDLE_RAIL).takeIf { it.size >= 2 }?.let { s ->
            val a = s.first().second; val b = s.last().second
            if (b < a * 0.9) out += "La presión del petróleo en ralentí bajó de ${a.roundToInt()} a ${b.roundToInt()} MPa: revisa el filtro de petróleo."
        }
        val recent = recs.takeLast(5)
        recent.flatMap { it.codes.distinct() }.groupingBy { it }.eachCount()
            .filter { it.value >= 2 }.keys.take(2).forEach { code ->
                val n = recent.count { code in it.codes }
                out += "El aviso $code apareció en $n de los últimos ${recent.size} chequeos: no es casualidad, conviene revisarlo."
            }
        val since = ((now - last.timestamp) / DAY).toInt()
        if (since >= 7) out += "Tu último chequeo fue hace $since días: conviene uno esta semana."
        return out
    }

    private const val DAY = 86_400_000L
    private fun v(x: Double) = "%.1f".format(java.util.Locale.forLanguageTag("es-CL"), x)
    private fun pct(x: Double) = (if (x >= 0) "+" else "") + "%.0f".format(java.util.Locale.US, x) + " %"
}
