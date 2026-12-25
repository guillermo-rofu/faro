#!/usr/bin/env python3
"""
Genera los catálogos de datos de fábrica de Faro (app/src/main/resources/obdb/<marca>.json) desde OBDb
(https://github.com/OBDb, datos con licencia CC BY-SA 4.0).

Uso:  python3 tools/obdb_brands.py <carpeta con las copias de OBDb/Mitsubishi y OBDb/Suzuki>

Toma solo una selección curada de datos de LECTURA (servicios 21 y 22, direcciones de 11 bits), les pone
nombre en español, un grupo y un "rol" (qué significa para las reglas de Faro) y convierte unidades cuando
corresponde. Los archivos resultantes son obras derivadas de OBDb y se distribuyen con la misma licencia.
"""
import json, sys, os

# id de OBDb -> (nombre en español, grupo, rol o None, conversión o None)
# roles: odo:<origen> · atf · cvt_oil · atf_wear · wheel:FL|FR|RL|RR · steer · tire · dpf_charge · misfire:<n>
#        dtc_clear_km · bat_disc_km · service_km · oil_since_km
MITSUBISHI = {
    "MITSUBISHI_MPI_ECT": ("Temperatura del motor", "Motor", None, None),
    "MITSUBISHI_MPI_IAT": ("Temperatura del aire de admisión", "Motor", None, None),
    "MITSUBISHI_MPI_TGT_IDLE_RPM": ("Ralentí objetivo", "Motor", None, None),
    "MITSUBISHI_MPI_BATTERY_V": ("Voltaje medido por el motor", "Motor", None, None),
    "MITSUBISHI_MPI_CALCULATED_LOAD": ("Carga del motor", "Motor", None, None),
    "MITSUBISHI_MPI_COOLING_FAN_DUTY": ("Ventilador del radiador", "Motor", None, None),
    "MITSUBISHI_MPI_SHORT_TERM_FUEL_CORRECTION": ("Corrección de mezcla (corto plazo)", "Motor", None, None),
    "MITSUBISHI_MPI_LONG_TERM_FUEL_CORRECTION": ("Corrección de mezcla (largo plazo)", "Motor", None, None),
    "MITSUBISHI_BP": ("Presión del turbo", "Motor", None, "psi_bar"),
    "MITSUBISHI_BP_7E0_C4": ("Presión del turbo (lectura 2)", "Motor", None, "psi_bar"),
    "MITSUBISHI_EGR_VALVE_DUTY": ("Apertura de la válvula EGR", "Motor", None, None),
    "MITSUBISHI_FUEL_RAIL_PRES": ("Presión del riel de combustible", "Combustible", None, "psi_bar"),
    "MITSUBISHI_FUEL_RAIL_PRES_7E0_C2": ("Presión del riel (lectura 2)", "Combustible", None, "psi_bar"),
    "MITSUBISHI_FUEL_RAIL_VALVE_DUTY": ("Válvula reguladora del riel", "Combustible", None, None),
    "MITSUBISHI_FUEL_T": ("Temperatura del combustible", "Combustible", None, None),
    "MITSUBISHI_O_E_P_C_O_O_P_1": ("Corrección del inyector 1", "Combustible", None, None),
    "MITSUBISHI_O_E_P_C_O_O_P_2": ("Corrección del inyector 2", "Combustible", None, None),
    "MITSUBISHI_O_E_P_C_O_O_P_3": ("Corrección del inyector 3", "Combustible", None, None),
    "MITSUBISHI_CAT_T": ("Temperatura del catalizador", "Escape", None, None),
    "MITSUBISHI_DPF_T": ("Temperatura del filtro de partículas", "Escape", None, None),
    "MITSUBISHI_DPF_DIFF_P_7E0": ("Presión diferencial del filtro de partículas", "Escape", None, None),
    "MITSUBISHI_DPF_CHARGE": ("Carga del filtro de partículas", "Escape", "dpf_charge", None),
    "MITSUBISHI_DPF_SOOT_SUM": ("Hollín acumulado (g/l)", "Escape", None, None),
    "MITSUBISHI_EXH_GAS_T_AFTER_DPF": ("Escape después del filtro", "Escape", None, None),
    "MITSUBISHI_ATF_T": ("Temperatura del aceite de la caja", "Caja", "atf", None),
    "MITSUBISHI_AT_ATF_T": ("Temperatura del aceite de la caja (lectura 2)", "Caja", "atf", None),
    "MITSUBISHI_T_M_T": ("Temperatura de la caja", "Caja", "atf", None),
    "MITSUBISHI_INPUT_VSS": ("Giro de entrada de la caja", "Caja", None, None),
    "MITSUBISHI_OUTPUT_VSS": ("Giro de salida de la caja", "Caja", None, None),
    "MITSUBISHI_SLIP_AT_VSS_7E1_02": ("Deslizamiento en la caja", "Caja", None, None),
    "MITSUBISHI_AT_CUR_GEAR": ("Marcha actual", "Caja", None, None),
    "MITSUBISHI_CURRENT_GEAR_AT_RATIO": ("Relación de la marcha", "Caja", None, None),
    "MITSUBISHI_CVT_OIL_DEGRADATION": ("Desgaste del aceite CVT", "Caja", "cvt_oil", None),
    "MITSUBISHI_ODO": ("Kilometraje del tablero", "Kilometraje", "odo:el tablero", None),
    "MITSUBISHI_FLI": ("Combustible según el tablero", "Tablero", None, None),
    "MITSUBISHI_MILEAGE_BEFORE_SERVICING": ("Km para la próxima mantención", "Mantención", "service_km", None),
    "MITSUBISHI_PERIOD_BEFORE_SERVICING_MONTHS": ("Meses para la próxima mantención", "Mantención", None, None),
    "MITSUBISHI_ODO_784": ("Kilometraje según el ABS", "Kilometraje", "odo:el ABS", None),
    "MITSUBISHI_CROSS_AWC_ODO": ("Kilometraje según el control de tracción", "Kilometraje", "odo:el control de tracción", None),
    "MITSUBISHI_ABS_FL_VSS": ("Rueda delantera izquierda", "Ruedas", "wheel:FL", None),
    "MITSUBISHI_ABS_FR_VSS": ("Rueda delantera derecha", "Ruedas", "wheel:FR", None),
    "MITSUBISHI_ABS_RL_VSS": ("Rueda trasera izquierda", "Ruedas", "wheel:RL", None),
    "MITSUBISHI_ABS_RR_VSS": ("Rueda trasera derecha", "Ruedas", "wheel:RR", None),
    "MITSUBISHI_CROSS_AWC_STEERING_ANGLE": ("Ángulo del volante", "Ruedas", "steer", None),
    "MITSUBISHI_CROSS_AWC_AAT": ("Temperatura exterior", "Tablero", None, None),
    "MITSUBISHI_CROSS_TPMS_TP_1": ("Presión del neumático 1", "Neumáticos", "tire", None),
    "MITSUBISHI_CROSS_TPMS_TP_2": ("Presión del neumático 2", "Neumáticos", "tire", None),
    "MITSUBISHI_CROSS_TPMS_TP_3": ("Presión del neumático 3", "Neumáticos", "tire", None),
    "MITSUBISHI_CROSS_TPMS_TP_4": ("Presión del neumático 4", "Neumáticos", "tire", None),
}

