# Faro v0.8 · Paso a paso desde la v0.5 (≈30 min)

Necesitas dos archivos: **Faro-v0.8-Supabase.zip** y **Faro-v0.8-GitHub.zip** (reemplazan a todos los anteriores).
Hazlo en este orden: primero Supabase (A), luego GitHub (B) y al final la prueba (C).

---

## A. Supabase (desde el navegador)

### A1. Base de datos (2 min)
1. **SQL Editor** → *New query*.
2. Pega todo `setup.sql` → **Run** → *Success*. Se puede repetir sin riesgo.

### A2. Catálogo de homologación (5 min, solo una vez)
1. **Table Editor** → tabla `catalogo_vehiculos` → **Insert** → **Import data from CSV** → `catalogo_vehiculos.csv` → **Import**.
2. Son 13.746 filas; tarda 1–2 minutos. Si la tabla ya tenía filas de un intento anterior, no la importes de nuevo.

### A3. Funciones (15 min)
En **Edge Functions**, para cada carpeta de `funciones/`:

| Función | Qué hacer |
|---|---|
| `vehicle-catalog` | **Nueva:** *Deploy a new function → Via Editor*, nombre exacto, pega `index.ts`, **Deploy**. Luego en *Details* desactiva **Verify JWT** y guarda. |
| `expert-diagnosis` | **Nueva:** igual que la anterior (el mecánico experto). |
| `vehicle-info`, `estimate-price`, `forecast`, `ingest-session` | Ya existen: ábrela → **Code** → borra todo → pega el nuevo `index.ts` → **Deploy**. |

### A4. Secretos (revisar)
En **Edge Functions → Secrets** deben estar:
- `GEMINI_API_KEY`
- `GEMINI_MODEL` = `gemini-3.5-flash`
- `GEMINI_GROUNDING` = `false`

---

## B. GitHub (10 min)
GitHub acepta hasta 100 archivos por subida, así que son dos subidas:

1. Descomprime **Faro-v0.8-GitHub.zip** y abre la carpeta `faro`.
2. **Primera subida:** **Add file → Upload files** → arrastra la carpeta **`app`** → **Commit changes**.
3. **Segunda subida:** arrastra todo lo demás de `faro` (todo menos `app`) → **Commit changes**.
4. **Actions** → espera el check verde de *Build Faro* → **Artifacts** → `faro-debug-apk` → instálalo encima del anterior.
   Tus datos pasan solos al garaje.
5. Si quedaron archivos `PASO-A-PASO-v0.6…` o `v0.7` en el repo, puedes borrarlos.

---

## C. Probar
1. **Tema:** en **Vehículo → Apariencia**, elige *Automático*, *Claro* u *Oscuro*.
2. **Mecánico experto:** conecta el Montero y maneja 10–15 minutos. Luego, en **Diagnóstico**, toca **Pedir opinión experta**.
   - Analiza todos los sensores aunque no haya códigos de falla.
   - Si haces pruebas guiadas antes (En vivo → Pruebas), las toma en cuenta.
3. **Padrón:** en **Vehículo → Identificar con el padrón**, saca una foto y elige tu versión.
4. **Cobertura:** en **En vivo → Cobertura**, mándame una captura con tu Montero.

Si algo falla (GitHub Actions o la app), mándame una captura.
