# Despliegue preproductivo de StyleMap (paso a paso)

Guía para publicar StyleMap en **https://stylemap.inserticsas.com** y probarlo con negocios, profesionales y clientes
reales desde sus teléfonos Android. Está escrita para alguien que no es experto en servidores: sigue los pasos en orden
y marca cada uno al terminarlo.

**Qué vamos a montar**

| Pieza | Servicio | Costo |
|---|---|---|
| Servidor (web, API, base de datos y HTTPS) | Oracle Cloud, VM Ampere A1 (ARM64) en Bogotá, Ubuntu 24.04 | Capa gratuita (Always Free) |
| Dominio | Subdominio `stylemap` de `inserticsas.com` (registro A) | Ya lo tienes |
| Certificado HTTPS | Caddy + Let's Encrypt, automático | Gratis |
| Correo (avisos, activación de cuentas) | Brevo, SMTP `smtp-relay.brevo.com:587` | Plan gratis (300 correos/día) |
| Pagos de planes por PSE | Wompi **sandbox** (no mueve dinero real) | Gratis |
| Notificaciones push | Expo Push Service + Firebase (FCM) | Gratis |
| App Android | APK de distribución interna (EAS Build) y Expo Go | Plan gratis de Expo |

> En el servidor: `setup-vm.sh` lo prepara, `deploy.sh` publica y actualiza, `backup.sh` respalda la base de datos.
> Todo está en `StyleMapBackend/deploy/`.

Tiempo estimado: 2 a 3 horas la primera vez (sobre todo esperando la verificación de Brevo y Wompi).

---

## Por dónde empezar

El despliegue se reparte entre **lo que haces tú** (cuentas, DNS y llaves) y **lo que hace Claude** desde
`C:\StyleMap` con Remote Control (todo lo del servidor). El mínimo para que Claude arranque es: **VM creada, IP
pública, llave SSH cargada y registro DNS creado**. Brevo, Wompi, Expo y Firebase pueden ir en paralelo y se agregan
después volviendo a ejecutar `deploy.sh`.

**Orden recomendado**

| Paso | Quién | Sección | Resultado |
|---|---|---|---|
| 1 | Tú | (a) a.1 a a.5 | VM *Running* e `IP_PUBLICA` |
| 2 | Tú | (b) | `stylemap.inserticsas.com` apunta a la IP |
| 3 | Tú | "Lo que Claude necesita" (abajo) | Llave en el agente SSH y archivo de secretos |
| 4 | Claude | (e) e.1 a e.4 | Servidor preparado y web publicada con HTTPS |
| 5 | Tú | (c) y (d), en paralelo | Llaves de Brevo y de Wompi en el archivo de secretos |
| 6 | Claude | (e) e.3 y e.4 otra vez | Correo y PSE sandbox activos |
| 7 | Tú y Claude | (e) e.5 y e.6 | Tú te registras en la web; Claude te da el rol de plataforma y carga precios de prueba |
| 8 | Tú | (f) f.1 y f.2 | Cuenta Expo con `eas login` hecho en `C:\StyleMap` y Firebase creado |
| 9 | Claude | (f) f.3 y f.4 | Enlace de la APK y actualización para Expo Go |
| 10 | Claude | (g) y (h) | Respaldo probado y lista de verificación completa |

### Lo que Claude necesita para continuar

**a) La IP pública**, escrita en el hilo del proyecto (no es secreta).

**b) La llave SSH** en `C:\Users\<tu usuario>\.ssh\stylemap_oci` (a.3). Si le pusiste frase de seguridad, cárgala en el
agente de Windows para que Claude pueda conectarse sin pedirla. En PowerShell **como administrador**:

```powershell
Get-Service ssh-agent | Set-Service -StartupType Automatic
```

```powershell
Start-Service ssh-agent
```

Luego, en PowerShell normal:

```powershell
ssh-add $HOME\.ssh\stylemap_oci
```

Prueba (debe responder `ok` sin pedir nada):

```powershell
ssh -i $HOME\.ssh\stylemap_oci ubuntu@IP_PUBLICA "echo ok"
```

