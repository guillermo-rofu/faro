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


-- Faro v0.9 · Portal de talleres (fase 3)
-- Flujo: el dueño del auto pide cotizaciones desde la app → los talleres ADHERIDOS (aprobados por Faro) cercanos
-- ven el diagnóstico sin datos de contacto → cotizan → el cliente compara y acepta una → recién ahí ambos ven el contacto.
-- Seguridad: las tablas no se leen directo; todo pasa por funciones que validan quién pregunta (talleres con su cuenta,
-- la app con un token secreto por solicitud que solo conoce el teléfono que la creó).
-- Se puede ejecutar más de una vez.

create extension if not exists pgcrypto;

-- ---------------------------------------------------------------------------------------------------------------
-- 1) Talleres: cada cuenta del portal tiene un taller. Entra como "pendiente" y Faro lo aprueba.
create table if not exists talleres (
  id              uuid primary key default gen_random_uuid(),
  owner           uuid not null unique references auth.users (id) on delete cascade,
  nombre          text not null check (length(nombre) between 2 and 80),
  telefono        text not null check (length(telefono) between 6 and 20),
  email           text,
  direccion       text not null default '',
  comuna          text not null default '',
  lat             double precision check (lat between -56 and -17),
  lng             double precision check (lng between -110 and -66),
  radio_km        int not null default 15 check (radio_km between 2 and 60),
  marcas          text[] not null default '{}',          -- vacío = todas
  especialidades  text[] not null default '{}',
  ofrece_retiro   boolean not null default false,
  estado          text not null default 'pendiente' check (estado in ('pendiente', 'aprobado', 'suspendido')),
  creado          timestamptz not null default now()
);
alter table talleres enable row level security;

-- El taller ve y edita su ficha, pero no puede aprobarse a sí mismo.
drop policy if exists "taller ve su ficha" on talleres;
create policy "taller ve su ficha" on talleres for select to authenticated using (owner = auth.uid());
drop policy if exists "taller crea su ficha" on talleres;
create policy "taller crea su ficha" on talleres for insert to authenticated with check (owner = auth.uid() and estado = 'pendiente');
drop policy if exists "taller edita su ficha" on talleres;
create policy "taller edita su ficha" on talleres for update to authenticated using (owner = auth.uid()) with check (owner = auth.uid());
grant select, insert, update on talleres to authenticated;

create or replace function talleres_proteger_estado() returns trigger language plpgsql as $$
begin
  -- solo el panel de Supabase (rol de servicio) cambia el estado
  if coalesce(auth.role(), '') = 'authenticated' then
    if tg_op = 'INSERT' then new.estado := 'pendiente';
    else new.estado := old.estado; end if;
  end if;
  return new;
end;
$$;
drop trigger if exists talleres_estado on talleres;
create trigger talleres_estado before insert or update on talleres for each row execute function talleres_proteger_estado();

-- ---------------------------------------------------------------------------------------------------------------
-- 2) Solicitudes de cotización (las crea la app a través de la función "solicitudes").
create table if not exists solicitudes (
  id              uuid primary key default gen_random_uuid(),
  creado          timestamptz not null default now(),
  expira          timestamptz not null default now() + interval '72 hours',
  estado          text not null default 'abierta' check (estado in ('abierta', 'adjudicada', 'cancelada')),
  token_hash      text not null,                         -- sha256 del token que guarda el teléfono
  dispositivo     text not null default '',              -- hash anónimo del teléfono (límite de solicitudes)
  vehiculo        jsonb not null,                        -- marca, modelo, año, motor, combustible, km (sin VIN)
  diagnostico     jsonb not null,                        -- hallazgos, códigos, opinión experta
  nota            text not null default '',
  lat             double precision not null,             -- ubicación APROXIMADA (redondeada a ~1 km)
  lng             double precision not null,
  comuna          text not null default '',
  contacto        jsonb not null,                        -- nombre y teléfono: oculto hasta aceptar
  cotizacion_aceptada uuid
);
create index if not exists solicitudes_abiertas on solicitudes (estado, expira);
alter table solicitudes enable row level security;           -- sin políticas: nadie la lee directo
revoke all on solicitudes from anon, authenticated;

