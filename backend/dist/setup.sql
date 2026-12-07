-- Faro · configuración completa de la base de datos (pegar entera en Supabase → SQL Editor → Run)
-- Se puede ejecutar más de una vez sin problema.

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


-- Ofertas de repuestos encontradas en tiendas chilenas (por Gemini con búsqueda web), guardadas junto al precio.
alter table price_cache add column if not exists parts jsonb not null default '[]';
-- Vacía la caché de precios para que las próximas consultas traigan también las ofertas de repuestos.
delete from price_cache;


-- Faro · Catálogo oficial de vehículos homologados en Chile + VIN aprendidos desde el padrón
-- Fuente: Nómina de Vehículos Livianos y Medianos Homologados (actualizada al 25-nov-2026), transformada por Faro.

create extension if not exists pg_trgm;

-- 1) Catálogo: una fila por versión homologada
create table if not exists catalogo_vehiculos (
  id                  int primary key,
  marca               text not null,
  modelo_familia      text,            -- "Montero", "Accent", "Range Rover Evoque"
  modelo_base         text,            -- denominación sin cilindrada ni carrocería
  version             text not null,   -- texto oficial completo
  carroceria_oficial  text,            -- como lo dice la homologación ("Station Wagon" incluye SUV)
  carroceria_faro     text,            -- SUV | Sedan | Hatchback | Pickup | 4x4 | Furgon | Deportivo | StationWagon
  anio_homologacion   int,
  fecha_homologacion  date,
  combustible         text,            -- GASOLINE | DIESEL | HYBRID | PHEV | ELECTRIC | GAS_DUAL | HYDROGEN
  energia             text,
  tecnologia          text,
  cilindrada_l        numeric(4,2),
  transmision         text,            -- Manual | Automática
  transmision_tipo    text,            -- CVT | DCT
  traccion            text,            -- 4x4 | 4x2 (cuando la versión lo dice)
  turbo               boolean,         -- true si la versión lo indica; vacío = no se sabe
  puertas             int,
  potencia_kw         numeric(7,1),
  potencia_hp         int,
  norma_emisiones     text,
  co2_gkm             numeric(7,1),
  rend_ciudad_kml     numeric(6,2),
  rend_carretera_kml  numeric(6,2),
  rend_mixto_kml      numeric(6,2),
  rend_wltc_kml       numeric(6,2),
  categoria           text,
  pbv_kg              numeric(8,1),
  entre_ejes_mm       numeric(8,1),
  importador          text,
  certificado         text,
  codigo_informe      text,
  busqueda            text generated always as (lower(marca || ' ' || coalesce(modelo_base, '') || ' ' || version)) stored
);
create index if not exists catalogo_busqueda_trgm on catalogo_vehiculos using gin (busqueda gin_trgm_ops);
create index if not exists catalogo_marca_familia on catalogo_vehiculos (lower(marca), lower(modelo_familia), anio_homologacion);

-- Es información pública oficial: la app puede leerla directamente (autocompletar marca/modelo).
alter table catalogo_vehiculos enable row level security;
drop policy if exists "catalogo lectura publica" on catalogo_vehiculos;
create policy "catalogo lectura publica" on catalogo_vehiculos for select to anon, authenticated using (true);
grant select on catalogo_vehiculos to anon, authenticated;

-- 2) VIN aprendidos: cada padrón confirmado es un "voto" que asocia un patrón de VIN (11 caracteres) a una versión
create table if not exists vin_patrones_votos (
  vin_pattern   text not null check (vin_pattern ~ '^[A-HJ-NPR-Z0-9]{11}$'),
  catalogo_id   int not null references catalogo_vehiculos(id),
  marca         text,
  modelo        text,
  anio          int,
  fuente        text not null default 'padron',   -- padron | usuario
  votos         int not null default 1,
  primer_voto   timestamptz not null default now(),
  ultimo_voto   timestamptz not null default now(),
  primary key (vin_pattern, catalogo_id)
);
alter table vin_patrones_votos enable row level security;   -- solo las Edge Functions escriben

-- Ganador por patrón. "confirmado" = al menos 2 padrones y 75% de acuerdo (un error aislado no contamina la base)
create or replace view vin_patrones with (security_invoker = true) as
select distinct on (vin_pattern)
  vin_pattern, catalogo_id, marca, modelo, anio, votos, total,
  (votos >= 2 and votos::float / total >= 0.75) as confirmado
from (select v.*, sum(v.votos) over (partition by v.vin_pattern) as total from vin_patrones_votos v) t
order by vin_pattern, votos desc, ultimo_voto desc;

create or replace function votar_vin_patron(p_pattern text, p_catalogo_id int, p_marca text, p_modelo text, p_anio int, p_fuente text default 'padron')
returns void language sql security definer set search_path = public as $$
  insert into vin_patrones_votos (vin_pattern, catalogo_id, marca, modelo, anio, fuente)
  values (upper(left(p_pattern, 11)), p_catalogo_id, p_marca, p_modelo, p_anio, p_fuente)
  on conflict (vin_pattern, catalogo_id)
  do update set votos = vin_patrones_votos.votos + 1, ultimo_voto = now();
$$;
revoke execute on function votar_vin_patron(text, int, text, text, int, text) from public, anon, authenticated;