**c) El archivo de secretos** `C:\StyleMap\secretos\pre.env`, **fuera** de las carpetas de los repositorios (nunca en
Git ni en el chat). Ya existe con la plantilla; llena las líneas que tengas y deja vacías las demás:

```
MAIL_USERNAME=
MAIL_PASSWORD=
WOMPI_PUBLIC_KEY=
WOMPI_PRIVATE_KEY=
WOMPI_INTEGRITY_SECRET=
WOMPI_EVENTS_SECRET=
PRIVACY_CONTROLLER_NAME=
PRIVACY_CONTROLLER_ID=
PRIVACY_CONTACT_EMAIL=
```

Los nombres son los mismos de `deploy/.env.prod.example`. Claude copia este archivo al servidor por `scp`, genera
`DB_PASSWORD` y `JWT_SECRET` allá y arma el `.env`. Mientras las llaves de Wompi estén vacías, se publica con
`PAYMENTS_PROVIDER=simulated` **solo para pruebas cerradas**: con el banco simulado cualquiera puede "aprobar" su propio
pago, no lo dejes así con usuarios reales. Sin las credenciales de Brevo no salen correos (ni el de activación de
cuentas).

**d) El correo** con el que te registrarás como administrador de plataforma (e.5).

**e) La señal.** Cuando a), b) y el DNS estén listos, escribe en el hilo: **"Listo, IP \<la IP\>"**. Claude toma desde
ahí.

Las secciones (a) a (h) de abajo siguen siendo el detalle de cada paso.

---

## (a) Oracle Cloud: cuenta y servidor

### a.1 Crear la cuenta
1. Entra a <https://signup.cloud.oracle.com> y crea la cuenta con el correo de la empresa.
2. **Región principal (Home Region): `Colombia Central (Bogotá)`.** Ojo: no se puede cambiar después, y la capa gratuita
   de servidores ARM solo funciona en la región principal.
3. Oracle pide una tarjeta para verificar identidad. No cobra mientras uses solo recursos *Always Free*.

### a.2 Alerta de presupuesto (para no llevarte sorpresas)
1. Menú ☰ → **Billing & Cost Management** → **Budgets** → **Create Budget**.
2. Nombre `stylemap`, alcance: el compartimento raíz (*root*), monto mensual **1 USD**.
3. Regla de alerta: *Actual spend* al **1 %**, con tu correo. Si algún día Oracle intenta cobrar algo, te llega un aviso.

### a.3 Crear tu llave SSH (en tu computador con Windows)
En PowerShell:

```powershell
ssh-keygen -t ed25519 -f $HOME\.ssh\stylemap_oci -C "stylemap-oci"
```

Te pedirá una frase de seguridad (recomendado). Se crean dos archivos: `stylemap_oci` (privada, **nunca la compartas**)
y `stylemap_oci.pub` (pública, la que se sube a Oracle).

### a.4 Crear la VM
1. Menú ☰ → **Compute** → **Instances** → **Create instance**.
2. Nombre: `stylemap-pre`.
3. **Image and shape** → *Edit*:
   - Imagen: **Canonical Ubuntu 24.04** (la variante normal, no la *Minimal*).
   - Shape: **Ampere** → **VM.Standard.A1.Flex** con **2 OCPU** y **12 GB** de memoria (dentro de lo gratuito).
4. **Networking**: deja que cree una VCN nueva con subred **pública** y marca *Assign a public IPv4 address*.
5. **Add SSH keys**: *Upload public key files* → elige `stylemap_oci.pub`.
6. **Boot volume**: 50 GB está bien (la capa gratuita incluye hasta 200 GB).
7. *Create*. Si sale **"Out of capacity"**, es normal en ARM gratuito: intenta de nuevo más tarde o cambia el
   *Availability domain*.
8. Cuando esté en verde (*Running*), copia la **Public IP address**. La llamaremos `IP_PUBLICA`.