-- ---------------------------------------------------------------------------------------------------------------
-- 3) Cotizaciones de los talleres.
create table if not exists cotizaciones (
  id              uuid primary key default gen_random_uuid(),
  solicitud_id    uuid not null references solicitudes (id) on delete cascade,
  taller_id       uuid not null references talleres (id) on delete cascade,
  items           jsonb not null default '[]',           -- [{repair_key, nombre, repuestos_clp, mano_obra_clp}]
  total_clp       bigint not null check (total_clp between 1000 and 50000000),
  plazo_dias      int not null default 1 check (plazo_dias between 0 and 60),
  retiro          boolean not null default false,
  mensaje         text not null default '' check (length(mensaje) <= 600),
  estado          text not null default 'enviada' check (estado in ('enviada', 'aceptada', 'rechazada', 'retirada')),
  creado          timestamptz not null default now(),
  actualizado     timestamptz not null default now(),
  unique (solicitud_id, taller_id)
);
alter table cotizaciones enable row level security;
revoke all on cotizaciones from anon, authenticated;

-- ---------------------------------------------------------------------------------------------------------------
-- Utilidades
create or replace function distancia_km(lat1 double precision, lng1 double precision, lat2 double precision, lng2 double precision)
returns double precision language sql immutable as $$
  select 6371 * 2 * asin(sqrt(
    power(sin(radians(lat2 - lat1) / 2), 2) +
    cos(radians(lat1)) * cos(radians(lat2)) * power(sin(radians(lng2 - lng1) / 2), 2)))
$$;

-- Taller aprobado de quien llama (o null)
create or replace function mi_taller_aprobado() returns talleres language sql stable security definer set search_path = public as $$
  select t.* from talleres t where t.owner = auth.uid() and t.estado = 'aprobado' limit 1
$$;
revoke execute on function mi_taller_aprobado() from public, anon;

-- ---------------------------------------------------------------------------------------------------------------
-- 4) Portal: solicitudes abiertas dentro del radio del taller (sin contacto del cliente)
create or replace function solicitudes_cercanas()
returns table (id uuid, creado timestamptz, expira timestamptz, vehiculo jsonb, resumen jsonb, comuna text,
               distancia_km double precision, cotizaciones int, mi_cotizacion uuid)
language sql stable security definer set search_path = public as $$
  with t as (select * from mi_taller_aprobado())
  select s.id, s.creado, s.expira, s.vehiculo,
         jsonb_build_object(
           'titulos', coalesce((select jsonb_agg(f->>'title') from jsonb_array_elements(s.diagnostico->'findings') f), '[]'::jsonb),
           'codigos', coalesce(s.diagnostico->'dtcs', '[]'::jsonb),
           'experto', s.diagnostico->'expert'->>'summary'),
         s.comuna,
         round(distancia_km(t.lat, t.lng, s.lat, s.lng)::numeric, 1)::double precision,
         (select count(*)::int from cotizaciones c where c.solicitud_id = s.id and c.estado <> 'retirada'),
         (select c.id from cotizaciones c where c.solicitud_id = s.id and c.taller_id = t.id)
  from solicitudes s, t
  where s.estado = 'abierta' and s.expira > now()
    and t.lat is not null and distancia_km(t.lat, t.lng, s.lat, s.lng) <= t.radio_km
    and (cardinality(t.marcas) = 0 or exists (select 1 from unnest(t.marcas) m where lower(m) = lower(s.vehiculo->>'make')))
  order by s.creado desc
  limit 100
$$;
revoke execute on function solicitudes_cercanas() from public, anon;
grant execute on function solicitudes_cercanas() to authenticated;

