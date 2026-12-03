// POST /functions/v1/vehicle-info   { "vin": "KMHCT41BAEU123456" }
// Ficha técnica básica a partir del VIN:
//   1) Decodificador oficial NHTSA vPIC (gratis, sin llave; muy completo para autos del mercado de EE.UU.)
//   0) VIN aprendidos: si padrones de otros usuarios ya confirmaron este patrón, manda el catálogo oficial chileno
//   2) Gemini con búsqueda web completa lo que NHTSA no sabe (común en autos asiáticos/europeos vendidos en Chile)
// Privacidad: solo viaja el PATRÓN del VIN (11 primeros caracteres + "******"), nunca el número de serie.
// Caché por patrón: miles de autos del mismo modelo y motor comparten una sola consulta.
import { askGemini, extractJson, lastGeminiError } from "../_shared/gemini.ts";
import { select, upsert } from "../_shared/db.ts";
import { bodyStyleFromText, catalogById, familiesFor, fuelFromCatalog, matchFamily, patternStatus } from "../_shared/catalog.ts";
import { json, num, readJson, serve, str, authorized } from "../_shared/util.ts";

export interface VehicleInfo {
  make: string | null;
  model: string | null;
  trim: string | null;
  year: number | null;
  bodyType: string | null;
  engine: string | null;          // código o descripción del motor
  displacementL: number | null;
  cylinders: number | null;
  fuel: "GASOLINE" | "DIESEL" | "HYBRID" | "ELECTRIC" | null;
  turbo: boolean | null;
  transmission: string | null;
  drive: string | null;           // FWD / RWD / AWD / 4x4
  timingDrive: "chain" | "belt" | "unknown";
  plantCountry: string | null;
  bodyStyle: string | null;       // carrocería Faro: Sedan | Hatchback | SUV | Pickup | Furgon | Deportivo | 4x4 | StationWagon
  catalogoId: number | null;      // versión exacta del catálogo de homologación (solo si un padrón la confirmó)
  fieldSources: Record<string, "catalogo" | "nhtsa" | "ai">;
  aiConfidence: "alta" | "media" | "baja" | null;
  aiStatus: string;               // ok | no_needed | <motivo del fallo>
  sources: string[];
}

const VIN_RE = /^[A-HJ-NPR-Z0-9]{17}$/;

export function vinPattern(vin: string): string {
  return vin.toUpperCase().slice(0, 11);
}

export function maskedVin(vin: string): string {
  return vinPattern(vin) + "******";
}

function emptyInfo(): VehicleInfo {
  return {
    make: null, model: null, trim: null, year: null, bodyType: null, engine: null, displacementL: null, cylinders: null,
    fuel: null, turbo: null, transmission: null, drive: null, timingDrive: "unknown", plantCountry: null,
    bodyStyle: null, catalogoId: null, fieldSources: {}, aiConfidence: null, aiStatus: "not_needed", sources: [],
  };
}

const YEAR_CODES = "ABCDEFGHJKLMNPRSTVWXY123456789";

/**
 * Año modelo desde la posición 10. La letra se repite cada 30 años: la regla de la posición 7
 * solo vale para autos norteamericanos (VIN que parte con 1–5). Para el resto se toma el año
 * más reciente posible, como hace la app.
 */
export function yearFromVin(vin: string, currentYear = new Date().getFullYear()): number | null {
  const idx = YEAR_CODES.indexOf(vin[9]);
  if (idx < 0) return null;
  if ("12345".includes(vin[0])) return /[A-Z]/.test(vin[6]) ? 2010 + idx : 1980 + idx;
  const options = [1980 + idx, 2010 + idx, 2040 + idx].filter((y) => y <= currentYear + 1);
  return options.length ? Math.max(...options) : null;
}