### a.4b Si sale "Out of capacity"
Bogotá tiene un solo dominio de disponibilidad y la capacidad ARM gratuita se agota con frecuencia. La salida es
pasar la cuenta a pago por uso y dejar que un script reintente la creación hasta que aparezca un hueco.

1. **Pasar a Pay As You Go**: menú ☰ → **Billing & Cost Management** → **Upgrade and Manage Payment** → *Upgrade to
   Pay As You Go*. Registra la tarjeta. Los recursos **Always Free** siguen siendo gratis (1 OCPU y 6 GB están
   dentro de lo gratuito). Las cuentas de pago tienen prioridad en la capacidad. **Mantén la alerta de presupuesto de
   US$1** (a.2) para enterarte si algo empieza a cobrar.
2. **Instalar el OCI CLI** (PowerShell):

   ```powershell
   winget install --id Oracle.OCI-CLI
   ```

   Cierra y abre PowerShell. `oci --version` debe responder.
3. **Crear la llave de API**: arriba a la derecha, tu perfil → **My profile** → **API keys** → **Add API key** →
   *Generate API key pair* → **Download private key** y guárdala como `C:\Users\<tu usuario>\.oci\oci_api_key.pem`
   (crea la carpeta `.oci`). Clic en **Add**: aparece una **vista previa del archivo de configuración**. Cópiala en
   `C:\Users\<tu usuario>\.oci\config` (archivo sin extensión) y corrige la línea `key_file`:

   ```
   [DEFAULT]
   user=ocid1.user.oc1..(viene en la vista previa)
   fingerprint=(viene en la vista previa)
   tenancy=ocid1.tenancy.oc1..(viene en la vista previa)
   region=sa-bogota-1
   key_file=C:\Users\<tu usuario>\.oci\oci_api_key.pem
   ```

   Prueba: `oci iam region list` debe listar regiones. **No pegues** la llave ni el config en el chat.
4. **Lanzar el script** (con la llave SSH de a.3 ya creada). Lo puedes dejar corriendo en una ventana minimizada:

   ```powershell
   Start-Process powershell -WindowStyle Minimized -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File C:\StyleMap\StyleMapBackend\deploy\oci-crear-vm.ps1'
   ```

   Por defecto crea `stylemap-pre` con 1 OCPU, 6 GB y disco de 50 GB, y reintenta cada ~3 minutos hasta 48 horas.
   Opciones: `-Ocpus 2 -MemoryGb 12` (también gratis, pero más difícil de conseguir), `-IntervalSeconds`,
   `-MaxHours`. Si no hay una subred pública, crea la red `stylemap-vcn` con los puertos 22, 80 y 443 abiertos. Si ya
   existe una subred pública, la usa: revisa que tenga 80 y 443 abiertos (a.5). Nunca crea una segunda instancia.
5. **Ver el avance**:

   ```powershell
   Get-Content C:\StyleMap\secretos\oci-crear-vm.log -Tail 20 -Wait
   ```

   Cuando lo logre, la IP queda en `C:\StyleMap\secretos\ip-publica.txt`. Con esa IP sigue en (b).

### a.5 Abrir los puertos 80 y 443 en la Security List
1. En la instancia, clic en la **Subnet** → **Security Lists** → la *Default Security List*.
2. **Add Ingress Rules** (dos reglas):
   - Source CIDR `0.0.0.0/0`, protocolo TCP, *Destination port* `80`.
   - Source CIDR `0.0.0.0/0`, protocolo TCP, *Destination port* `443`.
3. El puerto 22 (SSH) ya viene abierto. El firewall *interno* de Ubuntu lo abre `setup-vm.sh` (paso e.1).

---

## (b) DNS: crear `stylemap.inserticsas.com`

En el panel donde se administra el DNS de `inserticsas.com` (el proveedor del dominio o Cloudflare, etc.):

| Tipo | Nombre / Host | Valor | TTL |
|---|---|---|---|
| A | `stylemap` | `IP_PUBLICA` | 300 (5 minutos) o el más bajo que permita |

- Si usas **Cloudflare**, deja la nube en **gris (DNS only)** al menos hasta que Caddy obtenga el certificado.
- Comprueba (puede tardar de minutos a una hora):