-- Detalle de una solicitud para cotizar (el contacto solo aparece si ESTE taller ganó)
create or replace function detalle_solicitud(p_id uuid) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare t talleres; s solicitudes; mia cotizaciones;
begin
  select * into t from mi_taller_aprobado();
  if t.id is null then raise exception 'taller no aprobado'; end if;
  select * into s from solicitudes where id = p_id;
  if s.id is null then raise exception 'no existe'; end if;
  select * into mia from cotizaciones where solicitud_id = p_id and taller_id = t.id;
  if mia.id is null and (t.lat is null or distancia_km(t.lat, t.lng, s.lat, s.lng) > t.radio_km) then
    raise exception 'fuera de tu zona';
  end if;
  return jsonb_build_object(
    'id', s.id, 'creado', s.creado, 'expira', s.expira, 'estado', s.estado, 'vehiculo', s.vehiculo,
    'diagnostico', s.diagnostico, 'nota', s.nota, 'comuna', s.comuna,
    'distancia_km', round(distancia_km(t.lat, t.lng, s.lat, s.lng)::numeric, 1),
    'mi_cotizacion', case when mia.id is null then null else to_jsonb(mia) end,
    'contacto', case when mia.estado = 'aceptada' then s.contacto else null end);
end;
$$;
revoke execute on function detalle_solicitud(uuid) from public, anon;
grant execute on function detalle_solicitud(uuid) to authenticated;

-- Enviar o modificar la cotización (mientras la solicitud siga abierta)
create or replace function cotizar(p_solicitud uuid, p_items jsonb, p_plazo_dias int, p_retiro boolean, p_mensaje text)
returns uuid language plpgsql security definer set search_path = public as $$
declare t talleres; s solicitudes; total bigint; cid uuid; it jsonb; limpio jsonb := '[]'::jsonb;
begin
  select * into t from mi_taller_aprobado();
  if t.id is null then raise exception 'taller no aprobado'; end if;
  select * into s from solicitudes where id = p_solicitud for update;
  if s.id is null or s.estado <> 'abierta' or s.expira <= now() then raise exception 'la solicitud ya no está abierta'; end if;
  if t.lat is null or distancia_km(t.lat, t.lng, s.lat, s.lng) > t.radio_km then raise exception 'fuera de tu zona'; end if;
  if jsonb_typeof(p_items) <> 'array' or jsonb_array_length(p_items) = 0 or jsonb_array_length(p_items) > 15 then
    raise exception 'agrega entre 1 y 15 ítems';
  end if;
  for it in select * from jsonb_array_elements(p_items) loop
    limpio := limpio || jsonb_build_array(jsonb_build_object(
      'repair_key', left(coalesce(it->>'repair_key', ''), 40),
      'nombre', left(coalesce(nullif(it->>'nombre', ''), 'Trabajo'), 80),
      'repuestos_clp', greatest(0, least(coalesce((it->>'repuestos_clp')::bigint, 0), 20000000)),
      'mano_obra_clp', greatest(0, least(coalesce((it->>'mano_obra_clp')::bigint, 0), 20000000))));
  end loop;
  select sum((x->>'repuestos_clp')::bigint + (x->>'mano_obra_clp')::bigint) into total from jsonb_array_elements(limpio) x;
  insert into cotizaciones (solicitud_id, taller_id, items, total_clp, plazo_dias, retiro, mensaje)
  values (p_solicitud, t.id, limpio, total, greatest(0, least(coalesce(p_plazo_dias, 1), 60)), coalesce(p_retiro, false) and t.ofrece_retiro,
          left(coalesce(p_mensaje, ''), 600))
  on conflict (solicitud_id, taller_id) do update
    set items = excluded.items, total_clp = excluded.total_clp, plazo_dias = excluded.plazo_dias, retiro = excluded.retiro,
        mensaje = excluded.mensaje, estado = 'enviada', actualizado = now()
    where cotizaciones.estado in ('enviada', 'retirada')
  returning id into cid;
  if cid is null then raise exception 'tu cotización ya fue respondida'; end if;

  -- Cada precio cotizado alimenta los precios reales de Faro (tabla quotes, usada por estimate-price)
  insert into quotes (workshop_id, make, model, year, repair_key, region, amount_clp)
  select t.id, coalesce(s.vehiculo->>'make', ''), coalesce(s.vehiculo->>'model', ''), nullif(s.vehiculo->>'year', '')::int,
         x->>'repair_key', 'Santiago', (x->>'repuestos_clp')::bigint + (x->>'mano_obra_clp')::bigint
  from jsonb_array_elements(limpio) x
  where x->>'repair_key' <> '' and (x->>'repuestos_clp')::bigint + (x->>'mano_obra_clp')::bigint > 0
    and coalesce(s.vehiculo->>'make', '') <> '';
  return cid;
