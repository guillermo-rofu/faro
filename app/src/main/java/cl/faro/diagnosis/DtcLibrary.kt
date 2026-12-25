package cl.faro.diagnosis

/** Biblioteca offline de códigos de falla genéricos (SAE J2012) en español, con causas probables. */
object DtcLibrary {

    data class DtcInfo(
        val code: String,
        val description: String,
        val system: VehicleSystem,
        val severity: Severity,
        val causes: List<Cause>,
        val known: Boolean,
    )

    private fun c(vararg pairs: Pair<String, Double>) = pairs.map { Cause(it.first, it.second) }

    private data class Entry(val desc: String, val system: VehicleSystem, val sev: Severity, val causes: List<Cause>)

    private val E = VehicleSystem.ENGINE
    private val F = VehicleSystem.ENGINE
    private val T = VehicleSystem.DIESEL_TURBO
    private val C = VehicleSystem.COOLING
    private val L = VehicleSystem.ELECTRICAL
    private val M = VehicleSystem.EMISSIONS

    private val lean = c("vacuum_leak" to 0.4, "maf_clean" to 0.25, "fuel_filter" to 0.15, "fuel_pump" to 0.1, "injector_cleaning" to 0.1)
    private val rich = c("injector_replace" to 0.3, "fuel_pressure_regulator" to 0.25, "o2_upstream" to 0.2, "maf_replace" to 0.15, "ect_sensor" to 0.1)
    private val evap = c("gas_cap" to 0.4, "evap_purge_valve" to 0.35, "evap_leak" to 0.25)

