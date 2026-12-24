#!/bin/sh
# Arma un sitio para Cloudflare Pages: copia el sitio pedido junto con los archivos compartidos.
# Uso: sh web/build.sh taller   (o admin)  → resultado en web/out/<sitio>
set -e
SITE="$1"
DIR="$(cd "$(dirname "$0")" && pwd)"
[ -d "$DIR/$SITE" ] || { echo "Sitio desconocido: $SITE (usa taller o admin)"; exit 1; }
rm -rf "$DIR/out/$SITE"
mkdir -p "$DIR/out/$SITE"
cp -R "$DIR/shared/." "$DIR/out/$SITE/"
cp -R "$DIR/$SITE/." "$DIR/out/$SITE/"
echo "Listo: web/out/$SITE"
