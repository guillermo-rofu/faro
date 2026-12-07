// Faro · Edge Function "estimate-price" en un solo archivo (generado por backend/tools/bundle.py).
// Pégalo completo en Supabase → Edge Functions → estimate-price → Code, y presiona Deploy.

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

// ---------- estimate-price ----------
// POST /functions/v1/estimate-price
// Precio de reparaciones para un vehículo concreto. Jerarquía de fuentes:
//   1) Cotizaciones reales de talleres (≥3 en 180 días)  → source "quotes"
//   2) Caché de Gemini vigente (30 días)                   → source "ai" (cached=true)
//   3) Gemini con búsqueda web (una sola llamada por lote) → source "ai"
//   4) Referencia local enviada por la app                 → source "reference"
// Así cada combinación modelo+reparación se consulta a Gemini como máximo una vez al mes.



interface RepairReq { key: string; name: string; refMin: number; refMax: number }

/** Un repuesto publicado en una tienda chilena. verified = la tienda aparece entre las páginas que visitó la búsqueda. */
export interface PartOffer {
  name: string;
  brand: string;
  partNumber: string;
  priceClp: number;
  store: string;
  url: string;
  verified: boolean;
}

export interface PriceOut {
  key: string;
  minClp: number;
  maxClp: number;
  laborHours: number | null;
  parts: PartOffer[];
  source: "quotes" | "ai" | "reference";
  confidence: string;
  notes: string;
  sources: string[];
  cached: boolean;
}

const MAX_REPAIRS = 10;

export function cacheKey(v: Vehicle, repairKey: string, region: string): string {
  return [norm(v.make), norm(v.model), v.year ?? "", repairKey, norm(region)].join("|");
}

/** Acepta la estimación de la IA solo si es coherente con la referencia (evita alucinaciones extremas). */
export function sane(min: number, max: number, ref: RepairReq): boolean {
  if (!(min > 0) || !(max >= min)) return false;
  if (max > 30_000_000) return false;
  if (ref.refMin > 0 && min < ref.refMin * 0.2) return false;
  if (ref.refMax > 0 && max > ref.refMax * 5) return false;
  return true;
}

export function buildPrompt(v: Vehicle, region: string, repairs: RepairReq[]): string {
  const list = repairs.map((r) => `- ${r.key}: ${r.name}`).join("\n");
  return `Eres un experto en posventa automotriz en Chile. Estima el costo TOTAL (repuesto + mano de obra) en pesos chilenos (CLP), con IVA, de cada reparación para este vehículo en un taller mecánico independiente de ${region}, Chile, a precios actuales.

Vehículo: ${describeVehicle(v)}

Reparaciones:
${list}

Reglas:
- Usa precios de repuestos que se vendan en Chile (alternativo de buena calidad como mínimo, original como máximo).
- Considera las horas de mano de obra típicas para ESTE modelo y motor.
- Si no tienes información suficiente, da un rango amplio y confidence "baja".
- Busca además el REPUESTO PRINCIPAL de cada reparación para este modelo y motor en tiendas de repuestos chilenas
  y marketplaces de Chile (por ejemplo Mercado Libre Chile y tiendas de repuestos con venta online).
  Entrega hasta 3 ofertas por reparación con: nombre del producto, marca, número de parte (OEM o del fabricante, si aparece),
  precio en CLP tal como está publicado, nombre de la tienda y URL de la página del producto.
- SOLO incluye ofertas que viste en la búsqueda. NUNCA inventes URLs, precios ni números de parte; si no encuentras, deja "parts" vacío.
  Las reparaciones que son solo servicio o diagnóstico van con "parts": [].
- Responde SOLO con JSON, sin texto adicional, con esta forma exacta:
{"prices":[{"key":"<clave>","min_clp":0,"max_clp":0,"parts_min_clp":0,"parts_max_clp":0,"labor_hours":0,"confidence":"alta|media|baja","notes":"<máx 120 caracteres>","parts":[{"name":"","brand":"","part_number":"","price_clp":0,"store":"","url":""}]}]}`;
}

function hostOf(url: string): string {
  try {
    return new URL(url).hostname.replace(/^www\./, "").toLowerCase();
  } catch {
    return "";
  }
}

/**
 * Valida las ofertas de repuestos que propone Gemini: URL https real, precio coherente con la referencia,
 * y marca "verified" solo si la tienda está entre las páginas que la búsqueda de Google efectivamente visitó.
 */
export function parseOffers(raw: unknown, ref: RepairReq, sourceTitles: string[]): PartOffer[] {
  if (!Array.isArray(raw)) return [];
  const seen = sourceTitles.map((t) => t.toLowerCase().replace(/^www\./, ""));
  const out: PartOffer[] = [];
  for (const r of raw) {
    const o = (r ?? {}) as Record<string, unknown>;
    const name = str(o.name, 120);
    const price = num(o.price_clp) ?? 0;
    let url = str(o.url, 400);
    if (!/^https:\/\/[^\s]+$/i.test(url)) url = "";
    const host = hostOf(url);
    const store = str(o.store, 60) || host;
    if (!name || !store || !(price >= 1000) || price > 20_000_000) continue;
    if (ref.refMax > 0 && price > ref.refMax * 5) continue;
    const storeKey = store.toLowerCase().replace(/[^a-z0-9]/g, "");
    const verified = seen.some((t) => {
      const tKey = t.split(".")[0].replace(/[^a-z0-9]/g, "");
      const hostMatch = host !== "" && (host === t || host.endsWith("." + t) || t.endsWith("." + host) || t === host);
      return hostMatch || (tKey.length >= 4 && storeKey.includes(tKey));
    });
    out.push({ name, brand: str(o.brand, 40), partNumber: str(o.part_number, 40), priceClp: clp(price), store, url, verified });
    if (out.length >= 3) break;
  }
  return out.sort((a, b) => Number(b.verified) - Number(a.verified) || a.priceClp - b.priceClp);
}

