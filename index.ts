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

// ---------- _shared/gemini.ts ----------
// Llamada a Gemini (Google AI) con búsqueda en Google opcional para fundamentar precios en datos actuales.
// La API key vive SOLO aquí (secreto del servidor); nunca en la app.

export interface GeminiResult {
  text: string;
  sources: string[];
  model: string;
}

export function geminiConfig() {
  return {
    apiKey: env("GEMINI_API_KEY"),
    // gemini-2.5-flash: plan gratuito con búsqueda de Google (500 consultas/día). Cambiable sin recompilar.
    model: env("GEMINI_MODEL", "gemini-2.5-flash"),
    grounding: env("GEMINI_GROUNDING", "true") !== "false",
  };
}

export async function askGemini(prompt: string, timeoutMs = 45_000): Promise<GeminiResult | null> {
  const cfg = geminiConfig();
  if (!cfg.apiKey) return null;
  const body: Record<string, unknown> = {
    contents: [{ role: "user", parts: [{ text: prompt }] }],
    generationConfig: { temperature: 0.2 },
  };
  if (cfg.grounding) {
    body.tools = [{ google_search: {} }];
  } else {
    (body.generationConfig as Record<string, unknown>).responseMimeType = "application/json";
  }
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(cfg.model)}:generateContent`,
      {
        method: "POST",
        headers: { "content-type": "application/json", "x-goog-api-key": cfg.apiKey },
        body: JSON.stringify(body),
        signal: ctrl.signal,
      },
    );
    if (!res.ok) {
      console.error("Gemini HTTP", res.status, (await res.text()).slice(0, 300));
      return null;
    }
    // deno-lint-ignore no-explicit-any
    const data: any = await res.json();
    const cand = data?.candidates?.[0];
    // deno-lint-ignore no-explicit-any
    const text = (cand?.content?.parts ?? []).map((p: any) => p?.text ?? "").join("");
    const sources: string[] = (cand?.groundingMetadata?.groundingChunks ?? [])
      // deno-lint-ignore no-explicit-any
      .map((c: any) => c?.web?.uri)
      .filter((u: unknown): u is string => typeof u === "string")
      .slice(0, 8);
    return text ? { text, sources, model: cfg.model } : null;
  } catch (e) {
    console.error("Gemini error", String(e));
    return null;
  } finally {
    clearTimeout(timer);
  }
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

// ---------- estimate-price ----------
// POST /functions/v1/estimate-price
// Precio de reparaciones para un vehículo concreto. Jerarquía de fuentes:
//   1) Cotizaciones reales de talleres (≥3 en 180 días)  → source "quotes"
//   2) Caché de Gemini vigente (30 días)                   → source "ai" (cached=true)
//   3) Gemini con búsqueda web (una sola llamada por lote) → source "ai"
//   4) Referencia local enviada por la app                 → source "reference"
// Así cada combinación modelo+reparación se consulta a Gemini como máximo una vez al mes.



interface RepairReq { key: string; name: string; refMin: number; refMax: number }

export interface PriceOut {
  key: string;
  minClp: number;
  maxClp: number;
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
- Responde SOLO con JSON, sin texto adicional, con esta forma exacta:
{"prices":[{"key":"<clave>","min_clp":0,"max_clp":0,"parts_min_clp":0,"parts_max_clp":0,"labor_hours":0,"confidence":"alta|media|baja","notes":"<máx 120 caracteres>"}]}`;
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
      key: o.repair_key, minClp: clp(o.p20_clp), maxClp: clp(o.p80_clp), source: "quotes",
      confidence: o.n >= 10 ? "alta" : "media", notes: `${o.n} cotizaciones reales`, sources: [], cached: true,
    });
  }

  // 2) Caché vigente
  const pending1 = repairs.filter((r) => !out.has(r.key));
  if (pending1.length > 0) {
    const cached = await select<{ repair_key: string; min_clp: number; max_clp: number; confidence: string; notes: string; sources: string[] }>(
      "price_cache",
      { cache_key: `in.${inList(pending1.map((r) => cacheKey(vehicle, r.key, region)))}`, expires_at: `gt.${new Date().toISOString()}` },
    );
    for (const c of cached) {
      out.set(c.repair_key, {
        key: c.repair_key, minClp: c.min_clp, maxClp: c.max_clp, source: "ai",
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
        key: r.key, minClp: clp(min), maxClp: clp(max), source: "ai",
        confidence: str(it.confidence, 10) || "media", notes: str(it.notes, 160), sources: res.sources, cached: false,
      };
      out.set(r.key, p);
      rows.push({
        cache_key: cacheKey(vehicle, r.key, region), make: norm(vehicle.make), model: norm(vehicle.model), year: vehicle.year,
        repair_key: r.key, region, min_clp: p.minClp, max_clp: p.maxClp,
        parts_min_clp: num(it.parts_min_clp), parts_max_clp: num(it.parts_max_clp), labor_hours: num(it.labor_hours),
        confidence: p.confidence, notes: p.notes, sources: p.sources, llm_model: res.model,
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
        key: r.key, minClp: clp(r.refMin), maxClp: clp(r.refMax), source: "reference",
        confidence: "baja", notes: "Referencia local (sin datos de mercado aún)", sources: [], cached: false,
      });
    }
  }
  return json({ prices: repairs.map((r) => out.get(r.key)), llmModel: llmModel ?? geminiConfig().model });
}

serve(handler);
