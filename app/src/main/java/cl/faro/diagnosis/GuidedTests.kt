package cl.faro.diagnosis

import cl.faro.obd.Sensor
import cl.faro.vehicle.FuelType
import cl.faro.vehicle.VehicleProfile
import java.util.Locale
import kotlin.math.abs

/**
 * Pruebas guiadas: la persona hace una acción simple (arrancar, acelerar, prender luces) y Faro mide la respuesta,
 * como lo hace un mecánico con un scanner. No le ordenan nada al auto: solo leen sensores, así que son seguras.
 */
enum class TestLevel { OK, WARN, FAIL, INCONCLUSIVE }

data class TestVerdict(val level: TestLevel, val headline: String, val details: List<String>, val repairKeys: List<String> = emptyList())

enum class EngineNeed { OFF, RUNNING, START_DURING }

data class GuidedTest(
    val id: String,
    val title: String,
    val summary: String,
    val engine: EngineNeed,
    val durationS: Int,
    /** (segundo desde el inicio, instrucción): la pantalla va mostrando la instrucción vigente. */
    val steps: List<Pair<Int, String>>,
    /** Sensores a leer durante la prueba (solo estos, para muestrear más rápido). */
    val sensors: List<Sensor>,
) {
    fun stepAt(second: Int): String = steps.lastOrNull { it.first <= second }?.second ?: steps.first().second
}

object GuidedTests {

    val BATTERY = GuidedTest(
        "battery", "Batería en reposo", "Estado de carga de la batería con el motor apagado.", EngineNeed.OFF, 10,
        listOf(0 to "Motor apagado, contacto en ON (luces del tablero encendidas). No toques nada."),
        listOf(Sensor.BATTERY_VOLTAGE, Sensor.RPM),
    )
    val CRANKING = GuidedTest(
        "cranking", "Arranque", "Cuánto cae el voltaje al arrancar: revela batería débil o motor de partida con alto consumo.",
        EngineNeed.START_DURING, 20,
        listOf(0 to "Prepárate para arrancar…", 4 to "¡Arranca el motor ahora!", 12 to "Deja el motor en ralentí."),
        listOf(Sensor.BATTERY_VOLTAGE, Sensor.RPM),
    )
    val CHARGING = GuidedTest(
        "charging", "Carga del alternador", "Si el alternador carga bien, sin consumo y con todo encendido.", EngineNeed.RUNNING, 60,
        listOf(
            0 to "Motor en ralentí con todo apagado (luces, aire, radio).",
            20 to "Enciende luces altas, aire acondicionado, ventilador al máximo y desempañador trasero.",
            55 to "Listo: ya puedes apagar los consumos.",
        ),
        listOf(Sensor.BATTERY_VOLTAGE, Sensor.RPM),
    )
    val PEDAL = GuidedTest(
        "pedal", "Pedal y cuerpo de aceleración", "Busca cortes o saltos en la señal del acelerador (causa tirones y modo de emergencia).",
        EngineNeed.OFF, 20,
        listOf(
            0 to "Motor apagado, contacto en ON.",
            3 to "Pisa el acelerador LENTO hasta el fondo y suéltalo lento.",
            11 to "Otra vez: lento hasta el fondo y lento de vuelta.",
        ),
        listOf(Sensor.PEDAL_D, Sensor.PEDAL_E, Sensor.THROTTLE, Sensor.RPM),
    )
    val O2 = GuidedTest(
        "o2", "Respuesta de la sonda O2", "Qué tan rápido reacciona la sonda antes del catalizador (bencina).", EngineNeed.RUNNING, 30,
        listOf(0 to "Motor en temperatura. Mantén 2.500 rpm estables con el auto detenido."),
        listOf(Sensor.O2_B1S1, Sensor.RPM, Sensor.COOLANT_TEMP, Sensor.FUEL_SYSTEM),
    )
    val VACUUM = GuidedTest(
        "vacuum", "Fugas de vacío y mezcla", "Compara las correcciones de mezcla en ralentí y a 2.500 rpm (bencina).", EngineNeed.RUNNING, 60,
        listOf(0 to "Motor en temperatura, en ralentí. No aceleres.", 30 to "Ahora mantén 2.500 rpm estables."),
        listOf(Sensor.STFT_B1, Sensor.LTFT_B1, Sensor.STFT_B2, Sensor.LTFT_B2, Sensor.RPM, Sensor.FUEL_SYSTEM, Sensor.COOLANT_TEMP),
    )
    val RAIL = GuidedTest(
        "rail", "Presión del riel (diésel)", "Si la bomba de alta presión e inyectores sostienen la presión.", EngineNeed.RUNNING, 30,
        listOf(0 to "Motor en temperatura, en ralentí.", 15 to "Acelera a fondo 3 veces, rápido, soltando entre cada una."),
        listOf(Sensor.FUEL_RAIL, Sensor.FUEL_RAIL_ABS, Sensor.RPM),
    )

