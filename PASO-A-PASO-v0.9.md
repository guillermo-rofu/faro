# Faro v0.9 · Diagnóstico cruzado y puntaje integral (≈10 min)

Esta vez no hay zip: el cambio llega como *pull request* en GitHub. Hazlo en este orden.

---

## A. GitHub: aceptar el cambio (2 min)
1. Abre el repositorio **faro** → pestaña **Pull requests** → abre *Diagnóstico cruzado y puntaje integral*.
2. Abajo, espera que el check **Build Faro** esté en verde (compila la app y corre todas las pruebas).
3. Toca **Merge pull request** → **Confirm merge**.

## B. Supabase: actualizar el mecánico experto (3 min)
Solo cambia una función. Base de datos y secretos quedan igual.

1. En GitHub, abre `backend/dist/expert-diagnosis/index.ts` → botón **Copy raw file** (ícono de dos hojas).
2. En Supabase: **Edge Functions** → `expert-diagnosis` → **Code** → borra todo → pega → **Deploy**.

## C. Instalar la app (3 min)
1. En GitHub: **Actions** → la última ejecución de *Build Faro* (la del merge) → **Artifacts** → `faro-debug-apk`.
2. Instálalo encima del anterior. Tus autos y tu historial se mantienen.

---

## D. Probar
1. Conecta el Montero en frío (idealmente después de una noche detenido) y maneja 15–20 minutos: ralentí, ciudad y un tramo de carretera.
2. En **Inicio** verás:
   - La **nota final** con una frase que la explica y cuántos sensores y pruebas internas se pudieron revisar.
   - **Salud por sistema**: Combustión y mezcla, Enfriamiento, Eléctrico, Emisiones, y Diésel y turbo. Si el auto no entrega los sensores de un sistema, aparece «Sin datos» en vez de una nota inventada.
   - **Avisos a futuro**: aparecen cuando ya hay al menos 3 días distintos de lecturas en 2 semanas (batería que se debilita, mezcla que se empobrece de a poco, etc.).
3. En **Diagnóstico**, cada hallazgo dice de dónde viene: *Patrón cruzado*, *Tendencia*, *Autodiagnóstico de la ECU* o *Código de falla*.
4. Toca **Pedir opinión experta**: al final aparece «Qué opina de los patrones que encontró el teléfono», donde la IA confirma o descarta cada uno.

> Las tendencias necesitan historia: los primeros días no verás avisos a futuro. Es normal.
