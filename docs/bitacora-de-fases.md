# Bitácora de fases y ajustes

Registro acumulado de lo construido en cada fase y de los ajustes pedidos en las revisiones. Al final de todas las
fases sirve de base para la documentación de entrega. Se mantiene igual en ambos repositorios.

Convenciones del entorno local: compose en `C:\StyleMap` (PostgreSQL 127.0.0.1:55432, backend 127.0.0.1:8085,
web http://localhost:4280, Mailpit 8025). Java se compila y prueba en Docker (no hay JDK 25 en el equipo).
Los commits los hace el dueño del proyecto con su propia cuenta.

## Fase 1 — Fundaciones
- Monolito modular Spring Boot 4.2 / Java 25, PostgreSQL 18 con Flyway, Angular 22, Expo 58, Docker Compose.
- Errores ProblemDetail con código estable, auditoría append-only, outbox, CORS por lista, scripts `up/down/status/test`.

## Fase 2 — Identidad y multitenancy
- Registro, login con JWT en memoria y refresh en cookie HttpOnly, roles por alcance (plataforma, organización,
  negocio, sede) con política deny-by-default: fuera de alcance responde 404 y se audita.

## Fase 3 — Profesionales y catálogo
- Perfil profesional global único; vínculos con negocios (invitación y aceptación); catálogo por negocio con precio
  y duración por sede y por profesional; espacio independiente del profesional.

## Fase 4 — Agenda
- Jornadas, disponibilidad publicada, bloqueos, ausencias y cierres por contexto. Sin exclusión global por
  profesional: turnos superpuestos en A y B son válidos; los cruces solo se avisan en la vista privada.

## Fase 5 — Reservas
- Citas con servicios en secuencia, asignación por elección o automática con motivo, revalidación e índice de
  exclusión contra doble reserva, idempotencia, políticas de cancelación y estados con historial.

## Fase 6 — Fila virtual
- Fila por sede con estrategia por profesional o compartida (por sede y por servicio), ETA en rango, llamar al
  siguiente que cabe, no-show con tolerancia y liberación parcial, lista de espera y oferta de adelanto.

### Ajustes pedidos tras la Fase 6 (2026-12-10/11)
- **Registro desde una reserva:** al registrarse o ingresar se vuelve a la página de origen; el cliente sin página
  previa va a Explorar (antes terminaba en "crear negocio").
- **Reservas siempre con cuenta** (registro básico); no se implementa reserva como invitado.
- **"Tomar turno"** es elegir servicio, profesional, día y hora: calendario de 4 semanas con los días con cupo y el
  horario publicado de la sede y de cada profesional (`/public/branches/{id}/calendar` y `/hours`).
- La fila sin hora se llama **"Llegar sin cita (fila de hoy)"**.
- **Menú por rol:** el cliente ve Explorar y Mis turnos; "Profesional" aparece con perfil profesional, "Negocio" con
  rol de negocio, "Plataforma" con rol de plataforma. Cada rol entra a su área.
- **Área del profesional:** relación con cada negocio (sedes, servicios y precios, jornadas, atenciones, valor
  atendido, últimas citas) e historial de atenciones (filtrable a lo independiente).

## Fase 7 — Marketplace y reputación (2026-12-11)
- Buscador de sedes (texto, ciudad, calificación, radio, orden permitido, distancia con ubicación voluntaria) y de
  profesionales con perfil público; ficha pública de sede (`/sede/:id`) y perfil público (`/p/:id`).
- Reseñas verificadas de sede y de profesional (global y por sede), respuestas de la sede y del profesional,
  reportes y moderación de plataforma (ocultar sin borrar). Favoritos y profesionales seguidos.
- Datos demo: coordenadas de las sedes y moderador local `moderador@demo.stylemap.local`.
- Decisiones en ADR-0014.
- Verificación local (2026-12-11): se completó la cita demo de las 08:00 de Camila en Centro y se dejaron sus 2 reseñas (sede y Pablo, 5★), con respuesta de Pablo y un reporte resuelto como "Mantener".
- Pruebas: backend 96/96 (`verify`), web 18/18 y build.

## Fase 8 — Notificaciones y facturación (2026-12-11)
- Worker del outbox idempotente (SKIP LOCKED, reintentos con backoff, dead-letter visible y reencolable por la
  plataforma). Canales: bandeja in-app con campana de no leídas, correo (Mailpit en local), push sin proveedor
  (queda registrado como no enviado). Plantillas versionadas es-CO y preferencias por tipo y canal.
- Avisos de turnos (confirmado, cancelado, reprogramado, cambio de profesional, no asistido, adelanto, lista de
  espera), fila (en la fila, se acerca, te llaman, no-show), recordatorio 24 h antes, reseñas, pagos y plan.
- Planes en BD con funciones y límites (Gratis por defecto; Profesional y Empresarial con precio por definir que
  configura la plataforma). Límites de sedes y profesionales al crear; uso visible en Negocio > Plan y facturación.
- Pasarela de pago simulada por adaptador: cambio de plan, anticipos por sede, reembolsos manuales (totales o
  parciales) y automáticos al cancelar; todo con Idempotency-Key.
- Plataforma: pestañas Moderación, Planes (precio, límites, plan de cada negocio) y Notificaciones (estado y reintentos).
- Decisiones en ADR-0015.
- Verificación local (2026-12-11): la plataforma (moderador demo) puso un precio de PRUEBA local de $90.000 al plan Profesional desde Plataforma > Planes; Barberia A pasó a Profesional con la pasarela simulada, configuró anticipo de 30 % en Centro y Camila tomó un turno del sábado 10:00 y pagó el anticipo simulado de $7.500. Avisos en la campana y correos en Mailpit.
- Pruebas: backend 105/105 (`verify`), web 20/20 y build.

### Ajuste de planes y pagos antes de la Fase 9 (2026-12-11)
- Planes por tipo: negocios Free, Basic, Pro y Enterprise; profesionales Free, Basic y Pro. La plataforma edita precio,
  límites y funciones de cada uno (solo las funciones de su tipo). Precios de PRUEBA locales: Basic $49.900, Pro $90.000
  (el que ya estaba), Enterprise $179.900; Profesional Basic $19.900 y Pro $34.900. El Free de negocio sigue en 2 sedes y
  5 profesionales para no romper lo existente.
- Suscripciones independientes: "Mi plan" del profesional en su vista independiente; su plan no afecta a los negocios y
  cada negocio que lo vincula usa uno de sus cupos. Selector "Ver como" (todo / independiente / cada negocio).
- Pago PSE con elección de banco (y tarjeta simulada): planes, anticipos de sede y anticipos de la agenda independiente.
  En local, página de banco simulado; los pagos sin respuesta vencen a los 30 min. Proveedor real: PENDIENTE.
- Profesional: servicios de su agenda independiente, anticipo propio, pagos recibidos y reembolsos; Pro aparece
  "Destacado" primero en la búsqueda.
- Experiencia laboral verificada: el profesional la pide, el negocio la verifica (y puede reseñarla), el profesional
  decide si se muestran el negocio y la reseña; se ve en el perfil público con meses y calificación de clientes en ese
  negocio. Avisos in-app y correo.
- Decisiones en ADR-0016.
- Verificación local (2026-12-11): Pablo pasó a Profesional Basic pagando $19.900 por PSE (Davivienda simulado); pidió
  verificar su experiencia en Barberia A, Ana la verificó con reseña 5/5 y Pablo eligió mostrarla; se ve en /p/ con
  22 meses y la calificación de clientes en ese negocio. Correos en Mailpit.
- Pruebas: backend 110/110 (`verify`), web 22/22 y build.

### Perfil gestionado por el negocio (correo corporativo) (2026-12-11)
- En Negocio, "Profesionales con correo corporativo": el negocio crea la cuenta con el correo de la empresa, edita el
  perfil (nombre, titular, biografía, especialidades, perfil público) y el portafolio, y puede reenviar el enlace.
- La persona recibe un correo con enlace de activación (/activar, 72 horas, un solo uso; en BD solo queda el hash) y
  elige su clave. Ve "Tu perfil lo gestiona …" y no puede editarlo ni tener plan, agenda independiente ni historial
  laboral propios. Ocupa un cupo del negocio. Otros negocios no pueden vincular esa cuenta.
- Si el correo ya tiene cuenta, no se crea nada nuevo: se envía la invitación normal (misma respuesta).
- Verificación local (2026-12-11): Barberia A creó a "Vale Ruiz" (valentina@barberia-a.test, cuenta de prueba local con
  la clave demo), le puso titular y especialidad, el correo llegó a Mailpit y la cuenta se activó y entró a su área.
- Pruebas: backend 111/111 (`verify`), web 23/23 y build.

### Datos de prueba antes de la Fase 9 (2026-12-11)
- El sembrado local (solo perfil local con DEMO_SEED) agrega, sin tocar lo anterior y en una sola transacción:
  Estetica C (Negocio Basic, anticipo 20 %), Spa D (Negocio Enterprise), independientes Laura (Free), Diego (Basic,
  anticipo 30 %) y Sofia (Pro, destacada y vinculada a Estetica C con su correo personal), cuentas corporativas de Spa D
  (Marta activa y Julian por activar), el cliente Tomas, 4 citas en el próximo día hábil y experiencia laboral
  verificada (Sofia en Barberia A, con reseña visible) y pendiente (Diego en Salon B, Laura en Barberia A, Sofia en Spa D).
  Pagos de planes con la pasarela simulada (tarjeta aprobada). Cuentas en el README raíz.

### Reservar o tomar turno desde el perfil del profesional (2026-12-11)
- En /p/:id, "Reservar cita o tomar turno" con una pestaña por agenda: "Independiente" (si atiende por su cuenta) y una
  por cada sede donde tiene vínculo. La pestaña de un negocio lleva a /reservar/:sede?profesional=… (el profesional queda
  preelegido) y a /fila/:sede: la cita o el turno quedan a cargo de ese negocio, en su jornada, servicios y precios.
  Sin espacio independiente solo aparecen sus negocios.
- Modalidad por franja: en "Disponibilidad de mi espacio independiente" el profesional elige si cada franja es a
  domicilio, en su lugar o ambas. El cliente elige dónde lo atienden; a domicilio escribe su dirección; la dirección del
  lugar del profesional solo se muestra al reservar (cita, "Mis citas") y en el turno de su fila. La zona de domicilios
  es pública. "Dónde atiendo" en la vista independiente guarda dirección, indicaciones y zona.
- Fila propia del independiente: "Mi fila de hoy" (abrir por hoy, pausar, cerrar, llamar al siguiente, empezar,
  terminar, no llegó). Se cierra sola al cambiar el día. El cliente entra por /fila-profesional/:id.
- Cruce entre agendas: a un cliente ya no se le ofrece una hora en la que el profesional tiene cita o turno en otra de
  sus agendas (negocios o independiente). Bloqueos, ausencias y cierres siguen sin sincronizarse. La prueba de reservas
  que permitía la misma hora en dos agendas se actualizó a la nueva regla acordada. Decisiones en ADR-0017; migración V12.
- Datos demo: Sofia (indep.pro) atiende entre semana en su lugar de 14 a 16 y a domicilio de 16 a 19, con dirección y
  zona de prueba; Diego tiene dirección de prueba.
- Verificación local (2026-12-11): como Tomas, en el perfil de Sofia se vieron las pestañas "Independiente" y "Estetica C
  · Usaquen"; a domicilio solo ofreció 16:00–17:30 para un peinado de 90 min y la cita quedó confirmada con la dirección
  del cliente. La pestaña del negocio abrió la reserva de Usaquen con Sofia preelegida y sin la hora de su cita de las
  10:00. Como Sofia, se vieron "Dónde atiendo", "Mi fila de hoy" y la modalidad de cada franja.
- Pruebas: backend 115/115 (`verify`), web 24/24 y build.

## Fase 9 — Paneles web y app móvil (2026-12-11)
- Web, negocio: "Servicios y precios" de cada profesional en Equipo (qué servicios realiza y precio/minutos propios en
  ese negocio) y precio/minutos propios por sede en "Oferta por sede". Precio efectivo: profesional > sede > base.
  API nueva: `GET /business-professionals/{id}/services`.
- Web, profesional: "Fila de hoy en mis sedes" (elige la sede, llama al siguiente, empieza, no llegó, termina sus
  turnos). API nueva: `GET /me/queue-branches` (solo sus sedes con fila habilitada).
- App móvil (Expo, sin dependencias nuevas): ingresar, crear cuenta, cerrar sesión, con el refresh token en el cuerpo
  y rotación automática. Cliente: Explorar (sedes y profesionales), ficha de sede, perfil del profesional con una
  pestaña por agenda, reservar en sede y en la agenda independiente (a domicilio con dirección o en su lugar), tomar
  turno con turno en vivo, Mis turnos (cancelar cita o turno) y Avisos. Profesional: Mi agenda semanal, citas de hoy
  del espacio independiente, su fila propia y la fila de sus sedes. Decisiones en ADR-0018.
- PARCIAL: la sesión móvil vive en memoria y la navegación es propia, hasta aprobar `expo-secure-store` y Expo Router.
  PENDIENTE: push nativo (sin proveedor), pago de anticipos desde el teléfono (se hace en la web), panel de negocio
  en el teléfono, pruebas de interfaz móviles.
- Verificación local (2026-12-11): como Ana (Barberia A) se vieron "Servicios y precios" de Pablo (con su precio propio
  de Fade) y la oferta de la sede Centro con precio propio; como Pablo, "Fila de hoy en mis sedes" con Barberia A ·
  Centro. Tomar un turno real a esa hora no fue posible (la sede ya no tenía tiempo disponible hoy); el flujo de llamar
  y atender queda cubierto por las pruebas. `npm run smoke:api` contra la API local: 10/10 (ingreso móvil, búsqueda,
  agendas de Sofia, citas, turnos, avisos, rotación de token y cierre de sesión). No se probó en un teléfono físico ni
  se corrió `expo-doctor` (requiere red y Expo Go).
- Pruebas: backend 117/117 (`verify`), web 28/28 y build, móvil `tsc --noEmit` sin errores.

### Cierre de la Fase 9: sesión guardada y Expo Router en la app móvil (2026-12-12)
- Alexander aprobó instalar `expo-secure-store` y `expo-router`. La sesión queda guardada de forma segura en el teléfono
  y se recupera al reabrir la app; cerrar sesión la borra. La navegación pasó a Expo Router con las mismas rutas que la
  web, así los avisos abren la fila, la reserva o Mis turnos, y `stylemap://turno/<id>` abre un turno. Detalle en la
  actualización de ADR-0018.
- Dependencias agregadas: las dos aprobadas, sus dependencias nativas, `react-dom` 19.3.0 y el parche `expo` 58.1.3.
  `App.tsx` e `index.ts` se reemplazaron por `app/` (entrada `expo-router/entry`); las pantallas no cambiaron de lógica.
- Verificación (2026-12-12): `tsc --noEmit` sin errores, `expo-doctor` 20/20, `expo export` genera los paquetes de
  Android e iOS, `npm run smoke:api` 11/11 (incluye guardar y recuperar la sesión y que cerrar sesión borre el token).
  No se probó en un teléfono físico. Backend y web no se tocaron (117/117 y 28/28 de la verificación anterior).

### Aviso de citas y turnos cruzados del cliente (2026-12-12)
- Pedido de Alexander: el cliente podía tener citas o turnos a la misma hora en distintos negocios o profesionales.
  Ahora, antes de reservar (en una sede o con un independiente) o de entrar a una fila, la web y la app revisan sus
  citas y turnos activos. Si se cruzan, muestran cuáles son y piden reconfirmar ("Sí, reservar de todas formas" o
  "Elegir otro horario"). En la fila, que no tiene hora fija, se avisa de las citas y turnos que quedan en el día.
- Si reserva igual, recibe el aviso "Tu nueva cita se cruza con otra" (en la app y por correo). Si toma un turno de fila
  con otras citas ese día, recibe "Tu turno de fila podría cruzarse".
- Aviso previo: 30 minutos antes de una cita que se cruza con otra cita o turno del mismo cliente, llega "Tienes citas
  cruzadas" (en la app, por correo y push cuando haya proveedor). Es un solo aviso por cruce, que nombra ambas citas. Los
  30 minutos se configuran con `stylemap.notifications.overlap-lead`.
- Nunca se cancela ni se bloquea nada automáticamente: las cancelaciones las hace el cliente.
- Cada cliente solo ve sus propias citas y turnos.
- API nueva: `GET /me/schedule-conflicts?startsAt&endsAt`. Migración V13 (tabla `appointment_overlap_alert` y plantillas
  de aviso).
- Verificación local (2026-12-12): como Tomas, reservé cejas en Estetica C el 15 de diciembre a las 09:00 (sin cruce,
  sin aviso). En el perfil de Laura, a domicilio el mismo día a las 09:00, apareció "Ojo: este horario se cruza con otra
  cita o turno" con la cita de Estetica C. Al reconfirmar, la cita quedó hecha y llegó el aviso "Tu nueva cita se cruza
  con otra". Esas dos citas de prueba quedan en los datos demo. El cruce que ya tenía Tomas el 14 de diciembre (Laura
  11:00 y Estetica C 11:15) recibirá el aviso previo hacia las 10:30 de ese día.
