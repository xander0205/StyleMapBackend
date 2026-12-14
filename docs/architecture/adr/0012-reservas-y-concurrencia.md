# ADR-0012 — Reservas, concurrencia e idempotencia

- Estado: Aceptado (2026-12-10), implementado en la Fase 5
- Relacionado: ADR-0003, ADR-0004, ADR-0011

## Contexto

Una reserva debe ser imposible de duplicar aunque dos clientes pulsen "Confirmar" a la vez, aunque la red
reintente la petición y aunque el mismo profesional atienda en varios negocios (reglas no negociables de
agenda: no hay exclusión global por profesional).

## Decisión

1. **Cita + ítems.** `appointment` guarda el contexto operativo, el cliente y el estado. Cada servicio es un
   `appointment_item` con su propio periodo (`tstzrange`, incluye buffers), profesional, precio y modo de
   asignación. Varios servicios de una cita se encadenan **en secuencia, con el mismo profesional y sin huecos**.
2. **La base de datos es la última barrera.** `ex_item_no_double_booking` es un `EXCLUDE USING gist
   (operating_context_id WITH =, professional_user_id WITH =, period WITH &&) WHERE (occupies)`. Dos reservas
   del mismo profesional en el MISMO contexto que se cruzan son imposibles; en contextos distintos son válidas
   (solo generan una advertencia privada en "Mi agenda"). La violación (SQLSTATE 23P01) se traduce en 409 `SLOT_TAKEN`.
3. **Revalidación transaccional.** Antes de insertar se recalculan las ventanas libres del profesional en el
   contexto (disponibilidad ∩ jornada − bloqueos − ausencias − cierres − citas) y el bloque completo debe caber.
4. **Idempotencia.** Crear, cancelar y reprogramar exigen `Idempotency-Key` (428 si falta). La clave se guarda
   con el hash del cuerpo y la respuesta durante 24 h: el mismo cuerpo devuelve la misma respuesta; otro cuerpo
   con la misma clave da 422 `IDEMPOTENCY_KEY_REUSED`.
5. **Retención (`HELD`).** Opcional (`hold=true`): ocupa la franja `hold_minutes` (política del contexto). Las
   retenciones vencidas se expiran en línea antes de cada reserva y por un job cada 60 s, con historial.
6. **Estados centralizados.** `AppointmentStatus` define las transiciones válidas; cada cambio usa control
   optimista (`version`), deja fila en `appointment_status_history` (append-only por trigger), auditoría y
   evento en `outbox_event` (las notificaciones se envían en la Fase 8). Cancelaciones, vencimientos y
   reprogramaciones liberan la agenda (`occupies=false`). La reprogramación crea una cita nueva con
   `rescheduled_from_id` y deja la original como `RESCHEDULED`.
7. **Asignación automática explicable.** Si el cliente elige "cualquiera", se toma el profesional libre con
   menos minutos reservados ese día **en ese contexto**, luego por nombre y luego por id. La razón queda guardada
   en el ítem. Nunca se usa información de otros negocios.
8. **Política por contexto** (`booking_policy`): antelación mínima, límite de cancelación/reprogramación del
   cliente y minutos de retención. La sede (con `SCHEDULE_MANAGE`) puede cancelar siempre, con motivo.
9. **Privacidad.** Una cita la ven el cliente, el personal de esa sede (o el dueño del espacio independiente) y
   el profesional asignado. Cualquier otro recibe 404 y la denegación se audita. El correo del cliente solo se
   muestra al personal.

## Consecuencias

- La garantía anti doble reserva no depende de bloqueos en la aplicación ni de una sola instancia.
- NO_SHOW mantiene la franja ocupada; la liberación parcial y la fila virtual llegan en la Fase 6.
- Pendiente: reserva hecha por el personal en nombre de un cliente, profesionales distintos por ítem.