```powershell
Resolve-DnsName stylemap.inserticsas.com
```

Debe mostrar `IP_PUBLICA`. No sigas al paso (e.3) hasta que resuelva, porque el certificado HTTPS lo necesita.

---

## (c) Brevo: correo saliente desde `no-reply@inserticsas.com`

### c.1 Cuenta
Crea la cuenta en <https://www.brevo.com> (plan gratuito) con el correo de la empresa.

### c.2 Autenticar el dominio `inserticsas.com`
1. **Settings (Configuración) → Senders, Domains & Dedicated IPs → Domains → Add a domain** → `inserticsas.com`.
2. Brevo muestra los registros que debes crear en el DNS de `inserticsas.com`. Normalmente son:
   - **TXT** de verificación de Brevo (`brevo-code:...`).
   - **DKIM**: uno o dos registros (TXT o CNAME, p. ej. `brevo1._domainkey` y `brevo2._domainkey`). Cópialos **exactos**.
   - **DMARC** (TXT en `_dmarc`) si el dominio no tiene uno. Si ya existe un `_dmarc`, **no crees otro**: deja el actual.
   - **SPF**: `include:spf.brevo.com`.
3. **Cuidado con el SPF, para no romper el correo que ya usa la empresa:** un dominio solo puede tener **un** registro
   TXT que empiece por `v=spf1`. Si ya existe uno, **no crees otro**: agrega `include:spf.brevo.com` al existente,
   antes del `~all` o `-all`. Ejemplo:

   | Antes | Después |
   |---|---|
   | `v=spf1 include:_spf.google.com ~all` | `v=spf1 include:_spf.google.com include:spf.brevo.com ~all` |

   Si el correo de la empresa es Microsoft 365, el existente tendrá `include:spf.protection.outlook.com`; se conserva.
4. Vuelve a Brevo y pulsa **Authenticate this email domain** (o *Verify*). Puede tardar hasta 48 h; suele ser menos.
5. **Senders → Add a sender**: nombre `StyleMap`, correo `no-reply@inserticsas.com`.

### c.3 Llave SMTP
1. **Settings → SMTP & API → SMTP → Generate a new SMTP key**. Nombre `stylemap-pre`.
2. Anota el **Login** (usuario SMTP, con forma `xxxx@smtp-brevo.com`) y la **llave**. La llave solo se ve una vez.
   Irán en `MAIL_USERNAME` y `MAIL_PASSWORD` del `.env` del servidor (paso e.3), nunca en Git.

---

## (d) Wompi: pagos PSE en sandbox

StyleMap solo cobra la **suscripción del plan** (negocios y profesionales), por PSE. En sandbox no se mueve dinero.

1. Crea la cuenta de comercio en <https://comercios.wompi.co> (Bancolombia). El sandbox está disponible desde el inicio.
2. Ve a **Desarrolladores** (o *Mi cuenta → Llaves*) y asegúrate de estar en el ambiente de **pruebas (Sandbox)**.
   Copia las cuatro llaves de sandbox:

   | Llave en Wompi | Variable en `.env` | Empieza por |
   |---|---|---|
   | Llave pública | `WOMPI_PUBLIC_KEY` | `pub_test_` |
   | Llave privada | `WOMPI_PRIVATE_KEY` | `prv_test_` |
   | Secreto de integridad (*Secretos para integración técnica*) | `WOMPI_INTEGRITY_SECRET` | `test_integrity_` |
   | Secreto de eventos (*Secretos para integración técnica*) | `WOMPI_EVENTS_SECRET` | `test_events_` |

3. En **URL de eventos** del ambiente de pruebas escribe exactamente:

   ```
   https://stylemap.inserticsas.com/api/v1/payments/webhooks/wompi
   ```

   StyleMap valida el *checksum* de cada evento con el secreto de eventos y es idempotente (un evento repetido no
   cambia nada). Si el webhook no llega, al volver del banco la página de resultado consulta el estado a Wompi.
