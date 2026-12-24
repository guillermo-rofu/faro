#!/bin/sh
# Versión de demostración (datos de ejemplo, sin conexión a Supabase) para mostrar el diseño.
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
for SITE in taller admin; do
  sh "$DIR/build.sh" "$SITE" >/dev/null
  rm -rf "$DIR/out/demo-$SITE"; cp -R "$DIR/out/$SITE" "$DIR/out/demo-$SITE"
  printf 'window.FARO_DEMO = true;\n' >> "$DIR/out/demo-$SITE/config.js"
done
echo "Listo: web/out/demo-taller y web/out/demo-admin"
