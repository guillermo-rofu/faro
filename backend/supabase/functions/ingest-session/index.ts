// POST /functions/v1/ingest-session
// Guarda un resumen anónimo de la sesión de diagnóstico (solo con consentimiento explícito).
// Es el dataset propio que, cruzado con cotizaciones y reparaciones confirmadas, entrenará el modelo.
import { insert, upsert } from "../_shared/db.ts";
import { json, num, parseVehicle, readJson, serve, str, authorized } from "../_shared/util.ts";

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
