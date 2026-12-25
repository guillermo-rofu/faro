// Tests de las Edge Functions en Node 22+ (sin Supabase ni Gemini reales): `node --test backend/test/`
// Se simulan con un fetch falso: Gemini (respuestas configurables) y PostgREST (tablas en memoria).
import { test, beforeEach } from "node:test";
import assert from "node:assert/strict";

process.env.SUPABASE_URL = "https://demo.supabase.co";
process.env.SUPABASE_SERVICE_ROLE_KEY = "service-key";
process.env.GEMINI_API_KEY = "gemini-key";

type Row = Record<string, unknown>;
const tables: Record<string, Row[]> = {};
let geminiCalls = 0;
let geminiReply = "";
let nhtsaReply: Record<string, string> = {};
/** Simula qué modelos/planes acepta la llave: devuelve el status HTTP para (modelo, con búsqueda). */
let geminiStatus: (model: string, grounded: boolean) => number = () => 200;
const geminiAttempts: string[] = [];
const seenUrls: string[] = [];
const seenBodies: string[] = [];

function parseIn(v: string): string[] {
  return v.replace(/^in\.\(/, "").replace(/\)$/, "").split(/,(?=")/).map((s) => s.replace(/^"|"$/g, ""));
}

function matches(row: Row, k: string, v: string): boolean {
  if (v.startsWith("eq.")) return String(row[k]) === v.slice(3);
  if (v.startsWith("in.")) return parseIn(v).includes(String(row[k]));
  if (v.startsWith("gt.")) return String(row[k]) > v.slice(3);
  if (v.startsWith("gte.")) return Number(row[k]) >= Number(v.slice(4));
  if (v.startsWith("ilike.")) return String(row[k]).toLowerCase() === v.slice(6).toLowerCase();
  return true;
}

globalThis.fetch = (async (input: string | URL | Request, init?: RequestInit) => {
  const url = new URL(String(input));
  seenUrls.push(String(input));
  if (init?.body) seenBodies.push(String(init.body));
  if (url.hostname.includes("nominatim")) {
    const q = url.searchParams.get("q") ?? "";
    return new Response(JSON.stringify(q.startsWith("Ñuñoa") ? [{ lat: "-33.4569", lon: "-70.5977" }] : []), { status: 200 });
  }
  if (url.hostname.includes("vpic.nhtsa")) {
    return new Response(JSON.stringify({ Results: [nhtsaReply] }), { status: 200 });
  }
  if (url.hostname.includes("generativelanguage")) {
    const model = decodeURIComponent(url.pathname.split("/models/")[1].split(":")[0]);
    const grounded = String(init?.body ?? "").includes("google_search");
    geminiAttempts.push(`${model}${grounded ? "+web" : ""}`);
    const st = geminiStatus(model, grounded);
    if (st !== 200) {
      const message = st === 404 ? "model not found" : st === 429 ? "Quota exceeded for metric: grounding requests, limit: 0" : "Search grounding is not supported";
      return new Response(JSON.stringify({ error: { message } }), { status: st });
    }
    geminiCalls++;
    return new Response(JSON.stringify({
      candidates: [{
        content: { parts: [{ text: geminiReply }] },
        groundingMetadata: { groundingChunks: [
          { web: { uri: "https://ejemplo.cl/repuestos", title: "ejemplo.cl" } },
          { web: { uri: "https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc", title: "mercadolibre.cl" } },
        ] },
      }],
    }), { status: 200 });
  }
  const table = url.pathname.replace("/rest/v1/", "");
  if (table === "rpc/ofertas_solicitud" || table === "rpc/aceptar_cotizacion" || table === "rpc/cancelar_solicitud") {
    const a = JSON.parse(String(init?.body));
    const sol = (tables.solicitudes ?? []).find((x) => x.id === a.p_id && x.token_hash === a.p_token_hash);
    if (table === "rpc/ofertas_solicitud") {
      if (!sol) return new Response("null", { status: 200 });
      const accepted = sol.estado === "adjudicada";
      return new Response(JSON.stringify({ id: sol.id, estado: sol.estado ?? "abierta", ofertas: [
        { id: "of-1", taller: "Taller Providencia", total_clp: 100000, distancia_km: 2.8, estado: accepted ? "aceptada" : "enviada",
          contacto: accepted ? { telefono: "+56911111111" } : null },
      ] }), { status: 200 });
    }
    if (!sol || (sol.estado ?? "abierta") !== "abierta") return new Response("false", { status: 200 });
    sol.estado = table === "rpc/aceptar_cotizacion" ? "adjudicada" : "cancelada";
    return new Response("true", { status: 200 });
  }
  if (table === "rpc/familias_marca") {
    if (familiasRpcOff) return new Response('{"message":"function not found"}', { status: 404 });
    const a = JSON.parse(String(init?.body));
    const fams = new Map<string, string>();
    for (const r of tables.catalogo_vehiculos ?? []) {
      if (String(r.marca).toLowerCase() !== String(a.p_marca).toLowerCase()) continue;
      if (a.p_desde && Number(r.anio_homologacion) < a.p_desde) continue;
      if (!fams.has(String(r.modelo_familia))) fams.set(String(r.modelo_familia), String(r.carroceria_faro));
    }
    return new Response(JSON.stringify([...fams].sort((x, y) => (x[0] < y[0] ? -1 : 1)).map(([modelo_familia, carroceria_faro]) => ({ modelo_familia, carroceria_faro }))), { status: 200 });
  }
  if (table === "rpc/buscar_modelos") {
    const a = JSON.parse(String(init?.body));
    const words = String(a.p_texto).toLowerCase().split(/\s+/);
    const rows = (tables.catalogo_vehiculos ?? [])
      .filter((r) => !a.p_marca || String(r.marca).toLowerCase() === String(a.p_marca).toLowerCase())
      .map((r) => ({ ...r, puntaje: words.filter((w) => String(r.version).toLowerCase().includes(w)).length / words.length }))
      .filter((r) => r.puntaje > 0).sort((x, y) => y.puntaje - x.puntaje).slice(0, a.p_limite);
    return new Response(JSON.stringify(rows), { status: 200 });
  }
  if (table === "rpc/votar_vin_patron") {
    const a = JSON.parse(String(init?.body));
    if (!a.p_votante) return new Response('{"message":"votante requerido"}', { status: 400 });
    tables.votantes ??= [];
    tables.votantes = tables.votantes.filter((v) => !(v.vin_pattern === a.p_pattern && v.votante === a.p_votante));
    tables.votantes.push({ vin_pattern: a.p_pattern, votante: a.p_votante, catalogo_id: a.p_catalogo_id, anio: a.p_anio });
    const mine = tables.votantes.filter((v) => v.vin_pattern === a.p_pattern);
    tables.votos = (tables.votos ?? []).filter((v) => v.vin_pattern !== a.p_pattern);
    for (const id of new Set(mine.map((v) => v.catalogo_id))) {
      const vs = mine.filter((v) => v.catalogo_id === id);
      tables.votos.push({ vin_pattern: a.p_pattern, catalogo_id: id, anio: vs[0].anio, votos: vs.length });
    }
    return new Response("", { status: 200 });
  }
  if (table === "vin_patrones") {
    const p = url.searchParams.get("vin_pattern")!.slice(3);
    const vs = (tables.votos ?? []).filter((v) => v.vin_pattern === p).sort((x, y) => Number(y.votos) - Number(x.votos));
    if (!vs.length) return new Response("[]", { status: 200 });
    const total = vs.reduce((n, v) => n + Number(v.votos), 0);
    const w = vs[0];
    return new Response(JSON.stringify([{ ...w, total, confirmado: Number(w.votos) >= 2 && Number(w.votos) / total >= 0.75 }]), { status: 200 });
  }
  tables[table] ??= [];
  if (!init?.method || init.method === "GET") {
    let rows = tables[table];
    for (const [k, v] of url.searchParams) rows = rows.filter((r) => matches(r, k, v));
    return new Response(JSON.stringify(rows), { status: 200 });
  }
  const body = JSON.parse(String(init.body));
  const list: Row[] = Array.isArray(body) ? body : [body];
  const conflict = url.searchParams.get("on_conflict");
  const saved: Row[] = [];
  for (const r of list) {
    const existing = conflict ? tables[table].find((x) => x[conflict] === r[conflict]) : undefined;
    if (existing) { Object.assign(existing, r); saved.push(existing); }
    else { const n = { id: crypto.randomUUID(), ...r }; tables[table].push(n); saved.push(n); }
  }
  return new Response(JSON.stringify(saved), { status: 201 });
}) as typeof fetch;

const price = await import("../supabase/functions/estimate-price/index.ts");
const forecast = await import("../supabase/functions/forecast/index.ts");
const ingest = await import("../supabase/functions/ingest-session/index.ts");
const vinfo = await import("../supabase/functions/vehicle-info/index.ts");
const gem = await import("../supabase/functions/_shared/gemini.ts");
let familiasRpcOff = false;
const vcat = await import("../supabase/functions/vehicle-catalog/index.ts");
const expert = await import("../supabase/functions/expert-diagnosis/index.ts");
const sol = await import("../supabase/functions/solicitudes/index.ts");
const cat = await import("../supabase/functions/_shared/catalog.ts");

const post = (body: unknown) => new Request("https://x/fn", { method: "POST", body: JSON.stringify(body) });
const vehicle = { make: "Hyundai", model: "Accent", year: 2014, fuel: "GASOLINE", displacementL: 1.6 };
const repairs = [
  { key: "alternator", name: "Alternador", refMin: 140000, refMax: 450000 },
  { key: "drive_belt", name: "Correa de accesorios", refMin: 25000, refMax: 120000 },
];

beforeEach(() => {
  for (const k of Object.keys(tables)) delete tables[k];
  geminiCalls = 0; nhtsaReply = {}; seenUrls.length = 0; seenBodies.length = 0;
  geminiStatus = () => 200; geminiAttempts.length = 0; gem.resetGeminiState();
});

test("precio: Gemini con JSON entre fences + caché en la segunda llamada", async () => {
  geminiReply = "Aquí tienes:\n```json\n" + JSON.stringify({ prices: [
    { key: "alternator", min_clp: 180000, max_clp: 390000, confidence: "media", notes: "Alternador reconstruido vs nuevo" },
    { key: "drive_belt", min_clp: 30000, max_clp: 70000, confidence: "alta" },
  ] }) + "\n```";
  const r1 = await (await price.handler(post({ vehicle, repairs }))).json();
  assert.equal(r1.prices[0].source, "ai");
  assert.equal(r1.prices[0].minClp, 180000);
  assert.ok(r1.prices[0].sources.includes("https://ejemplo.cl/repuestos"));
  assert.equal(geminiCalls, 1);
  const r2 = await (await price.handler(post({ vehicle, repairs }))).json();
  assert.equal(r2.prices[1].cached, true);
  assert.equal(geminiCalls, 1, "la segunda consulta debe salir de la caché");
});

test("precio: rechaza valores absurdos y usa la referencia", async () => {
  geminiReply = JSON.stringify({ prices: [{ key: "alternator", min_clp: 5000, max_clp: 9000000 }] });
  const r = await (await price.handler(post({ vehicle, repairs: [repairs[0]] }))).json();
  assert.equal(r.prices[0].source, "reference");
  assert.equal(r.prices[0].minClp, 140000);
});

test("precio: con ≥3 cotizaciones reales gana el mercado y no se llama a Gemini", async () => {
  tables.price_observations = [{ make: "hyundai", model: "accent", region: "Santiago", repair_key: "alternator", n: 4, p20_clp: 200000, p80_clp: 260000 }];
  geminiReply = JSON.stringify({ prices: [] });
  const r = await (await price.handler(post({ vehicle, repairs: [repairs[0]] }))).json();
  assert.equal(r.prices[0].source, "quotes");
  assert.equal(r.prices[0].maxClp, 260000);
  assert.equal(geminiCalls, 0);
});

test("precio: sin API key cae a la referencia", async () => {
  process.env.GEMINI_API_KEY = "";
  const r = await (await price.handler(post({ vehicle, repairs }))).json();
  assert.equal(r.prices[0].source, "reference");
  process.env.GEMINI_API_KEY = "gemini-key";
});

test("precio: valida la entrada", async () => {
  assert.equal((await price.handler(post({ repairs }))).status, 400);
  assert.equal((await price.handler(new Request("https://x", { method: "GET" }))).status, 400);
});

test("proyección: parsea, descarta inválidos y cachea por tramo de km", async () => {
  geminiReply = JSON.stringify({
    timing_drive: "chain",
    maintenance: [
      { key: "spark_plugs", name: "Bujías", probability: 0.9, min_clp: 40000, max_clp: 90000, reason: "Pauta cada 60.000 km" },
      { key: "inventado", name: "Algo", probability: 0.5, min_clp: 10000, max_clp: 20000 },
      { key: "brake_pads", name: "Pastillas", probability: 0.6, min_clp: 0, max_clp: 50000 },
    ],
    known_issues: [{ name: "Fuga en tapa de válvulas", probability: 0.3, min_clp: 60000, max_clp: 120000 }],
    notes: "Motor Gamma 1.6",
  });
  const body = { vehicle, odometerKm: 118000, kmNext6m: 7500, hasServiceHistory: false };
  const r = await (await forecast.handler(post(body))).json();
  assert.equal(r.timingDrive, "chain");
  assert.equal(r.maintenance.length, 2);
  assert.equal(r.maintenance[1].key, "other");
  assert.equal(r.knownIssues.length, 1);
  const r2 = await (await forecast.handler(post({ ...body, odometerKm: 112500 }))).json();
  assert.equal(r2.cached, true);
  assert.equal(geminiCalls, 1);
});

test("ingesta: exige consentimiento y guarda vehículo + sesión", async () => {
  const base = { vinHash: "a".repeat(64), vehicle, session: { odometerKm: 118000, odometerSource: "ecu", healthScore: 82, dtcsStored: ["P0171", "xx"], findings: [{ id: "lean" }] } };
  assert.equal((await ingest.handler(post({ ...base, consent: false }))).status, 403);
  const r = await (await ingest.handler(post({ ...base, consent: true }))).json();
  assert.equal(r.ok, true);
  assert.equal(tables.diagnostic_sessions.length, 1);
  assert.deepEqual(tables.diagnostic_sessions[0].dtcs_stored, ["P0171"]);
  await ingest.handler(post({ ...base, consent: true }));
  assert.equal(tables.vehicles.length, 1, "mismo VIN → mismo vehículo");
});

test("VIN: NHTSA completo → no llama a Gemini salvo para la distribución, y nunca envía el número de serie", async () => {
  nhtsaReply = { Make: "HONDA", Model: "Accord", ModelYear: "2003", DisplacementL: "2.4", EngineCylinders: "4",
    FuelTypePrimary: "Gasoline", Turbo: "", BodyClass: "Sedan/Saloon", PlantCountry: "UNITED STATES (USA)" };
  geminiReply = JSON.stringify({ timing_drive: "chain", confidence: "alta" });
  const r = await (await vinfo.handler(post({ vin: "1HGCM82633A004352" }))).json();
  assert.equal(r.make, "HONDA");
  assert.equal(r.displacementL, 2.4);
  assert.equal(r.fieldSources.make, "nhtsa");
  assert.equal(r.timingDrive, "chain");
  assert.ok(seenUrls.some((u) => u.includes("1HGCM82633A******")));
  assert.ok(![...seenUrls, ...seenBodies].some((x) => x.includes("004352")), "el número de serie no debe salir");
  const r2 = await (await vinfo.handler(post({ vin: "1HGCM82633A999999" }))).json();
  assert.equal(r2.cached, true, "mismo patrón → caché");
});

test("VIN: auto sin datos en NHTSA → Gemini completa, sin pisar lo oficial y descartando valores absurdos", async () => {
  nhtsaReply = { Make: "HYUNDAI", ModelYear: "2014" };
  geminiReply = "```json\n" + JSON.stringify({ make: "Kia", model: "Accent", year: 2014, displacement_l: 1.6, cylinders: 40,
    fuel: "GASOLINE", turbo: false, timing_drive: "chain", confidence: "media" }) + "\n```";
  const r = await (await vinfo.handler(post({ vin: "KMHCT41BAEU123456" }))).json();
  assert.equal(r.make, "HYUNDAI", "no pisa a NHTSA");
  assert.equal(r.model, "Accent");
  assert.equal(r.fieldSources.model, "ai");
  assert.equal(r.cylinders, null, "40 cilindros se descarta");
  assert.equal(r.turbo, false);
  assert.equal(r.aiConfidence, "media");
});

test("VIN: valida formato", async () => {
  assert.equal((await vinfo.handler(post({ vin: "ABC" }))).status, 400);
  assert.equal((await vinfo.handler(post({ vin: "1HGCM82633A00435O" }))).status, 400);
});

test("seguridad: con llaves configuradas, solo la app (apikey correcta) puede llamar", async () => {
  process.env.SUPABASE_PUBLISHABLE_KEYS = JSON.stringify({ default: "sb_publishable_app" });
  try {
    const bad = new Request("https://x/fn", { method: "POST", body: JSON.stringify({ vin: "1HGCM82633A004352" }) });
    assert.equal((await vinfo.handler(bad)).status, 401);
    const good = new Request("https://x/fn", { method: "POST", headers: { apikey: "sb_publishable_app" }, body: JSON.stringify({ vin: "ABC" }) });
    assert.equal((await vinfo.handler(good)).status, 400, "pasa la llave y llega a validar el VIN");
  } finally {
    delete process.env.SUPABASE_PUBLISHABLE_KEYS;
  }
});

test("bundles de un solo archivo (para el editor web) se comportan igual", async () => {
  for (const fn of ["estimate-price", "forecast", "ingest-session", "vehicle-info", "vehicle-catalog", "expert-diagnosis", "solicitudes"]) {
    const m = await import(`../dist/${fn}/index.ts`);
    assert.ok([400, 403].includes((await m.handler(post({}))).status), fn);
  }
  geminiReply = JSON.stringify({ prices: [{ key: "alternator", min_clp: 180000, max_clp: 390000, confidence: "media" }] });
  const b = await import("../dist/estimate-price/index.ts");
  const r = await (await b.handler(post({ vehicle, repairs: [repairs[0]] }))).json();
  assert.equal(r.prices[0].source, "ai");
});

test("VIN coreano: el año sale del VIN (2024) aunque NHTSA diga 1994, y una falla de Gemini se informa y no se guarda", async () => {
  nhtsaReply = { Make: "KIA", ModelYear: "1994", PlantCountry: "SOUTH KOREA" };
  process.env.GEMINI_API_KEY = "";
  try {
    const r = await (await vinfo.handler(post({ vin: "KNAC481CPR5173236" }))).json();
    assert.equal(r.year, 2024);
    assert.match(r.aiStatus, /GEMINI_API_KEY/);
    assert.equal((tables.vin_cache ?? []).length, 0, "ficha a medias no se guarda");
    assert.ok(seenUrls.some((u) => u.includes("modelyear=2024")));
  } finally {
    process.env.GEMINI_API_KEY = "gemini-key";
  }
  geminiReply = JSON.stringify({ model: "Niro", year: 2024, displacement_l: 1.6, fuel: "HYBRID", turbo: false, confidence: "media" });
  const ok = await (await vinfo.handler(post({ vin: "KNAC481CPR5173236", refresh: true }))).json();
  assert.equal(ok.aiStatus, "ok");
  assert.equal(ok.model, "Niro");
  assert.equal(tables.vin_cache.length, 1);
});

test("año desde el VIN", () => {
  assert.equal(vinfo.yearFromVin("KNAC481CPR5173236", 2026), 2024);
  assert.equal(vinfo.yearFromVin("1HGCM82633A004352", 2026), 2003);
  assert.equal(vinfo.yearFromVin("KMHCT41BAEU123456", 2026), 2014);
});

test("repuestos: ofertas de tiendas chilenas validadas (URL real, precio coherente, verificadas contra la búsqueda)", async () => {
  geminiReply = JSON.stringify({ prices: [{
    key: "alternator", min_clp: 180000, max_clp: 390000, labor_hours: 1.5, confidence: "media",
    parts: [
      { name: "Alternador 90A Kia Niro", brand: "Bosch", part_number: "37300-2B100", price_clp: 189990, store: "Mercado Libre", url: "https://articulo.mercadolibre.cl/MLC-123" },
      { name: "Alternador reman", brand: "", part_number: "", price_clp: 149990, store: "Tienda Inventada", url: "https://tienda-inventada.cl/x" },
      { name: "Sin URL", brand: "", part_number: "", price_clp: 120000, store: "Otra", url: "javascript:alert(1)" },
      { name: "Absurdo", brand: "", part_number: "", price_clp: 99000000, store: "X", url: "https://x.cl" },
    ],
  }] });
  const r = await (await price.handler(post({ vehicle, repairs: [repairs[0]] }))).json();
  const parts = r.prices[0].parts;
  assert.equal(r.prices[0].laborHours, 1.5);
  assert.equal(parts.length, 3, "descarta el precio absurdo");
  assert.equal(parts[0].store, "Mercado Libre");
  assert.equal(parts[0].verified, true, "Mercado Libre aparece en las fuentes de la búsqueda");
  assert.equal(parts[0].partNumber, "37300-2B100");
  assert.equal(parts.find((p: { store: string }) => p.store === "Tienda Inventada").verified, false);
  assert.equal(parts.find((p: { store: string }) => p.store === "Otra").url, "", "URL no https se elimina");
  const again = await (await price.handler(post({ vehicle, repairs: [repairs[0]] }))).json();
  assert.equal(again.prices[0].cached, true);
  assert.equal(again.prices[0].parts.length, 3, "las ofertas vuelven desde la caché");
});

test("Gemini: llave nueva sin acceso a 2.5 ni búsqueda gratis → cae a 3.5 sin búsqueda y oculta las ofertas", async () => {
  geminiStatus = (model, grounded) => (model.startsWith("gemini-2.5") ? 404 : grounded ? 400 : 200);
  geminiReply = JSON.stringify({ prices: [{ key: "alternator", min_clp: 180000, max_clp: 390000, confidence: "media",
    parts: [{ name: "Alternador", price_clp: 189990, store: "Mercado Libre", url: "https://articulo.mercadolibre.cl/MLC-1" }] }] });
  const r = await (await price.handler(post({ vehicle, repairs: [repairs[0]] }))).json();
  assert.equal(r.prices[0].source, "ai");
  assert.equal(r.prices[0].parts.length, 0, "sin búsqueda web no se muestran ofertas");
  assert.deepEqual(geminiAttempts, ["gemini-2.5-flash+web", "gemini-3.5-flash+web", "gemini-3.5-flash"]);
  geminiAttempts.length = 0;
  await price.handler(post({ vehicle, repairs: [{ key: "battery", name: "Batería", refMin: 80000, refMax: 200000 }] }));
  assert.deepEqual(geminiAttempts, ["gemini-3.5-flash"], "recuerda la combinación que funcionó");
});

test("Gemini: llave inválida se informa sin seguir intentando", async () => {
  geminiStatus = () => 400;
  const orig = globalThis.fetch;
  globalThis.fetch = (async (input: string | URL | Request, init?: RequestInit) => {
    if (String(input).includes("generativelanguage")) {
      geminiAttempts.push("x");
      return new Response(JSON.stringify({ error: { message: "API key not valid. Please pass a valid API key." } }), { status: 400 });
    }
    return orig(input, init);
  }) as typeof fetch;
  try {
    nhtsaReply = { Make: "KIA" };
    const r = await (await vinfo.handler(post({ vin: "KNAC481CPR5173236", refresh: true }))).json();
    assert.match(r.aiStatus, /API key de Gemini no es válida/);
    assert.equal(geminiAttempts.length, 1);
  } finally {
    globalThis.fetch = orig;
  }
});

test("Gemini: cupo cero para la búsqueda web (429 limit: 0) → sigue sin búsqueda, no se rinde", async () => {
  geminiStatus = (model, grounded) => (model.startsWith("gemini-2.5") ? 404 : grounded ? 429 : 200);
  nhtsaReply = { Make: "KIA", ModelYear: "1994" };
  geminiReply = JSON.stringify({ model: "Niro", year: 2024, displacement_l: 1.6, fuel: "HYBRID", turbo: false, confidence: "media" });
  const r = await (await vinfo.handler(post({ vin: "KNAC481CPR5173236", refresh: true }))).json();
  assert.equal(r.aiStatus, "ok");
  assert.equal(r.model, "Niro");
  assert.deepEqual(geminiAttempts, ["gemini-2.5-flash+web", "gemini-3.5-flash+web", "gemini-3.5-flash"]);
});

test("Gemini: cuota diaria realmente agotada (429 sin búsqueda) se informa", async () => {
  geminiStatus = () => 429;
  process.env.GEMINI_GROUNDING = "false";
  try {
    const orig = globalThis.fetch;
    globalThis.fetch = (async (input: string | URL | Request, init?: RequestInit) => {
      if (String(input).includes("generativelanguage")) {
        return new Response(JSON.stringify({ error: { message: "Quota exceeded for metric: requests per day, limit: 20" } }), { status: 429 });
      }
      return orig(input, init);
    }) as typeof fetch;
    try {
      nhtsaReply = { Make: "KIA" };
      const r = await (await vinfo.handler(post({ vin: "KNAC481CPR5173236", refresh: true }))).json();
      assert.match(r.aiStatus, /cuota de Gemini agotada/);
    } finally {
      globalThis.fetch = orig;
    }
  } finally {
    delete process.env.GEMINI_GROUNDING;
  }
});

test("Gemini 3: pide razonamiento bajo y, si el modelo no lo acepta, reintenta sin ese ajuste", async () => {
  process.env.GEMINI_MODEL = "gemini-3.5-flash";
  process.env.GEMINI_GROUNDING = "false";
  const bodies: string[] = [];
  const orig = globalThis.fetch;
  globalThis.fetch = (async (input: string | URL | Request, init?: RequestInit) => {
    if (String(input).includes("generativelanguage")) {
      const b = String(init?.body ?? "");
      bodies.push(b);
      if (b.includes("thinkingConfig")) return new Response(JSON.stringify({ error: { message: "Invalid JSON payload: unknown field thinkingConfig" } }), { status: 400 });
      return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: JSON.stringify({ model: "Montero", confidence: "media" }) }] } }] }), { status: 200 });
    }
    return orig(input, init);
  }) as typeof fetch;
  try {
    nhtsaReply = { ModelYear: "2015" };
    const r = await (await vinfo.handler(post({ vin: "JMBMYV88WFJ400265", hintMake: "Mitsubishi", refresh: true }))).json();
    assert.equal(r.model, "Montero");
    assert.ok(bodies[0].includes("\"thinkingLevel\":\"low\""));
    assert.ok(!bodies[1].includes("thinkingConfig"));
  } finally {
    globalThis.fetch = orig;
    delete process.env.GEMINI_MODEL; delete process.env.GEMINI_GROUNDING;
  }
});