SUZUKI = {
    # Kilometraje desde varios computadores (para detectar tableros adulterados)
    "SUZUKI_IA_ODO_720": ("Kilometraje del tablero", "Kilometraje", "odo:el tablero", None),
    "SUZUKI_IA_ODO_BCM": ("Kilometraje según el control de estabilidad", "Kilometraje", "odo:el control de estabilidad", None),
    "SUZUKI_IA_ODO": ("Kilometraje según el computador del motor", "Kilometraje", "odo:el computador del motor (Suzuki)", None),
    "SUZUKI_ODO": ("Kilometraje según el computador del motor (lectura 2)", "Kilometraje", "odo:el computador del motor (Suzuki)", None),
    # Precompra: ¿se borraron fallas o se desconectó la batería hace poco?
    "SUZUKI_IA_DIST_DTC_CLR": ("Km desde el último borrado de códigos", "Historial", "dtc_clear_km", None),
    "SUZUKI_DIST_SINCE_BAT_DISC": ("Km desde que se desconectó la batería", "Historial", "bat_disc_km", None),
    # Mantención
    "SUZUKI_ESTIMATED_DIST_OIL_CHANGE": ("Km para el próximo cambio de aceite", "Mantención", "service_km", None),
    "SUZUKI_ESTIMATED_DIST_OIL": ("Km para el próximo cambio de aceite (lectura 2)", "Mantención", "service_km", None),
    "SUZUKI_OIL_CHANGE_ODO": ("Km desde el último cambio de aceite", "Mantención", "oil_since_km", None),
    # Caja
    "SUZUKI_ATF_TEMP_700": ("Temperatura del aceite de la caja", "Caja", "atf", None),
    "SUZUKI_ATF_T_PAN": ("Temperatura del aceite de la caja (cárter)", "Caja", "atf", None),
    "SUZUKI_TCM_ATF_T": ("Temperatura del aceite de la caja (lectura 2)", "Caja", "atf", None),
    "SUZUKI_ATF_T_V_14_7E1": ("Temperatura del aceite de la caja (variante A)", "Caja", "atf", None),
    "SUZUKI_ATF_T_V_21_7E1": ("Temperatura del aceite de la caja (variante B)", "Caja", "atf", None),
    "SUZUKI_ATF_THERMAL_DEGRAD_EST": ("Desgaste térmico estimado del aceite de la caja", "Caja", "atf_wear", None),
    # Ruedas y dirección
    "SUZUKI_FL_VSS": ("Rueda delantera izquierda", "Ruedas", "wheel:FL", None),
    "SUZUKI_FR_VSS": ("Rueda delantera derecha", "Ruedas", "wheel:FR", None),
    "SUZUKI_RL_VSS": ("Rueda trasera izquierda", "Ruedas", "wheel:RL", None),
    "SUZUKI_RR_VSS": ("Rueda trasera derecha", "Ruedas", "wheel:RR", None),
    "SUZUKI_IA_FL_VSS": ("Rueda delantera izquierda (lectura 2)", "Ruedas", "wheel:FL", None),
    "SUZUKI_IA_FR_VSS": ("Rueda delantera derecha (lectura 2)", "Ruedas", "wheel:FR", None),
    "SUZUKI_IA_RL_VSS": ("Rueda trasera izquierda (lectura 2)", "Ruedas", "wheel:RL", None),
    "SUZUKI_IA_RR_VSS": ("Rueda trasera derecha (lectura 2)", "Ruedas", "wheel:RR", None),
    "SUZUKI_STEER_ANGLE": ("Ángulo del volante", "Ruedas", "steer", None),
    "SUZUKI_STEER_ANGLE_7B0": ("Ángulo del volante (lectura 2)", "Ruedas", "steer", None),
    "SUZUKI_STEERING_ANGLE_V2": ("Ángulo del volante (lectura 3)", "Ruedas", "steer", None),
    # Neumáticos (en psi, como se infla en Chile)
    "SUZUKI_TP_FL": ("Presión del neumático delantero izquierdo", "Neumáticos", "tire", "bar_psi"),
    "SUZUKI_TP_FR": ("Presión del neumático delantero derecho", "Neumáticos", "tire", "bar_psi"),
    "SUZUKI_TP_RL": ("Presión del neumático trasero izquierdo", "Neumáticos", "tire", "bar_psi"),
    "SUZUKI_TP_RR": ("Presión del neumático trasero derecho", "Neumáticos", "tire", "bar_psi"),
    "SUZUKI_TP_FL_2": ("Presión del neumático delantero izquierdo (lectura 2)", "Neumáticos", "tire", None),
    "SUZUKI_TP_FR_2": ("Presión del neumático delantero derecho (lectura 2)", "Neumáticos", "tire", None),
    "SUZUKI_TP_RL_2": ("Presión del neumático trasero izquierdo (lectura 2)", "Neumáticos", "tire", None),
    "SUZUKI_TP_RR_2": ("Presión del neumático trasero derecho (lectura 2)", "Neumáticos", "tire", None),
    "SUZUKI_IA_TP_1": ("Presión del neumático 1", "Neumáticos", "tire", "bar_psi"),
    "SUZUKI_IA_TP_2": ("Presión del neumático 2", "Neumáticos", "tire", "bar_psi"),
    "SUZUKI_IA_TP_3": ("Presión del neumático 3", "Neumáticos", "tire", "bar_psi"),
    "SUZUKI_IA_TP_4": ("Presión del neumático 4", "Neumáticos", "tire", "bar_psi"),
    # Motor
    "SUZUKI_MISFIRE_CYL1": ("Fallas de encendido, cilindro 1", "Motor", "misfire:1", None),
    "SUZUKI_MISFIRE_CYL2": ("Fallas de encendido, cilindro 2", "Motor", "misfire:2", None),
    "SUZUKI_MISFIRE_CYL3": ("Fallas de encendido, cilindro 3", "Motor", "misfire:3", None),
    "SUZUKI_MISFIRE_CYL4": ("Fallas de encendido, cilindro 4", "Motor", "misfire:4", None),
    "SUZUKI_CYL1_MISFIRE_CNT": ("Fallas de encendido, cilindro 1 (lectura 2)", "Motor", "misfire:1", None),
    "SUZUKI_CYL2_MISFIRE_CNT": ("Fallas de encendido, cilindro 2 (lectura 2)", "Motor", "misfire:2", None),
    "SUZUKI_CYL3_MISFIRE_CNT": ("Fallas de encendido, cilindro 3 (lectura 2)", "Motor", "misfire:3", None),
    "SUZUKI_CYL4_MISFIRE_CNT": ("Fallas de encendido, cilindro 4 (lectura 2)", "Motor", "misfire:4", None),
    "SUZUKI_AFRL_IDLE_1": ("Aprendizaje de mezcla en ralentí", "Motor", None, None),
    "SUZUKI_LONG_FT_B1": ("Corrección de mezcla (largo plazo)", "Motor", None, None),
    "SUZUKI_KNOCK_CORRECT_LEARN": ("Corrección aprendida por cascabeleo", "Motor", None, None),
    "SUZUKI_ALTERNATOR_DUTY": ("Trabajo del alternador", "Motor", None, None),
    "SUZUKI_INTERCOOLER_ECT": ("Temperatura del intercooler", "Motor", None, None),
    # Tablero
    "SUZUKI_IA_FUEL_LEVEL": ("Combustible según el tablero", "Tablero", None, None),
}

