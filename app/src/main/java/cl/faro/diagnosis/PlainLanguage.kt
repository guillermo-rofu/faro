package cl.faro.diagnosis

/**
 * Traductor a palabras sencillas: convierte el diagnóstico técnico en frases que entiende cualquier dueño de auto,
 * sin saber de mecánica. Corre en el teléfono, sin internet y sin costo, y siempre dice lo mismo para lo mismo.
 */
object PlainLanguage {

    /** Qué tan urgente es, dicho como lo diría un amigo mecánico. */
    enum class Urgency(val label: String) {
        STOP("No lo manejes hasta revisarlo"),
        SOON("Llévalo al taller este mes"),
        NEXT_SERVICE("Revísalo en la próxima mantención"),
        WATCH("No requiere acción: lo seguimos mirando"),
    }

    data class Item(
        val id: String,
        /** Qué le pasa al auto, en una frase. */
        val title: String,
        /** Por qué importa: qué pasa si no se hace nada. */
        val why: String,
        val urgency: Urgency,
        /** Rango de costo ya formateado, si se pudo estimar. */
        val cost: String?,
    )

    data class Report(val headline: String, val detail: String, val items: List<Item>, val future: List<Item>)

    private data class Text(val title: String, val why: String)

    /** Frases para cada hallazgo conocido. Lo que no está aquí se traduce con [simplify]. */
    private val TEXTS: Map<String, Text> = mapOf(
        // mezcla y combustión
        "lean" to Text("Al motor le falta combustible o le entra aire de más", "Gasta más, pierde fuerza y con el tiempo puede dañar piezas caras."),
        "rich" to Text("El motor está gastando combustible de más", "Pagas más en bencina y se daña el filtro del escape (catalizador)."),
        "bank_imbalance" to Text("Un lado del motor funciona distinto que el otro", "Suele ser una manguera o un inyector; si se deja, aumenta el consumo."),
        "rough_idle" to Text("El motor tiembla cuando el auto está detenido", "Suele ser una bujía o una bobina gastada; si sigue, daña el filtro del escape."),
        "high_idle" to Text("El motor se acelera solo cuando el auto está detenido", "Gasta más combustible; normalmente se arregla con una limpieza."),
        "low_idle" to Text("El motor queda muy bajito de vueltas cuando el auto está detenido", "Puede apagarse en un semáforo; suele bastar una limpieza."),
        "maf_low" to Text("El sensor que mide el aire que entra al motor está sucio", "El motor calcula mal el combustible. Limpiarlo es barato."),
        "maf_high" to Text("El sensor de aire marca más de lo normal", "Puede ser normal con el aire acondicionado encendido; conviene repetir la lectura."),
        "map_idle_high" to Text("El motor tiene poca fuerza de succión", "Puede ser una entrada de aire o desgaste interno; conviene revisarlo."),
        "timing_retard" to Text("El motor se está protegiendo de golpeteos internos", "Suele ser bencina de bajo octanaje o carbonilla; pierde fuerza y gasta más."),
        "cold_rich" to Text("El motor no llega a su temperatura y por eso gasta combustible de más", "Una pieza barata (termostato o sensor de temperatura) hace que pagues más en bencina."),
        "misfire_cyl" to Text("Uno de los cilindros del motor no está funcionando bien", "Normalmente es una bobina o una bujía. Si se deja, se daña el filtro del escape."),
        "trend_fuel_trim" to Text("El motor viene gastando cada vez un poco más de combustible", "Todavía no es una falla. Una limpieza a tiempo evita que empeore."),
        "trend_throttle" to Text("La entrada de aire del motor se está ensuciando", "Todavía no es una falla. Una limpieza económica en la próxima mantención."),
        "trend_air_filter" to Text("Al motor le está entrando cada vez menos aire", "Suele ser el filtro de aire sucio, que es barato de cambiar."),
        // enfriamiento
        "overheat" to Text("El motor se está calentando demasiado", "Seguir manejando puede romper el motor y la reparación es muy cara."),
        "thermostat_open" to Text("El motor no llega a su temperatura normal", "Gasta más combustible y se desgasta antes. Es una reparación económica."),
        "temp_sensor_mismatch" to Text("Un sensor de temperatura está marcando mal", "El auto puede costar arrancar en frío y gastar más."),
        "oil_coolant_gap" to Text("El aceite del motor está trabajando muy caliente", "El aceite se gasta antes y protege menos el motor."),
        "oil_hot" to Text("El aceite del motor está demasiado caliente", "El aceite pierde su protección; revisa nivel y estado pronto."),
        "trend_coolant" to Text("El motor viene trabajando cada vez más caliente", "Conviene revisar el radiador antes del verano para evitar un recalentamiento."),
        "trend_warmup" to Text("El motor demora cada vez más en calentarse", "Suele ser el termostato que empieza a fallar; es barato de cambiar."),
        // eléctrico
        "charging_low" to Text("La batería no se está cargando bien mientras manejas", "El auto podría quedarse sin batería y detenerse en cualquier momento."),
        "charging_high" to Text("El sistema eléctrico está cargando de más", "Puede dañar la batería y otros equipos electrónicos del auto."),
        "battery_weak" to Text("La batería está baja", "Puede que un día el auto no arranque, sobre todo con frío."),
        "ground_fault" to Text("Hay una conexión eléctrica suelta o sucia", "Hace que varios sensores marquen mal. Revisar las conexiones es barato."),
        "trend_battery" to Text("La batería se está desgastando de a poco", "Probablemente falle en las próximas semanas, sobre todo en invierno."),
        // emisiones
        "o2_upstream" to Text("El sensor que revisa los gases del escape está fallando", "El motor gasta más combustible y contamina más."),
        "o2_dead" to Text("El sensor de gases del escape dejó de funcionar", "Sin él, el motor no puede ajustar el combustible: gasta más y contamina."),
        "catalyst" to Text("El filtro del escape (catalizador) está perdiendo eficacia", "Puede impedir que pases la revisión técnica. Es una pieza cara."),
        "catalyst_confirmed" to Text("El filtro del escape (catalizador) está al final de su vida", "El propio computador del auto lo confirmó. Puede impedir pasar la revisión técnica."),
        "cat_hot" to Text("El filtro del escape se está recalentando", "Llega combustible sin quemar al escape; se daña rápido si no se revisa."),
        "exhaust_temp" to Text("El sensor de temperatura del escape da una señal imposible", "el computador puede limitar la potencia y, en los diésel, dejar de limpiar bien el filtro de partículas; casi siempre es el sensor o su cable, una reparación chica."),
        "egr_error" to Text("Una válvula del motor está sucia con hollín", "Pierde fuerza y puede encender la luz de falla; limpiarla suele bastar."),
        "dpf_loaded" to Text("El filtro de hollín del escape está tapándose", "Un viaje de 20 minutos por carretera suele limpiarlo solo."),
        "codes_cleared" to Text("Alguien borró hace poco los avisos de falla del auto", "Si estás comprando este auto, pregunta por qué. Puede esconder una falla."),
        "permanent_dtc" to Text("El auto recuerda una falla que alguien borró", "La falla probablemente sigue ahí. Pide la boleta de la reparación."),
        // diésel y turbo
        "underboost" to Text("El turbo no está dando toda su fuerza", "El auto anda con menos potencia; suele ser una manguera suelta."),
        "boost_under" to Text("El turbo no está dando toda su fuerza", "El auto anda con menos potencia; suele ser una manguera suelta."),
        "boost_over" to Text("El turbo está soplando más de la cuenta", "Puede dañar el motor; evita exigirlo hasta revisarlo."),
        "rail_low" to Text("Al motor diésel le falta presión de combustible", "Puede costar arrancar y perder fuerza. Lo primero es cambiar el filtro de petróleo."),
        "rail_no_build" to Text("El motor diésel no recibe todo el combustible que pide al acelerar", "Pierde fuerza al exigirlo. Lo primero es cambiar el filtro de petróleo."),
        "intercooler_hot" to Text("El enfriador del aire del turbo no está enfriando bien", "El auto pierde fuerza y bota más humo; suele bastar una limpieza."),
        "egr_soot_turbo" to Text("Hay hollín acumulado en la entrada de aire del motor", "Le quita fuerza al turbo. Una limpieza evita cambiar piezas caras."),
        "trend_rail" to Text("La presión de combustible del motor diésel viene bajando", "Todavía no es una falla. Cambia el filtro de petróleo en la próxima mantención."),
    )

