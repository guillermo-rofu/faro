import json, re, csv, collections
rows = json.load(open("raw.json"))

MESES = {"ene": 1, "feb": 2, "mar": 3, "abr": 4, "may": 5, "jun": 6, "jul": 7, "ago": 8, "sept": 9, "sep": 9, "oct": 10, "nov": 11, "dic": 12}
def iso_date(v):
    if not v: return None
    v = str(v).strip()
    if re.fullmatch(r"\d{4}-\d{2}-\d{2}", v): return v
    m = re.fullmatch(r"(\d{1,2})/(\d{1,2})/(\d{4})", v)
    if m: return f"{m[3]}-{int(m[2]):02d}-{int(m[1]):02d}"
    m = re.fullmatch(r"(\d{1,2})-([a-z]+)\.?-(\d{2})", v.lower())
    if m and m[2] in MESES: return f"20{m[3]}-{MESES[m[2]]:02d}-{int(m[1]):02d}"
    return None
for r in rows:
    r["fecha"] = iso_date(r["fecha"])

MARCA = {"M. Benz": "Mercedes-Benz", "R. Samsung": "Renault Samsung", "Baw": "BAW", "Ram": "RAM", "LEAPMOTOR": "Leapmotor",
         "Exeed Born For More": "Exeed", "ZX": "ZX Auto", "Lynk Co": "Lynk & Co", "Citroen": "Citroën", "Uaz": "UAZ",
         "Faw": "FAW", "Jac": "JAC", "Gac": "GAC", "Gac Gonow": "GAC Gonow", "Baic": "BAIC", "Mitsubishi Fuso": "Mitsubishi Fuso",
         "Ssangyong": "SsangYong", "INEOS": "Ineos", "Kenbo": "Kenbo", "Dongfeng": "Dongfeng", "DFM": "Dongfeng", "DFLM": "Dongfeng", "DFLZ": "Dongfeng"}

# Todoterrenos de verdad (chasis, reductora): se ilustran como "4x4" aunque la homologación diga "Station Wagon"
OFFROAD = re.compile(r"\b(wrangler|jimny|land cruiser|montero(?! sport)|pajero(?! sport)|defender|grenadier|niva|samurai|gypsy|patrol|4runner|fj cruiser|bronco(?! sport)|thar|clase g|g ?\d{3}d?\b(?=.*(4x4|4matic)))", re.I)
WAGON = re.compile(r"\b(sw|touring|avant|estate|variant|sportwagon|sports? tourer|break|kombi|allroad|outback|cross country|v[4-9]0)\b", re.I)
BIGVAN = re.compile(r"\b(van|furg[oó]n|cargo|panel|bus)\b", re.I)

def faro_body(oficial, txt):
    o = (oficial or "").lower()
    if OFFROAD.search(txt) or o in ("jeep", "tipo jeep"): return "4x4"
    if o in ("sedán", "limusina"): return "Sedan"
    if o in ("coupé", "cabriolet", "convertible", "roadster", "descapotable"): return "Deportivo"
    if o == "hatchback": return "Hatchback"
    if o in ("camioneta", "chasis cabina", "tolva", "camión"): return "Furgon" if BIGVAN.search(txt) else "Pickup"
    if o in ("furgón", "van", "van glass", "minivan", "microvan", "minibus", "transporte de pasajeros", "bus"): return "Furgon"
    if o == "station wagon":
        sin_carroceria = re.sub(r"station\s*w(agon|\.)?|st\.?\s*wagon|\bs\.?\s?w\.\b", " ", txt, flags=re.I)   # la descripción oficial repite la carrocería
        return "StationWagon" if WAGON.search(sin_carroceria) else "SUV"
    return None

