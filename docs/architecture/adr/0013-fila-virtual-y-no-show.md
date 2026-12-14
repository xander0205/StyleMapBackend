# ADR-0013 — Fila virtual, no-show con liberación parcial y lista de espera

- Estado: Aceptado (2026-12-10), implementado en la Fase 6
- Relacionado: ADR-0003, ADR-0011, ADR-0012

## Decisión

1. **Un turno de fila no es una cita.** Tablas propias: `queue` (una por sede/contexto), `queue_service_strategy`,
   `queue_ticket`, `queue_ticket_service` y `queue_event` (append-only por trigger). La agenda publicada, las
   jornadas, las citas y los turnos siguen siendo conceptos separados.
2. **Un solo motor, dos estrategias.** `PER_PROFESSIONAL` fija el turno a un profesional al entrar (elegido por el
   cliente si la sede lo permite, o la fila con menor espera estimada). `SHARED` lo deja sin fijar y se asigna al
   llamarlo. La estrategia la decide la sede y puede cambiar por servicio; el cliente nunca la elige.
3. **ETA dinámica** (`EtaPlanner`, función pura): simula el día en orden de fila (prioridad legítima, llegada,
   número) sobre las ventanas libres reales del profesional en ese contexto (disponibilidad ∩ jornada − bloqueos −
   ausencias − cierres − citas − turno en curso). Cada turno toma el hueco más temprano donde cabe completo. Se
   recalcula ante tomar turno, llamar, iniciar, finalizar, retraso, prioridad, reasignación, cancelación, no-show y
   tiempo liberado por citas. Se muestra como rango (`etaFrom`–`etaTo`) y con aviso de que no es garantía.
4. **Llamar al siguiente que cabe.** "Llamar siguiente" toma el primer turno que le corresponde al profesional y
   cuyo servicio completo cabe antes de su siguiente compromiso; si uno posterior cabe y el primero no, se adelanta y
   queda el motivo. Un índice único impide que un profesional tenga dos turnos llamados/en atención a la vez, y la
   fila se bloquea (`SELECT … FOR UPDATE`) para numerar y llamar sin carreras.
5. **Los turnos ocupan agenda.** Un turno llamado o en atención aparece como tiempo comprometido del profesional en
   ese contexto (`BookedTime` ahora tiene dos fuentes: citas y turnos), así no se ofrecen citas encima.
6. **No-show.** Tolerancia y quién puede declararlo (personal siempre; profesional si la sede lo habilita) son
   configurables por contexto, tanto en citas (`booking_policy`) como en la fila. En citas, el no-show conserva la
   cita y su historial y **solo libera el tiempo aprovechable**: desde ahora (redondeado a 5 min) hasta el fin del bloque.
7. **Tiempo liberado** (`TimeReleased`, evento de dominio): cancelaciones, reprogramaciones, no-show y turnos
   terminados antes de tiempo publican el hueco. Tras el commit, con la agenda real:
   - se ofrece adelantar la siguiente cita del profesional si su bloque completo cabe (`APPOINTMENT_ADVANCE_OFFERED`);
   - si no, se avisa a la primera persona de la lista de espera a la que le sirve (`WAITLIST_SLOT_AVAILABLE`);
   - se recalcula la ETA de la fila.
   Nada se mueve sin que el cliente lo pida: solo se notifica.
8. **Notificaciones sin spam.** Eventos en outbox con `dedup_key`: turno creado, aproximación (una sola vez, según
   `approach_positions`), llamado, cambio material de ETA (≥ `eta_change_notify_minutes`), no-show, fin. El envío
   real llega en la Fase 8.
9. **Privacidad.** Todo se calcula y se lee dentro del contexto de la sede. Otro negocio recibe 404 (auditado). El
   cliente ve su turno sin datos de otros clientes; el profesional solo ve los turnos que puede atender en esa sede.

## Consecuencias
- Turnos de días anteriores que quedaron en espera se cierran (con historial) al abrir la fila del día siguiente.
- Pendiente: recursos compartidos (sillas/cabinas), notificaciones reales, vista web del profesional para operar la fila.
