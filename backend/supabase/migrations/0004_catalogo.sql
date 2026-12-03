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