BRANDS = {"mitsubishi": ("Mitsubishi", MITSUBISHI), "suzuki": ("Suzuki", SUZUKI)}

# ---------------------------------------------------------------------------------------------------------------
# Marcas con selección AUTOMÁTICA: el generador reconoce por nombre y unidad solo los datos que sirven a las reglas
# de Faro (kilometraje, ruedas, caja, neumáticos, borrado de códigos…) y les pone nombre en español.
# clave -> (nombre visible, repos de OBDb que se juntan, marcas, prefijos de VIN, regla de respuesta por defecto)
AUTO = {
    "toyota": ("Toyota", ["Toyota", "Lexus"], ["TOYOTA", "LEXUS"], ["JT", "MR0", "MR1", "MR2", "8AJ", "9BR", "AHT", "SB1", "VNK", "2T", "4T", "5T", "NMT"], "plus8"),
    "hyundai": ("Hyundai / Kia", ["Hyundai", "Kia", "Genesis"], ["HYUNDAI", "KIA", "GENESIS"], ["KMH", "KM8", "KMF", "KNA", "KNC", "KND", "KNE", "KNM", "MAL", "MZB", "TMA", "NLH", "5NP", "5NM", "5XY", "U5Y", "9BH"], "plus8"),
    "chevrolet": ("Chevrolet", ["Chevrolet", "GMC"], ["CHEVROLET", "GMC", "CHEVY"], ["1G", "2G", "3G", "KL1", "KL7", "KLA", "9BG", "8AG", "LSG", "MA6"], "plus8"),
    "nissan": ("Nissan", ["Nissan", "Infiniti"], ["NISSAN", "INFINITI"], ["JN", "3N", "1N", "5N", "MNT", "VSK", "94D", "SJN", "8AN"], "plus8"),
    "vag": ("Grupo Volkswagen", ["Volkswagen", "Audi", "Skoda", "Seat", "Cupra"], ["VOLKSWAGEN", "VW", "AUDI", "SKODA", "ŠKODA", "SEAT", "CUPRA"], ["WVW", "WV1", "WV2", "WVG", "WAU", "WA1", "WUA", "TRU", "VSS", "VSE", "TMB", "TMP", "3VW", "1VW", "9BW", "8AW", "AAV"], "vag"),
    "stellantis": ("Stellantis", ["Peugeot", "Citroen", "Fiat", "Jeep", "Chrysler", "Dodge", "Ram"], ["PEUGEOT", "CITROEN", "CITROËN", "DS ", "FIAT", "JEEP", "CHRYSLER", "DODGE", "RAM", "OPEL"], ["VF3", "VR3", "8AD", "936", "VF7", "VR7", "8BC", "935", "ZFA", "ZAC", "9BD", "988", "1C4", "1C6", "3C4", "3C6", "1J4", "2C3", "W0L", "VXK"], "plus8"),
    "renault": ("Renault", ["Renault", "Dacia"], ["RENAULT", "DACIA"], ["VF1", "VF6", "93Y", "8A1", "9FB", "UU1", "VGA"], "plus8"),
    "ford": ("Ford", ["Ford"], ["FORD"], ["1F", "2F", "3F", "WF0", "8AF", "9BF", "MNB", "MAJ", "6FP"], "plus8"),
    "mazda": ("Mazda", ["Mazda"], ["MAZDA"], ["JM1", "JM3", "JM7", "JMZ", "MM0", "MM6", "MM7", "MM8", "3MZ"], "plus8"),
    "mg": ("MG", ["MG"], ["MG", "MG MOTOR"], ["LSJ", "SDP"], "plus8"),
    "haval": ("Haval / Great Wall", ["Haval"], ["HAVAL", "GREAT WALL", "GWM"], ["LGW", "LZG"], "plus8"),
    "changan": ("Changan", ["Changan"], ["CHANGAN"], ["LS5", "LS4", "LDC"], "plus8"),
    "byd": ("BYD", ["BYD"], ["BYD"], ["LGX", "LC0"], "plus8"),
    "subaru": ("Subaru", ["Subaru"], ["SUBARU"], ["JF1", "JF2", "4S3", "4S4"], "plus8"),
    "volvo": ("Volvo", ["Volvo"], ["VOLVO"], ["YV1", "YV4", "LYV", "7JR"], "plus8"),
}

