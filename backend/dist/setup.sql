-- Faro · configuración completa de la base de datos (pegar entera en Supabase → SQL Editor → Run)

-- Faro · esquema inicial
-- Objetivo: 1) caché de estimaciones de Gemini (para no pagar dos veces la misma consulta)
--           2) dataset propio de diagnósticos, cotizaciones y reparaciones confirmadas para entrenar el modelo.
-- Todas las tablas tienen RLS activado y SIN políticas para "anon": solo las Edge Functions
-- (con service_role) pueden leer/escribir. La app nunca toca la base directamente.

create extension if not exists pgcrypto;

-- ---------------------------------------------------------------------------
-- Caché de precios por modelo + reparación (fuente: Gemini con búsqueda web)
-- ---------------------------------------------------------------------------
create table if not exists price_cache (
  cache_key      text primary key,              -- make|model|year|repair_key|region
  make           text not null,
  model          text not null default '',
  year           int,
  repair_key     text not null,
  region         text not null default 'Santiago',
  min_clp        bigint not null,
  max_clp        bigint not null,
  parts_min_clp  bigint,
  parts_max_clp  bigint,
  labor_hours    numeric(5,2),
  confidence     text,                          -- alta | media | baja (declarada por el modelo)
  notes          text,
  sources        jsonb not null default '[]',   -- URLs usadas por la búsqueda
  llm_model      text,
  created_at     timestamptz not null default now(),
  expires_at     timestamptz not null default now() + interval '30 days'
);
create index if not exists price_cache_lookup on price_cache (make, model, repair_key);

-- ---------------------------------------------------------------------------
-- Caché de proyecciones de 6 meses por modelo y tramo de kilometraje
-- ---------------------------------------------------------------------------
create table if not exists forecast_cache (
  cache_key   text primary key,                 -- make|model|year|fuel|km_bucket|history
  payload     jsonb not null,
  llm_model   text,
  created_at  timestamptz not null default now(),
  expires_at  timestamptz not null default now() + interval '30 days'
);

-- ---------------------------------------------------------------------------
-- Dataset propio (solo con consentimiento explícito del usuario)
-- ---------------------------------------------------------------------------
create table if not exists vehicles (
  id               uuid primary key default gen_random_uuid(),
  vin_hash         text unique not null,        -- SHA-256 del VIN + sal; el VIN real no se guarda
  make             text,
  model            text,
  year             int,
  fuel             text,
  displacement_l   numeric(3,1),
  aspiration       text,
  created_at       timestamptz not null default now()
);

create table if not exists diagnostic_sessions (
  id               uuid primary key default gen_random_uuid(),
  vehicle_id       uuid references vehicles(id) on delete cascade,
  created_at       timestamptz not null default now(),
  odometer_km      int,
  odometer_source  text,                        -- ecu | dashboard | unknown
  health_score     int,
  confidence       text,
  dtcs_stored      text[] not null default '{}',
  dtcs_pending     text[] not null default '{}',
  findings         jsonb not null default '[]', -- [{id, severity, confidence, causes:[{key,p}]}]
  sensor_stats     jsonb not null default '{}', -- medias por condición (ralentí/crucero) — no datos crudos
  sample_count     int,
  app_version      text
);
create index if not exists sessions_vehicle on diagnostic_sessions (vehicle_id, created_at desc);

-- Cotizaciones de talleres (fase marketplace)
create table if not exists quotes (
  id             uuid primary key default gen_random_uuid(),
  session_id     uuid references diagnostic_sessions(id) on delete set null,
  workshop_id    uuid,
  make           text not null,
  model          text not null default '',
  year           int,
  repair_key     text not null,
  region         text not null default 'Santiago',
  amount_clp     bigint not null check (amount_clp > 0),
  created_at     timestamptz not null default now()
);
create index if not exists quotes_lookup on quotes (make, model, repair_key, created_at desc);

-- Reparación realmente hecha: la "etiqueta" que entrena y valida el modelo
create table if not exists repair_outcomes (
  id               uuid primary key default gen_random_uuid(),
  session_id       uuid references diagnostic_sessions(id) on delete set null,
  vehicle_id       uuid references vehicles(id) on delete cascade,
  repair_key       text not null,
  predicted        boolean not null,            -- ¿la app lo había anticipado?
  final_cost_clp   bigint,
  odometer_km      int,
  created_at       timestamptz not null default now()
);

-- Precio observado en el mercado: cuando hay ≥3 cotizaciones recientes, reemplaza a Gemini
create or replace view price_observations with (security_invoker = true) as
select make, model, repair_key, region,
       count(*)                                                     as n,
       percentile_cont(0.2) within group (order by amount_clp)::bigint as p20_clp,
       percentile_cont(0.5) within group (order by amount_clp)::bigint as median_clp,
       percentile_cont(0.8) within group (order by amount_clp)::bigint as p80_clp,
       max(created_at)                                              as last_quote_at
from quotes
where created_at > now() - interval '180 days'
group by make, model, repair_key, region;

alter table price_cache          enable row level security;
alter table forecast_cache       enable row level security;
alter table vehicles             enable row level security;
alter table diagnostic_sessions  enable row level security;
alter table quotes               enable row level security;
alter table repair_outcomes      enable row level security;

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
