# 07 — Contratos API y experiencia frontend

## 1. Convenciones API

- REST JSON bajo `/api/v1`.
- OpenAPI como contrato.
- UUID/ULID para identificadores públicos.
- Paginación consistente.
- Filtros explícitos y ordenamiento allowlisted.
- Fechas ISO-8601; timestamps UTC y zona IANA explícita en datos de sede.
- Errores con código estable, mensaje seguro, `traceId` y errores de validación.
- Idempotency-Key para operaciones críticas.
- ETag/versionado optimista donde aplique.
- Nunca exponer entidades JPA directamente.

## 2. Recursos de referencia

- `/auth`, `/users`, `/profiles`
- `/organizations`, `/brands`, `/businesses`, `/branches`
- `/professionals`, `/professional-services`, `/memberships`
- `/service-categories`, `/services`, `/branch-services`
- `/contexts`, `/schedules`, `/availability`, `/schedule-blocks`
- `/appointments`, `/appointment-items`, `/appointment-cancellations`
- `/queues`, `/queue-tickets`, `/waitlist`
- `/attendance-events`
- `/reviews`, `/favorites`, `/follows`
- `/plans`, `/subscriptions`, `/payments`, `/refunds`
- `/notifications`, `/notification-preferences`
- `/reports`, `/audit`

Estos recursos son guía; Claude debe diseñar endpoints consistentes con casos de uso y documentarlos.

## 3. Ejemplos de comandos de dominio

`CreateAppointmentCommand`:
- customerId derivado del token, no confiado del body;
- operatingContextId;
- branchId;
- serviceItems ordenados;
- professionalId opcional;
- startAt;
- timezone;
- payment intent opcional;
- idempotencyKey.

`JoinQueueCommand`:
- customerId derivado del token;
- operatingContextId;
- branchId;
- serviceIds;
- preferredProfessionalId opcional;
- strategy obtenida de configuración de sede, no elegida libremente por el cliente;
- idempotencyKey.

## 4. Pantallas web mínimas

Público:
- landing;
- buscador/listado;
- detalle de negocio/sede;
- perfil profesional;
- ficha de servicio.

Cliente:
- registro/login;
- reservas;
- turno en vivo;
- historial;
- favoritos;
- notificaciones;
- perfil/preferencias.

Profesional:
- perfil/portafolio;
- agenda contextual;
- vista privada consolidada propia;
- reservas y solicitudes;
- turnos y atención;
- disponibilidad independiente.

Negocio:
- onboarding;
- dashboard;
- sedes;
- catálogo/precios;
- profesionales/equipo;
- jornadas/agendas;
- citas;
- fila inteligente;
- clientes del negocio;
- reportes;
- suscripción/plan;
- configuración/políticas.

Organización:
- marcas/sedes;
- miembros;
- reportes consolidados;
- permisos.

Plataforma:
- tenants;
- planes;
- moderación;
- auditoría;
- soporte y configuración global.

## 5. UX

- Español Colombia (`es-CO`) inicial; arquitectura i18n.
- COP inicial.
- Accesibilidad WCAG 2.2 AA como objetivo.
- Estados loading/empty/error/success.
- Confirmaciones para acciones destructivas.
- No mostrar disponibilidad falsa ni ETA exacta garantizada.
- No revelar en pantallas de negocio conflictos o datos de contextos externos.
- Diseño responsive, navegación clara por rol y contexto activo.
