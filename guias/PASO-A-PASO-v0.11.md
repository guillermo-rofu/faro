# Faro v0.11 · Diagnóstico contado en simple (≈10 min)

El código ya está subido a GitHub. Solo faltan dos cosas.

## A. Supabase: actualizar el mecánico experto (2 min)
1. En GitHub, abre `backend/dist/expert-diagnosis/index.ts` → botón **Copy raw file**.
2. En Supabase: **Edge Functions** → **expert-diagnosis** → **Code** → borra todo, pega → **Deploy**.

Con esto, la IA también te cuenta el diagnóstico en palabras simples.

## B. Instalar la app (5 min)
1. GitHub → **Actions** → el último **Build Faro** con ✅ → en **Artifacts**, descarga **faro-debug-apk**.
2. En el teléfono, descomprime y abre el `.apk`. Se instala encima de la v0.10 sin borrar nada.
3. En **Ajustes** debe decir **0.11.0**.

## Qué probar
1. **Conectar** con el MX+: la pantalla **Salud** muestra paso a paso lo que Faro está revisando, incluido el kilometraje.
2. Al terminar aparece el **semáforo**, el dibujo de tu auto con la zona afectada y el **relato**.
3. En **Diagnóstico**, toca **Pedir opinión experta**. Al volver a **Salud**, el relato pasa a ser el de la IA.
4. Toca **Ver detalle técnico** para ver el puntaje, los sistemas y los costos.
5. **Vehículo → Kilometraje** muestra los km y de qué computador salieron.
