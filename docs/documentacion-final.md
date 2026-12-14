# StyleMap — Documentación de entrega (Fases 1 a 10)

Fecha: 2026-12-12. Este documento resume qué es StyleMap, cómo está construido, qué hace cada fase y qué falta para
salir a producción. Es igual en los dos repositorios (`StyleMapBackend/docs` y `StyleMapFrontend/docs`). El detalle de
cada ajuste está en `bitacora-de-fases.md` y las decisiones técnicas en `architecture/adr/` (ADR-0001 a ADR-0019).

Estados usados: **IMPLEMENTADO** (funciona de punta a punta y tiene pruebas), **PARCIAL**, **MOCK** (simulado en local
por falta de proveedor) y **PENDIENTE**.

---

## 1. Qué es StyleMap

Un marketplace de belleza para Colombia (es-CO, pesos colombianos, hora de Bogotá). Hay cuatro tipos de usuario:
- **Clientes:** buscan sedes y profesionales, reservan citas, entran a filas virtuales, pagan anticipos y dejan
  reseñas.
- **Negocios:** barberías, salones y spas con una o varias sedes, su equipo, catálogo, agenda, fila del día, plan y
  pagos.
- **Profesionales:** un solo perfil global. Pueden trabajar en varios negocios y además tener su propia agenda
  independiente (a domicilio o en su lugar) con su fila, sus servicios, su plan y su historial laboral verificado.
- **Plataforma:** moderación de reseñas, planes y precios, y estado de las notificaciones.

Reglas de fondo que se respetan en todo el sistema:
- Cada negocio solo ve su propio contexto. Fuera de alcance, la respuesta es 404 y queda auditada.
- La agenda privada de un profesional nunca la ve un negocio.
- Nada histórico se borra: se oculta, se cancela o se versiona.
- El dinero se guarda como NUMERIC con su moneda y las horas en UTC. Los secretos llegan por variables de entorno.

## 2. Arquitectura

| Pieza | Tecnología | Dónde |
|---|---|---|
| API | Spring Boot 4.2, Java 25, monolito modular | `StyleMapBackend` |
| Base de datos | PostgreSQL 18, migraciones Flyway V1 a V14 | contenedor `postgres` |
| Web | Angular 22 (signals), servida por nginx que reenvía `/api` | `StyleMapFrontend/web` |
| App móvil | Expo SDK 58, React Native 0.88, Expo Router, sesión en SecureStore | `StyleMapFrontend/mobile` |
| Correo local | Mailpit | contenedor `mailpit` |
| Orquestación local | Docker Compose y scripts PowerShell | `C:\StyleMap` |

Módulos del backend (`co.stylemap.*`):
- identity, tenancy, accesscontrol, organizations
- professionals, catalog, scheduling, booking, queue, attendance
- marketplace, reviews, notifications, billing, payments
- reporting, platformadmin, audit, system, shared

La seguridad usa JWT de 10 minutos en memoria y un refresh de 30 días. En la web el refresh va en una cookie HttpOnly
SameSite=Strict; en la app va en SecureStore y rota en cada uso. La política es deny-by-default por alcance. Las
notificaciones salen por un outbox transaccional con un worker idempotente. Más detalle en
`architecture/04-architecture-and-stack.md` y `architecture/c4.md`.

## 3. Fases

### Fase 1 — Fundaciones: IMPLEMENTADO
- Estructura de los dos repositorios y Docker Compose local.
- Errores con código estable (ProblemDetail), auditoría que solo agrega registros, outbox y CORS por lista.
- Scripts `up`, `down`, `status`, `logs`, `test` y `reset-db`.

### Fase 2 — Identidad y multitenancy: IMPLEMENTADO
- Registro, ingreso, rotación de refresh con detección de reutilización, y límite de 10 intentos cada 5 minutos.
- Roles por alcance: plataforma, organización, negocio y sede.
- Activación de cuentas corporativas por enlace de un solo uso.

### Fase 3 — Profesionales y catálogo: IMPLEMENTADO
- Perfil profesional global y vínculos con negocios por invitación.
- Catálogo por negocio con precio y duración por sede y por profesional. El precio efectivo es el del profesional,
  si no el de la sede, si no el base.
- Espacio independiente del profesional y perfiles gestionados por el negocio con correo corporativo.

### Fase 4 — Agenda: IMPLEMENTADO
- Jornadas, disponibilidad publicada, bloqueos, ausencias y cierres por contexto.
- Modalidad por franja en la agenda independiente: a domicilio, en su lugar o ambas.

### Fase 5 — Reservas: IMPLEMENTADO
- Citas con varios servicios en secuencia y asignación elegida o automática.
- Índice de exclusión contra la doble reserva e Idempotency-Key.
- Políticas de cancelación e historial de estados.
- Al cliente no se le ofrece una hora en la que el profesional ya está ocupado en otra de sus agendas.

### Fase 6 — Fila virtual: IMPLEMENTADO
- Fila por sede (por profesional o compartida) y fila propia del independiente.
- Hora aproximada en rango, llamar al siguiente que cabe, no-show con tolerancia, lista de espera y oferta de adelanto.

### Fase 7 — Marketplace y reputación: IMPLEMENTADO
- Búsqueda de sedes y profesionales por texto, ciudad, calificación y distancia (con ubicación voluntaria).
- Fichas y perfiles públicos.
- Reseñas verificadas con respuesta, reportes y moderación que oculta sin borrar.
- Favoritos y profesionales seguidos.

