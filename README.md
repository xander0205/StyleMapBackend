# StyleMap Backend

API REST de StyleMap: Java 25, Spring Boot 4.2, PostgreSQL 18, Flyway, OpenAPI. Monolito modular hexagonal.

## Estado
| Área | Estado |
|---|---|
| Fundación: seguridad deny-by-default, CORS allowlist, errores RFC 9457 con `code`/`traceId`, request-id, logs ECS, health/readiness | IMPLEMENTADO |
| Migración V1: `audit_log` (append-only por trigger), `outbox_event`, `idempotency_record`, `btree_gist` | IMPLEMENTADO |
| `GET /api/v1/system/info` (público) | IMPLEMENTADO |
| Identidad: registro anti-enumeración, login, JWT 10 min, refresh rotatorio con detección de reutilización, logout, rate limiting | IMPLEMENTADO (Fase 2) |
| Control de acceso por alcance (plataforma, organización, negocio, sede) con 404 ante acceso cruzado y auditoría de denegaciones | IMPLEMENTADO (Fase 2) |
| Organizaciones, marcas, negocios, sedes (con If-Match/ETag), equipo de sede, contextos operativos y espacio independiente | IMPLEMENTADO (Fase 2) |
| Datos demo locales (perfil local + DEMO_SEED) | IMPLEMENTADO, solo local |
| Aviso por correo de intento de registro con correo existente | PARCIAL: queda en outbox, se envía en Fase 8 |
| Perfil profesional global (una identidad), 12 especialidades, portafolio (solo https), perfil público opcional | IMPLEMENTADO (Fase 3) |
| Vínculos negocio-profesional (invitar sin revelar si el correo existe, aceptar, rechazar, dejar, terminar) y asignación a sedes; cada negocio ve solo su vínculo | IMPLEMENTADO (Fase 3) |
| Catálogo por negocio (categorías, servicios con If-Match), oferta por sede y servicios por profesional; precio efectivo profesional > sede > base; catálogo público por sede | IMPLEMENTADO (Fase 3) |
| Servicios del espacio independiente (privados del profesional, visibles en su perfil público) | IMPLEMENTADO (Fase 3) |
| Reglas de precio por horario/promoción (service_price_rule) y requisitos de servicio (service_requirement) | PENDIENTE |
| Subida de imágenes de portafolio a almacenamiento propio (hoy solo URL https) | PENDIENTE |
| Agenda por contexto: jornadas, disponibilidad publicada (semanal y puntual), bloqueos, ausencias y cierres; solapes rechazados solo dentro del mismo contexto (ADR-0011) | IMPLEMENTADO (Fase 4) |
| Vista consolidada privada del profesional con advertencias de cruce entre contextos (no bloquean) | IMPLEMENTADO (Fase 4) |
| Franjas públicas por sede y por espacio independiente; varios servicios en secuencia; descuentan citas | IMPLEMENTADO (Fases 4–5) |
| Jornadas que cruzan medianoche, recursos compartidos, feriados automáticos | PENDIENTE |
| Reservas: revalidación transaccional, anti doble reserva por contexto en BD, Idempotency-Key, retención con vencimiento, servicios secuenciales, asignación automática explicable (ADR-0012) | IMPLEMENTADO (Fase 5) |
| Cancelación con política por contexto, reprogramación, llegada/inicio/fin/no-show, reasignación por la sede, historial append-only, auditoría y eventos en outbox | IMPLEMENTADO (Fase 5) |
| Fila virtual por sede: estrategias PER_PROFESSIONAL y SHARED (por sede y por servicio) con un solo motor, ETA dinámica en rango, llamar al siguiente que cabe, retraso, prioridad con motivo, reasignación, pausa/cierre (ADR-0013) | IMPLEMENTADO (Fase 6) |
| No-show con tolerancia configurable y liberación parcial del tiempo aprovechable; oferta de adelanto de la siguiente cita; lista de espera con aviso | IMPLEMENTADO (Fase 6) |
| Marketplace: búsqueda de sedes (texto, ciudad, calificación, radio, orden permitido, distancia) y de profesionales con perfil público; ficha pública de sede y perfil público con reputación global y por sede (ADR-0014) | IMPLEMENTADO (Fase 7) |
| Reseñas verificadas (solo atenciones completadas, 90 días, una por objetivo), respuestas de sede y profesional, reportes y moderación de plataforma sin borrar; favoritos y profesionales seguidos | IMPLEMENTADO (Fase 7) |
| Editar/retirar reseña propia, reacciones, aviso al cliente de la respuesta, mapa embebido | PENDIENTE |
| Notificaciones: worker del outbox idempotente con reintentos y dead-letter, bandeja in-app, correo (Mailpit local), plantillas versionadas, preferencias, recordatorios; push/SMS/WhatsApp sin proveedor (se registran como no enviados) (ADR-0015) | IMPLEMENTADO (Fase 8) |
| Planes y entitlements en BD (límites de sedes/profesionales, funciones), suscripción con gracia y vuelta al plan Gratis; precios de planes pagos sin definir (los configura la plataforma) | IMPLEMENTADO (Fase 8) |
| Pagos por adaptador con pasarela simulada: cambio de plan, anticipos por sede, reembolsos manuales y automáticos, idempotentes | MOCK (Fase 8: falta elegir proveedor real) |
| Planes por tipo (negocio Free/Basic/Pro/Enterprise, profesional Free/Basic/Pro) editables por la plataforma; suscripción independiente de cada negocio y profesional; anticipos de la agenda independiente; perfil destacado (ADR-0016) | IMPLEMENTADO (ajuste previo a Fase 9) |
| Reservar o tomar turno desde el perfil del profesional: agendas por espacio (independiente y cada sede), franjas a domicilio / en su lugar, dirección del lugar solo para quien reservó, fila propia del independiente por día y sin horas ocupadas en otra agenda (ADR-0017, V12) | IMPLEMENTADO (ajuste previo a Fase 9) |
| Aviso al cliente de citas y turnos cruzados entre negocios y profesionales: reconfirmación antes de reservar o entrar a la fila (`GET /me/schedule-conflicts`), aviso al reservar y aviso previo 30 min antes (configurable); nunca cancela (V13) | IMPLEMENTADO (ajuste Fase 9) |
| Fase 9: servicios y precio/duración propios de cada profesional para el panel del negocio (`GET /business-professionals/{id}/services`) y sedes con fila del profesional (`GET /me/queue-branches`); la app móvil usa los contratos existentes con `X-Client-Type: mobile` (ADR-0018) | IMPLEMENTADO (Fase 9) |
| Fase 10: métricas cerradas en el puerto público y servidas por un puerto interno (`MANAGEMENT_PORT`), métricas de outbox/citas/filas, cabeceras de seguridad, guardia que impide arrancar un entorno real con datos demo o cookies sin Secure, IP real tras proxy, índices para los jobs (V14), prueba de carga (`perf/`), plantilla de despliegue con HTTPS y respaldos (`deploy/`) (ADR-0019) | IMPLEMENTADO (Fase 10, sin desplegar) |
| Pago PSE con elección de banco y banco simulado local; vencimiento de pagos sin respuesta | MOCK (falta proveedor PSE real y su webhook) |
| Experiencia laboral verificada: solicitud del profesional, verificación y reseña del negocio, visibilidad elegida por el profesional | IMPLEMENTADO (ajuste previo a Fase 9) |
| Perfil gestionado por el negocio para cuentas con correo corporativo (activación por enlace, sin plan ni agenda propios) | IMPLEMENTADO (ajuste previo a Fase 9) |
| Cupones, proveedor real de pagos y push, SMS/WhatsApp, facturación electrónica, prorrateo | PENDIENTE |
| Reserva hecha por el personal en nombre de un cliente; profesionales distintos por servicio; recursos compartidos | PENDIENTE |

