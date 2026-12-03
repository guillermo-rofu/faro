# Catálogo de vehículos homologados en Chile · Faro

Fuente: *Nómina de Vehículos Livianos y Medianos Homologados* (actualizada al 25-nov-2026), limpiada y enriquecida por Faro.

| | |
|---|---|
| Versiones | **13.746** (1997–2026) |
| Marcas | **145** (nombres unificados: "M. Benz" → Mercedes-Benz, "Ram"/"RAM", etc.) |
| Familias de modelo | **2.062** (Montero, Accent, Range Rover Evoque…) |
| Con cilindrada / potencia / rendimiento | 97 % / 94 % / 72 % |

## Qué se agregó a la base oficial
- **`carroceria_faro`**: la carrocería para elegir la ilustración de la app. La homologación llama "Station Wagon" a casi todos los SUV, así que se reclasificó: SUV 4.657 · Sedán 2.228 · Hatchback 2.165 · Pickup 1.890 · Furgón 1.124 · Deportivo 1.018 · 4x4 468 · Station wagon 193.
- **`modelo_familia`** y **`modelo_base`**: el nombre del modelo sin cilindrada, carrocería ni prefijos ("New", "All New").
- **`combustible`** estandarizado (GASOLINE, DIESEL, HYBRID, PHEV, ELECTRIC…), **`transmision`**, **`traccion`** (4x4/4x2), **`turbo`**, **`puertas`** y **`potencia_hp`**, extraídos del texto oficial.
- Fechas en formato estándar (incluye 2 fechas escritas a mano en el original).

## Cómo subirlo a Supabase (5 minutos)
1. **SQL Editor** → *New query* → pega `0004_catalogo.sql` → **Run**.
2. **Table Editor** → tabla **`catalogo_vehiculos`** → botón **Insert** → **Import data from CSV** → elige `catalogo_vehiculos.csv` (3,7 MB) → **Import**.
3. Comprueba en el SQL Editor:
   ```sql
   select count(*) from catalogo_vehiculos;                                   -- 13746
   select * from buscar_modelos('MITSUBISHI', 'MONTERO 3.2 DID 4X4', 2015, 3);   -- tu Montero 3,2 4x4
   ```

## Qué crea el SQL
- **`catalogo_vehiculos`**: el catálogo, con búsqueda difusa (pg_trgm). Lectura pública: es información oficial.
- **`buscar_modelos(marca, texto, año)`**: encuentra la versión a partir del texto del padrón. Pesa el parecido del nombre, la cilindrada escrita y la cercanía del año.
- **`vin_patrones_votos`** + vista **`vin_patrones`**: los VIN que Faro va aprendiendo. Cada padrón confirmado es un voto que asocia los 11 primeros caracteres del VIN a una versión. Un patrón queda **confirmado** con al menos 2 padrones y 75 % de acuerdo, así que un error aislado no contamina la base. Solo el backend puede votar.

## Actualizarlo cuando salga una nómina nueva
```bash
python3 backend/tools/homologacion/parse.py Nomina-nueva.xls
python3 backend/tools/homologacion/transform.py
```
Genera un `catalogo_vehiculos.csv` nuevo. Los `id` pueden cambiar entre versiones, así que reimporta la tabla completa.