4. **Datos de prueba de PSE (sandbox):** en la lista de bancos elige **«Banco que aprueba»** (código `1`) para un pago
   aprobado o **«Banco que rechaza»** (código `2`) para uno rechazado. Cualquier documento y celular válidos sirven.
5. Para pasar a dinero real más adelante: llaves de producción (`pub_prod_`, …), `WOMPI_BASE_URL=https://production.wompi.co/v1`
   y la URL de eventos en el ambiente de producción. Requiere la revisión legal de las páginas `/privacidad` y `/terminos`.

---

## (e) Servidor: preparar, configurar y publicar

### e.1 Preparar la VM (una sola vez)
Desde tu PowerShell:

```powershell
scp -i $HOME\.ssh\stylemap_oci C:\StyleMap\StyleMapBackend\deploy\setup-vm.sh ubuntu@IP_PUBLICA:~/
```

```powershell
ssh -i $HOME\.ssh\stylemap_oci ubuntu@IP_PUBLICA
```

Ya dentro del servidor:

```bash
sudo bash setup-vm.sh
```

Instala actualizaciones automáticas de seguridad, Docker y Compose, abre 80/443 en el firewall interno de Oracle (de
forma persistente), crea 2 GB de swap, pone la hora de Bogotá, crea el usuario **`stylemap`** (sin root, en el grupo
`docker`, con tu misma llave) y deja SSH **solo con llave**. Al terminar, sal (`exit`) y entra con el nuevo usuario:

```powershell
ssh -i $HOME\.ssh\stylemap_oci stylemap@IP_PUBLICA
```

### e.2 Clonar los repositorios
Como `stylemap`:

```bash
cd /opt/stylemap
git clone https://github.com/xander0205/StyleMapBackend.git
git clone https://github.com/xander0205/StyleMapFrontend.git
```

Los dos deben quedar uno al lado del otro (`/opt/stylemap/StyleMapBackend` y `/opt/stylemap/StyleMapFrontend`).

**Si los repositorios son privados**, usa una *deploy key* de solo lectura por repositorio:

```bash
ssh-keygen -t ed25519 -f ~/.ssh/gh_backend -N "" -C "stylemap-pre backend"
ssh-keygen -t ed25519 -f ~/.ssh/gh_frontend -N "" -C "stylemap-pre frontend"
cat ~/.ssh/gh_backend.pub ~/.ssh/gh_frontend.pub
```

En GitHub: cada repositorio → *Settings → Deploy keys → Add deploy key* (sin permiso de escritura), pega la llave que
corresponde. Luego crea `~/.ssh/config`:

```
Host github-backend
  HostName github.com
  IdentityFile ~/.ssh/gh_backend
Host github-frontend
  HostName github.com
  IdentityFile ~/.ssh/gh_frontend
```

y clona con `git clone git@github-backend:xander0205/StyleMapBackend.git` y
`git clone git@github-frontend:xander0205/StyleMapFrontend.git`.

### e.3 Crear el `.env` con secretos generados
```bash
cd /opt/stylemap/StyleMapBackend/deploy
cp .env.prod.example .env
chmod 600 .env
echo "DB_PASSWORD: $(openssl rand -base64 32 | tr -d '/+=' | cut -c1-32)"
echo "JWT_SECRET:  $(openssl rand -base64 48)"
nano .env
```

Pega los dos valores generados y completa:

| Variable | Valor |
|---|---|
| `DOMAIN` | `stylemap.inserticsas.com` (ya viene) |
| `DB_PASSWORD`, `JWT_SECRET` | los generados arriba |
| `MAIL_USERNAME`, `MAIL_PASSWORD` | login y llave SMTP de Brevo (c.3) |
| `NOTIFICATIONS_EMAIL_FROM` | `StyleMap <no-reply@inserticsas.com>` (ya viene) |
| `PRIVACY_CONTROLLER_NAME`, `PRIVACY_CONTROLLER_ID` | razón social y NIT de la empresa responsable de los datos |
| `PRIVACY_CONTACT_EMAIL` | buzón que atenderá solicitudes de datos (p. ej. `privacidad@inserticsas.com`; debe existir) |
| `WOMPI_*` | las cuatro llaves de sandbox (d.2) |
| `PUSH_PROVIDER` | `expo` (ya viene) |
| `BACKUP_REMOTE` | opcional, ver (g) |

