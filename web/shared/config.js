// Conexión del portal con Supabase. Ambos valores son PÚBLICOS por diseño (la seguridad la dan las reglas de la base).
// Nunca pongas aquí la llave secreta (secret / service_role).
window.FARO_CONFIG = {
  supabaseUrl: "https://zxzifrprdvibghtmbupy.supabase.co",
  supabaseKey: "sb_publishable_wRSKrLnAkND3LDve6nI-Ow_jmEuoiGQ",
  // Mapas: OpenStreetMap, libre y sin costo (no se usa Google Maps). Para alto tráfico se puede cambiar aquí, p. ej. a CARTO con su llave gratuita:
  // mapTiles: { url: "https://basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}.png?key=TU_LLAVE", attribution: "© OpenStreetMap, © CARTO" },
};
