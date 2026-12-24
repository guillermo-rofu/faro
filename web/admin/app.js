// Faro · Centro de control. Una sola página con rutas #/…; los datos llegan por funciones de Supabase que
// verifican en la base que quien pregunta es administrador. Con ?demo muestra datos de ejemplo.
// Todo texto que viene de la base se inserta escapado (esc).

const DEMO = new URLSearchParams(location.search).has("demo") || window.FARO_DEMO === true;
const $root = document.getElementById("root");
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const nf = (n) => Math.round(Number(n) || 0).toLocaleString("es-CL");
const clp = (n) => "$" + nf(n);
const clpCorto = (n) => { n = Number(n) || 0; return n >= 1e6 ? "$" + (n / 1e6).toLocaleString("es-CL", { maximumFractionDigits: 1 }) + " M" : clp(n); };
const fecha = (s) => s ? new Date(s).toLocaleDateString("es-CL", { day: "numeric", month: "short", year: "numeric" }) : "–";
const fechaHora = (s) => s ? new Date(s).toLocaleString("es-CL", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" }) : "–";
const cap = (s) => { const t = String(s || ""); return t.length <= 3 ? t.toUpperCase() : t.replace(/(^|[\s-])(\p{L})/gu, (m, a, c) => a + c.toUpperCase()); };
const FUEL = { DIESEL: "Diésel", GASOLINE: "Bencina", HYBRID: "Híbrido", ELECTRIC: "Eléctrico" };
const HALLAZGO = {
  lean: "Mezcla pobre", rich: "Mezcla rica", rough_idle: "Ralentí inestable", misfire_cyl: "Falla de encendido",
  overheat: "Sobrecalentamiento", thermostat_open: "Termostato abierto", charging_low: "Carga baja del alternador",
  battery_weak: "Batería débil", catalyst: "Catalizador con baja eficiencia", o2_upstream: "Sonda lambda lenta",
  dpf_loaded: "Filtro de partículas cargado", egr_error: "Válvula EGR", rail_low: "Presión de riel baja",
  rail_no_build: "Riel no sube con carga", underboost: "Turbo bajo presión", boost_under: "Turbo bajo presión",
  maf_low: "Caudalímetro bajo", timing_retard: "Avance recortado", trend_battery: "Batería envejeciendo",
  trend_fuel_trim: "Mezcla derivando", trend_rail: "Riel bajando", trend_warmup: "Calentamiento lento",
  codes_cleared: "Códigos borrados hace poco", permanent_dtc: "Código permanente",
};
const ICON = {
  home: `<path d="M3 11l9-7 9 7v9a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"/>`,
  car: `<path d="M5 17h14v-5l-2-5H7l-2 5z"/><circle cx="8" cy="17" r="2"/><circle cx="16" cy="17" r="2"/>`,
  doc: `<path d="M6 3h9l4 4v14H6z"/><path d="M9 12h7M9 16h5"/>`,
  tool: `<path d="M14.7 6.3a4 4 0 0 0-5.4 5.2L3 17.8 6.2 21l6.3-6.3a4 4 0 0 0 5.2-5.4l-2.6 2.6-2.4-.6-.6-2.4z"/>`,
  search: `<circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/>`,
  menu: `<path d="M4 7h16M4 12h16M4 17h16"/>`,
  sun: `<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/>`,
  moon: `<path d="M20 14.5A8 8 0 0 1 9.5 4 8 8 0 1 0 20 14.5z"/>`,
  back: `<path d="M15 18l-6-6 6-6"/>`,
  info: `<circle cx="12" cy="12" r="9"/><path d="M12 11v5M12 8h.01"/>`,
};
const icon = (k, s = 20) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${ICON[k]}</svg>`;
const LOGO = (light) => `<svg width="42" height="26" viewBox="0 0 120 72" aria-hidden="true"><circle cx="36" cy="36" r="22" fill="none" stroke="${light ? "#fff" : "var(--accent)"}" stroke-width="9"/><circle cx="36" cy="36" r="7" fill="${light ? "#fff" : "var(--text)"}"/><path d="M70 36 L114 36 M68 22 L104 9 M68 50 L104 63" stroke="#E63946" stroke-width="7" stroke-linecap="round" fill="none"/></svg>`;

function toast(msg) {
  const t = document.getElementById("toast");
  t.textContent = msg; t.classList.add("show");
  clearTimeout(toast.t); toast.t = setTimeout(() => t.classList.remove("show"), 2600);
}

// ------------------------------------------------------------------------------------------------ tema
const savedTheme = (() => { try { return localStorage.getItem("faro-admin-tema"); } catch { return null; } })();
document.documentElement.dataset.theme = savedTheme || "dark";
function toggleTheme() {
  const t = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  document.documentElement.dataset.theme = t;
  try { localStorage.setItem("faro-admin-tema", t); } catch { /* sin almacenamiento */ }
  route();
}

// ------------------------------------------------------------------------------------------------ datos
let api;
if (DEMO) {
  document.getElementById("demo-ribbon").hidden = false;
  api = demoApi();
} else {
  let createClient;
  try { ({ createClient } = await import("https://cdn.jsdelivr.net/npm/@supabase/supabase-js@2/+esm")); }
  catch { $root.innerHTML = `<div class="empty"><h3>No pudimos conectar con Faro</h3><p>Revisa tu conexión a internet y recarga la página.</p></div>`; throw new Error("sin conexión"); }
  const sb = createClient(window.FARO_CONFIG.supabaseUrl, window.FARO_CONFIG.supabaseKey);
  const rpc = async (fn, args) => { const { data, error } = await sb.rpc(fn, args); if (error) throw new Error(traducir(error.message)); return data; };
  api = {
    async session() { return (await sb.auth.getSession()).data.session; },
    onAuth(cb) { sb.auth.onAuthStateChange((e) => { if (e === "SIGNED_IN" || e === "SIGNED_OUT") cb(); }); },
    async signIn(email, password) { const { error } = await sb.auth.signInWithPassword({ email, password }); if (error) throw new Error(traducir(error.message)); },
    async reset(email) { const { error } = await sb.auth.resetPasswordForEmail(email, { redirectTo: location.origin + location.pathname }); if (error) throw new Error(traducir(error.message)); },
    async signOut() { await sb.auth.signOut(); },
    soyAdmin: () => rpc("admin_soy_admin"),
    resumen: () => rpc("admin_resumen"),
    autos: (q) => rpc("admin_autos", { p_q: q || "", p_limite: 100, p_offset: 0 }),
    auto: (id) => rpc("admin_auto", { p_id: id }),
    buscarVin: (vin) => rpc("admin_buscar_vin", { p_vin: vin }),
    talleres: (estado) => rpc("admin_talleres", { p_estado: estado || null }),
    estadoTaller: (id, estado, motivo) => rpc("admin_estado_taller", { p_id: id, p_estado: estado, p_motivo: motivo || "" }),
    solicitudes: (estado) => rpc("admin_solicitudes", { p_estado: estado || null, p_limite: 200 }),
    solicitud: (id) => rpc("admin_solicitud", { p_id: id }),
  };
}

function traducir(m) {
  if (/Invalid login credentials/.test(m)) return "Correo o contraseña incorrectos.";
  if (/Email not confirmed/.test(m)) return "Confirma tu correo antes de ingresar.";
  if (/Solo administradores/.test(m)) return "Tu cuenta no tiene acceso al centro de control.";
  if (/rate limit/i.test(m)) return "Demasiados intentos. Espera unos minutos.";
  return m;
}

// ------------------------------------------------------------------------------------------------ gráficos (SVG propio, sin librerías)
const PALETTE = ["var(--accent)", "var(--beam)", "var(--ok)"];

function sparkline(values, color = "var(--accent)") {
  const v = values.map(Number);
  const w = 120, h = 28, max = Math.max(1, ...v);
  if (v.length < 2) return "";
  const pts = v.map((x, i) => `${(i / (v.length - 1) * w).toFixed(1)},${(h - 2 - x / max * (h - 4)).toFixed(1)}`).join(" ");
  return `<svg width="100%" height="${h}" viewBox="0 0 ${w} ${h}" preserveAspectRatio="none" aria-hidden="true"><polyline points="${pts}" fill="none" stroke="${color}" stroke-width="1.8" stroke-linejoin="round" vector-effect="non-scaling-stroke"/></svg>`;
}

function weeklyBars(serie, keys, labels) {
  const W = 760, H = 230, pl = 34, pb = 26, pt = 10;
  const max = Math.max(1, ...serie.flatMap((s) => keys.map((k) => Number(s[k]) || 0)));
  const nice = Math.ceil(max / 4) * 4 || 4;
  const gw = (W - pl) / serie.length, bw = Math.min(14, (gw - 10) / keys.length);
  let out = `<svg class="chart" viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="Actividad semanal de las últimas 12 semanas">`;
  for (let i = 0; i <= 4; i++) {
    const y = pt + (H - pt - pb) * (1 - i / 4);
    out += `<line class="grid-l" x1="${pl}" x2="${W}" y1="${y}" y2="${y}"/><text x="${pl - 8}" y="${y + 4}" text-anchor="end">${nf(nice * i / 4)}</text>`;
  }
  serie.forEach((s, i) => {
    const x0 = pl + i * gw + (gw - bw * keys.length - 2 * (keys.length - 1)) / 2;
    keys.forEach((k, j) => {
      const v = Number(s[k]) || 0, hh = (H - pt - pb) * v / nice;
      out += `<rect x="${(x0 + j * (bw + 2)).toFixed(1)}" y="${(H - pb - hh).toFixed(1)}" width="${bw.toFixed(1)}" height="${Math.max(hh, v ? 2 : 0).toFixed(1)}" rx="2.5" fill="${PALETTE[j]}"><title>${labels[j]}: ${nf(v)}</title></rect>`;
    });
    if (i % 2 === 0 || serie.length <= 8) {
      const d = new Date(s.semana + "T12:00:00");
      out += `<text x="${(pl + i * gw + gw / 2).toFixed(1)}" y="${H - 8}" text-anchor="middle">${d.getDate()} ${d.toLocaleDateString("es-CL", { month: "short" }).replace(".", "")}</text>`;
    }
  });
  return out + `</svg>`;
}

function scoreLine(points) {
  // puntaje de salud en el tiempo (más antiguo a la izquierda)
  const W = 1100, H = 230, pl = 34, pb = 26, pt = 12;
  const pts = points.filter((p) => p.puntaje != null).slice().reverse();
  if (pts.length < 2) return `<p class="muted small">Se necesitan al menos dos chequeos para dibujar la evolución.</p>`;
  const t0 = new Date(pts[0].fecha).getTime(), t1 = new Date(pts.at(-1).fecha).getTime() || t0 + 1;
  const X = (t) => pl + (W - pl - 10) * ((t - t0) / Math.max(t1 - t0, 1));
  const Y = (v) => pt + (H - pt - pb) * (1 - v / 100);
  let out = `<svg class="chart" viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="Evolución del puntaje de salud">`;
  for (const v of [0, 50, 80, 100]) out += `<line class="grid-l" x1="${pl}" x2="${W}" y1="${Y(v)}" y2="${Y(v)}"/><text x="${pl - 6}" y="${Y(v) + 4}" text-anchor="end">${v}</text>`;
  out += `<rect x="${pl}" y="${Y(100)}" width="${W - pl}" height="${Y(80) - Y(100)}" fill="var(--ok)" opacity=".07"/>`;
  const d = pts.map((p, i) => `${i ? "L" : "M"}${X(new Date(p.fecha).getTime()).toFixed(1)},${Y(p.puntaje).toFixed(1)}`).join(" ");
  out += `<path d="${d}" fill="none" stroke="var(--accent)" stroke-width="2.5" stroke-linejoin="round"/>`;
  for (const p of pts) {
    const x = X(new Date(p.fecha).getTime()), y = Y(p.puntaje);
    out += `<circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="4.5" fill="var(--surface)" stroke="var(--accent)" stroke-width="2.5"><title>${fecha(p.fecha)}: ${p.puntaje}</title></circle>`;
  }
  out += `<text x="${pl}" y="${H - 6}">${fecha(pts[0].fecha)}</text><text x="${W}" y="${H - 6}" text-anchor="end">${fecha(pts.at(-1).fecha)}</text>`;
  return out + `</svg>`;
}

function rank(rows, label, value, fmt = nf) {
  if (!rows.length) return `<p class="muted small">Sin datos todavía.</p>`;
  const max = Math.max(1, ...rows.map((r) => Number(r[value]) || 0));
  return `<div class="rank">${rows.map((r) => `<div class="rank-row"><span class="label" title="${esc(r[label])}">${esc(r[label])}</span>
    <span class="bar"><i style="width:${(100 * (Number(r[value]) || 0) / max).toFixed(1)}%"></i></span><b class="num">${fmt(r[value])}</b></div>`).join("")}</div>`;
}

const scoreColor = (p) => p == null ? "var(--muted)" : p >= 80 ? "var(--ok)" : p >= 60 ? "var(--warn)" : "var(--crit)";

// ------------------------------------------------------------------------------------------------ estructura
let pendientes = 0;
function frame(active, inner) {
  const nav = [["resumen", "Resumen", "home"], ["autos", "Autos", "car"], ["solicitudes", "Solicitudes", "doc"], ["talleres", "Talleres", "tool"]];
  const dark = document.documentElement.dataset.theme === "dark";
  $root.innerHTML = `<div class="app">
    <aside class="side" id="side">
      <a class="brand" href="#/resumen">${LOGO(false)}<span class="brand-word">faro</span><span class="brand-tag">control</span></a>
      <nav aria-label="Secciones">${nav.map(([r, t, i]) => `<a href="#/${r}" class="${active === r ? "on" : ""}">${icon(i)}${t}${r === "talleres" && pendientes ? `<span class="n" title="Talleres por revisar">${pendientes}</span>` : ""}</a>`).join("")}</nav>
      <div class="foot">
        <button class="btn btn-ghost btn-sm" id="tema" type="button">${icon(dark ? "sun" : "moon", 18)} ${dark ? "Tema claro" : "Tema oscuro"}</button>
        <button class="btn btn-ghost btn-sm" id="salir" type="button">Cerrar sesión</button>
        <span>Los datos de conductores son anónimos: el VIN completo nunca se guarda.</span>
      </div>
    </aside>
    <div>
      <header class="top">
        <button class="btn btn-ghost btn-sm menu-btn" id="menu" type="button" aria-label="Abrir menú">${icon("menu")}</button>
        <form id="vinform" role="search">${icon("search", 18)}
          <input id="vin" name="vin" aria-label="Buscar un auto por VIN" placeholder="Buscar un auto por VIN (17 caracteres)" autocomplete="off" spellcheck="false" maxlength="24"></form>
      </header>
      <main class="content" id="content">${inner}</main>
    </div>
  </div>`;
  document.getElementById("tema").onclick = toggleTheme;
  document.getElementById("salir").onclick = async () => { await api.signOut(); if (!DEMO) location.hash = "#/"; route(); };
  const side = document.getElementById("side");
  document.getElementById("menu").onclick = () => {
    side.classList.add("open");
    const b = document.createElement("div"); b.className = "backdrop"; b.onclick = () => { side.classList.remove("open"); b.remove(); };
    document.body.appendChild(b);
  };
  document.getElementById("vinform").onsubmit = async (e) => {
    e.preventDefault();
    const vin = document.getElementById("vin").value;
    try {
      const r = await api.buscarVin(vin);
      if (r?.id) location.hash = `#/auto/${r.id}`;
      else toast(`No hay chequeos compartidos de ese VIN${r?.ficha ? ` (patrón ${r.patron} conocido)` : ""}.`);
    } catch (x) { toast(x.message); }
  };
}
const content = () => document.getElementById("content");
const errorBox = (x) => `<div class="notice is-crit">${icon("info")}<div>${esc(x.message || x)}</div></div>`;

// ------------------------------------------------------------------------------------------------ rutas
async function route() {
  const [, name = "", param = ""] = (location.hash || "#/").split("/");
  const session = await api.session();
  if (!session) return viewLogin();
  let ok = false;
  try { ok = await api.soyAdmin(); } catch { ok = false; }
  if (!ok) return viewSinAcceso(session);
  if (name === "auto" && param) return viewAuto(param);
  if (name === "autos") return viewAutos();
  if (name === "solicitud" && param) return viewSolicitud(param);
  if (name === "solicitudes") return viewSolicitudes();
  if (name === "talleres") return viewTalleres();
  return viewResumen();
}
window.addEventListener("hashchange", route);
api.onAuth?.(() => route());

function viewLogin() {
  $root.innerHTML = `<div class="auth-layout">
    <section class="night">
      <div>${LOGO(true).replace('width="42" height="26"', 'width="96" height="58"')}</div>
      <div><h1>El centro de control de Faro.</h1>
        <p class="lead" style="color:#C3D2E8">Escaneos, autos, talleres y cotizaciones en un solo lugar. Acceso solo para el equipo.</p></div>
      <div class="facts">
        <div class="fact"><b>2</b><span>candados: la verificación de Cloudflare y la de la base de datos.</span></div>
        <div class="fact"><b>0</b><span>VIN completos guardados: se busca por su huella cifrada.</span></div>
      </div>
    </section>
    <section class="auth-form"><div class="auth-card">
      <h2>Ingresar</h2>
      <form id="f" novalidate>
        <label class="field"><span>Correo</span><input name="email" type="email" required autocomplete="email"></label>
        <label class="field"><span>Contraseña</span><input name="password" type="password" required autocomplete="current-password"></label>
        <p class="form-error" role="alert"></p>
        <button class="btn btn-primary btn-block" type="submit">Ingresar</button>
      </form>
      <p class="small muted" style="margin-top:1rem"><a href="#" id="olvido">Olvidé mi contraseña</a></p>
    </div></section></div>`;
  const f = document.getElementById("f"), err = f.querySelector(".form-error");
  f.onsubmit = async (e) => {
    e.preventDefault(); err.textContent = "";
    const d = new FormData(f);
    try { await api.signIn(d.get("email"), d.get("password")); if (location.hash.startsWith("#/ingresar")) location.hash = "#/resumen"; else route(); } catch (x) { err.textContent = x.message; }
  };
  document.getElementById("olvido").onclick = async (e) => {
    e.preventDefault();
    const email = f.email.value;
    if (!email) { err.textContent = "Escribe tu correo arriba y vuelve a tocar el enlace."; return; }
    try { await api.reset(email); err.classList.add("form-ok"); err.textContent = "Te enviamos un correo para crear una nueva contraseña."; } catch (x) { err.textContent = x.message; }
  };
}

function viewSinAcceso(session) {
  $root.innerHTML = `<div class="auth-layout"><section class="night"><div>${LOGO(true)}</div><div><h1>Sin acceso</h1></div><div></div></section>
    <section class="auth-form"><div class="auth-card"><h2>Tu cuenta no es administradora</h2>
    <p class="muted">Ingresaste como <b>${esc(session.user?.email)}</b>. Para entrar, ese correo debe estar en la lista de administradores de Faro y tener el correo confirmado.</p>
    <button class="btn" id="salir" type="button">Usar otra cuenta</button></div></section></div>`;
  document.getElementById("salir").onclick = async () => { await api.signOut(); route(); };
}

// ------------------------------------------------------------------------------------------------ resumen
async function viewResumen() {
  frame("resumen", `<div class="page-head"><div><h1>Resumen</h1><p class="lead">Cómo va Faro en las últimas 12 semanas.</p></div></div>
    <div class="skeleton" style="height:120px"></div>`);
  let r;
  try { r = await api.resumen(); } catch (x) { content().innerHTML = errorBox(x); return; }
  pendientes = r.talleres?.pendiente || 0;
  frame("resumen", "");
  const serie = r.serie || [];
  const adjud = r.solicitudes ? Math.round(100 * r.adjudicadas / r.solicitudes) : null;
  const funnel = [["Escaneos", r.escaneos], ["Solicitudes", r.solicitudes], ["Con al menos una oferta", r.con_ofertas], ["Adjudicadas", r.adjudicadas]];
  const fmax = Math.max(1, ...funnel.map((f) => Number(f[1]) || 0));
  content().innerHTML = `
    <div class="page-head"><div><h1>Resumen</h1><p class="lead">Cómo va Faro en las últimas 12 semanas.</p></div>
      ${pendientes ? `<a class="btn btn-beam" href="#/talleres">Revisar ${pendientes} ${pendientes === 1 ? "taller nuevo" : "talleres nuevos"}</a>` : ""}</div>
    <section class="kpis" aria-label="Indicadores principales">
      <div class="kpi"><span>Autos en el dataset</span><b class="num">${nf(r.autos)}</b><small>${nf(r.escaneos)} chequeos en total</small></div>
      <div class="kpi"><span>Escaneos, 30 días</span><b class="num">${nf(r.escaneos_30d)}</b><small>${nf(r.escaneos_7d)} en los últimos 7</small>${sparkline(serie.map((s) => s.escaneos))}</div>
      <div class="kpi"><span>Salud promedio</span><b class="num" style="color:${scoreColor(r.puntaje_promedio)}">${r.puntaje_promedio ?? "–"}</b><small>de 100, últimos 90 días</small></div>
      <div class="kpi"><span>Solicitudes, 30 días</span><b class="num">${nf(r.solicitudes_30d)}</b><small>${nf(r.solicitudes_abiertas)} abiertas ahora</small>${sparkline(serie.map((s) => s.solicitudes), "var(--beam)")}</div>
      <div class="kpi"><span>Adjudicación</span><b class="num">${adjud == null ? "–" : adjud + " %"}</b><small>${nf(r.adjudicadas)} de ${nf(r.solicitudes)} solicitudes</small></div>
      <div class="kpi"><span>Trabajos aceptados</span><b class="num">${clpCorto(r.monto_aceptado)}</b><small>${clpCorto(r.monto_cotizado)} cotizados</small></div>
    </section>

    <div class="split" style="margin-top:1rem">
      <section class="panel">
        <div class="panel-head"><h2>Actividad por semana</h2>
          <div class="legend"><span><i style="background:var(--accent)"></i>Escaneos</span><span><i style="background:var(--beam)"></i>Solicitudes</span><span><i style="background:var(--ok)"></i>Cotizaciones</span></div></div>
        ${weeklyBars(serie, ["escaneos", "solicitudes", "cotizaciones"], ["Escaneos", "Solicitudes", "Cotizaciones"])}
      </section>
      <section class="panel">
        <div class="panel-head"><div><h2>Del escaneo al trabajo</h2><p class="small muted">Desde el inicio: cuántos avanzan en cada paso.</p></div></div>
        <div class="funnel">${funnel.map(([t, v], i) => `
          ${i ? `<div class="funnel-step">${funnel[i - 1][1] ? Math.round(100 * (Number(v) || 0) / funnel[i - 1][1]) : 0} % del paso anterior</div>` : ""}
          <div class="funnel-row"><span class="small">${t}</span><span class="bar"><i style="width:${(100 * (Number(v) || 0) / fmax).toFixed(1)}%;opacity:${1 - i * .18}"></i></span><b class="num">${nf(v)}</b></div>`).join("")}
        </div>
      </section>
    </div>

    <div class="cols-3" style="margin-top:1rem">
      <section class="panel"><div class="panel-head"><h2>Marcas</h2><span class="small muted">autos</span></div>${rank((r.marcas || []).map((m) => ({ ...m, marca: cap(m.marca) })), "marca", "autos")}</section>
      <section class="panel"><div class="panel-head"><h2>Códigos más vistos</h2><span class="small muted">veces</span></div>${rank(r.codigos || [], "codigo", "veces")}</section>
      <section class="panel"><div class="panel-head"><h2>Hallazgos sin código</h2><span class="small muted">veces</span></div>${rank((r.hallazgos || []).map((h) => ({ ...h, nombre: HALLAZGO[h.id] || h.id })), "nombre", "veces")}</section>
    </div>

    <section class="panel" style="margin-top:1rem">
      <div class="panel-head"><div><h2>Qué tan bien predice Faro</h2><p class="small muted">Reparaciones confirmadas por los talleres que el diagnóstico había anticipado.</p></div>
        ${r.acierto != null ? `<b class="display" style="font-size:var(--step-3)">${r.acierto} %</b>` : ""}</div>
      ${r.reparaciones ? `<p class="muted">${nf(r.reparaciones)} reparaciones registradas.</p>`
        : `<div class="notice">${icon("info")}<div>Todavía no hay reparaciones confirmadas. Se empiezan a registrar en la Fase 2, cuando los talleres cierren cada trabajo con lo que realmente repararon.</div></div>`}
    </section>`;
}

// ------------------------------------------------------------------------------------------------ autos
async function viewAutos() {
  frame("autos", `<div class="page-head"><div><h1>Autos</h1><p class="lead">Cada auto que compartió sus chequeos, con el último resultado.</p></div></div>
    <div class="panel"><div style="display:flex;gap:.8rem;flex-wrap:wrap;margin-bottom:1rem">
      <input id="q" placeholder="Filtrar por marca, modelo o año" style="max-width:340px" autocomplete="off"></div>
      <div id="tabla"><div class="skeleton" style="height:200px"></div></div></div>`);
  const draw = async (q) => {
    let r;
    try { r = await api.autos(q); } catch (x) { document.getElementById("tabla").innerHTML = errorBox(x); return; }
    const rows = r.autos || [];
    if (!rows.length) { document.getElementById("tabla").innerHTML = `<div class="empty"><h3>Sin autos${q ? " para ese filtro" : " todavía"}</h3><p>Aparecen cuando un conductor activa “Compartir diagnósticos anónimos” en la app.</p></div>`; return; }
    document.getElementById("tabla").innerHTML = `<p class="small muted" style="margin:0 0 .6rem">${nf(r.total)} ${r.total === 1 ? "auto" : "autos"}</p>
      <div class="table-wrap"><table class="grid"><thead><tr><th>Auto</th><th>Motor</th><th class="r">Chequeos</th><th class="r">Km</th><th>Último</th><th class="r">Salud</th><th>Códigos</th></tr></thead><tbody>
      ${rows.map((a) => `<tr class="is-link" data-id="${esc(a.id)}">
        <td><b>${esc(cap(a.marca))} ${esc(cap(a.modelo))}</b> <span class="muted">${esc(a.anio || "")}</span></td>
        <td class="muted small">${[a.cilindrada ? Number(a.cilindrada).toFixed(1) + " L" : "", FUEL[a.combustible] || ""].filter(Boolean).join(", ")}</td>
        <td class="r num">${nf(a.chequeos)}</td><td class="r num">${a.km ? nf(a.km) : "–"}</td><td class="small muted">${fecha(a.ultimo)}</td>
        <td class="r"><b class="num" style="color:${scoreColor(a.puntaje)}">${a.puntaje ?? "–"}</b></td>
        <td>${(a.codigos || []).slice(0, 3).map((c) => `<span class="code">${esc(c)}</span>`).join(" ")}</td></tr>`).join("")}
      </tbody></table></div>`;
    document.querySelectorAll("tr[data-id]").forEach((tr) => tr.onclick = () => { location.hash = `#/auto/${tr.dataset.id}`; });
  };
  let t; document.getElementById("q").oninput = (e) => { clearTimeout(t); t = setTimeout(() => draw(e.target.value), 300); };
  draw("");
}

async function viewAuto(id) {
  frame("autos", `<div class="skeleton" style="height:240px"></div>`);
  let r;
  try { r = await api.auto(id); } catch (x) { content().innerHTML = errorBox(x); return; }
  if (!r) { content().innerHTML = `<a class="back btn btn-ghost btn-sm" href="#/autos">${icon("back", 18)} Autos</a>` + errorBox("Auto no encontrado."); return; }
  const a = r.auto, ch = r.chequeos || [];
  const ult = ch[0];
  const kms = ch.filter((c) => c.km).map((c) => c.km);
  content().innerHTML = `
    <a class="btn btn-ghost btn-sm" href="#/autos" style="margin-bottom:1rem">${icon("back", 18)} Autos</a>
    <div class="page-head"><div><h1>${esc(cap(a.make))} ${esc(cap(a.model))} <span class="muted" style="font-weight:600">${esc(a.year || "")}</span></h1>
      <p class="lead">${[a.displacement_l ? Number(a.displacement_l).toFixed(1) + " L" : "", FUEL[a.fuel] || "", a.aspiration === "TURBO" ? "turbo" : ""].filter(Boolean).join(", ")}. Registrado el ${fecha(a.created_at)}.</p></div></div>
    <section class="kpis" style="grid-template-columns:repeat(4,minmax(0,1fr))">
      <div class="kpi"><span>Chequeos</span><b class="num">${ch.length}</b></div>
      <div class="kpi"><span>Salud actual</span><b class="num" style="color:${scoreColor(ult?.puntaje)}">${ult?.puntaje ?? "–"}</b></div>
      <div class="kpi"><span>Kilometraje</span><b class="num">${kms.length ? nf(kms[0]) : "–"}</b><small>${kms.length > 1 ? `+${nf(kms[0] - kms.at(-1))} km desde el primero` : ""}</small></div>
      <div class="kpi"><span>Cotizaciones y reparaciones</span><b class="num">${(r.cotizaciones || []).length + (r.reparaciones || []).length}</b></div>
    </section>
    <section class="panel" style="margin-top:1rem"><div class="panel-head"><h2>Evolución de la salud</h2><span class="small muted">franja verde: 80 a 100</span></div>${scoreLine(ch)}</section>
    <section class="panel"><div class="panel-head"><h2>Chequeos</h2></div>
      <div class="timeline">${ch.map((c, i) => `<details class="session" ${i === 0 ? "open" : ""}>
        <summary><span class="small">${fechaHora(c.fecha)}</span><span class="score" style="color:${scoreColor(c.puntaje)}">${c.puntaje ?? "–"}</span>
          <span>${(c.hallazgos || []).slice(0, 3).map((h) => esc(HALLAZGO[h.id] || h.title || h.id)).join(", ") || `<span class="muted">Sin hallazgos</span>`}</span>
          <span>${[...(c.codigos || []), ...(c.pendientes || [])].slice(0, 3).map((x) => `<span class="code">${esc(x)}</span>`).join(" ")}</span></summary>
        <div class="body">
          <div class="kv">
            <div><span>Kilometraje</span><b class="num">${c.km ? nf(c.km) + " km" : "–"}</b> <span>${esc({ ecu: "del computador", dashboard: "del tablero", unknown: "" }[c.fuente_km] || "")}</span></div>
            <div><span>Confianza</span><b>${esc({ HIGH: "Alta", MEDIUM: "Media", LOW: "Baja" }[c.confianza] || c.confianza || "–")}</b></div>
            <div><span>Lecturas</span><b class="num">${nf(c.muestras)}</b></div>
            <div><span>Versión de la app</span><b>${esc(c.version || "–")}</b></div>
          </div>
          ${(c.hallazgos || []).length ? `<div><h3 style="margin-bottom:.5rem">Hallazgos</h3><table class="grid"><tbody>${c.hallazgos.map((h) => `<tr><td>${esc(HALLAZGO[h.id] || h.title || h.id)}</td><td class="small muted">${esc((h.causes || []).slice(0, 2).map((x) => x.key).join(", "))}</td><td class="r"><span class="badge ${{ CRITICAL: "is-crit", WARNING: "is-warn", WATCH: "is-info" }[h.severity] || ""}">${esc({ CRITICAL: "Urgente", WARNING: "Revisar", WATCH: "Vigilar", INFO: "Info" }[h.severity] || h.severity || "")}</span></td></tr>`).join("")}</tbody></table></div>` : ""}
          ${c.sensores && Object.keys(c.sensores).length ? `<div><h3 style="margin-bottom:.5rem">Promedios de sensores</h3><div class="kv">${Object.entries(c.sensores).slice(0, 24).map(([k, v]) => `<div><span>${esc(k)}</span><b class="num">${esc(typeof v === "number" ? (Math.round(v * 10) / 10).toLocaleString("es-CL") : JSON.stringify(v))}</b></div>`).join("")}</div></div>` : ""}
        </div></details>`).join("") || `<p class="muted">Sin chequeos.</p>`}</div>
    </section>`;
}

// ------------------------------------------------------------------------------------------------ solicitudes
const SOL_ESTADO = { abierta: ["is-info", "Abierta"], adjudicada: ["is-ok", "Adjudicada"], cancelada: ["", "Cancelada"], vencida: ["is-warn", "Vencida"] };
let filtroSol = "";
async function viewSolicitudes() {
  frame("solicitudes", `<div class="page-head"><div><h1>Solicitudes de cotización</h1><p class="lead">Lo que piden los conductores y cómo responden los talleres.</p></div></div>
    <div class="panel"><div class="chips-filter" id="chips" style="margin-bottom:1rem">
      ${[["", "Todas"], ["abierta", "Abiertas"], ["adjudicada", "Adjudicadas"], ["vencida", "Vencidas"], ["cancelada", "Canceladas"]].map(([k, t]) => `<button type="button" data-k="${k}" class="${filtroSol === k ? "on" : ""}">${t}</button>`).join("")}</div>
    <div id="tabla"><div class="skeleton" style="height:200px"></div></div></div>`);
  document.querySelectorAll("#chips button").forEach((b) => b.onclick = () => { filtroSol = b.dataset.k; viewSolicitudes(); });
  let rows;
  try { rows = await api.solicitudes(filtroSol); } catch (x) { document.getElementById("tabla").innerHTML = errorBox(x); return; }
  if (!rows.length) { document.getElementById("tabla").innerHTML = `<div class="empty"><h3>Sin solicitudes</h3><p>Aparecen cuando un conductor pide cotización desde la app.</p></div>`; return; }
  document.getElementById("tabla").innerHTML = `<div class="table-wrap"><table class="grid"><thead><tr><th>Fecha</th><th>Auto</th><th>Problema principal</th><th>Comuna</th><th class="r">Ofertas</th><th class="r">Mejor precio</th><th>Estado</th></tr></thead><tbody>
    ${rows.map((s) => { const [k, t] = SOL_ESTADO[s.estado] || ["", s.estado]; const v = s.vehiculo || {};
      return `<tr class="is-link" data-id="${esc(s.id)}"><td class="small muted">${fechaHora(s.creado)}</td>
      <td><b>${esc(v.make || "")} ${esc(v.model || "")}</b> <span class="muted">${esc(v.year || "")}</span></td>
      <td>${esc(s.resumen || "Revisión general")}</td><td>${esc(s.comuna)}</td><td class="r num">${nf(s.ofertas)}</td>
      <td class="r num">${s.aceptada ? `<b class="ok">${clp(s.aceptada)}</b>` : s.mejor ? clp(s.mejor) : "–"}</td><td><span class="badge ${k}">${t}</span></td></tr>`; }).join("")}
    </tbody></table></div>`;
  document.querySelectorAll("tr[data-id]").forEach((tr) => tr.onclick = () => { location.hash = `#/solicitud/${tr.dataset.id}`; });
}

async function viewSolicitud(id) {
  frame("solicitudes", `<div class="skeleton" style="height:240px"></div>`);
  let s;
  try { s = await api.solicitud(id); } catch (x) { content().innerHTML = errorBox(x); return; }
  if (!s) { content().innerHTML = errorBox("Solicitud no encontrada."); return; }
  const v = s.vehiculo || {}, d = s.diagnostico || {};
  const cot = s.cotizaciones || [];
  const vigentes = cot.filter((c) => c.estado !== "retirada");
  const mejor = vigentes.length ? Math.min(...vigentes.map((c) => Number(c.total))) : null;
  const vencida = s.estado === "abierta" && new Date(s.expira) < new Date();
  const [k, t] = SOL_ESTADO[vencida ? "vencida" : s.estado] || ["", s.estado];
  content().innerHTML = `
    <a class="btn btn-ghost btn-sm" href="#/solicitudes" style="margin-bottom:1rem">${icon("back", 18)} Solicitudes</a>
    <div class="page-head"><div><h1>${esc(v.make || "")} ${esc(v.model || "")} <span class="muted" style="font-weight:600">${esc(v.year || "")}</span></h1>
      <p class="lead">${esc(s.comuna)}, pedida el ${fechaHora(s.creado)} y con plazo hasta el ${fechaHora(s.expira)}</p></div><span class="badge ${k}">${t}</span></div>
    <div class="split">
      <section class="panel">
        <div class="panel-head"><h2>Ofertas de talleres</h2><span class="small muted">${vigentes.length} vigentes</span></div>
        ${cot.length ? `<div class="table-wrap"><table class="grid"><thead><tr><th>Taller</th><th class="r">Total</th><th class="r">Plazo</th><th>Estado</th></tr></thead><tbody>
          ${cot.map((c) => `<tr class="${Number(c.total) === mejor && c.estado !== "retirada" ? "offer-best" : ""}"><td><b>${esc(c.taller)}</b><div class="small muted">${esc(c.comuna)}${c.retiro ? ", con retiro" : ""}</div>
            ${c.mensaje ? `<div class="small" style="margin-top:.3rem">${esc(c.mensaje)}</div>` : ""}
            <div class="small muted" style="margin-top:.3rem">${(c.items || []).map((it) => `${esc(it.nombre)}: ${clp((Number(it.repuestos_clp) || 0) + (Number(it.mano_obra_clp) || 0))}`).join("; ")}</div></td>
            <td class="r num"><b>${clp(c.total)}</b></td><td class="r num">${c.plazo_dias === 0 ? "mismo día" : `${c.plazo_dias} d`}</td>
            <td><span class="badge ${{ aceptada: "is-ok", rechazada: "", retirada: "", enviada: "is-info" }[c.estado] || ""}">${esc({ aceptada: "Elegida", rechazada: "No elegida", retirada: "Retirada", enviada: "Enviada" }[c.estado] || c.estado)}</span></td></tr>`).join("")}
          </tbody></table></div>` : `<div class="empty"><h3>Sin ofertas todavía</h3><p>Ningún taller cercano ha cotizado.</p></div>`}
      </section>
      <section class="panel">
        <h2>Diagnóstico enviado</h2>
        ${s.nota ? `<p style="margin:.6rem 0 0">“${esc(s.nota)}”</p>` : ""}
        ${d.expert?.summary ? `<p class="muted" style="margin:.8rem 0 0">${esc(d.expert.summary)}</p>` : ""}
        <ul style="margin:.8rem 0 0;padding-left:1.1rem">${(d.findings || []).map((f) => `<li>${esc(f.title)}</li>`).join("") || "<li class='muted'>Sin hallazgos</li>"}</ul>
        ${(d.dtcs || []).length ? `<div style="margin-top:.8rem">${d.dtcs.map((c) => `<span class="code">${esc(c.code || c)}</span>`).join(" ")}</div>` : ""}
        <div class="kv" style="margin-top:1rem"><div><span>Cliente</span><b>${esc(s.contacto?.nombre)}</b></div><div><span>Teléfono</span><b class="num">${esc(s.contacto?.telefono)}</b></div></div>
        <p class="small muted" style="margin:.6rem 0 0">El contacto se muestra enmascarado: solo lo ve completo el taller elegido.</p>
      </section>
    </div>`;
}

// ------------------------------------------------------------------------------------------------ talleres
let filtroTal = "";
async function viewTalleres() {
  frame("talleres", `<div class="page-head"><div><h1>Talleres</h1><p class="lead">Revisa cada registro antes de aprobarlo: los conductores confían en que Faro los verificó.</p></div></div>
    <div id="tmap"></div>
    <div class="panel"><div class="chips-filter" id="chips" style="margin-bottom:1rem">
      ${[["", "Todos"], ["pendiente", "Por revisar"], ["aprobado", "Aprobados"], ["suspendido", "Suspendidos"]].map(([k, t]) => `<button type="button" data-k="${k}" class="${filtroTal === k ? "on" : ""}">${t}</button>`).join("")}</div>
    <div id="tabla"><div class="skeleton" style="height:200px"></div></div></div>`);
  document.querySelectorAll("#chips button").forEach((b) => b.onclick = () => { filtroTal = b.dataset.k; viewTalleres(); });
  let rows;
  try { rows = await api.talleres(filtroTal); } catch (x) { document.getElementById("tabla").innerHTML = errorBox(x); return; }
  if (!filtroTal) { pendientes = rows.filter((t) => t.estado === "pendiente").length; document.querySelector('.side nav a[href="#/talleres"]').innerHTML = `${icon("tool")}Talleres${pendientes ? `<span class="n">${pendientes}</span>` : ""}`; }
  if (window.L && rows.some((t) => t.lat)) {
    const map = L.map("tmap", { scrollWheelZoom: false });
    const t = window.FARO_CONFIG?.mapTiles || { url: "https://tile.openstreetmap.org/{z}/{x}/{y}.png", attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>' };
    L.tileLayer(t.url, { maxZoom: 19, attribution: t.attribution, className: "osm-tiles" }).addTo(map);
    const pts = [];
    for (const t of rows) if (t.lat) {
      const c = { aprobado: "#3DD68C", pendiente: "#F5B544", suspendido: "#FF6B78" }[t.estado];
      L.circle([t.lat, t.lng], { radius: t.radio_km * 1000, color: c, weight: 1, fillOpacity: .04 }).addTo(map);
      L.circleMarker([t.lat, t.lng], { radius: 7, color: "#fff", weight: 2, fillColor: c, fillOpacity: 1 }).addTo(map).bindTooltip(t.nombre);
      pts.push([t.lat, t.lng]);
    }
    map.fitBounds(pts, { padding: [40, 40], maxZoom: 12 });
  } else document.getElementById("tmap").remove();
  if (!rows.length) { document.getElementById("tabla").innerHTML = `<div class="empty"><h3>Sin talleres en esta vista</h3><p>Los talleres se registran en el portal para talleres.</p></div>`; return; }
  const est = { pendiente: ["is-warn", "Por revisar"], aprobado: ["is-ok", "Aprobado"], suspendido: ["is-crit", "Suspendido"] };
  document.getElementById("tabla").innerHTML = `<div class="table-wrap"><table class="grid"><thead><tr><th>Taller</th><th>Contacto</th><th>Atiende</th><th class="r">Cotizaciones</th><th class="r">Ganadas</th><th>Estado</th><th class="r">Acciones</th></tr></thead><tbody>
    ${rows.map((t) => `<tr><td><b>${esc(t.nombre)}</b><div class="small muted">${esc(t.direccion)}${t.direccion ? ", " : ""}${esc(t.comuna)}. Registrado el ${fecha(t.creado)}</div></td>
      <td class="small"><a href="tel:${esc(t.telefono)}">${esc(t.telefono)}</a><div class="muted">${esc(t.email || "")}</div></td>
      <td class="small">${esc((t.especialidades || []).join(", ") || "General")}<div class="muted">${esc((t.marcas || []).join(", ") || "Todas las marcas")}, ${esc(t.radio_km)} km${t.retiro ? ", con retiro" : ""}</div></td>
      <td class="r num">${nf(t.cotizaciones)}</td><td class="r num">${nf(t.ganadas)}<div class="small muted">${t.monto_ganado ? clpCorto(t.monto_ganado) : ""}</div></td>
      <td><span class="badge ${est[t.estado]?.[0] || ""}">${est[t.estado]?.[1] || esc(t.estado)}</span></td>
      <td><div class="row-actions">
        ${t.estado !== "aprobado" ? `<button class="btn btn-primary btn-sm" data-act="aprobado" data-id="${esc(t.id)}" type="button">Aprobar</button>` : ""}
        ${t.estado === "aprobado" ? `<button class="btn btn-danger btn-sm" data-act="suspendido" data-id="${esc(t.id)}" type="button">Suspender</button>` : ""}
        ${t.estado === "suspendido" ? `<button class="btn btn-sm" data-act="pendiente" data-id="${esc(t.id)}" type="button">Volver a revisar</button>` : ""}
      </div></td></tr>`).join("")}</tbody></table></div>`;
  document.querySelectorAll("[data-act]").forEach((b) => b.onclick = async () => {
    const nombre = rows.find((t) => t.id === b.dataset.id)?.nombre;
    let motivo = "";
    if (b.dataset.act === "suspendido") { motivo = prompt(`¿Por qué suspendes a ${nombre}? (queda registrado)`) ?? null; if (motivo === null) return; }
    b.disabled = true;
    try {
      await api.estadoTaller(b.dataset.id, b.dataset.act, motivo);
      toast({ aprobado: `${nombre} aprobado`, suspendido: `${nombre} suspendido`, pendiente: `${nombre} vuelve a revisión` }[b.dataset.act]);
      viewTalleres();
    } catch (x) { toast(x.message); b.disabled = false; }
  });
}

// ------------------------------------------------------------------------------------------------ modo demo
function demoApi() {
  let seed = 7;
  const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  const pick = (a) => a[Math.floor(rnd() * a.length)];
  const DAY = 864e5, now = Date.now();
  const modelos = [["mitsubishi", "montero", "DIESEL", 3.2], ["toyota", "hilux", "DIESEL", 2.4], ["hyundai", "accent", "GASOLINE", 1.6], ["chevrolet", "sail", "GASOLINE", 1.4],
    ["suzuki", "swift", "GASOLINE", 1.2], ["kia", "rio", "GASOLINE", 1.4], ["nissan", "navara", "DIESEL", 2.3], ["mg", "zs", "GASOLINE", 1.5], ["peugeot", "208", "GASOLINE", 1.2]];
  const hall = Object.keys(HALLAZGO), cods = ["P0171", "P0302", "P0420", "P0128", "P2463", "P0299", "P0087", "P0562", "P0401"];
  const autos = Array.from({ length: 64 }, (_, i) => {
    const [make, model, fuel, cc] = pick(modelos);
    const n = 1 + Math.floor(rnd() * 7);
    let km = 40000 + Math.floor(rnd() * 160000), score = 60 + Math.floor(rnd() * 38);
    const start = now - Math.floor((2 + rnd() * 78) * DAY);
    const chequeos = Array.from({ length: n }, (_, j) => {
      km += Math.floor(300 + rnd() * 900); score = Math.max(35, Math.min(99, score + Math.round((rnd() - .55) * 8)));
      const hs = rnd() < .5 ? [pick(hall)] : rnd() < .3 ? [pick(hall), pick(hall)] : [];
      return { id: `c${i}-${j}`, fecha: new Date(start + j * 7 * DAY + rnd() * DAY).toISOString(), km, fuente_km: rnd() < .3 ? "ecu" : "dashboard", puntaje: score, confianza: pick(["HIGH", "MEDIUM"]),
        codigos: rnd() < .25 ? [pick(cods)] : [], pendientes: rnd() < .15 ? [pick(cods)] : [], hallazgos: hs.map((id) => ({ id, severity: pick(["WATCH", "WARNING", "WARNING", "CRITICAL"]), causes: [{ key: "fuel_filter" }] })),
        sensores: { coolant_max: 88 + rnd() * 10, idle_rpm: 760 + rnd() * 80, ltft_b1: (rnd() - .5) * 14, resting_v: 12.2 + rnd() * .6 }, muestras: 300 + Math.floor(rnd() * 900), version: pick(["0.10.0", "0.11.0"]) };
    }).filter((c) => new Date(c.fecha) <= now).reverse();
    return { id: `a${i}`, make, model, year: 2008 + Math.floor(rnd() * 17), fuel, displacement_l: cc, aspiration: fuel === "DIESEL" ? "TURBO" : "NATURAL", created_at: chequeos.at(-1).fecha, chequeos };
  });
  autos[0] = { ...autos[0], make: "mitsubishi", model: "montero", year: 2015, fuel: "DIESEL", displacement_l: 3.2, aspiration: "TURBO" };
  const talleres = [
    { id: "t1", nombre: "Taller Los Andes", telefono: "+56 9 2233 4455", email: "contacto@tallerlosandes.cl", direccion: "Av. Irarrázaval 2450", comuna: "Ñuñoa", lat: -33.4545, lng: -70.598, radio_km: 12, marcas: [], especialidades: ["Diésel", "Inyección"], retiro: true, estado: "aprobado", creado: new Date(now - 40 * DAY).toISOString(), cotizaciones: 23, ganadas: 9, monto_ganado: 2140000 },
    { id: "t2", nombre: "Mecánica Providencia", telefono: "+56 9 5566 7788", email: "hola@mecprovidencia.cl", direccion: "Condell 1180", comuna: "Providencia", lat: -33.437, lng: -70.616, radio_km: 8, marcas: ["Toyota", "Hyundai"], especialidades: ["Mantención"], retiro: false, estado: "aprobado", creado: new Date(now - 33 * DAY).toISOString(), cotizaciones: 17, ganadas: 5, monto_ganado: 980000 },
    { id: "t3", nombre: "Electro Auto Macul", telefono: "+56 9 9911 2233", email: "electroauto@gmail.com", direccion: "Av. Macul 3021", comuna: "Macul", lat: -33.49, lng: -70.598, radio_km: 15, marcas: [], especialidades: ["Electricidad"], retiro: false, estado: "pendiente", creado: new Date(now - 1 * DAY).toISOString(), cotizaciones: 0, ganadas: 0, monto_ganado: 0 },
    { id: "t4", nombre: "Servicio Diésel Maipú", telefono: "+56 9 7788 1122", email: "diesel.maipu@gmail.com", direccion: "Pajaritos 4100", comuna: "Maipú", lat: -33.51, lng: -70.757, radio_km: 20, marcas: ["Mitsubishi", "Nissan"], especialidades: ["Diésel", "Turbo"], retiro: true, estado: "pendiente", creado: new Date(now - 2 * DAY).toISOString(), cotizaciones: 0, ganadas: 0, monto_ganado: 0 },
    { id: "t5", nombre: "Frenos Express La Florida", telefono: "+56 9 3344 9900", email: "", direccion: "Vicuña Mackenna 7200", comuna: "La Florida", lat: -33.52, lng: -70.598, radio_km: 10, marcas: [], especialidades: ["Frenos", "Suspensión"], retiro: false, estado: "suspendido", creado: new Date(now - 60 * DAY).toISOString(), cotizaciones: 6, ganadas: 1, monto_ganado: 120000 },
  ];
  const comunas = ["Ñuñoa", "Providencia", "Macul", "La Reina", "Las Condes", "Santiago", "Maipú", "La Florida"];
  const problemas = ["Presión del riel de combustible baja en ralentí", "Mezcla pobre", "Falla de encendido en el cilindro 2", "Catalizador con baja eficiencia", "Batería débil", "Turbo no alcanza la presión pedida", "Revisión general"];
  const solicitudes = Array.from({ length: 38 }, (_, i) => {
    const a = pick(autos), creado = now - Math.floor(rnd() * 80 * DAY);
    const nOf = Math.floor(rnd() * 4);
    const cot = Array.from({ length: nOf }, (_, j) => { const t = talleres[j % 2 === 0 ? 0 : 1 + (j % 2)]; const total = 60000 + Math.round(rnd() * 40) * 10000;
      return { id: `q${i}-${j}`, taller: t.nombre, comuna: t.comuna, total, plazo_dias: Math.floor(rnd() * 4), retiro: t.retiro && rnd() < .5, mensaje: rnd() < .5 ? "Garantía de 3 meses en mano de obra." : "",
        items: [{ nombre: "Diagnóstico y reparación", repuestos_clp: Math.round(total * .6), mano_obra_clp: Math.round(total * .4) }], estado: "enviada", creado: new Date(creado + (j + 1) * 3600e3).toISOString() }; });
    let estado = creado + 3 * DAY < now ? (nOf && rnd() < .55 ? "adjudicada" : rnd() < .2 ? "cancelada" : "abierta") : "abierta";
    if (estado === "adjudicada") { cot.sort((x, y) => x.total - y.total)[0].estado = "aceptada"; cot.slice(1).forEach((c) => c.estado = "rechazada"); }
    return { id: `s${i}`, creado: new Date(creado).toISOString(), expira: new Date(creado + 3 * DAY).toISOString(), estado, comuna: pick(comunas), lat: -33.45, lng: -70.6,
      vehiculo: { make: cap(a.make), model: cap(a.model), year: a.year }, nota: rnd() < .4 ? "Le cuesta partir en las mañanas." : "",
      diagnostico: { findings: [{ title: pick(problemas) }], dtcs: rnd() < .3 ? [{ code: pick(cods) }] : [] }, contacto: { nombre: "C•••", telefono: "•••••••••" + Math.floor(100 + rnd() * 899) }, cotizaciones: cot };
  });
  const allCh = autos.flatMap((a) => a.chequeos);
  const week = (t) => { const d = new Date(t); d.setHours(0, 0, 0, 0); d.setDate(d.getDate() - ((d.getDay() + 6) % 7)); return d.getTime(); };
  const count = (arr, key) => { const m = {}; for (const x of arr) m[x[key]] = (m[x[key]] || 0) + 1; return Object.entries(m).sort((a, b) => b[1] - a[1]); };
  const solEstado = (s) => s.estado === "abierta" && new Date(s.expira) < now ? "vencida" : s.estado;
  return {
    async session() { return location.hash.startsWith("#/ingresar") || location.hash.startsWith("#/registro") ? null : { user: { email: "demo@faro.cl" } }; },
    async signIn() {}, async reset() {}, async signOut() { location.hash = "#/ingresar"; },
    async soyAdmin() { return true; },
    async resumen() {
      const w0 = week(now);
      const cotz = solicitudes.flatMap((s) => s.cotizaciones);
      return {
        autos: autos.length, escaneos: allCh.length,
        escaneos_7d: allCh.filter((c) => now - new Date(c.fecha) < 7 * DAY).length,
        escaneos_30d: allCh.filter((c) => now - new Date(c.fecha) < 30 * DAY).length,
        puntaje_promedio: Math.round(allCh.reduce((a, c) => a + c.puntaje, 0) / allCh.length),
        talleres: Object.fromEntries(count(talleres, "estado")),
        solicitudes: solicitudes.length, solicitudes_30d: solicitudes.filter((s) => now - new Date(s.creado) < 30 * DAY).length,
        solicitudes_abiertas: solicitudes.filter((s) => solEstado(s) === "abierta").length,
        adjudicadas: solicitudes.filter((s) => s.estado === "adjudicada").length,
        con_ofertas: solicitudes.filter((s) => s.cotizaciones.length).length, cotizaciones: cotz.length,
        monto_cotizado: cotz.reduce((a, c) => a + c.total, 0), monto_aceptado: cotz.filter((c) => c.estado === "aceptada").reduce((a, c) => a + c.total, 0),
        reparaciones: 0, acierto: null,
        serie: Array.from({ length: 12 }, (_, i) => { const w = w0 - (11 - i) * 7 * DAY;
          return { semana: new Date(w).toISOString().slice(0, 10), escaneos: allCh.filter((c) => week(c.fecha) === w).length,
            solicitudes: solicitudes.filter((s) => week(s.creado) === w).length, cotizaciones: cotz.filter((c) => week(c.creado) === w).length }; }),
        marcas: count(autos, "make").slice(0, 8).map(([marca, n]) => ({ marca, autos: n })),
        codigos: count(allCh.flatMap((c) => [...c.codigos, ...c.pendientes]).map((c) => ({ c })), "c").slice(0, 8).map(([codigo, veces]) => ({ codigo, veces })),
        hallazgos: count(allCh.flatMap((c) => c.hallazgos), "id").slice(0, 8).map(([id, veces]) => ({ id, veces })),
      };
    },
    async autos(q) {
      const f = autos.filter((a) => `${a.make} ${a.model} ${a.year}`.includes((q || "").toLowerCase()));
      return { total: f.length, autos: f.map((a) => ({ id: a.id, marca: a.make, modelo: a.model, anio: a.year, combustible: a.fuel, cilindrada: a.displacement_l, chequeos: a.chequeos.length,
        ultimo: a.chequeos[0].fecha, puntaje: a.chequeos[0].puntaje, km: a.chequeos[0].km, codigos: [...a.chequeos[0].codigos, ...a.chequeos[0].pendientes] })).sort((x, y) => y.ultimo.localeCompare(x.ultimo)) };
    },
    async auto(id) { const a = autos.find((x) => x.id === id); return a && { auto: a, chequeos: a.chequeos, reparaciones: [], cotizaciones: [] }; },
    async buscarVin(vin) { if (String(vin).replace(/\W/g, "").length !== 17) throw new Error("El VIN debe tener 17 caracteres"); return { id: "a0", patron: vin.slice(0, 11) }; },
    async talleres(estado) { return talleres.filter((t) => !estado || t.estado === estado).sort((a, b) => (b.estado === "pendiente") - (a.estado === "pendiente")); },
    async estadoTaller(id, estado) { talleres.find((t) => t.id === id).estado = estado; },
    async solicitudes(estado) {
      return solicitudes.filter((s) => !estado || solEstado(s) === estado).sort((a, b) => b.creado.localeCompare(a.creado)).map((s) => { const v = s.cotizaciones.filter((c) => c.estado !== "retirada");
        return { ...s, estado: solEstado(s), ofertas: v.length, mejor: v.length ? Math.min(...v.map((c) => c.total)) : null, aceptada: s.cotizaciones.find((c) => c.estado === "aceptada")?.total || null, resumen: s.diagnostico.findings[0].title }; });
    },
    async solicitud(id) { return solicitudes.find((s) => s.id === id); },
  };
}

route();
