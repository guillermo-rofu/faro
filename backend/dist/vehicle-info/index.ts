// Faro · Edge Function "vehicle-info" en un solo archivo (generado por backend/tools/bundle.py).
// Pégalo completo en Supabase → Edge Functions → vehicle-info → Code, y presiona Deploy.

// ---------- _shared/util.ts ----------
// Utilidades comunes para las Edge Functions (Deno en Supabase; también corren en Node 22+ para tests).

declare const Deno: { env: { get(name: string): string | undefined }; serve(h: (r: Request) => Promise<Response>): void } | undefined;

export function env(name: string, fallback = ""): string {
  const fromDeno = typeof Deno !== "undefined" ? Deno.env.get(name) : undefined;
  // deno-lint-ignore no-explicit-any
  const fromNode = (globalThis as any).process?.env?.[name];
  return fromDeno ?? fromNode ?? fallback;
}

export function serve(handler: (r: Request) => Promise<Response>): void {
  if (typeof Deno !== "undefined") Deno.serve(handler);
}

/**
 * Solo la app de Faro puede llamar a las funciones: debe enviar la llave pública del proyecto
 * (publishable "sb_publishable_..." o la anon antigua) en el header "apikey".
 * Necesario porque el chequeo automático de Supabase ("Verify JWT") se desactiva para usar las llaves nuevas.
 */