const montero = [
  { id: 9912, marca: "Mitsubishi", modelo_familia: "Montero", version: "Montero 3,2 DID 4x4 T/A", carroceria_faro: "4x4", combustible: "DIESEL", cilindrada_l: 3.2, transmision: "Automática", traccion: "4x4", turbo: "true", anio_homologacion: 2015 },
  { id: 9913, marca: "Mitsubishi", modelo_familia: "Montero", version: "Montero 3,8 V6 4x4", carroceria_faro: "4x4", combustible: "GASOLINE", cilindrada_l: 3.8, transmision: "Automática", traccion: "4x4", turbo: "", anio_homologacion: 2012 },
  { id: 9001, marca: "Mitsubishi", modelo_familia: "L200", version: "L200 2,4 DID Katana 4x4", carroceria_faro: "Pickup", combustible: "DIESEL", cilindrada_l: 2.4, transmision: "Manual", traccion: "4x4", turbo: "true", anio_homologacion: 2016 },
  { id: 9002, marca: "Mitsubishi", modelo_familia: "Montero Sport", version: "Montero Sport 2,4 DID", carroceria_faro: "SUV", combustible: "DIESEL", cilindrada_l: 2.4, transmision: "Automática", traccion: "4x4", turbo: "true", anio_homologacion: 2017 },
];

