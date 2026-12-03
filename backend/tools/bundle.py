#!/usr/bin/env python3
"""Junta cada Edge Function con su código compartido en UN solo archivo (dist/<función>/index.ts),
para pegarla directamente en el editor web de Supabase sin instalar nada.
Uso:  python3 backend/tools/bundle.py"""
import pathlib, re

root = pathlib.Path(__file__).resolve().parent.parent
fns = root / "supabase" / "functions"
shared = ["util.ts", "db.ts", "gemini.ts", "catalog.ts"]
imp = re.compile(r'^import\s.*from\s+"(\./|\.\./_shared/)[^"]+";\s*$', re.M)

def body(path):
    return imp.sub("", path.read_text()).strip()

common = "\n\n".join(f"// ---------- _shared/{n} ----------\n" + body(fns / "_shared" / n) for n in shared)
for d in sorted(p for p in fns.iterdir() if p.is_dir() and not p.name.startswith("_")):
    out = root / "dist" / d.name / "index.ts"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(
        f"// Faro · Edge Function \"{d.name}\" en un solo archivo (generado por backend/tools/bundle.py).\n"
        "// Pégalo completo en Supabase → Edge Functions → " + d.name + " → Code, y presiona Deploy.\n\n"
        + common + f"\n\n// ---------- {d.name} ----------\n" + body(d / "index.ts") + "\n")
    print("ok", out.relative_to(root))