- Pruebas: backend 118/118 (`verify`), web 29/29 y build, móvil `tsc --noEmit` sin errores y `npm run smoke:api` 12/12.

### Guía de pruebas local (2026-12-12)
- Nueva `docs/guia-de-pruebas-local.md`: paso a paso para levantar todo, recorrer la web con cada cuenta demo, simular
  correos (Mailpit), pagos PSE (banco simulado), filas, citas cruzadas y probar la app móvil en el teléfono o el emulador.
- Para facilitarlo, `compose.yaml` y `.env.example` ganan tres opciones locales que no cambian nada si no se tocan:
  `API_BIND` (por defecto 127.0.0.1; 0.0.0.0 expone la API a la red WiFi para el teléfono), y `REMINDER_LEAD` /
  `OVERLAP_LEAD` (anticipación del recordatorio y del aviso de cruces, para simularlos sin esperar). Se verificó que con
  los valores por defecto todo sigue igual (`up.ps1` en verde, API solo en 127.0.0.1).

## Fase 10 — Endurecimiento, observabilidad y despliegue (2026-12-12)
- Seguridad: `/actuator/**` cerrado en el puerto público, salvo `health` e `info`. Antes, cualquier usuario con sesión
  podía leer las métricas. Ahora se leen por el puerto interno `MANAGEMENT_PORT`. La API agrega `Referrer-Policy` y
  `Permissions-Policy`; la web, CSP estricta, `Permissions-Policy` y COOP. La IP real se toma solo de proxies internos.
  `ProductionGuard` impide arrancar fuera de local/test con `DEMO_SEED=true` o `COOKIE_SECURE=false`. La documentación
  OpenAPI se puede cerrar con `API_DOCS_ENABLED=false`, y el SMTP con usuario y clave se configura por variables.
- Observabilidad: métricas `stylemap.outbox.events{status}`, `stylemap.outbox.oldest.pending.seconds`,
  `stylemap.appointments.next24h` y `stylemap.queue.tickets.active`, sin datos personales.
- Rendimiento: migración V14 con índices para los jobs que corren cada minuto. Prueba de carga `perf/load-test.mjs`, de
  solo lectura: en local, 20 conexiones durante 20 s dieron 442 peticiones/s, p95 de 62 a 120 ms y 0 errores.
- Despliegue, sin desplegar nada: `deploy/compose.prod.yaml` con Caddy y HTTPS, `.env.prod.example` sin secretos,
  `deploy/backup.sh` y `C:\StyleMap\backup.ps1`. En CI se agregó la auditoría de dependencias (`npm audit`, nivel alto)
  y la validación de la plantilla. Decisiones en ADR-0019.
- Documentación de entrega de todas las fases: `docs/documentacion-final.md`.
- Verificación local (2026-12-12):
  - Flyway aplicó la V14 y `up.ps1` quedó en verde.
  - Métricas: 401 en el puerto 8085; disponibles por el 8081 en un contenedor temporal, ya eliminado.
  - Respaldo local de 258 KB, válido según `pg_restore -l`.
  - La web cargó con la nueva CSP sin errores en consola.
- Pruebas: backend 122/122 (`verify`), web 29/29 y build, móvil `tsc --noEmit` sin errores.

### Probar la app en el iPhone (2026-12-12)
- Nuevo `C:\StyleMap\movil.ps1`: detecta la IP de la WiFi, verifica la API en esa IP, escribe `mobile/.env` y arranca Expo
  (`--lan`, con `REACT_NATIVE_PACKAGER_HOSTNAME`). Tiene la opción `-Tunnel`. La guía de pruebas lo explica.
- En el equipo de Alexander: `API_BIND=0.0.0.0` en `.env` (se revierte al terminar) y `mobile/.env` con la IP 192.168.1.76.
- Verificación: la API respondió UP en http://192.168.1.76:8085. Metro sirvió en esa IP el manifiesto y el paquete iOS
  (5,9 MB), con la URL de la API incluida. Detuve Metro después de la prueba.
- Windows tiene la WiFi como red pública y la regla "StyleMap pruebas" solo aplica a redes privadas. Hay que marcar la
  WiFi como privada o Metro (8081) puede quedar bloqueado. No se probó en el iPhone.

### Propuesta de estilo visual "Atelier" (2026-12-12)
- Alexander pidió un estilo gráfico propio para la web y la app. Antes de construir se propone una dirección visual,
  con vista previa en `docs/design/propuesta-visual.html` y `.png`. No se instaló nada ni se tocó el código.
