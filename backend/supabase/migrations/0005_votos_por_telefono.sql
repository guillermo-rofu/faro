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
