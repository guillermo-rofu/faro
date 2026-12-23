// Faro · Edge Function "solicitudes" en un solo archivo (generado por backend/tools/bundle.py).
// Pégalo completo en Supabase → Edge Functions → solicitudes → Code, y presiona Deploy.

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

// ---------- solicitudes ----------
// POST /functions/v1/solicitudes  — lado de la app (dueño del auto, sin cuenta)
//   { "action": "create", vehicle, diagnosis, note, contact:{name,phone}, location:{lat,lng} | comuna, device }
//       → { id, token, expira }   (el token solo lo guarda el teléfono: con él se ven ofertas y se acepta)
//   { "action": "offers", id, token }            → ofertas de los talleres (sin contacto hasta aceptar)
//   { "action": "accept", id, token, offerId }   → adjudica; se revelan los contactos a ambas partes
//   { "action": "cancel", id, token }
// Privacidad: nunca viaja el VIN; la ubicación se redondea a ~1 km; el nombre y teléfono del cliente quedan ocultos
// para los talleres hasta que el cliente acepta una oferta.


const MAX_OPEN_PER_DEVICE = 3;
type Obj = Record<string, unknown>;

export async function sha256(s: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function newToken(): string {
  const b = new Uint8Array(24);
  crypto.getRandomValues(b);
  return [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
}

/** Redondea a 2 decimales (~1 km) y valida que esté en Chile. */
export function approx(lat: number | null, lng: number | null): { lat: number; lng: number } | null {
  if (lat === null || lng === null || lat < -56 || lat > -17 || lng < -110 || lng > -66) return null;
  return { lat: Math.round(lat * 100) / 100, lng: Math.round(lng * 100) / 100 };
}

/** Si el teléfono no dio ubicación, se usa el centro de la comuna (OpenStreetMap, gratis). */
export async function geocodeComuna(comuna: string): Promise<{ lat: number; lng: number } | null> {
  if (!comuna) return null;
  try {
    const url = `https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=cl&q=${encodeURIComponent(comuna + ", Chile")}`;
    const res = await fetch(url, { headers: { "User-Agent": "Faro/0.9 (app de diagnóstico automotriz, Chile)" } });
    if (!res.ok) return null;
    const rows = (await res.json()) as { lat: string; lon: string }[];
    return rows[0] ? approx(Number(rows[0].lat), Number(rows[0].lon)) : null;
  } catch {
    return null;
  }
}

export function cleanPhone(p: string): string | null {
  const digits = p.replace(/[^\d+]/g, "");
  const n = digits.replace(/\D/g, "");
  return n.length >= 8 && n.length <= 15 ? digits : null;
}

/** Solo lo que el taller necesita para cotizar: sin VIN, sin datos personales. */
export function cleanVehicle(v: Obj): Obj | null {
  const make = str(v.make, 40);
  if (!make) return null;
  const year = num(v.year);
  const km = num(v.km);
  return {
    make, model: str(v.model, 60), trim: str(v.trim, 80),
    year: year && year > 1950 && year < 2100 ? Math.round(year) : null,
    fuel: str(v.fuel, 20), displacementL: num(v.displacementL), aspiration: str(v.aspiration, 20),
    km: km && km > 0 && km < 2_000_000 ? Math.round(km) : null,
  };
}

export async function handler(req: Request): Promise<Response> {
  if (!authorized(req)) return json({ error: "No autorizado" }, 401);
  const body = await readJson(req);
  if (!body) return json({ error: "POST con JSON requerido" }, 400);
  const action = str(body.action, 10);

  if (action === "create") {
    const vehicle = cleanVehicle((body.vehicle ?? {}) as Obj);
    if (!vehicle) return json({ error: "Falta el vehículo" }, 400);
    const diagnosis = (body.diagnosis ?? {}) as Obj;
    if (JSON.stringify(diagnosis).length > 40_000) return json({ error: "Diagnóstico demasiado grande" }, 413);
    const contact = (body.contact ?? {}) as Obj;
    const name = str(contact.name, 60);
    const phone = cleanPhone(str(contact.phone, 30));
    if (!name || !phone) return json({ error: "Falta tu nombre o un teléfono válido" }, 400);
    const loc = (body.location ?? {}) as Obj;
    const comuna = str(body.comuna, 60);
    const place = approx(num(loc.lat), num(loc.lng)) ?? await geocodeComuna(comuna);
    if (!place) return json({ error: "No pude ubicar la comuna. Revisa el nombre o activa la ubicación." }, 400);
    const device = str(body.device, 128);
    if (device) {
      const open = await select<{ id: string }>("solicitudes", {
        dispositivo: `eq.${device}`, estado: "eq.abierta", expira: `gt.${new Date().toISOString()}`, select: "id",
      });
      if (open.length >= MAX_OPEN_PER_DEVICE) return json({ error: "Ya tienes 3 solicitudes abiertas. Cancela una o espera que terminen." }, 429);
    }
    const token = newToken();
    const row = await insert<{ id: string; expira: string }>("solicitudes", {
      token_hash: await sha256(token), dispositivo: device, vehiculo: vehicle, diagnostico: diagnosis,
      nota: str(body.note, 500), lat: place.lat, lng: place.lng, comuna, contacto: { nombre: name, telefono: phone },
    });
    if (!row) return json({ error: "No se pudo crear la solicitud" }, 502);
    return json({ id: row.id, token, expira: row.expira });
  }

  const id = str(body.id, 40);
  const token = str(body.token, 100);
  if (!/^[0-9a-f-]{36}$/i.test(id) || token.length < 20) return json({ error: "Solicitud inválida" }, 400);
  const h = await sha256(token);

  if (action === "offers") {
    const r = await rpc<Obj | null>("ofertas_solicitud", { p_id: id, p_token_hash: h });
    return r ? json(r) : json({ error: "No existe" }, 404);
  }
  if (action === "accept") {
    const offerId = str(body.offerId, 40);
    const ok = await rpc<boolean>("aceptar_cotizacion", { p_id: id, p_token_hash: h, p_cotizacion: offerId });
    if (ok !== true) return json({ error: "No se pudo aceptar (la solicitud ya no está abierta)" }, 409);
    const r = await rpc<Obj | null>("ofertas_solicitud", { p_id: id, p_token_hash: h });
    return json(r ?? { ok: true });
  }
  if (action === "cancel") {
    const ok = await rpc<boolean>("cancelar_solicitud", { p_id: id, p_token_hash: h });
    return json({ ok: ok === true });
  }
  return json({ error: "action debe ser create, offers, accept o cancel" }, 400);
}

serve(handler);