- Paleta:
  - Berenjena #24172F para texto y barra.
  - Coral #C8432B para las acciones; con texto blanco encima da 4,9:1 (AA).
  - Salvia #5E8C72 para lo disponible.
  - Oro #D49A2A para estrellas y destacados.
  - Crema #FBF6F0 de fondo y Arena #EADFD4 para bordes.
- Tipografía: Fraunces para títulos y Manrope para textos y botones, alojadas en el propio sitio por la CSP.
- Framework recomendado:
  - Web: Tailwind CSS v4 con PostCSS.
  - Móvil: un tema compartido con los mismos tokens; NativeWind cuando su versión 5 salga estable para Expo 58 (hoy
    está en RC).
- Pendiente: la aprobación de Alexander.

### Estilo visual "Atelier" aplicado (2026-12-12)
- Alexander aprobó la propuesta y la aplicamos para verla funcionando y ajustarla después.
- Web:
  - Tailwind CSS v4 (`@tailwindcss/postcss`, `.postcssrc.json`).
  - Fuentes Fraunces y Manrope alojadas en el sitio (`@fontsource-variable`).
  - `src/styles.scss` pasó a `src/styles.css`, con los tokens (`@theme` y variables `--sm-*`) y estilos base: botones
    en píldora, campos redondeados, tablas, pestañas, enlaces con forma de botón y horas disponibles en salvia.
  - Los colores fijos de los componentes se cambiaron por variables del tema, sin tocar su lógica.
  - Barra superior con logo de pin e iniciales; Inicio y Explorar rediseñados (portada de color en cada tarjeta,
    filtros en panel).
  - Se desactivó `inlineCritical` en la compilación de producción: el CSS crítico en línea usa un script en línea que la
    CSP bloquea.
- App:
  - Nuevo `src/theme.ts` con los mismos valores que la web.
  - `expo-font` y `@expo-google-fonts/fraunces` y `/manrope`, instalados con `npx expo install` e importados por peso
    para incluir solo 5 archivos de fuente.
  - Se aplicó el tema al kit de UI, al selector de días, a las pestañas y al fondo.
  - NativeWind no se instaló: su versión 5 para Expo 58 sigue en RC.
- Verificación:
  - Web: 29/29 y build; en el navegador, Inicio, Explorar, ficha de sede, reservar y Mis turnos, sin errores de consola.
  - Móvil: `tsc` sin errores, `expo-doctor` 20/20 y `expo export` de iOS.
  - No se vio en un teléfono.
- Captura: `docs/design/atelier-web-explorar.png`.

### Propuestas de rediseño (2026-12-12)
- Alexander pidió:
  - Una sola tipografía.
  - Un logo propio.
  - Colores más acordes con el negocio.
  - Revisar portales del sector.
- Después envió una referencia: un planner con cielo lavanda y nubes, títulos con itálica, tarjetas muy redondeadas,
  chips de estado con punto de color, barra flotante oscura con botón + y el día activo en negro.