test("catálogo: busca la versión desde el texto del padrón y valida la entrada", async () => {
  tables.catalogo_vehiculos = structuredClone(montero);
  const r = await (await vcat.handler(post({ action: "search", make: "MITSUBISHI", text: "MONTERO 3,2 DID 4X4", year: 2015 }))).json();
  assert.equal(r.candidates[0].catalogoId, 9912);
  assert.equal(r.candidates[0].bodyStyle, "4x4");
  assert.equal(r.candidates[0].displacementL, 3.2);
  assert.equal((await vcat.handler(post({ action: "search" }))).status, 400);
  assert.equal((await vcat.handler(post({ action: "otra" }))).status, 400);
});

test("VIN aprendido: 2 padrones confirman el patrón y el próximo auto igual sale del catálogo, sin número de serie", async () => {
  tables.catalogo_vehiculos = structuredClone(montero);
  const vote = (vin: string, id = 9912, voter = "a1b2c3d4e5f60718") =>
    vcat.handler(post({ action: "confirm", vinPattern: vin, catalogoId: id, year: 2015, voter }));
  assert.equal((await vcat.handler(post({ action: "confirm", vinPattern: "JMBMYV88WFJ", catalogoId: 9912 }))).status, 400, "sin votante");
  assert.equal((await vote("JMBMYV88WFJ400265".slice(0, 11), 99999)).status, 404, "versión inexistente");
  assert.equal((await vote("JMBMYV8")).status, 400, "patrón corto");
  const first = await (await vote("JMBMYV88WFJ")).json();
  assert.equal(first.confirmed, false, "un solo padrón no basta");
  const again = await (await vote("JMBMYV88WFJ")).json();
  assert.equal(again.confirmed, false, "el mismo teléfono no puede votar dos veces");
  const second = await (await vote("JMBMYV88WFJ", 9912, "ffffeeee00001111")).json();
  assert.equal(second.confirmed, true, "dos teléfonos distintos confirman");

  nhtsaReply = { Make: "MITSUBISHI", ModelYear: "2015" };
  geminiReply = JSON.stringify({ cylinders: 4, timing_drive: "chain", confidence: "media" });
  const r = await (await vinfo.handler(post({ vin: "JMBMYV88WFJ123456" }))).json();
  assert.equal(r.make, "Mitsubishi");
  assert.equal(r.model, "Montero");
  assert.equal(r.fieldSources.model, "catalogo");
  assert.equal(r.year, 2015);
  assert.equal(r.displacementL, 3.2);
  assert.equal(r.fuel, "DIESEL");
  assert.equal(r.bodyStyle, "4x4");
  assert.equal(r.catalogoId, 9912);
  assert.equal(r.cylinders, 4, "Gemini completa lo que el catálogo no trae");
  assert.ok(![...seenUrls, ...seenBodies].some((x) => x.includes("123456")));
});