### Fase 8 — Notificaciones y facturación
- **IMPLEMENTADO:**
  - Bandeja en la app con campana de no leídas, plantillas es-CO, preferencias por tipo y canal, recordatorio 24 h
    antes, reintentos y dead-letter que la plataforma puede reencolar.
  - Planes por tipo (negocio Free, Basic, Pro y Enterprise; profesional Free, Basic y Pro) con límites y funciones
    editables por la plataforma.
  - Anticipos, reembolsos y experiencia laboral verificada.
- **MOCK:**
  - Correo con Mailpit en local. Con SMTP real basta configurar las variables.
  - Pagos PSE y tarjeta con un banco simulado. Los pagos sin respuesta vencen a los 30 minutos.
- **PENDIENTE:**
  - Proveedor real de pagos, push, SMS y WhatsApp. Push queda registrado como no enviado.
  - Precios comerciales definitivos. Los actuales son de prueba y configurables.

### Fase 9 — Paneles web y app móvil
- **IMPLEMENTADO:**
  - Web completa para cliente, profesional, negocio y plataforma, incluidos "Servicios y precios" por profesional y la
    "Fila de hoy en mis sedes".
  - App móvil para cliente y profesional, con sesión guardada y avisos que abren su pantalla.
  - Aviso de citas y turnos cruzados del cliente: se reconfirma al reservar, se avisa al confirmar y 30 minutos
    antes. Nunca se cancela nada automáticamente.
- **PENDIENTE:**
  - Pago de anticipos desde la app (se hace en la web).
  - Panel de negocio en el teléfono.
  - Push nativo.
  - Pruebas de interfaz móviles y prueba en un teléfono físico.

### Fase 10 — Endurecimiento y despliegue: IMPLEMENTADO (sin desplegar)
- **Seguridad:**
  - Las métricas ya no son visibles en el puerto público. Antes, cualquier usuario con sesión podía leerlas.
  - Cabeceras de seguridad en la API y CSP estricta en la web.
  - La IP real del cliente se toma solo de proxies internos.
  - Guardia que impide arrancar un entorno real con datos demo o con cookies sin Secure.
- **Observabilidad:**
  - Métricas del outbox (pendientes, atascados y muertos, y antigüedad del pendiente más viejo), citas de las
    próximas 24 horas y turnos activos, sin datos personales.
  - Logs JSON con un request id por petición.
- **Rendimiento:**
  - Índices para los jobs que corren cada minuto (migración V14).
  - Prueba de carga `perf/load-test.mjs`. En local, con 20 conexiones durante 20 segundos: 442 peticiones por segundo,
    p95 entre 62 y 120 ms y 0 errores.
- **Despliegue:**
  - Plantilla `deploy/compose.prod.yaml` con HTTPS automático (Caddy), `.env.prod.example` sin secretos y respaldos
    con `deploy/backup.sh` y `backup.ps1`.
  - CI con auditoría de dependencias y validación de la plantilla.
  - Detalle en ADR-0019.

## 4. Cómo correrlo y probarlo
- Levantar: `C:\StyleMap\up.ps1`. Web en http://localhost:4280 y correos en http://localhost:8025.
- Paso a paso con todas las cuentas demo y la app móvil: `guia-de-pruebas-local.md`.
- Pruebas automáticas: `C:\StyleMap\test.ps1`. El backend corre en Docker porque el equipo no tiene JDK 25.

| Verificación final (2026-12-12) | Resultado |
|---|---|
| Backend `mvnw verify` (Testcontainers) | 122/122 |
| Web `ng test` y `ng build` | 29/29 y build OK |
| Móvil `tsc --noEmit`, `expo-doctor` | sin errores, 20/20 |
| Móvil `npm run smoke:api` contra la API local | 12/12 |
| Entorno Docker local (`up.ps1`) | todo en verde, migración V14 aplicada |

## 5. Para salir a producción (decisiones del dueño)
1. **Nube y dominio.** La plantilla funciona en cualquier servidor con Docker. Si se prefiere una base administrada,
   basta cambiar `DB_URL`.
2. **Proveedor de correo** (SMTP con usuario y clave), de **pagos** (PSE y tarjeta real) y de **push**. Hoy cada uno
   tiene un adaptador y un simulador local.
3. **Precios comerciales** de los planes, desde Plataforma > Planes.
4. **Respaldos:** programar `deploy/backup.sh` a diario, guardar copias fuera del servidor y probar una restauración.
5. **Monitoreo:** conectar un colector a las métricas del puerto interno y alertar si el outbox tiene eventos muertos
   o atascados.
6. **App móvil:** publicarla en las tiendas con EAS Build. Requiere cuentas de desarrollador de Apple y Google.
7. **Revisión legal:** términos, tratamiento de datos (Ley 1581 de 2012) y política de reseñas.

Nada de esto se ha contratado, publicado ni desplegado.

## 6. Riesgos conocidos
- Bloqueos, ausencias y cierres no se sincronizan entre las agendas del profesional. Es una decisión de privacidad; las
  citas y turnos sí se cruzan para no ofrecer horas ocupadas.
- Hay 3 alertas moderadas de `minimatch` en herramientas de Expo. Corregirlas obliga a bajar de versión `expo`, y no
  afectan la app publicada.
- El límite de intentos de ingreso vive en memoria. Con varias instancias del backend habría que llevarlo a la base de
  datos o a Redis.