import re

ECU_ORIGIN = {
    "engine": "el computador del motor", "transmission": "la caja", "cluster": "el tablero", "abs": "el ABS",
    "bodyControl": "el módulo de carrocería", "gateway": "el gateway", "steering": "la dirección", "airbag": "el airbag",
    "tpms": "el sensor de neumáticos", "hvac": "el climatizador", "allWheelDrive": "la tracción 4x4",
}
POS = {"front left": "FL", "front right": "FR", "rear left": "RL", "rear right": "RR", "fl": "FL", "fr": "FR", "rl": "RL", "rr": "RR"}
POS_ES = {"FL": "delantera izquierda", "FR": "delantera derecha", "RL": "trasera izquierda", "RR": "trasera derecha"}
TIRE_ES = {"FL": "delantero izquierdo", "FR": "delantero derecho", "RL": "trasero izquierdo", "RR": "trasero derecho"}
BAD = re.compile(r"voltage|raw|sensor id|\bid\b|warning|threshold|target|placard|status|velocity|rate|acceleration|average|margin|"
                 r"event|at last|since last regen|regeneration|calibration|counter reset|\?|limit|setpoint|request|deviation", re.I)


def classify(name, unit, hdr, ecu_types):
    """Devuelve (rol, grupo, nombre en español, conversión) o None si el dato no sirve a Faro."""
    n = name.strip()
    low = n.lower()
    # Kilometraje
    if unit == "kilometers" and re.fullmatch(r"(vehicle |total )?odometer( \(alternative\))?(, (instrument cluster|meter group \d|stability control module|ecu \w+))?", low):
        origin = "el tablero" if ("cluster" in low or "meter group" in low) else ("el control de estabilidad" if "stability" in low else None)
        typ = ecu_types.get(hdr) or {"7E0": "engine", "7E1": "transmission", "720": "cluster", "760": "abs"}.get(hdr, "")
        origin = origin or ECU_ORIGIN.get(typ, "el módulo " + hdr)
        return f"odo:{origin}", "Kilometraje", f"Kilometraje según {origin}", None
    if BAD.search(low):
        return None
    if unit == "kilometers" and re.search(r"distance (traveled |travelled )?since (the )?(dtcs?|codes?|diagnostic trouble codes|fault codes?) (were )?(cleared|clear)", low):
        return "dtc_clear_km", "Historial", "Km desde el último borrado de códigos", None
    if unit == "kilometers" and re.search(r"battery.*disconnect", low):
        return "bat_disc_km", "Historial", "Km desde que se desconectó la batería", None
    if unit == "kilometers" and re.search(r"(distance|km) (to|until) (the )?(next )?(oil change|service|inspection)|oil change interval remaining", low):
        return "service_km", "Mantención", "Km para la próxima mantención", None
    if unit == "percent" and re.fullmatch(r"(remaining |engine )?oil life( remaining)?", low):
        return "oil_life", "Mantención", "Vida útil restante del aceite", None
    # Ruedas
    m = re.fullmatch(r"(front left|front right|rear left|rear right|fl|fr|rl|rr) wheel speed(, high resolution)?", low)
    if m and unit == "kilometersPerHour":
        w = POS[m.group(1)]
        return f"wheel:{w}", "Ruedas", f"Rueda {POS_ES[w]}", None
    if unit == "degrees" and re.fullmatch(r"steering (wheel )?angle( value)?(, v\d)?", low):
        return "steer", "Ruedas", "Ángulo del volante", None
    # Neumáticos
    m = re.fullmatch(r"(front left|front right|rear left|rear right) (tire|tyre) pressure(, altitude compensated)?|(tire|tyre) pressure,? (front left|front right|rear left|rear right)", low)
    if m and unit in ("psi", "bars", "kilopascal"):
        w = POS[next(k for k in ("front left", "front right", "rear left", "rear right") if k in low)]
        conv = {"bars": "bar_psi", "kilopascal": "kpa_psi"}.get(unit)
        return "tire", "Neumáticos", f"Presión del neumático {TIRE_ES[w]}", conv
    # Caja
    if unit == "celsius" and re.search(r"^(transmission|gearbox|cvt|atf|automatic transmission|continuously variable transmission)( fluid| oil)? (fluid )?temp", low) \
            or (unit == "celsius" and re.fullmatch(r"(transmission|gearbox) (oil|fluid) temperature.*", low)):
        return "atf", "Caja", "Temperatura del aceite de la caja", None
    if re.search(r"atf deterioration date|cvt (fluid|oil) deterioration", low):
        return "cvt_oil", "Caja", "Desgaste del aceite de la caja CVT", None
    if re.search(r"thermal degradation estimate", low):
        return "atf_wear", "Caja", "Desgaste térmico estimado del aceite de la caja", None
    if re.fullmatch(r"(current|actual|selected) gear( position)?", low) and unit in ("scalar", "unknown"):
        return None if "selected" in low else ("gear", "Caja", "Marcha actual", None)
    # Motor
    m = re.fullmatch(r"(?:misfires?(?: count)?(?:, current)?,? cylinder #?(\d+)|cylinder #?(\d+) misfire (?:count|counter))", low)
    if m and unit in ("scalar", "unknown", "count"):
        c = m.group(1) or m.group(2)
        return f"misfire:{c}", "Motor", f"Fallas de encendido, cilindro {c}", None
    if unit == "celsius" and re.fullmatch(r"engine oil temperature(, estimated)?", low):
        return "oil_temp", "Motor", "Temperatura del aceite del motor", None
    if re.fullmatch(r"engine oil pressure( \d)?", low) and unit in ("kilopascal", "bars", "psi"):
        conv = {"psi": "psi_bar", "kilopascal": "kpa_bar"}.get(unit)
        return "oil_press", "Motor", "Presión del aceite del motor", conv
    if unit == "percent" and re.search(r"(diesel )?particulate filter soot (level|load)( percentage)?$|dpf soot (level|load)", low):
        return "dpf_charge", "Escape", "Carga del filtro de partículas", None
    # Batería de alto voltaje (híbridos y eléctricos)
    if unit == "percent" and re.fullmatch(r"(hv |high voltage )?(battery )?state of health", low) and "sensor" not in low:
        return "soh", "Batería", "Salud de la batería de alto voltaje" if ("hv" in low or "high voltage" in low) else "Salud de la batería", None
    return None