test("VIN sin padrones: Gemini elige de la lista cerrada del catálogo y la carrocería sale del catálogo", async () => {
  tables.catalogo_vehiculos = structuredClone(montero);
  nhtsaReply = { Make: "MITSUBISHI", ModelYear: "2016" };
  geminiReply = JSON.stringify({ model: "Pajero / Montero Sport", year: 2016, fuel: "DIESEL", confidence: "media", timing_drive: "belt" });
  const r = await (await vinfo.handler(post({ vin: "MMBGUKS10GH000001" }))).json();
  assert.ok(seenBodies.some((b) => b.includes("Montero Sport") && b.includes("L200")), "la lista va en el prompt");
  assert.equal(r.model, "Montero Sport", "normalizado al nombre del catálogo");
  assert.equal(r.bodyStyle, "SUV");
  assert.equal(r.catalogoId, null);
});

test("carrocería y modelo desde texto libre", () => {
  assert.equal(cat.bodyStyleFromText("Sport Utility Vehicle (SUV)/Multi-Purpose Vehicle (MPV)"), "SUV");
  assert.equal(cat.bodyStyleFromText("Pickup"), "Pickup");
  assert.equal(cat.bodyStyleFromText("Sedan/Saloon"), "Sedan");
  assert.equal(cat.matchFamily("ACCENT RB", ["Accent", "Elantra"]), "Accent");
  assert.equal(cat.matchFamily("Corolla", ["Accent"]), null);
});

