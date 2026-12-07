// POST /functions/v1/vehicle-catalog
//   { "action": "search",  "make": "MITSUBISHI", "text": "MONTERO 3.2 DID 4X4", "year": 2015 }
//     → versiones candidatas del catálogo oficial de homologación (la app muestra 1 a 3 para elegir)
//   { "action": "confirm", "vinPattern": "JMBMYV88WFJ", "catalogoId": 9912, "year": 2015, "voter": "<hash>" }
//     → registra un "voto": este patrón de VIN corresponde a esa versión. Con ≥2 padrones y ≥75 % de acuerdo
//       el patrón queda confirmado y el próximo auto igual se identifica solo.
// Privacidad: solo viajan los 11 primeros caracteres del VIN (modelo y planta), nunca el número de serie.
import { catalogById, patternStatus, searchCatalog } from "../_shared/catalog.ts";
import { rpc } from "../_shared/db.ts";
import { authorized, json, num, readJson, serve, str } from "../_shared/util.ts";

const PATTERN_RE = /^[A-HJ-NPR-Z0-9]{11}$/;

export async function handler(req: Request): Promise<Response> {
  if (!authorized(req)) return json({ error: "No autorizado" }, 401);
  const body = await readJson(req);
  if (!body) return json({ error: "POST con JSON requerido" }, 400);
  const action = str(body.action, 20);

  if (action === "search") {
    const make = str(body.make, 40);
    const text = str(body.text, 120);
    if (!text && !make) return json({ error: "Falta marca o modelo" }, 400);
    const y = num(body.year);
    const year = y && y > 1950 && y < 2100 ? Math.round(y) : null;
    const limit = Math.max(1, Math.min(num(body.limit) ?? 6, 15));
    const candidates = await searchCatalog(make, text, year, limit);
    return json({ candidates });
  }

  if (action === "confirm") {
    const pattern = str(body.vinPattern ?? body.vin, 17).toUpperCase().slice(0, 11);
    if (!PATTERN_RE.test(pattern)) return json({ error: "Patrón de VIN inválido" }, 400);
    const id = num(body.catalogoId);
    if (!id || id < 1) return json({ error: "Falta la versión del catálogo" }, 400);
    const row = await catalogById(Math.round(id));
    if (!row) return json({ error: "Esa versión no existe en el catálogo" }, 404);
    const y = num(body.year);
    const source = str(body.source, 12) === "usuario" ? "usuario" : "padron";
    // identificador anónimo de la instalación (hash): un voto por teléfono y patrón
    const voter = str(body.voter, 128).toLowerCase();
    if (!/^[0-9a-f]{16,128}$/.test(voter)) return json({ error: "Falta el identificador del teléfono" }, 400);
    const ok = await rpc("votar_vin_patron", {
      p_pattern: pattern, p_catalogo_id: row.id, p_marca: row.marca, p_modelo: row.modelo_familia,
      p_anio: y && y > 1950 && y < 2100 ? Math.round(y) : null, p_fuente: source, p_votante: voter,
    });
    if (ok === null) return json({ error: "No se pudo registrar" }, 502);
    const status = await patternStatus(pattern);
    return json({ ok: true, votes: status?.votos ?? 1, total: status?.total ?? 1, confirmed: status?.confirmado ?? false });
  }

  return json({ error: "action debe ser search o confirm" }, 400);
}

serve(handler);
