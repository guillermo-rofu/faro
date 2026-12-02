# Faro · v0.4 (Android + backend)

**Tu auto, sin secretos.**  Logo y archivos de marca en `brand/` (SVG).

App Android (Kotlin + Jetpack Compose) que se conecta al escáner **KONNWEI KW905** (ELM327 v1.5, Bluetooth), lee los sensores del auto en tiempo real y entrega:

- **Indicador de salud 0–100**, general y por sistema (motor, aire/combustible, refrigeración, eléctrico, emisiones).
- **Prediagnóstico multisensor** que detecta patrones fuera de rango **aunque no haya check engine**.
- **Causas probables con su probabilidad** y **costo estimado en CLP** de la próxima reparación.
- **Rangos ajustados al vehículo** según el VIN (marca, año), la cilindrada, el combustible y si es turbo.
- Botón **"Cotizar"**, que comparte el prediagnóstico por WhatsApp o correo. Es la semilla del marketplace de talleres.

Novedades v0.2:
- **Precios de mercado con Gemini + búsqueda en Google**, cacheados por modelo para no pagar dos veces la misma consulta, y reemplazados automáticamente por **cotizaciones reales** cuando existan.
- **Kilometraje real** leído del computador (si el auto lo entrega) y **verificación de odómetro** contra el tablero.
- **Modo Compra**: cuánto tendrá que invertir un comprador de usado en los **próximos 6 meses** (fallas detectadas + pauta del fabricante + fallas típicas del modelo), con informe para negociar.
- **Base de datos propia** (opt-in, anónima) de diagnósticos, cotizaciones y reparaciones confirmadas para entrenar el modelo.

**Costo operativo: $0 en piloto.** El diagnóstico sigue corriendo en el teléfono. La nube (Supabase + Gemini) es opcional y cabe en los planes gratuitos; sin ella la app funciona igual con estimaciones locales.

---

## Compilar

**Opción A: en la nube con GitHub (sin instalar nada, gratis)**
1. Sube esta carpeta a un repositorio de GitHub (puede ser privado).
2. Pestaña **Actions → Build Faro**: compila sola en cada push y corre todos los tests.
3. Al terminar (~6 min), descarga el artefacto **faro-debug-apk**, pásalo al teléfono e instálalo (Android pedirá permitir "orígenes desconocidos").
4. Opcional: en *Settings → Secrets → Actions* agrega `SUPABASE_URL` y `SUPABASE_ANON_KEY` para que el APK venga conectado al backend.

**Opción B: en tu computador**

1. Instala **Android Studio** (Ladybug 2024.2 o superior) con JDK 17.
2. *File → Open* → selecciona la carpeta `faro`.
3. Espera a que Gradle sincronice. La primera vez descarga dependencias.
4. Conecta tu teléfono Android (8.0 o superior) con depuración USB y presiona ▶ **Run**.

Por línea de comandos: `./gradlew assembleDebug` → el APK queda en `app/build/outputs/apk/debug/`.
Tests: `./gradlew test` (app, 22 tests) y `node --test backend/test/functions.test.ts` (backend, 12 tests, Node 22+).

## Probar sin auto (modo demo)

**Conectar → Modo demo** y elige un escenario. El simulador imita un Hyundai Accent 2014 con el tiempo acelerado 6×, así que en 2–3 minutos ves el calentamiento y un ciclo de manejo completo:

| Escenario | Qué debería detectar la app |
|---|---|
| Auto sano | Salud 100, sin hallazgos |
| Toma de aire | Mezcla pobre que mejora con carga → toma de aire (+ código P0171) |
| Termostato pegado | El motor no llega a temperatura → termostato |
| Alternador débil | Voltaje de carga bajo **sin ningún código de falla** |
| Catalizador agotado | La sonda trasera copia a la delantera → catalizador (+ P0420) |
| Falla de encendido | Ralentí inestable → bujías/bobinas (+ P0302) |

## Conectar el KW905 real

