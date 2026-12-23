# Faro v0.10 · OBDLink MX+ — paso a paso

## 1. Vincular el MX+ con el teléfono (una vez)
1. Enchufa el MX+ al puerto OBD2 (bajo el volante) y pon el contacto en ON.
2. Presiona el botón **Connect** del MX+.
3. En el teléfono: **Ajustes → Bluetooth → Vincular nuevo dispositivo** → elige **OBDLink MX+**.

## 2. Actualizar Supabase (2 min)
- **Si ya tienes la v0.9 instalada:** en Edge Functions, abre **expert-diagnosis** → **Code** → pega el nuevo `index.ts` → **Deploy**.
  Desde ahora, el mecánico experto también considera los códigos de ABS, airbag y carrocería.
- **Si aún no instalas la v0.9:** sigue el paso a paso completo de la v0.9 (`PASO-A-PASO-v0.9.md`) usando este Supabase zip.

## 3. GitHub (5 min)
1. **Add file → Upload files:** la carpeta **`app`** → **Commit changes**.
2. Sube también las carpetas **`docs`** (portal) y **`backend`** → **Commit changes**.
3. Espera el check verde en **Actions** → descarga el APK desde **Artifacts** → instálalo.

## 4. Probar con el Montero
1. **Conectar:** en Faro toca **Conectar** y elige **OBDLink MX+**.
   En **En vivo** debe aparecer "OBDLink MX+ · lectura rápida · N lecturas/s".
2. **Módulos:** en **En vivo → Módulos**, con el motor apagado y el contacto en ON, toca **Escanear módulos**.
   Tarda alrededor de 1 minuto.
   - Lista cada computadora que responde y sus códigos: B (carrocería), C (chasis/ABS), U (red) y P.
   - Puedes borrar los códigos de un módulo; la app pide confirmación.
3. **Prueba EVAP:** en **En vivo → Pruebas → Prueba de fugas EVAP**, toca **Ver si mi auto la permite**.
4. **Pruebas guiadas:** con el MX+ salen más precisas, porque se mide más rápido. La de **arranque** y la del **riel diésel** son las que más mejoran.
5. **Mecánico experto:** en **Diagnóstico**, toca **Pedir opinión experta** después de escanear los módulos.

Mándame una captura de la pantalla **Módulos** con tu Montero: así veo qué módulos responden y ajusto los nombres.