end;
$$;
revoke execute on function cotizar(uuid, jsonb, int, boolean, text) from public, anon;
grant execute on function cotizar(uuid, jsonb, int, boolean, text) to authenticated;

create or replace function retirar_cotizacion(p_id uuid) returns void language sql security definer set search_path = public as $$
  update cotizaciones set estado = 'retirada', actualizado = now()
  where id = p_id and estado = 'enviada' and taller_id = (select id from mi_taller_aprobado());
$$;
revoke execute on function retirar_cotizacion(uuid) from public, anon;
grant execute on function retirar_cotizacion(uuid) to authenticated;

-- Mis cotizaciones (con el contacto del cliente cuando me eligió)
create or replace function mis_cotizaciones()
returns table (id uuid, solicitud_id uuid, estado text, total_clp bigint, creado timestamptz, vehiculo jsonb, comuna text,
               solicitud_estado text, contacto jsonb)
language sql stable security definer set search_path = public as $$
  select c.id, c.solicitud_id, c.estado, c.total_clp, c.creado, s.vehiculo, s.comuna, s.estado,
         case when c.estado = 'aceptada' then s.contacto else null end
  from cotizaciones c join solicitudes s on s.id = c.solicitud_id
  where c.taller_id = (select id from mi_taller_aprobado())
  order by c.creado desc limit 200
$$;
revoke execute on function mis_cotizaciones() from public, anon;
grant execute on function mis_cotizaciones() to authenticated;

-- ---------------------------------------------------------------------------------------------------------------
-- 5) App (solo a través de la función "solicitudes", con el rol de servicio): ofertas y aceptación por token.
create or replace function ofertas_solicitud(p_id uuid, p_token_hash text) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare s solicitudes;
begin
  select * into s from solicitudes where id = p_id and token_hash = p_token_hash;
  if s.id is null then return null; end if;
  return jsonb_build_object(
    'id', s.id, 'estado', case when s.estado = 'abierta' and s.expira <= now() then 'expirada' else s.estado end,
    'creado', s.creado, 'expira', s.expira,
    'ofertas', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', c.id, 'taller', t.nombre, 'comuna', t.comuna,
        'distancia_km', round(distancia_km(s.lat, s.lng, t.lat, t.lng)::numeric, 1),
        'total_clp', c.total_clp, 'items', c.items, 'plazo_dias', c.plazo_dias, 'retiro', c.retiro, 'mensaje', c.mensaje,
        'estado', c.estado, 'creado', c.creado,
        'contacto', case when c.estado = 'aceptada'
                         then jsonb_build_object('telefono', t.telefono, 'direccion', t.direccion, 'email', t.email) else null end)
        order by c.total_clp)
      from cotizaciones c join talleres t on t.id = c.taller_id
      where c.solicitud_id = s.id and c.estado <> 'retirada'), '[]'::jsonb));
end;
$$;

create or replace function aceptar_cotizacion(p_id uuid, p_token_hash text, p_cotizacion uuid) returns boolean
language plpgsql security definer set search_path = public as $$
declare s solicitudes;
begin
  select * into s from solicitudes where id = p_id and token_hash = p_token_hash for update;
  if s.id is null or s.estado <> 'abierta' then return false; end if;
  if not exists (select 1 from cotizaciones where id = p_cotizacion and solicitud_id = p_id and estado = 'enviada') then return false; end if;
  update cotizaciones set estado = case when id = p_cotizacion then 'aceptada' else 'rechazada' end, actualizado = now()
  where solicitud_id = p_id and estado = 'enviada';
  update solicitudes set estado = 'adjudicada', cotizacion_aceptada = p_cotizacion where id = p_id;
  return true;
end;
$$;

create or replace function cancelar_solicitud(p_id uuid, p_token_hash text) returns boolean
language sql security definer set search_path = public as $$
  with u as (update solicitudes set estado = 'cancelada' where id = p_id and token_hash = p_token_hash and estado = 'abierta' returning 1)
  select exists (select 1 from u)
$$;