test("lista de modelos: usa la función SQL y, si no existe aún, la consulta de respaldo", async () => {
  tables.catalogo_vehiculos = structuredClone(montero);
  const a = await cat.familiesFor("MITSUBISHI", 2016);
  assert.deepEqual(a.families, ["L200", "Montero", "Montero Sport"]);
  assert.equal(a.bodyByFamily["Montero Sport"], "SUV");
  familiasRpcOff = true;
  const b = await cat.familiesFor("MITSUBISHI", 2016);
  familiasRpcOff = false;
  assert.deepEqual(b.families, ["L200", "Montero", "Montero Sport"]);
});

const montero2015 = { make: "Mitsubishi", model: "Montero", year: 2015, fuel: "DIESEL", displacementL: 3.2, aspiration: "TURBO" };
const sessionSummary = {
  runMinutes: 22, samples: 900, protocol: "ISO 15765-4 (CAN 11/500)",
  conditions: {
    ralenti_caliente: { "Presión riel de combustible": { unit: "MPa", mean: 14.2, min: 12.9, max: 15.8, sd: 0.7, n: 180 }, RPM: { unit: "rpm", mean: 760, min: 720, max: 820, sd: 18, n: 180 } },
    alta_carga: { "Turbo: presión real": { unit: "kPa", mean: 168, min: 150, max: 181, sd: 7, n: 40 }, "Turbo: presión comandada": { unit: "kPa", mean: 205, min: 190, max: 215, sd: 6, n: 40 } },
  },
  dtcs: { stored: [], pending: [], permanent: [] },
  monitors: { milOn: false, available: 5, incomplete: 0 },
  selfTests: [{ component: "EGR banco 1", test: "Prueba 0x01", value: 12, min: 0, max: 30, unit: "", passed: true }],
  guided: [{ test: "rail", level: "WARN", headline: "La presión no sube bien al acelerar", details: ["Ralentí: 14 MPa · máximo al acelerar: 19 MPa."] }],
  localFindings: [{ severity: "WARNING", title: "Presión del riel de combustible baja en ralentí", evidence: ["Promedio en ralentí: 14 MPa."] }],
  modules: [{ name: "ABS/ESP", address: "760", dtcs: [{ code: "C0035-1C", status: "Activo", description: "Voltaje fuera de rango" }] }],
};