# Cuántas lecturas alternativas de un mismo rol se guardan como máximo (las demás solo alargarían la exploración)
ROLE_CAP = {"odo": 8, "tire": 12, "atf": 4, "steer": 2, "oil_temp": 2, "oil_press": 2, "gear": 2, "soh": 2}


def build_auto(root, key, name, repos, rule):
    seen, out, counts, labels = set(), [], {}, {}
    for repo in repos:
        path = os.path.join(root, repo, "signalsets", "v3", "default.json")
        if not os.path.exists(path):
            continue
        d = json.load(open(path))
        ecu_types = {e["hdr"]: e.get("type", "") for e in d.get("ecu", [])}
        for c in d["commands"]:
            hdr = c["hdr"]
            # solo lectura y en el modo normal: sin sesiones especiales, sin direccionamiento extendido, solo CAN de 11 bits
            if len(hdr) != 3 or hdr == "7DF" or any(k in c for k in ("eax", "din", "tst", "proto", "init", "baud")):
                continue
            (svc, pid), = c["cmd"].items()
            if svc not in ("21", "22"):
                continue
            rax = c.get("rax")
            if rax is not None and len(rax) != 3:
                continue
            if rax is None and rule == "vag":
                h = int(hdr, 16)
                rax = "%03X" % (h + 8 if 0x7E0 <= h <= 0x7E7 else h + 0x6A)
            sigs = []
            for s in c["signals"]:
                f = s["fmt"]
                if "map" in f:
                    continue
                cl = classify(s["name"], f.get("unit", ""), hdr, ecu_types)
                if not cl:
                    continue
                role, group, es, conv = cl
                # un kilometraje que vuelve a cero antes del millón (p.ej. 16 bits × 2 = 131.070 km) daría falsas alarmas
                if role.startswith("odo:") and f.get("max", 0) < 999_999:
                    continue
                base = role.split(":")[0] if not role.startswith("odo:") else "odo"
                cap = ROLE_CAP.get(base, 3)
                k = role if base != "odo" else "odo"
                if counts.get(k, 0) >= cap or (hdr, svc + pid, s["id"]) in seen:
                    continue
                seen.add((hdr, svc + pid, s["id"]))
                counts[k] = counts.get(k, 0) + 1
                n = labels.get(es, 0) + 1
                labels[es] = n
                label = es if n == 1 else f"{es} (lectura {n})"
                unit = {"psi_bar": "bar", "kpa_bar": "bar", "bar_psi": "psi", "kpa_psi": "psi"}.get(conv, UNITS.get(f.get("unit", ""), ""))
                sigs.append({
                    "id": s["id"], "name": label, "group": group, "role": role, "unit": unit, "conv": conv,
                    "bix": f.get("bix", 0), "len": f["len"], "mul": f.get("mul", 1), "div": f.get("div", 1),
                    "add": f.get("add", 0), "min": f.get("min", 0), "max": f.get("max", 0), "sign": f.get("sign", False),
                    "blsb": f.get("blsb", False), "nullmin": f.get("nullmin"), "nullmax": f.get("nullmax"),
                })
            if sigs:
                out.append({"hdr": hdr, "rax": rax, "svc": svc, "pid": pid, "freq": c.get("freq", 1), "signals": sigs})
    return out

