// POST /functions/v1/solicitudes  — lado de la app (dueño del auto, sin cuenta)
//   { "action": "create", vehicle, diagnosis, note, contact:{name,phone}, location:{lat,lng} | comuna, device }
//       → { id, token, expira }   (el token solo lo guarda el teléfono: con él se ven ofertas y se acepta)
//   { "action": "offers", id, token }            → ofertas de los talleres (sin contacto hasta aceptar)
//   { "action": "accept", id, token, offerId }   → adjudica; se revelan los contactos a ambas partes
//   { "action": "cancel", id, token }
// Privacidad: nunca viaja el VIN; la ubicación se redondea a ~1 km; el nombre y teléfono del cliente quedan ocultos
// para los talleres hasta que el cliente acepta una oferta.
import { insert, rpc, select } from "../_shared/db.ts";
import { authorized, json, num, readJson, serve, str } from "../_shared/util.ts";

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
