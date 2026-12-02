// POST /functions/v1/estimate-price
// Precio de reparaciones para un vehículo concreto. Jerarquía de fuentes:
//   1) Cotizaciones reales de talleres (≥3 en 180 días)  → source "quotes"
//   2) Caché de Gemini vigente (30 días)                   → source "ai" (cached=true)
//   3) Gemini con búsqueda web (una sola llamada por lote) → source "ai"
//   4) Referencia local enviada por la app                 → source "reference"
// Así cada combinación modelo+reparación se consulta a Gemini como máximo una vez al mes.
import { askGemini, extractJson, geminiConfig, lastGeminiError } from "../_shared/gemini.ts";
import { inList, select, upsert } from "../_shared/db.ts";
import { clp, describeVehicle, json, norm, num, parseVehicle, readJson, serve, str, type Vehicle, authorized } from "../_shared/util.ts";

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