1. Enchufa el KW905 en el puerto OBD2 (bajo el volante) y pon el contacto en ON o enciende el motor.
2. En la app: **Conectar → Permitir Bluetooth**.
3. Si aparece en "emparejados", tócalo (conexión clásica). Si no aparece, usa **Buscar adaptadores BLE**: el KW905 suele exponer un servicio BLE.
4. La app lee el VIN automáticamente. En la pestaña **Vehículo** confirma la cilindrada, el combustible y si es turbo, y guarda. Esto ajusta los rangos.
5. El monitoreo sigue con la pantalla apagada (servicio en primer plano con notificación). Para detenerlo, usa el botón de la notificación o "Detener".

> El KW905 es un adaptador Bluetooth sin conexión propia: necesita que el teléfono esté en el auto. Para monitoreo 24/7 sin celular hará falta un dongle 4G (ver hoja de ruta).

---

## Backend con Gemini (opcional, recomendado)

```
App ──► Supabase Edge Functions ──► 1) cotizaciones reales (≥3)  ──► si no:
          (guarda la API key)        2) caché de Gemini (30 días)  ──► si no:
                                     3) Gemini + Google Search     ──► guarda en caché
                                     4) referencia local de la app (si todo falla)
```

La **API key de Gemini nunca va en la app** (se podría extraer del APK). Vive como secreto en Supabase.

### Puesta en marcha (≈20 minutos)

**Sin instalar nada:** sigue `ACTIVAR-BACKEND.md` (todo desde el navegador, con los archivos de `backend/dist/`, generados por `backend/tools/bundle.py`).

**Con la CLI de Supabase** (alternativa para desarrolladores):

