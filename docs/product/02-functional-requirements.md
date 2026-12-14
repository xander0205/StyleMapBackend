# 02 — Requisitos funcionales y reglas de negocio

## 1. Organizaciones y negocios

- Una organización puede tener varias marcas; cada marca puede tener varios negocios/sedes.
- Un negocio independiente puede operar sin organización matriz.
- Cada sede configura zona horaria, dirección, servicios, recursos, horarios, políticas y modalidades de atención.
- Los datos empresariales deben estar aislados por tenant.

## 2. Catálogo

- Categorías y servicios configurables.
- Duración estimada, precio, moneda COP por defecto, descripción, imágenes, requisitos, buffers y recursos requeridos.
- Precio puede variar por sede, profesional, horario, promoción o segmento, con reglas explícitas.
- Los servicios de una misma reserva se ejecutan secuencialmente por defecto.
- El sistema debe calcular duración total y disponibilidad compuesta.

## 3. Asignación

- Manual: cliente elige profesional o administrador asigna.
- Automática: sistema selecciona profesional elegible según especialidad, sede, disponibilidad contextual, carga y reglas de negocio.
- La asignación automática debe ser explicable y determinista ante iguales condiciones.
- La elegibilidad no debe consultar agendas privadas de otros negocios.

## 4. Agendas y calendarios

Distinguir obligatoriamente:
- Jornada/turno laboral: franja de trabajo acordada en un negocio.
- Disponibilidad publicada: franja ofrecida a clientes en un contexto.
- Reserva confirmada: compromiso aceptado.
- Bloqueo: intervalo no reservable dentro de un contexto.
- Ausencia: excepción de disponibilidad del contexto.
- Turno de fila: posición en una cola; no equivale necesariamente a cita con hora fija.

Reglas:
- El negocio administra sus jornadas y turnos dentro de su propio contexto.
- El profesional puede tener jornadas superpuestas en negocios distintos; esto es válido y no genera bloqueo global.
- Ejemplo válido: Negocio A 07:00–11:00 y Negocio B 10:00–17:00.
- No crear constraint de exclusión global por `professional_id`.
- La prevención de solapamientos aplica por contexto, profesional asignado dentro del contexto, sede y recursos realmente compartidos.
- No compartir automáticamente bloqueos, reservas, clientes, precios ni disponibilidad entre contextos.
- El profesional puede tener un calendario privado consolidado propio; los negocios no acceden a él.
- Una jornada laboral no se convierte automáticamente en disponibilidad pública.
- El profesional decide qué disponibilidad independiente publicar.
- No impedir automáticamente una reserva independiente por existir una reserva en otro contexto. Se puede mostrar advertencia privada al profesional, sin revelar al negocio información externa ni bloquear por defecto.
- El sistema no debe garantizar disponibilidad global real cuando existen contextos aislados; debe explicarlo en UX/políticas.

## 5. Reservas

Estados sugeridos:
`DRAFT`, `HELD`, `PENDING_CONFIRMATION`, `CONFIRMED`, `CHECKED_IN`, `IN_PROGRESS`, `COMPLETED`, `CANCELLED_BY_CUSTOMER`, `CANCELLED_BY_BUSINESS`, `CANCELLED_BY_PROFESSIONAL`, `NO_SHOW`, `EXPIRED`, `RESCHEDULED`.

- Transiciones válidas centralizadas en dominio.
- Guardar historial de estado, actor, fecha, motivo y contexto.
- Confirmación transaccional: revalidar disponibilidad y persistir sin doble reserva.
- Idempotencia para creación/cancelación/pago.
- Retener temporalmente slots durante checkout cuando aplique.
- No eliminar registros históricos.
- Cancelaciones y reprogramaciones notifican a afectados.
- Política de cancelación configurable por sede/servicio.

## 6. Reputación

- Reseña global del profesional.
- Reseña contextual del profesional dentro del negocio/sede cuando aplique.
- Reseña del negocio/sede.
- Solo permitir reseña vinculada a una atención válida y completada, salvo una política explícita diferente.
- Moderación, respuesta del negocio y reporte de reseñas.
- Agregados calculados sin exponer datos privados.

## 7. Administración de agenda

Roles autorizados según alcance:
- Abrir/cerrar agenda de sede.
- Cerrar agenda de profesional dentro de ese negocio.
- Crear bloqueos por mantenimiento, eventos o contingencias.
- Cancelar/reprogramar/reasignar citas.
- Gestionar retrasos, fila y lista de espera.
- Activar/desactivar reservas online.
- Cambiar jornadas y reglas.
- Registrar no-show.
- Notificar a clientes afectados.
- Toda acción registra actor, timestamp, motivo, estado anterior/nuevo y resultado de notificación.

El administrador de negocio nunca puede cerrar ni modificar agenda independiente o agenda de otro negocio.

El profesional puede solicitar cancelaciones; el administrador puede aprobar/ejecutar según política. Los permisos deben ser configurables y auditables.

## 8. Turnos inteligentes

Cada negocio/sede puede habilitar:
- Cita con hora.
- Turno/fila inteligente.
- Ambas modalidades.

Dos estrategias de cola, configurables por sede/servicio:
- Fila por profesional: el cliente escoge profesional y entra a su fila.
- Fila compartida: el cliente solicita servicio y el sistema asigna al primer profesional elegible según reglas.

La plataforma debe soportar ambas sin duplicar lógica de dominio.

## 9. Planes y monetización

- `plan`, `plan_feature`, `subscription`, `subscription_history`, `subscription_usage`.
- Entitlements verificables en backend.
- El frontend refleja permisos, pero el backend es autoridad.
- Períodos de gracia y estados de suscripción.
- Cliente no paga por funcionalidades esenciales.
- Límites por plan: sedes, profesionales, reservas, campañas, reportes, canales de notificación, etc.
