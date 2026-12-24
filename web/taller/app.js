// Faro para talleres. Una sola página: rutas con #/…, datos vía Supabase (o datos de ejemplo con ?demo).
// Todo texto que viene de la base se inserta escapado (esc) para evitar inyección de HTML.

const DEMO = new URLSearchParams(location.search).has("demo") || window.FARO_DEMO === true;
const REPAIRS = window.FARO_REPAIRS || {};
const $app = document.getElementById("app");
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const clp = (n) => "$" + Math.round(Number(n) || 0).toLocaleString("es-CL");
const fecha = (s) => new Date(s).toLocaleString("es-CL", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
const hace = (s) => {
  const m = Math.round((Date.now() - new Date(s)) / 60000);
  if (m < 60) return `hace ${Math.max(m, 1)} min`;
  if (m < 1440) return `hace ${Math.round(m / 60)} h`;
  return `hace ${Math.round(m / 1440)} d`;
};
const horasRestantes = (s) => Math.max(0, Math.round((new Date(s) - Date.now()) / 3600000));
const SEV = { INFO: ["Info", ""], WATCH: ["Vigilar", "is-info"], WARNING: ["Revisar", "is-warn"], CRITICAL: ["Urgente", "is-crit"] };
const sevBadge = (s) => { const [t, c] = SEV[s] || SEV.WATCH; return `<span class="badge ${c}">${t}</span>`; };
const FUEL = { DIESEL: "Diésel", GASOLINE: "Bencina", HYBRID: "Híbrido", ELECTRIC: "Eléctrico" };
const autoNombre = (v) => [v.make, v.model].filter(Boolean).map(esc).join(" ") || "Vehículo";
const autoDetalle = (v) => [v.year, v.displacementL ? `${Number(v.displacementL).toFixed(1)} L` : "", FUEL[v.fuel] || "",
  v.km ? `${Number(v.km).toLocaleString("es-CL")} km` : ""].filter(Boolean).map(esc).join(", ");
const ICON = {
  info: `<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M12 11v5M12 8h.01"/></svg>`,
  phone: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2"/></svg>`,
  back: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M15 18l-6-6 6-6"/></svg>`,
};
const LOGO_NIGHT = `<svg class="lamp" viewBox="0 0 120 72" aria-hidden="true"><circle cx="36" cy="36" r="22" fill="none" stroke="#fff" stroke-width="9"/><circle cx="36" cy="36" r="7" fill="#fff"/><path d="M70 36 L114 36 M68 22 L104 9 M68 50 L104 63" stroke="#E63946" stroke-width="7" stroke-linecap="round" fill="none"/></svg>`;

function toast(msg) {
  const t = document.getElementById("toast");
  t.textContent = msg; t.classList.add("show");
  clearTimeout(toast.t); toast.t = setTimeout(() => t.classList.remove("show"), 2600);
}

// ------------------------------------------------------------------------------------------------ datos
let api;
if (DEMO) {
  document.getElementById("demo-ribbon").hidden = false;
  api = demoApi();
} else {
  let createClient;
  try { ({ createClient } = await import("https://cdn.jsdelivr.net/npm/@supabase/supabase-js@2/+esm")); }
  catch { $app.innerHTML = `<div class="empty"><h3>No pudimos conectar con Faro</h3><p>Revisa tu conexión a internet y recarga la página.</p></div>`; throw new Error("sin conexión"); }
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
const shell = (on) => {
  for (const id of ["topbar", "bottom-nav"]) document.getElementById(id).hidden = !on;
  $app.classList.toggle("bare", !on);
};

async function route() {
  clearInterval(refreshTimer);
  const [, name = "", param = ""] = (location.hash || "#/").split("/");
  const session = await api.session();
  if (!session) { shell(false); return name === "registro" ? viewRegistro() : viewIngresar(); }
  taller = await api.myTaller().catch(() => null);
  shell(true);
  document.getElementById("who-name").textContent = taller?.nombre || session.user?.email || "";
  document.getElementById("avatar").textContent = (taller?.nombre || "T").trim()[0].toUpperCase();
  document.querySelectorAll("[data-r]").forEach((a) => a.classList.toggle("on", a.dataset.r === (name || "solicitudes")));
  if (!taller || name === "perfil") return viewPerfil();
  if (taller.estado !== "aprobado") return viewPendiente();
  if (name === "solicitud" && param) return viewSolicitud(param);
  if (name === "cotizaciones") return viewCotizaciones();
  return viewSolicitudes();
}
window.addEventListener("hashchange", route);
document.getElementById("salir").onclick = async () => { await api.signOut(); if (!DEMO) location.hash = "#/"; route(); };
api.onAuth?.(() => route());

function setView(html) { $app.innerHTML = html; window.scrollTo(0, 0); }
function bindForm(id, fn) {
  const f = document.getElementById(id);
  f.onsubmit = async (e) => {
    e.preventDefault();
    const err = f.querySelector(".form-error");
    const btn = f.querySelector("button[type=submit]");
    err.textContent = ""; err.classList.remove("form-ok"); btn.disabled = true;
    try { await fn(new FormData(f)); } catch (x) { err.textContent = x.message || String(x); } finally { btn.disabled = false; }
  };
}
function setCount(n) {
  document.querySelectorAll("[data-count]").forEach((c) => { c.hidden = !n; c.textContent = n; });
}

// ------------------------------------------------------------------------------------------------ acceso
function authLayout(formHtml) {
  return `<div class="auth-layout">
    <section class="night">
      <div>${LOGO_NIGHT}</div>
      <div>
        <h1>Autos con el diagnóstico hecho, a minutos de tu taller.</h1>
        <p class="lead" style="color:#C3D2E8">Los conductores escanean su auto con Faro y piden cotización. Tú ves qué tiene el motor antes de responder, y el cliente te elige por precio, plazo y cercanía.</p>
      </div>
      <div class="facts">
        <div class="fact"><b>$0</b><span>No pagas por registrarte ni por cotizar durante el piloto.</span></div>
        <div class="fact"><b>72 h</b><span>Cada solicitud queda abierta tres días para recibir ofertas.</span></div>
        <div class="fact"><b>1 km</b><span>Ves la zona aproximada del cliente; su contacto aparece cuando te elige.</span></div>
      </div>
    </section>
    <section class="auth-form"><div class="auth-card">${formHtml}</div></section>
  </div>`;
}

function viewIngresar() {
  setView(authLayout(`
    <a class="brand" href="#/" aria-label="Faro"><svg width="42" height="26" viewBox="0 0 120 72" aria-hidden="true"><circle class="logo-ring" cx="36" cy="36" r="22" fill="none" stroke-width="9"/><circle class="logo-core" cx="36" cy="36" r="7"/><path d="M70 36 L114 36 M68 22 L104 9 M68 50 L104 63" stroke="#E63946" stroke-width="7" stroke-linecap="round" fill="none"/></svg><span class="brand-word">faro</span><span class="brand-tag">talleres</span></a>
    <h2 style="margin-top:2rem">Ingresa a tu taller</h2>
    <form id="f" novalidate>
      <label class="field"><span>Correo</span><input name="email" type="email" required autocomplete="email" inputmode="email"></label>
      <label class="field"><span>Contraseña</span><input name="password" type="password" required autocomplete="current-password"></label>
      <p class="form-error" role="alert"></p>
      <button class="btn btn-primary btn-block" type="submit">Ingresar</button>
    </form>
    <p class="small muted" style="margin-top:1.2rem"><a href="#" id="olvido">Olvidé mi contraseña</a></p>
    <div class="panel" style="margin-top:1.5rem;box-shadow:none">
      <h3>¿Tu taller aún no está en Faro?</h3>
      <p class="small muted" style="margin:.3rem 0 .8rem">El registro toma 3 minutos. Revisamos cada taller antes de activarlo.</p>
      <a class="btn btn-block" href="#/registro">Registrar mi taller</a>
    </div>`));
  bindForm("f", async (d) => {
    if (!d.get("email") || !d.get("password")) throw new Error("Escribe tu correo y tu contraseña.");
    await api.signIn(d.get("email"), d.get("password")); location.hash = "#/solicitudes"; route();
  });
  document.getElementById("olvido").onclick = async (e) => {
    e.preventDefault();
    const email = document.querySelector("input[name=email]").value;
    const err = document.querySelector(".form-error");
    if (!email) { err.textContent = "Escribe tu correo arriba y vuelve a tocar el enlace."; return; }
    try { await api.reset(email); err.classList.add("form-ok"); err.textContent = "Te enviamos un correo para crear una nueva contraseña."; }
    catch (x) { err.textContent = x.message; }
  };
}

function viewRegistro() {
  setView(authLayout(`
    <a class="back" href="#/">${ICON.back} Volver a ingresar</a>
    <h2>Registra tu taller</h2>
    <p class="muted small" style="margin:.4rem 0 0">Primero crea tu cuenta; después completas los datos del taller y lo revisamos en 1 día hábil.</p>
    <form id="f" novalidate>
      <label class="field"><span>Correo del taller</span><input name="email" type="email" required autocomplete="email" inputmode="email"></label>
      <label class="field"><span>Contraseña</span><input name="password" type="password" minlength="8" required autocomplete="new-password"><small>Mínimo 8 caracteres.</small></label>
      <p class="form-error" role="alert"></p>
      <button class="btn btn-primary btn-block" type="submit">Crear cuenta</button>
    </form>`));
  bindForm("f", async (d) => {
    if (String(d.get("password") || "").length < 8) throw new Error("La contraseña debe tener al menos 8 caracteres.");
    const confirmar = await api.signUp(d.get("email"), d.get("password"));
    if (confirmar) setView(authLayout(`<h2>Revisa tu correo</h2><p class="muted">Te enviamos un enlace para confirmar la cuenta. Ábrelo en este mismo equipo y completa los datos del taller.</p>`));
    else { location.hash = "#/perfil"; route(); }
  });
}

function viewPendiente() {
  const susp = taller.estado === "suspendido";
  setView(`<div class="page-head"><div><h1>${esc(taller.nombre)}</h1><p class="lead">${susp ? "Tu taller está suspendido." : "Estamos revisando tu taller."}</p></div></div>
    <div class="cols-2">
      <div class="panel">
        <div class="notice ${susp ? "is-crit" : "is-warn"}">${ICON.info}<div>${susp ? "Escríbenos a <a href=\"mailto:guillermo@rofu.cl\">guillermo@rofu.cl</a> para revisarlo." : "Normalmente lo aprobamos en 1 día hábil. Te avisaremos por correo."}</div></div>
        <h2 style="margin-top:1.2rem">Mientras tanto</h2>
        <p class="muted">Revisa que la ubicación y el radio de atención estén bien: solo verás solicitudes dentro de ese radio.</p>
        <a class="btn" href="#/perfil">Revisar mi taller</a>
      </div>
      <div class="panel">
        <h2>Cómo funciona</h2>
        <ol class="muted" style="padding-left:1.2rem;margin:.6rem 0 0;line-height:1.9">
          <li>Un conductor escanea su auto con Faro y pide cotización.</li>
          <li>Ves el diagnóstico completo y cotizas repuestos y mano de obra.</li>
          <li>El cliente compara ofertas y elige; recién ahí ves su contacto.</li>
        </ol>
      </div>
    </div>`);
}

// ------------------------------------------------------------------------------------------------ perfil
function viewPerfil() {
  const t = taller || { nombre: "", telefono: "", direccion: "", comuna: "", radio_km: 15, marcas: [], especialidades: [], ofrece_retiro: false };
  const estado = taller ? { aprobado: ["is-ok", "Aprobado"], pendiente: ["is-warn", "En revisión"], suspendido: ["is-crit", "Suspendido"] }[taller.estado] : null;
  setView(`<div class="page-head"><div><h1>${taller ? "Mi taller" : "Datos del taller"}</h1>
      <p class="lead">Así te ven los clientes en cada oferta. Tu teléfono y dirección solo los ve el cliente que te elige.</p></div>
      ${estado ? `<span class="badge ${estado[0]}">${estado[1]}</span>` : ""}</div>
    <form id="f" novalidate>
      <div class="split">
        <div class="panel">
          <h2>El taller</h2>
          <label class="field"><span>Nombre</span><input name="nombre" required maxlength="80" value="${esc(t.nombre)}"></label>
          <div class="cols-2">
            <label class="field"><span>Teléfono o WhatsApp</span><input name="telefono" required inputmode="tel" placeholder="+56 9 1234 5678" value="${esc(t.telefono)}"></label>
            <label class="field"><span>Comuna</span><input name="comuna" required value="${esc(t.comuna)}"></label>
          </div>
          <label class="field"><span>Dirección</span><input name="direccion" value="${esc(t.direccion)}"></label>
          <label class="field"><span>Marcas que atiendes</span><input name="marcas" placeholder="Toyota, Mitsubishi, Hyundai" value="${esc((t.marcas || []).join(", "))}"><small>Separadas por coma. Déjalo vacío si atiendes todas.</small></label>
          <label class="field"><span>Especialidades</span><input name="especialidades" placeholder="Diésel, electricidad, inyección" value="${esc((t.especialidades || []).join(", "))}"></label>
          <label class="check"><input type="checkbox" name="ofrece_retiro" ${t.ofrece_retiro ? "checked" : ""}> Retiro el auto a domicilio</label>
        </div>
        <div class="panel">
          <h2>Ubicación y zona de atención</h2>
          <p class="small muted" style="margin:.3rem 0 .8rem">Toca el mapa en la puerta de tu taller.</p>
          <div id="pick"></div>
          <div style="display:flex;gap:.8rem;align-items:center;margin-top:.8rem;flex-wrap:wrap"><button type="button" class="btn btn-sm" id="gps">Usar mi ubicación</button><span class="small muted num" id="coords"></span></div>
          <label class="field"><span>Radio de atención: <b id="rv">${t.radio_km}</b> km</span><input name="radio_km" type="range" min="2" max="60" value="${t.radio_km}"></label>
          <input type="hidden" name="lat" value="${t.lat ?? ""}"><input type="hidden" name="lng" value="${t.lng ?? ""}">
        </div>
      </div>
      <p class="form-error" role="alert"></p>
      <button class="btn btn-primary" type="submit">Guardar cambios</button>
    </form>`);
  const f = document.getElementById("f");
  const coords = document.getElementById("coords");
  let marker = null, circle = null;
  const setPoint = (lat, lng) => {
    f.lat.value = lat.toFixed(5); f.lng.value = lng.toFixed(5);
    coords.textContent = `${lat.toFixed(4)}, ${lng.toFixed(4)}`;
    marker?.setLatLng([lat, lng]); circle?.setLatLng([lat, lng]);
  };
  if (window.L) {
    const center = t.lat ? [t.lat, t.lng] : [-33.45, -70.65];
    const map = L.map("pick", { scrollWheelZoom: false }).setView(center, t.lat ? 12 : 11);
    tiles(map);
    marker = L.circleMarker(center, { radius: 9, color: "#fff", weight: 3, fillColor: "#0B3D91", fillOpacity: 1 }).addTo(map);
    circle = L.circle(center, { radius: t.radio_km * 1000, color: "#0B3D91", weight: 1.5, fillOpacity: 0.06 }).addTo(map);
    map.on("click", (e) => setPoint(e.latlng.lat, e.latlng.lng));
    f.radio_km.oninput = () => { document.getElementById("rv").textContent = f.radio_km.value; circle.setRadius(f.radio_km.value * 1000); };
  } else {
    document.getElementById("pick").innerHTML = `<div class="empty">No se pudo cargar el mapa. Usa “Usar mi ubicación”.</div>`;
    f.radio_km.oninput = () => { document.getElementById("rv").textContent = f.radio_km.value; };
  }
  if (t.lat) coords.textContent = `${Number(t.lat).toFixed(4)}, ${Number(t.lng).toFixed(4)}`;
  document.getElementById("gps").onclick = () => navigator.geolocation?.getCurrentPosition(
    (p) => setPoint(p.coords.latitude, p.coords.longitude),
    () => { f.querySelector(".form-error").textContent = "No pudimos leer tu ubicación; toca el mapa."; }, { enableHighAccuracy: true, timeout: 10000 });
  bindForm("f", async (d) => {
    if (!String(d.get("nombre")).trim() || !String(d.get("telefono")).trim() || !String(d.get("comuna")).trim()) throw new Error("Completa nombre, teléfono y comuna.");
    if (!d.get("lat")) throw new Error("Marca la ubicación del taller en el mapa.");
    const list = (s) => String(s || "").split(",").map((x) => x.trim()).filter(Boolean).slice(0, 20);
    await api.saveTaller({
      nombre: d.get("nombre").trim(), telefono: d.get("telefono").trim(), direccion: d.get("direccion").trim(), comuna: d.get("comuna").trim(),
      marcas: list(d.get("marcas")), especialidades: list(d.get("especialidades")), ofrece_retiro: !!d.get("ofrece_retiro"),
      radio_km: Number(d.get("radio_km")), lat: Number(d.get("lat")), lng: Number(d.get("lng")),
    });
    toast("Cambios guardados");
    location.hash = "#/solicitudes"; route();
  });
}

// Mapas libres de OpenStreetMap (sin Google, sin costo). Si algún día el tráfico crece, config.js puede apuntar a otro servidor.
function tiles(map) {
  const t = window.FARO_CONFIG?.mapTiles || { url: "https://tile.openstreetmap.org/{z}/{x}/{y}.png", attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>' };
  L.tileLayer(t.url, { maxZoom: 19, attribution: t.attribution }).addTo(map);
}

// ------------------------------------------------------------------------------------------------ solicitudes
async function viewSolicitudes() {
  setView(`<div class="page-head"><div><h1>Solicitudes cerca de tu taller</h1>
      <p class="lead">Autos con diagnóstico Faro a menos de ${esc(taller.radio_km)} km. La lista se actualiza sola cada minuto.</p></div></div>
    <div class="stat-row" id="stats"></div>
    <div class="board"><div class="jobs" id="lista"><div class="skeleton" style="height:110px"></div><div class="skeleton" style="height:110px"></div></div>
    <div class="map-wrap"><div id="map" role="img" aria-label="Mapa de solicitudes cercanas"></div></div></div>`);
  let layer = null;
  if (window.L) {
    const map = L.map("map", { scrollWheelZoom: false }).setView([taller.lat, taller.lng], 12);
    tiles(map);
    L.circle([taller.lat, taller.lng], { radius: taller.radio_km * 1000, color: "#0B3D91", weight: 1.5, fillOpacity: 0.05 }).addTo(map);
    L.circleMarker([taller.lat, taller.lng], { radius: 9, color: "#fff", weight: 3, fillColor: "#0B3D91", fillOpacity: 1 }).addTo(map).bindTooltip("Tu taller");
    layer = L.layerGroup().addTo(map);
  } else { document.querySelector(".map-wrap").remove(); document.querySelector(".board").style.gridTemplateColumns = "minmax(0, 1fr)"; }

  const load = async () => {
    let rows;
    const lista = document.getElementById("lista");
    try { rows = await api.cercanas(); } catch (x) { if (lista) lista.innerHTML = `<div class="notice is-crit">${ICON.info}<div>${esc(x.message)}</div></div>`; return; }
    if (!lista) return;
    const nuevas = rows.filter((s) => !s.mi_cotizacion).length;
    setCount(nuevas);
    document.getElementById("stats").innerHTML = `
      <div class="stat"><b>${rows.length}</b><span>abiertas en tu zona</span></div>
      <div class="stat"><b class="${nuevas ? "beam" : ""}">${nuevas}</b><span>sin tu oferta</span></div>
      <div class="stat"><b>${rows.length ? Math.min(...rows.map((s) => Number(s.distancia_km) || 0)).toLocaleString("es-CL") : "–"}</b><span>km la más cercana</span></div>`;
    if (!rows.length) {
      lista.innerHTML = `<div class="panel empty"><h3>No hay solicitudes abiertas en tu zona</h3><p>Apenas un conductor cercano pida cotización, aparecerá aquí. Puedes ampliar tu radio en <a href="#/perfil">Mi taller</a>.</p></div>`;
      layer?.clearLayers(); return;
    }
    lista.innerHTML = rows.map((s) => {
      const titulos = (s.resumen?.titulos || []).slice(0, 2);
      const codigos = (s.resumen?.codigos || []).map((c) => c.code || c).slice(0, 4);
      const h = horasRestantes(s.expira);
      return `<a class="job ${s.mi_cotizacion ? "" : "is-new"}" href="#/solicitud/${esc(s.id)}">
        <div class="dist"><b class="num">${esc(String(s.distancia_km).replace(".", ","))}</b><span>km</span></div>
        <div>
          <h3>${autoNombre(s.vehiculo)} <span class="muted" style="font-weight:500">${autoDetalle(s.vehiculo)}</span></h3>
          <p class="problem">${titulos.length ? titulos.map(esc).join(". ") : "Revisión general, sin fallas detectadas"}</p>
          <div class="meta">
            <span>${esc(s.comuna)}</span>
            <span class="timer ${h < 12 ? "is-late" : ""}" style="--p:${Math.round(Math.min(h, 72) / 72 * 100)}%"><i></i>quedan ${h} h</span>
            <span>${s.cotizaciones} ${s.cotizaciones === 1 ? "oferta" : "ofertas"}</span>
            ${codigos.length ? `<span class="chips">${codigos.map((c) => `<span class="code">${esc(c)}</span>`).join("")}</span>` : ""}
          </div>
        </div>
        <div class="side">${s.mi_cotizacion ? `<span class="badge is-ok">Cotizada</span>` : `<span class="badge is-new">Nueva</span>`}</div>
      </a>`;
    }).join("");
    if (!layer) return;
    layer.clearLayers();
    // punto aproximado (~1 km), nunca la dirección del cliente
    for (const s of rows) if (s.lat != null) {
      L.circleMarker([s.lat, s.lng], { radius: 8, color: "#fff", weight: 2, fillColor: s.mi_cotizacion ? "#13784A" : "#E63946", fillOpacity: 1 })
        .addTo(layer).bindTooltip(`${autoNombre(s.vehiculo)} · ${s.distancia_km} km`).on("click", () => { location.hash = `#/solicitud/${s.id}`; });
    }
  };
  await load();
  refreshTimer = setInterval(load, 60000);
}

function healthRing(score) {
  const p = Math.max(0, Math.min(100, Number(score) || 0));
  const color = p >= 80 ? "var(--ok)" : p >= 60 ? "var(--warn)" : "var(--crit)";
  const c = 2 * Math.PI * 22;
  return `<svg width="58" height="58" viewBox="0 0 58 58" role="img" aria-label="Salud ${p} de 100"><circle cx="29" cy="29" r="22" fill="none" stroke="var(--line)" stroke-width="6"/>
    <circle cx="29" cy="29" r="22" fill="none" stroke="${color}" stroke-width="6" stroke-linecap="round" stroke-dasharray="${(c * p / 100).toFixed(1)} ${c.toFixed(1)}" transform="rotate(-90 29 29)"/>
    <text x="29" y="34" text-anchor="middle" font-size="15" font-weight="800" fill="currentColor">${p}</text></svg>`;
}

async function viewSolicitud(id) {
  setView(`<div class="skeleton" style="height:180px;margin-bottom:1rem"></div><div class="skeleton" style="height:320px"></div>`);
  let s;
  try { s = await api.detalle(id); } catch (x) { setView(`<a class="back" href="#/solicitudes">${ICON.back} Solicitudes</a><div class="notice is-crit">${ICON.info}<div>${esc(x.message)}</div></div>`); return; }
  const d = s.diagnostico || {};
  const mia = s.mi_cotizacion;
  const abierta = s.estado === "abierta" && new Date(s.expira) > new Date();
  const sugeridos = [];
  for (const f of d.findings || []) for (const c of f.causes || []) if (c.key && !sugeridos.find((x) => x.key === c.key)) sugeridos.push(c);
  for (const h of d.expert?.hypotheses || []) for (const k of h.repairKeys || []) if (!sugeridos.find((x) => x.key === k)) sugeridos.push({ key: k, name: REPAIRS[k] });
  const itemsIniciales = mia?.items?.length ? mia.items
    : sugeridos.slice(0, 3).map((c) => ({ repair_key: c.key, nombre: REPAIRS[c.key] || c.name || c.key, repuestos_clp: "", mano_obra_clp: "" }));
  if (!itemsIniciales.length) itemsIniciales.push({ repair_key: "general_diag", nombre: REPAIRS.general_diag || "Diagnóstico", repuestos_clp: "", mano_obra_clp: "" });
  const estadoMia = mia ? { aceptada: ["is-ok", "Aceptada por el cliente"], rechazada: ["is-crit", "No elegida"], retirada: ["", "Retirada"], enviada: ["is-info", "Enviada"] }[mia.estado] : null;
  const h = horasRestantes(s.expira);

  setView(`<a class="back" href="#/solicitudes">${ICON.back} Solicitudes</a>
    ${s.contacto ? `<div class="panel" style="margin-bottom:1rem;border-color:var(--ok)"><div class="contact-card">
        <span class="badge is-ok">Te eligió</span>
        <div style="flex:1;min-width:200px"><h2>${esc(s.contacto.nombre)}</h2><span class="muted">Coordina la visita: ya puede ver tu teléfono y dirección.</span></div>
        <a class="btn" href="tel:${esc(s.contacto.telefono)}">${ICON.phone} ${esc(s.contacto.telefono)}</a>
        <a class="btn btn-primary" target="_blank" rel="noopener" href="https://wa.me/${esc(String(s.contacto.telefono).replace(/\D/g, ""))}">WhatsApp</a>
      </div></div>` : ""}
    <div class="split">
      <article class="ticket">
        <header class="ticket-head">
          <div style="display:flex;justify-content:space-between;gap:1rem;align-items:flex-start">
            <div><h1>${autoNombre(s.vehiculo)}</h1><p class="muted" style="margin:.3rem 0 0">${autoDetalle(s.vehiculo)}</p></div>
            ${d.health ? `<div class="health">${healthRing(d.health.score)}</div>` : ""}
          </div>
          <div class="ticket-meta">
            <span><b>${esc(s.comuna)}</b>, a ${esc(s.distancia_km)} km</span>
            <span>Pedida <b>${hace(s.creado)}</b></span>
            <span>${abierta ? `Quedan <b>${h} h</b> para cotizar` : `<b>${esc(s.estado === "adjudicada" ? "Adjudicada" : s.estado === "cancelada" ? "Cancelada" : "Cerrada")}</b>`}</span>
          </div>
        </header>
        <div class="ticket-body">
          ${s.nota ? `<div class="client-note">${esc(s.nota)}</div>` : ""}
          ${d.expert ? `<div class="expert"><h3>Opinión del mecánico experto de Faro</h3><p style="margin:.35rem 0 0">${esc(d.expert.summary)}</p></div>` : ""}
          ${(d.expert?.hypotheses || []).map((hy) => `<div class="finding"><div class="finding-top"><h3>${esc(hy.title)}</h3>${sevBadge(hy.severity)}</div>
              <div class="prob"><i style="--p:${Math.round((hy.probability || 0) * 100)}%"></i><span>${Math.round((hy.probability || 0) * 100)} % probable</span></div>
              <ul>${(hy.evidence || []).map((e) => `<li>${esc(e)}</li>`).join("")}${(hy.confirm || []).map((e) => `<li>Para confirmar: ${esc(e)}</li>`).join("")}</ul></div>`).join("")}
          <h2 style="margin:1.2rem 0 .4rem">Lo que vieron los sensores</h2>
          ${(d.findings || []).length ? d.findings.map((f) => `<div class="finding"><div class="finding-top"><h3>${esc(f.title)}</h3>${sevBadge(f.severity)}</div>
              <ul>${(f.evidence || []).map((e) => `<li>${esc(e)}</li>`).join("")}</ul>
              ${(f.causes || []).slice(0, 3).map((c) => `<div class="prob"><i style="--p:${Math.round((c.probability || 0) * 100)}%"></i><span>${esc(REPAIRS[c.key] || c.name || c.key)}, ${Math.round((c.probability || 0) * 100)} %</span></div>`).join("")}</div>`).join("")
            : `<p class="muted">Faro no detectó anomalías en los sensores.</p>`}
          ${(d.dtcs || []).length ? `<h2 style="margin:1.2rem 0 .6rem">Códigos de falla</h2><table class="grid"><tbody>${d.dtcs.map((c) => `<tr><td style="width:1%"><span class="code">${esc(c.code || c)}</span></td><td>${esc(c.description || "")}</td><td class="muted small r">${esc({ stored: "guardado", pending: "pendiente", permanent: "permanente", module: "otro módulo" }[c.kind] || "")}</td></tr>`).join("")}</tbody></table>` : ""}
        </div>
      </article>

      <form class="panel quote" id="f" novalidate>
        <div class="panel-head"><h2>${mia ? "Tu cotización" : "Cotizar este trabajo"}</h2>${estadoMia ? `<span class="badge ${estadoMia[0]}">${estadoMia[1]}</span>` : ""}</div>
        <p class="small muted" style="margin:-.4rem 0 1rem">Sugerimos los trabajos según el diagnóstico. Ajusta, agrega o quita lo que necesites.</p>
        <div class="quote-items" id="items"></div>
        <button type="button" class="btn btn-sm" id="add" style="margin-top:.7rem">Agregar trabajo</button>
        <div class="total-line"><span>Total con IVA</span><b class="num" id="tot">$0</b></div>
        <div class="cols-2">
          <label class="field"><span>Plazo</span><select name="plazo">${[0, 1, 2, 3, 5, 7, 10, 15].map((n) => `<option value="${n}" ${Number(mia?.plazo_dias ?? 1) === n ? "selected" : ""}>${n === 0 ? "El mismo día" : n === 1 ? "1 día" : `${n} días`}</option>`).join("")}</select></label>
          ${taller.ofrece_retiro ? `<label class="check" style="margin-top:2.2rem"><input type="checkbox" name="retiro" ${mia?.retiro ? "checked" : ""}> Incluye retiro</label>` : ""}
        </div>
        <label class="field"><span>Mensaje al cliente</span><textarea name="mensaje" rows="3" maxlength="600" placeholder="Qué incluye, garantía, horario de atención…">${esc(mia?.mensaje || "")}</textarea></label>
        <p class="form-error" role="alert"></p>
        ${abierta && (!mia || mia.estado === "enviada" || mia.estado === "retirada")
          ? `<div style="display:flex;gap:.6rem;flex-wrap:wrap"><button class="btn btn-primary" type="submit" style="flex:1">${mia ? "Actualizar cotización" : "Enviar cotización"}</button>
             ${mia?.estado === "enviada" ? `<button class="btn btn-danger" type="button" id="retirar">Retirar</button>` : ""}</div>`
          : `<p class="muted small">Esta solicitud ya no recibe cotizaciones.</p>`}
      </form>
    </div>`);

  const box = document.getElementById("items");
  const opciones = Object.entries(REPAIRS).sort((a, b) => a[1].localeCompare(b[1], "es"));
  const addRow = (it) => {
    const el = document.createElement("div");
    el.className = "qi";
    el.innerHTML = `<div><select class="k" aria-label="Trabajo"><option value="">Otro trabajo…</option>${opciones.map(([k, n]) => `<option value="${esc(k)}" ${k === it.repair_key ? "selected" : ""}>${esc(n)}</option>`).join("")}</select>
        <input class="n" placeholder="Descripción del trabajo" aria-label="Descripción" value="${esc(it.nombre)}" style="margin-top:.45rem"></div>
      <button type="button" class="btn btn-ghost x" title="Quitar trabajo" aria-label="Quitar trabajo">✕</button>
      <div class="prices">
        <label class="money"><small>Repuestos</small><span><input class="p" type="number" min="0" step="1000" inputmode="numeric" value="${esc(it.repuestos_clp)}"></span></label>
        <label class="money"><small>Mano de obra</small><span><input class="m" type="number" min="0" step="1000" inputmode="numeric" value="${esc(it.mano_obra_clp)}"></span></label>
      </div>`;
    el.querySelector(".k").onchange = (e) => { if (e.target.value) el.querySelector(".n").value = REPAIRS[e.target.value]; };
    el.querySelector(".x").onclick = () => { el.remove(); total(); };
    el.querySelectorAll("input").forEach((i) => i.oninput = total);
    box.appendChild(el);
  };
  const leer = () => [...box.querySelectorAll(".qi")].map((el) => ({
    repair_key: el.querySelector(".k").value, nombre: el.querySelector(".n").value.trim(),
    repuestos_clp: Number(el.querySelector(".p").value) || 0, mano_obra_clp: Number(el.querySelector(".m").value) || 0,
  }));
  const total = () => { document.getElementById("tot").textContent = clp(leer().reduce((a, x) => a + x.repuestos_clp + x.mano_obra_clp, 0)); };
  itemsIniciales.forEach(addRow); total();
  document.getElementById("add").onclick = () => addRow({ repair_key: "", nombre: "", repuestos_clp: "", mano_obra_clp: "" });
  const ret = document.getElementById("retirar");
  if (ret) ret.onclick = async () => { if (confirm("¿Retirar tu cotización? El cliente dejará de verla.")) { await api.retirar(mia.id); toast("Cotización retirada"); viewSolicitud(id); } };
  bindForm("f", async (fd) => {
    const items = leer().filter((x) => x.nombre && x.repuestos_clp + x.mano_obra_clp > 0);
    if (!items.length) throw new Error("Agrega al menos un trabajo con su precio.");
    if (items.reduce((a, x) => a + x.repuestos_clp + x.mano_obra_clp, 0) < 1000) throw new Error("El total debe ser de al menos $1.000.");
    await api.cotizar(id, items, Number(fd.get("plazo")) || 0, !!fd.get("retiro"), String(fd.get("mensaje") || ""));
    toast(mia ? "Cotización actualizada" : "Cotización enviada");
    viewSolicitud(id);
  });
}

// ------------------------------------------------------------------------------------------------ mis cotizaciones
async function viewCotizaciones() {
  setView(`<div class="page-head"><div><h1>Mis cotizaciones</h1><p class="lead">Cuando un cliente te elige, aquí aparece su contacto.</p></div></div>
    <div class="stat-row" id="stats"></div><div class="panel" id="l"><div class="skeleton" style="height:60px"></div></div>`);
  const rows = await api.mias().catch((x) => { document.getElementById("l").innerHTML = `<div class="notice is-crit">${ICON.info}<div>${esc(x.message)}</div></div>`; return null; });
  if (!rows) return;
  const l = document.getElementById("l");
  const ganadas = rows.filter((c) => c.estado === "aceptada");
  document.getElementById("stats").innerHTML = `
    <div class="stat"><b>${rows.length}</b><span>enviadas</span></div>
    <div class="stat"><b class="ok">${ganadas.length}</b><span>ganadas</span></div>
    <div class="stat"><b class="num">${clp(ganadas.reduce((a, c) => a + Number(c.total_clp || 0), 0))}</b><span>en trabajos ganados</span></div>`;
  if (!rows.length) { l.innerHTML = `<div class="empty"><h3>Aún no envías cotizaciones</h3><p>Revisa las <a href="#/solicitudes">solicitudes cercanas</a> y envía la primera.</p></div>`; return; }
  const est = (c) => c.estado === "enviada" && c.solicitud_estado !== "abierta" ? ["", "Cerrada"]
    : { aceptada: ["is-ok", "Ganada"], rechazada: ["is-crit", "No elegida"], retirada: ["", "Retirada"], enviada: ["is-info", "Esperando al cliente"] }[c.estado] || ["", c.estado];
  l.innerHTML = `<div class="table-wrap"><table class="grid"><thead><tr><th>Auto</th><th>Comuna</th><th>Enviada</th><th class="r">Total</th><th>Estado</th></tr></thead><tbody>
    ${rows.map((c) => { const [k, t] = est(c); return `<tr class="is-link" data-id="${esc(c.solicitud_id)}">
      <td><b>${autoNombre(c.vehiculo)}</b><div class="small muted">${autoDetalle(c.vehiculo)}</div>
        ${c.contacto ? `<div class="small" style="margin-top:.25rem">${esc(c.contacto.nombre)}, <a href="tel:${esc(c.contacto.telefono)}">${esc(c.contacto.telefono)}</a></div>` : ""}</td>
      <td>${esc(c.comuna)}</td><td class="muted small">${fecha(c.creado)}</td><td class="r num"><b>${clp(c.total_clp)}</b></td>
      <td><span class="badge ${k}">${esc(t)}</span></td></tr>`; }).join("")}</tbody></table></div>`;
  l.querySelectorAll("tr[data-id]").forEach((el) => el.onclick = (e) => { if (e.target.closest("a")) return; location.hash = `#/solicitud/${el.dataset.id}`; });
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
    { id: "s3", creado: new Date(Date.now() - 26 * 3600e3).toISOString(), expira: new Date(Date.now() + 46 * 3600e3).toISOString(), estado: "adjudicada",
      vehiculo: { make: "Toyota", model: "Hilux", year: 2019, displacementL: 2.4, fuel: "DIESEL", km: 98000 }, comuna: "La Reina",
      lat: -33.445, lng: -70.55, distancia_km: 4.8, nota: "Se enciende la luz de motor en subidas.",
      contacto: { nombre: "Carolina Muñoz", telefono: "+56 9 8765 4321" },
      diagnostico: { health: { score: 84, label: "Bueno" }, findings: [{ title: "Filtro de partículas con carga alta", severity: "WATCH", evidence: ["Carga estimada 78 %."], causes: [{ key: "dpf_service", probability: 0.6 }] }],
        dtcs: [{ code: "P2463", description: "Acumulación de hollín en el filtro de partículas", kind: "stored" }] } },
  ];
  const cot = { s3: { id: "c-s3", items: [{ repair_key: "dpf_service", nombre: "Regeneración forzada del filtro de partículas", repuestos_clp: 0, mano_obra_clp: 65000 }], total_clp: 65000, plazo_dias: 1, retiro: false, mensaje: "Incluye escaneo posterior.", estado: "aceptada" } };
  return {
    async session() { return location.hash.startsWith("#/ingresar") || location.hash.startsWith("#/registro") ? null : { user: { email: "demo@faro.cl" } }; },
    async signIn() {}, async signUp() { return false; }, async signOut() { location.hash = "#/ingresar"; }, async reset() {},
    async myTaller() { return yo; },
    async saveTaller(t) { Object.assign(yo, t); },
    async cercanas() {
      return solicitudes.filter((s) => s.estado === "abierta").map((s) => ({ ...s, resumen: { titulos: s.diagnostico.findings.map((f) => f.title), codigos: s.diagnostico.dtcs, experto: s.diagnostico.expert?.summary },
        cotizaciones: cot[s.id] ? 1 : 0, mi_cotizacion: cot[s.id]?.id || null }));
    },
    async detalle(id) { const s = solicitudes.find((x) => x.id === id); return { ...s, mi_cotizacion: cot[id] || null, contacto: cot[id]?.estado === "aceptada" ? s.contacto : null }; },
    async cotizar(id, items, plazo, retiro, mensaje) {
      const total = items.reduce((a, x) => a + x.repuestos_clp + x.mano_obra_clp, 0);
      cot[id] = { id: "c-" + id, items, total_clp: total, plazo_dias: plazo, retiro, mensaje, estado: "enviada" };
    },
    async retirar(cid) { for (const k in cot) if (cot[k].id === cid) cot[k].estado = "retirada"; },
    async mias() {
      return Object.entries(cot).map(([sid, c]) => { const s = solicitudes.find((x) => x.id === sid);
        return { ...c, solicitud_id: sid, creado: new Date(Date.now() - 20 * 3600e3).toISOString(), vehiculo: s.vehiculo, comuna: s.comuna, solicitud_estado: s.estado, contacto: c.estado === "aceptada" ? s.contacto : null }; });
    },
  };
}

route();
