// Utilidades comunes para las Edge Functions (Deno en Supabase; también corren en Node 22+ para tests).

declare const Deno: { env: { get(name: string): string | undefined }; serve(h: (r: Request) => Promise<Response>): void } | undefined;

export function env(name: string, fallback = ""): string {
  const fromDeno = typeof Deno !== "undefined" ? Deno.env.get(name) : undefined;
  // deno-lint-ignore no-explicit-any
  const fromNode = (globalThis as any).process?.env?.[name];
  return fromDeno ?? fromNode ?? fallback;
}

export function serve(handler: (r: Request) => Promise<Response>): void {
  if (typeof Deno !== "undefined") Deno.serve(handler);
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

export async function readJson(req: Request): Promise<Record<string, unknown> | null> {
  if (req.method !== "POST") return null;
  try {
    const body = await req.json();
    return body && typeof body === "object" ? (body as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

export function str(v: unknown, max = 80): string {
  return typeof v === "string" ? v.trim().slice(0, max) : "";
}

export function num(v: unknown): number | null {
  const n = typeof v === "number" ? v : typeof v === "string" ? Number(v) : NaN;
  return Number.isFinite(n) ? n : null;
}

export function norm(s: string): string {
  return s.toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").replace(/\s+/g, " ").trim();
}

export interface Vehicle {
  make: string;
  model: string;
  year: number | null;
  fuel: string;
  displacementL: number | null;
  aspiration: string;
}

export function parseVehicle(v: unknown): Vehicle | null {
  if (!v || typeof v !== "object") return null;
  const o = v as Record<string, unknown>;
  const make = str(o.make, 40);
  if (!make) return null;
  const year = num(o.year);
  return {
    make,
    model: str(o.model, 60),
    year: year && year > 1980 && year < 2100 ? Math.round(year) : null,
    fuel: str(o.fuel, 20) || "GASOLINE",
    displacementL: num(o.displacementL),
    aspiration: str(o.aspiration, 20) || "NATURAL",
  };
}

export function describeVehicle(v: Vehicle): string {
  const fuel = ({ GASOLINE: "bencina", DIESEL: "diésel", HYBRID: "híbrido" } as Record<string, string>)[v.fuel] ?? v.fuel;
  const parts = [v.make, v.model, v.year ?? "", v.displacementL ? `${v.displacementL.toFixed(1)} L` : "", fuel,
    v.aspiration === "TURBO" ? "turbo" : ""];
  return parts.filter((p) => String(p).length > 0).join(" ");
}

/** Redondea a miles de pesos. */
export function clp(n: number): number {
  return Math.round(n / 1000) * 1000;
}