revoke execute on function ofertas_solicitud(uuid, text) from public, anon, authenticated;
revoke execute on function aceptar_cotizacion(uuid, text, uuid) from public, anon, authenticated;
revoke execute on function cancelar_solicitud(uuid, text) from public, anon, authenticated;

-- Las funciones del servidor de Faro (rol de servicio) sí pueden llamar a estas.
grant execute on function ofertas_solicitud(uuid, text) to service_role;
grant execute on function aceptar_cotizacion(uuid, text, uuid) to service_role;
grant execute on function cancelar_solicitud(uuid, text) to service_role;
grant execute on function votar_vin_patron(text, int, text, text, int, text, text) to service_role;
grant select, insert, update on solicitudes to service_role;


-- Faro · Fase 1 · Panel de administración (admin.rofu.cl)
-- Quién es administrador: los correos de la tabla "admins" (con el correo confirmado en Supabase Auth).
-- Todo pasa por funciones que primero verifican que quien pregunta es administrador: aunque alguien copie la página,
-- la base de datos no le entrega nada. Cada cambio queda registrado en "admin_log".
-- El VIN completo nunca se guarda: la búsqueda calcula su huella y la compara.
-- Se puede ejecutar más de una vez.

create extension if not exists pgcrypto;

-- ---------------------------------------------------------------------------------------------------------------
-- 1) Administradores y registro de cambios
create table if not exists admins (
  email   text primary key check (email = lower(email)),
  creado  timestamptz not null default now()
);
alter table admins enable row level security;               -- sin políticas: nadie la lee directo
revoke all on admins from anon, authenticated;

create table if not exists admin_log (
  id       bigint generated always as identity primary key,
  quien    text not null,
  accion   text not null,
  detalle  jsonb not null default '{}',
  creado   timestamptz not null default now()
);
alter table admin_log enable row level security;
revoke all on admin_log from anon, authenticated;

create or replace function es_admin() returns boolean language sql stable security definer set search_path = public, auth as $$
  select exists (
    select 1 from admins a join auth.users u on lower(u.email) = a.email
    where u.id = auth.uid() and u.email_confirmed_at is not null
  );
$$;

create or replace function exigir_admin() returns text language plpgsql stable security definer set search_path = public, auth as $$
declare v_email text;
begin
  if not es_admin() then raise exception 'Solo administradores de Faro' using errcode = '42501'; end if;
  select lower(email) into v_email from auth.users where id = auth.uid();
  return v_email;
end;
$$;

create or replace function admin_soy_admin() returns boolean language sql stable security definer set search_path = public, auth as $$
  select es_admin();
$$;

-- El estado de un taller lo cambian el panel de Supabase o un administrador (nunca el propio taller).
create or replace function talleres_proteger_estado() returns trigger language plpgsql security definer set search_path = public, auth as $$
begin
  if coalesce(auth.role(), '') = 'authenticated' and not es_admin() then
    if tg_op = 'INSERT' then new.estado := 'pendiente';
    else new.estado := old.estado; end if;
  end if;
  return new;
end;
$$;

