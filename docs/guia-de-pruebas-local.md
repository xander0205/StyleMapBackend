# Guía para probar StyleMap en tu equipo (Windows)

Todo corre en tu equipo con datos de prueba. Nada sale a internet: los correos caen en Mailpit, el pago PSE es un banco
simulado y las notificaciones push aún no tienen proveedor (se ven en la campana de la web y en "Avisos" de la app).

Clave de todas las cuentas demo: la de la sección "Usuarios demo" del `README.md` de `C:\StyleMap`. Solo sirve en local.

---

## 1. Levantar todo (una vez por sesión)

1. Abre **Docker Desktop** y espera a que diga *Engine running*.
2. Abre PowerShell en `C:\StyleMap` y ejecuta:
   ```powershell
   .\up.ps1
   ```
   La primera vez tarda varios minutos porque construye las imágenes. Al final debe mostrar todo en `[OK]`.
3. Ten a mano estas direcciones:

   | Qué | Dónde |
   |---|---|
   | Web | http://localhost:4280 (usa `localhost`, no `127.0.0.1`) |
   | Correos (Mailpit) | http://localhost:8025 |
   | API y documentación | http://localhost:8085/swagger-ui.html |

Otros comandos útiles:
- `.\status.ps1` revisa que todo esté arriba.
- `.\logs.ps1 backend` muestra el log del backend.
- `.\down.ps1` apaga todo sin borrar datos.

> No uses `docker compose down -v` ni `.\reset-db.ps1` salvo que quieras **borrar todos los datos** y empezar de cero.

Consejos para el navegador:
- Para cambiar de usuario usa el botón **Salir** (arriba a la derecha) y vuelve a ingresar.
- Si quieres tener dos usuarios abiertos a la vez, abre el segundo en una ventana de incógnito.
- El ingreso tiene un límite de 10 intentos cada 5 minutos. Si aparece "Demasiados intentos", espera un poco.

---

## 2. Recorrido en la web

Sigue los bloques en orden. Cada uno dice con qué cuenta entrar y qué deberías ver.

### 2.1 Cliente: explorar y reservar (`cliente@demo.stylemap.local`)
1. Entra a **Explorar**. Busca sedes y profesionales, usa los filtros y abre una sede.
2. Pulsa **Reservar cita**. Elige un servicio, un profesional (o "Cualquiera"), un día del calendario y una hora. Confirma.
3. Ve a **Mis turnos**: ahí aparece la cita y puedes cancelarla si aún estás dentro del plazo.
4. En la **campana** verás el aviso "Turno confirmado". El correo correspondiente aparece en Mailpit.

### 2.2 Perfil del profesional con varias agendas (`cliente2@demo.stylemap.local`, Tomas)
1. En Explorar → Profesionales abre **Sofia Estilista**.
2. En "Reservar cita o tomar turno" verás dos pestañas: **Independiente** y **Estetica C · Usaquen**.
3. En Independiente, elige **A domicilio** (te pide tu dirección) o **En su lugar**. Las horas cambian según lo que ella
   configuró: entre semana atiende en su lugar de 14 a 16 y a domicilio de 16 a 19.
4. En la pestaña del negocio, la reserva queda a cargo de Estetica C, con Sofia ya elegida.

### 2.3 Citas cruzadas (Tomas)
1. En **Mis turnos** verás que el 15 de diciembre a las 09:00 tiene dos citas que se cruzan (Estetica C y Laura). El 14 de
   diciembre tiene otro cruce (Laura a las 11:00 y Estetica C a las 11:15).
2. Intenta reservar otra cita que choque con alguna de ellas, por ejemplo en Barberia A - Centro el 15 de diciembre a las
   09:00.
   Debe aparecer el recuadro **"Ojo: este horario se cruza…"** con dos opciones: reservar de todas formas o elegir otro
   horario.
3. Si reservas igual, llega el aviso **"Tu nueva cita se cruza con otra"** (campana y Mailpit).
4. **Simular el aviso de 30 minutos antes sin esperar:**
   - Abre `C:\StyleMap\.env` y cambia `OVERLAP_LEAD=PT30M` por `OVERLAP_LEAD=P7D` (7 días).
   - Ejecuta `.\up.ps1 -NoBuild`.
   - En uno o dos minutos llega **"Tienes citas cruzadas"** por cada cruce de la próxima semana.
   - Vuelve a dejar `OVERLAP_LEAD=PT30M` y ejecuta `.\up.ps1 -NoBuild` otra vez.
   - Cada cruce se avisa una sola vez. Nada se cancela solo.
   - Con `REMINDER_LEAD` puedes hacer lo mismo para el recordatorio normal, que por defecto sale 24 horas antes.

