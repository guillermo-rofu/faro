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
drop function if exists solicitudes_cercanas();
create or replace function solicitudes_cercanas()
returns table (id uuid, creado timestamptz, expira timestamptz, vehiculo jsonb, resumen jsonb, comuna text,
               distancia_km double precision, cotizaciones int, mi_cotizacion uuid, lat double precision, lng double precision)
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
         (select c.id from cotizaciones c where c.solicitud_id = s.id and c.taller_id = t.id),
         s.lat, s.lng                                      -- ya vienen redondeadas a ~1 km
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
