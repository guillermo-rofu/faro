-- Caché de fichas técnicas por PATRÓN de VIN (primeros 11 caracteres: fabricante, modelo, motor, año, planta).
-- El número de serie (últimos 6) nunca se guarda ni se envía: la ficha es la misma para todos los autos del patrón.
create table if not exists vin_cache (
  vin_pattern  text primary key,               -- p.ej. KMHCT41BAEU
  payload      jsonb not null,
  sources      text[] not null default '{}',   -- nhtsa | ai
  created_at   timestamptz not null default now(),
  expires_at   timestamptz not null default now() + interval '180 days'
);
alter table vin_cache enable row level security;