export function mapFuel(raw: string): VehicleInfo["fuel"] {
  const s = raw.toLowerCase();
  if (!s) return null;
  if (s.includes("electric") && !s.includes("gasoline")) return "ELECTRIC";
  if (s.includes("hybrid") || (s.includes("electric") && s.includes("gasoline"))) return "HYBRID";
  if (s.includes("diesel")) return "DIESEL";
  if (s.includes("gasoline") || s.includes("petrol") || s.includes("flex") || s.includes("bencina") || s.includes("gasolina")) return "GASOLINE";
  return null;
}

/** Interpreta la respuesta "flat" de vPIC (DecodeVinValues). */
export function fromNhtsa(r: Record<string, unknown>): Partial<VehicleInfo> {
  const g = (k: string) => {
    const v = r[k];
    return typeof v === "string" && v.trim() && v.trim() !== "Not Applicable" ? v.trim() : "";
  };
  const out: Partial<VehicleInfo> = {};
  if (g("Make")) out.make = g("Make");
  if (g("Model")) out.model = g("Model");
  if (g("Trim") || g("Series")) out.trim = g("Trim") || g("Series");
  const y = num(g("ModelYear"));
  if (y && y > 1980) out.year = y;
  if (g("BodyClass")) out.bodyType = g("BodyClass");
  if (g("EngineModel")) out.engine = g("EngineModel");
  const d = num(g("DisplacementL"));
  if (d && d > 0.5 && d < 9) out.displacementL = Math.round(d * 10) / 10;
  const c = num(g("EngineCylinders"));
  if (c && c >= 2 && c <= 16) out.cylinders = c;
  const f = mapFuel(g("FuelTypePrimary") + " " + g("ElectrificationLevel"));
  if (f) out.fuel = f;
  const t = g("Turbo").toLowerCase();
  if (t === "yes" || t === "no") out.turbo = t === "yes";
  if (g("TransmissionStyle")) out.transmission = g("TransmissionStyle");
  if (g("DriveType")) out.drive = g("DriveType");
  if (g("PlantCountry")) out.plantCountry = g("PlantCountry");
  return out;
}

async function nhtsa(vin: string, year: number | null): Promise<Partial<VehicleInfo>> {
  try {
    const my = year ? `&modelyear=${year}` : "";
    const res = await fetch(`https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/${encodeURIComponent(maskedVin(vin))}?format=json${my}`);
    if (!res.ok) return {};
    // deno-lint-ignore no-explicit-any
    const data: any = await res.json();
    const row = data?.Results?.[0];
    return row && typeof row === "object" ? fromNhtsa(row) : {};
  } catch {
    return {};
  }
}

const KEY_FIELDS: (keyof VehicleInfo)[] = ["make", "model", "year", "displacementL", "cylinders", "fuel", "turbo"];

export function buildPrompt(vin: string, known: Partial<VehicleInfo>, hintYear: number | null, hintMake: string, families: string[] = []): string {
  const closed = families.length
    ? `\nEl campo "model" DEBE ser exactamente uno de estos modelos homologados en Chile para esa marca (catálogo oficial): ${families.join(" | ")}. Si ninguno calza con seguridad, pon null.`
    : "";
  const knownText = Object.entries(known).filter(([, v]) => v !== null && v !== undefined).map(([k, v]) => `${k}: ${v}`).join(", ") || "nada";
  return `Eres un experto en identificación de vehículos. Identifica el vehículo cuyo VIN comienza con "${maskedVin(vin)}" (los 6 últimos caracteres están ocultos; no los necesitas).
Fabricante según el WMI (3 primeros caracteres "${vin.slice(0, 3)}"): ${hintMake || "decódificalo tú"} — si no calza con el WMI, manda el WMI. Año modelo probable (posición 10): ${hintYear ?? "desconocido"}.
Datos ya confirmados por registros oficiales (NHTSA o catálogo de homologación de Chile; no los contradigas): ${knownText}.
Es un auto que circula en Chile. Decodifica las posiciones 4 a 8 (descriptor del vehículo) según la codificación de ESE fabricante; usa búsqueda web si hace falta.
${closed}
Si no estás seguro de un campo, pon null: es mucho mejor null que un dato inventado.
Responde SOLO con JSON con esta forma exacta:
{"make":null,"model":null,"trim":null,"year":null,"body_type":null,"engine":null,"displacement_l":null,"cylinders":null,"fuel":"GASOLINE|DIESEL|HYBRID|ELECTRIC|null","turbo":null,"transmission":null,"drive":null,"timing_drive":"chain|belt|unknown","confidence":"alta|media|baja"}`;
}