    /** Palabras técnicas → palabras de todos los días (para lo que no tiene frase propia). */
    private val JARGON = listOf(
        "sensor de flujo de aire (MAF)" to "sensor de aire", "MAF" to "sensor de aire",
        "sonda O2" to "sensor de gases del escape", "Sonda O2" to "Sensor de gases del escape",
        "válvula EGR" to "válvula de gases", "EGR" to "válvula de gases",
        "catalizador" to "filtro del escape (catalizador)", "Catalizador" to "Filtro del escape (catalizador)",
        "filtro de partículas" to "filtro de hollín", "Filtro de partículas" to "Filtro de hollín",
        "riel de combustible" to "inyección de combustible", "riel" to "inyección",
        "ralentí" to "motor detenido en marcha", "ECU" to "computador del auto",
        "lazo abierto" to "modo de emergencia", "mezcla pobre" to "falta de combustible", "mezcla rica" to "exceso de combustible",
        "Mezcla pobre" to "Falta de combustible", "Mezcla rica" to "Exceso de combustible",
        "intercooler" to "enfriador del turbo", "banco" to "lado del motor",
        "EVAP" to "sistema de vapores de combustible", "VVT" to "distribución variable", "TPS" to "sensor del acelerador",
        "MAP" to "sensor de presión", "circuito" to "cableado",
    )

