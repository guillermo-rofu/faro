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
    for key, (name, pick) in BRANDS.items():
        doc = build(os.path.join(root, name), name, pick)
        with open(os.path.join(dst_dir, f"{key}.json"), "w") as fh:
            json.dump(doc, fh, ensure_ascii=False, indent=1)
        print(f"{name}: {len(doc['commands'])} comandos, {sum(len(c['signals']) for c in doc['commands'])} datos")


if __name__ == "__main__":
    main(sys.argv[1])
