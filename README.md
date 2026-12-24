# Faro · v0.11

**Tu auto, sin secretos.** Faro es una app Android que se conecta a un escáner OBD2 Bluetooth (KW905, OBDLink MX+ u otro ELM327). Entrega un diagnóstico predictivo, costos en pesos chilenos y conecta al dueño con talleres.

## Qué hace
- **Te lo cuenta en simple:** semáforo (todo bien / revisar pronto / ve al taller hoy), dibujo del auto con la parte afectada iluminada y un relato como el de un mecánico de confianza (qué notamos, qué significa, qué pasa si no haces nada y qué te recomendamos). El detalle técnico queda plegado para quien lo quiera.
- **Historia del auto:** cómo viene su nota y qué cambió entre chequeos (batería, mezcla, temperatura, avisos que se repiten).
- **Kilometraje:** lo busca en el computador del motor (OBD estándar y UDS) y, en Ford y Mazda, en el tablero.
- **Lectura en vivo** de los sensores del motor. Con OBDLink (chip STN) lee varios sensores por consulta (lectura rápida).
- **Códigos de falla** del motor (actuales, pendientes y permanentes) y **escaneo de los demás módulos**: ABS, airbag, carrocería y transmisión (códigos B/C/U/P, solo lectura).
- **Diagnóstico sin códigos:** reglas, patrones cruzados entre sensores, tendencias en el tiempo y puntaje de salud 0–100 por sistema.
- **Mecánico experto con IA** (Gemini, desde Supabase) y versión **"En palabras simples"**.
- **Pruebas:** autodiagnósticos del auto (modo 06), pruebas guiadas y prueba de fugas EVAP.
- **Ficha del auto** desde el VIN o la foto del padrón, y garaje con varios autos.
- **Modo compra:** kilometraje real y la inversión estimada para los próximos 6 meses.
- **Cotizaciones con talleres:** la app pide la cotización y el portal web del taller la responde.
- **Centro de control:** resumen del negocio, autos con su historial (búsqueda por VIN sin guardarlo), solicitudes y aprobación de talleres, con doble candado (Cloudflare Access + Supabase).

**Costo operativo: $0 en piloto.** Usa los planes gratuitos de Supabase y Gemini, y compila gratis con GitHub Actions.

## Estructura del repositorio
| Carpeta | Contenido |
|---|---|
| `app/` | App Android (Kotlin + Jetpack Compose) y sus pruebas |
| `backend/` | Supabase: migraciones SQL, Edge Functions, pruebas y `dist/` listo para pegar en el panel |
| `web/` | Sitios web: `taller/` (portal de talleres, taller.rofu.cl), `admin/` (centro de control, admin.rofu.cl) y `shared/` (diseño y conexión). Se publican en Cloudflare Pages con `sh web/build.sh taller` o `admin` |
| `brand/` | Logo e íconos de Faro |
| `guias/` | Paso a paso de instalación. El vigente es `guias/PASO-A-PASO-v0.11.md`; las versiones anteriores están en `guias/anteriores/` |
| `.github/workflows/` | `build.yml` compila el APK y corre las pruebas; `keepalive.yml` evita que Supabase se pause |

## Instalar la app
1. Pestaña **Actions** → último **Build Faro** con ✅ → en **Artifacts**, descarga **faro-debug-apk**.
2. Descomprime el archivo en el teléfono y abre el `.apk` (Android pedirá permitir "orígenes desconocidos").

## Probar sin auto
**Conectar → Modo demo**: el simulador imita un auto con varias fallas típicas y un OBDLink con módulos ABS, airbag y transmisión.

## Pruebas automáticas
- App: `./gradlew test`
- Backend: `node --test backend/test/functions.test.ts` (Node 22 o superior)

## Reglas de privacidad
- La llave de Gemini y la llave secreta de Supabase viven solo en Supabase, nunca en la app ni en el repositorio.
- Del VIN solo sale del teléfono el patrón de 11 caracteres.
- La ubicación se redondea a ~1 km y compartir datos es opcional.
- El taller no ve el contacto del cliente hasta que este acepta su oferta.
- Borrar códigos siempre pide confirmación. Faro no activa actuadores de fabricante.