    /** Frase simple y por qué importa de un hallazgo conocido, o null. */
    fun known(id: String): Pair<String, String>? = TEXTS[id]?.let { it.title to it.why }

    fun simplify(text: String): String = JARGON.fold(text) { acc, (tech, plain) -> acc.replace(tech, plain) }

    fun urgencyOf(f: Finding): Urgency = when {
        f.severity == Severity.CRITICAL -> Urgency.STOP
        f.severity == Severity.WARNING -> Urgency.SOON
        f.severity == Severity.WATCH -> Urgency.NEXT_SERVICE
        else -> Urgency.WATCH
    }

    fun translate(pf: PricedFinding): Item {
        val f = pf.finding
        val known = TEXTS[f.id]
        val (title, why) = when {
            known != null -> known.title to known.why
            f.kind == FindingKind.CODE -> {
                val desc = f.title.substringAfter(" · ", f.title)
                "El computador del auto guardó un aviso de falla: ${simplify(desc).replaceFirstChar { it.lowercase() }}" to
                    "Un taller puede leer este aviso (${f.dtc ?: "código"}) y decirte exactamente qué pieza revisar."
            }
            f.id.startsWith("selftest_fail") -> "El auto se revisó a sí mismo y una prueba salió mal: ${simplify(f.title.substringAfter(": "))}" to
                "Si todavía no se enciende la luz de falla, se va a encender pronto."
            f.id.startsWith("selftest_near") -> "Una pieza está cerca de su límite: ${simplify(f.title.substringAfter(": "))}" to
                "Todavía funciona bien. Lo volvemos a mirar en las próximas lecturas."
            else -> simplify(f.title) to simplify(f.recommendation)
        }
        return Item(f.id, title, why, urgencyOf(f), pf.cost?.let { CostEstimator.formatRange(it) })
    }

    fun report(a: AnalysisResult): Report {
        val h = a.health
        val headline = when {
            h.driveWarning || h.score < 55 -> "Tu auto tiene un problema serio"
            h.score < 75 -> "Tu auto necesita atención pronto"
            h.score < 90 -> "Tu auto está bien, con algunos detalles por revisar"
            else -> "Tu auto está en muy buen estado"
        }
        val items = a.findings.filter { it.finding.severity >= Severity.WATCH }.map(::translate).distinctBy { it.title }
        val future = a.findings.filter { it.finding.kind == FindingKind.TREND || it.finding.id.startsWith("selftest_near") }.map(::translate)
        val detail = when {
            items.isEmpty() && future.isEmpty() -> "No encontramos nada que reparar. Sigue con tus mantenciones normales."
            items.isEmpty() -> "No hay nada que reparar hoy, pero vimos ${future.size} ${if (future.size == 1) "cosa" else "cosas"} que conviene seguir."
            items.size == 1 -> "Encontramos una cosa por revisar."
            else -> "Encontramos ${items.size} cosas por revisar. Empieza por la primera."
        }
        return Report("$headline (${h.score} de 100).", detail, items, future)
    }

    /** Texto plano para compartir por WhatsApp. */
    fun text(a: AnalysisResult): String = buildString {
        val r = report(a)
        appendLine("En palabras simples: ${r.headline}")
        appendLine(r.detail)
        r.items.forEachIndexed { i, it ->
            appendLine("${i + 1}. ${it.title}. ${it.why} → ${it.urgency.label}.${it.cost?.let { c -> " Costo aprox.: $c." } ?: ""}")
        }
        r.future.forEach { appendLine("• A futuro: ${it.title}.") }
    }
}