1. Crea un proyecto gratis en [supabase.com](https://supabase.com).
2. En el *SQL Editor* ejecuta, en orden, `backend/supabase/migrations/0001_init.sql` y `0002_vin_cache.sql`.
3. Crea una API key de Gemini en [Google AI Studio](https://aistudio.google.com).
4. Instala la [Supabase CLI](https://supabase.com/docs/guides/cli) y, dentro de `backend/`:
   ```bash
   supabase init            # conserva las carpetas existentes
   supabase link --project-ref <tu-proyecto>
   supabase secrets set GEMINI_API_KEY=<tu-key> GEMINI_MODEL=gemini-2.5-flash GEMINI_GROUNDING=true
   supabase functions deploy estimate-price --no-verify-jwt
   supabase functions deploy forecast --no-verify-jwt
   supabase functions deploy ingest-session --no-verify-jwt
   supabase functions deploy vehicle-info --no-verify-jwt
   ```
5. En `local.properties` (raíz del proyecto Android, no se sube a git):
   ```
   supabase.url=https://<tu-proyecto>.supabase.co
   supabase.anonKey=<clave anon pública>
   ```
6. Recompila la app. En **Vehículo → Datos y privacidad** debería decir "Conectado a Faro Cloud".

### Costos

| Componente | Plan gratuito | Por qué alcanza |
|---|---|---|
| Gemini 2.5 Flash con búsqueda en Google | 500 consultas con búsqueda/día | Cada combinación modelo + reparación se consulta **una vez al mes** y queda en caché para todos los usuarios |
| Supabase (Postgres + Edge Functions) | 500 MB de base, 500.000 invocaciones/mes | Se guardan resúmenes, no datos crudos de sensores |

El modelo se cambia con `GEMINI_MODEL` sin recompilar la app. Los modelos Gemini 3 dan mejor calidad, pero su búsqueda web requiere el plan pagado.

**Privacidad:** en el plan gratuito, Google usa el contenido para mejorar sus productos. Por eso a Gemini solo se envía marca, modelo, año, motor y kilometraje: nunca el VIN, datos del usuario ni ubicación. En producción conviene pasar al plan pagado, que no usa los datos. El dataset propio guarda el VIN como hash SHA-256 y solo si el usuario activa "Compartir diagnósticos anónimos". Revisa con un abogado el cumplimiento de la nueva ley chilena de protección de datos personales (Ley 21.719) antes del lanzamiento.

### Cómo se alimenta el modelo

| Tabla | Qué guarda | Para qué sirve |
|---|---|---|
| `diagnostic_sessions` | Hallazgos, códigos, estadísticas de sensores por condición, kilometraje | Entradas (*features*) |
| `quotes` | Cotizaciones de talleres (fase marketplace) | Precio real; con ≥3 reemplaza a Gemini automáticamente (vista `price_observations`) |
| `repair_outcomes` | Qué se reparó realmente, cuánto costó y si la app lo había anticipado | Etiquetas para entrenar y medir precisión |
| `price_cache` / `forecast_cache` | Respuestas de Gemini con sus fuentes web | Ahorro de costo y auditoría |

Con unos miles de `repair_outcomes` se puede entrenar un modelo propio de probabilidad de falla y costo, y correrlo en el teléfono (TensorFlow Lite). Es más barato y más preciso que el LLM para este dominio.

---

## Ficha automática desde el VIN

Al leer el VIN (o al escribirlo en **Vehículo → Completar datos con el VIN**), el backend arma la ficha:

1. **NHTSA vPIC**, el decodificador oficial y gratuito de EE.UU. Es muy completo para autos del mercado norteamericano; para autos asiáticos o europeos vendidos en Chile suele entregar solo marca y año.
2. **Gemini con búsqueda web** completa lo que falte (modelo, motor, cilindrada, turbo, cadena o correa). Nunca pisa un dato oficial, y se le pide dejar en blanco lo que no sepa con certeza.

Cada dato se muestra con su origen (**Oficial** o **IA**). La ficha completa el perfil y ajusta los rangos de los sensores, pero nunca pisa lo que el usuario corrigió a mano.

**Privacidad:** solo viaja el *patrón* del VIN (los 11 primeros caracteres: fabricante, modelo, motor, año y planta), nunca el número de serie. La ficha se guarda por patrón, así que todos los autos del mismo modelo y motor comparten una sola consulta.

## Kilometraje real: alcance honesto

- **Odómetro por OBD2 (PID A6):** se lee automáticamente si el auto lo entrega. Es obligatorio desde el año modelo 2019 en autos para California; en autos asiáticos o europeos vendidos en Chile el soporte varía.
- **Verificación:** si el tablero y el computador difieren más de 3 %, la app lo marca como **crítico** (posible odómetro adulterado o tablero cambiado). También avisa si el kilometraje es inusualmente bajo para la antigüedad del auto.
- **Lo que aún no hace:** comparar el kilometraje guardado en *otros módulos* (ABS, caja, carrocería), que es la prueba más fuerte de adulteración. Requiere protocolos de cada fabricante (UDS) y un adaptador más avanzado que el KW905. Está en la hoja de ruta.

---

## Arquitectura

```
app/src/main/java/cl/faro/
├── obd/            Comunicación con el escáner
│   ├── Elm327.kt               Protocolo ELM327 + parser (PIDs, VIN, DTC, monitores)
│   ├── Sensor.kt               27 parámetros (26 PIDs OBD-II genéricos + voltaje de batería) y su decodificación
│   ├── ClassicSppTransport.kt  Bluetooth clásico (SPP)
│   ├── BleTransport.kt         Bluetooth LE (detecta FFF0/FFE0/18F0 automáticamente)
│   └── SimulatedTransport.kt   Simulador con 6 escenarios de falla
├── vehicle/        El vehículo
│   ├── VinDecoder.kt           VIN → marca, región, año, dígito verificador (offline)
│   └── SensorRanges.kt         Rangos normales por vehículo y condición de manejo
├── diagnosis/      Motor de diagnóstico (Kotlin puro, testeable)
│   ├── RuleEngine.kt           Reglas multisensor
│   ├── DtcLibrary.kt           ~80 códigos de falla en español con causas probables
│   ├── RepairCatalog.kt        57 reparaciones con precios referenciales CLP
│   ├── CostEstimator.kt        Precio según marca, antigüedad y probabilidad
│   └── DiagnosisEngine.kt      Orquesta reglas + códigos + salud + costos; texto para compartir
├── purchase/       Modo compra: ForecastEngine (6 meses), MileageCheck, informe de compra
├── cloud/          Cliente del backend (precios, proyección, ingesta anónima)
├── monitor/        MonitorManager (sesión en vivo) + MonitorService (primer plano)
├── data/           Persistencia local en JSON (ficha del vehículo, historial de salud)
└── ui/             Compose: Salud, En vivo, Diagnóstico, Compra, Vehículo, hoja de conexión

backend/supabase/
├── migrations/0001_init.sql     Esquema: cachés + dataset (RLS activado)
└── functions/                   estimate-price · forecast · ingest-session (Deno/TypeScript)
```

### Cómo diagnostica

Cada lectura se clasifica según la **condición de manejo**: ralentí en caliente, crucero, alta carga o motor apagado. Las reglas comparan el comportamiento entre condiciones, que es lo que hace un mecánico experto:

- **Mezcla pobre**: si mejora al subir la carga → toma de aire. Si empeora → bomba o filtro de combustible. Si el MAF lee bajo → sensor MAF sucio.
- **Catalizador**: compara la oscilación de la sonda trasera con la delantera.
- **Alternador**: con carga inteligente (VW, BMW, Hyundai/Kia 2014+, etc.) el voltaje baja a propósito, así que la regla verifica que nunca llegue a voltaje de carga.
- **Termostato, sobrecalentamiento (distingue electroventilador de fuga), ralentí inestable o anormal, turbo, sondas O2, avance de encendido, batería, temperatura de aceite.**
- **Códigos borrados recientemente**: detecta cuando alguien borró los códigos antes de vender el auto.

Si aparece un código de falla que confirma un hallazgo de sensores, ambos se **fusionan**: el análisis de sensores explica la causa y el código la confirma.

### Qué ajusta el VIN

El VIN entrega la marca y el año sin internet. Con eso, más la cilindrada y el combustible que confirma el usuario, se ajustan:

- el rango de temperatura (los termostatos electrónicos de VW, BMW y Mercedes operan hasta ~112 °C)
- la carga inteligente del alternador
- la tolerancia de mezcla en autos antiguos
- el ralentí según cilindrada
- el flujo de aire esperado
- las reglas de diésel e híbridos
- el nivel de precios de repuestos

El VIN **no** trae la ficha técnica exacta del motor: eso exige bases de datos pagadas de cada fabricante. Por eso los rangos son de ingeniería por familia de motor, no valores de fábrica exactos.

### Precios

Los valores de `RepairCatalog.kt` son **referenciales de partida**, pensados para un taller independiente en Santiago. Deben calibrarse con cotizaciones reales. Cuando los talleres respondan cotizaciones en el marketplace, esos datos reemplazarán la tabla y el estimador quedará cada vez más preciso: ese es el activo del negocio.

---

## Hoja de ruta sugerida

1. **Piloto (ahora):** 20–50 autos con KW905, backend activado y 10–15 talleres respondiendo cotizaciones.
2. **Marketplace:** cuentas, envío del diagnóstico a talleres y cotizaciones (las tablas `quotes` y `repair_outcomes` ya existen).
3. **App para talleres:** recibir el prediagnóstico y responder cotización, reseñas y distancia.
4. **Modelo propio:** con miles de diagnósticos confirmados por talleres, entrenar un modelo que corra **en el teléfono** (TensorFlow Lite) y siga sin costo por uso.
5. **Hardware 4G** para flotas: monitoreo sin celular.
6. **PIDs de fabricante** (transmisión, ABS) con adaptadores más avanzados.

## Limitaciones conocidas del MVP

- Las pantallas y la parte Bluetooth no se compilaron en el entorno de desarrollo porque no estaba el SDK de Android. Sí se compilaron y probaron el núcleo (protocolo, VIN, diagnóstico, proyección, kilometraje y cliente cloud: 18 tests) y el backend (7 tests, con TypeScript estricto). En Android Studio, cualquier ajuste menor que pida Gradle se resuelve en la sincronización.
- Las estimaciones de Gemini son una **mejor aproximación**, no un precio real: el sistema las acota contra la referencia local y las reemplaza por cotizaciones reales apenas existan.
- Solo lee parámetros OBD-II genéricos (motor y emisiones).
- Las reglas necesitan unos minutos de manejo mixto para llegar a confianza "Alta".
- Es un prediagnóstico: siempre debe confirmarse en el taller.