UNITS = {
    "celsius": "°C", "kilometers": "km", "kilometersPerHour": "km/h", "rpm": "rpm", "percent": "%",
    "volts": "V", "kilopascal": "kPa", "psi": "psi", "bars": "bar", "degrees": "°", "milliseconds": "ms",
    "minutes": "min", "newtonMeters": "Nm", "liters": "L", "amps": "A", "scalar": "", "unknown": "", "offon": "",
}


def build(src, name, pick):
    d = json.load(open(os.path.join(src, "signalsets", "v3", "default.json")))
    out, seen = [], set()
    for c in d["commands"]:
        hdr = c["hdr"]
        if len(hdr) != 3:                      # solo direcciones de 11 bits
            continue
        (svc, pid), = c["cmd"].items()
        if svc not in ("21", "22"):
            continue
        sigs = []
        for s in c["signals"]:
            if s["id"] not in pick or s["id"] in seen or "map" in s["fmt"]:
                continue
            seen.add(s["id"])
            es, group, role, conv = pick[s["id"]]
            f = s["fmt"]
            unit = {"psi_bar": "bar", "bar_psi": "psi"}.get(conv, UNITS.get(f["unit"], ""))
            sigs.append({
                "id": s["id"], "name": es, "group": group, "role": role, "unit": unit, "conv": conv,
                "bix": f.get("bix", 0), "len": f["len"], "mul": f.get("mul", 1), "div": f.get("div", 1),
                "add": f.get("add", 0), "min": f.get("min", 0), "max": f["max"], "sign": f.get("sign", False),
                "blsb": f.get("blsb", False), "nullmin": f.get("nullmin"), "nullmax": f.get("nullmax"),
            })
        if sigs:
            out.append({"hdr": hdr, "rax": c.get("rax"), "svc": svc, "pid": pid, "freq": c.get("freq", 1), "signals": sigs})
    missing = set(pick) - seen
    if missing:
        print(name, "no encontrados:", sorted(missing), file=sys.stderr)
    return {
        "brand": name,
        "source": f"OBDb/{name} · https://github.com/OBDb/{name}",
        "license": "CC BY-SA 4.0 · https://creativecommons.org/licenses/by-sa/4.0/",
        "notice": "Selección y traducción al español de los datos de OBDb para Faro. Obra derivada bajo la misma licencia (CC BY-SA 4.0).",
        "commands": out,
    }


