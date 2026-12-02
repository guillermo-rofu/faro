// Faro · Edge Function "ingest-session" en un solo archivo (generado por backend/tools/bundle.py).
// Pégalo completo en Supabase → Edge Functions → ingest-session → Code, y presiona Deploy.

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
  /** Títulos de las páginas consultadas por la búsqueda (normalmente el dominio, p.ej. "autoplanet.cl"). */
  sourceTitles: string[];
  model: string;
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

export async function askGemini(prompt: string, timeoutMs = 45_000): Promise<GeminiResult | null> {
  const cfg = geminiConfig();
  lastGeminiError = "";
  if (!cfg.apiKey) {
    lastGeminiError = "falta GEMINI_API_KEY en los secretos de Supabase";
    return null;
  }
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
      const detail = (await res.text()).slice(0, 300);
      console.error("Gemini HTTP", res.status, detail);
      lastGeminiError = `Gemini respondió HTTP ${res.status}` + (res.status === 400 || res.status === 403 ? " (revisa la API key)" : res.status === 429 ? " (cuota agotada por hoy)" : "");
      return null;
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
    if (!text) lastGeminiError = "Gemini no devolvió texto";
    return text ? { text, sources, sourceTitles, model: cfg.model } : null;
  } catch (e) {
    console.error("Gemini error", String(e));
    lastGeminiError = String(e).includes("abort") ? "Gemini tardó demasiado" : "error de red con Gemini";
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

// ---------- ingest-session ----------
// POST /functions/v1/ingest-session
// Guarda un resumen anónimo de la sesión de diagnóstico (solo con consentimiento explícito).
// Es el dataset propio que, cruzado con cotizaciones y reparaciones confirmadas, entrenará el modelo.


const MAX_JSON = 40_000;

function strArray(v: unknown, max = 30): string[] {
  return Array.isArray(v) ? v.map((x) => str(x, 8)).filter((x) => /^[PCBU][0-9A-F]{4}$/.test(x)).slice(0, max) : [];
}

export async function handler(req: Request): Promise<Response> {
  if (!authorized(req)) return json({ error: "No autorizado" }, 401);
  const body = await readJson(req);
  if (!body) return json({ error: "POST con JSON requerido" }, 400);
  if (body.consent !== true) return json({ error: "Se requiere consentimiento explícito" }, 403);
  const vinHash = str(body.vinHash, 64);
  if (!/^[a-f0-9]{64}$/.test(vinHash)) return json({ error: "vinHash inválido" }, 400);
  const v = parseVehicle(body.vehicle);
  if (!v) return json({ error: "vehicle requerido" }, 400);
  const s = (body.session ?? {}) as Record<string, unknown>;
  const findings = Array.isArray(s.findings) ? s.findings.slice(0, 50) : [];
  const sensorStats = s.sensorStats && typeof s.sensorStats === "object" ? s.sensorStats : {};
  if (JSON.stringify(findings).length + JSON.stringify(sensorStats).length > MAX_JSON) {
    return json({ error: "payload demasiado grande" }, 413);
  }

  const veh = await upsert<{ id: string }>("vehicles", [{
    vin_hash: vinHash, make: v.make.toLowerCase(), model: v.model.toLowerCase(), year: v.year,
    fuel: v.fuel, displacement_l: v.displacementL, aspiration: v.aspiration,
  }], "vin_hash", true);
  const vehicleId = veh[0]?.id;
  if (!vehicleId) return json({ error: "No se pudo registrar el vehículo" }, 502);

  const odo = num(s.odometerKm);
  const session = await insert<{ id: string }>("diagnostic_sessions", {
    vehicle_id: vehicleId,
    odometer_km: odo !== null && odo >= 0 && odo < 2_000_000 ? Math.round(odo) : null,
    odometer_source: ["ecu", "dashboard"].includes(str(s.odometerSource, 12)) ? str(s.odometerSource, 12) : "unknown",
    health_score: num(s.healthScore),
    confidence: str(s.confidence, 10),
    dtcs_stored: strArray(s.dtcsStored),
    dtcs_pending: strArray(s.dtcsPending),
    findings,
    sensor_stats: sensorStats,
    sample_count: num(s.sampleCount),
    app_version: str(s.appVersion, 20),
  });
  return session ? json({ ok: true, sessionId: session.id }) : json({ error: "No se pudo guardar la sesión" }, 502);
}

serve(handler);