    private val table: Map<String, Entry> = mapOf(
        "P0010" to Entry("Circuito del actuador de levas (VVT) banco 1", E, Severity.WARNING, c("vvt_solenoid" to 0.6, "wiring_repair" to 0.25, "oil_change" to 0.15)),
        "P0011" to Entry("Distribución variable adelantada / rendimiento banco 1", E, Severity.WARNING, c("oil_change" to 0.35, "vvt_solenoid" to 0.4, "timing_chain" to 0.25)),
        "P0012" to Entry("Distribución variable retrasada banco 1", E, Severity.WARNING, c("oil_change" to 0.35, "vvt_solenoid" to 0.4, "timing_chain" to 0.25)),
        "P0014" to Entry("Distribución variable de escape adelantada banco 1", E, Severity.WARNING, c("oil_change" to 0.35, "vvt_solenoid" to 0.45, "timing_chain" to 0.2)),
        "P0016" to Entry("Correlación cigüeñal / árbol de levas banco 1", E, Severity.CRITICAL, c("timing_chain" to 0.5, "cam_sensor" to 0.2, "crank_sensor" to 0.15, "vvt_solenoid" to 0.15)),
        "P0087" to Entry("Presión del riel de combustible demasiado baja", T, Severity.WARNING, c("fuel_filter" to 0.4, "fuel_pump" to 0.4, "fuel_pressure_regulator" to 0.2)),
        "P0088" to Entry("Presión del riel de combustible demasiado alta", T, Severity.WARNING, c("fuel_pressure_regulator" to 0.7, "wiring_repair" to 0.3)),
        "P0101" to Entry("Sensor MAF: rango / rendimiento", F, Severity.WARNING, c("maf_clean" to 0.45, "vacuum_leak" to 0.3, "maf_replace" to 0.25)),
        "P0102" to Entry("Sensor MAF: señal baja", F, Severity.WARNING, c("maf_replace" to 0.5, "wiring_repair" to 0.5)),
        "P0103" to Entry("Sensor MAF: señal alta", F, Severity.WARNING, c("maf_replace" to 0.5, "wiring_repair" to 0.5)),
        "P0106" to Entry("Sensor MAP: rango / rendimiento", F, Severity.WATCH, c("map_sensor" to 0.5, "vacuum_leak" to 0.5)),
        "P0107" to Entry("Sensor MAP: señal baja", F, Severity.WATCH, c("map_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0108" to Entry("Sensor MAP: señal alta", F, Severity.WATCH, c("map_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0112" to Entry("Sensor de temperatura de aire: señal baja", F, Severity.WATCH, c("iat_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0113" to Entry("Sensor de temperatura de aire: señal alta", F, Severity.WATCH, c("iat_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0116" to Entry("Sensor de temperatura de refrigerante: rango", C, Severity.WATCH, c("ect_sensor" to 0.6, "thermostat" to 0.4)),
        "P0117" to Entry("Sensor de temperatura de refrigerante: señal baja", C, Severity.WATCH, c("ect_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0118" to Entry("Sensor de temperatura de refrigerante: señal alta", C, Severity.WATCH, c("ect_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0121" to Entry("Sensor de posición del acelerador (TPS): rango", F, Severity.WARNING, c("throttle_body" to 0.6, "wiring_repair" to 0.4)),
        "P0122" to Entry("Sensor TPS: señal baja", F, Severity.WARNING, c("throttle_body" to 0.6, "wiring_repair" to 0.4)),
        "P0123" to Entry("Sensor TPS: señal alta", F, Severity.WARNING, c("throttle_body" to 0.6, "wiring_repair" to 0.4)),
        "P0125" to Entry("Temperatura insuficiente para control de mezcla en lazo cerrado", C, Severity.WATCH, c("thermostat" to 0.7, "ect_sensor" to 0.3)),
        "P0128" to Entry("Temperatura de refrigerante bajo la del termostato", C, Severity.WATCH, c("thermostat" to 0.75, "ect_sensor" to 0.25)),
        "P0130" to Entry("Sonda O2 B1S1: circuito", M, Severity.WATCH, c("o2_upstream" to 0.7, "wiring_repair" to 0.3)),
        "P0131" to Entry("Sonda O2 B1S1: voltaje bajo", M, Severity.WATCH, c("o2_upstream" to 0.5, "vacuum_leak" to 0.25, "exhaust_leak" to 0.25)),
        "P0132" to Entry("Sonda O2 B1S1: voltaje alto", M, Severity.WATCH, c("o2_upstream" to 0.7, "wiring_repair" to 0.3)),
        "P0133" to Entry("Sonda O2 B1S1: respuesta lenta", M, Severity.WATCH, c("o2_upstream" to 0.75, "exhaust_leak" to 0.25)),
        "P0134" to Entry("Sonda O2 B1S1: sin actividad", M, Severity.WATCH, c("o2_upstream" to 0.7, "wiring_repair" to 0.3)),
        "P0135" to Entry("Calefactor sonda O2 B1S1", M, Severity.WATCH, c("o2_upstream" to 0.8, "wiring_repair" to 0.2)),
        "P0136" to Entry("Sonda O2 B1S2: circuito", M, Severity.WATCH, c("o2_downstream" to 0.7, "wiring_repair" to 0.3)),
        "P0137" to Entry("Sonda O2 B1S2: voltaje bajo", M, Severity.WATCH, c("o2_downstream" to 0.6, "exhaust_leak" to 0.4)),
        "P0138" to Entry("Sonda O2 B1S2: voltaje alto", M, Severity.WATCH, c("o2_downstream" to 0.8, "wiring_repair" to 0.2)),
        "P0141" to Entry("Calefactor sonda O2 B1S2", M, Severity.WATCH, c("o2_downstream" to 0.8, "wiring_repair" to 0.2)),
        "P0171" to Entry("Mezcla demasiado pobre banco 1", F, Severity.WARNING, lean),
        "P0174" to Entry("Mezcla demasiado pobre banco 2", F, Severity.WARNING, lean),
        "P0172" to Entry("Mezcla demasiado rica banco 1", F, Severity.WARNING, rich),
        "P0175" to Entry("Mezcla demasiado rica banco 2", F, Severity.WARNING, rich),
        "P0217" to Entry("Sobrecalentamiento del motor", C, Severity.CRITICAL, c("coolant_leak" to 0.3, "thermostat" to 0.25, "radiator_fan" to 0.2, "water_pump" to 0.15, "head_gasket" to 0.1)),
        "P0230" to Entry("Circuito de bomba de combustible", F, Severity.WARNING, c("fuel_pump" to 0.5, "wiring_repair" to 0.5)),
        "P0234" to Entry("Sobrepresión del turbo", T, Severity.WARNING, c("turbo_actuator" to 0.7, "map_sensor" to 0.3)),
        "P0299" to Entry("Baja presión del turbo", T, Severity.WARNING, c("boost_leak" to 0.45, "turbo_actuator" to 0.3, "turbo_replace" to 0.15, "map_sensor" to 0.1)),
        "P0300" to Entry("Fallas de encendido aleatorias / múltiples cilindros", E, Severity.WARNING, c("spark_plugs" to 0.35, "ignition_coil" to 0.25, "vacuum_leak" to 0.15, "injector_cleaning" to 0.15, "low_compression" to 0.1)),
        "P0325" to Entry("Circuito del sensor de detonación", E, Severity.WATCH, c("knock_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0335" to Entry("Circuito del sensor de cigüeñal", E, Severity.CRITICAL, c("crank_sensor" to 0.7, "wiring_repair" to 0.3)),
        "P0340" to Entry("Circuito del sensor de árbol de levas", E, Severity.WARNING, c("cam_sensor" to 0.6, "wiring_repair" to 0.25, "timing_chain" to 0.15)),
        "P0400" to Entry("Flujo de recirculación de gases (EGR)", M, Severity.WATCH, c("egr_valve" to 0.8, "vacuum_leak" to 0.2)),
        "P0401" to Entry("Flujo EGR insuficiente", M, Severity.WATCH, c("egr_valve" to 0.8, "carbon_cleaning" to 0.2)),
        "P0402" to Entry("Flujo EGR excesivo", M, Severity.WATCH, c("egr_valve" to 0.9, "wiring_repair" to 0.1)),
        "P0420" to Entry("Eficiencia del catalizador bajo el umbral banco 1", M, Severity.WARNING, c("catalytic_converter" to 0.6, "o2_downstream" to 0.2, "exhaust_leak" to 0.2)),
        "P0425" to Entry("Sensor de temperatura del catalizador, banco 1", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0426" to Entry("Sensor de temperatura del catalizador: lectura fuera de rango, banco 1", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.7, "wiring_repair" to 0.3)),
        "P0427" to Entry("Sensor de temperatura del catalizador: señal baja, banco 1", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P0428" to Entry("Sensor de temperatura del catalizador: señal alta, banco 1", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P0435" to Entry("Sensor de temperatura del catalizador, banco 2", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0437" to Entry("Sensor de temperatura del catalizador: señal baja, banco 2", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P0438" to Entry("Sensor de temperatura del catalizador: señal alta, banco 2", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P0544" to Entry("Sensor de temperatura de los gases de escape, banco 1", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0545" to Entry("Sensor de temperatura de los gases de escape: señal baja, banco 1", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P0546" to Entry("Sensor de temperatura de los gases de escape: señal alta, banco 1", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P2032" to Entry("Sensor 2 de temperatura de los gases de escape: señal baja", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P2033" to Entry("Sensor 2 de temperatura de los gases de escape: señal alta", M, Severity.WATCH, c("exhaust_temp_sensor" to 0.55, "wiring_repair" to 0.45)),
        "P0430" to Entry("Eficiencia del catalizador bajo el umbral banco 2", M, Severity.WARNING, c("catalytic_converter" to 0.6, "o2_downstream" to 0.2, "exhaust_leak" to 0.2)),
        "P0440" to Entry("Sistema de control de emisiones evaporativas (EVAP)", M, Severity.WATCH, evap),
        "P0441" to Entry("EVAP: flujo de purga incorrecto", M, Severity.WATCH, c("evap_purge_valve" to 0.7, "evap_leak" to 0.3)),
        "P0442" to Entry("EVAP: fuga pequeña detectada", M, Severity.WATCH, evap),
        "P0446" to Entry("EVAP: circuito de ventilación", M, Severity.WATCH, c("evap_leak" to 0.6, "wiring_repair" to 0.4)),
        "P0455" to Entry("EVAP: fuga grande detectada", M, Severity.WATCH, evap),
        "P0456" to Entry("EVAP: fuga muy pequeña detectada", M, Severity.WATCH, evap),
        "P0457" to Entry("EVAP: tapa de combustible suelta o ausente", M, Severity.INFO, c("gas_cap" to 0.9, "evap_leak" to 0.1)),
        "P0480" to Entry("Circuito del electroventilador 1", C, Severity.WARNING, c("radiator_fan" to 0.7, "wiring_repair" to 0.3)),
        "P0500" to Entry("Sensor de velocidad del vehículo", L, Severity.WATCH, c("speed_sensor" to 0.6, "wiring_repair" to 0.4)),
        "P0505" to Entry("Sistema de control de ralentí", F, Severity.WATCH, c("throttle_body_clean" to 0.5, "iac_valve" to 0.3, "vacuum_leak" to 0.2)),
        "P0506" to Entry("Ralentí más bajo de lo esperado", F, Severity.WATCH, c("throttle_body_clean" to 0.6, "iac_valve" to 0.4)),
        "P0507" to Entry("Ralentí más alto de lo esperado", F, Severity.WATCH, c("vacuum_leak" to 0.5, "throttle_body_clean" to 0.3, "iac_valve" to 0.2)),
        "P0562" to Entry("Voltaje del sistema bajo", L, Severity.WARNING, c("alternator" to 0.5, "battery" to 0.25, "drive_belt" to 0.1, "wiring_repair" to 0.15)),
        "P0563" to Entry("Voltaje del sistema alto", L, Severity.WARNING, c("voltage_regulator" to 0.6, "alternator" to 0.4)),
        "P0597" to Entry("Circuito calefactor del termostato", C, Severity.WATCH, c("thermostat" to 0.7, "wiring_repair" to 0.3)),
        "P0601" to Entry("Error de memoria del computador", L, Severity.WARNING, c("ecu_repair" to 1.0)),
        "P0606" to Entry("Falla del procesador del computador", L, Severity.WARNING, c("ecu_repair" to 0.8, "wiring_repair" to 0.2)),
        "P0700" to Entry("Falla en el sistema de control de la transmisión", E, Severity.WARNING, c("transmission_diag" to 1.0)),
        "P0715" to Entry("Sensor de velocidad de entrada de la transmisión", E, Severity.WARNING, c("speed_sensor" to 0.6, "transmission_diag" to 0.4)),
        "P0730" to Entry("Relación de marcha incorrecta", E, Severity.WARNING, c("transmission_service" to 0.5, "transmission_diag" to 0.5)),
        "P0741" to Entry("Embrague del convertidor de torque", E, Severity.WARNING, c("transmission_service" to 0.5, "transmission_diag" to 0.5)),
        "P2002" to Entry("Eficiencia del filtro de partículas (DPF)", M, Severity.WARNING, c("dpf_service" to 0.8, "general_diag" to 0.2)),
        "P2096" to Entry("Corrección post-catalizador: demasiado pobre", M, Severity.WATCH, c("exhaust_leak" to 0.5, "o2_downstream" to 0.3, "catalytic_converter" to 0.2)),
        "P2097" to Entry("Corrección post-catalizador: demasiado rica", M, Severity.WATCH, c("o2_downstream" to 0.4, "catalytic_converter" to 0.35, "injector_replace" to 0.25)),
        "P2187" to Entry("Mezcla pobre en ralentí banco 1", F, Severity.WARNING, c("vacuum_leak" to 0.6, "pcv_valve" to 0.25, "intake_gasket" to 0.15)),
        "P2188" to Entry("Mezcla rica en ralentí banco 1", F, Severity.WARNING, c("injector_replace" to 0.4, "evap_purge_valve" to 0.35, "fuel_pressure_regulator" to 0.25)),
        "P2463" to Entry("Acumulación de hollín en filtro de partículas", M, Severity.WARNING, c("dpf_service" to 0.9, "general_diag" to 0.1)),
        "U0100" to Entry("Pérdida de comunicación con el computador del motor", L, Severity.WARNING, c("wiring_repair" to 0.6, "ecu_repair" to 0.4)),
        "U0121" to Entry("Pérdida de comunicación con el módulo ABS", L, Severity.WARNING, c("wiring_repair" to 0.6, "electrical_diag" to 0.4)),
    )

    fun lookup(code: String): DtcInfo {
        table[code]?.let { return DtcInfo(code, it.desc, it.system, it.sev, it.causes, true) }
        // Fallas de encendido por cilindro P0301..P0312
        if (code.length == 5 && code.startsWith("P03") && (code.substring(3).toIntOrNull() ?: 0) in 1..12) {
            val cyl = code.substring(3).toInt()
            return DtcInfo(code, "Falla de encendido en cilindro $cyl", E, Severity.WARNING,
                c("ignition_coil" to 0.4, "spark_plugs" to 0.35, "injector_replace" to 0.15, "low_compression" to 0.1), true)
        }
        if (code.startsWith("P035")) return DtcInfo(code, "Circuito de bobina de encendido", E, Severity.WARNING, c("ignition_coil" to 0.7, "wiring_repair" to 0.3), true)
        if (code.startsWith("P020")) return DtcInfo(code, "Circuito de inyector", F, Severity.WARNING, c("injector_replace" to 0.5, "wiring_repair" to 0.5), true)
        if (code.startsWith("P038") || code.startsWith("P067") || code.startsWith("P068"))
            return DtcInfo(code, "Circuito de bujías de precalentamiento", E, Severity.WATCH, c("glow_plugs" to 0.7, "wiring_repair" to 0.3), true)
        if (code.startsWith("C")) return DtcInfo(code, "Falla en chasis (frenos ABS, suspensión o dirección)", L, Severity.WARNING, c("abs_sensor" to 0.5, "electrical_diag" to 0.5), false)
        if (code.startsWith("B")) return DtcInfo(code, "Falla en carrocería (airbag, confort, iluminación)", L, Severity.WATCH, c("electrical_diag" to 1.0), false)
        if (code.startsWith("U")) return DtcInfo(code, "Falla de comunicación entre módulos", L, Severity.WARNING, c("wiring_repair" to 0.6, "electrical_diag" to 0.4), false)
        if (code.getOrNull(1) == '1' || code.getOrNull(1) == '3')
            return DtcInfo(code, "Código específico del fabricante", E, Severity.WATCH, c("general_diag" to 1.0), false)
        val family = code.getOrNull(2)
        val (desc, sys) = when (family) {
            '0', '1', '2' -> "Medición de aire y combustible" to F
            '3' -> "Sistema de encendido o fallas de encendido" to E
            '4' -> "Control auxiliar de emisiones" to M
            '5' -> "Velocidad, ralentí o entradas auxiliares" to F
            '6' -> "Computador o salidas auxiliares" to L
            '7', '8', '9' -> "Transmisión" to E
            else -> "Falla genérica" to E
        }
        return DtcInfo(code, "$desc (código genérico)", sys, Severity.WATCH, c("general_diag" to 1.0), false)
    }
}