export function fromAi(o: Record<string, unknown>): { info: Partial<VehicleInfo>; timing: VehicleInfo["timingDrive"]; confidence: VehicleInfo["aiConfidence"] } {
  const s = (k: string, max = 60) => (typeof o[k] === "string" && o[k] !== "null" ? str(o[k], max) : "");
  const info: Partial<VehicleInfo> = {};
  if (s("make")) info.make = s("make");
  if (s("model")) info.model = s("model");
  if (s("trim")) info.trim = s("trim");
  const y = num(o.year);
  if (y && y > 1980 && y < 2100) info.year = Math.round(y);
  if (s("body_type")) info.bodyType = s("body_type");
  if (s("engine")) info.engine = s("engine");
  const d = num(o.displacement_l);
  if (d && d > 0.5 && d < 9) info.displacementL = Math.round(d * 10) / 10;
  const c = num(o.cylinders);
  if (c && c >= 2 && c <= 16) info.cylinders = Math.round(c);
  const f = s("fuel").toUpperCase();
  if (["GASOLINE", "DIESEL", "HYBRID", "ELECTRIC"].includes(f)) info.fuel = f as VehicleInfo["fuel"];
  if (typeof o.turbo === "boolean") info.turbo = o.turbo;
  if (s("transmission")) info.transmission = s("transmission");
  if (s("drive")) info.drive = s("drive");
  const td = s("timing_drive");
  const conf = s("confidence");
  return {
    info,
    timing: td === "chain" || td === "belt" ? td : "unknown",
    confidence: conf === "alta" || conf === "media" || conf === "baja" ? conf : "baja",
  };
}

function known(info: VehicleInfo): Partial<VehicleInfo> {
  const out: Record<string, unknown> = {};
  for (const k of [...KEY_FIELDS, "trim", "transmission", "drive", "bodyType"] as (keyof VehicleInfo)[]) if (info[k] !== null) out[k] = info[k];
  return out as Partial<VehicleInfo>;
}

