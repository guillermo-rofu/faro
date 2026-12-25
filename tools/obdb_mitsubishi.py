#!/usr/bin/env python3
"""
Genera app/src/main/resources/obdb/mitsubishi.json desde el repositorio OBDb/Mitsubishi
(https://github.com/OBDb/Mitsubishi, datos con licencia CC BY-SA 4.0).

Uso:  python3 tools/obdb_mitsubishi.py <ruta a la copia de OBDb/Mitsubishi>

Toma solo una selección curada de datos de lectura (servicios 21 y 22, direcciones de 11 bits),
les pone nombre en español y un grupo, y convierte unidades imperiales a métricas cuando corresponde.
El archivo resultante es una obra derivada de OBDb y se distribuye con la misma licencia (CC BY-SA 4.0).
"""
import json, sys, os

# id de OBDb -> (nombre en español, grupo, conversión)   conversión: None | "psi_bar"
PICK = {
    # Motor (7E0)
    "MITSUBISHI_MPI_ECT": ("Temperatura del motor", "Motor", None),
    "MITSUBISHI_MPI_IAT": ("Temperatura del aire de admisión", "Motor", None),
    "MITSUBISHI_MPI_TGT_IDLE_RPM": ("Ralentí objetivo", "Motor", None),
    "MITSUBISHI_MPI_BATTERY_V": ("Voltaje medido por el motor", "Motor", None),
    "MITSUBISHI_MPI_CALCULATED_LOAD": ("Carga del motor", "Motor", None),
    "MITSUBISHI_MPI_COOLING_FAN_DUTY": ("Ventilador del radiador", "Motor", None),
    "MITSUBISHI_MPI_SHORT_TERM_FUEL_CORRECTION": ("Corrección de mezcla (corto plazo)", "Motor", None),
    "MITSUBISHI_MPI_LONG_TERM_FUEL_CORRECTION": ("Corrección de mezcla (largo plazo)", "Motor", None),
    "MITSUBISHI_BP": ("Presión del turbo", "Motor", "psi_bar"),
    "MITSUBISHI_BP_7E0_C4": ("Presión del turbo (lectura 2)", "Motor", "psi_bar"),
    "MITSUBISHI_EGR_VALVE_DUTY": ("Apertura de la válvula EGR", "Motor", None),
    # Combustible / inyección
    "MITSUBISHI_FUEL_RAIL_PRES": ("Presión del riel de combustible", "Combustible", "psi_bar"),
    "MITSUBISHI_FUEL_RAIL_PRES_7E0_C2": ("Presión del riel (lectura 2)", "Combustible", "psi_bar"),
    "MITSUBISHI_FUEL_RAIL_VALVE_DUTY": ("Válvula reguladora del riel", "Combustible", None),
    "MITSUBISHI_FUEL_T": ("Temperatura del combustible", "Combustible", None),
    "MITSUBISHI_O_E_P_C_O_O_P_1": ("Corrección del inyector 1", "Combustible", None),
    "MITSUBISHI_O_E_P_C_O_O_P_2": ("Corrección del inyector 2", "Combustible", None),
    "MITSUBISHI_O_E_P_C_O_O_P_3": ("Corrección del inyector 3", "Combustible", None),
    # Escape / filtro de partículas
    "MITSUBISHI_CAT_T": ("Temperatura del catalizador", "Escape", None),
    "MITSUBISHI_DPF_T": ("Temperatura del filtro de partículas", "Escape", None),
    "MITSUBISHI_DPF_DIFF_P_7E0": ("Presión diferencial del filtro de partículas", "Escape", None),
    "MITSUBISHI_DPF_CHARGE": ("Carga del filtro de partículas", "Escape", None),
    "MITSUBISHI_DPF_SOOT_SUM": ("Hollín acumulado (g/l)", "Escape", None),
    "MITSUBISHI_EXH_GAS_T_AFTER_DPF": ("Escape después del filtro", "Escape", None),
    # Caja (7E1)
    "MITSUBISHI_ATF_T": ("Temperatura del aceite de la caja", "Caja", None),
    "MITSUBISHI_AT_ATF_T": ("Temperatura del aceite de la caja (lectura 2)", "Caja", None),
    "MITSUBISHI_T_M_T": ("Temperatura de la caja", "Caja", None),
    "MITSUBISHI_INPUT_VSS": ("Giro de entrada de la caja", "Caja", None),
    "MITSUBISHI_OUTPUT_VSS": ("Giro de salida de la caja", "Caja", None),
    "MITSUBISHI_SLIP_AT_VSS_7E1_02": ("Deslizamiento en la caja", "Caja", None),
    "MITSUBISHI_AT_CUR_GEAR": ("Marcha actual", "Caja", None),
    "MITSUBISHI_CURRENT_GEAR_AT_RATIO": ("Relación de la marcha", "Caja", None),
    "MITSUBISHI_CVT_OIL_DEGRADATION": ("Desgaste del aceite CVT", "Caja", None),
    # Tablero (6A0) y carrocería (743)
    "MITSUBISHI_ODO": ("Kilometraje del tablero", "Kilometraje", None),
    "MITSUBISHI_FLI": ("Combustible según el tablero", "Tablero", None),
    "MITSUBISHI_MILEAGE_BEFORE_SERVICING": ("Km para la próxima mantención", "Tablero", None),
    "MITSUBISHI_PERIOD_BEFORE_SERVICING_MONTHS": ("Meses para la próxima mantención", "Tablero", None),
    # ABS (784) y control de tracción (7B6)
    "MITSUBISHI_ODO_784": ("Kilometraje según el ABS", "Kilometraje", None),
    "MITSUBISHI_CROSS_AWC_ODO": ("Kilometraje según el control de tracción", "Kilometraje", None),
    "MITSUBISHI_ABS_FL_VSS": ("Rueda delantera izquierda", "Ruedas", None),
    "MITSUBISHI_ABS_FR_VSS": ("Rueda delantera derecha", "Ruedas", None),
    "MITSUBISHI_ABS_RL_VSS": ("Rueda trasera izquierda", "Ruedas", None),
    "MITSUBISHI_ABS_RR_VSS": ("Rueda trasera derecha", "Ruedas", None),
    "MITSUBISHI_CROSS_AWC_STEERING_ANGLE": ("Ángulo del volante", "Ruedas", None),
    "MITSUBISHI_CROSS_AWC_AAT": ("Temperatura exterior", "Tablero", None),
    # Presión de neumáticos (773): se deja en psi, como se usa en Chile para inflar
    "MITSUBISHI_CROSS_TPMS_TP_1": ("Presión del neumático 1", "Neumáticos", None),
    "MITSUBISHI_CROSS_TPMS_TP_2": ("Presión del neumático 2", "Neumáticos", None),
    "MITSUBISHI_CROSS_TPMS_TP_3": ("Presión del neumático 3", "Neumáticos", None),
    "MITSUBISHI_CROSS_TPMS_TP_4": ("Presión del neumático 4", "Neumáticos", None),
}