-- 3) Búsqueda difusa: el texto del padrón ("MONTERO 3.2 DID") contra el catálogo.
--    Puntaje = parecido del texto + bonus si coincide la cilindrada escrita + cercanía al año del auto.
create or replace function buscar_modelos(p_marca text, p_texto text, p_anio int default null, p_limite int default 8)
returns table (id int, marca text, modelo_familia text, version text, carroceria_faro text, combustible text,
               cilindrada_l numeric, transmision text, traccion text, anio_homologacion int, puntaje real)
language sql stable set search_path = public as $$
  with q as (
    select lower(coalesce(p_marca, '') || ' ' || coalesce(p_texto, '')) as texto,
           nullif(replace(substring(coalesce(p_texto, '') from '\d[.,]\d'), ',', '.'), '')::numeric as cil
  )
  select c.id, c.marca, c.modelo_familia, c.version, c.carroceria_faro, c.combustible,
         c.cilindrada_l, c.transmision, c.traccion, c.anio_homologacion,
         (similarity(c.busqueda, q.texto)
           + case when q.cil is not null and c.cilindrada_l = q.cil then 0.15 else 0 end
           - case when p_anio is not null and c.anio_homologacion is not null
                  then least(abs(p_anio - c.anio_homologacion), 15) * 0.012 else 0 end)::real as puntaje
  from catalogo_vehiculos c, q
  where (p_marca is null or lower(c.marca) = lower(p_marca) or similarity(lower(c.marca), lower(p_marca)) > 0.5)
    and (p_anio is null or c.anio_homologacion <= p_anio + 1)
    and similarity(c.busqueda, q.texto) > 0.1
  order by puntaje desc, c.id
  limit greatest(1, least(p_limite, 30));
$$;


-- Faro v0.6.1 · Correcciones
-- 1) Un voto por teléfono y patrón de VIN. Antes, el mismo teléfono (o alguien con la llave pública) podía votar
--    dos veces y "confirmar" solo un patrón. Ahora cada instalación manda un identificador anónimo (hash) y los
--    votos se cuentan por votante distinto. Máximo 20 patrones por votante al día.
-- 2) Lista de modelos por marca calculada en la base: la consulta anterior se cortaba en 1.000 filas
--    (límite de Supabase) y en marcas grandes Gemini recibía una lista incompleta.

create table if not exists vin_patrones_votantes (
  vin_pattern  text not null check (vin_pattern ~ '^[A-HJ-NPR-Z0-9]{11}$'),
  votante      text not null check (length(votante) between 16 and 128),
  catalogo_id  int  not null references catalogo_vehiculos (id),
  anio         int,
  fuente       text not null default 'padron',
  creado       timestamptz not null default now(),
  primary key (vin_pattern, votante)
);
create index if not exists votantes_dia on vin_patrones_votantes (votante, creado);
alter table vin_patrones_votantes enable row level security;   -- solo las Edge Functions escriben

drop function if exists votar_vin_patron(text, int, text, text, int, text);

create or replace function votar_vin_patron(
  p_pattern text, p_catalogo_id int, p_marca text, p_modelo text, p_anio int,
  p_fuente text default 'padron', p_votante text default null
) returns void language plpgsql security definer set search_path = public as $$
declare
  pat text := upper(left(p_pattern, 11));
begin
  if p_votante is null or length(p_votante) < 16 then
    raise exception 'votante requerido';
  end if;
  if (select count(*) from vin_patrones_votantes
      where votante = p_votante and creado > now() - interval '1 day' and vin_pattern <> pat) >= 20 then
    raise exception 'demasiados votos hoy';
  end if;

  -- un voto por votante y patrón: si vuelve a votar, cambia su elección
  insert into vin_patrones_votantes (vin_pattern, votante, catalogo_id, anio, fuente)
  values (pat, p_votante, p_catalogo_id, p_anio, coalesce(p_fuente, 'padron'))
  on conflict (vin_pattern, votante)
  do update set catalogo_id = excluded.catalogo_id, anio = excluded.anio, fuente = excluded.fuente, creado = now();

  -- el conteo (que usa la vista vin_patrones) se recalcula desde los votantes distintos
  delete from vin_patrones_votos where vin_pattern = pat;
  insert into vin_patrones_votos (vin_pattern, catalogo_id, marca, modelo, anio, fuente, votos, primer_voto, ultimo_voto)
  select pat, v.catalogo_id, c.marca, c.modelo_familia, max(v.anio), 'padron', count(*), min(v.creado), max(v.creado)
  from vin_patrones_votantes v join catalogo_vehiculos c on c.id = v.catalogo_id
  where v.vin_pattern = pat
  group by v.catalogo_id, c.marca, c.modelo_familia;
end;
$$;
revoke execute on function votar_vin_patron(text, int, text, text, int, text, text) from public, anon, authenticated;

create or replace function familias_marca(p_marca text, p_desde int default null)
returns table (modelo_familia text, carroceria_faro text)
language sql stable set search_path = public as $$
  select c.modelo_familia, mode() within group (order by c.carroceria_faro) as carroceria_faro
  from catalogo_vehiculos c
  where lower(c.marca) = lower(p_marca)
    and (p_desde is null or c.anio_homologacion >= p_desde)
    and c.modelo_familia is not null and c.modelo_familia <> ''
  group by c.modelo_familia
  order by c.modelo_familia
  limit 300;
$$;
