// POST /functions/v1/expert-diagnosis
// "Mecánico experto": Gemini interpreta el CONJUNTO de datos de la sesión (sensores por condición de manejo,
// códigos, autodiagnósticos del auto, pruebas guiadas y lo que ya detectó el motor de reglas del teléfono)
// como lo haría un maestro mecánico con experiencia en todas las marcas. Funciona aunque no haya códigos de falla.
// Se llama solo cuando la persona lo pide (costo 0 en el plan gratis de Gemini).
// Privacidad: viaja marca/modelo/año/motor/km y números de sensores. Nunca el VIN ni datos personales.
import { askGemini, extractJson, lastGeminiError } from "../_shared/gemini.ts";
import { authorized, describeVehicle, json, num, parseVehicle, readJson, serve, str, type Vehicle } from "../_shared/util.ts";

/** Reparaciones que la app sabe cotizar (mismas claves que RepairCatalog.kt). */
export const REPAIR_KEYS = [
  "abs_sensor", "air_filter", "alternator", "battery", "boost_leak", "brake_discs", "brake_fluid", "brake_pads", "cabin_filter",
  "cam_sensor", "carbon_cleaning", "catalytic_converter", "clutch", "coolant_flush", "coolant_leak", "crank_sensor", "dpf_service", "exhaust_temp_sensor",
  "drive_belt", "ect_sensor", "ecu_repair", "egr_valve", "electrical_diag", "evap_leak", "evap_purge_valve", "exhaust_leak",
  "fuel_filter", "fuel_pressure_regulator", "fuel_pump", "gas_cap", "general_diag", "glow_plugs", "head_gasket", "iac_valve",
  "iat_sensor", "ignition_coil", "injector_cleaning", "injector_replace", "intake_gasket", "knock_sensor", "low_compression",
  "maf_clean", "maf_replace", "map_sensor", "o2_downstream", "o2_upstream", "oil_change", "pcv_valve", "radiator", "radiator_fan",
  "spark_plugs", "speed_sensor", "suspension", "thermostat", "throttle_body", "throttle_body_clean", "timing_belt_kit",
  "timing_chain", "tires", "transmission_diag", "transmission_service", "turbo_actuator", "turbo_replace", "vacuum_leak",
  "voltage_regulator", "vvt_solenoid", "water_pump", "wiring_repair",
];
const GUIDED = ["battery", "cranking", "charging", "pedal", "o2", "vacuum", "rail"];
const SYSTEMS = ["ENGINE", "COOLING", "ELECTRICAL", "EMISSIONS", "DIESEL_TURBO", "TRANSMISSION", "OTHER"];
/** Nombres de versiones anteriores de la app que se traducen a los sistemas actuales. */
const LEGACY_SYSTEMS: Record<string, string> = { FUEL_AIR: "ENGINE" };
const VERDICTS = ["confirma", "descarta", "duda"] as const;
const SEVERITIES = ["INFO", "WATCH", "WARNING", "CRITICAL"];
const URGENCY = ["ahora", "pronto", "programar", "monitorear"];

export interface Hypothesis {
  title: string; system: string; probability: number; severity: string; urgency: string;
  evidence: string[]; against: string[]; confirm: string[]; repairKeys: string[];
}
export interface ExpertOpinion {
  summary: string; overall: "bueno" | "regular" | "malo"; confidence: "alta" | "media" | "baja";
  hypotheses: Hypothesis[]; normalForModel: string[]; checks: string[]; suggestedTests: string[]; dataGaps: string[];
  model: string;
  patternReview: PatternReview[];
  story: Story | null;
}
export interface PatternReview { id: string; verdict: (typeof VERDICTS)[number]; reason: string }

type Obj = Record<string, unknown>;
const arr = (v: unknown): unknown[] => (Array.isArray(v) ? v : []);
const strs = (v: unknown, max: number, len = 160): string[] => arr(v).map((x) => str(x, len)).filter((x) => x.length > 0).slice(0, max);
const fmt = (x: unknown): string => {
  const n = num(x);
  if (n === null) return "–";
  return Math.abs(n) >= 100 ? n.toFixed(0) : Math.abs(n) >= 10 ? n.toFixed(1) : n.toFixed(2);
};