export async function handler(req: Request): Promise<Response> {
  if (!authorized(req)) return json({ error: "No autorizado" }, 401);
  const body = await readJson(req);
  if (!body) return json({ error: "POST con JSON requerido" }, 400);
  const vehicle = parseVehicle(body.vehicle);
  if (!vehicle) return json({ error: "vehicle.make requerido" }, 400);
  const region = str(body.region, 40) || "Santiago";
  const repairs: RepairReq[] = (Array.isArray(body.repairs) ? body.repairs : [])
    .map((r: unknown) => {
      const o = (r ?? {}) as Record<string, unknown>;
      return { key: str(o.key, 40), name: str(o.name, 120), refMin: num(o.refMin) ?? 0, refMax: num(o.refMax) ?? 0 };
    })
    .filter((r: RepairReq) => /^[a-z0-9_]+$/.test(r.key) && r.name)
    .slice(0, MAX_REPAIRS);
  if (repairs.length === 0) return json({ error: "repairs vacío" }, 400);

  const out = new Map<string, PriceOut>();
  const keys = repairs.map((r) => r.key);

  // 1) Cotizaciones reales
  const observed = await select<{ repair_key: string; n: number; p20_clp: number; p80_clp: number }>("price_observations", {
    make: `eq.${norm(vehicle.make)}`, model: `eq.${norm(vehicle.model)}`, region: `eq.${region}`,
    repair_key: `in.${inList(keys)}`, n: "gte.3",
  });
  for (const o of observed) {
    out.set(o.repair_key, {
      key: o.repair_key, minClp: clp(o.p20_clp), maxClp: clp(o.p80_clp), laborHours: null, parts: [], source: "quotes",
      confidence: o.n >= 10 ? "alta" : "media", notes: `${o.n} cotizaciones reales`, sources: [], cached: true,
    });
  }

  // 2) Caché vigente
  const pending1 = repairs.filter((r) => !out.has(r.key));
  if (pending1.length > 0) {
    const cached = await select<{ repair_key: string; min_clp: number; max_clp: number; labor_hours: number | null; parts: PartOffer[] | null; confidence: string; notes: string; sources: string[] }>(
      "price_cache",
      { cache_key: `in.${inList(pending1.map((r) => cacheKey(vehicle, r.key, region)))}`, expires_at: `gt.${new Date().toISOString()}` },
    );
    for (const c of cached) {
      out.set(c.repair_key, {
        key: c.repair_key, minClp: c.min_clp, maxClp: c.max_clp, laborHours: c.labor_hours ?? null, parts: c.parts ?? [], source: "ai",
        confidence: c.confidence ?? "media", notes: c.notes ?? "", sources: c.sources ?? [], cached: true,
      });
    }
  }

  // 3) Gemini para lo que falte (una sola llamada)
  const pending2 = repairs.filter((r) => !out.has(r.key));
  let llmModel: string | null = null;
  if (pending2.length > 0) {
    const res = await askGemini(buildPrompt(vehicle, region, pending2));
    const parsed = res ? extractJson(res.text) : null;
    const items = Array.isArray(parsed?.prices) ? (parsed!.prices as Record<string, unknown>[]) : [];
    const rows: unknown[] = [];
    for (const r of pending2) {
      const it = items.find((i) => str(i.key, 40) === r.key);
      if (!it || !res) continue;
      const min = num(it.min_clp) ?? 0;
      const max = num(it.max_clp) ?? 0;
      if (!sane(min, max, r)) continue;
      const p: PriceOut = {
        key: r.key, minClp: clp(min), maxClp: clp(max), laborHours: num(it.labor_hours),
        // Sin búsqueda web las "ofertas" serían inventadas: no se muestran
        parts: res.grounded ? parseOffers(it.parts, r, res.sourceTitles) : [], source: "ai",
        confidence: str(it.confidence, 10) || "media", notes: str(it.notes, 160), sources: res.sources, cached: false,
      };
      out.set(r.key, p);
      rows.push({
        cache_key: cacheKey(vehicle, r.key, region), make: norm(vehicle.make), model: norm(vehicle.model), year: vehicle.year,
        repair_key: r.key, region, min_clp: p.minClp, max_clp: p.maxClp,
        parts_min_clp: num(it.parts_min_clp), parts_max_clp: num(it.parts_max_clp), labor_hours: num(it.labor_hours),
        confidence: p.confidence, notes: p.notes, sources: p.sources, parts: p.parts, llm_model: res.model,
        created_at: new Date().toISOString(), expires_at: new Date(Date.now() + 30 * 86_400_000).toISOString(),
      });
      llmModel = res.model;
    }
    await upsert("price_cache", rows, "cache_key");
  }

  // 4) Referencia local
  for (const r of repairs) {
    if (!out.has(r.key)) {
      out.set(r.key, {
        key: r.key, minClp: clp(r.refMin), maxClp: clp(r.refMax), laborHours: null, parts: [], source: "reference",
        confidence: "baja", notes: "Referencia local (sin datos de mercado aún)", sources: [], cached: false,
      });
    }
  }
  return json({ prices: repairs.map((r) => out.get(r.key)), llmModel: llmModel ?? geminiConfig().model, aiStatus: lastGeminiError || "ok" });
}

serve(handler);
