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
    /** Para PIDs que son estados y no medidas (ej. lazo abierto/cerrado): texto en vez de número. */
    val describe: ((Double) -> String)? = null,
) {
    FUEL_SYSTEM(0x03, "Control de mezcla", "", 2, true, 0, { it[0].toDouble() }, { fuelSystemText(it.toInt()) }),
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
    O2_B2S1(0x18, "Sonda O2 antes catalizador B2", "V", 2, false, 3, { it[0] / 200.0 }),
    O2_B2S2(0x19, "Sonda O2 después catalizador B2", "V", 2, false, 3, { it[0] / 200.0 }),
    RUN_TIME(0x1F, "Tiempo desde arranque", "s", 2, false, 0, { (it[0] * 256 + it[1]).toDouble() }),
    DIST_MIL(0x21, "Km con check engine encendido", "km", 2, false, 0, { (it[0] * 256 + it[1]).toDouble() }),
    FUEL_RAIL_REL(0x22, "Presión riel (rel. colector)", "kPa", 2, false, 0, { u16(it) * 0.079 }),
    FUEL_RAIL(0x23, "Presión riel de combustible", "MPa", 2, true, 1, { u16(it) * 10.0 / 1000 }),
    LAMBDA_V_B1S1(0x24, "Lambda sonda 1 (voltaje)", "λ", 4, true, 3, { u16(it) * 2.0 / 65536 }),
    EGR_CMD(0x2C, "EGR comandada", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    EGR_ERROR(0x2D, "Error de EGR", "%", 1, false, 1, { (it[0] - 128) * 100.0 / 128 }),
    EVAP_PURGE(0x2E, "Purga EVAP comandada", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    FUEL_LEVEL(0x2F, "Nivel de combustible", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    WARMUPS_SINCE_CLEAR(0x30, "Calentamientos desde borrado", "", 1, false, 0, { it[0].toDouble() }),
    DIST_SINCE_CLEAR(0x31, "Km desde borrado de códigos", "km", 2, false, 0, { (it[0] * 256 + it[1]).toDouble() }),
    BARO(0x33, "Presión atmosférica", "kPa", 1, false, 0, { it[0].toDouble() }),
    LAMBDA_B1S1(0x34, "Lambda (sonda banda ancha)", "λ", 4, true, 3, { (it[0] * 256 + it[1]) * 2.0 / 65536 }),
    EVAP_PRESSURE(0x32, "Presión vapor EVAP", "Pa", 2, false, 0, { s16(it) / 4.0 }),
    CAT_TEMP_B1S1(0x3C, "Temp. catalizador (entrada)", "°C", 2, false, 0, { u16(it) / 10.0 - 40 }),
    CAT_TEMP_B1S2(0x3E, "Temp. catalizador (salida)", "°C", 2, false, 0, { u16(it) / 10.0 - 40 }),
    MODULE_VOLTAGE(0x42, "Voltaje computador", "V", 2, false, 2, { (it[0] * 256 + it[1]) / 1000.0 }),
    ABS_LOAD(0x43, "Carga absoluta", "%", 2, false, 0, { u16(it) * 100.0 / 255 }),
    LAMBDA_CMD(0x44, "Lambda comandada", "λ", 2, false, 3, { u16(it) * 2.0 / 65536 }),
    REL_THROTTLE(0x45, "Acelerador relativo", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    AMBIENT_TEMP(0x46, "Temp. ambiente", "°C", 1, false, 0, { it[0] - 40.0 }),
    THROTTLE_B(0x47, "Posición acelerador B", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    PEDAL_D(0x49, "Pedal acelerador D", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    PEDAL_E(0x4A, "Pedal acelerador E", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    THROTTLE_CMD(0x4C, "Acelerador comandado", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    TIME_MIL_ON(0x4D, "Minutos con check engine", "min", 2, false, 0, { u16(it).toDouble() }),
    TIME_SINCE_CLEAR(0x4E, "Minutos desde borrado", "min", 2, false, 0, { u16(it).toDouble() }),
    FUEL_TYPE(0x51, "Tipo de combustible (ECU)", "", 1, false, 0, { it[0].toDouble() }, { fuelTypeText(it.toInt()) }),
    ETHANOL(0x52, "Etanol en combustible", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    FUEL_RAIL_ABS(0x59, "Presión riel (absoluta)", "MPa", 2, false, 1, { u16(it) * 10.0 / 1000 }),
    HYBRID_BATTERY(0x5B, "Batería híbrida", "%", 1, false, 0, { it[0] * 100.0 / 255 }),
    OIL_TEMP(0x5C, "Temp. aceite", "°C", 1, false, 0, { it[0] - 40.0 }),
    INJECTION_TIMING(0x5D, "Avance de inyección", "°", 2, false, 1, { u16(it) / 128.0 - 210 }),
    FUEL_RATE(0x5E, "Consumo instantáneo", "L/h", 2, false, 1, { u16(it) / 20.0 }),
    TORQUE_DEMAND(0x61, "Torque pedido", "%", 1, false, 0, { it[0] - 125.0 }),
    TORQUE_ACTUAL(0x62, "Torque entregado", "%", 1, false, 0, { it[0] - 125.0 }),
    TORQUE_REF(0x63, "Torque de referencia", "Nm", 2, false, 0, { u16(it).toDouble() }),
    // PIDs con varios sensores: el primer byte dice cuáles existen; se toma el sensor A / banco 1
    BOOST_CMD(0x70, "Turbo: presión comandada", "kPa", 10, false, 0, { (it[1] * 256 + it[2]) * 0.03125 }),
    BOOST_ACTUAL(0x70, "Turbo: presión real", "kPa", 10, true, 0, { (it[3] * 256 + it[4]) * 0.03125 }),
    EGT_B1S1(0x78, "Temp. gases de escape", "°C", 9, false, 0, { (it[1] * 256 + it[2]) / 10.0 - 40 }),
    DPF_DELTA_P(0x7A, "Filtro de partículas: ΔP", "kPa", 7, false, 2, { ((it[1] * 256 + it[2]).toShort()) * 0.01 }),
    DPF_TEMP_IN(0x7C, "Filtro de partículas: temp.", "°C", 9, false, 0, { (it[1] * 256 + it[2]) / 10.0 - 40 }),
    MAP_HI(0x87, "Presión colector (alta)", "kPa", 5, false, 0, { (it[1] * 256 + it[2]) / 32.0 }),
    ODOMETER(0xA6, "Odómetro", "km", 4, false, 0, {
        ((it[0].toLong() shl 24) or (it[1].toLong() shl 16) or (it[2].toLong() shl 8) or it[3].toLong()) / 10.0
    }),
    BATTERY_VOLTAGE(-1, "Batería", "V", 0, false, 2, { 0.0 });

    fun format(value: Double): String = describe?.invoke(value) ?: "%.${decimals}f".format(java.util.Locale.US, value)

    /** Varios sensores en un mismo PID (ej. 0x70 turbo): se lee una vez y se decodifica cada uno. */
    val sharedPid: Boolean get() = entries.count { it.pid == pid } > 1

    companion object {
        fun byPid(pid: Int): Sensor? = entries.firstOrNull { it.pid == pid }
    }
}

private fun u16(b: IntArray) = b[0] * 256 + b[1]
private fun s16(b: IntArray) = (b[0] * 256 + b[1]).toShort().toInt()

fun fuelSystemText(code: Int): String = when (code) {
    1 -> "Lazo abierto (frío)"
    2 -> "Lazo cerrado"
    4 -> "Lazo abierto (carga o freno motor)"
    8 -> "Lazo abierto (falla)"
    16 -> "Lazo cerrado (sensor con falla)"
    0 -> "Sin dato"
    else -> "Código $code"
}

fun fuelTypeText(code: Int): String = when (code) {
    1 -> "Bencina"; 2 -> "Metanol"; 3 -> "Etanol"; 4 -> "Diésel"; 5 -> "GLP"; 6 -> "GNC"; 8 -> "Eléctrico"
    in 9..16 -> "Bicombustible"; 17, 18, 19, 20, 21, 22, 23 -> "Híbrido"
    else -> "Código $code"
}

/** Estado de monitores de preparación (PID 01 01). */
data class MonitorStatus(
    val milOn: Boolean,
    val dtcCount: Int,
    val monitorsAvailable: Int,
    val monitorsIncomplete: Int,
    val compressionIgnition: Boolean,
)