/** Tabla compacta de sensores por condición de manejo (lo que un mecánico mira en la pantalla del scanner). */
export function sensorTable(conditions: unknown): string {
  const out: string[] = [];
  for (const [cond, sensors] of Object.entries((conditions ?? {}) as Obj).slice(0, 6)) {
    const rows = Object.entries((sensors ?? {}) as Obj).slice(0, 45).map(([name, st]) => {
      const s = (st ?? {}) as Obj;
      return `  ${str(name, 40)} [${str(s.unit, 8)}]: prom ${fmt(s.mean)} · mín ${fmt(s.min)} · máx ${fmt(s.max)} · desv ${fmt(s.sd)} (n=${Math.round(num(s.n) ?? 0)})`;
    });
    if (rows.length) out.push(`${str(cond, 30)}:\n${rows.join("\n")}`);
  }
  return out.join("\n");
}

export function buildPrompt(v: Vehicle, km: number | null, s: Obj): string {
  const dtc = (s.dtcs ?? {}) as Obj;
  const mon = (s.monitors ?? {}) as Obj;
  const tests = arr(s.selfTests).slice(0, 40).map((t) => {
    const o = (t ?? {}) as Obj;
    return `  ${o.passed === false ? "REPROBADA" : "ok"} · ${str(o.component, 60)} / ${str(o.test, 50)}: ${fmt(o.value)} ${str(o.unit, 8)} (límites ${fmt(o.min)}–${fmt(o.max)})`;
  });
  const guided = arr(s.guided).slice(0, 8).map((g) => {
    const o = (g ?? {}) as Obj;
    return `  ${str(o.test, 30)}: ${str(o.level, 15)} — ${str(o.headline, 100)}. ${strs(o.details, 3, 200).join(" ")}`;
  });
  const modules = arr(s.modules).slice(0, 20).map((m) => {
    const o = (m ?? {}) as Obj;
    const codes = arr(o.dtcs).slice(0, 10).map((d) => {
      const x = (d ?? {}) as Obj;
      const detail = str(x.detail, 300);
      return `${str(x.code, 12)} (${str(x.status, 15)}: ${str(x.description, 120)}${detail ? ` — ${detail}` : ""})`;
    });
    return `  ${str(o.name, 60)} [${str(o.address, 6)}]: ${codes.length ? codes.join("; ") : "sin códigos"}`;
  });
  const symptoms = strs(s.symptoms, 10, 80);
  const brandData = strs(s.brandData, 30, 120);
  const brandFindings = strs(s.brandFindings, 8, 300);
  const symptomsText = str(s.symptomsText, 600);
  const local = arr(s.localFindings).slice(0, 14).map((f) => {
    const o = (f ?? {}) as Obj;
    const id = str(o.id, 40);
    const kind = str(o.kind, 12);
    return `  ${id ? `(${id}) ` : ""}[${str(o.severity, 10)}${kind && kind !== "RULE" ? ` · ${kind}` : ""}] ${str(o.title, 100)}: ${strs(o.evidence, 4, 200).join(" ")}`;
  });
  const health = (s.health ?? null) as Obj | null;
  const systems = arr(health?.systems).slice(0, 6).map((x) => {
    const o = (x ?? {}) as Obj;
    const score = num(o.score);
    return `  ${str(o.label, 30) || str(o.system, 20)}: ${score === null ? "sin datos suficientes" : `${Math.round(score)}/100`} — ${str(o.reason, 140)}`;
  });
  return `Eres un maestro mecánico con 30 años de experiencia en todas las marcas (europeas, japonesas, coreanas, americanas, chinas), motores bencineros, diésel common rail, turbo e híbridos. Lees datos en vivo de un scanner OBD2 como lo hace un especialista en diagnóstico: cruzas sensores entre sí y con la condición de manejo, y detectas fallas ANTES de que el auto encienda el check engine.

AUTO: ${describeVehicle(v)}${km ? ` · ${Math.round(km)} km` : ""}
Sesión: ${fmt(s.runMinutes)} min con el motor en marcha · ${Math.round(num(s.samples) ?? 0)} lecturas · protocolo ${str(s.protocol, 40) || "?"}

SENSORES POR CONDICIÓN (prom/mín/máx/desviación):
${sensorTable(s.conditions) || "  (sin datos)"}

CÓDIGOS: guardados ${strs(dtc.stored, 20, 8).join(", ") || "ninguno"} · pendientes ${strs(dtc.pending, 20, 8).join(", ") || "ninguno"} · permanentes ${strs(dtc.permanent, 20, 8).join(", ") || "ninguno"}
Check engine: ${mon.milOn === true ? "ENCENDIDO" : "apagado"} · autodiagnósticos incompletos: ${fmt(mon.incomplete)} de ${fmt(mon.available)}
${tests.length ? `AUTODIAGNÓSTICO DE LA ECU (modo 06):\n${tests.join("\n")}` : "AUTODIAGNÓSTICO DE LA ECU: no disponible"}
${brandData.length ? `DATOS PROPIOS DE LA MARCA (comandos de fábrica leídos con OBDb; experimentales: si un valor no calza con el resto, ignóralo):\n${brandData.map((x) => "  " + x).join("\n")}\n` : ""}${brandFindings.length ? `CONCLUSIONES DE FARO CON ESOS DATOS: ${brandFindings.join(" | ")}\n` : ""}${str(s.gatewayList, 500) ? `LISTA DE INSTALACIÓN DEL GATEWAY (grupo VW): ${str(s.gatewayList, 500)} (módulos codificados que no responden = problema de comunicación: fusible, conector o módulo)\n` : ""}${str(s.moduleVinCheck, 400) ? `IDENTIDAD DE LOS MÓDULOS: ${str(s.moduleVinCheck, 400)} (no es una falla mecánica; menciónalo en "others" y, si es el tablero, sugiere verificar el kilometraje)\n` : ""}${modules.length ? `OTROS MÓDULOS DEL AUTO (escaneo UDS/KWP; B = carrocería, C = chasis, U = red, el sufijo es el tipo de falla):\n${modules.join("\n")}` : "OTROS MÓDULOS: no se escanearon"}
${symptomsText ? `EL DUEÑO LO DESCRIBE ASÍ: """${symptomsText}"""
` : ""}${symptoms.length ? `SÍNTOMAS QUE NOTA EL DUEÑO: ${symptoms.join("; ")}. Para cada uno, di si los datos lo explican (y con qué), si no lo muestran, o qué revisar fuera del escáner (ruidos mecánicos, frenos, suspensión). Inclúyelos en "story".` : "SÍNTOMAS QUE NOTA EL DUEÑO: no informó ninguno"}
${guided.length ? `PRUEBAS GUIADAS HECHAS:\n${guided.join("\n")}` : "PRUEBAS GUIADAS: ninguna"}
${local.length ? `LO QUE YA DETECTÓ EL TELÉFONO (reglas, PATTERN = patrón cruzado, TREND = tendencia entre sesiones, SELF_TEST = modo 06, CODE = código):\n${local.join("\n")}` : "MOTOR DE REGLAS Y PATRONES: sin hallazgos"}
${health ? `PUNTAJE INTEGRAL DEL TELÉFONO: ${Math.round(num(health.score) ?? 0)}/100 — ${str(health.explanation, 200)}${str(health.coverage, 80) ? ` (cobertura: ${str(health.coverage, 80)})` : ""}\n${systems.join("\n")}` : ""}

CÓMO RAZONAR:
- Cruza datos: correcciones de mezcla en ralentí vs crucero, MAF vs cilindrada y rpm, MAP/vacío, sondas O2 antes y después del catalizador, temperatura de refrigerante vs tiempo de marcha, voltaje con y sin carga, presión de riel y turbo comandada vs real, EGR, avance de encendido, etc.
- Usa lo que sabes de ESTE modelo y motor: fallas típicas por kilometraje, boletines técnicos, valores normales propios de la marca (p.ej. carga inteligente del alternador, ralentí alto de fábrica, termostatos de 82 °C).
- Si algo parece raro pero es normal para este modelo, dilo en "normal_for_model" y NO lo pongas como falla.
- No inventes lecturas que no están arriba. Si faltan datos para concluir, dilo en "data_gaps" y baja la probabilidad.
- Probabilidades calibradas (0 a 1): no infles. Si el auto está sano, dilo; está bien devolver 0 hipótesis.
- "confirm": pruebas concretas que haría un mecánico (con valores esperados) para confirmar o descartar.
- "repair_keys": SOLO de esta lista: ${REPAIR_KEYS.join(", ")}.
- "suggested_tests": SOLO de esta lista (pruebas guiadas de la app): ${GUIDED.join(", ")}.
- Revisa cada hallazgo marcado PATTERN, TREND o SELF_TEST (los que tienen id entre paréntesis): en "pattern_review" di si lo "confirma", lo "descarta" (falsa alarma, explica por qué con los datos) o tienes "duda". La nota la calcula el teléfono; tú no la cambias, la comentas.
- Español de Chile, claro, sin jerga innecesaria; frases cortas.
- "story" es para el DUEÑO, que no sabe nada de mecánica: cuéntale como un mecánico de confianza a un amigo, en 5 partes. Cero siglas (nada de MAF, EGR, O2, DTC, PID, ECU, MPa, LTFT) y sin números técnicos salvo pesos chilenos, kilómetros o días. Usa UNA comparación de la vida diaria en "meaning". Tutea. Cada campo, 1 a 3 frases.
  · "headline": cómo está el auto en una frase. · "noticed": qué notamos ("Mientras manejabas, notamos que…"). · "meaning": qué significa, con la comparación y la causa más probable ("6 de cada 10 casos…"). · "risk": qué pasa si no hace nada. · "advice": qué hacer y cuándo (hoy / próximas semanas / próxima mantención) y, si lo sabes, cuánto cuesta en CLP.
  · "light": "rojo" solo si no debería manejarlo; "amarillo" si debe ir al taller en semanas; "verde" si está bien.

Responde SOLO con JSON con esta forma exacta (máximo 5 hipótesis, ordenadas de más a menos probable):
{"summary":"<2-3 frases>","overall":"bueno|regular|malo","confidence":"alta|media|baja",
"hypotheses":[{"title":"<falla probable>","system":"<${SYSTEMS.join("|")}>","probability":0.0,"severity":"<${SEVERITIES.join("|")}>","urgency":"<${URGENCY.join("|")}>","evidence":["<dato que la apoya, con números>"],"against":["<dato que la contradice>"],"confirm":["<prueba concreta>"],"repair_keys":["<clave>"]}],
"normal_for_model":["<...>"],"checks":["<revisión física recomendada>"],"suggested_tests":["<id>"],"data_gaps":["<...>"],
"pattern_review":[{"id":"<id del hallazgo>","verdict":"confirma|descarta|duda","reason":"<1 frase con datos>"}],
"story":{"headline":"<…>","noticed":"<…>","meaning":"<…>","risk":"<…>","advice":"<…>","light":"verde|amarillo|rojo"}}`;
}