test("mecánico experto: arma el caso completo sin códigos y valida la respuesta de la IA", async () => {
  geminiReply = JSON.stringify({
    summary: "Sin códigos, pero el sistema de combustible no sostiene presión y el turbo queda corto.",
    overall: "regular", confidence: "media",
    hypotheses: [
      { title: "Inyectores con retorno excesivo", system: "FUEL_AIR", probability: 0.55, severity: "WARNING", urgency: "pronto",
        evidence: ["Riel 14 MPa en ralentí"], against: [], confirm: ["Prueba de retorno de inyectores"], repair_keys: ["injector_replace", "inventada"] },
      { title: "Filtro de combustible tapado", system: "FUEL_AIR", probability: 1.7, severity: "GRAVE", urgency: "ya", repair_keys: ["fuel_filter"] },
      { title: "", probability: 0.2 },
    ],
    normal_for_model: ["El 4M41 tiene ralentí de 750 rpm"], checks: ["Revisar mangueras del intercooler"],
    suggested_tests: ["rail", "volar"], data_gaps: ["Falta temperatura de combustible"],
  });
  const r = await (await expert.handler(post({ vehicle: montero2015, km: 182000, summary: sessionSummary }))).json();
  const prompt = seenBodies.find((b) => b.includes("maestro mecánico")) ?? "";
  assert.ok(prompt.includes("Presión riel de combustible") && prompt.includes("prom 14.2"), "la tabla de sensores va en el prompt");
  assert.ok(prompt.includes("182000 km") && prompt.includes("Mitsubishi Montero 2015"));
  assert.ok(prompt.includes("injector_replace") && prompt.includes("ANTES de que el auto encienda el check engine"));
  assert.ok(prompt.includes("ABS/ESP [760]: C0035-1C (Activo"), "los códigos de otros módulos van en el prompt");
  assert.equal(r.aiStatus, "ok");
  assert.equal(r.hypotheses.length, 2, "se descarta la hipótesis sin título");
  assert.equal(r.hypotheses[0].title, "Filtro de combustible tapado", "ordenadas por probabilidad");
  assert.equal(r.hypotheses[0].probability, 1, "probabilidad acotada a 1");
  assert.equal(r.hypotheses[0].severity, "WATCH", "severidad inválida → WATCH");
  assert.equal(r.hypotheses[0].urgency, "monitorear");
  assert.deepEqual(r.hypotheses[1].repairKeys, ["injector_replace"], "claves fuera del catálogo se eliminan");
  assert.deepEqual(r.suggestedTests, ["rail"]);
  assert.ok(![...seenUrls, ...seenBodies].some((x) => /JMBMYV/.test(x)), "nunca viaja el VIN");
});