## Ejecutar
Todo el stack desde `C:\StyleMap` con `.\up.ps1` (ver README del workspace). Solo este servicio:
```powershell
docker build -t stylemap-backend:local .
```
Pruebas (Testcontainers, requiere Docker): `C:\StyleMap\test.ps1 -Only backend`.

## Endpoints locales
- Health: http://localhost:8085/actuator/health
- OpenAPI: http://localhost:8085/v3/api-docs · Swagger UI: http://localhost:8085/swagger-ui.html

## Variables de entorno
Ver `.env.example`. Producción: `deploy/.env.prod.example` (`MANAGEMENT_PORT`, `API_DOCS_ENABLED`, `MAIL_USERNAME`/`MAIL_PASSWORD`,
`PAYMENTS_PROVIDER` + `WOMPI_*`, `PUSH_PROVIDER`, `PUBLIC_WEB_URL`, `PRIVACY_*`,
`MAIL_SMTP_AUTH`, `MAIL_STARTTLS`, `FORWARD_HEADERS_STRATEGY`).

## Despliegue y operación
- **Preproductivo (Fase 11): guía paso a paso en [`docs/despliegue-preproductivo.md`](docs/despliegue-preproductivo.md)**
  (Oracle Cloud ARM64 en Bogotá, `stylemap.inserticsas.com`, Brevo, Wompi sandbox, push con Expo, APK interna).
- `deploy/setup-vm.sh` (prepara la VM una vez), `deploy/deploy.sh` (actualiza, publica y prueba), `deploy/backup.sh`
  (respaldo diario con retención de 14 días y copia opcional con rclone).
- `deploy/compose.prod.yaml` + `Caddyfile`: HTTPS automático. Variables en `deploy/.env.prod.example`.
- Prueba de carga local de solo lectura: `node perf/load-test.mjs` (variables API, USERS, SECONDS).

## Documentación
Entrega completa: `docs/documentacion-final.md`. Además `docs/product`, `docs/architecture` (incluye `technology-decisions.md`, `c4.md`, `adr/`).
