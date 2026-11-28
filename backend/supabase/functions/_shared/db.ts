// Cliente mínimo de PostgREST (la API REST de Supabase) usando la service_role key.
// Sin dependencias: funciona igual en Deno y en Node.
import { env } from "./util.ts";

function base(): { url: string; key: string } | null {
  const url = env("SUPABASE_URL");
  const key = env("SUPABASE_SERVICE_ROLE_KEY");
  return url && key ? { url: url.replace(/\/$/, ""), key } : null;
}

function headers(key: string, extra: Record<string, string> = {}): Record<string, string> {
  return { apikey: key, authorization: `Bearer ${key}`, "content-type": "application/json", ...extra };
}

/** Lista para el operador in.(...) de PostgREST, con comillas para valores con | o comas. */
export function inList(values: string[]): string {
  return `(${values.map((v) => `"${v.replace(/"/g, '\\"')}"`).join(",")})`;
}

export async function select<T>(table: string, query: Record<string, string>): Promise<T[]> {
  const b = base();
  if (!b) return [];
  const qs = Object.entries(query).map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`).join("&");
  try {
    const res = await fetch(`${b.url}/rest/v1/${table}?${qs}`, { headers: headers(b.key) });
    if (!res.ok) return [];
    return (await res.json()) as T[];
  } catch {
    return [];
  }
}

export async function upsert<T>(table: string, rows: unknown[], onConflict: string, returnRows = false): Promise<T[]> {
  const b = base();
  if (!b || rows.length === 0) return [];
  const prefer = `resolution=merge-duplicates,return=${returnRows ? "representation" : "minimal"}`;
  try {
    const res = await fetch(`${b.url}/rest/v1/${table}?on_conflict=${encodeURIComponent(onConflict)}`, {
      method: "POST",
      headers: headers(b.key, { prefer }),
      body: JSON.stringify(rows),
    });
    if (!res.ok || !returnRows) return [];
    return (await res.json()) as T[];
  } catch {
    return [];
  }
}

export async function insert<T>(table: string, row: unknown): Promise<T | null> {
  const b = base();
  if (!b) return null;
  try {
    const res = await fetch(`${b.url}/rest/v1/${table}`, {
      method: "POST",
      headers: headers(b.key, { prefer: "return=representation" }),
      body: JSON.stringify(row),
    });
    if (!res.ok) return null;
    const out = (await res.json()) as T[];
    return out[0] ?? null;
  } catch {
    return null;
  }
}

export function dbEnabled(): boolean {
  return base() !== null;
}