-- ---------------------------------------------------------------------------------------------------------------
-- 2) Resumen general: números, tendencia de 12 semanas, marcas, códigos y hallazgos más comunes
create or replace function admin_resumen() returns jsonb language plpgsql stable security definer set search_path = public as $$
declare r jsonb;
begin
  perform exigir_admin();
  with s as (select * from diagnostic_sessions),
  semanas as (
    select generate_series(date_trunc('week', now()) - interval '11 weeks', date_trunc('week', now()), interval '1 week') as semana
  )
  select jsonb_build_object(
    'autos',            (select count(*) from vehicles),
    'escaneos',         (select count(*) from s),
    'escaneos_7d',      (select count(*) from s where created_at > now() - interval '7 days'),
    'escaneos_30d',     (select count(*) from s where created_at > now() - interval '30 days'),
    'puntaje_promedio', (select round(avg(health_score)) from s where created_at > now() - interval '90 days'),
    'talleres',         (select coalesce(jsonb_object_agg(estado, n), '{}') from (select estado, count(*) n from talleres group by estado) t),
    'solicitudes',      (select count(*) from solicitudes),
    'solicitudes_30d',  (select count(*) from solicitudes where creado > now() - interval '30 days'),
    'solicitudes_abiertas', (select count(*) from solicitudes where estado = 'abierta' and expira > now()),
    'adjudicadas',      (select count(*) from solicitudes where estado = 'adjudicada'),
    'con_ofertas',      (select count(distinct solicitud_id) from cotizaciones),
    'cotizaciones',     (select count(*) from cotizaciones),
    'monto_cotizado',   (select coalesce(sum(total_clp), 0) from cotizaciones where estado <> 'retirada'),
    'monto_aceptado',   (select coalesce(sum(total_clp), 0) from cotizaciones where estado = 'aceptada'),
    'reparaciones',     (select count(*) from repair_outcomes),
    'acierto',          (select case when count(*) = 0 then null else round(100.0 * count(*) filter (where predicted) / count(*)) end from repair_outcomes),
    'serie', (
      select coalesce(jsonb_agg(jsonb_build_object(
        'semana', to_char(w.semana, 'YYYY-MM-DD'),
        'escaneos', (select count(*) from s where date_trunc('week', s.created_at) = w.semana),
        'solicitudes', (select count(*) from solicitudes so where date_trunc('week', so.creado) = w.semana),
        'cotizaciones', (select count(*) from cotizaciones c where date_trunc('week', c.creado) = w.semana)
      ) order by w.semana), '[]') from semanas w
    ),
    'marcas', (
      select coalesce(jsonb_agg(jsonb_build_object('marca', make, 'autos', n) order by n desc), '[]')
      from (select coalesce(nullif(make, ''), 'sin marca') make, count(*) n from vehicles group by 1 order by 2 desc limit 8) m
    ),
    'codigos', (
      select coalesce(jsonb_agg(jsonb_build_object('codigo', c, 'veces', n) order by n desc), '[]')
      from (select c, count(*) n from s, unnest(s.dtcs_stored || s.dtcs_pending) c group by c order by 2 desc limit 10) x
    ),
    'hallazgos', (
      select coalesce(jsonb_agg(jsonb_build_object('id', id, 'veces', n) order by n desc), '[]')
      from (select f->>'id' id, count(*) n from s, jsonb_array_elements(s.findings) f where f ? 'id' group by 1 order by 2 desc limit 10) x
    )
  ) into r;
  return r;
end;
$$;

