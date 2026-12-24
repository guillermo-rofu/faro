# Faro · Fase 1 web: portal de talleres y centro de control en rofu.cl (≈25 min)

Al terminar tendrás:
- **taller.rofu.cl**: el portal donde los mecánicos se registran, ven solicitudes cercanas y cotizan.
- **admin.rofu.cl**: tu centro de control (resumen, autos, solicitudes y aprobación de talleres), con doble candado.

El código ya está en GitHub, en la carpeta `web/`. Cada cambio que subamos se publica solo.

---

## A. Supabase: permisos de administrador (5 min)

1. En GitHub abre `backend/supabase/migrations/0007_admin.sql` → **Copy raw file**.
2. En Supabase: **SQL Editor** → **New query** → pega → **Run**. Se puede repetir sin riesgo.
3. Crea tu usuario de administrador:
   1. **Authentication** → **Users** → **Add user** → **Create new user**.
   2. Escribe tu correo y una contraseña larga, y marca **Auto Confirm User**.
4. Dale permiso de administrador. En **SQL Editor**, cambia el correo por el tuyo, en minúsculas, y ejecuta:
   ```sql
   insert into admins (email) values ('guillermo@rofu.cl') on conflict do nothing;
   ```
5. **Authentication** → **URL Configuration**: en **Redirect URLs** agrega `https://taller.rofu.cl` y `https://admin.rofu.cl`. Así funcionan los correos de "Olvidé mi contraseña".

## B. Cloudflare Pages: dos proyectos desde el mismo repositorio (10 min)

Repite estos pasos dos veces: una para **taller** y otra para **admin**.

1. En el panel de Cloudflare: **Workers & Pages** → **Create** → pestaña **Pages** → **Connect to Git**.
2. Autoriza GitHub (si lo pide) y elige el repositorio **faro** → **Begin setup**.
3. Configura:

   | Campo | Taller | Admin |
   |---|---|---|
   | Project name | `faro-taller` | `faro-admin` |
   | Production branch | `main` | `main` |
   | Framework preset | None | None |
   | Build command | `sh web/build.sh taller` | `sh web/build.sh admin` |
   | Build output directory | `web/out/taller` | `web/out/admin` |

4. **Save and Deploy**. En un minuto queda publicado en una dirección `…pages.dev`. Ábrela para comprobar que carga.
5. **Dirección propia:** en el proyecto ve a **Custom domains** → **Set up a custom domain** → escribe `taller.rofu.cl` (o `admin.rofu.cl`) → **Activate domain**. Si rofu.cl ya está en Cloudflare, el registro DNS se crea solo.

**Para no gastar compilaciones:** en **Settings** → **Builds & deployments** → **Build watch paths**, pon `web/*` en ambos proyectos. Así solo se vuelven a publicar cuando cambia la web, no la app.

## C. Cloudflare Access: el primer candado del centro de control (5 min)

1. En Cloudflare abre **Zero Trust**. La primera vez pide elegir un nombre de equipo y el plan **Free** (gratis hasta 50 personas).
2. **Access** → **Applications** → **Add an application** → **Self-hosted**.
3. Nombre: `Faro admin`. Dominio: `admin.rofu.cl`.
4. Política: **Allow**, con la regla **Emails** = tu correo (y los de tu equipo, si los hay).
5. Método de ingreso: **One-time PIN**.
6. Guarda.

Desde ahora, al abrir admin.rofu.cl, Cloudflare pide un código que llega a tu correo. Después de eso, el centro de control pide tu usuario de Supabase (segundo candado).

**El portal de talleres NO lleva este candado:** tiene que ser público para que los talleres se registren.

## D. Probar
1. Abre **https://admin.rofu.cl**: ingresa el código de Cloudflare y después tu correo y contraseña de Supabase.
2. Abre **https://taller.rofu.cl** desde el celular y registra un taller de prueba. En el celular puedes usar **Agregar a pantalla de inicio**: queda instalado como una app.
3. En admin, ve a **Talleres**: aparece "Por revisar". Tócalo en **Aprobar**, y el taller ya ve las solicitudes cercanas.

## Para mirar el diseño sin conectarte
Agrega `?demo` al final de la dirección, por ejemplo `https://taller.rofu.cl/?demo`. Muestra datos de ejemplo y no guarda nada.

## Si algo falla
- **"Tu cuenta no es administradora":** revisa que el correo del paso A.4 esté en minúsculas y que el usuario esté confirmado.
- **La página dice "No pudimos conectar con Faro":** revisa tu conexión a internet; si persiste, que `web/shared/config.js` tenga la URL de tu Supabase.
- **El dominio propio no carga:** espera unos minutos. Si rofu.cl no está en Cloudflare, crea en tu proveedor de DNS un registro CNAME de `taller` (y `admin`) hacia la dirección `…pages.dev` del proyecto.