export async function handler(req: Request): Promise<Response> {
  if (!authorized(req)) return json({ error: "No autorizado" }, 401);
  const body = await readJson(req);
  if (!body) return json({ error: "POST con JSON requerido" }, 400);
  const vin = str(body.vin, 17).toUpperCase();
  if (!VIN_RE.test(vin)) return json({ error: "VIN inválido" }, 400);
  const pattern = vinPattern(vin);
  const vinYear = yearFromVin(vin);

  // 0) ¿Padrones de otros usuarios ya confirmaron este patrón?
  const learned = await patternStatus(pattern);
  const winner = learned?.confirmado ? await catalogById(learned.catalogo_id) : null;

  if (body.refresh !== true) {
    const cached = await select<{ payload: VehicleInfo }>("vin_cache", { vin_pattern: `eq.${pattern}`, expires_at: `gt.${new Date().toISOString()}` });
    // una ficha guardada antes de que el patrón quedara confirmado se descarta
    if (cached.length > 0 && (!winner || cached[0].payload.catalogoId === winner.id)) return json({ ...cached[0].payload, cached: true });
  }

  const info = emptyInfo();
  if (winner) {
    const set = (k: keyof VehicleInfo, v: unknown) => {
      if (v === null || v === undefined || v === "") return;
      (info as unknown as Record<string, unknown>)[k] = v;
      info.fieldSources[k] = "catalogo";
    };
    set("make", winner.marca);
    set("model", winner.modelo_familia);
    set("trim", winner.version);
    set("year", vinYear ?? learned?.anio ?? null);
    const d = winner.cilindrada_l === null || winner.cilindrada_l === "" ? null : Number(winner.cilindrada_l);
    set("displacementL", d && d > 0.5 && d < 9 ? d : null);
    set("fuel", fuelFromCatalog(winner.combustible));
    if (winner.turbo === true || winner.turbo === "true") set("turbo", true);
    set("transmission", winner.transmision);
    set("drive", winner.traccion);
    info.bodyStyle = winner.carroceria_faro || null;
    info.catalogoId = winner.id;
    info.sources.push("catalogo-homologacion-cl");
  }
  const official = await nhtsa(vin, vinYear);
  // Para autos no norteamericanos manda el año calculado desde el VIN, no el de NHTSA
  if (vinYear && official.year && official.year !== vinYear && !"12345".includes(vin[0])) official.year = vinYear;
  for (const [k, v] of Object.entries(official)) {
    if (v !== null && v !== undefined && (info as unknown as Record<string, unknown>)[k] == null) {
      (info as unknown as Record<string, unknown>)[k] = v;
      info.fieldSources[k] = "nhtsa";
    }
  }
  if (Object.keys(official).length > 0) info.sources.push("https://vpic.nhtsa.dot.gov");

  // Lista cerrada de modelos del catálogo chileno para esa marca y época (y la carrocería típica de cada uno)
  const catalog = await familiesFor(info.make ?? str(body.hintMake, 40), info.year ?? vinYear);

  const missing = KEY_FIELDS.filter((k) => info[k] === null);
  if (missing.length > 0 || info.timingDrive === "unknown") {
    const res = await askGemini(buildPrompt(vin, known(info), vinYear ?? num(body.hintYear), str(body.hintMake, 40), info.model ? [] : catalog.families));
    const parsed = res ? extractJson(res.text) : null;
    if (res && parsed) {
      const ai = fromAi(parsed);
      for (const [k, v] of Object.entries(ai.info)) {
        const cur = (info as unknown as Record<string, unknown>)[k];
        if ((cur === null || cur === undefined) && v !== null && v !== undefined) {
          (info as unknown as Record<string, unknown>)[k] = v;
          info.fieldSources[k] = "ai";
        }
      }
      // El modelo de la IA se normaliza al nombre del catálogo; si no calza con ninguno, se informa como dudoso
      if (info.fieldSources.model === "ai" && info.model && catalog.families.length) {
        const m = matchFamily(info.model, catalog.families);
        if (m) info.model = m;
        else ai.confidence = "baja";
      }
      info.timingDrive = ai.timing;
      info.aiConfidence = ai.confidence;
      info.aiStatus = "ok";
      info.sources.push(...res.sources);
    } else {
      info.aiStatus = res ? "la respuesta de Gemini no se pudo leer" : lastGeminiError || "Gemini no respondió";
    }
  }
  if (!info.bodyStyle) {
    const fam = info.model ? matchFamily(info.model, catalog.families) : null;
    info.bodyStyle = (fam && catalog.bodyByFamily[fam]) || bodyStyleFromText(info.bodyType);
  }
  if (info.year === null && vinYear) {
    info.year = vinYear;
    info.fieldSources.year = "nhtsa";
  }

  // Solo se guarda en caché una ficha útil: completa, o con la IA funcionando. Una ficha a medias por
  // una falla de Gemini no debe quedar congelada 180 días.
  const found = KEY_FIELDS.filter((k) => info[k] !== null).length;
  const aiOk = info.aiStatus === "ok" || info.aiStatus === "not_needed";
  if (found >= 2 && aiOk) {
    await upsert("vin_cache", [{
      vin_pattern: pattern, payload: info,
      sources: [...new Set(Object.values(info.fieldSources))],
      created_at: new Date().toISOString(), expires_at: new Date(Date.now() + 180 * 86_400_000).toISOString(),
    }], "vin_pattern");
  }
  return json({ ...info, cached: false });
}

serve(handler);