### 2.4 Anticipo y pago PSE simulado (`cliente@demo.stylemap.local`)
1. Abre **Diego Barber**, que cobra un anticipo del 30 %, y reserva una cita en su agenda independiente.
2. La cita queda pendiente del anticipo. En **Mis turnos → Anticipos pendientes** pulsa pagar y elige un banco.
3. Se abre la página del **banco simulado**. Prueba **Aprobar** y, en otra reserva, **Rechazar**. Verás el resultado en
   **Mis pagos** y en la campana.
4. Si no respondes en el banco simulado, el pago vence a los 30 minutos y te avisa.

### 2.5 Profesional independiente (`indep.pro@demo.stylemap.local`, Sofia)
1. Entra a **Profesional**. Revisa:
   - **Mi agenda**, que es privada y ningún negocio la ve.
   - **Mi plan**.
   - Sus servicios y su anticipo.
   - La disponibilidad con la modalidad de cada franja (a domicilio o en su lugar).
   - **Dónde atiendo**.
2. En **Mi fila de hoy** pulsa *Abrir por hoy*. Desde otra ventana, con Tomas, entra a su perfil y toma un turno en su
   fila. Vuelve con Sofia y usa *Llamar al siguiente*, *Empezar* y *Terminar*. Tomas ve su turno actualizarse solo.
3. El selector **"Ver como"** cambia entre su vista independiente y la de Estetica C.

### 2.6 Profesional en un negocio (`profesional@demo.stylemap.local`, Pablo)
1. En **Profesional** verás sus vínculos con Barberia A y Salon B. Cada negocio solo ve su propio vínculo.
2. En **Fila de hoy en mis sedes** elige la sede y llama al siguiente turno.
   - La fila de Barberia A Centro atiende de lunes a sábado de 07:00 a 11:00.
   - Fuera de ese horario la sede responde que ya no queda tiempo disponible hoy.

### 2.7 Llegar sin cita: fila de una sede (`cliente@demo.stylemap.local` + Pablo o la dueña)
1. Dentro del horario de la sede, abre Barberia A Centro y pulsa **Llegar sin cita (fila de hoy)**. Elige el servicio y
   entra a la fila. Verás tu posición y un rango de hora aproximado.
2. Con `duena.a@demo.stylemap.local` (Negocio → Barberia A → Fila de hoy), o con Pablo, llama al siguiente, empieza y
   termina el turno. El cliente recibe "¡Es tu turno!".

### 2.8 Negocio (`duena.a@demo.stylemap.local`)
1. **Negocio → Barberia A**. Revisa:
   - Sedes y servicios.
   - **Oferta por sede**: precio y minutos propios de cada sede.
   - **Profesionales → Servicios y precios**: qué hace cada profesional y su precio propio.
   - La agenda de la sede: jornadas, bloqueos y cierres.
   - Las citas del día y la fila.
2. En **Plan y facturación** cambia de plan. El pago pasa por el mismo banco simulado.
3. En **Reseñas de la sede** responde una reseña.
4. Con `admin.sede@demo.stylemap.local` comprueba que el administrador de sede solo ve la sede Centro.

### 2.9 Cuentas corporativas (`duena.d@demo.stylemap.local`, Spa D)
1. Spa D gestiona perfiles de profesionales con correo de la empresa. Revisa a **Marta**, que está activa, y a **Julián**,
   que está sin activar.
2. Abre **Mailpit**, busca el correo de activación de Julián y abre el enlace (`/activar`). Define su clave y entra con
   `julian@spa-d.demo.stylemap.local`.

### 2.10 Plataforma (`moderador@demo.stylemap.local`)
En **Plataforma** revisa:
- **Moderación** de reseñas reportadas: se ocultan, nunca se borran.
- **Planes**: los precios son de prueba y configurables.
- **Notificaciones**: el estado de los envíos y el reintento de los fallidos.

---

## 3. La app móvil

### 3.1 Qué necesitas
- **Opción A, tu teléfono:** instala **Expo Go** desde la tienda (Android o iPhone). El teléfono y el computador deben
  estar en la **misma red WiFi**. Si Expo Go dice que el SDK no es compatible, actualízalo.
- **Opción B, emulador Android:** necesitas Android Studio con un dispositivo virtual. No hace falta exponer la API a la
  red.

### 3.2 Preparar la API para el teléfono (solo opción A)
1. Busca la IP de tu PC con `ipconfig`. Es la "Dirección IPv4" del adaptador **Wi-Fi**, por ejemplo `192.168.1.50`.
2. En `C:\StyleMap\.env` cambia `API_BIND=127.0.0.1` por `API_BIND=0.0.0.0` y ejecuta `.\up.ps1 -NoBuild`.
3. Si Windows pregunta por el firewall, permite el acceso **solo en redes privadas**. Si no pregunta y el teléfono no
   conecta, abre PowerShell **como administrador** y ejecuta:
   ```powershell
   New-NetFirewallRule -DisplayName "StyleMap pruebas" -Direction Inbound -Protocol TCP -LocalPort 8085,8081 -Profile Private -Action Allow
   ```
