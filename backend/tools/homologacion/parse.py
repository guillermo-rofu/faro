import xlrd, re, json, collections, datetime

import sys
SRC = sys.argv[1] if len(sys.argv) > 1 else 'Nomina-Vehiculos-Livianos-y-Medianos-Homologados.xls'

def colmap(sh):
    hr = next(r for r in range(6) if 'Marca' in [str(sh.cell_value(r, c)) for c in range(sh.ncols)])
    top, cols, last = {}, {}, ""
    for c in range(sh.ncols):
        t = str(sh.cell_value(hr, c)).replace("\n", " ").strip()
        if t: last = t
        sub = " | ".join(str(sh.cell_value(r, c)).replace("\n", " ").strip() for r in range(hr + 1, hr + 3) if str(sh.cell_value(r, c)).strip())
        cols[c] = (last, sub)
    def find(top_prefix, sub_prefix=""):
        for c, (t, s) in cols.items():
            if t.lower().startswith(top_prefix.lower()) and s.lower().startswith(sub_prefix.lower()):
                return c
        return None
    m = {
        "marca": find("Marca"), "modelo": find("Modelo"), "transmision": find("Transmisión"),
        "energia": find("Actualización Denominaciones", "Energía"), "tecnologia": find("Actualización Denominaciones", "Tecnología"),
        "sigla_tecnologia": find("Actualización Denominaciones", "Sigla"), "combustible_hist": find("Clasificación histórica", "Combustible"),
        "propulsion": find("Clasificación histórica", "Propulsión"), "cilindrada": find("Cilindrada"),
        "carroceria": find("Tipo de Carroceria"), "codigo_informe": find("Código de Informe"), "certificado": find("N° Cert"),
        "fecha": find("Fecha de Homologación"), "norma": find("NORMA EMISIONES"), "co2": find("Emisiones de CO2"),
        "rend_ciudad": find("Rendimiento de  Combustible", "Ciudad"), "rend_carretera": find("Rendimiento de  Combustible", "Carretera"),
        "rend_mixto": find("Rendimiento de  Combustible", "Mixto"), "wltc_combinado": find("Rendimiento km/l Ciclo WLTC", "Combinado"),
        "rend_electrico": find("Vehículo Eléctrico Puro"), "potencia_kw": find("Potencia Máxima", "Motor Combustión"),
        "potencia_elec_kw": find("Potencia Máxima", "Motor Eléctrico (1)"), "categoria": find("Categoría vehículo"),
        "pbv_kg": find("P.B.V"), "entre_ejes_mm": find("Distancia entre ejes"), "ancho_mm": find("Ancho vehículo"), "importador": find("Importador"),
    }
    return hr, m

def val(sh, r, c):
    if c is None: return None
    v = sh.cell_value(r, c)
    if isinstance(v, str):
        v = re.sub(r"\s+", " ", v).strip()
        if v in ("", "-", "--", "s/i", "S/I", "N/A", "n/a"): return None
    return v

def load():
    b = xlrd.open_workbook(SRC, on_demand=True)
    rows = []
    for sh in b.sheets():
        hr, m = colmap(sh)
        prev = {}
        for r in range(hr + 2, sh.nrows):
            d = {k: val(sh, r, c) for k, c in m.items()}
            if not d["marca"] or not d["modelo"]: continue
            # las filas de variantes heredan certificado/fecha/emisiones de la fila madre
            for k in ("certificado", "fecha", "codigo_informe", "norma", "co2", "rend_ciudad", "rend_carretera", "rend_mixto", "potencia_kw", "importador"):
                if d[k] in (None, "") and prev.get("certificado") and (d["certificado"] in (None, prev["certificado"])):
                    d[k] = prev.get(k)
            if isinstance(d["fecha"], float) and d["fecha"] > 1000:
                d["fecha"] = (datetime.datetime(1899, 12, 30) + datetime.timedelta(days=d["fecha"])).date().isoformat()
            elif d["fecha"] is not None and not isinstance(d["fecha"], str):
                d["fecha"] = None
            d["hoja"] = sh.name
            rows.append(d)
            prev = d
    return rows

if __name__ == "__main__":
    rows = load()
    print("filas:", len(rows))
    for k in ("carroceria", "transmision", "energia", "tecnologia", "combustible_hist", "propulsion", "categoria"):
        print(k, collections.Counter(r[k] for r in rows).most_common(25))
    mk = collections.Counter(r["marca"] for r in rows)
    print("marcas:", len(mk)); print(sorted(mk.items()))
    print("sin fecha:", sum(1 for r in rows if not r["fecha"]))
    json.dump(rows, open("raw.json", "w"), ensure_ascii=False, default=str)
