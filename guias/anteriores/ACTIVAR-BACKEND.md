# Activar el backend de Faro (≈20 min, sin instalar nada)

Todo se hace desde el navegador. Necesitas los archivos de `backend/dist/`:
`setup.sql`, las cinco funciones (`estimate-price`, `forecast`, `ingest-session`, `vehicle-info`, `vehicle-catalog`)
y el catálogo `backend/data/catalogo_vehiculos.csv` (ver `backend/data/CATALOGO.md`).

## 1. Crear el proyecto en Supabase
1. Entra a **supabase.com** → *Start your project* → inicia sesión con tu cuenta de GitHub.
2. **New project**: nombre `faro`, plan **Free**, región **South America (São Paulo)** (la más cercana a Chile).
3. Inventa una contraseña de base de datos y **guárdala** en un lugar seguro. Espera ~2 minutos a que el proyecto quede listo.

## 2. Crear las tablas
1. Menú izquierdo → **SQL Editor** → *New query*.
2. Abre `setup.sql`, copia **todo**, pégalo y presiona **Run**.
3. Debe decir *Success. No rows returned*.

## 3. Sacar tu llave de Gemini
1. Entra a **aistudio.google.com** con tu cuenta de Google.
2. **Get API key** → *Create API key* → cópiala. Es secreta: no la pegues en ningún otro lugar que el paso 4.

## 4. Guardar la llave como secreto en Supabase
1. Menú izquierdo → **Edge Functions** → **Secrets**.
2. Agrega: nombre `GEMINI_API_KEY`, valor = tu llave → **Save**.
   (Opcional: `GEMINI_MODEL` para cambiar de modelo; recomendado `gemini-3.5-flash`, y `GEMINI_GROUNDING=false` mientras uses el plan gratis.)

## 5. Crear las 5 funciones (repetir para cada una)
1. **Edge Functions** → **Deploy a new function** → **Via Editor**.
2. Nombre **exacto**: `estimate-price` (luego `forecast`, `ingest-session`, `vehicle-info` y `vehicle-catalog`).
3. Borra el código de ejemplo, pega **todo** el archivo `dist/<nombre>/index.ts` correspondiente y presiona **Deploy**.
4. En la configuración de la función (*Details*), **desactiva "Verify JWT"** (puede decir *Verify JWT with legacy secret*) y guarda.
   La función ya verifica por sí misma que la llamada venga de la app de Faro.

## 6. Copiar los datos de conexión
Menú **Project Settings → API Keys** (o el botón **Connect** arriba):
- **Project URL**: `https://xxxxxxxx.supabase.co`
- **Publishable key**: `sb_publishable_...` (si tu proyecto solo muestra la *anon key*, usa esa).
Ambos son públicos por diseño; la llave secreta (*secret / service_role*) **nunca** se copia a la app.

## 7. Conectar la app (GitHub)
1. Tu repositorio → **Settings → Secrets and variables → Actions → New repository secret**:
   - `SUPABASE_URL` = la Project URL
   - `SUPABASE_ANON_KEY` = la publishable key
2. **Actions → Build Faro → Run workflow**. Al terminar, descarga e instala el nuevo APK.
3. En la app, pestaña **Vehículo**: debe decir **"Conectado a Faro Cloud"**.

## Si algo falla
- **La app sigue en "Modo local"**: revisa que los dos secretos de GitHub estén bien escritos y que instalaste el APK *nuevo*.
- **Error 401 en una función**: falta desactivar *Verify JWT* (paso 5.4) o la llave de la app no coincide.
- **Precios siempre "Referencia local"**: revisa el secreto `GEMINI_API_KEY` (paso 4).
- Los registros de cada función están en **Edge Functions → (función) → Logs**.
