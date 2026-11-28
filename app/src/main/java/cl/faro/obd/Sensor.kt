package cl.faro.obd

/**
 * Parámetros OBD-II genéricos (modo 01) que lee la app.
 * [fast] = se lee en cada ciclo; el resto cada ~8 ciclos.
 * BATTERY_VOLTAGE se obtiene con el comando ATRV del adaptador (no es un PID).
 */
enum class Sensor(
    val pid: Int,
    val label: String,
    val unit: String,
    val bytes: Int,
    val fast: Boolean,
    val decimals: Int,
    val decode: (IntArray) -> Double,
) {
    ENGINE_LOAD(0x04, "Carga del motor", "%", 1, true, 0, { it[0] * 100.0 / 255 }),
    COOLANT_TEMP(0x05, "Temp. refrigerante", "°C", 1, false, 0, { it[0] - 40.0 }),
    STFT_B1(0x06, "Corrección corto plazo B1", "%", 1, true, 1, { (it[0] - 128) * 100.0 / 128 }),
    LTFT_B1(0x07, "Corrección largo plazo B1", "%", 1, true, 1, { (it[0] - 128) * 100.0 / 128 }),
    STFT_B2(0x08, "Corrección corto plazo B2", "%", 1, true, 1, { (it[0] - 128) * 100.0 / 128 }),
    LTFT_B2(0x09, "Corrección largo plazo B2", "%", 1, true, 1, { (it[0] - 128) * 100.0 / 128 }),
    FUEL_PRESSURE(0x0A, "Presión de combustible", "kPa", 1, false, 0, { it[0] * 3.0 }),
    MAP(0x0B, "Presión colector (MAP)", "kPa", 1, true, 0, { it[0].toDouble() }),
    RPM(0x0C, "RPM", "rpm", 2, true, 0, { (it[0] * 256 + it[1]) / 4.0 }),
    SPEED(0x0D, "Velocidad", "km/h", 1, true, 0, { it[0].toDouble() }),
    TIMING_ADVANCE(0x0E, "Avance de encendido", "°", 1, true, 1, { it[0] / 2.0 - 64 }),
    INTAKE_TEMP(0x0F, "Temp. aire admisión", "°C", 1, false, 0, { it[0] - 40.0 }),
    MAF(0x10, "Flujo de aire (MAF)", "g/s", 2, true, 2, { (it[0] * 256 + it[1]) / 100.0 }),
    THROTTLE(0x11, "Posición acelerador", "%", 1, true, 0, { it[0] * 100.0 / 255 }),
    O2_B1S1(0x14, "Sonda O2 antes catalizador", "V", 2, true, 3, { it[0] / 200.0 }),
    O2_B1S2(0x15, "Sonda O2 después catalizador", "V", 2, true, 3, { it[0] / 200.0 }),
    RUN_TIME(0x1F, "Tiempo desde arranque", "s", 2, false, 0, { (it[0] * 256 + it[1]).toDouble() }),
    DIST_MIL(0x21, "Km con check engine encendido", "km", 2, false, 0, { (it[0] * 256 + it[1]).toDouble() }),
    FUEL_LEVEL(0x2F, "Nivel de combustible", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    DIST_SINCE_CLEAR(0x31, "Km desde borrado de códigos", "km", 2, false, 0, { (it[0] * 256 + it[1]).toDouble() }),
    BARO(0x33, "Presión atmosférica", "kPa", 1, false, 0, { it[0].toDouble() }),
    LAMBDA_B1S1(0x34, "Lambda (sonda banda ancha)", "λ", 4, true, 3, { (it[0] * 256 + it[1]) * 2.0 / 65536 }),
    MODULE_VOLTAGE(0x42, "Voltaje computador", "V", 2, false, 2, { (it[0] * 256 + it[1]) / 1000.0 }),
    AMBIENT_TEMP(0x46, "Temp. ambiente", "°C", 1, false, 0, { it[0] - 40.0 }),
    OIL_TEMP(0x5C, "Temp. aceite", "°C", 1, false, 0, { it[0] - 40.0 }),
    ODOMETER(0xA6, "Odómetro", "km", 4, false, 0, {
        ((it[0].toLong() shl 24) or (it[1].toLong() shl 16) or (it[2].toLong() shl 8) or it[3].toLong()) / 10.0
    }),
    BATTERY_VOLTAGE(-1, "Batería", "V", 0, false, 2, { 0.0 });

    fun format(value: Double): String = "%.${decimals}f".format(java.util.Locale.US, value)

    companion object {
        fun byPid(pid: Int): Sensor? = entries.firstOrNull { it.pid == pid }
    }
}

/** Estado de monitores de preparación (PID 01 01). */
data class MonitorStatus(
    val milOn: Boolean,
    val dtcCount: Int,
    val monitorsAvailable: Int,
    val monitorsIncomplete: Int,
    val compressionIgnition: Boolean,
)
