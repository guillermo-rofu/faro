-- Ofertas de repuestos encontradas en tiendas chilenas (por Gemini con búsqueda web), guardadas junto al precio.
alter table price_cache add column if not exists parts jsonb not null default '[]';
-- Vacía la caché de precios para que las próximas consultas traigan también las ofertas de repuestos.
delete from price_cache;