def main(root):
    dst_dir = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "resources", "obdb")
    index = []
    for key, (name, pick) in BRANDS.items():
        doc = build(os.path.join(root, name), name, pick)
        with open(os.path.join(dst_dir, f"{key}.json"), "w") as fh:
            json.dump(doc, fh, ensure_ascii=False, indent=1)
        print(f"{name}: {len(doc['commands'])} comandos, {sum(len(c['signals']) for c in doc['commands'])} datos")
    for key, (name, repos, makes, wmi, rule) in AUTO.items():
        cmds = build_auto(root, key, name, repos, rule)
        if not cmds:
            print(f"{name}: sin datos útiles, se omite")
            continue
        roles = sorted({s["role"].split(":")[0] for c in cmds for s in c["signals"]})
        doc = {
            "brand": name,
            "source": "OBDb · " + ", ".join(f"https://github.com/OBDb/{r}" for r in repos),
            "license": "CC BY-SA 4.0 · https://creativecommons.org/licenses/by-sa/4.0/",
            "notice": "Selección automática y traducción al español de los datos de OBDb para Faro. Obra derivada bajo la misma licencia (CC BY-SA 4.0).",
            "commands": cmds,
        }
        with open(os.path.join(dst_dir, f"{key}.json"), "w") as fh:
            json.dump(doc, fh, ensure_ascii=False, indent=1)
        index.append({"key": key, "name": name, "makes": makes, "wmi": wmi})
        print(f"{name}: {len(cmds)} comandos, {sum(len(c['signals']) for c in cmds)} datos · {', '.join(roles)}")
    with open(os.path.join(dst_dir, "index.json"), "w") as fh:
        json.dump({"brands": index}, fh, ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main(sys.argv[1])
