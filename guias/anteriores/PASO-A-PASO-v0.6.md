# Faro v0.6 · Foto del padrón — paso a paso (≈25 min)

Necesitas dos archivos descargados:
- **Faro-v0.6-GitHub.zip** → el proyecto completo (app + backend) para subir a GitHub.
- **Faro-v0.6-Supabase.zip** → lo que se pega o importa en Supabase.

Hazlo en este orden: primero Supabase (A), después GitHub (B), y al final la prueba (C).

---

## A. Supabase (desde el navegador)

### A1. Base de datos (2 min)
1. Supabase → **SQL Editor** → *New query*.
2. Abre `setup.sql`, copia **todo**, pégalo y presiona **Run** → *Success*.
   Puedes ejecutarlo aunque ya hayas corrido partes antes: no borra datos ni duplica nada.

### A2. Cargar el catálogo de homologación (5 min, solo una vez)
1. **Table Editor** → abre la tabla **catalogo_vehiculos** (aparece vacía).
2. Botón **Insert** → **Import data from CSV** → elige `catalogo_vehiculos.csv`.
3. Revisa que las columnas calcen (mismos nombres) y presiona **Import**. Son 13.746 filas; puede tardar 1–2 minutos.
4. Comprueba en **SQL Editor**:
   ```sql
   select * from buscar_modelos('MITSUBISHI', 'MONTERO 3.2 DID 4X4', 2015, 3);
   ```
   Debe aparecer *Montero 3,2 DID … 4x4* arriba.
   > Si la tabla ya tenía filas de un intento anterior, primero ejecuta `truncate catalogo_vehiculos cascade;` y vuelve a importar.

### A3. Funciones (10 min)
En **Edge Functions**, para cada carpeta de `funciones/`:
| Función | ¿Qué hacer? |
|---|---|
| `vehicle-catalog` | **Nueva**: *Deploy a new function → Via Editor*, nombre exacto `vehicle-catalog`, pega `index.ts`, **Deploy**. Luego en *Details* desactiva **Verify JWT** y guarda. |
| `vehicle-info` | Ya existe: ábrela → **Code** → borra todo → pega el nuevo `index.ts` → **Deploy**. |
| `estimate-price`, `forecast`, `ingest-session` | Igual que la anterior (reemplazar y **Deploy**). Traen el código compartido actualizado. |

### A4. Secretos (revisar, 1 min)
**Edge Functions → Secrets** debe tener: `GEMINI_API_KEY`, `GEMINI_MODEL = gemini-3.5-flash`, `GEMINI_GROUNDING = false`.

---

## B. GitHub (5 min)
1. Descomprime **Faro-v0.6-GitHub.zip**. Verás la carpeta `faro` con `app`, `backend`, `gradle`, `build.gradle.kts`…
2. En tu repositorio → **Add file → Upload files**.
3. Abre la carpeta `faro`, selecciona **todo su contenido** (no la carpeta `faro` en sí) y arrástralo a la página.
   Son unos 95 archivos (el límite de GitHub es 100 por subida). Los archivos ocultos (`.github`, `.gitignore`) ya están en tu repo y no cambiaron.
4. Escribe "Faro v0.6: foto del padrón" → **Commit changes**.
5. Pestaña **Actions** → espera el check verde de *Build Faro* (≈6 min) → entra a la ejecución → **Artifacts** → descarga `faro-debug-apk`.
6. Instala el APK en el teléfono (reemplaza la versión anterior; tus datos se conservan).

> ⚠️ Revisa que en la raíz del repo `build.gradle.kts` siga empezando con `plugins {` y las 4 líneas `id(...) version ... apply false`. Si GitHub Actions falla, mándame una captura del error.

---

## C. Prueba con tu Montero
1. Abre Faro → pestaña **Vehículo** (o *Mi auto*).
2. Tarjeta **Identificar con el padrón** → **Sacar foto**. Consejos: buena luz, sin reflejos, documento completo y derecho.
3. Revisa lo leído (marca, año, modelo). Si algo quedó mal, corrígelo y toca **Buscar de nuevo**.
4. Elige tu versión (ej. *Montero 3,2 DID 4x4*) → **Es mi auto**.
5. Verás la ilustración de **todoterreno 4x4**, la etiqueta **Confirmado con padrón** y el mensaje del voto.
   - Con el scanner conectado, Faro compara el VIN del padrón con el del auto. Si no coinciden, avisa y **no** vota
     (en modo compra aparece una alerta: puede ser un auto adulterado).
6. Para comprobar el aprendizaje: cuando **dos padrones** de autos con el mismo patrón de VIN voten por la misma versión,
   cualquier auto igual se identificará solo al conectarlo, sin foto. Puedes verlo en Supabase → Table Editor → `vin_patrones_votos`.

## Qué cambió en v0.6
- **App:** lectura del padrón con Google ML Kit (en el teléfono, gratis, sin internet; la foto se borra al terminar),
  elección de versión, voto, ilustración según carrocería en *Salud* y *Vehículo*, alerta de VIN distinto en *Compra*.
- **Servidor:** función nueva `vehicle-catalog` (buscar versión / registrar voto). `vehicle-info` ahora consulta primero
  los VIN confirmados por padrones y le entrega a Gemini la **lista cerrada** de modelos homologados en Chile para esa marca
  y época, en vez de dejarlo adivinar. También devuelve la carrocería.
- **Base de datos:** `setup.sql` se puede re-ejecutar sin riesgo.
- **Pruebas:** 57 automáticas (33 de la app, 24 del servidor).