export interface Story { headline: string; noticed: string; meaning: string; risk: string; advice: string; light: "verde" | "amarillo" | "rojo" }

const pick = <T extends string>(v: unknown, allowed: readonly T[], fallback: T): T => {
  const s = str(v, 30);
  return (allowed as readonly string[]).includes(s) ? (s as T) : fallback;
};

export function parseOpinion(o: Obj, model: string): ExpertOpinion {
  const hyps: Hypothesis[] = arr(o.hypotheses).slice(0, 5).map((h) => {
    const x = (h ?? {}) as Obj;
    return {
      title: str(x.title, 120),
      system: pick(LEGACY_SYSTEMS[str(x.system, 30)] ?? x.system, SYSTEMS, "OTHER"),
      probability: Math.round(Math.min(1, Math.max(0, num(x.probability) ?? 0)) * 100) / 100,
      severity: pick(x.severity, SEVERITIES, "WATCH"),
      urgency: pick(x.urgency, URGENCY, "monitorear"),
      evidence: strs(x.evidence, 5),
      against: strs(x.against, 3),
      confirm: strs(x.confirm, 4),
      repairKeys: strs(x.repair_keys, 4, 40).filter((k) => REPAIR_KEYS.includes(k)),
    };
  }).filter((h) => h.title.length > 0).sort((a, b) => b.probability - a.probability);
  return {
    summary: str(o.summary, 500),
    overall: pick(o.overall, ["bueno", "regular", "malo"] as const, "regular"),
    confidence: pick(o.confidence, ["alta", "media", "baja"] as const, "media"),
    hypotheses: hyps,
    normalForModel: strs(o.normal_for_model, 4),
    checks: strs(o.checks, 5),
    suggestedTests: strs(o.suggested_tests, 4, 20).filter((t) => GUIDED.includes(t)),
    dataGaps: strs(o.data_gaps, 4),
    model,
    patternReview: arr(o.pattern_review).slice(0, 10).map((r) => {
      const x = (r ?? {}) as Obj;
      return { id: str(x.id, 40), verdict: pick(x.verdict, VERDICTS, "duda"), reason: str(x.reason, 200) };
    }).filter((r) => /^[a-z0-9_]+$/.test(r.id)),
    story: parseStory(o.story),
  };
}