    val all = listOf(BATTERY, CRANKING, CHARGING, PEDAL, O2, VACUUM, RAIL)

    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** Pruebas que tienen sentido para este auto (combustible y sensores que entrega). */
    fun available(profile: VehicleProfile, supported: Collection<Sensor>): List<GuidedTest> = all.filter { t ->
        when (t.id) {
            "pedal" -> Sensor.PEDAL_D in supported || Sensor.THROTTLE in supported
            "o2" -> profile.fuel != FuelType.DIESEL && Sensor.O2_B1S1 in supported
            "vacuum" -> profile.fuel != FuelType.DIESEL && (Sensor.STFT_B1 in supported || Sensor.LTFT_B1 in supported)
            "rail" -> profile.fuel == FuelType.DIESEL && (Sensor.FUEL_RAIL in supported || Sensor.FUEL_RAIL_ABS in supported)
            else -> true
        }
    }

    fun evaluate(test: GuidedTest, samples: List<Sample>, profile: VehicleProfile): TestVerdict = when (test.id) {
        "battery" -> battery(samples)
        "cranking" -> cranking(samples)
        "charging" -> charging(samples, test)
        "pedal" -> pedal(samples)
        "o2" -> o2(samples)
        "vacuum" -> vacuum(samples, test)
        "rail" -> rail(samples, test)
        else -> TestVerdict(TestLevel.INCONCLUSIVE, "Prueba desconocida", emptyList())
    }

    private fun v(x: Double) = "%.2f V".format(Locale.US, x)
    private fun pct(x: Double) = (if (x >= 0) "+" else "") + "%.1f %%".format(Locale.US, x)
    private fun List<Sample>.values(s: Sensor) = mapNotNull { it[s] }
    private fun List<Sample>.elapsed(from: Int, to: Int): List<Sample> {
        val t0 = firstOrNull()?.t ?: return emptyList()
        return filter { (it.t - t0) / 1000 in from until to }
    }
    private fun running(samples: List<Sample>) = samples.values(Sensor.RPM).let { it.isNotEmpty() && it.average() > 400 }

    private const val NOTE_SOCKET = "El voltaje se mide en el conector OBD: suele marcar 0,1–0,2 V menos que en los bornes."

    fun battery(samples: List<Sample>): TestVerdict {
        if (running(samples)) return TestVerdict(TestLevel.INCONCLUSIVE, "El motor estaba encendido", listOf("Apágalo y deja el contacto en ON."))
        val volts = samples.values(Sensor.BATTERY_VOLTAGE)
        if (volts.size < 3) return TestVerdict(TestLevel.INCONCLUSIVE, "No pude leer el voltaje", listOf("Tu adaptador no entregó lecturas de voltaje."))
        val m = volts.average()
        val (level, head) = when {
            m >= 12.3 -> TestLevel.OK to "Batería con buena carga"
            m >= 12.0 -> TestLevel.WARN to "Batería parcialmente descargada"
            else -> TestLevel.FAIL to "Batería descargada o dañada"
        }
        return TestVerdict(level, head, listOf("Voltaje en reposo: ${v(m)} (bueno: 12,3 V o más con el contacto en ON).", NOTE_SOCKET),
            if (level == TestLevel.OK) emptyList() else listOf("battery"))
    }