def fuel(energia, tecnologia):
    e = (energia or "").lower(); t = (tecnologia or "").lower()
    if "bev" in e or "batería" in t or e == "electricidad": return "ELECTRIC"
    if "phev" in e or "reev" in e or "recarga exterior" in t or "rango extendido" in t: return "PHEV"
    if "hev" in e or "híbrido" in t or "mhev" in e: return "HYBRID" if "mhev" not in e else ("DIESEL" if "diésel" in e else "GASOLINE")
    if "diésel" in e or "diesel" in e: return "DIESEL"
    if "gnc" in e or "glp" in e: return "GAS_DUAL"
    if "hidrógeno" in e: return "HYDROGEN"
    if "gasolina" in e: return "GASOLINE"
    return None

DISP = re.compile(r"\b\d[,.]\d{1,2}\s*(?:t\b|lts?\.?)?", re.I)
def model_base(txt):
    m = DISP.search(txt)
    base = txt[:m.start()] if m and m.start() > 0 else re.split(r"\b(DOHC|SOHC|Sed[aá]n|Hatchback|Station|Coup[eé]|\dP\.)", txt)[0]
    return re.sub(r"\s+", " ", base).strip(" -,") or txt

MULTI = ["land cruiser", "grand vitara", "santa fe", "grand cherokee", "range rover", "rav 4", "cr-v", "hr-v", "model 3", "model y",
         "model s", "model x", "grand i10", "grand i 10", "new beetle", "grand caravan", "town & country", "c-hr", "x-trail",
         "e-tron", "id.4", "id.3", "grand santa fe", "discovery sport", "range rover sport", "range rover evoque", "range rover velar",
         "montero sport", "pajero sport", "land cruiser prado", "grand cherokee l", "space wagon", "mazda 3", "mazda 2", "mazda 6",
         "mx-5", "cx-5", "cx-3", "cx-30", "cx-9", "cx-90", "cx-60", "bt-50", "d-max", "mu-x", "great wall", "wingle 5", "wingle 7"]
def family(base, marca=""):
    # quita la marca repetida y prefijos comerciales ("New", "All New", "Nuevo")
    base = re.sub(r"^(" + re.escape(marca) + r"\s+)", "", base, flags=re.I)
    base = re.sub(r"^(the\s+)?(all[\s-]+)?(new|nuevo|nueva)\s+", "", base, flags=re.I).strip() or base
    b = base.lower()
    for m in sorted(MULTI, key=len, reverse=True):
        if b.startswith(m): return base[:len(m)]
    first = base.split(" ")[0]
    # "C 180", "A 200": clase + número
    if re.fullmatch(r"[A-Z]{1,3}", first) and len(base.split(" ")) > 1 and re.fullmatch(r"\d{2,3}\w?", base.split(" ")[1]):
        return first + " " + base.split(" ")[1]
    return first

def num(v, lo=None, hi=None):
    try:
        f = float(str(v).replace(",", "."))
    except (TypeError, ValueError):
        return None
    if lo is not None and f < lo: return None
    if hi is not None and f > hi: return None
    return round(f, 3)