-- ---------------------------------------------------------------------------------------------------------------
-- 3) Autos: lista con su último chequeo, y la línea de tiempo de uno
create or replace function admin_autos(p_q text default '', p_limite int default 50, p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = public as $$
declare q text := '%' || lower(coalesce(trim(p_q), '')) || '%';
begin
  perform exigir_admin();
  return (
    select jsonb_build_object(
      'total', (select count(*) from vehicles v where (v.make || ' ' || v.model || ' ' || coalesce(v.year::text, '')) ilike q),
      'autos', coalesce(jsonb_agg(x order by x->>'ultimo' desc nulls last), '[]')
    )
    from (
      select jsonb_build_object(
        'id', v.id, 'marca', v.make, 'modelo', v.model, 'anio', v.year, 'combustible', v.fuel,
        'cilindrada', v.displacement_l, 'aspiracion', v.aspiration, 'registrado', v.created_at,
        'chequeos', (select count(*) from diagnostic_sessions s where s.vehicle_id = v.id),
        'ultimo', l.created_at, 'puntaje', l.health_score, 'km', l.odometer_km,
        'codigos', coalesce(to_jsonb(l.dtcs_stored || l.dtcs_pending), '[]')
      ) x
      from vehicles v
      left join lateral (select * from diagnostic_sessions s where s.vehicle_id = v.id order by created_at desc limit 1) l on true
      where (v.make || ' ' || v.model || ' ' || coalesce(v.year::text, '')) ilike q
      order by l.created_at desc nulls last
      limit least(greatest(p_limite, 1), 200) offset greatest(p_offset, 0)
    ) t
  );
end;
$$;

create or replace function admin_auto(p_id uuid) returns jsonb language plpgsql stable security definer set search_path = public as $$
begin
  perform exigir_admin();
  return (
    select jsonb_build_object(
      'auto', to_jsonb(v) - 'vin_hash',
      'chequeos', coalesce((
        select jsonb_agg(jsonb_build_object(
          'id', s.id, 'fecha', s.created_at, 'km', s.odometer_km, 'fuente_km', s.odometer_source,
          'puntaje', s.health_score, 'confianza', s.confidence, 'codigos', s.dtcs_stored, 'pendientes', s.dtcs_pending,
          'hallazgos', s.findings, 'sensores', s.sensor_stats, 'muestras', s.sample_count, 'version', s.app_version
        ) order by s.created_at desc) from diagnostic_sessions s where s.vehicle_id = v.id), '[]'),
      'reparaciones', coalesce((
        select jsonb_agg(to_jsonb(o) order by o.created_at desc) from repair_outcomes o where o.vehicle_id = v.id), '[]'),
      'cotizaciones', coalesce((
        select jsonb_agg(to_jsonb(q) order by q.created_at desc)
        from quotes q join diagnostic_sessions s on s.id = q.session_id where s.vehicle_id = v.id), '[]')
    )
    from vehicles v where v.id = p_id
  );
end;
$$;

-- Busca por VIN sin guardarlo: calcula la misma huella que la app (SHA-256 de "faro-v1" + VIN en mayúsculas).
create or replace function admin_buscar_vin(p_vin text) returns jsonb language plpgsql stable security definer set search_path = public, extensions as $$
declare
  v_vin text := upper(regexp_replace(coalesce(p_vin, ''), '[^A-Za-z0-9]', '', 'g'));
  v_id uuid;
begin
  perform exigir_admin();
  if length(v_vin) <> 17 then raise exception 'El VIN debe tener 17 caracteres' using errcode = '22023'; end if;
  select id into v_id from vehicles where vin_hash = encode(digest('faro-v1' || v_vin, 'sha256'), 'hex');
  return jsonb_build_object(
    'id', v_id,
    'patron', left(v_vin, 11),
    'ficha', (select to_jsonb(c) - 'vin_pattern' from vin_cache c where c.vin_pattern = left(v_vin, 11))
  );
end;
$$;

-- ---------------------------------------------------------------------------------------------------------------
-- 4) Talleres: lista con su actividad y cambio de estado (aprobar / suspender / volver a pendiente)
create or replace function admin_talleres(p_estado text default null) returns jsonb language plpgsql stable security definer set search_path = public as $$
begin
  perform exigir_admin();
  return coalesce((
    select jsonb_agg(jsonb_build_object(
      'id', t.id, 'nombre', t.nombre, 'telefono', t.telefono, 'email', t.email, 'direccion', t.direccion,
      'comuna', t.comuna, 'lat', t.lat, 'lng', t.lng, 'radio_km', t.radio_km, 'marcas', t.marcas,
      'especialidades', t.especialidades, 'retiro', t.ofrece_retiro, 'estado', t.estado, 'creado', t.creado,
      'cotizaciones', (select count(*) from cotizaciones c where c.taller_id = t.id),
      'ganadas', (select count(*) from cotizaciones c where c.taller_id = t.id and c.estado = 'aceptada'),
      'monto_ganado', (select coalesce(sum(total_clp), 0) from cotizaciones c where c.taller_id = t.id and c.estado = 'aceptada')
    ) order by (t.estado = 'pendiente') desc, t.creado desc)
    from talleres t where p_estado is null or t.estado = p_estado
  ), '[]');
end;
$$;

create or replace function admin_estado_taller(p_id uuid, p_estado text, p_motivo text default '') returns jsonb
language plpgsql security definer set search_path = public as $$
declare v_quien text; v_antes text;
begin
  v_quien := exigir_admin();
  if p_estado not in ('pendiente', 'aprobado', 'suspendido') then raise exception 'Estado inválido' using errcode = '22023'; end if;
  select estado into v_antes from talleres where id = p_id for update;
  if v_antes is null then raise exception 'Taller no encontrado' using errcode = 'P0002'; end if;
  update talleres set estado = p_estado where id = p_id;
  insert into admin_log (quien, accion, detalle)
  values (v_quien, 'estado_taller', jsonb_build_object('taller', p_id, 'antes', v_antes, 'ahora', p_estado, 'motivo', left(coalesce(p_motivo, ''), 300)));
  return jsonb_build_object('id', p_id, 'estado', p_estado);