- Revisé Fresha, Booksy, Treatwell y StyleSeat. El patrón común es una base casi negra, un acento vivo y tipografía limpia.
- Tres propuestas, en `docs/design/propuestas-rediseno.html` (#a, #b, #c) y `propuesta-a/b/c.png`, cada una con logo
  original en forma de pin:
  - **A · Lavanda editorial:** Newsreader y violeta; logo con monograma S.
  - **B · Rosa niebla:** Plus Jakarta Sans y malva; logo con destello.
  - **C · Bruma azul:** Figtree y petróleo; logo con tijeras.
- El código de la app no se tocó. Pendiente: la elección de Alexander.

### Estilo "Bruma azul" con el logo del destello aplicado (2026-12-12)
- Alexander eligió la propuesta C (Bruma azul) con el logo de la B (pin con destello). Reemplaza al tema "Atelier".
- Web:
  - Una sola tipografía, Figtree (`@fontsource-variable/figtree`, con itálica). Se quitaron Fraunces y Manrope.
  - Tokens nuevos en `styles.css`:
    - Tinta #10202A para las acciones principales y la pestaña activa.
    - Petróleo #1F6F78 como acento (Buscar, enlaces y la itálica de los títulos).
    - Agua #9FD3CF y bruma #DCF0F1.
    - Fondo de cielo con nubes suaves.
  - Barra superior flotante tipo píldora de vidrio, con el logo SVG.
  - `public/favicon.svg` y `theme-color`.
  - Tarjetas de 1,6 rem con portada redondeada interna, estados con punto de color (`.dot-status`) y botón `accent`.
  - Inicio con el titular "Tu look. Tu hora. Cerca de ti."
- App:
  - Tema `src/theme.ts` con los mismos valores y Figtree (`@expo-google-fonts/figtree`, 6 pesos importados por peso).
  - `react-native-svg` para el logo (`src/logo.tsx`, en la cabecera de Explorar).
  - Barra de pestañas flotante oscura en forma de píldora y fondo de cielo.
- Verificación:
  - Web: 29/29 y build; en el navegador, Inicio, Explorar y Mis turnos, sin errores de consola.
  - Móvil: `tsc` sin errores, `expo-doctor` 20/20 y `expo export` de iOS.
  - No se vio en un teléfono.
- Capturas: `docs/design/bruma-inicio.jpg` y `bruma-explorar.jpg`.

### Ciudades con autocompletar, logos de negocios y fotos de profesionales (2026-12-13)
- Pedido de Alexander: buscar la ciudad de forma interactiva ("cart" → "Cartagena, Bolívar") y ver el logo del negocio y la
  foto del profesional para identificarlos. Detalle en ADR-0020.
- Backend (V15):
  - Catálogo `city`: unas 170 ciudades (capitales y municipios principales), con departamento.
    - Lista curada. El DIVIPOLA completo del DANE queda PENDIENTE.
  - Función `sm_search_key()` para buscar sin tildes ni mayúsculas.
  - `branch.city_id`: las sedes existentes se enlazaron (Bogotá, Cartagena).
  - Endpoints:
    - `GET /public/cities?q=`.
    - `cityId` en la búsqueda de sedes y de profesionales.
    - `PUT/DELETE /businesses/{id}/logo`.
    - `PUT/DELETE /me/professional-profile/photo` y su versión para perfiles gestionados.
    - `GET /public/media/{id}`.
  - Imágenes: solo PNG o JPG reales, recodificadas sin EXIF ni GPS (logo hasta 512 px, foto cuadrada de 640 px), auditadas.
  - La búsqueda por texto ya no distingue tildes.
- Demo: Spa D tiene sedes en Bocagrande (Cartagena) y El Poblado (Medellín).
  - Logos y fotos ilustradas para los negocios y profesionales demo; no son personas reales.
- Web:
  - Campo de ciudad con autocompletar accesible (combobox, teclado). Elegir una ciudad filtra de inmediato.
  - Logos en las tarjetas de sedes y en la ficha de la sede.
  - Fotos en las tarjetas de profesionales, en el perfil y en el equipo de la sede.
  - "Atiende en" muestra el logo de cada negocio.
  - El negocio sube su logo, el profesional su foto y el negocio la foto de sus perfiles gestionados. La imagen se reduce
    en el navegador antes de subirla.
  - Nueva sede con ciudad del catálogo.
  - CSP de nginx: `img-src` incluye `blob:` para la vista previa.
- App: el mismo campo de ciudad, logos y fotos en Explorar, la sede (con el equipo) y el perfil. Subir fotos desde la app
  queda PENDIENTE.
- Verificación:
  - Backend: 127/127 (5 pruebas nuevas en `CitiesAndMediaIntegrationTests`).
  - Web: 31/31 (2 nuevas) y build.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` de iOS.
  - Stack local reconstruido; en el navegador, "cart" sugiere Cartagena y Cartago, y elegir Cartagena muestra solo sus 2
    sedes. Sin errores de consola.

### Semáforo de la fila, perfil propio, agenda en calendario y negocio de muestra "Turno Ya" (2026-12-13)
- Pedido de Alexander:
  - Tarjetas sin la franja decorativa.
  - Fila con semáforo; con la fila llena se bloquea "Llegar sin cita" y se avisa al cliente.
  - El profesional no puede reservarse a sí mismo desde su perfil.
  - "Mis turnos" del profesional muestra su agenda y sus reservas como cliente.
  - Negocio de muestra para ver filas y agendas por pestañas.
- Backend:
  - Semáforo calculado con el mismo planificador de la fila que da las horas aproximadas:
    - LOW (verde): ocupación (minutos en espera / minutos libres que quedan hoy) < 0,5.
    - MEDIUM (amarillo): ocupación de 0,5 o más, o algún servicio ya no alcanza hoy.
    - FULL (rojo): ningún servicio cabe después de los turnos en espera.
    - CLOSED: la fila no recibe turnos.
  - `GET /public/branches/{id}/queue` ahora trae `load`, `loadMessage` y `services[].available`.
  - Nuevo `GET /public/queues/load?branchId=…`, hasta 30 sedes a la vez.
  - Tomar turno con la fila llena responde 409 `QUEUE_FULL`. Antes se aceptaba aunque el turno ya no alcanzara a
    atenderse hoy.
  - `CANNOT_BOOK_YOURSELF` también aplica en sedes al elegirse a sí mismo como profesional; en la fila responde
    `CANNOT_JOIN_YOURSELF`.
- Demo:
  - Negocio "Turno Ya" con sedes Galerías (verde), Teusaquillo (amarillo) y Kennedy (rojo), abiertas de 06:00 a 23:00.
    Tiene barberos corporativos y fotos ilustradas.
  - `DemoQueueFiller` (solo perfil local) llena la fila del día cada 10 minutos con clientes demo `filaNN`.
  - Pablo atiende también en Galerías (lun-vie 17:30-21:00).
  - Citas en sus cuatro agendas y una reserva suya como cliente con Diego.
- Web:
  - Tarjetas sin franja: logo o foto junto al nombre.
  - Semáforo accesible: color más texto y cuántos esperan.
  - "Llegar sin cita" deshabilitado con la fila llena o cerrada.
  - En la página de la fila, los servicios sin cupo aparecen deshabilitados y se avisa.
  - En su propio perfil, el profesional ve una nota en lugar de reservar.
  - Nuevo calendario semanal con pestañas (Todas, cada negocio, Independiente). Se usa en "Mis turnos" (pestaña
    "Mi agenda de trabajo") y en Profesional > Mi agenda.
- App: semáforo en Explorar y en la sede, fila llena bloqueada, servicios sin cupo y perfil propio sin reservar. El
  calendario por pestañas en la app queda PENDIENTE.
- Verificación:
  - Backend: 128/128, con una prueba nueva del semáforo y de la fila llena.
  - Web: 32/32 y build.
  - Móvil: `tsc`.
  - En el navegador: Galerías en verde, Teusaquillo en amarillo y Kennedy en rojo con el botón bloqueado.
  - Calendario de Pablo con 4 pestañas; su perfil propio sin reservar. Sin errores de consola.

## Ingreso, registro con tipo de cuenta, negocios que no reservan y secciones de perfil (2026-12-13)

Pedido de Alexander: al ingresar y registrarse, pantallas en el estilo de la referencia que compartió (solo como
flujo y estilo; marca y colores son de StyleMap). Tras crear la cuenta se pregunta cómo quiere usar la aplicación.
Los negocios no reservan ni toman turnos; un cliente puede volverse profesional o negocio cuando quiera. Además se
aplicó la organización por secciones aprobada para Profesional y Negocio.

- Web:
  - Ingresar: pantalla completa dividida. A la izquierda, un panel visual "Bruma" (teléfono con un buscador, una
    sede, el semáforo de la fila y un turno). A la derecha, logo y formulario simple con "Ver/Ocultar" contraseña y
    el enlace "Regístrate gratis". En pantallas angostas queda solo el formulario.
  - Crear cuenta: mismo diseño; al terminar lleva a `/empezar`, salvo que la persona viniera de reservar, en cuyo
    caso vuelve allá.
  - Nuevo `/empezar` "¿Cómo planeas usar StyleMap?" con tres opciones:
    - Para reservar: va a Explorar.
    - Para ofrecer mis servicios: crea el perfil profesional y, si marca "atiendo por mi cuenta", el espacio
      independiente; luego elige plan (gratis, básico o pro, según el catálogo de la plataforma).
    - Para mi negocio: crea el negocio y su primera sede con el selector de ciudades (la cuenta queda como dueña);
      luego elige plan.
    - Los planes con costo usan el mismo pago existente (tarjeta simulada o PSE simulado). No hay cobro real.
  - "Mis turnos" enlaza a `/empezar` para volverse profesional o registrar un negocio.
  - Las cuentas de negocio sin perfil profesional ya no ven "Mis turnos" ni los botones "Tomar turno", "Llegar sin
    cita" o reservar con un profesional; se les explica por qué.
  - Profesional: menú lateral con Inicio (perfil como lo ven los clientes, "Ver como cliente", fila de hoy y
    reseñas), Agenda, Clientes y reseñas, Mi perfil, Negocios y Ajustes y plan. Sin perfil, se muestra el
    formulario para crearlo y las invitaciones pendientes.
  - Negocio: el primer negocio se abre solo; menú lateral con Inicio, Agenda y fila, Clientes y reseñas, Perfil y
    sedes, Equipo, Catálogo, y Ajustes y plan. No se quitó ninguna función: solo se reubicaron.
- Backend:
  - Nuevo `CustomerAccounts`. Reservar una cita o tomar turno con una cuenta de negocio (dueña, administradora,
    administradora de sede o recepción) sin perfil profesional responde 403 `BUSINESS_ACCOUNT_CANNOT_BOOK`.
  - Un profesional sí puede ser cliente de otros.
  - Prueba nueva `unaCuentaDeNegocioNoReservaNiTomaTurno`.
- App:
  - Cuenta: ingresar y crear cuenta con un panel visual arriba, "Ver/Ocultar" contraseña y el cambio entre ingresar
    y registrarse. Tras crear la cuenta abre "Empezar".
  - Con sesión, la cuenta ofrece "Ofrecer mis servicios" y "Registrar mi negocio".
  - Nueva pantalla `/empezar` con las mismas tres opciones, el perfil profesional, el negocio con su primera sede y
    la elección de plan.
    - PARCIAL: en la app los planes con costo se pagan por ahora desde la web; se empieza con el gratis.
    - PENDIENTE: el área de administración del negocio en la app; se indica usar la web.
  - Cuentas de negocio: sin pestaña "Mis turnos" ni botones para reservar o tomar turno.
  - Profesional: lista de opciones (Agenda, Clientes y reseñas, Mi perfil, Negocios, Ajustes y plan) bajo la
    tarjeta del perfil con "Ver como cliente".
  - La agenda tiene pestañas (Todas, cada negocio, Independiente), avisos de cruces y bloques de color por día.
  - Mi perfil permite editar nombre, titular, biografía y visibilidad. La foto y el portafolio siguen en la web.
- Verificación:
  - Backend: 129/129 (`mvnw verify` en Docker), con la prueba nueva de cuentas de negocio.
  - Web: 32/32, con pruebas nuevas del menú y de `/empezar`; el build pasa.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` para iOS.
  - En el navegador:
    - Ingresar y Crear cuenta se ven con el nuevo diseño.
    - Se creó una cuenta de prueba local (Laura Negocio Prueba). "Para mi negocio" creó el negocio y su sede en
      Cartagena y mostró los cuatro planes; con el gratis llevó a "Mis negocios" con las secciones.
    - El menú de esa cuenta no muestra "Mis turnos", y en Explorar las sedes muestran solo "Ver sede".
    - Pablo entra a Profesional con el menú lateral y la sección Ajustes y plan.
    - El único error de consola es un 401 del cierre de sesión previo.
  - La app no se probó en un teléfono en esta ronda.
- Capturas en `StyleMapFrontend/docs/design`: ingresar.jpg, crear-cuenta.jpg, empezar.jpg, empezar-plan.jpg,
  negocio-secciones.jpg y profesional-secciones.jpg.

## Calendario según la anticipación mínima de reserva (2026-12-13)

Pedido de Alexander, con una captura de la app: con 60 minutos de anticipación mínima, el calendario mostraba las
17:15 y otras horas cercanas, y al elegirlas el servidor respondía "Se requiere reservar con al menos 60 minutos de
antelacion". Pidió que el calendario se ajuste a la regla y que la anticipación sea parametrizable con una sola
opción entre 15, 30, 45 y 60 minutos.

- Backend:
  - La disponibilidad (`/public/branches/{id}/availability`, la independiente y los calendarios de días) solo ofrece
    horas que empiezan después de ahora más la anticipación mínima del contexto. Sin política guardada usa 60, igual
    que `BookingPolicyService`.
  - El conteo de horas libres por día usa el mismo cálculo.
  - La política de reserva acepta como anticipación 15, 30, 45 o 60 minutos. Cualquier otro valor responde 422
    `INVALID_MIN_NOTICE`.
  - El 0 (sin anticipación) se mantiene por compatibilidad con pruebas y datos existentes, pero las pantallas no lo
    ofrecen.
  - Prueba nueva `elCalendarioSoloOfreceHorasQueCumplenLaAntelacionMinima`: a las 09:00, la primera hora es 09:00
    con 0, 09:15 con 15 y 10:00 con 60; con 20 responde 422.
- Web:
  - Nuevo componente `app-booking-notice` con cuatro opciones excluyentes. Al guardar conserva el resto de la
    política.
  - Está en Negocio › Ajustes y plan (por sede) y en Profesional › Ajustes y plan (agenda independiente).
- App: Profesional › Ajustes y plan tiene el mismo selector para la agenda independiente. El calendario de reserva de
  la app se ajusta solo, porque usa la misma disponibilidad del servidor.
- Verificación:
  - Backend: 130/130.
  - Web: 33/33 y build.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` para iOS.
  - En local a las 17:39 (hora de Bogotá), Turno Ya Galerías ofrece hoy como primera hora las 18:45.
  - En el navegador, Pablo cambió su anticipación a 30 minutos y la volvió a 60.
  - Captura: `StyleMapFrontend/docs/design/anticipacion-minima.jpg`.

## Filas por grupo de servicios en los negocios (2026-12-13)

- Pedido de Alexander:
  - Que el negocio agrupe sus servicios en varias filas. Por ejemplo, Corte y Corte + Barba van en una fila y Corte +
    Tinte en otra.
  - Que cada cliente entre a la fila del servicio que elige.
  - Que el negocio vea de cada fila el estado, cuántos esperan, sus nombres y la espera promedio.
- Aclaración de Alexander: el profesional independiente mantiene una sola fila para todos sus servicios.
- Decisión: ADR-0021.
- Backend:
  - Migración V16:
    - `queue_line`: las filas se desactivan y no se borran.
    - `queue_line_service`: un servicio pertenece a una sola fila.
    - `queue_ticket.line_id`.
  - Al tomar turno, el cliente entra a la fila del primer servicio elegido que tenga grupo; si ninguno lo tiene,
    entra a la fila general. La posición se cuenta dentro de esa fila.
  - La hora aproximada se sigue calculando con toda la sede.
  - El tablero (`GET /branches/{id}/queue`) trae `lines` con el semáforo, cuántos esperan, sus nombres y la espera
    promedio de hoy.
  - La vista pública trae las mismas filas, pero sin nombres.
  - Los turnos traen `lineId` y `lineName`.
  - `PUT /branches/{id}/queue/lines` reemplaza la lista de filas. Exige `SCHEDULE_MANAGE`, queda auditado y valida
    con códigos estables:
    - `SERVICE_IN_TWO_LINES`
    - `LINE_WITHOUT_SERVICES`
    - `DUPLICATE_LINE`
    - `TOO_MANY_LINES`
    - `SERVICE_NOT_OFFERED`
    - `LINES_NOT_FOR_INDEPENDENT`
  - Si el negocio no define filas, todo sigue igual que antes, con una sola "Fila de hoy".
  - Si quedan turnos que entraron antes de organizar las filas, aparecen como "Sin fila asignada".
  - Datos demo: Turno Ya Galerías tiene las filas "Corte rapido" y "Corte y barba", porque esa sede ofrece esos dos
    servicios.
  - Prueba nueva: `elNegocioAgrupaServiciosEnFilasYCadaClienteEntraALaDeSuServicio`.
- Web:
  - En Negocio › Agenda y fila › Fila de hoy hay una tarjeta por fila: estado, cuántos esperan, espera promedio y la
    lista de nombres en orden.
  - El editor "Organizar filas por servicios" permite poner nombre a cada fila y marcar sus servicios. Un servicio
    ya usado en otra fila aparece deshabilitado.
  - La tabla de turnos muestra la fila de cada turno.
  - En "Llegar sin cita", el cliente ve las filas de la sede con su semáforo y espera promedio, y en su turno ve
    "posición N en la fila X".
- App: la pantalla de fila muestra las filas de la sede con su semáforo y espera promedio. La pantalla del turno
  dice en qué fila está. Organizar las filas solo se puede hacer desde la web (PARCIAL en la app).
- PENDIENTE: "llamar siguiente" por fila, para profesionales dedicados a una sola fila. Hoy se llama por orden de
  llegada entre todas las filas.
- Verificación:
  - Backend: 131/131.
  - Web: 34/34 y build.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` para iOS.
  - En local, tres clientes demo tomaron turno en Galerías:
    - Corte express → "Corte rapido", posición 1.
    - Corte y barba → "Corte y barba", posición 1.
    - Corte express → "Corte rapido", posición 2.
  - El panel del dueño mostró las tres filas con sus nombres. La vista pública mostró las filas sin nombres.
  - Capturas en `StyleMapFrontend/docs/design/`:
    - `filas-por-servicio-panel.jpg`
    - `filas-por-servicio-editor.jpg`
    - `filas-por-servicio-cliente.jpg`

## Código de llegada y métricas de atención (2026-12-13)

- Pedido de Alexander:
  - Al reservar o al entrar a la fila, el cliente recibe un código.
  - Al llegar, el profesional o el negocio acepta el servicio con ese código. El servicio queda en atención hasta
    que se cierra, y así se va vaciando la fila.
  - Con esos tiempos se arman métricas para el profesional y el negocio.
  - "Sin romper nada ni mover lo realizado."
- Decisión: ADR-0022.
- Backend:
  - Migración V17:
    - `check_in_code` en citas y turnos, generado por `sm_check_in_code()`. También quedaron con código los que ya
      existían.
    - `check_in_method`: CODE o MANUAL.
    - `service_started_at` y `service_finished_at` en las citas, tomados del historial para las ya atendidas.
  - `POST /api/v1/check-ins {code}` acepta la cita (`IN_PROGRESS`) o el turno llamado (`IN_SERVICE`). Usa los
    permisos de "Iniciar".
  - Errores:
    - `CHECK_IN_CODE_NOT_FOUND` (404): código ajeno o inexistente; queda auditado.
    - `TICKET_NOT_CALLED` (409): el código no salta la fila.
    - `INVALID_CHECK_IN_CODE` (422).
  - El código solo llega al cliente: el tablero y la agenda del personal no lo traen.
  - Métricas:
    - `GET /branches/{id}/service-metrics` exige `SCHEDULE_READ`.
    - `GET /me/service-metrics` devuelve las del profesional en todos sus contextos.
    - Miden atendidos, no se presentaron (y su %), cancelados, espera en fila, retraso de citas, duración real
      contra la planeada y % recibidos con código.
    - Se desglosan por servicio, por profesional y por día.
  - "Iniciar" sigue funcionando. En las pantallas se llama "Iniciar sin código" y queda registrado como MANUAL.
  - Prueba nueva: `elClienteRecibeUnCodigoYElProfesionalAceptaElServicioConEl`. Cubre:
    - El cliente ve su código y el personal no.
    - Un turno sin llamar responde 409.
    - Otro negocio recibe 404 y un formato inválido, 422.
    - Aceptar con el código, tanto en la fila como en una cita.
    - Las métricas de la sede y del profesional.
- Web:
  - "Recibir cliente con código" aparece en Negocio › Inicio y Agenda y fila, y en Profesional › Inicio y Agenda.
  - Métricas:
    - Negocio › Inicio muestra las de la sede elegida: indicadores, barras de atendidos por día, tabla por servicio y
      tabla por profesional, con periodo de 7, 30 o 90 días.
    - Profesional › Inicio muestra "Mis métricas de atención".
  - El cliente ve su código en Mis turnos y en la página de su turno de fila.
- App:
  - El cliente ve su código en Mis turnos y en su turno.
  - El profesional tiene en Inicio "Recibir cliente con código" y "Mis métricas" de los últimos 30 días.
  - Los botones dicen "Empezar sin código".
  - Las métricas del negocio en la app quedan PENDIENTE; hoy están en la web.
- Verificación:
  - Backend: 132/132.
  - Web: 35/35 y build.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` para iOS.
  - En local, en Turno Ya Galerías:
    - El dueño llamó el turno #1 y lo validó con su código en Negocio › Inicio. Quedó "en atención" con método CODE.
    - Al cerrarlo, las métricas mostraron 1 atendido, 100 % con código y Nico Barbero en la tabla.
    - Con la sesión del dueño, el turno no trae el código.
    - El cliente demo fila05 vio su código en Mis turnos.
  - Capturas en `StyleMapFrontend/docs/design/`:
    - `codigo-llegada-validar.jpg`
    - `metricas-sede.jpg`
    - `codigo-llegada-cliente.jpg`

## Íconos del menú de la app y fila cerrada por hoy (2026-12-13)

- Pedido de Alexander, con una captura del iPhone: el menú inferior de la app no tenía íconos.
- App:
  - Se agregaron íconos de trazo a Explorar, Mis turnos, Avisos, Profesional y Cuenta (`src/tabIcons.tsx`). Se
    dibujan con `react-native-svg`, que ya estaba instalado: no se agregó ninguna dependencia.
  - El texto siempre acompaña al ícono, y el ícono no se anuncia a los lectores de pantalla.
  - La barra sube de 60 a 68 de alto.
  - El fondo de la pestaña activa ahora respeta la forma de píldora; antes se veía como un rectángulo.
- Detalle que se vio en la misma captura: a las 21:00 las sedes salían como "fila llena por hoy · 0 en espera".
  - Backend: si ya terminó el horario de hoy y nadie espera, el semáforo responde CLOSED con "Cerrado por hoy: ya
    termino el horario de atencion.", en vez de FULL. Si todavía hay personas esperando, sigue saliendo "llena".
  - Web y app: la página de tomar turno muestra "Cerrado por hoy" y ofrece reservar con hora, en vez del formulario.
  - Prueba nueva: `despuesDelHorarioYSinNadieEsperandoLaFilaSaleCerradaPorHoyNoLlena`.
- Verificación:
  - Backend: 133/133.
  - Web: 35/35 y build.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` para iOS.
  - En local a las 21:10, Barberia A Centro respondió CLOSED "Cerrado por hoy". Turno Ya Galerías, con 5
    esperando, sigue en FULL.
  - Los íconos se revisaron en una maqueta HTML con los mismos trazos. No se probaron en un teléfono, porque desde
    aquí no puedo abrir la app en el iPhone.

## Especialidades del profesional: 15 opciones y máximo 5 (2026-12-14)

- Pedido de Alexander: aclarar el campo "Titular" y dejar una lista de unas 15 especialidades según lo más pedido
  en el mercado, de la que el profesional elige máximo 5. Decisión en ADR-0023.
- "Titular" ahora se llama "Título profesional" en la web, la app y el panel de profesionales gestionados. Tiene una
  ayuda corta y un ejemplo. El dato guardado no cambia.
- Backend:
  - Migración V18: la tabla `specialty` gana `position` y `description`. Se renombran los 12 nombres visibles y se
    agregan Alisados y keratina, Uñas acrílicas, en gel y nail art, y Micropigmentación. Ningún código se borra.
  - `GET /specialties` devuelve las 15 en orden de demanda, con su descripción.
  - Guardar un perfil con más de 5 responde 422 `TOO_MANY_SPECIALTIES`.
  - Pruebas: el catálogo tiene 15 y empieza por Corte de cabello; 6 especialidades se rechazan y 5 se aceptan.
- Web (perfil del profesional y Empezar) y app (Empezar y Mi perfil): contador n/5, y las demás opciones se
  desactivan al llegar a 5. En la app, Mi perfil ahora también permite cambiar las especialidades; antes solo se
  veían en la web.
- Datos existentes: las 19 especialidades guardadas se conservan; nadie tenía más de 3.
- Verificación:
  - Backend: 134/134.
  - Web: 35/35 y build.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` para iOS.
  - Navegador: con Pablo Barbero, al marcar la quinta se desactivan las otras 10. No se guardó el cambio.
  - Captura: `especialidades-maximo-5.jpg`.

## Solo se cobra la suscripción, con PSE, y el ícono de la pestaña (2026-12-14)

- Pedido de Alexander:
  - El medio de pago solo aparece al elegir o renovar un plan, en una página propia que lleva a PSE.
  - StyleMap no cobra ni recibe dinero de los servicios de profesionales o negocios. Ellos solo definen sus precios.
  - Falta el ícono de la pestaña del navegador.
- Decisión en ADR-0024.
- Backend:
  - Bandera `stylemap.payments.service-deposits-enabled`, en `false` por defecto.
  - Configurar un anticipo mayor a 0 o pagar un anticipo responde 409 `SERVICE_PAYMENTS_DISABLED`.
  - "Anticipos pendientes" vuelve vacío y los planes ya no listan "cobro de anticipos".
  - V19 quita "anticipos" del texto de 4 planes, solo si el texto seguía siendo el original.
  - No se borró nada: siguen guardados 2 pagos de anticipo y 3 porcentajes configurados. El reembolso automático
    al cancelar una cita que ya tenía anticipo sigue funcionando.
  - El seeder ya no configura anticipos de demo.
  - Las pruebas de anticipos que ya existían corren con la bandera encendida.
  - Prueba nueva: `businessesAndProfessionalsCannotChargeServicesButKeepTheirPrices`.
- Web:
  - Nueva página `/pagar-plan`: muestra el plan, su precio y lo que incluye, y pide los datos de PSE.
  - Se llega a ella desde "Cambiar a …" o "Renovar" en Ajustes y plan, y desde Empezar.
  - Se quitó "Tarjeta (simulada)". Los planes gratis se activan sin pasar por pago.
  - Se quitó: anticipo por sede, anticipo de la agenda independiente, pagos recibidos, reembolsos, y en el cliente
    "Anticipos pendientes" y "Mis pagos".
  - Ajustes y plan muestra solo los pagos de la suscripción.
  - Al volver del banco se abre Ajustes y plan (`?s=ajustes`, ahora también en la página del negocio).
- App: los textos de Ajustes y Empezar dicen que el plan se paga con PSE en la web y que StyleMap solo cobra la
  suscripción.
- Ícono de la pestaña:
  - Antes había un `favicon.svg` con la marca, pero el `favicon.ico` era el de la plantilla.
  - Se generaron, desde la misma marca, `favicon.ico` (16/32/48), `favicon-32.png`, `apple-touch-icon.png` y los
    íconos 192/512, más `manifest.webmanifest`.
  - nginx sirve el manifest como `application/manifest+json`.
- Verificación:
  - Backend: 135/135.
  - Web: 36/36 y build.
  - Móvil: `tsc`, `expo-doctor` 20/20 y `expo export` para iOS.
  - Navegador con dueno.c: Cambiar a Negocio Pro → página de pago → banco simulado. Se rechazó el pago para no
    cambiar el plan de demo. Volver abre Ajustes y plan.
  - Capturas: `pagina-pago-plan-pse.jpg` y `planes-negocio.jpg`. La de planes es de antes de V19; ahí los textos
    todavía decían "anticipos".

## Ver quién está en cada reserva y en cada fila (2026-12-14)

Pedido: que el profesional y el negocio sepan quién es el cliente de cada reserva y quiénes están en la fila, con una ventana al tocar la reserva o la fila.

- **Servidor (IMPLEMENTADO)**: el calendario privado del profesional (`GET /me/agenda`) trae en cada cita y turno de fila el `sourceId` (id de la cita o del turno) y el nombre del cliente en `reason` ("Cita: Corte · Ana Ruiz", "Turno de fila #4 · Ana Ruiz"). Es la vista privada del profesional: ningún negocio la ve. El detalle se pide con los endpoints que ya existían (`GET /appointments/{id}`, `GET /queue-tickets/{id}`), que solo responden a quien puede ver esa cita o ese turno. Sin migración.
- **Web (IMPLEMENTADO)**: nueva ventana `shared/client-dialog.ts` (`<dialog>` nativo, se cierra con Esc, con ✕ o tocando fuera). Muestra:
  - Cita: cliente, correo, cuándo, estado (y si se recibió con código), servicios con profesional, dónde (domicilio o lugar) y la nota del cliente.
  - Turno: cliente, número, fila, estado y posición, servicios, profesional, hora de llegada y hora aproximada.
  - Lista de la fila: quienes están esperando, llamados o en atención, agrupados por fila (en atención primero).
  - Dónde se abre: calendario del profesional (tocar una cita o turno), citas de la sede del negocio (nombre del cliente), fila del negocio ("Ver lista de clientes" y nombre de cada turno), fila del profesional en las sedes y su fila independiente ("Ver lista de la fila" y nombre).
- **App (IMPLEMENTADO)**: `src/clientSheet.tsx` (Modal) con la misma información, en la agenda del profesional, sus citas del día, su fila independiente y la fila de sus sedes.
- **Pruebas**: backend 135/135 (BookingIntegrationTests comprueba `sourceId` y el nombre en las 3 citas); web 38/38 (nuevo `client-dialog.spec.ts`) y build OK; app `tsc`, expo-doctor 20/20 y export iOS OK. En el navegador: lista de clientes de la fila y detalle de turno como dueño de Turno Ya, y detalle de cita desde el calendario como Pablo Barbero.

## La fila del día pasa a Agenda (2026-12-14)

Pedido: "Mi fila de hoy" estaba en Ajustes (Mi espacio independiente) y confundía; debe quedar en Agenda.

- **Web (IMPLEMENTADO)**: `independent-operations.ts` recibe `show`:
  - `place` va en Ajustes (dónde atiendo, con un aviso de que la fila se maneja en Agenda).
  - `queue` va en Agenda: el profesional independiente ve, en este orden, recibir con código, Mi fila de hoy, Fila de hoy en mis sedes y el calendario.
  - Cada modo pide solo sus datos.
  - "Fila de hoy en mis sedes" también salió de Inicio y quedó en Agenda, para que toda la operación del día esté en un solo lugar.
- **App (IMPLEMENTADO)**: Agenda muestra las citas de hoy, Mi fila de hoy y la fila de mis sedes, y debajo el calendario. "Clientes y reseñas" queda solo con las reseñas. Se ajustaron los textos del menú.
- **Pruebas**: web 40/40 (nuevo `independent-operations.spec.ts`) y build OK; app `tsc`, expo-doctor 20/20 y export iOS OK. En el navegador, como Pablo Barbero: la fila está en Agenda y ya no está en Ajustes. Sin cambios en el servidor.

## Menú del cliente ordenado (2026-12-14)

Pedido: un menú para el cliente parecido al del profesional. Las preferencias de avisos van en Ajustes, junto con los planes por si quiere volverse profesional o negocio. Las notificaciones leídas pasan a un historial. Los turnos se paginan de a 5, y los ya hechos o vencidos van a un historial de turnos.

- **Servidor (IMPLEMENTADO)**:
  - `GET /me/notifications` acepta `state` (ALL, UNREAD, READ) y `offset`, además de `limit`.
  - Responde `total`, la cantidad en ese filtro, para paginar. Por defecto se comporta igual que antes.
  - Sin migración.
  - NotificationsAndBillingIntegrationTests prueba que una leída sale de las nuevas, pasa a las leídas y que la paginación respeta el filtro.
- **Web (IMPLEMENTADO)**: `/cliente` es ahora el área del cliente (`features/client/client-area.ts`), con menú lateral como el del profesional y la sección en `?s=`. Las secciones, en este orden:
  1. Inicio: próxima cita con su código, fila de hoy y lo que falta por calificar.
  2. Mis turnos: próximas citas de a 5, fila de hoy y lista de espera.
  3. Historial: por calificar, y citas atendidas, canceladas o vencidas junto con turnos de fila cerrados, de a 5 y lo más reciente primero. Una cita confirmada cuya hora ya pasó cuenta como «Vencida».
  4. Favoritos.
  5. Notificaciones: pestañas «Nuevas» y «Leídas (historial)», de a 5 y paginadas en el servidor. El menú muestra el contador de sin leer.
  6. Ajustes y planes: cómo recibir los avisos, y los planes para profesionales y para negocios con «Quiero ser profesional» y «Registrar mi negocio».

  Componentes nuevos: `shared/pager.ts`, `notification-inbox.ts` y `notification-prefs.ts`. La campana lleva a quien reserva a `/cliente?s=notificaciones`. Las cuentas de negocio, que no tienen área de cliente, siguen en `/notificaciones` (nuevas, leídas y preferencias). `/cliente` ya no muestra la agenda de trabajo del profesional, que está en Profesional › Agenda.
- **App (IMPLEMENTADO)**:
  - Mis turnos tiene «Próximos» (de a 5) e «Historial» (de a 5).
  - Avisos tiene «Nuevos» y «Leídos (historial)», de a 5 y paginados en el servidor.
  - Mi cuenta tiene Ajustes (interruptores por tipo y canal) y Planes (profesional o negocio, con precios).
  - Nuevo `Pager` en `ui.tsx`.
- **Pruebas**: backend 135/135; web 42/42 (specs nuevos o reescritos para la bandeja, las preferencias, los turnos paginados y el historial) y build OK; app `tsc`, expo-doctor 20/20 y export iOS OK. En el navegador, como Camila Cliente: Inicio, Historial (3 entradas: 2 vencidas y 1 completada), Notificaciones (8 nuevas) y Ajustes y planes.

## Agenda y fila del negocio ordenada, listas de 5, avisos en Ajustes y datos de contacto (2026-12-14)

Pedido:
- Ordenar «Agenda y fila» del negocio como la vista del profesional.
- Mismo orden y estilo en las pantallas.
- Todas las listas de 5 en 5 con paginación.
- Los avisos en Ajustes también para profesional y negocio.
- Capturar teléfono, dirección y correo alterno. El correo principal no cambia porque está ligado a la cuenta.

**Servidor (IMPLEMENTADO)**
- `V20__contact_details.sql` agrega `address` y `alt_email` a `user_profile`. `phone` ya existía.
- `GET` y `PUT /me/contact` (`ContactService`):
  - Solo para la propia persona.
  - El correo de la cuenta se devuelve, pero se ignora si llega en el cuerpo.
  - Códigos de error: INVALID_PHONE, INVALID_EMAIL, ADDRESS_TOO_LONG y ALT_EMAIL_SAME_AS_LOGIN.
  - Vaciar un campo lo borra.
  - La auditoría (CONTACT_DETAILS_UPDATED) registra qué campos tienen valor, nunca los valores.
- Prueba nueva: `ContactDetailsIntegrationTests`.

**Web (IMPLEMENTADO)**
- Agenda y fila del negocio:
  - Arriba se elige la sede una sola vez (por defecto la primera) y vale para la fila, las citas del día y la agenda de sede. Cada panel recibe `branch` y oculta su propio selector.
  - Las tarjetas van en el mismo orden que la vista del profesional: recibir con código, fila de hoy, citas del día y agenda semanal.
  - Inicio ya no repite las citas ni la fila; trae un enlace a Agenda y fila.
  - El formulario de «Nuevo negocio» queda detrás de un botón «+ Nuevo negocio».
  - La sección del negocio se refleja en `?s=`.
- Listas de 5 con `shared/pager.ts`. Si la lista se achica, vuelve a la última página. Aplica en:
  - Citas del día y turnos de la fila.
  - Jornadas, bloqueos y ausencias.
  - Equipo, catálogo, profesionales gestionados y reseñas.
  - Pagos de la suscripción, en negocio y profesional.
  - Fila en sedes y fila independiente del profesional.
  - Disponibilidad independiente, historial de atenciones y detalle del vínculo.
  - Experiencia laboral y sus solicitudes.
  - Moderación, suscripciones y eventos fallidos de la plataforma.
- Avisos:
  - Ajustes del profesional y del negocio incluyen «Mis datos de contacto» y «Cómo quieres recibir tus avisos».
  - El negocio tiene una sección «Notificaciones» con nuevas y leídas.
  - La campana lleva a la cuenta de negocio a `/negocio?s=notificaciones`.
  - El cliente tiene «Mis datos de contacto» en Ajustes y planes.
- Nuevo componente `shared/contact-details.ts`: correo de la cuenta de solo lectura, teléfono, dirección y correo alterno.

**App (IMPLEMENTADO)**
- `src/accountSettings.tsx` contiene ContactEditor y NotificationSettings.
- Mi cuenta muestra datos de contacto, avisos y planes.
- Profesional › Ajustes muestra datos de contacto, avisos y plan.
- Listas de 5 en el profesional: reseñas (paginadas en el servidor), negocios, citas de hoy, mi fila y la fila de mis sedes.
- La administración completa del negocio sigue en la web. La app no tiene pantallas de negocio.

**Pruebas**
- Backend 136/136.
- Web 44/44 (nuevos `contact-details.spec.ts` y `pager.spec.ts`) y build OK.
- App: `tsc`, expo-doctor 20/20 y export iOS OK.
- En el navegador, como dueño de Turno Ya:
  - Agenda y fila con una sola sede y las tarjetas en orden.
  - Ajustes con datos de contacto: guardé un teléfono de prueba y luego lo borré de la base local.
  - La campana abre Notificaciones del negocio.

## Calendario de la sede para el negocio, campos alineados e historial paginado (2026-12-14)

Pedido (probado con Barbería A):
- En el negocio no aparecía el calendario. Deben verse el de la sede y el de cada profesional contratado, según la agenda que cada uno tiene definida.
- Alinear los campos, que estaban pegados y sin orden, y mantener un mismo orden de campos.
- El historial también debe tener paginación.

**Servidor (IMPLEMENTADO)**
- `GET /branches/{branchId}/agenda?from&to` (`AgendaService.branchAgenda`) devuelve el calendario semanal de UNA sede, por cada profesional activo en ella:
  - Jornadas y disponibilidad.
  - Disponibilidad puntual, bloqueos y ausencias.
  - Citas y turnos, con `sourceId` para abrir el cliente.
  - Cierres de la sede, sin profesional.
- Pide permiso SCHEDULE_READ sobre la sede. Nunca incluye la agenda del profesional en otros negocios ni en su espacio independiente.
- `BookingIntegrationTests` comprueba lo siguiente:
  - El dueño ve la cita de su sede y al profesional.
  - No aparece nada de Negocio B ni del espacio independiente.
  - Otro negocio y un cliente reciben error.

**Web (IMPLEMENTADO)**
- `AgendaCalendar` acepta `branch`. Con sede muestra «Toda la sede» y una pestaña por profesional. Los cierres se ven en todas las pestañas.
- Agenda y fila del negocio incluye la tarjeta «Calendario de la sede», entre Citas del día y «Jornadas, bloqueos y cierres». El calendario se recarga al agregar o quitar una jornada.
- Clase global `.fields` en `styles.css` para que los formularios se vean igual:
  - Columnas parejas, con la etiqueta arriba y la ayuda debajo.
  - Las casillas van en su propia fila y los botones al final.
  - Las opciones de casilla van en columnas.
- Se aplica en:
  - Fila de hoy, jornadas y bloqueos, nueva sede, catálogo, invitar al equipo y cuentas corporativas.
  - Datos de contacto: correo de la cuenta junto al alterno, y luego teléfono y dirección (también en la app).
  - Perfil profesional, con las especialidades en columnas.
  - Disponibilidad y servicios independientes.
  - Pedir verificación.
- El paginador se ve siempre que haya registros («Página 1 de 1») y solo se oculta con la lista vacía. Así Mi historial y las listas cortas muestran la paginación.
- Se paginó «Negocios donde trabajo».

**App (IMPLEMENTADO)**
- El Pager también se ve con una sola página.
- Datos de contacto con el mismo orden que la web.
- El calendario de la sede para el negocio es solo web, porque la app no tiene pantallas de negocio.

**Pruebas**
- Backend: 136/136.
- Web: 45/45 (nuevo `agenda-calendar.spec.ts`) y build OK.
- App: `tsc` OK.
- En el navegador:
  - Como dueña de Barbería A: el calendario muestra la jornada de Pablo Barbero de lunes a sábado de 7:00 a 11:00, y los formularios de fila y jornadas están alineados.
  - Como Pablo: el perfil muestra las especialidades en columnas, y Mi historial muestra «Página 1 de 1».

## Fase 11 — Preproductivo (2026-12-14)
Pedido de Alexander: salir a un ambiente preproductivo con el subdominio `stylemap.inserticsas.com`, Android con
distribución interna y Expo Go para las pruebas de negocios, profesionales y clientes. Arquitectura: una VM Oracle Cloud
Always Free (Ampere A1 ARM64, Ubuntu 24.04, Bogotá) con `deploy/compose.prod.yaml` y Caddy; correo con Brevo SMTP;
pagos PSE con Wompi sandbox; push con Expo Push Service. Guía: `StyleMapBackend/docs/despliegue-preproductivo.md`.

**Habeas Data (Ley 1581 de 2012) — IMPLEMENTADO**
- Backend: migración V21 `user_data_consent` (versión de la política, fecha UTC, canal WEB/MOBILE e IP). Una fila por
  aceptación; nunca se borra.
- `POST /auth/register` exige `acceptPrivacyPolicy: true` (si falta: 400 `PRIVACY_CONSENT_REQUIRED`) y guarda la
  versión vigente (`stylemap.legal.policy-version`, por defecto `2026-12-14`). Si el correo ya existía no se guarda
  nada nuevo y la respuesta sigue igual (sin enumeración).
- `GET /public/legal`: versión vigente, responsable y correo de contacto (`PRIVACY_*`).
- Cuentas anteriores: no se bloquean; quedan sin autorización y pueden aceptarla con `POST /me/privacy-consent`
  (`GET /me/privacy-consent` dice si está al día).
- Web: casilla sin marcar en el registro con enlaces a `/privacidad` y `/terminos`; las dos páginas son un borrador con
  el aviso «Borrador pendiente de revisión legal» (responsable, finalidades, derechos del titular, canal de contacto
  configurable y proveedores que pueden alojar datos fuera de Colombia). Enlaces también en el pie de página.
- App: la misma casilla y enlaces (abren las páginas web), y enlaces en Mi cuenta.
- PENDIENTE: pedir la autorización al activar una cuenta corporativa (`/activar`) y un aviso para que las cuentas
  anteriores acepten la política.

**Pagos PSE con Wompi sandbox — IMPLEMENTADO**
- `PAYMENTS_PROVIDER=simulated|wompi` (por defecto `simulated`; el banco simulado local no cambia).
- `WompiPaymentGateway`: bancos de `GET /pse/financial_institutions`; tokens de aceptación de `GET /merchants/info`
  (con respaldo al endpoint anterior); `POST /transactions` con firma de integridad
  SHA256(referencia + centavos + moneda + secreto); espera la URL del banco (`async_payment_url`) y redirige allí.
  La referencia es el id del pago y el retorno es `https://DOMINIO/pagos/resultado/<id>`.
- Webhook público `POST /api/v1/payments/webhooks/wompi`: valida el checksum del evento (propiedades +
  timestamp + secreto de eventos), es idempotente y no aprueba si el valor no coincide (queda en auditoría).
- Respaldo: `POST /payments/{id}/check` consulta el estado a Wompi. El job de vencimiento consulta antes de vencer,
  y una aprobación tardía de un pago ya vencido se aplica igual (no queda cobrado algo sin entregar).
- El pagador acepta el reglamento y la autorización de datos de Wompi (`acceptProviderTerms`) y da su celular.
  `GET /public/payments/info` le dice a la web y a la app qué pedir.
- Solo se cobra la suscripción del plan (ADR-0024). Wompi no permite reembolsos PSE por API: quedan como fallidos
  para gestión manual (los anticipos siguen apagados).
- Web: el formulario de pago muestra los bancos del proveedor, el celular y la casilla de términos de Wompi; lleva a la
  página del banco y vuelve a `/pagos/resultado/:id`, que consulta el estado (también sin sesión explica cómo verlo).
- App: nueva pantalla `/pagar-plan` (planes de profesional y de un negocio recién creado). Abre el banco en el
  navegador y, al volver a la app, consulta el resultado. Con el banco simulado se aprueba o rechaza en la app.

**Push con Expo — IMPLEMENTADO**
- Backend: migración V22 `device_push_token`; `POST /me/push-tokens` y `DELETE /me/push-tokens?token=`.
  `PUSH_PROVIDER=none|expo`. El worker del outbox envía los push pendientes en lotes de hasta 100 a
  `https://exp.host/--/api/v2/push/send`, borra los tokens con `DeviceNotRegistered` y marca SKIPPED (`NO_DEVICE`) a
  quien no tiene teléfono registrado. Nuevas plantillas push para turno llamado o cancelado, citas canceladas,
  reprogramadas o reasignadas, adelanto ofrecido, cupo en lista de espera y resultado de pagos.
- App: `expo-notifications` y `expo-device` (con `npx expo install`). Pide permiso después de iniciar sesión, registra
  el token y lo borra al cerrar sesión. Al tocar un aviso abre su pantalla (o la pestaña Avisos). En Expo Go (Android,
  SDK 53+) no hay push remoto: el registro se omite en silencio. Para la APK se necesita Firebase (`google-services.json`
  y llave FCM V1 en EAS).

**EAS — IMPLEMENTADO (sin ejecutar `eas build` ni `eas login`)**
- `mobile/eas.json` con perfiles `development`, `preview` (APK, distribución interna, canal `preview`,
  `EXPO_PUBLIC_API_URL=https://stylemap.inserticsas.com`) y `production`.
- `expo-updates` con `runtimeVersion` por versión de SDK (compatible con Expo Go) y `app.config.js` que toma el
  `projectId` de EAS y `google-services.json` si existen. Comandos `npm run build:apk` y `npm run update:preview`.

**Despliegue — IMPLEMENTADO (sin desplegar)**
- `deploy/setup-vm.sh`: actualizaciones automáticas, Docker y Compose, puertos 80/443 en el iptables de Oracle
  (persistente), swap de 2 GB, zona horaria de Bogotá, usuario `stylemap` en el grupo docker, SSH solo con llave y
  fail2ban.
- `deploy/deploy.sh`: `git pull` de ambos repos, `docker compose up -d --build --wait`, prueba de humo de
  `/actuator/health` (red interna) y de `https://$DOMAIN`, y programa el respaldo diario.
- `deploy/backup.sh`: retención de 14 días y copia opcional con rclone (`BACKUP_REMOTE`).
- `.env.prod.example` y `compose.prod.yaml` con dominio, Brevo, Wompi, push y Habeas Data.
- Imágenes base verificadas con variante `linux/arm64` (temurin 25 jdk/jre-alpine, node 24-alpine,
  nginx 1.29-alpine, postgres 18-alpine, caddy 2-alpine).
- nginx pasa el `X-Forwarded-Proto` real que envía Caddy.
- Aviso al arrancar con `PAYMENTS_PROVIDER=simulated` fuera de local (cualquiera podría aprobar su propio pago).

**Pruebas**
- Backend: 139/139 (nuevas: `PreproductionIntegrationTests`, con Wompi y Expo simulados por un servidor HTTP local).
- Web: 49/49 y build OK (nuevas: `register.spec.ts`, `payment-result.spec.ts` y el caso Wompi de `plan-checkout.spec.ts`).
- App: `tsc` sin errores, `expo-doctor` 20/20 y `expo export --platform android` OK.
- Imágenes de backend y web construidas para `linux/arm64` con `docker buildx` (emulación) sin errores.

**Puesta en marcha (2026-12-15)**
- Publicado en `https://stylemap.inserticsas.com` (Oracle Cloud A1 ARM64, Bogotá; DNS en Cloudflare "solo DNS";
  certificado de Let's Encrypt). Correo por Brevo y PSE con Wompi sandbox activos.
- Corregido: el `HEALTHCHECK` de la imagen y la prueba de humo de `deploy.sh` miraban el puerto 8080, pero en
  producción `/actuator` está en `MANAGEMENT_PORT` (8081); y la prueba de humo fallaba por `grep -q` con `pipefail`.
- Corregido: con Wompi el evento de pago aprobado puede llegar antes de que el pago quede guardado (el banco de prueba
  aprueba en segundos) y se perdía. Nuevo job cada minuto (`reconcilePending`) que consulta a Wompi los pagos PSE
  pendientes de más de 1 minuto y aplica la respuesta final; el webhook deja una línea en el log por evento.
- Prueba de punta a punta en el ambiente publicado con una cuenta y un negocio de prueba: aprobado, rechazado y
  webhook con firma válida.

**QR y enlace corto por sede (2026-12-16)**
- Cada sede tiene un enlace corto único `https://stylemap.inserticsas.com/s/<enlace>` (migración V23: columna `slug`
  con índice único; se llena para las sedes existentes y se genera al crear la sede a partir del nombre del negocio y
  de la sede, sin tildes y con sufijo `-2`, `-3`… si ya existe). El negocio lo puede cambiar (`PATCH /branches/{id}`
  con `slug`): se valida formato, palabras reservadas y que no lo use otra sede (`BRANCH_SLUG_INVALID`,
  `BRANCH_SLUG_RESERVED`, `BRANCH_SLUG_TAKEN`).
- Público y sin cuenta: `GET /api/v1/public/branch-links/{enlace}` (enlace → sede activa) y
  `GET /api/v1/public/app-links` (enlace de descarga de la app Android, de la variable `PUBLIC_ANDROID_APP_URL`; vacía
  por defecto).
- Web: ruta `/s/:enlace` que muestra la ficha de la sede sin cambiar la dirección; con `?accion=turno` va directo a la
  fila de hoy. En Mis negocios › Perfil › Sedes, botón «Mi QR» por sede: edición del enlace, copiar enlace, QR de
  reservas y QR de fila (generados en el navegador con la librería `qrcode`, sin servicios externos), descarga en PNG y
  afiche para imprimir en carta o media carta con logo, nombre de la sede, QR, enlace y el texto «Reserva o toma tu
  turno aquí» / «Escanea para tomar tu turno». La ficha de la sede muestra «Descarga la app» solo en Android y solo si
  `PUBLIC_ANDROID_APP_URL` tiene valor.
- App: «Mis enlaces y QR» en Mi cuenta para cuentas de negocio (QR de reservas y de fila de cada sede y botón
  Compartir) y «Mi enlace y QR» del perfil público en el inicio del profesional. El enlace `stylemap://s/<enlace>`
  abre la sede (y la fila con `?accion=turno`). Los enlaces `https://` del QR abren la web; abrirlos directo en la
  app (App Links de Android) queda para cuando exista la app publicada.
- Pruebas: backend con `BranchShortLinksIntegrationTests` (generación, colisión, resolución pública, edición validada
  y acceso cruzado); web con `branch-qr.spec.ts`; app con `tsc`, `expo-doctor` y `expo export --platform android`.

**Editar y cerrar sedes (2026-12-16)**
- El negocio edita su sede desde Mis negocios › Perfil › Sedes › «Editar»: nombre, dirección, ciudad, teléfono o
  WhatsApp, ubicación en el mapa (latitud y longitud), cita con hora, fila y reservas en línea. Mismas validaciones
  que al crearla (`ADDRESS_REQUIRED`, `CITY_REQUIRED`, `INVALID_PHONE`, `INVALID_LOCATION`). El horario sigue en
  Agenda y el enlace corto en «Mi QR». La sede no tiene fotos propias todavía (se usa el logo del negocio).
- Estados de la sede (migración V24): **Abierta**, **Cerrada temporalmente** (fecha de reapertura y motivo opcionales)
  y **Cerrada definitivamente**. Una sede no abierta no sale en Explorar ni en búsquedas, no recibe reservas ni turnos
  de fila y las agendas de sus profesionales no ofrecen franjas en ella. Su ficha (`/sede/<id>`) y su enlace corto
  (`/s/<enlace>`) muestran «Cerrada temporalmente, reabre el …» o «Esta sede ya no está disponible»; el enlace queda
  reservado.
- Antes de cerrar se muestran las citas futuras y los turnos activos de la sede y se pide confirmación. Las citas y
  turnos **no se cancelan solos**; el negocio puede avisar a esos clientes (bandeja, correo y push según sus
  preferencias; un aviso por cliente y por cierre). Cerrar definitivamente pide escribir el nombre de la sede y
  conserva el historial; solo Plataforma la reabre (Plataforma › Sedes cerradas). Reabrir una sede cerrada
  temporalmente es un clic y vuelve a contar en el límite de sedes del plan.
- Al llegar la fecha de reapertura la sede **no se abre sola**: un job cada hora le recuerda al dueño y a los
  administradores (`BRANCH_REOPEN_DUE`).
- API: `PATCH /branches/{id}` (campos nuevos), `GET /branches/{id}/closure-impact`, `POST /branches/{id}/close`,
  `POST /branches/{id}/reopen`, `POST /branches/{id}/closure-notice`, `GET /platform/branches/closed`; la ficha pública
  devuelve `status`, `reopensOn`, `closureReason` y `phone`. Cerrar, reabrir y avisar exigen administrar el negocio.
- App: «Mis sedes» en Mi cuenta (cuentas de negocio) para editar los datos básicos, cerrar, reabrir y avisar; la ficha
  de la sede muestra el aviso de cierre y el teléfono.
- Pruebas: backend con `BookingIntegrationTests.BranchClosure` (reservas y franjas bloqueadas, citas intactas, aviso
  sin duplicados, reapertura, cierre definitivo solo reabierto por Plataforma, recordatorio sin reapertura automática,
  edición validada y acceso cruzado); web con `branch-editor.spec.ts`.

## Nueva página principal, preguntas frecuentes y punto de estado (2026-12-16)
Pedido de Alexander: mejorar la presentación de la página principal (referencias: WeiBook y vookly.app, sin copiar su
marca ni sus textos), una sección para recibir consultas y asesorar a negocios, profesionales y clientes, y un punto
discreto que le diga si el sistema está en línea. Aprobó la propuesta visual antes de pasarla al código.

- **Web (IMPLEMENTADO)**: `features/home/home.ts` reescrita: portada con ejemplo ilustrativo de agenda, fila y código
  de llegada; buscador que lleva a `/explorar?q=` (Explorar ahora lee `q` y busca de una vez); tarjetas para clientes,
  profesionales y negocios; pasos del cliente; funciones; bloque de planes desde $0; y `#ayuda` con preguntas
  frecuentes por pestañas y asesoría por WhatsApp (`wa.me`) y por el correo que publica `GET /public/legal`.
  Los textos y el número están en `shared/support.ts` (`SUPPORT_WHATSAPP = 573156041224`, el de Insertic mientras
  tanto). El recuadro técnico "Estado del sistema" salió de la portada.
- **Pie de página (IMPLEMENTADO)**: en todas las páginas, banda azul noche con columnas (Producto, Para ti, Legal) y
  un punto de 8 px: verde si `/api/v1/system/info` responde, rojo si falla, gris mientras consulta. Se revisa en
  cada cambio de página, sin temporizadores. El router baja a los `#anclas` (`anchorScrolling`).
- **App (IMPLEMENTADO)**: pantalla `/ayuda` (`HelpScreen`) con WhatsApp, correo y las mismas preguntas por pestaña
  (`src/support.ts`, copia de los textos de la web). Se abre desde Mi cuenta, con o sin sesión.
- **Pruebas**: web 58/58 y build OK (`home.spec.ts` reescrito: WhatsApp y correo, pestañas, buscador; `app.spec.ts`:
  punto verde y rojo). Aviso de presupuesto de estilos de la portada (6,6 kB sobre 4 kB de aviso; el error es 8 kB).
  App: `tsc` y expo-doctor 20/20. Revisada en el navegador a 1366 px y 375 px sin desbordes.
- PENDIENTE: número de WhatsApp propio de StyleMap y horario de atención.

## Los botones para gente nueva llevan a crear cuenta (2026-12-16)
Pedido de Alexander: «Registrar mi negocio», «Soy profesional», «Crear mi perfil» y los del pie de página llevaban a
Ingresar; deben llevar directo al registro.
- **Web (IMPLEMENTADO)**: `authGuard` lee `data.authPage`; `/empezar` tiene `authPage: 'registro'`, así que sin sesión
  manda a `/registro?volver=/empezar` (tras crear la cuenta sigue a «¿Cómo planeas usar StyleMap?»). Las demás áreas
  siguen mandando a Ingresar. Prueba nueva `auth.guard.spec.ts`.
- **App (IMPLEMENTADO)**: `/registro` y `/cuenta?modo=registro` abren Mi cuenta en «Crear cuenta»; Empezar sin sesión
  ofrece «Crear cuenta».
- Pruebas: web 60/60 y build OK; app `tsc` y expo-doctor 20/20.

## Prueba piloto de 60 días: términos aparte, re-aceptación y reportes de fallas (2026-12-16)
Pedido de Alexander: abrir una etapa de prueba piloto de 60 días; que quien se registre sepa y acepte que es una prueba
piloto, aparte de la autorización de datos; y que cualquier cliente, profesional o negocio pueda compartir su experiencia
o reportar fallas por los canales oficiales, incluida una opción dentro de la web y la app que la plataforma revise.
Aviso dado: ningún texto garantiza cero riesgo legal. Los términos limitan la responsabilidad sin renunciar a derechos
irrenunciables (Ley 1480 de 2011, Ley 1581 de 2012) y deben pasar por revisión de un abogado antes de abrir a más gente.
- **Backend (IMPLEMENTADO)**: migración V25 agrega `document` (`PRIVACY` | `PILOT_TERMS`) a `user_data_consent`; cada
  aceptación guarda versión, fecha UTC, canal e IP y nunca se borra. Configuración `stylemap.legal.pilot.*`
  (`PILOT_ENABLED` por defecto true, `PILOT_TERMS_VERSION` 2026-12-16, `PILOT_START_DATE` 2026-12-16, `PILOT_DAYS` 60;
  fin calculado 2027-02-14). `POST /auth/register` exige `acceptPilotTerms: true` mientras el piloto esté activo
  (400 `PILOT_TERMS_REQUIRED`). `GET /public/legal` incluye `pilot`. Nuevos `GET/POST /me/legal-consents` (estado de
  ambos documentos y aceptación de lo pendiente, sin duplicar filas). Cambiar `PILOT_TERMS_VERSION` obliga a todos a
  aceptar de nuevo.
- **Comentarios y fallas (IMPLEMENTADO)**: migración V26 `feedback_report` (tipo BUG/SUGGESTION/EXPERIENCE/OTHER,
  mensaje, página, canal, versión de la app, estado OPEN/IN_REVIEW/FIXED/DISMISSED, nota de la plataforma).
  `POST/GET /me/feedback` (máximo 20 por día, 429 `TOO_MANY_FEEDBACK`); `GET /platform/feedback?status=` y
  `PUT /platform/feedback/{id}` solo con PLATFORM_ADMIN (los demás reciben 404). Módulo `co.stylemap.feedback`.
- **Web (IMPLEMENTADO)**: página `/prueba-piloto` (borrador para revisión legal: gratuidad, pagos de prueba, fallas
  y cambios, posible pérdida de datos de prueba, canales de reporte, límite de responsabilidad, terminación, aceptación
  y SIC); segunda casilla sin marcar en el registro; aviso «Antes de seguir» para cuentas con algo pendiente (o
  «Salir»); franja «Prueba piloto» arriba con enlaces a los términos y a reportar; `/comentarios` para enviar y ver el
  estado; Plataforma › «Comentarios y fallas» para marcar en revisión, corregido o cerrado con nota.
- **App (IMPLEMENTADO)**: casilla del piloto en Crear cuenta, el mismo aviso de aceptación (modal), franja «Prueba
  piloto» en cada pantalla, «Reportar una falla o sugerencia» en Mi cuenta (`/comentarios`, envía la versión de la
  app). La bandeja de la plataforma es solo web (PARCIAL).
- Pruebas: backend `PreproductionIntegrationTests.pilotTermsAreAcceptedApartAndOlderAccountsMustAcceptThem` y
  `FeedbackIntegrationTests`; web `register.spec.ts` (piloto) y `feedback-page.spec.ts`; app `tsc` y
  `expo export --platform android`.