out, seen = [], set()
for r in rows:
    marca = MARCA.get(r["marca"], r["marca"]).strip()
    txt = r["modelo"]
    base = model_base(txt)
    tr = (r["transmision"] or "").upper()
    trans = "Manual" if tr == "M" else ("Automática" if tr else None)
    sub = "CVT" if "CVT" in tr or re.search(r"\bCVT\b", txt) else ("DCT" if "DCT" in tr or re.search(r"\b(DCT|DSG|PDK)\b", txt) else None)
    traccion = "4x4" if re.search(r"\b4x4\b|\b4WD\b|4MATIC|xDrive|quattro|\bAWD\b|ALL4|4Motion", txt, re.I) else ("4x2" if re.search(r"\b4x2\b|\b2WD\b|\bFWD\b|\bRWD\b", txt, re.I) else None)
    turbo = True if re.search(r"\bturbo\b|\bTSI\b|\bTFSI\b|\bTDI\b|\bCRDi\b|DI-D|\bdCi\b|HDi|EcoBoost|T-GDI|\bTGDI\b|\d[,.]\dT\b|\bTDCi\b|\bBiTurbo\b|\bTCe\b|\bTD\b", txt, re.I) else None
    if turbo is None and fuel(r["energia"], r["tecnologia"]) == "DIESEL" and (r["fecha"] or "") >= "2008": turbo = True
    puertas = (re.search(r"(\d)\s*P\b\.?", txt) or [None, None])[1]
    anio = int(r["fecha"][:4]) if r["fecha"] else None
    key = (marca, txt, tr, r["carroceria"], r["certificado"])
    if key in seen: continue
    seen.add(key)
    pkw = num(r["potencia_kw"], 5, 1500)
    out.append({
        "marca": marca, "modelo_familia": family(base, marca), "modelo_base": base, "version": txt,
        "carroceria_oficial": r["carroceria"], "carroceria_faro": faro_body(r["carroceria"], txt),
        "anio_homologacion": anio, "fecha_homologacion": r["fecha"],
        "combustible": fuel(r["energia"], r["tecnologia"]), "energia": r["energia"], "tecnologia": r["tecnologia"],
        "cilindrada_l": num(r["cilindrada"], 0.5, 9), "transmision": trans, "transmision_tipo": sub, "traccion": traccion,
        "turbo": turbo, "puertas": int(puertas) if puertas else None,
        "potencia_kw": pkw, "potencia_hp": round(pkw * 1.341) if pkw else None,
        "norma_emisiones": r["norma"], "co2_gkm": num(r["co2"], 1, 1000),
        "rend_ciudad_kml": num(r["rend_ciudad"], 1, 80), "rend_carretera_kml": num(r["rend_carretera"], 1, 80),
        "rend_mixto_kml": num(r["rend_mixto"], 1, 80), "rend_wltc_kml": num(r["wltc_combinado"], 1, 80),
        "categoria": r["categoria"], "pbv_kg": num(r["pbv_kg"], 300, 10000), "entre_ejes_mm": num(r["entre_ejes_mm"], 1000, 6000),
        "importador": r["importador"], "certificado": r["certificado"], "codigo_informe": r["codigo_informe"],
    })

for i, o in enumerate(out, 1):
    o["id"] = i
cols = ["id"] + [k for k in out[0] if k != "id"]
with open("catalogo_vehiculos.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=cols)
    w.writeheader()
    for o in out:
        w.writerow({k: ("" if o[k] is None else ("true" if o[k] is True else o[k])) for k in cols})
json.dump(out, open("catalogo.json", "w"), ensure_ascii=False)

print("versiones:", len(out), "| marcas:", len({o['marca'] for o in out}), "| familias:", len({(o['marca'], o['modelo_familia']) for o in out}))
print("carroceria_faro:", collections.Counter(o["carroceria_faro"] for o in out).most_common())
print("combustible:", collections.Counter(o["combustible"] for o in out).most_common())
print("con cilindrada:", sum(1 for o in out if o["cilindrada_l"]), "| con potencia:", sum(1 for o in out if o["potencia_kw"]), "| con rendimiento:", sum(1 for o in out if o["rend_mixto_kml"] or o["rend_wltc_kml"]))
print("años:", min(o["anio_homologacion"] for o in out if o["anio_homologacion"]), "–", max(o["anio_homologacion"] for o in out if o["anio_homologacion"]))
for q in ["Montero", "Accent", "Hilux", "Corolla", "Niro", "Jimny", "Outback", "Grand Vitara", "C 180", "Wrangler"]:
    hits = [o for o in out if o["modelo_base"].lower().startswith(q.lower())]
    if hits:
        h = hits[0]
        print(f"  {q}: {len(hits)} versiones · ej. {h['marca']} | familia={h['modelo_familia']} | base={h['modelo_base']} | {h['carroceria_oficial']}→{h['carroceria_faro']} | {h['cilindrada_l']} L {h['combustible']} {h['transmision']} {h['traccion']} · {h['anio_homologacion']}")
