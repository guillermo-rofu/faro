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

## C. Instalar la app en tu teléfono (5 min)
1. En el computador, en GitHub: pestaña **Actions** → toca la primera fila de *Build Faro* (la más reciente, con check verde).
2. Baja hasta **Artifacts** → toca **faro-debug-apk**. Se descarga un archivo `faro-debug-apk.zip`.
3. Descomprímelo: adentro está `app-debug.apk`.
4. Pásalo al teléfono (WhatsApp a ti mismo, Google Drive o cable USB).
5. En el teléfono, toca el archivo `app-debug.apk`.
   - Si aparece **«Por tu seguridad, tu teléfono no puede instalar apps desconocidas»**: toca **Configuración** → activa **Permitir de esta fuente** → vuelve atrás.
6. Toca **Actualizar** (o **Instalar**). Si Play Protect avisa, toca **Instalar de todas formas**.
7. Abre Faro. Tus autos y tu historial siguen ahí: no desinstales la versión anterior, porque eso sí borra el historial.

---

## D. Probar
1. Conecta el Montero en frío (idealmente después de una noche detenido) y maneja 15–20 minutos: ralentí, ciudad y un tramo de carretera.
2. En **Inicio** verás:
   - La **nota final** con una frase que la explica y cuántos sensores y pruebas internas se pudieron revisar.
   - **Salud por sistema**: Combustión y mezcla, Enfriamiento, Eléctrico, Emisiones, y Diésel y turbo. Si el auto no entrega los sensores de un sistema, aparece «Sin datos» en vez de una nota inventada.
   - **Avisos a futuro**: aparecen cuando ya hay al menos 3 días distintos de lecturas en 2 semanas (batería que se debilita, mezcla que se empobrece de a poco, etc.).
3. Arriba en **Inicio** aparece **En palabras simples**: qué tiene el auto, por qué importa, qué tan urgente es y cuánto cuesta, sin términos de mecánica. En **Diagnóstico** está la lista completa, y el botón **Cotizar** la incluye al compartir.
4. En **Diagnóstico**, cada hallazgo dice de dónde viene: *Patrón cruzado*, *Tendencia*, *Autodiagnóstico de la ECU* o *Código de falla*.
5. Toca **Pedir opinión experta**: al final aparece «Qué opina de los patrones que encontró el teléfono», donde la IA confirma o descarta cada uno.

> Las tendencias necesitan historia: los primeros días no verás avisos a futuro. Es normal.