4. Comprueba desde el navegador del teléfono que abre `http://TU-IP:8085/actuator/health`. Debe mostrar `UP`.

### 3.3 Arrancar la app
**Forma corta (recomendada):** desde `C:\StyleMap` ejecuta `.\movil.ps1`. El script detecta la IP de la WiFi
(ignora Tailscale, WSL y Hyper-V), comprueba que la API responda en esa IP, escribe el `.env` de la app y arranca Expo
con esa IP en el código QR. Si Windows tiene tu WiFi como **red pública**, el firewall puede bloquear la app: en
Configuración > Red e Internet > Wi-Fi > (tu red), elige **Red privada** (solo si es la red de tu casa).

**Forma manual:** `npx expo start` debe ejecutarse **dentro** de `StyleMapFrontend\mobile`. Si lo corres en otra carpeta
aparece el error "package.json ... does not exist".

1. En PowerShell:
   ```powershell
   cd C:\StyleMap\StyleMapFrontend\mobile
   npm ci
   ```
2. Crea el archivo `C:\StyleMap\StyleMapFrontend\mobile\.env` con una sola línea:
   - Teléfono: `EXPO_PUBLIC_API_URL=http://TU-IP:8085`
   - Emulador Android: `EXPO_PUBLIC_API_URL=http://10.0.2.2:8085`
3. Arranca:
   ```powershell
   npx expo start
   ```
   - Teléfono: escanea el código QR con Expo Go (en iPhone, con la cámara).
   - Emulador: pulsa `a` en la consola.
   - Si cambias el `.env`, detén con `Ctrl+C` y vuelve a ejecutar `npx expo start -c`.

### 3.4 Recorrido en la app
1. **Ingresar** con Tomas (`cliente2@demo.stylemap.local`). Cierra la app por completo y ábrela de nuevo: debe seguir con
   la sesión iniciada.
2. **Explorar** sedes y profesionales y abre **Sofia Estilista**. Tiene las mismas pestañas por agenda que la web.
3. **Reservar** a domicilio o en su lugar. Si eliges una hora que se cruza con otra cita tuya, aparece la alerta
   "Ojo: tienes un cruce de horario" para reconfirmar.
4. **Mis turnos**: verás tus citas (y podrás cancelarlas) y tu turno de fila en vivo.
5. **Avisos**: al tocar un aviso que tenga enlace, se abre directo su pantalla (la fila, la reserva o Mis turnos).
6. Sal y entra con **Sofia** (`indep.pro@…`). En la pestaña **Profesional** están:
   - Mi agenda semanal.
   - Hoy (independiente), con sus citas del día: llegó, empezar, terminar.
   - Mi fila: abrir, llamar al siguiente.
   - Fila de mis sedes.
7. Los pagos de anticipo se hacen en la web: en la app la cita muestra su estado.

### 3.5 Al terminar
- Vuelve a dejar `API_BIND=127.0.0.1` en `.env` y ejecuta `.\up.ps1 -NoBuild`.
- Si creaste la regla del firewall, bórrala como administrador:
  ```powershell
  Remove-NetFirewallRule -DisplayName "StyleMap pruebas"
  ```

### 3.6 Comprobación rápida sin teléfono
Prueba los mismos servicios que usa la app contra la API local. Solo lee datos y no crea reservas:
```powershell
cd C:\StyleMap\StyleMapFrontend\mobile
$env:EXPO_PUBLIC_API_URL='http://127.0.0.1:8085'; $env:SMOKE_EMAIL='cliente2@demo.stylemap.local'; $env:SMOKE_PASSWORD='<clave demo>'
npm run smoke:api
```

---

## 4. Pruebas automáticas (opcional)
```powershell
cd C:\StyleMap
.\test.ps1            # backend (en Docker), web y móvil
.\test.ps1 -Only web  # solo una parte: backend, web o mobile
```

## 5. Si algo falla
- **La web no carga o no puedes ingresar:** ejecuta `.\status.ps1`. Usa `http://localhost:4280`, no `127.0.0.1`.
- **"Demasiados intentos":** espera 5 minutos.
- **La fila dice que no queda tiempo:** la fila solo recibe turnos dentro del horario de la sede o del profesional.
- **El teléfono no conecta con la API:** revisa que estés en la misma WiFi, que `API_BIND=0.0.0.0`, la IP del `.env` de
  la app, el firewall, y que `http://TU-IP:8085/actuator/health` abra en el teléfono.
- **No llega un correo:** míralo en Mailpit. Ningún correo sale a internet.
- **Quieres empezar de cero con los datos demo:** `.\reset-db.ps1`. Esto borra todos los datos locales, incluidas tus
  pruebas.
