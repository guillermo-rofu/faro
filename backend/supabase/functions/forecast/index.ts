// POST /functions/v1/forecast
// Proyección de gastos de los próximos 6 meses para un modelo concreto y su kilometraje:
// mantenciones que vencen según la pauta del fabricante y fallas típicas conocidas del modelo/motor.
// Se cachea por modelo + tramo de 10.000 km, así que miles de usuarios con el mismo auto comparten una consulta.
import { askGemini, extractJson } from "../_shared/gemini.ts";
import { select, upsert } from "../_shared/db.ts";
import { clp, describeVehicle, json, norm, num, parseVehicle, readJson, serve, str, type Vehicle, authorized } from "../_shared/util.ts";

export const MAINTENANCE_KEYS = [
  "oil_change", "air_filter", "cabin_filter", "fuel_filter", "spark_plugs", "brake_pads", "brake_discs", "brake_fluid",
  "coolant_flush", "transmission_service", "timing_belt_kit", "timing_chain", "drive_belt", "battery", "tires",
  "suspension", "clutch", "other",
];

export interface ForecastItem { key: string; name: string; probability: number; minClp: number; maxClp: number; reason: string }
export interface ForecastOut {
  maintenance: ForecastItem[];
  knownIssues: ForecastItem[];
  timingDrive: "chain" | "belt" | "unknown";
  notes: string;
  sources: string[];
  source: "ai" | "none";
  cached: boolean;
}

export function kmBucket(km: number): number {
  return Math.floor(Math.max(0, km) / 10_000) * 10_000;
}

export function cacheKey(v: Vehicle, km: number, kmNext: number, history: boolean): string {
  return [norm(v.make), norm(v.model), v.year ?? "", v.fuel, v.displacementL ?? "", kmBucket(km), Math.round(kmNext / 5000) * 5000, history ? 1 : 0].join("|");
}

export function buildPrompt(v: Vehicle, km: number, kmNext: number, history: boolean, region: string): string {
  return `Eres un jefe de taller experto en el mercado automotriz chileno. Un comprador está evaluando este auto usado y quiere saber cuánto deberá invertir en los PRÓXIMOS 6 MESES.

Vehículo: ${describeVehicle(v)}
Kilometraje actual: ${Math.round(km)} km
Kilómetros que recorrerá en 6 meses: ${Math.round(kmNext)} km
¿Tiene historial de mantenciones comprobable?: ${history ? "sí" : "no (asume que lo vencido no se hizo)"}

Entrega:
1) "maintenance": mantenciones de la pauta del FABRICANTE para este modelo y motor que vencen entre ${Math.round(km)} y ${Math.round(km + kmNext)} km o por tiempo (o que probablemente estén vencidas si no hay historial). Indica si el motor usa cadena o correa de distribución.
2) "known_issues": fallas típicas conocidas de ESTE modelo/motor alrededor de este kilometraje (foros, boletines técnicos, recalls), con la probabilidad de que ocurran en 6 meses.
Costos totales (repuesto + mano de obra, con IVA) en CLP para un taller independiente de ${region}, Chile.

Responde SOLO con JSON con esta forma exacta (máx. 8 mantenciones y 5 fallas):
{"timing_drive":"chain|belt|unknown","maintenance":[{"key":"<una de: ${MAINTENANCE_KEYS.join(", ")}>","name":"<nombre corto>","probability":0.0,"min_clp":0,"max_clp":0,"reason":"<máx 120 caracteres>"}],"known_issues":[{"key":"other","name":"<falla>","probability":0.0,"min_clp":0,"max_clp":0,"reason":"<máx 120 caracteres>"}],"notes":"<máx 200 caracteres>"}`;
}

export function parseItems(raw: unknown, max: number, allowedKeys: string[] | null): ForecastItem[] {
  if (!Array.isArray(raw)) return [];
  const out: ForecastItem[] = [];
  for (const r of raw) {
    const o = (r ?? {}) as Record<string, unknown>;
    let key = str(o.key, 40);
    if (allowedKeys && !allowedKeys.includes(key)) key = "other";
    const name = str(o.name, 80);
    const p = Math.min(1, Math.max(0, num(o.probability) ?? 0));
    const min = num(o.min_clp) ?? 0;
    const max = num(o.max_clp) ?? 0;
    if (!name || !(min > 0) || max < min || max > 20_000_000 || p <= 0) continue;
    out.push({ key: key || "other", name, probability: Math.round(p * 100) / 100, minClp: clp(min), maxClp: clp(max), reason: str(o.reason, 160) });
    if (out.length >= max) break;
  }
  return out;
}

const EMPTY: ForecastOut = { maintenance: [], knownIssues: [], timingDrive: "unknown", notes: "", sources: [], source: "none", cached: false };

export async function handler(req: Request): Promise<Response> {
  if (!authorized(req)) return json({ error: "No autorizado" }, 401);
  const body = await readJson(req);
  if (!body) return json({ error: "POST con JSON requerido" }, 400);
  const vehicle = parseVehicle(body.vehicle);
  const km = num(body.odometerKm);
  if (!vehicle || km === null || km < 0 || km > 2_000_000) return json({ error: "vehicle y odometerKm requeridos" }, 400);
  const kmNext = Math.min(60_000, Math.max(500, num(body.kmNext6m) ?? 7_500));
  const history = body.hasServiceHistory === true;
  const region = str(body.region, 40) || "Santiago";
  const key = cacheKey(vehicle, km, kmNext, history);

  const cached = await select<{ payload: ForecastOut }>("forecast_cache", { cache_key: `eq.${key}`, expires_at: `gt.${new Date().toISOString()}` });
  if (cached.length > 0) return json({ ...cached[0].payload, cached: true });

  const res = await askGemini(buildPrompt(vehicle, km, kmNext, history, region), 60_000);
  const parsed = res ? extractJson(res.text) : null;
  if (!res || !parsed) return json(EMPTY);

  const td = str(parsed.timing_drive, 10);
  const out: ForecastOut = {
    maintenance: parseItems(parsed.maintenance, 8, MAINTENANCE_KEYS),
    knownIssues: parseItems(parsed.known_issues, 5, null),
    timingDrive: td === "chain" || td === "belt" ? td : "unknown",
    notes: str(parsed.notes, 240),
    sources: res.sources,
    source: "ai",
    cached: false,
  };
  if (out.maintenance.length + out.knownIssues.length > 0) {
    await upsert("forecast_cache", [{
      cache_key: key, payload: out, llm_model: res.model,
      created_at: new Date().toISOString(), expires_at: new Date(Date.now() + 30 * 86_400_000).toISOString(),
    }], "cache_key");
  }
  return json(out);
}

serve(handler);