function parseStory(v: unknown): Story | null {
  const x = (v ?? {}) as Obj;
  const story: Story = {
    headline: str(x.headline, 200), noticed: str(x.noticed, 400), meaning: str(x.meaning, 500),
    risk: str(x.risk, 300), advice: str(x.advice, 400), light: pick(x.light, ["verde", "amarillo", "rojo"] as const, "amarillo"),
  };
  return story.headline && story.noticed ? story : null;
}

// ------------------------------------------------------------------------------------------------ síntomas en palabras
/** Síntomas que la app sabe vigilar (mismas claves que Symptoms.kt). */
export const SYMPTOM_KEYS = [
  "squeal_turn", "click_turn", "slipping", "harsh_shift", "low_power", "hard_start", "rough_idle",
  "high_fuel", "smoke", "overheat", "battery", "vibration", "brake_noise", "warning_light",
] as const;

export function buildTriagePrompt(v: Vehicle, text: string): string {
  return `Eres un maestro mecánico. El dueño de este auto describe con sus palabras lo que nota. Tu trabajo es traducirlo a la lista cerrada de síntomas que Faro sabe vigilar con un escáner OBD2, para que el escáner ponga énfasis en esos sistemas.

AUTO: ${describeVehicle(v)}
LO QUE DICE EL DUEÑO: """${text}"""

SÍNTOMAS POSIBLES (usa solo estas claves): squeal_turn = chillido al doblar o al acelerar; click_turn = golpeteo tac-tac al doblar; slipping = sube de revoluciones pero no avanza; harsh_shift = cambios bruscos o tardíos; low_power = pierde fuerza; hard_start = le cuesta partir; rough_idle = tiembla detenido; high_fuel = gasta más combustible; smoke = humo por el escape; overheat = sube la temperatura; battery = se descarga la batería o luz de batería; vibration = vibra a cierta velocidad; brake_noise = ruido al frenar; warning_light = se encendió una luz en el tablero.

Responde SOLO un JSON:
{"symptoms":["<clave>", …] (0 a 4, solo las que de verdad calzan),
 "summary":"<lo que entendiste, en 1 o 2 frases simples, tuteando, sin siglas>",
 "questions":["<pregunta corta que ayudaría a distinguir la causa>", …] (0 a 2),
 "outside":"<si parte del problema no lo ve un escáner (ruidos de suspensión, frenos, neumáticos), dilo en 1 frase; si no, vacío>",
 "urgent": true|false (true solo si es peligroso seguir manejando: frenos que fallan, temperatura al rojo, humo blanco espeso, olor a combustible, dirección que se pone muy dura)}`;
}