    fun cranking(samples: List<Sample>): TestVerdict {
        val volts = samples.values(Sensor.BATTERY_VOLTAGE)
        if (volts.size < 5) return TestVerdict(TestLevel.INCONCLUSIVE, "No pude leer el voltaje", listOf("Tu adaptador no entregó suficientes lecturas."))
        val first = samples.take(4)
        if (running(first)) return TestVerdict(TestLevel.INCONCLUSIVE, "El motor ya estaba en marcha", listOf("Empieza la prueba con el motor apagado."))
        val min = volts.min()
        val started = samples.takeLast(5).values(Sensor.RPM).any { it > 400 }
        if (min > 11.3) {
            return if (started) TestVerdict(TestLevel.INCONCLUSIVE, "No alcancé a medir la caída", listOf("El arranque fue muy breve para el muestreo del adaptador. Repite la prueba."))
            else TestVerdict(TestLevel.INCONCLUSIVE, "No detecté el arranque", listOf("Arranca el motor cuando la pantalla lo indique."))
        }
        val details = mutableListOf("Voltaje mínimo al arrancar: ${v(min)} (bueno: sobre 10 V; bajo 9,6 V la batería ya no da el ancho).")
        if (!started) details += "El motor no quedó en marcha al final de la prueba."
        val (level, head) = when {
            min >= 10.0 -> TestLevel.OK to "Arranque firme"
            min >= 9.6 -> TestLevel.WARN to "Arranque al límite"
            else -> TestLevel.FAIL to "Caída de voltaje excesiva al arrancar"
        }
        return TestVerdict(level, head, details, if (level == TestLevel.OK) emptyList() else listOf("battery", "electrical_diag"))
    }

    fun charging(samples: List<Sample>, t: GuidedTest): TestVerdict {
        if (!running(samples)) return TestVerdict(TestLevel.INCONCLUSIVE, "El motor no estaba en marcha", listOf("Esta prueba se hace con el motor en ralentí."))
        val noLoad = samples.elapsed(3, 20).values(Sensor.BATTERY_VOLTAGE)
        val load = samples.elapsed(30, t.durationS - 4).values(Sensor.BATTERY_VOLTAGE)
        if (noLoad.size < 3 || load.size < 3) return TestVerdict(TestLevel.INCONCLUSIVE, "Faltaron lecturas de voltaje", listOf("Repite la prueba sin desconectar el adaptador."))
        val a = noLoad.average(); val b = load.average(); val max = (noLoad + load).max()
        val details = listOf("Sin consumos: ${v(a)} · con todo encendido: ${v(b)} (normal: 13,2–14,8 V; algunos autos modernos bajan a ~12,8 V a propósito).", NOTE_SOCKET)
        return when {
            max > 15.2 -> TestVerdict(TestLevel.FAIL, "Sobrecarga: el regulador no controla el voltaje", details, listOf("alternator"))
            max < 13.0 && b < 12.8 -> TestVerdict(TestLevel.FAIL, "El alternador no está cargando", details, listOf("alternator"))
            b < 12.8 -> TestVerdict(TestLevel.WARN, "El alternador se queda corto con consumo", details, listOf("alternator"))
            else -> TestVerdict(TestLevel.OK, "El alternador carga bien", details)
        }
    }