UNITS = {
    "celsius": "°C", "kilometers": "km", "kilometersPerHour": "km/h", "rpm": "rpm", "percent": "%",
    "volts": "V", "kilopascal": "kPa", "psi": "psi", "degrees": "°", "milliseconds": "ms",
    "minutes": "min", "newtonMeters": "Nm", "scalar": "", "unknown": "", "offon": "",
}


def main(src):
    d = json.load(open(os.path.join(src, "signalsets", "v3", "default.json")))
    out = []
    seen = set()
    for c in d["commands"]:
        hdr = c["hdr"]
        if len(hdr) != 3:          # solo direcciones de 11 bits (las de 29 bits necesitan otra configuración)
            continue
        (svc, pid), = c["cmd"].items()
        sigs = []
        for s in c["signals"]:
            if s["id"] not in PICK or s["id"] in seen:
                continue
            seen.add(s["id"])
            es, group, conv = PICK[s["id"]]
            f = s["fmt"]
            unit = UNITS.get(f["unit"], "")
            if conv == "psi_bar":
                unit = "bar"
            sigs.append({
                "id": s["id"], "name": es, "group": group, "unit": unit, "conv": conv,
                "bix": f.get("bix", 0), "len": f["len"], "mul": f.get("mul", 1), "div": f.get("div", 1),
                "add": f.get("add", 0), "min": f.get("min", 0), "max": f["max"],
                "sign": f.get("sign", False), "blsb": f.get("blsb", False), "nullmin": f.get("nullmin"),
            })
        if sigs:
            out.append({"hdr": hdr, "rax": c.get("rax"), "svc": svc, "pid": pid, "freq": c.get("freq", 1), "signals": sigs})
    missing = set(PICK) - seen
    if missing:
        print("no encontrados:", sorted(missing), file=sys.stderr)
    doc = {
        "source": "OBDb/Mitsubishi · https://github.com/OBDb/Mitsubishi",
        "license": "CC BY-SA 4.0 · https://creativecommons.org/licenses/by-sa/4.0/",
        "notice": "Selección y traducción al español de los datos de OBDb para Faro. Obra derivada bajo la misma licencia (CC BY-SA 4.0).",
        "commands": out,
    }
    dst = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "resources", "obdb", "mitsubishi.json")
    with open(dst, "w") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=1)
    print(f"{len(out)} comandos, {len(seen)} datos -> {os.path.relpath(dst)}")


if __name__ == "__main__":
    main(sys.argv[1])
