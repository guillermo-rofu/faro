# Faro v0.10 · OBDLink MX+ (≈15 min)

Esta versión ya está subida a GitHub: junta el portal de talleres, el diagnóstico cruzado con las palabras simples, y lo nuevo para el MX+.

---

## A. Supabase (5 min)
Hazlo en este orden. Todo se puede repetir sin riesgo.

1. **Base de datos de talleres** (sáltalo si ya la creaste con el portal):
   1. En GitHub, abre `backend/supabase/migrations/0006_talleres.sql` → botón **Copy raw file**.
   2. En Supabase: **SQL Editor** → **New query** → pega el contenido → **Run**.
2. **Mecánico experto:**
   1. Copia `backend/dist/expert-diagnosis/index.ts` de la misma forma (**Copy raw file**).
   2. En Supabase: **Edge Functions** → **expert-diagnosis** → **Code** → borra todo, pega → **Deploy**.
3. **Solicitudes de cotización** (sáltalo si ya existe en tu lista de Edge Functions):
   1. **Edge Functions** → **Deploy a new function** → **Via Editor**, con el nombre `solicitudes`.
   2. Pega `backend/dist/solicitudes/index.ts` → **Deploy**.
   3. En los ajustes de la función, apaga **Verify JWT**.

## B. Instalar la app (5–8 min)
1. GitHub → pestaña **Actions**: espera el ✅ verde del último "Build Faro".
2. Entra al proceso y, abajo en **Artifacts**, descarga el APK.
3. En el teléfono, descomprime y abre el `.apk`. Se instala encima de la versión anterior y mantiene tus autos.
4. En **Ajustes** debe decir **0.10.0**.

## C. Vincular el MX+ (una vez)
1. Enchufa el MX+ al puerto OBD2 y pon el contacto en ON.
2. Presiona el botón **Connect** del MX+.
3. En el teléfono: **Ajustes → Bluetooth → Vincular nuevo dispositivo** → **OBDLink MX+**.

## D. Probar con el Montero
1. En Faro: **Conectar** → **OBDLink MX+**. Debe aparecer "OBDLink MX+ · lectura rápida · N lecturas/s".
2. **En vivo → Módulos → Escanear módulos**, con el motor apagado y el contacto en ON (tarda alrededor de 1 minuto).
3. **En vivo → Pruebas → Prueba de fugas EVAP** → **Ver si mi auto la permite**.
4. Enciende el motor, déjalo unos minutos en **Sensores**, y revisa **Diagnóstico**: puntaje por sistema, patrones cruzados y "En palabras simples".
5. Toca **Pedir opinión experta**.

Mándame una captura de **Módulos** para ajustar los nombres de los módulos del Montero.