test("mecánico experto: entradas inválidas y falla de la IA", async () => {
  assert.equal((await expert.handler(post({ summary: sessionSummary }))).status, 400);
  assert.equal((await expert.handler(post({ vehicle: montero2015, summary: { x: "a".repeat(70_000) } }))).status, 413);
  geminiReply = "no es json";
  const r = await expert.handler(post({ vehicle: montero2015, summary: sessionSummary }));
  assert.equal(r.status, 502);
});

test("solicitudes: el cliente pide cotización, ve ofertas sin contacto y al aceptar recibe el del taller", async () => {
  const base = {
    action: "create",
    vehicle: { ...montero2015, km: 182000, vin: "JMBMYV88WFJ400265" },
    diagnosis: { findings: [{ title: "Presión del riel baja" }], dtcs: [] },
    contact: { name: "Juan", phone: "+56 9 9999 9999" },
    location: { lat: -33.45678, lng: -70.60123 },
    device: "a1b2c3d4e5f60718",
  };
  const c = await (await sol.handler(post(base))).json();
  assert.ok(c.id && c.token.length >= 40);
  const row = tables.solicitudes[0];
  assert.equal(row.lat, -33.46, "ubicación redondeada a ~1 km");
  assert.equal(row.lng, -70.6);
  assert.notEqual(row.token_hash, c.token, "solo se guarda el hash del token");
  assert.equal(JSON.stringify(row.vehiculo).includes("JMBMYV"), false, "el VIN no viaja al taller");
  assert.equal((row.contacto as Record<string, string>).telefono, "+56999999999");

  assert.equal((await sol.handler(post({ action: "offers", id: c.id, token: "x".repeat(48) }))).status, 404, "token malo");
  const o = await (await sol.handler(post({ action: "offers", id: c.id, token: c.token }))).json();
  assert.equal(o.ofertas[0].contacto, null, "sin contacto antes de aceptar");
  const a = await (await sol.handler(post({ action: "accept", id: c.id, token: c.token, offerId: "of-1" }))).json();
  assert.equal(a.ofertas[0].contacto.telefono, "+56911111111");
  assert.equal((await sol.handler(post({ action: "accept", id: c.id, token: c.token, offerId: "of-1" }))).status, 409, "no se acepta dos veces");
});

test("solicitudes: comuna sin GPS, validaciones y límite por teléfono", async () => {
  const base = { action: "create", vehicle: montero2015, diagnosis: {}, contact: { name: "Ana", phone: "+56988887777" }, device: "ffffeeee00001111" };
  const r = await (await sol.handler(post({ ...base, comuna: "Ñuñoa" }))).json();
  assert.ok(r.id);
  assert.equal(tables.solicitudes[0].lat, -33.46);
  assert.equal((await sol.handler(post({ ...base, comuna: "Atlántida" }))).status, 400, "comuna desconocida");
  assert.equal((await sol.handler(post({ ...base, comuna: "Ñuñoa", contact: { name: "Ana", phone: "123" } }))).status, 400, "teléfono inválido");
  assert.equal((await sol.handler(post({ ...base, location: { lat: 40.4, lng: -3.7 } }))).status, 400, "fuera de Chile");
  await sol.handler(post({ ...base, comuna: "Ñuñoa" }));
  await sol.handler(post({ ...base, comuna: "Ñuñoa" }));
  for (const s of tables.solicitudes) { s.estado = "abierta"; s.expira = new Date(Date.now() + 3600_000).toISOString(); }
  assert.equal((await sol.handler(post({ ...base, comuna: "Ñuñoa" }))).status, 429, "máximo 3 abiertas por teléfono");
  const cancel = await (await sol.handler(post({ action: "cancel", id: r.id, token: "y".repeat(48) }))).json();
  assert.equal(cancel.ok, false);
});