export function parseTriage(o: Obj): { symptoms: string[]; summary: string; questions: string[]; outside: string; urgent: boolean } {
  const allowed = new Set<string>(SYMPTOM_KEYS);
  return {
    symptoms: [...new Set(strs(o.symptoms, 6, 20).filter((k) => allowed.has(k)))].slice(0, 4),
    summary: str(o.summary, 300),
    questions: strs(o.questions, 2, 160),
    outside: str(o.outside, 240),
    urgent: o.urgent === true,
  };
}

export async function handler(req: Request): Promise<Response> {
  if (!authorized(req)) return json({ error: "No autorizado" }, 401);
  const body = await readJson(req);
  if (!body) return json({ error: "POST con JSON requerido" }, 400);
  const v = parseVehicle(body.vehicle);
  if (!v) return json({ error: "Falta el vehículo" }, 400);
  if (body.mode === "triage") {
    const text = str(body.text, 600);
    if (text.length < 3) return json({ error: "Describe lo que notas" }, 400);
    const r = await askGemini(buildTriagePrompt(v, text), 40_000);
    if (!r) return json({ error: "La IA no respondió", aiStatus: lastGeminiError || "sin respuesta" }, 502);
    const p = extractJson(r.text);
    if (!p) return json({ error: "La IA respondió en un formato inesperado", aiStatus: "formato" }, 502);
    return json({ ...parseTriage(p), model: r.model, aiStatus: "ok" });
  }
  const summary = (body.summary ?? {}) as Obj;
  if (JSON.stringify(summary).length > 60_000) return json({ error: "Resumen demasiado grande" }, 413);
  const km = num(body.km);

  const res = await askGemini(buildPrompt(v, km && km > 0 ? km : null, summary), 90_000);
  if (!res) return json({ error: "La IA no respondió", aiStatus: lastGeminiError || "sin respuesta" }, 502);
  const parsed = extractJson(res.text);
  if (!parsed) return json({ error: "La IA respondió en un formato inesperado", aiStatus: "formato" }, 502);
  return json({ ...parseOpinion(parsed, res.model), aiStatus: "ok" });
}

serve(handler);