    fun pedal(samples: List<Sample>): TestVerdict {
        val sensor = listOf(Sensor.PEDAL_D, Sensor.THROTTLE).firstOrNull { s -> samples.values(s).size >= 10 }
            ?: return TestVerdict(TestLevel.INCONCLUSIVE, "Tu auto no entregó la posición del acelerador", emptyList())
        val vals = samples.values(sensor)
        val range = vals.max() - vals.min()
        if (range < 15) return TestVerdict(TestLevel.INCONCLUSIVE, "No detecté que pisaras el pedal", listOf("Pisa lento hasta el fondo cuando la pantalla lo indique."))
        // salto aislado: un valor se aleja mucho de sus vecinos, que entre sí son parecidos (corte de pista)
        val spikes = (1 until vals.size - 1).count { i ->
            abs(vals[i] - vals[i - 1]) > 30 && abs(vals[i] - vals[i + 1]) > 30 && abs(vals[i + 1] - vals[i - 1]) < 15
        }
        val details = mutableListOf("Recorrido medido: ${range.toInt()} % (${sensor.label.lowercase()}).")
        // el sensor E debe moverse junto con el D (son redundantes)
        val e = samples.values(Sensor.PEDAL_E)
        if (sensor == Sensor.PEDAL_D && e.size >= 10 && (e.max() - e.min()) < range * 0.25) {
            details += "La segunda pista del pedal (E) casi no se mueve mientras la primera sí."
            return TestVerdict(TestLevel.FAIL, "Las dos señales del pedal no coinciden", details, listOf("throttle_body"))
        }
        if (spikes > 0) {
            details += "Saltos bruscos en la señal: $spikes."
            return TestVerdict(TestLevel.WARN, "La señal del acelerador tiene cortes", details, listOf("throttle_body"))
        }
        if (range < 55) details += "No llegó a fondo: si lo pisaste completo, el sensor podría estar descalibrado."
        return TestVerdict(if (range < 55) TestLevel.WARN else TestLevel.OK, if (range < 55) "Recorrido incompleto" else "Señal del acelerador limpia", details)
    }

    fun o2(samples: List<Sample>): TestVerdict {
        val warm = samples.filter { (it[Sensor.COOLANT_TEMP] ?: 0.0) >= 70 && (it[Sensor.RPM] ?: 0.0) in 1800.0..3200.0 }
        if (warm.size < 15) return TestVerdict(TestLevel.INCONCLUSIVE, "No se mantuvieron las condiciones", listOf("El motor debe estar en temperatura y a ~2.500 rpm estables."))
        val o2 = warm.values(Sensor.O2_B1S1)
        if (o2.size < 15) return TestVerdict(TestLevel.INCONCLUSIVE, "Tu auto no entregó la sonda O2", emptyList())
        val seconds = ((warm.last().t - warm.first().t) / 1000.0).coerceAtLeast(1.0)
        val crossings = o2.zipWithNext().count { (a, b) -> (a - 0.45) * (b - 0.45) < 0 }
        val per10 = crossings / seconds * 10 / 2   // un ciclo rico↔pobre = 2 cruces
        val details = listOf(
            "Cambios rico↔pobre: ${"%.1f".format(Locale.US, per10)} cada 10 s (buena: 5 o más).",
            "Rango: ${"%.2f".format(Locale.US, o2.min())}–${"%.2f".format(Locale.US, o2.max())} V (buena: bajo 0,2 y sobre 0,7 V).",
        )
        return when {
            o2.max() < 0.55 -> TestVerdict(TestLevel.FAIL, "Sonda marcando siempre pobre", details + "Puede ser la sonda o una entrada de aire.", listOf("o2_upstream", "vacuum_leak"))
            o2.min() > 0.35 -> TestVerdict(TestLevel.FAIL, "Sonda marcando siempre rico", details, listOf("o2_upstream"))
            per10 < 2 -> TestVerdict(TestLevel.FAIL, "Sonda O2 muy lenta", details, listOf("o2_upstream"))
            per10 < 5 || o2.min() > 0.2 || o2.max() < 0.7 -> TestVerdict(TestLevel.WARN, "Sonda O2 algo perezosa", details, listOf("o2_upstream"))
            else -> TestVerdict(TestLevel.OK, "La sonda O2 responde bien", details)
        }
    }