test("mecánico experto: recibe patrones cruzados y puntaje integral, y devuelve su revisión de cada patrón", async () => {
  geminiReply = JSON.stringify({
    summary: "El patrón de riel que no sube se sostiene con los datos.", overall: "regular", confidence: "media",
    hypotheses: [{ title: "Filtro de petróleo tapado", system: "FUEL_AIR", probability: 0.5, severity: "WARNING", urgency: "pronto", repair_keys: ["fuel_filter"] }],
    pattern_review: [
      { id: "rail_no_build", verdict: "confirma", reason: "14 MPa en ralentí y 19 MPa con carga." },
      { id: "trend_battery", verdict: "quizás", reason: "Sin datos de reposo." },
      { id: "<script>", verdict: "descarta", reason: "x" },
    ],
  });
  const summary = {
    ...sessionSummary,
    localFindings: [
      { id: "rail_no_build", kind: "PATTERN", system: "DIESEL_TURBO", severity: "WARNING", title: "La presión del riel no sube al acelerar", evidence: ["Riel en ralentí: 14 MPa · con carga: 19 MPa."] },
      { id: "trend_battery", kind: "TREND", system: "ELECTRICAL", severity: "INFO", title: "Tu batería se está debilitando", evidence: ["Bajó de 12,6 a 12,3 V en 40 días."] },
    ],
    health: {
      score: 71, explanation: "Diésel y turbo baja la nota: la presión del riel no sube al acelerar", coverage: "38 de 69 sensores y 9 de 12 pruebas internas",
      systems: [
        { system: "DIESEL_TURBO", label: "Diésel y turbo", score: 75, coverage: 1, reason: "La presión del riel no sube al acelerar" },
        { system: "EMISSIONS", label: "Emisiones", coverage: 0.33, reason: "Sin datos suficientes" },
      ],
    },
  };
  const r = await (await expert.handler(post({ vehicle: montero2015, km: 182000, summary }))).json();
  const prompt = seenBodies.filter((b) => b.includes("maestro mecánico")).at(-1) ?? "";
  assert.ok(prompt.includes("(rail_no_build) [WARNING · PATTERN]"), "los patrones van con su id y tipo");
  assert.ok(prompt.includes("PUNTAJE INTEGRAL DEL TELÉFONO: 71/100") && prompt.includes("Emisiones: sin datos suficientes"));
  assert.ok(prompt.includes("pattern_review"));
  assert.equal(r.hypotheses[0].system, "ENGINE", "el sistema antiguo FUEL_AIR se traduce a ENGINE");
  assert.deepEqual(r.patternReview, [
    { id: "rail_no_build", verdict: "confirma", reason: "14 MPa en ralentí y 19 MPa con carga." },
    { id: "trend_battery", verdict: "duda", reason: "Sin datos de reposo." },
  ]);
  assert.equal(r.story, null, "sin relato válido no se inventa uno");
});

test("mecánico experto: pide el relato para el dueño y lo devuelve saneado", async () => {
  geminiReply = JSON.stringify({
    summary: "Filtro de petróleo sucio.", overall: "regular", confidence: "media", hypotheses: [],
    story: {
      headline: "Tu Montero anda, pero conviene revisar el filtro de petróleo.",
      noticed: "Mientras manejabas, notamos que la bomba de petróleo se esfuerza de más.",
      meaning: "Es como tomar un jugo espeso con una bombilla delgada.",
      risk: "Puede perder fuerza en subidas.", advice: "Cambia el filtro en 2 o 3 semanas ($25.000–$45.000).", light: "morado",
    },
  });
  const r = await (await expert.handler(post({ vehicle: montero2015, km: 182000, summary: sessionSummary }))).json();
  const prompt = seenBodies.filter((b) => b.includes("maestro mecánico")).at(-1) ?? "";
  assert.ok(prompt.includes("Cero siglas") && prompt.includes("headline"));
  assert.ok(prompt.includes("SÍNTOMAS QUE NOTA EL DUEÑO"));
  assert.equal(r.story.headline, "Tu Montero anda, pero conviene revisar el filtro de petróleo.");
  assert.equal(r.story.light, "amarillo", "color desconocido → amarillo");
});

test("síntomas en palabras: Gemini los traduce a la lista cerrada y se descartan claves inventadas", async () => {
  geminiReply = JSON.stringify({
    symptoms: ["squeal_turn", "inventado", "squeal_turn"], summary: "Chilla cuando doblas acelerando.",
    questions: ["¿Chilla también con el auto detenido al girar el volante?"], outside: "", urgent: false,
  });
  const r = await (await expert.handler(post({ mode: "triage", vehicle: montero2015, text: "cuando acelero y doblo suena un chillido muy feo" }))).json();
  assert.deepEqual(r.symptoms, ["squeal_turn"]);
  assert.equal(r.urgent, false);
  assert.equal(r.questions.length, 1);
  const prompt = seenBodies.filter((b) => b.includes("palabras lo que nota")).at(-1) ?? "";
  assert.ok(prompt.includes("chillido muy feo"));
  const bad = await expert.handler(post({ mode: "triage", vehicle: montero2015, text: "" }));
  assert.equal(bad.status, 400);
});

test("mecánico experto: recibe la historia de los códigos y el aviso de VIN distinto", async () => {
  geminiReply = JSON.stringify({ summary: "ok", urgency: "baja", hypotheses: [] });
  await expert.handler(post({
    vehicle: montero2015,
    summary: {
      moduleVinCheck: "Tablero tiene grabado otro VIN (…009876).",
      modules: [{ name: "ABS", address: "760", dtcs: [{ code: "C0035-1C", status: "Intermitente", description: "Sensor", detail: "Registrada 5 veces." }] }],
    },
  }));
  const prompt = seenBodies.filter((b) => b.includes("IDENTIDAD DE LOS MÓDULOS")).at(-1) ?? "";
  assert.ok(prompt.includes("otro VIN"));
  assert.ok(prompt.includes("Registrada 5 veces"));
});

test("mecánico experto: recibe los datos propios de la marca y sus conclusiones", async () => {
  geminiReply = JSON.stringify({ summary: "ok", urgency: "baja", hypotheses: [] });
  await expert.handler(post({
    vehicle: montero2015,
    summary: { brandData: ["Caja · Temperatura del aceite de la caja: 118 °C"], brandFindings: ["El aceite de la caja está muy caliente (118 °C)."] },
  }));
  const prompt = seenBodies.filter((b) => b.includes("DATOS PROPIOS DE LA MARCA")).at(-1) ?? "";
  assert.ok(prompt.includes("118 °C"));
  assert.ok(prompt.includes("CONCLUSIONES DE FARO"));
});

test("mecánico experto: recibe la lista de instalación del gateway VW", async () => {
  geminiReply = JSON.stringify({ summary: "ok", urgency: "baja", hypotheses: [] });
  await expert.handler(post({ vehicle: montero2015, summary: { gatewayList: "El gateway ve 4 módulos y espera 5. No responden: 714." } }));
  const prompt = seenBodies.filter((b) => b.includes("LISTA DE INSTALACIÓN DEL GATEWAY")).at(-1) ?? "";
  assert.ok(prompt.includes("No responden: 714"));
});
