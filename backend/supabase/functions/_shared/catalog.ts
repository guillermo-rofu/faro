// Catálogo oficial de homologación (tabla catalogo_vehiculos) y VIN aprendidos desde padrones.
import { rpc, select } from "./db.ts";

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