Guarda con `Ctrl+O`, `Enter`, `Ctrl+X`. **Nunca** subas este archivo a Git (ya está en `.gitignore`).

> ¿Aún no tienes las llaves de Wompi? Puedes arrancar con `PAYMENTS_PROVIDER=simulated` para una prueba cerrada, pero
> con el banco simulado cualquiera puede "aprobar" su propio pago: no lo dejes así con usuarios reales.

### e.4 Publicar
```bash
cd /opt/stylemap/StyleMapBackend/deploy
./deploy.sh
```

La primera vez tarda (compila el backend y la web en el servidor, 10 a 20 minutos). Al final muestra:

```
OK  backend /actuator/health (red interna)
OK  https://stylemap.inserticsas.com responde (web y API)
Programado: 30 2 * * * .../backup.sh ...
```

Para **actualizar** después de nuevos commits: entra al servidor y vuelve a ejecutar `./deploy.sh`.

### e.5 Crear el usuario de plataforma inicial
Hoy no hay pantalla para nombrar administradores de plataforma: el rol `PLATFORM_ADMIN` se asigna en la base de datos
(así lo hacen también las pruebas automáticas).

1. Regístrate normalmente en <https://stylemap.inserticsas.com/registro> con el correo que será administrador
   (marca la autorización de datos).
2. En el servidor, asigna el rol (cambia el correo):

```bash
cd /opt/stylemap/StyleMapBackend/deploy
docker compose -f compose.prod.yaml exec -T postgres psql -U stylemap -d stylemap -c "
insert into user_role_assignment (id, user_id, role_code, scope_type)
select gen_random_uuid(), id, 'PLATFORM_ADMIN', 'PLATFORM' from user_account where email = lower('admin@inserticsas.com')
and not exists (select 1 from user_role_assignment r where r.user_id = user_account.id and r.role_code = 'PLATFORM_ADMIN');"
```

Debe responder `INSERT 0 1`. Cierra sesión y vuelve a entrar: aparece el menú **Plataforma**.

### e.6 Cargar precios de prueba de los planes
Los planes pagos arrancan **sin precio** (nadie puede pagarlos hasta que la plataforma los defina). Como administrador:
**Plataforma → Planes** y pon, por ejemplo, los mismos valores de prueba del ambiente local:

| Plan | Precio mensual de prueba (COP) |
|---|---|
| Negocio Basic (`BASIC`) | 49.900 |
| Negocio Pro (`PRO`) | 90.000 |
| Negocio Enterprise (`BUSINESS`) | 179.900 |
| Profesional Basic (`PRO_BASIC`) | 19.900 |
| Profesional Plus (`PRO_PLUS`) | 34.900 |

Los planes gratis (`FREE`, `PRO_FREE`) no se tocan.

---

## (f) App Android: APK interna y Expo Go

Todo se hace desde tu computador, en `C:\StyleMap\StyleMapFrontend\mobile`. El backend ya debe estar publicado.

### f.1 Cuenta y proyecto de Expo
1. Crea la cuenta en <https://expo.dev/signup>.
2. En PowerShell:

```powershell
cd C:\StyleMap\StyleMapFrontend\mobile
npx eas-cli@latest login
npx eas-cli@latest init
```

`eas init` crea el proyecto en Expo y te muestra su **ID** (`projectId`). Si no puede escribirlo solo, agrégalo a
`app.json` dentro de `"expo"`: `"extra": { "eas": { "projectId": "EL-ID" } }`, y haz commit. Con ese ID la app activa
EAS Update (`https://u.expo.dev/EL-ID`) y las notificaciones push.

### f.2 Firebase (para que la APK reciba push)
Android entrega los push a través de Firebase Cloud Messaging:

1. <https://console.firebase.google.com> → *Crear proyecto* `stylemap` (sin Analytics).
2. *Agregar app → Android*, paquete **`co.stylemap.app`** → descarga **`google-services.json`** y guárdalo en
   `C:\StyleMap\StyleMapFrontend\mobile\google-services.json`. Este archivo se puede subir a Git (no es secreto) y
   EAS solo sube archivos versionados, así que haz commit de él.
3. Firebase → ⚙ *Configuración del proyecto → Cuentas de servicio → Generar nueva clave privada*. Se descarga un JSON:
   **este sí es secreto**, no lo subas a Git.
4. Súbelo a Expo:

```powershell
npx eas-cli@latest credentials
```

   Elige: *Android → production → Google Service Account → Manage your Google Service Account Key for Push
   Notifications (FCM V1) → Set up … → Upload a new service account key* y selecciona el JSON del paso 3.

### f.3 Construir la APK (perfil `preview`)
`eas.json` ya trae el perfil `preview`: APK, distribución interna, canal `preview` y la API apuntando a
`https://stylemap.inserticsas.com`.

```powershell
npm run build:apk
```

(equivale a `npx eas-cli@latest build --profile preview --platform android`). La primera vez pregunta si genera la
llave de firma de Android: responde **sí** (Expo la guarda). La compilación corre en la nube de Expo (10 a 20 min).

Al terminar entrega un **enlace y un código QR**. Compártelo con negocios, profesionales y clientes de prueba: lo abren
en el teléfono, descargan la APK y la instalan (Android pedirá permitir *instalar apps de origen desconocido* para el
navegador). En la app: crear cuenta o ingresar → aceptar notificaciones.

### f.4 Actualizaciones sin reinstalar (EAS Update) y Expo Go
Para cambios solo de código JavaScript (pantallas, textos) no hace falta otra APK:

```powershell
$env:EXPO_PUBLIC_API_URL = 'https://stylemap.inserticsas.com'
$env:EXPO_PUBLIC_WEB_URL = 'https://stylemap.inserticsas.com'
npx eas-cli@latest update --channel preview --environment preview --message "Descripción del cambio"
```

- La APK descarga la actualización al abrirse; se aplica al cerrarla y abrirla de nuevo (a veces dos veces).
- **Expo Go** (para pruebas rápidas sin instalar la APK): instala *Expo Go* desde Play Store, inicia sesión con la
  cuenta de Expo, abre el proyecto **stylemap** y la actualización del canal `preview` (o escanea el QR de la
  actualización en expo.dev). Limitación de Expo Go en Android: **no recibe notificaciones push remotas**; la app
  lo detecta y sigue funcionando con los avisos dentro de la app. Los push se prueban con la APK.
- Si cambias librerías nativas (nuevos paquetes de Expo), sí hace falta construir otra APK (f.3).

---

## (g) Respaldos y restauración

- `deploy.sh` programa `backup.sh` cada noche a las **02:30** (hora de Bogotá). Guarda `deploy/backups/stylemap-*.dump`
  y borra los de más de **14 días** (`BACKUP_RETENTION_DAYS`). Registro: `deploy/backups/backup.log`.
- Respaldo manual: `./backup.sh`.
- **Copia fuera del servidor (recomendado):** `rclone` ya viene instalado. Configura un destino una vez
  (`rclone config`; por ejemplo Oracle Object Storage con *S3 compatible*, o Google Drive) y pon su nombre en `.env`:
  `BACKUP_REMOTE=midestino:stylemap-backups`. Desde ese momento cada respaldo se copia allí con la misma retención.
- Descargar un respaldo a tu equipo:

```powershell
scp -i $HOME\.ssh\stylemap_oci stylemap@IP_PUBLICA:/opt/stylemap/StyleMapBackend/deploy/backups/stylemap-AAAAMMDD-HHMMSS.dump .
```

**Restaurar** (borra los datos actuales y los reemplaza por los del respaldo):

