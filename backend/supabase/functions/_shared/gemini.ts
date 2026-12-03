// Llamada a Gemini (Google AI) con búsqueda en Google opcional para fundamentar precios en datos actuales.
// La API key vive SOLO aquí (secreto del servidor); nunca en la app.
import { env } from "./util.ts";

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