end;
$$;

-- ---------------------------------------------------------------------------------------------------------------
-- 5) Solicitudes de cotización: lista y detalle (el contacto del cliente se muestra enmascarado)
create or replace function enmascarar_telefono(p text) returns text language sql immutable as $$
  select case when length(coalesce(p, '')) < 4 then '••••' else repeat('•', greatest(length(p) - 3, 1)) || right(p, 3) end;
$$;

create or replace function admin_solicitudes(p_estado text default null, p_limite int default 100) returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform exigir_admin();
  return coalesce((
    select jsonb_agg(x order by x->>'creado' desc) from (
      select jsonb_build_object(
        'id', s.id, 'creado', s.creado, 'expira', s.expira,
        'estado', case when s.estado = 'abierta' and s.expira < now() then 'vencida' else s.estado end,
        'vehiculo', s.vehiculo, 'comuna', s.comuna, 'lat', s.lat, 'lng', s.lng,
        'ofertas', (select count(*) from cotizaciones c where c.solicitud_id = s.id and c.estado <> 'retirada'),
        'mejor', (select min(total_clp) from cotizaciones c where c.solicitud_id = s.id and c.estado <> 'retirada'),
        'aceptada', (select total_clp from cotizaciones c where c.id = s.cotizacion_aceptada),
        'resumen', s.diagnostico->'findings'->0->>'title'
      ) x
      from solicitudes s
      where p_estado is null
         or (p_estado = 'vencida' and s.estado = 'abierta' and s.expira < now())
         or (p_estado = 'abierta' and s.estado = 'abierta' and s.expira >= now())
         or (p_estado not in ('vencida', 'abierta') and s.estado = p_estado)
      order by s.creado desc limit least(greatest(p_limite, 1), 500)
    ) t
  ), '[]');
end;
$$;

create or replace function admin_solicitud(p_id uuid) returns jsonb language plpgsql stable security definer set search_path = public as $$
begin
  perform exigir_admin();
  return (
    select jsonb_build_object(
      'id', s.id, 'creado', s.creado, 'expira', s.expira, 'estado', s.estado, 'vehiculo', s.vehiculo,
      'diagnostico', s.diagnostico, 'nota', s.nota, 'comuna', s.comuna, 'lat', s.lat, 'lng', s.lng,
      'contacto', jsonb_build_object('nombre', left(coalesce(s.contacto->>'nombre', ''), 1) || '•••',
                                     'telefono', enmascarar_telefono(s.contacto->>'telefono')),
      'cotizaciones', coalesce((
        select jsonb_agg(jsonb_build_object(
          'id', c.id, 'taller', t.nombre, 'comuna', t.comuna, 'total', c.total_clp, 'items', c.items,
          'plazo_dias', c.plazo_dias, 'retiro', c.retiro, 'mensaje', c.mensaje, 'estado', c.estado, 'creado', c.creado
        ) order by c.total_clp) from cotizaciones c join talleres t on t.id = c.taller_id where c.solicitud_id = s.id), '[]')
    )
    from solicitudes s where s.id = p_id
  );
end;
$$;

-- ---------------------------------------------------------------------------------------------------------------
-- Permisos: solo usuarios con sesión pueden llamarlas, y cada una vuelve a verificar que sea administrador.
do $$
declare f text;
begin
  foreach f in array array[
    'es_admin()', 'exigir_admin()', 'admin_soy_admin()', 'admin_resumen()', 'admin_autos(text, int, int)', 'admin_auto(uuid)',
    'admin_buscar_vin(text)', 'admin_talleres(text)', 'admin_estado_taller(uuid, text, text)',
    'admin_solicitudes(text, int)', 'admin_solicitud(uuid)'
  ] loop
    execute format('revoke all on function %s from public, anon', f);
    execute format('grant execute on function %s to authenticated', f);
  end loop;
end $$;

-- Para darte acceso, cambia el correo y ejecuta esta línea (puedes agregar más correos):
-- insert into admins (email) values ('tu-correo@ejemplo.cl') on conflict do nothing;