```bash
cd /opt/stylemap/StyleMapBackend/deploy
./backup.sh                                   # primero, un respaldo de lo que hay ahora
docker compose -f compose.prod.yaml stop backend
docker compose -f compose.prod.yaml exec -T postgres pg_restore -U stylemap -d stylemap --clean --if-exists < backups/stylemap-AAAAMMDD-HHMMSS.dump
docker compose -f compose.prod.yaml start backend
```

Prueba una restauración al menos una vez antes de abrir el servicio a más personas.

---

## (h) Verificación final y qué hacer si algo falla

### Lista de verificación
- [ ] <https://stylemap.inserticsas.com> abre con candado (HTTPS válido).
- [ ] `/privacidad` y `/terminos` se ven con el aviso «Borrador pendiente de revisión legal» y tu correo de contacto.
- [ ] Registro: la casilla de autorización está **sin marcar** y no deja crear la cuenta sin marcarla.
- [ ] Llega el correo al activar una cuenta corporativa o al intentar registrarse con un correo ya existente
      (revisa también *spam*; en Brevo → *Transactional → Logs* ves cada envío).
- [ ] Como administrador: menú Plataforma y precios de prueba cargados.
- [ ] Pago de un plan con PSE → «Banco que aprueba» → vuelve a `/pagos/resultado/...` → «Pago aprobado» y el plan activo.
      Con «Banco que rechaza» → «Rechazado» y el plan no cambia.
- [ ] En Wompi (*Transacciones*) se ve la transacción con su estado, y en *Eventos* la entrega a la URL con respuesta 200.
- [ ] APK instalada: ingresar, aceptar notificaciones, tomar un turno; al llamarlo desde el negocio llega el push y al
      tocarlo abre la pantalla del turno.
- [ ] `ls deploy/backups` muestra el respaldo de la noche.

### Si algo falla

| Síntoma | Qué revisar |
|---|---|
| `deploy.sh` dice que HTTPS no responde | `Resolve-DnsName` devuelve la IP; reglas 80/443 de la Security List (a.5); `docker compose -f compose.prod.yaml logs caddy` (errores de Let's Encrypt). Si usas Cloudflare, nube gris. |
| El backend no arranca | `docker compose -f compose.prod.yaml logs --tail=200 backend`. Mensajes comunes: falta una variable (`Define ...`), `PAYMENTS_PROVIDER=wompi requiere WOMPI_...` (faltan llaves), clave de base de datos cambiada después del primer arranque. |
| No llegan correos | Dominio autenticado en Brevo; `MAIL_USERNAME`/`MAIL_PASSWORD` correctos; un solo registro SPF; logs del backend con `Correo ... no enviado`. |
| La lista de bancos sale vacía o con error | Llave pública de Wompi; `WOMPI_BASE_URL` de sandbox con llaves `_test_`; logs del backend con `Wompi:`. |
| El pago queda «En proceso» | Revisa en Wompi que la URL de eventos sea exactamente la de (d.3) y que el secreto de eventos sea el de sandbox. Igual, al abrir de nuevo el resultado se consulta a Wompi. |
| La APK no recibe push | Firebase (`google-services.json` versionado + llave FCM V1 subida, f.2); `projectId` en `app.json`; permiso de notificaciones aceptado en el teléfono; `PUSH_PROVIDER=expo` en el servidor. En Expo Go no hay push (es lo esperado). |
| El servidor se queda sin disco | `docker system df`; `docker image prune -a`; revisa `deploy/backups`. |
| Volver a la versión anterior | `git -C /opt/stylemap/StyleMapBackend log --oneline -5`, luego `git checkout <hash>` en el repo que corresponda y `docker compose -f compose.prod.yaml up -d --build --wait` (no uses `deploy.sh`, que vuelve a hacer `pull`). Para volver a lo último: `git checkout main` y `./deploy.sh`. |

Comandos útiles en el servidor (en `deploy/`):

```bash
docker compose -f compose.prod.yaml ps                    # estado de los contenedores
docker compose -f compose.prod.yaml logs -f --tail=100    # registros en vivo (Ctrl+C para salir)
docker compose -f compose.prod.yaml restart backend       # reiniciar solo la API
```