export function authorized(req: Request): boolean {
  const allowed = new Set<string>();
  const anon = env("SUPABASE_ANON_KEY");
  if (anon) allowed.add(anon);
  try {
    const named = JSON.parse(env("SUPABASE_PUBLISHABLE_KEYS", "{}")) as Record<string, string>;
    for (const v of Object.values(named)) if (typeof v === "string" && v) allowed.add(v);
  } catch { /* sin llaves nuevas */ }
  const extra = env("FARO_APP_KEY");
  if (extra) allowed.add(extra);
  if (allowed.size === 0) return true; // entorno local / tests
  const key = req.headers.get("apikey") ?? (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  return allowed.has(key);
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

export async function readJson(req: Request): Promise<Record<string, unknown> | null> {
  if (req.method !== "POST") return null;
  try {
    const body = await req.json();
    return body && typeof body === "object" ? (body as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

export function str(v: unknown, max = 80): string {
  return typeof v === "string" ? v.trim().slice(0, max) : "";
}

export function num(v: unknown): number | null {
  const n = typeof v === "number" ? v : typeof v === "string" ? Number(v) : NaN;
  return Number.isFinite(n) ? n : null;
}

export function norm(s: string): string {
  return s.toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").replace(/\s+/g, " ").trim();
}

export interface Vehicle {
  make: string;
  model: string;
  year: number | null;
  fuel: string;
  displacementL: number | null;
  aspiration: string;
}

export function parseVehicle(v: unknown): Vehicle | null {
  if (!v || typeof v !== "object") return null;
  const o = v as Record<string, unknown>;
  const make = str(o.make, 40);
  if (!make) return null;
  const year = num(o.year);
  return {
    make,
    model: str(o.model, 60),
    year: year && year > 1980 && year < 2100 ? Math.round(year) : null,
    fuel: str(o.fuel, 20) || "GASOLINE",
    displacementL: num(o.displacementL),
    aspiration: str(o.aspiration, 20) || "NATURAL",
  };
}

export function describeVehicle(v: Vehicle): string {
  const fuel = ({ GASOLINE: "bencina", DIESEL: "diésel", HYBRID: "híbrido" } as Record<string, string>)[v.fuel] ?? v.fuel;
  const parts = [v.make, v.model, v.year ?? "", v.displacementL ? `${v.displacementL.toFixed(1)} L` : "", fuel,
    v.aspiration === "TURBO" ? "turbo" : ""];
  return parts.filter((p) => String(p).length > 0).join(" ");
}

/** Redondea a miles de pesos. */
export function clp(n: number): number {
  return Math.round(n / 1000) * 1000;
}

// ---------- _shared/db.ts ----------
// Cliente mínimo de PostgREST (la API REST de Supabase) usando la service_role key.
// Sin dependencias: funciona igual en Deno y en Node.

/** Llave de servidor: la nueva "secret" (sb_secret_...) o la service_role antigua; Supabase entrega ambas como variables. */
function serverKey(): string {
  try {
    const named = JSON.parse(env("SUPABASE_SECRET_KEYS", "{}")) as Record<string, string>;
    const k = named["default"] ?? Object.values(named)[0];
    if (typeof k === "string" && k) return k;
  } catch { /* solo llaves antiguas */ }
  return env("SUPABASE_SERVICE_ROLE_KEY");
}

function base(): { url: string; key: string } | null {
  const url = env("SUPABASE_URL");
  const key = serverKey();
  return url && key ? { url: url.replace(/\/$/, ""), key } : null;
}

function headers(key: string, extra: Record<string, string> = {}): Record<string, string> {
  // Las llaves nuevas (sb_...) no son JWT: van solo en "apikey".
  const auth: Record<string, string> = key.startsWith("sb_") ? {} : { authorization: `Bearer ${key}` };
  return { apikey: key, ...auth, "content-type": "application/json", ...extra };
}

/** Lista para el operador in.(...) de PostgREST, con comillas para valores con | o comas. */
export function inList(values: string[]): string {
  return `(${values.map((v) => `"${v.replace(/"/g, '\\"')}"`).join(",")})`;
}

export async function select<T>(table: string, query: Record<string, string>): Promise<T[]> {
  const b = base();
  if (!b) return [];
  const qs = Object.entries(query).map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`).join("&");
  try {
    const res = await fetch(`${b.url}/rest/v1/${table}?${qs}`, { headers: headers(b.key) });
    if (!res.ok) return [];
    return (await res.json()) as T[];
  } catch {
    return [];
  }
}

export async function upsert<T>(table: string, rows: unknown[], onConflict: string, returnRows = false): Promise<T[]> {
  const b = base();
  if (!b || rows.length === 0) return [];
  const prefer = `resolution=merge-duplicates,return=${returnRows ? "representation" : "minimal"}`;
  try {
    const res = await fetch(`${b.url}/rest/v1/${table}?on_conflict=${encodeURIComponent(onConflict)}`, {
      method: "POST",
      headers: headers(b.key, { prefer }),
      body: JSON.stringify(rows),
    });
    if (!res.ok || !returnRows) return [];
    return (await res.json()) as T[];
  } catch {
    return [];
  }
}

export async function insert<T>(table: string, row: unknown): Promise<T | null> {
  const b = base();
  if (!b) return null;
  try {
    const res = await fetch(`${b.url}/rest/v1/${table}`, {
      method: "POST",
      headers: headers(b.key, { prefer: "return=representation" }),
      body: JSON.stringify(row),
    });
    if (!res.ok) return null;
    const out = (await res.json()) as T[];
    return out[0] ?? null;
  } catch {
    return null;
  }
}

export function dbEnabled(): boolean {
  return base() !== null;
}

/** Llama una función SQL expuesta por PostgREST (POST /rest/v1/rpc/<fn>). Devuelve null si falla. */
export async function rpc<T>(fn: string, args: Record<string, unknown>): Promise<T | null> {
  const b = base();
  if (!b) return null;
  try {
    const res = await fetch(`${b.url}/rest/v1/rpc/${fn}`, { method: "POST", headers: headers(b.key), body: JSON.stringify(args) });
    if (!res.ok) return null;
    const text = await res.text();
    return (text ? JSON.parse(text) : ([] as unknown)) as T;
  } catch {
    return null;
  }
}

// ---------- _shared/gemini.ts ----------
// Llamada a Gemini (Google AI) con búsqueda en Google opcional para fundamentar precios en datos actuales.
// La API key vive SOLO aquí (secreto del servidor); nunca en la app.

export interface GeminiResult {
  text: string;
  sources: string[];
  /** Títulos de las páginas consultadas por la búsqueda (normalmente el dominio, p.ej. "autoplanet.cl"). */
  sourceTitles: string[];
  model: string;
  /** true si la respuesta usó búsqueda en Google (necesario para ofrecer repuestos verificables). */
  grounded: boolean;
}

/** Motivo del último fallo de Gemini (para mostrarlo en la app y diagnosticar sin leer logs). */
export let lastGeminiError = "";

export function geminiConfig() {
  return {
    apiKey: env("GEMINI_API_KEY"),
    // gemini-2.5-flash: plan gratuito con búsqueda de Google (500 consultas/día). Cambiable sin recompilar.
    model: env("GEMINI_MODEL", "gemini-2.5-flash"),
    grounding: env("GEMINI_GROUNDING", "true") !== "false",
  };
}

/** Modelos de respaldo, en orden, si el configurado no está disponible para esta llave (HTTP 404). */
const FALLBACK_MODELS = ["gemini-3.5-flash", "gemini-3.6-flash", "gemini-3.1-flash-lite"];

/** Combinación que funcionó la última vez (se recuerda mientras la función siga activa). */
let working: { model: string; grounding: boolean } | null = null;

/** Solo para tests: olvida la combinación recordada. */
export function resetGeminiState(): void {
  working = null;
}

type Attempt = { ok: true; result: GeminiResult } | { ok: false; status: number; detail: string };

/** Modelos que rechazaron el ajuste de razonamiento (se recuerda para no repetir el error). */
const noThinkingConfig = new Set<string>();

async function callOnce(prompt: string, model: string, grounding: boolean, apiKey: string, timeoutMs: number): Promise<Attempt> {
  const body: Record<string, unknown> = {
    contents: [{ role: "user", parts: [{ text: prompt }] }],
    generationConfig: { temperature: 0.2 } as Record<string, unknown>,
  };
  // Los Gemini 3 "piensan" antes de responder; en nivel bajo responden mucho más rápido.
  const thinking = model.startsWith("gemini-3") && !noThinkingConfig.has(model);
  if (thinking) (body.generationConfig as Record<string, unknown>).thinkingConfig = { thinkingLevel: "low" };
  if (grounding) body.tools = [{ google_search: {} }];
  else (body.generationConfig as Record<string, unknown>).responseMimeType = "application/json";
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`,
      {
        method: "POST",
        headers: { "content-type": "application/json", "x-goog-api-key": apiKey },
        body: JSON.stringify(body),
        signal: ctrl.signal,
      },
    );
    if (!res.ok) {
      const detail = (await res.text()).slice(0, 300);
      if (thinking && res.status === 400 && /thinking/i.test(detail)) {
        noThinkingConfig.add(model);
        clearTimeout(timer);
        return callOnce(prompt, model, grounding, apiKey, timeoutMs);
      }
      return { ok: false, status: res.status, detail };
    }
    // deno-lint-ignore no-explicit-any
    const data: any = await res.json();
    const cand = data?.candidates?.[0];
    // deno-lint-ignore no-explicit-any
    const text = (cand?.content?.parts ?? []).map((p: any) => p?.text ?? "").join("");
    // deno-lint-ignore no-explicit-any
    const chunks: any[] = cand?.groundingMetadata?.groundingChunks ?? [];
    const sources: string[] = chunks.map((c) => c?.web?.uri).filter((u: unknown): u is string => typeof u === "string").slice(0, 12);
    const sourceTitles: string[] = chunks.map((c) => c?.web?.title).filter((u: unknown): u is string => typeof u === "string").slice(0, 24);
    if (!text) return { ok: false, status: 200, detail: "sin texto" };
    return { ok: true, result: { text, sources, sourceTitles, model, grounded: grounding } };
  } catch (e) {
    return { ok: false, status: String(e).includes("abort") ? 408 : 0, detail: String(e) };
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Pregunta a Gemini adaptándose a lo que permita la llave:
 * - modelo no disponible (404) → prueba el siguiente de la lista;
 * - búsqueda web no permitida en el plan (400/403) → reintenta sin búsqueda;
 * - llave inválida o cuota agotada → se detiene e informa el motivo.
 */
export async function askGemini(prompt: string, timeoutMs = 55_000): Promise<GeminiResult | null> {
  const cfg = geminiConfig();
  lastGeminiError = "";
  if (!cfg.apiKey) {
    lastGeminiError = "falta GEMINI_API_KEY en los secretos de Supabase";
    return null;
  }
  const plan: { model: string; grounding: boolean }[] = [];
  if (working) plan.push(working);
  for (const m of [cfg.model, ...FALLBACK_MODELS.filter((x) => x !== cfg.model)]) {
    if (cfg.grounding) plan.push({ model: m, grounding: true });
    plan.push({ model: m, grounding: false });
  }
  const skipModels = new Set<string>();
  let tries = 0;
  for (const step of plan) {
    if (skipModels.has(step.model) || tries >= 5) continue;
    if (working && step !== working && step.model === working.model && step.grounding === working.grounding) continue;
    tries++;
    const a = await callOnce(prompt, step.model, step.grounding, cfg.apiKey, timeoutMs);
    if (a.ok) {
      working = step;
      return a.result;
    }
    console.error("Gemini", step.model, step.grounding ? "con búsqueda" : "sin búsqueda", a.status, a.detail);
    if (step === working) working = null;
    if (a.status === 404) { skipModels.add(step.model); continue; }
    if (a.status === 429) {
      // "limit: 0" = el plan no incluye esto (p.ej. búsqueda web en el plan gratuito de Gemini 3): probar otra opción.
      const zeroQuota = /limit:\s*0\b/i.test(a.detail);
      if (step.grounding) continue;                      // reintenta sin búsqueda web
      if (zeroQuota) { skipModels.add(step.model); continue; } // este modelo no tiene cupo en el plan
      lastGeminiError = "cuota de Gemini agotada por hoy (se renueva cada día)";
      return null;
    }
    if (/API key not valid|API_KEY_INVALID|PERMISSION_DENIED.*key/i.test(a.detail)) {
      lastGeminiError = "la API key de Gemini no es válida"; return null;
    }
    if (a.status === 408) { lastGeminiError = "Gemini tardó demasiado"; return null; }
    if ((a.status === 400 || a.status === 403) && step.grounding) continue; // reintenta sin búsqueda web
    lastGeminiError = a.status ? `Gemini respondió HTTP ${a.status}` : "error de red con Gemini";
  }
  if (!lastGeminiError) lastGeminiError = "ningún modelo de Gemini está disponible para esta llave";
  return null;
}

/** Extrae el primer objeto JSON de un texto (Gemini con búsqueda no garantiza JSON puro). */
export function extractJson(text: string): Record<string, unknown> | null {
  const cleaned = text.replace(/```json/gi, "```").replace(/```/g, "");
  const start = cleaned.indexOf("{");
  const end = cleaned.lastIndexOf("}");
  if (start < 0 || end <= start) return null;
  try {
    const v = JSON.parse(cleaned.slice(start, end + 1));
    return v && typeof v === "object" ? (v as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

// ---------- _shared/catalog.ts ----------
// Catálogo oficial de homologación (tabla catalogo_vehiculos) y VIN aprendidos desde padrones.

export interface CatalogRow {
  id: number;
  marca: string;
  modelo_familia: string;
  version: string;
  carroceria_faro: string | null;
  combustible: string | null;
  cilindrada_l: number | string | null;
  transmision: string | null;
  traccion: string | null;
  turbo?: boolean | string | null;
  anio_homologacion: number | null;
  puntaje?: number;
}

export interface Candidate {
  catalogoId: number;
  make: string;
  model: string;
  version: string;
  bodyStyle: string | null;
  fuel: string | null;
  displacementL: number | null;
  transmission: string | null;
  drive: string | null;
  homologationYear: number | null;
  score: number;
}

export function toCandidate(r: CatalogRow): Candidate {
  const d = r.cilindrada_l === null || r.cilindrada_l === "" ? null : Number(r.cilindrada_l);
  return {
    catalogoId: Number(r.id), make: r.marca, model: r.modelo_familia, version: r.version,
    bodyStyle: r.carroceria_faro || null, fuel: r.combustible || null,
    displacementL: d !== null && Number.isFinite(d) ? d : null,
    transmission: r.transmision || null, drive: r.traccion || null,
    homologationYear: r.anio_homologacion ?? null, score: Math.round((r.puntaje ?? 0) * 1000) / 1000,
  };
}

/** Búsqueda difusa (función SQL buscar_modelos). */
export async function searchCatalog(make: string, text: string, year: number | null, limit = 6): Promise<Candidate[]> {
  const rows = await rpc<CatalogRow[]>("buscar_modelos", { p_marca: make || null, p_texto: text, p_anio: year, p_limite: limit });
  return Array.isArray(rows) ? rows.map(toCandidate) : [];
}

export async function catalogById(id: number): Promise<CatalogRow | null> {
  const rows = await select<CatalogRow>("catalogo_vehiculos", { id: `eq.${id}`, limit: "1" });
  return rows[0] ?? null;
}

export interface PatternStatus { catalogo_id: number; anio: number | null; votos: number; total: number; confirmado: boolean }

/** Ganador actual de un patrón de VIN (vista vin_patrones). */
export async function patternStatus(pattern: string): Promise<PatternStatus | null> {
  const rows = await select<PatternStatus>("vin_patrones", { vin_pattern: `eq.${pattern}`, limit: "1" });
  return rows[0] ?? null;
}

/**
 * Modelos (familias) que la marca homologó en Chile cerca de ese año: la lista cerrada que se le entrega a Gemini
 * para que elija en vez de inventar. Vacía si el catálogo aún no está cargado.
 */
export async function familiesFor(make: string, year: number | null): Promise<{ families: string[]; bodyByFamily: Record<string, string> }> {
  if (!make) return { families: [], bodyByFamily: {} };
  // Función SQL (migración 0005): agrupa en la base, sin el tope de 1.000 filas de la API
  const grouped = await rpc<{ modelo_familia: string; carroceria_faro: string | null }[]>("familias_marca", {
    p_marca: make, p_desde: year ? year - 10 : null,
  });
  if (Array.isArray(grouped) && grouped.length) {
    const bodyByFamily: Record<string, string> = {};
    for (const r of grouped) if (r.carroceria_faro) bodyByFamily[r.modelo_familia] = r.carroceria_faro;
    return { families: grouped.map((r) => r.modelo_familia).slice(0, 150), bodyByFamily };
  }
  // Respaldo si la migración 0005 aún no se ejecutó
  const q: Record<string, string> = { marca: `ilike.${make.replace(/[%*,()]/g, "")}`, select: "modelo_familia,carroceria_faro", limit: "3000" };
  if (year) q.anio_homologacion = `gte.${year - 10}`;
  const rows = await select<{ modelo_familia: string; carroceria_faro: string | null }>("catalogo_vehiculos", q);
  const count: Record<string, Record<string, number>> = {};
  for (const r of rows) {
    if (!r.modelo_familia) continue;
    count[r.modelo_familia] ??= {};
    const b = r.carroceria_faro || "";
    count[r.modelo_familia][b] = (count[r.modelo_familia][b] ?? 0) + 1;
  }
  const bodyByFamily: Record<string, string> = {};
  for (const [f, c] of Object.entries(count)) {
    const best = Object.entries(c).filter(([b]) => b).sort((a, b) => b[1] - a[1])[0];
    if (best) bodyByFamily[f] = best[0];
  }
  return { families: Object.keys(count).sort().slice(0, 150), bodyByFamily };
}

const normKey = (s: string) => s.toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").replace(/[^a-z0-9]/g, "");

/** Busca el nombre de la lista que corresponde a un modelo libre ("Pajero/Montero Sport" → "Montero Sport"). */
export function matchFamily(model: string, families: string[]): string | null {
  const m = normKey(model);
  if (!m) return null;
  const exact = families.find((f) => normKey(f) === m);
  if (exact) return exact;
  // la familia más larga contenida en el texto (o viceversa)
  const hits = families.filter((f) => { const n = normKey(f); return n.length >= 2 && (m.includes(n) || n.includes(m)); });
  return hits.sort((a, b) => normKey(b).length - normKey(a).length)[0] ?? null;
}

/** Carrocería Faro desde un texto libre (NHTSA "Sport Utility Vehicle (SUV)", Gemini "pickup"...). */
export function bodyStyleFromText(raw: string | null): string | null {
  const s = (raw ?? "").toLowerCase();
  if (!s) return null;
  if (/pick ?-?up|camioneta|truck/.test(s)) return "Pickup";
  if (/sport utility|suv|crossover|todo terreno/.test(s)) return "SUV";
  if (/van|furg|minibus|cargo/.test(s)) return "Furgon";
  if (/hatch|5-door|liftback/.test(s)) return "Hatchback";
  if (/wagon/.test(s)) return "StationWagon";
  if (/coupe|cabrio|convertible|roadster|sport/.test(s)) return "Deportivo";
  if (/sedan|saloon/.test(s)) return "Sedan";
  return null;
}

export function fuelFromCatalog(c: string | null): "GASOLINE" | "DIESEL" | "HYBRID" | "ELECTRIC" | null {
  if (!c) return null;
  if (c === "PHEV") return "HYBRID";
  if (c === "GAS_DUAL") return "GASOLINE";
  return (["GASOLINE", "DIESEL", "HYBRID", "ELECTRIC"] as const).find((x) => x === c) ?? null;
}

// ---------- vehicle-info ----------
// POST /functions/v1/vehicle-info   { "vin": "KMHCT41BAEU123456" }
// Ficha técnica básica a partir del VIN:
//   1) Decodificador oficial NHTSA vPIC (gratis, sin llave; muy completo para autos del mercado de EE.UU.)
//   0) VIN aprendidos: si padrones de otros usuarios ya confirmaron este patrón, manda el catálogo oficial chileno
//   2) Gemini con búsqueda web completa lo que NHTSA no sabe (común en autos asiáticos/europeos vendidos en Chile)
// Privacidad: solo viaja el PATRÓN del VIN (11 primeros caracteres + "******"), nunca el número de serie.
// Caché por patrón: miles de autos del mismo modelo y motor comparten una sola consulta.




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
