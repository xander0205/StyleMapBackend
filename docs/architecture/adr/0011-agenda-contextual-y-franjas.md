# ADR-0011 — Modelo de agenda contextual y cálculo de franjas

- Estado: Aceptado (2026-12-10), implementado en la Fase 4
- Relacionado: ADR-0003 (contextos sin exclusión global), docs 02 §4, 03 §4, 05

## Decisión
- Seis tablas separadas, todas colgando de `operating_context`: `work_shift` (jornada, solo sedes),
  `availability_rule` (disponibilidad publicada semanal), `availability_extra` (disponibilidad puntual),
  `schedule_block` (bloqueo), `professional_time_off` (ausencia) y `schedule_closure` (cierre del contexto).
  No se mezclan en una tabla "evento": cada concepto del dominio tiene su propia semántica.
- Reglas semanales en minutos del día (0–1440) en la zona IANA del contexto, con vigencia `[valid_from, valid_to]`.
  Intervalos concretos como `tstzrange` semiabierto en UTC.
- Exclusión de solapes con `EXCLUDE USING gist` **compuesta** por `(operating_context_id, professional_user_id, ...)`
  en jornadas, disponibilidad semanal y disponibilidad puntual. Nunca por profesional solo: A 07–11 y B 10–17 son válidos.
- Franjas públicas por contexto:
  - Sede: `(disponibilidad publicada ∩ jornada) − bloqueos − ausencias − cierres`. Una jornada sin disponibilidad
    no publica nada; una disponibilidad fuera de jornada tampoco.
  - Espacio independiente: `disponibilidad publicada − bloqueos − ausencias`. No tiene jornadas ni cierres.
  - Paso de 15 minutos alineado al reloj; cada franja exige `buffer previo + duración efectiva + buffer posterior`
    libres; nunca se ofrecen franjas en el pasado; ventana pública de 90 días.
  - Las reservas (Fase 5) restarán sus intervalos dentro del mismo contexto. La búsqueda no garantiza el cupo.
- Vista consolidada privada `GET /me/agenda`: recorre explícitamente los contextos del propio usuario (sedes con vínculo
  ACTIVO y asignación activa, más su espacio independiente) y calcula advertencias de cruce entre contextos
  (jornada en sedes, disponibilidad en el espacio propio). Las advertencias no bloquean ni se exponen a negocios.
- La agenda de sede la administra el negocio (`SCHEDULE_READ`/`SCHEDULE_MANAGE` sobre la sede); el profesional no la
  edita. Sin permiso: 404 auditado. El espacio independiente solo lo opera su dueño.
- La API serializa fechas con el offset de la zona del contexto (`2026-12-14T08:00:00-05:00`), no en UTC.

## Consecuencias
- PENDIENTE: jornadas que cruzan medianoche, recursos compartidos (`resource`, `resource_assignment`), feriados
  nacionales automáticos, aviso al cliente cuando un bloqueo afecte una reserva (Fase 5/8).
- Pruebas: `SchedulingIntegrationTests` (superposición entre contextos, no filtración, acceso cruzado, jornada ≠
  disponibilidad, bloqueos/ausencias/cierres que no cruzan de contexto, vista privada) y `TimelineTest`.