    private fun trim(s: Sample, bank: Int): Double? {
        s[Sensor.FUEL_SYSTEM]?.let { if (it.toInt() != 2 && it.toInt() != 16) return null }
        val st = if (bank == 1) s[Sensor.STFT_B1] else s[Sensor.STFT_B2]
        val lt = if (bank == 1) s[Sensor.LTFT_B1] else s[Sensor.LTFT_B2]
        if (st == null && lt == null) return null
        return (st ?: 0.0) + (lt ?: 0.0)
    }

    fun vacuum(samples: List<Sample>, t: GuidedTest): TestVerdict {
        val warm = samples.filter { (it[Sensor.COOLANT_TEMP] ?: 0.0) >= 70 }
        val idle = warm.elapsed(5, 30).filter { (it[Sensor.RPM] ?: 0.0) in 450.0..1100.0 }.mapNotNull { trim(it, 1) }
        val high = warm.elapsed(35, t.durationS).filter { (it[Sensor.RPM] ?: 0.0) in 2000.0..3200.0 }.mapNotNull { trim(it, 1) }
        if (idle.size < 8 || high.size < 8) return TestVerdict(TestLevel.INCONCLUSIVE, "No se mantuvieron las condiciones",
            listOf("Motor en temperatura: 25 s en ralentí y luego 2.500 rpm estables."))
        val a = idle.average(); val b = high.average()
        val details = listOf("Corrección total en ralentí: ${pct(a)} · a 2.500 rpm: ${pct(b)} (normal: entre −10 % y +10 %).")
        return when {
            a > 10 && b < a - 6 -> TestVerdict(TestLevel.WARN, "Probable fuga de vacío (entra aire falso)", details +
                "La mezcla se corrige en ralentí y mejora al acelerar: típico de una manguera rota o empaquetadura de admisión.", listOf("vacuum_leak"))
            a > 10 && b > 10 -> TestVerdict(TestLevel.WARN, "Mezcla pobre en todo rango", details +
                "Apunta a falta de combustible (bomba, filtro, inyectores) o a un sensor MAF que mide de menos.", listOf("fuel_pump", "maf_clean"))
            a < -10 && b < -10 -> TestVerdict(TestLevel.WARN, "Mezcla rica en todo rango", details +
                "Puede ser un inyector que gotea, presión de combustible alta o un MAF que mide de más.", listOf("injector_cleaning", "maf_clean"))
            else -> TestVerdict(TestLevel.OK, "Sin señales de fugas de vacío", details)
        }
    }

    fun rail(samples: List<Sample>, t: GuidedTest): TestVerdict {
        fun railOf(s: Sample) = s[Sensor.FUEL_RAIL] ?: s[Sensor.FUEL_RAIL_ABS]
        val idle = samples.elapsed(3, 15).filter { (it[Sensor.RPM] ?: 0.0) in 500.0..1100.0 }.mapNotNull { railOf(it) }
        val revs = samples.elapsed(15, t.durationS).mapNotNull { railOf(it) }
        if (idle.size < 5 || revs.size < 5) return TestVerdict(TestLevel.INCONCLUSIVE, "Faltaron lecturas de presión del riel",
            listOf("Motor en temperatura y en ralentí al iniciar la prueba."))
        val a = idle.average(); val peak = revs.max()
        val details = listOf(
            "Ralentí: ${"%.0f".format(Locale.US, a)} MPa · máximo al acelerar: ${"%.0f".format(Locale.US, peak)} MPa.",
            "Referencia típica de riel común: 20–45 MPa en ralentí y al menos 1,5 veces eso al acelerar. Varía por motor: tómalo como orientación.",
        )
        return when {
            a < 15 -> TestVerdict(TestLevel.FAIL, "Presión baja en ralentí", details +
                "Puede ser la bomba de alta, el regulador o inyectores con retorno excesivo.", listOf("injector_replace", "fuel_filter"))
            peak < a * 1.5 -> TestVerdict(TestLevel.WARN, "La presión no sube bien al acelerar", details, listOf("fuel_filter", "injector_replace"))
            else -> TestVerdict(TestLevel.OK, "El riel de combustible sostiene la presión", details)
        }
    }
}
