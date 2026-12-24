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
