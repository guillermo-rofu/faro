// Faro · Portal de talleres. Una sola página: rutas con #/…, datos vía Supabase (o datos de ejemplo con ?demo).
// Todo texto que viene de la base se inserta escapado (esc) para evitar inyección de HTML.

const DEMO = new URLSearchParams(location.search).has("demo");
const REPAIRS = window.FARO_REPAIRS || {};
const $app = document.getElementById("app");
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const clp = (n) => "$" + Math.round(Number(n) || 0).toLocaleString("es-CL");
const fecha = (s) => new Date(s).toLocaleString("es-CL", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
const horasRestantes = (s) => Math.max(0, Math.round((new Date(s) - Date.now()) / 3600000));
const SEV = { INFO: ["Info", "muted"], WATCH: ["Vigilar", "navy"], WARNING: ["Revisar", "warn"], CRITICAL: ["Urgente", "crit"] };
const sevPill = (s) => { const [t, c] = SEV[s] || SEV.WATCH; return `<span class="pill ${c}">${t}</span>`; };
const vehiculoTxt = (v) => [v.make, v.model, v.year, v.displacementL ? `${Number(v.displacementL).toFixed(1)} L` : "",
  { DIESEL: "diésel", GASOLINE: "bencina", HYBRID: "híbrido" }[v.fuel] || "", v.km ? `${Number(v.km).toLocaleString("es-CL")} km` : ""]
  .filter(Boolean).map(esc).join(" · ");

// ------------------------------------------------------------------------------------------------ datos
let api;
if (DEMO) {
  document.getElementById("demo-banner").hidden = false;
  api = demoApi();
} else {
  const { createClient } = await import("https://cdn.jsdelivr.net/npm/@supabase/supabase-js@2/+esm");
  const sb = createClient(window.FARO_CONFIG.supabaseUrl, window.FARO_CONFIG.supabaseKey);
  const must = ({ data, error }) => { if (error) throw new Error(traducir(error.message)); return data; };
  api = {
    async session() { return (await sb.auth.getSession()).data.session; },
    onAuth(cb) { sb.auth.onAuthStateChange(() => cb()); },
    async signIn(email, password) { must(await sb.auth.signInWithPassword({ email, password })); },
    async signUp(email, password) {
      const data = must(await sb.auth.signUp({ email, password, options: { emailRedirectTo: location.origin + location.pathname } }));
      return !data.session;   // true = debe confirmar el correo
    },
    async reset(email) { must(await sb.auth.resetPasswordForEmail(email, { redirectTo: location.origin + location.pathname })); },
    async signOut() { await sb.auth.signOut(); },
    async myTaller() { return must(await sb.from("talleres").select("*").limit(1))[0] || null; },
    async saveTaller(t) {
      const user = (await sb.auth.getUser()).data.user;
      const row = { ...t, owner: user.id, email: user.email };
      delete row.estado; delete row.id; delete row.creado;
      const existing = await this.myTaller();
      if (existing) must(await sb.from("talleres").update(row).eq("id", existing.id));
      else must(await sb.from("talleres").insert(row));
    },
    async cercanas() { return must(await sb.rpc("solicitudes_cercanas")); },
    async detalle(id) { return must(await sb.rpc("detalle_solicitud", { p_id: id })); },
    async cotizar(id, items, plazo, retiro, mensaje) {
      return must(await sb.rpc("cotizar", { p_solicitud: id, p_items: items, p_plazo_dias: plazo, p_retiro: retiro, p_mensaje: mensaje }));
    },
    async retirar(id) { must(await sb.rpc("retirar_cotizacion", { p_id: id })); },
    async mias() { return must(await sb.rpc("mis_cotizaciones")); },
  };
}

function traducir(m) {
  const t = {
    "Invalid login credentials": "Correo o contraseña incorrectos.",
    "Email not confirmed": "Confirma tu correo: te enviamos un enlace al registrarte.",
    "User already registered": "Ese correo ya tiene cuenta. Ingresa o recupera tu contraseña.",
    "Password should be at least 6 characters": "La contraseña debe tener al menos 6 caracteres.",
  };
  for (const [k, v] of Object.entries(t)) if (m.includes(k)) return v;
  if (/rate limit/i.test(m)) return "Demasiados intentos. Espera unos minutos.";
  return m;
}

// ------------------------------------------------------------------------------------------------ rutas
let taller = null;
let refreshTimer = null;

async function route() {
  clearInterval(refreshTimer);
  const [, name = "", param = ""] = (location.hash || "#/").split("/");
  const session = await api.session();
  document.getElementById("nav").hidden = !session;
  if (!session) return name === "registro" ? viewRegistro() : viewIngresar();
  taller = await api.myTaller().catch(() => null);
  document.querySelectorAll("nav a[data-r]").forEach((a) => a.classList.toggle("on", a.dataset.r === name));
  if (!taller || name === "perfil") return viewPerfil();
  if (taller.estado !== "aprobado") return viewPendiente();
  if (name === "solicitud" && param) return viewSolicitud(param);
  if (name === "cotizaciones") return viewCotizaciones();
  return viewSolicitudes();
}
window.addEventListener("hashchange", route);
document.getElementById("salir").onclick = async (e) => { e.preventDefault(); await api.signOut(); location.hash = "#/"; route(); };
api.onAuth?.(() => route());

function setView(html) { $app.innerHTML = html; window.scrollTo(0, 0); }
function bindForm(id, fn) {
  const f = document.getElementById(id);
  f.onsubmit = async (e) => {
    e.preventDefault();
    const err = f.querySelector(".err");
    const btn = f.querySelector("button[type=submit]");
    err.textContent = ""; btn.disabled = true;
    try { await fn(new FormData(f)); } catch (x) { err.textContent = x.message || String(x); } finally { btn.disabled = false; }
  };
}

// ------------------------------------------------------------------------------------------------ acceso
function viewIngresar() {
  setView(`<div class="auth card">
    <h1>Portal de talleres</h1>
    <p class="sub">Recibe autos con diagnóstico hecho cerca de tu taller y cotiza en minutos.</p>
    <form id="f"><label>Correo</label><input name="email" type="email" required autocomplete="email">
      <label>Contraseña</label><input name="password" type="password" required autocomplete="current-password">
      <div class="err"></div><p><button class="btn primary" type="submit" style="width:100%">Ingresar</button></p></form>
    <p class="muted">¿Primera vez? <a href="#/registro">Registra tu taller</a> · <a href="#" id="olvido">Olvidé mi contraseña</a></p></div>`);
  bindForm("f", async (d) => { await api.signIn(d.get("email"), d.get("password")); location.hash = "#/solicitudes"; route(); });
  document.getElementById("olvido").onclick = async (e) => {
    e.preventDefault();
    const email = document.querySelector("input[name=email]").value;
    const err = document.querySelector(".err");
    if (!email) { err.textContent = "Escribe tu correo arriba y vuelve a tocar el enlace."; return; }
    try { await api.reset(email); err.className = "ok"; err.textContent = "Te enviamos un correo para crear una nueva contraseña."; }
    catch (x) { err.textContent = x.message; }
  };
}

function viewRegistro() {
  setView(`<div class="auth card">
    <h1>Registra tu taller</h1>
    <p class="sub">Faro revisa cada taller antes de activarlo, para que los clientes confíen en las ofertas.</p>
    <form id="f"><label>Correo del taller</label><input name="email" type="email" required autocomplete="email">
      <label>Contraseña (mínimo 8 caracteres)</label><input name="password" type="password" minlength="8" required autocomplete="new-password">
      <div class="err"></div><p><button class="btn primary" type="submit" style="width:100%">Crear cuenta</button></p></form>
    <p class="muted">¿Ya tienes cuenta? <a href="#/">Ingresa</a></p></div>`);
  bindForm("f", async (d) => {
    const confirmar = await api.signUp(d.get("email"), d.get("password"));
    if (confirmar) setView(`<div class="auth card"><h1>Revisa tu correo</h1><p>Te enviamos un enlace para confirmar la cuenta. Ábrelo desde este mismo equipo y completa los datos del taller.</p></div>`);
    else { location.hash = "#/perfil"; route(); }
  });
}

function viewPendiente() {
  setView(`<div class="notice">Tu taller <b>${esc(taller.nombre)}</b> está ${taller.estado === "suspendido" ? "suspendido. Escríbenos para revisarlo." : "en revisión. Te avisaremos apenas esté aprobado (normalmente en 1 día hábil)."}</div>
    <div class="card"><h2>Mientras tanto</h2><p>Revisa que la ubicación y el radio de atención de tu taller estén bien: solo verás solicitudes dentro de ese radio.</p>
    <a class="btn" href="#/perfil">Revisar mi taller</a></div>`);
}

// ------------------------------------------------------------------------------------------------ perfil
function viewPerfil() {
  const t = taller || { nombre: "", telefono: "", direccion: "", comuna: "", radio_km: 15, marcas: [], especialidades: [], ofrece_retiro: false };
  setView(`<h1>${taller ? "Mi taller" : "Datos del taller"}</h1>
    <p class="sub">Esto ven los clientes en tu oferta. El teléfono y la dirección solo se muestran al cliente que te elige.</p>
    ${taller ? `<div class="notice ${taller.estado === "aprobado" ? "" : "warn"}">Estado: <b>${esc({ aprobado: "Aprobado", pendiente: "En revisión", suspendido: "Suspendido" }[taller.estado])}</b></div>` : ""}
    <form id="f" class="grid">
      <div class="card"><h2>Taller</h2>
        <label>Nombre</label><input name="nombre" required maxlength="80" value="${esc(t.nombre)}">
        <label>Teléfono / WhatsApp</label><input name="telefono" required placeholder="+56 9 1234 5678" value="${esc(t.telefono)}">
        <label>Dirección</label><input name="direccion" value="${esc(t.direccion)}">
        <label>Comuna</label><input name="comuna" required value="${esc(t.comuna)}">
        <label>Marcas que atiendes (separadas por coma; vacío = todas)</label><input name="marcas" placeholder="Toyota, Mitsubishi, Hyundai" value="${esc((t.marcas || []).join(", "))}">
        <label>Especialidades</label><input name="especialidades" placeholder="Diésel, electricidad, inyección" value="${esc((t.especialidades || []).join(", "))}">
        <label style="display:flex;gap:8px;align-items:center;font-weight:600"><input type="checkbox" name="ofrece_retiro" style="width:auto" ${t.ofrece_retiro ? "checked" : ""}> Ofrezco retiro del auto</label>
      </div>
      <div class="card"><h2>Ubicación y zona</h2>
        <p class="muted" style="margin-top:0">Toca el mapa en la puerta de tu taller.</p>
        <div id="pick"></div>
        <div class="row"><button type="button" class="btn" id="gps">Usar mi ubicación</button><span class="muted" id="coords"></span></div>
        <label>Radio de atención: <b id="rv">${t.radio_km}</b> km</label><input name="radio_km" type="range" min="2" max="60" value="${t.radio_km}">
        <input type="hidden" name="lat" value="${t.lat ?? ""}"><input type="hidden" name="lng" value="${t.lng ?? ""}">
      </div>
      <div style="grid-column:1/-1"><div class="err"></div><button class="btn primary" type="submit">Guardar</button></div>
    </form>`);
  const f = document.getElementById("f");
  const coords = document.getElementById("coords");
  const setPoint = (lat, lng) => {
    f.lat.value = lat.toFixed(5); f.lng.value = lng.toFixed(5);
    coords.textContent = `${lat.toFixed(4)}, ${lng.toFixed(4)}`;
    if (marker) marker.setLatLng([lat, lng]); if (circle) circle.setLatLng([lat, lng]);
  };
  let marker = null, circle = null;
  if (window.L) {
    const center = t.lat ? [t.lat, t.lng] : [-33.45, -70.65];
    const map = L.map("pick").setView(center, t.lat ? 13 : 11);
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", { maxZoom: 19, attribution: "© OpenStreetMap" }).addTo(map);
    marker = L.marker(center).addTo(map);
    circle = L.circle(center, { radius: t.radio_km * 1000, color: "#0B3D91", weight: 1, fillOpacity: 0.06 }).addTo(map);
    map.on("click", (e) => setPoint(e.latlng.lat, e.latlng.lng));
    f.radio_km.oninput = () => { document.getElementById("rv").textContent = f.radio_km.value; circle.setRadius(f.radio_km.value * 1000); };
  } else {
    document.getElementById("pick").innerHTML = `<div class="empty">No se pudo cargar el mapa. Usa "Usar mi ubicación".</div>`;
    f.radio_km.oninput = () => { document.getElementById("rv").textContent = f.radio_km.value; };
  }
  if (t.lat) coords.textContent = `${Number(t.lat).toFixed(4)}, ${Number(t.lng).toFixed(4)}`;
  document.getElementById("gps").onclick = () => navigator.geolocation?.getCurrentPosition(
    (p) => setPoint(p.coords.latitude, p.coords.longitude),
    () => { f.querySelector(".err").textContent = "No pudimos leer tu ubicación; toca el mapa."; }, { enableHighAccuracy: true, timeout: 10000 });
  bindForm("f", async (d) => {
    if (!d.get("lat")) throw new Error("Marca la ubicación del taller en el mapa.");
    const list = (s) => String(s || "").split(",").map((x) => x.trim()).filter(Boolean).slice(0, 20);
    await api.saveTaller({
      nombre: d.get("nombre").trim(), telefono: d.get("telefono").trim(), direccion: d.get("direccion").trim(), comuna: d.get("comuna").trim(),
      marcas: list(d.get("marcas")), especialidades: list(d.get("especialidades")), ofrece_retiro: !!d.get("ofrece_retiro"),
      radio_km: Number(d.get("radio_km")), lat: Number(d.get("lat")), lng: Number(d.get("lng")),
    });
    location.hash = "#/solicitudes"; route();
  });
}

// ------------------------------------------------------------------------------------------------ solicitudes
async function viewSolicitudes() {
  setView(`<h1>Solicitudes cerca de tu taller</h1><p class="sub">Autos con diagnóstico Faro dentro de ${esc(taller.radio_km)} km. Se actualiza solo cada minuto.</p>
    <div id="map"></div><div class="card list" id="lista"><div class="empty">Cargando…</div></div>`);
  let map = null, layer = null;
  if (window.L) {
    map = L.map("map").setView([taller.lat, taller.lng], 12);
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", { maxZoom: 19, attribution: "© OpenStreetMap" }).addTo(map);
    L.circle([taller.lat, taller.lng], { radius: taller.radio_km * 1000, color: "#0B3D91", weight: 1, fillOpacity: 0.04 }).addTo(map);
    L.circleMarker([taller.lat, taller.lng], { radius: 8, color: "#0B3D91", fillColor: "#0B3D91", fillOpacity: 1 }).addTo(map).bindPopup("Tu taller");
    layer = L.layerGroup().addTo(map);
  } else document.getElementById("map").remove();
  const load = async () => {
    let rows;
    try { rows = await api.cercanas(); } catch (x) { document.getElementById("lista").innerHTML = `<div class="err">${esc(x.message)}</div>`; return; }
    const lista = document.getElementById("lista");
    if (!lista) return;
    if (!rows.length) { lista.innerHTML = `<div class="empty">No hay solicitudes abiertas en tu zona ahora. Te mostraremos las nuevas aquí.</div>`; layer?.clearLayers(); return; }
    lista.innerHTML = rows.map((s) => {
      const titulos = (s.resumen?.titulos || []).slice(0, 3);
      const codigos = (s.resumen?.codigos || []).map((c) => c.code || c).slice(0, 4);
      return `<div class="item" data-id="${esc(s.id)}">
        <div class="km">${esc(s.distancia_km)}<small>km</small></div>
        <div style="flex:1"><h3>${vehiculoTxt(s.vehiculo)}</h3>
          <p>${titulos.length ? titulos.map(esc).join(" · ") : "Sin hallazgos: revisión general"}${codigos.length ? ` · códigos ${codigos.map(esc).join(", ")}` : ""}</p>
          <p>${esc(s.comuna)} · vence en ${horasRestantes(s.expira)} h · ${s.cotizaciones} cotización(es)</p></div>
        ${s.mi_cotizacion ? `<span class="pill ok">Cotizada</span>` : `<span class="pill navy">Nueva</span>`}</div>`;
    }).join("");
    lista.querySelectorAll(".item").forEach((el) => el.onclick = () => { location.hash = `#/solicitud/${el.dataset.id}`; });
    // En el mapa se muestra un punto aproximado, nunca la dirección del cliente
    if (!layer) return;
    layer.clearLayers();
    for (const s of rows) {
      if (s.lat == null) continue;
      L.circleMarker([s.lat, s.lng], { radius: 7, color: "#E63946", fillOpacity: 0.8 }).addTo(layer);
    }
  };
  await load();
  refreshTimer = setInterval(load, 60000);
}

async function viewSolicitud(id) {
  setView(`<div class="empty">Cargando…</div>`);
  let s;
  try { s = await api.detalle(id); } catch (x) { setView(`<div class="card err">${esc(x.message)}</div><a class="btn" href="#/solicitudes">Volver</a>`); return; }
  const d = s.diagnostico || {};
  const mia = s.mi_cotizacion;
  const abierta = s.estado === "abierta" && new Date(s.expira) > new Date();
  const sugeridos = [];
  for (const f of d.findings || []) for (const c of f.causes || []) if (c.key && !sugeridos.find((x) => x.key === c.key)) sugeridos.push(c);
  for (const h of d.expert?.hypotheses || []) for (const k of h.repairKeys || []) if (!sugeridos.find((x) => x.key === k)) sugeridos.push({ key: k, name: REPAIRS[k] });
  const itemsIniciales = mia?.items?.length ? mia.items
    : sugeridos.slice(0, 3).map((c) => ({ repair_key: c.key, nombre: REPAIRS[c.key] || c.name || c.key, repuestos_clp: "", mano_obra_clp: "" }));
  if (!itemsIniciales.length) itemsIniciales.push({ repair_key: "general_diag", nombre: REPAIRS.general_diag || "Diagnóstico", repuestos_clp: "", mano_obra_clp: "" });

  setView(`<p><a href="#/solicitudes">← Solicitudes</a></p>
    <h1>${vehiculoTxt(s.vehiculo)}</h1>
    <p class="sub">${esc(s.comuna)} · a ${esc(s.distancia_km)} km · pedida ${fecha(s.creado)} · ${abierta ? `vence en ${horasRestantes(s.expira)} h` : `<b>${esc(s.estado)}</b>`}</p>
    ${s.contacto ? `<div class="notice">El cliente aceptó tu cotización. Contacto: <b>${esc(s.contacto.nombre)}</b> · <a href="tel:${esc(s.contacto.telefono)}">${esc(s.contacto.telefono)}</a> · <a target="_blank" rel="noopener" href="https://wa.me/${esc(String(s.contacto.telefono).replace(/\D/g, ""))}">WhatsApp</a></div>` : ""}
    <div class="grid">
      <div>
        ${s.nota ? `<div class="card"><h2>Comentario del cliente</h2><p>${esc(s.nota)}</p></div>` : ""}
        ${d.expert ? `<div class="card"><h2>Opinión del mecánico experto (IA de Faro)</h2><p>${esc(d.expert.summary)}</p>
          ${(d.expert.hypotheses || []).map((h) => `<p><b>${esc(h.title)}</b> · ${Math.round((h.probability || 0) * 100)} % ${sevPill(h.severity)}</p>
          <ul class="ev">${(h.evidence || []).map((e) => `<li>${esc(e)}</li>`).join("")}${(h.confirm || []).map((e) => `<li>Confirmar: ${esc(e)}</li>`).join("")}</ul>`).join("")}</div>` : ""}
        <div class="card"><h2>Hallazgos de los sensores</h2>
          ${(d.findings || []).length ? d.findings.map((f) => `<p style="margin-bottom:0"><b>${esc(f.title)}</b> ${sevPill(f.severity)}</p>
            <ul class="ev">${(f.evidence || []).map((e) => `<li>${esc(e)}</li>`).join("")}
            ${(f.causes || []).slice(0, 3).map((c) => `<li>Causa probable: ${esc(REPAIRS[c.key] || c.name)} (${Math.round((c.probability || 0) * 100)} %)</li>`).join("")}</ul>`).join("")
            : `<p class="muted">Faro no detectó anomalías en los sensores.</p>`}
          ${(d.dtcs || []).length ? `<h2 style="margin-top:14px">Códigos de falla</h2><table>${d.dtcs.map((c) => `<tr><td><b>${esc(c.code || c)}</b></td><td>${esc(c.description || "")}</td><td class="muted">${esc({ stored: "guardado", pending: "pendiente", permanent: "permanente", module: "otro módulo" }[c.kind] || "")}</td></tr>`).join("")}</table>` : ""}
          ${d.health ? `<p class="muted">Salud general según Faro: ${esc(d.health.score)}/100 (${esc(d.health.label)})</p>` : ""}
        </div>
      </div>
      <div>
        <form class="card" id="f">
          <h2>${mia ? "Tu cotización" : "Cotizar"} ${mia ? `<span class="pill ${mia.estado === "aceptada" ? "ok" : mia.estado === "rechazada" ? "crit" : "navy"}">${esc(mia.estado)}</span>` : ""}</h2>
          <table id="items"><tr><th>Trabajo</th><th>Repuestos</th><th>Mano de obra</th><th></th></tr></table>
          <p><button type="button" class="btn" id="add">+ Agregar ítem</button></p>
          <p class="total">Total: <span id="tot">$0</span> <small class="muted">IVA incluido</small></p>
          <div class="row"><div><label>Plazo (días)</label><input name="plazo" type="number" min="0" max="60" value="${esc(mia?.plazo_dias ?? 1)}"></div>
            ${taller.ofrece_retiro ? `<div><label style="display:flex;gap:8px;align-items:center;margin-top:30px"><input type="checkbox" name="retiro" style="width:auto" ${mia?.retiro ? "checked" : ""}> Incluye retiro</label></div>` : ""}</div>
          <label>Mensaje al cliente</label><textarea name="mensaje" rows="3" maxlength="600" placeholder="Qué incluye, garantía, horario…">${esc(mia?.mensaje || "")}</textarea>
          <div class="err"></div>
          ${abierta && (!mia || mia.estado === "enviada" || mia.estado === "retirada")
            ? `<p class="row"><button class="btn primary" type="submit">${mia ? "Actualizar cotización" : "Enviar cotización"}</button>
               ${mia?.estado === "enviada" ? `<button class="btn danger" type="button" id="retirar">Retirar</button>` : ""}</p>`
            : `<p class="muted">Esta solicitud ya no recibe cotizaciones.</p>`}
        </form>
      </div>
    </div>`);

  const tbl = document.getElementById("items");
  const opciones = Object.entries(REPAIRS).sort((a, b) => a[1].localeCompare(b[1], "es"));
  const addRow = (it) => {
    const tr = document.createElement("tr");
    tr.innerHTML = `<td><select class="k"><option value="">Otro trabajo…</option>${opciones.map(([k, n]) => `<option value="${esc(k)}" ${k === it.repair_key ? "selected" : ""}>${esc(n)}</option>`).join("")}</select>
      <input class="n" placeholder="Descripción" value="${esc(it.nombre)}" style="margin-top:4px"></td>
      <td><input class="p" type="number" min="0" step="1000" placeholder="Repuestos $" aria-label="Repuestos" value="${esc(it.repuestos_clp)}"></td>
      <td><input class="m" type="number" min="0" step="1000" placeholder="Mano de obra $" aria-label="Mano de obra" value="${esc(it.mano_obra_clp)}"></td>
      <td><button type="button" class="btn danger x" title="Quitar">×</button></td>`;
    tr.querySelector(".k").onchange = (e) => { if (e.target.value) tr.querySelector(".n").value = REPAIRS[e.target.value]; };
    tr.querySelector(".x").onclick = () => { tr.remove(); total(); };
    tr.querySelectorAll("input").forEach((i) => i.oninput = total);
    tbl.appendChild(tr);
  };
  const leer = () => [...tbl.querySelectorAll("tr")].slice(1).map((tr) => ({
    repair_key: tr.querySelector(".k").value, nombre: tr.querySelector(".n").value.trim(),
    repuestos_clp: Number(tr.querySelector(".p").value) || 0, mano_obra_clp: Number(tr.querySelector(".m").value) || 0,
  }));
  const total = () => { document.getElementById("tot").textContent = clp(leer().reduce((a, x) => a + x.repuestos_clp + x.mano_obra_clp, 0)); };
  itemsIniciales.forEach(addRow); total();
  document.getElementById("add").onclick = () => addRow({ repair_key: "", nombre: "", repuestos_clp: "", mano_obra_clp: "" });
  const ret = document.getElementById("retirar");
  if (ret) ret.onclick = async () => { if (confirm("¿Retirar tu cotización?")) { await api.retirar(mia.id); viewSolicitud(id); } };
  bindForm("f", async (fd) => {
    const items = leer().filter((x) => x.nombre && x.repuestos_clp + x.mano_obra_clp > 0);
    if (!items.length) throw new Error("Agrega al menos un trabajo con su precio.");
    if (items.reduce((a, x) => a + x.repuestos_clp + x.mano_obra_clp, 0) < 1000) throw new Error("El total debe ser al menos $1.000.");
    await api.cotizar(id, items, Number(fd.get("plazo")) || 0, !!fd.get("retiro"), String(fd.get("mensaje") || ""));
    viewSolicitud(id);
  });
}

// ------------------------------------------------------------------------------------------------ mis cotizaciones
async function viewCotizaciones() {
  setView(`<h1>Mis cotizaciones</h1><p class="sub">Cuando un cliente te elige, aquí aparece su contacto.</p><div class="card list" id="l"><div class="empty">Cargando…</div></div>`);
  const rows = await api.mias().catch((x) => { document.getElementById("l").innerHTML = `<div class="err">${esc(x.message)}</div>`; return null; });
  if (!rows) return;
  const l = document.getElementById("l");
  if (!rows.length) { l.innerHTML = `<div class="empty">Aún no envías cotizaciones.</div>`; return; }
  const cls = { aceptada: "ok", rechazada: "crit", retirada: "muted", enviada: "navy" };
  l.innerHTML = rows.map((c) => `<div class="item" data-id="${esc(c.solicitud_id)}">
    <div style="flex:1"><h3>${vehiculoTxt(c.vehiculo)}</h3><p>${esc(c.comuna)} · ${fecha(c.creado)} · ${clp(c.total_clp)}</p>
    ${c.contacto ? `<p><b>${esc(c.contacto.nombre)}</b> · <a href="tel:${esc(c.contacto.telefono)}">${esc(c.contacto.telefono)}</a></p>` : ""}</div>
    <span class="pill ${cls[c.estado] || "navy"}">${esc(c.estado === "enviada" && c.solicitud_estado !== "abierta" ? "cerrada" : c.estado)}</span></div>`).join("");
  l.querySelectorAll(".item").forEach((el) => el.onclick = () => { location.hash = `#/solicitud/${el.dataset.id}`; });
}

// ------------------------------------------------------------------------------------------------ modo demo
function demoApi() {
  const yo = { id: "t1", nombre: "Taller Demo Ñuñoa", telefono: "+56 9 1111 1111", direccion: "Irarrázaval 1234", comuna: "Ñuñoa",
    lat: -33.4569, lng: -70.5977, radio_km: 15, marcas: [], especialidades: ["Diésel"], ofrece_retiro: true, estado: "aprobado" };
  const solicitudes = [
    { id: "s1", creado: new Date(Date.now() - 3600e3).toISOString(), expira: new Date(Date.now() + 60 * 3600e3).toISOString(), estado: "abierta",
      vehiculo: { make: "Mitsubishi", model: "Montero", year: 2015, displacementL: 3.2, fuel: "DIESEL", km: 182000 }, comuna: "Providencia",
      lat: -33.43, lng: -70.61, distancia_km: 3.1, nota: "Le cuesta partir en frío y bota humo negro al acelerar.",
      diagnostico: {
        health: { score: 68, label: "Regular" },
        findings: [
          { title: "Presión del riel de combustible baja en ralentí", severity: "WARNING", evidence: ["Promedio en ralentí: 14 MPa (en riel común suele estar sobre 20 MPa)."],
            causes: [{ key: "fuel_filter", probability: 0.35 }, { key: "injector_replace", probability: 0.35 }] },
          { title: "El turbo no alcanza la presión que pide el motor", severity: "WARNING", evidence: ["La presión real queda 37 kPa bajo la comandada."],
            causes: [{ key: "boost_leak", probability: 0.45 }, { key: "turbo_actuator", probability: 0.35 }] },
        ],
        dtcs: [],
        expert: { summary: "Sin códigos, pero el sistema de combustible no sostiene presión y el turbo queda corto: patrón típico de inyectores con retorno alto en el 4M41.",
          hypotheses: [{ title: "Inyectores con retorno excesivo", probability: 0.55, severity: "WARNING", evidence: ["Riel 14 MPa en ralentí", "Sube solo a 19 MPa al acelerar"], confirm: ["Prueba de retorno de inyectores (diferencia > 20 % entre cilindros)"], repairKeys: ["injector_replace"] }] },
      } },
    { id: "s2", creado: new Date(Date.now() - 7200e3).toISOString(), expira: new Date(Date.now() + 20 * 3600e3).toISOString(), estado: "abierta",
      vehiculo: { make: "Hyundai", model: "Accent", year: 2014, displacementL: 1.6, fuel: "GASOLINE", km: 140000 }, comuna: "Macul",
      lat: -33.48, lng: -70.6, distancia_km: 2.6, nota: "",
      diagnostico: { findings: [{ title: "Mezcla pobre (falta combustible o sobra aire)", severity: "WARNING", evidence: ["Corrección total en ralentí: +18 %."], causes: [{ key: "vacuum_leak", probability: 0.5 }] }],
        dtcs: [{ code: "P0171", description: "Mezcla pobre banco 1", kind: "stored" }] } },
  ];
  const cot = {};
  return {
    async session() { return { user: { email: "demo@faro.cl" } }; },
    async signIn() {}, async signUp() { return false; }, async signOut() { location.search = ""; }, async reset() {},
    async myTaller() { return yo; },
    async saveTaller(t) { Object.assign(yo, t); },
    async cercanas() {
      return solicitudes.map((s) => ({ ...s, resumen: { titulos: s.diagnostico.findings.map((f) => f.title), codigos: s.diagnostico.dtcs, experto: s.diagnostico.expert?.summary },
        cotizaciones: cot[s.id] ? 1 : 0, mi_cotizacion: cot[s.id]?.id || null }));
    },
    async detalle(id) { const s = solicitudes.find((x) => x.id === id); return { ...s, mi_cotizacion: cot[id] || null, contacto: null }; },
    async cotizar(id, items, plazo, retiro, mensaje) {
      const total = items.reduce((a, x) => a + x.repuestos_clp + x.mano_obra_clp, 0);
      cot[id] = { id: "c-" + id, items, total_clp: total, plazo_dias: plazo, retiro, mensaje, estado: "enviada" };
    },
    async retirar(cid) { for (const k in cot) if (cot[k].id === cid) cot[k].estado = "retirada"; },
    async mias() {
      return Object.entries(cot).map(([sid, c]) => { const s = solicitudes.find((x) => x.id === sid);
        return { ...c, solicitud_id: sid, creado: new Date().toISOString(), vehiculo: s.vehiculo, comuna: s.comuna, solicitud_estado: "abierta" }; });
    },
  };
}

route();
