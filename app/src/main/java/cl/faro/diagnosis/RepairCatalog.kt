package cl.faro.diagnosis

/**
 * Catálogo de reparaciones con precios REFERENCIALES en pesos chilenos (CLP) para un auto de marca
 * "estándar" (japonesa/coreana) en un taller independiente de Santiago. Repuesto alternativo → original.
 * Los multiplicadores por marca y la tarifa de mano de obra están en [CostEstimator].
 *
 * IMPORTANTE: son valores de partida para el MVP. Deben calibrarse con cotizaciones reales; ese es justamente
 * el dato que generará el marketplace cuando los talleres respondan.
 */
data class RepairItem(
    val key: String,
    val name: String,
    val partsMin: Long,
    val partsMax: Long,
    val laborMinH: Double,
    val laborMaxH: Double,
    val note: String = "",
)

object RepairCatalog {

    private fun r(key: String, name: String, pMin: Int, pMax: Int, hMin: Double, hMax: Double, note: String = "") =
        RepairItem(key, name, pMin * 1000L, pMax * 1000L, hMin, hMax, note)

    val items: Map<String, RepairItem> = listOf(
        // Encendido
        r("spark_plugs", "Cambio de bujías", 20, 90, 0.5, 1.5),
        r("ignition_coil", "Bobina de encendido (1 unidad)", 35, 130, 0.3, 1.0),
        r("low_compression", "Prueba de compresión / fuga de cilindros", 0, 0, 1.0, 2.0, "Diagnóstico; la reparación depende del resultado"),
        r("knock_sensor", "Sensor de detonación", 30, 110, 0.5, 2.0),
        r("crank_sensor", "Sensor de cigüeñal (CKP)", 25, 90, 0.5, 1.5),
        r("cam_sensor", "Sensor de árbol de levas (CMP)", 25, 90, 0.5, 1.0),
        r("vvt_solenoid", "Solenoide de distribución variable (VVT)", 45, 160, 0.5, 1.5),
        r("oil_change", "Cambio de aceite y filtro", 35, 90, 0.5, 0.8),
        r("timing_chain", "Kit de cadena/correa de distribución", 120, 450, 3.0, 8.0),
        r("carbon_cleaning", "Descarbonización y limpieza de admisión", 30, 80, 1.0, 2.0),
        // Aire y combustible
        r("vacuum_leak", "Reparar toma de aire (mangueras de vacío)", 5, 40, 0.5, 1.5, "Incluye prueba de humo"),
        r("pcv_valve", "Válvula PCV y manguera", 8, 45, 0.3, 1.0),
        r("intake_gasket", "Empaquetadura de múltiple de admisión", 20, 90, 1.5, 4.0),
        r("maf_clean", "Limpieza de sensor MAF", 8, 15, 0.3, 0.5),
        r("maf_replace", "Sensor MAF (flujo de aire)", 60, 260, 0.3, 0.5),
        r("map_sensor", "Sensor MAP", 25, 95, 0.3, 0.5),
        r("iat_sensor", "Sensor de temperatura de aire", 12, 45, 0.3, 0.5),
        r("throttle_body_clean", "Limpieza de cuerpo de aceleración", 8, 15, 0.5, 1.0),
        r("throttle_body", "Cuerpo de aceleración / sensor TPS", 90, 380, 0.5, 1.5),
        r("iac_valve", "Válvula de control de ralentí (IAC)", 40, 150, 0.5, 1.0),
        r("fuel_filter", "Filtro de combustible", 10, 45, 0.5, 1.5),
        r("fuel_pump", "Bomba de combustible", 60, 260, 1.5, 3.0),
        r("fuel_pressure_regulator", "Regulador de presión de combustible", 30, 120, 1.0, 2.0),
        r("injector_cleaning", "Limpieza de inyectores (ultrasonido)", 40, 70, 1.0, 2.0),
        r("injector_replace", "Inyector (1 unidad)", 60, 250, 1.0, 2.5),
        r("boost_leak", "Fuga en sistema de turbo (mangueras/intercooler)", 15, 90, 1.0, 2.0),
        r("turbo_actuator", "Actuador / válvula wastegate o VGT", 120, 420, 1.5, 3.0),
        r("turbo_replace", "Turbo reconstruido o nuevo", 400, 1200, 3.0, 6.0),
        // Refrigeración
        r("thermostat", "Termostato + refrigerante", 25, 80, 1.0, 2.5),
        r("ect_sensor", "Sensor de temperatura de refrigerante", 10, 40, 0.3, 1.0),
        r("water_pump", "Bomba de agua", 40, 160, 2.0, 4.0),
        r("radiator_fan", "Electroventilador o su relé", 25, 200, 0.5, 2.0),
        r("coolant_leak", "Reparar fuga de refrigerante (mangueras)", 15, 60, 0.5, 2.0),
        r("radiator", "Radiador", 80, 260, 1.5, 3.0),
        r("head_gasket", "Empaquetadura de culata", 120, 350, 8.0, 16.0, "Solo si se confirma con prueba de CO₂ en refrigerante"),
        // Eléctrico
        r("alternator", "Alternador (reconstruido o nuevo)", 120, 360, 1.0, 2.5),
        r("voltage_regulator", "Regulador de voltaje", 30, 90, 1.0, 2.0),
        r("drive_belt", "Correa de accesorios y tensor", 15, 60, 0.5, 1.5),
        r("power_steering", "Revisión de dirección hidráulica (líquido, fugas, bomba)", 10, 180, 0.5, 2.5),
        r("battery", "Batería", 70, 170, 0.2, 0.5),
        r("wiring_repair", "Revisión y reparación de cableado/conector", 0, 30, 0.5, 2.5),
        r("ecu_repair", "Diagnóstico/reparación de computador (ECU)", 0, 250, 1.0, 4.0),
        r("speed_sensor", "Sensor de velocidad", 20, 80, 0.5, 1.0),
        r("abs_sensor", "Sensor ABS de rueda", 25, 90, 0.5, 1.0),
        // Emisiones
        r("o2_upstream", "Sonda O2 antes del catalizador", 35, 160, 0.5, 1.0),
        r("o2_downstream", "Sonda O2 después del catalizador", 35, 150, 0.5, 1.0),
        r("catalytic_converter", "Catalizador", 180, 700, 1.0, 2.5),
        r("exhaust_leak", "Reparar fuga de escape", 15, 80, 0.5, 2.0),
        r("egr_valve", "Válvula EGR (limpieza o cambio)", 20, 300, 1.0, 3.0),
        r("evap_purge_valve", "Válvula de purga EVAP (canister)", 25, 90, 0.5, 1.0),
        r("gas_cap", "Tapa de combustible", 8, 30, 0.1, 0.2),
        r("evap_leak", "Prueba de humo y reparación EVAP", 10, 60, 1.0, 2.0),
        r("exhaust_temp_sensor", "Sensor de temperatura del escape o del catalizador", 30, 120, 0.5, 1.5),
        r("dpf_service", "Regeneración / limpieza de filtro de partículas (DPF)", 0, 150, 1.0, 3.0),
        r("glow_plugs", "Bujías de precalentamiento (juego)", 40, 160, 1.0, 3.0),
        // Mantención periódica
        r("air_filter", "Filtro de aire", 8, 30, 0.2, 0.4),
        r("cabin_filter", "Filtro de habitáculo (polen)", 8, 30, 0.2, 0.5),
        r("brake_pads", "Pastillas de freno (eje)", 25, 90, 0.8, 1.5),
        r("brake_discs", "Discos y pastillas de freno (eje)", 70, 250, 1.0, 2.0),
        r("brake_fluid", "Cambio de líquido de frenos", 8, 20, 0.5, 1.0),
        r("coolant_flush", "Cambio de refrigerante", 15, 45, 0.5, 1.0),
        r("timing_belt_kit", "Kit de correa de distribución + bomba de agua", 90, 300, 2.5, 5.0),
        r("tires", "Juego de 4 neumáticos", 160, 480, 0.5, 1.0),
        r("suspension", "Amortiguadores (par) y bujes", 80, 300, 1.5, 3.0),
        r("clutch", "Kit de embrague", 150, 450, 3.0, 6.0),
        // Transmisión y general
        r("transmission_service", "Cambio de aceite de caja automática", 60, 180, 1.0, 2.0),
        r("transmission_diag", "Diagnóstico de transmisión", 0, 0, 1.0, 2.0),
        r("electrical_diag", "Diagnóstico eléctrico / módulos", 0, 0, 1.0, 2.0),
        r("general_diag", "Diagnóstico en taller para ubicar la falla", 0, 0, 0.7, 1.2),
    ).associateBy { it.key }

    operator fun get(key: String): RepairItem = items[key] ?: items.getValue("general_diag")
}
