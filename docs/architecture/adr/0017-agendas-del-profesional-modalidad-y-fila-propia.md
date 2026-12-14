# ADR-0017 — Reservar o tomar turno desde el perfil del profesional: una agenda por espacio, modalidad y fila propia

Estado: aceptado (2026-12-11). Complementa ADR-0011, ADR-0012 y ADR-0013.

## Contexto
El dueño del producto pidió que el cliente, desde el perfil público de un profesional, pueda reservar una cita o tomar
un turno eligiendo **la agenda**: "Independiente" (si el profesional atiende por su cuenta) o cada negocio donde tiene
jornada. Lo reservado por un negocio queda a cargo de ese negocio (su sede, su jornada, sus servicios y precios); lo
reservado como independiente queda en la agenda propia y no afecta el vínculo laboral. Además:
- El independiente tiene su propia fila del día, que abre y cierra para atender en su lugar.
- Atiende a domicilio, en su lugar o ambos, y **elige qué horas son a domicilio y cuáles en su lugar**. La dirección de
  su lugar solo se muestra a quien reservó; a domicilio, el cliente escribe su dirección.
- A un cliente nunca se le ofrece una hora en la que el profesional ya tiene una cita o un turno en otra de sus agendas.
  Las agendas no se mezclan: bloqueos, ausencias y cierres de un negocio siguen sin afectar a los demás contextos.

## Decisión
1. `GET /public/professionals/{id}/agendas` lista las agendas reservables: el espacio independiente (si tiene servicios
   y disponibilidad publicada o la fila abierta), con sus modalidades y la zona de domicilios, y cada sede con vínculo y
   asignación activos. La pestaña de un negocio lleva a `/reservar/{sede}?profesional=…` y a `/fila/{sede}`: la cita la
   crea el flujo existente de la sede, por lo que queda con el tenant, la sede y los precios del negocio.
2. Modalidad por franja: `availability_rule.service_mode` (AT_HOME | AT_PLACE | NULL = ambas), permitido solo en la
   disponibilidad del espacio independiente (422 `SERVICE_MODE_NOT_ALLOWED` en sedes). La disponibilidad y el calendario
   independientes aceptan `mode`; la reserva independiente guarda `appointment.service_mode` y `service_address`
   (obligatoria a domicilio, CHECK en BD). Si el profesional separó sus franjas por modalidad, el cliente debe elegir una
   (422 `SERVICE_MODE_REQUIRED`). Una cita reprogramada conserva la modalidad y la dirección.
3. Lugar del profesional: `operating_context.place_address`, `place_reference` y `home_service_area`, que edita solo el
   dueño (`/me/independent-workspace/place`). La dirección del lugar solo viaja en la cita (`placeAddress`, si es en su
   lugar) y en el turno de su fila; nunca en endpoints públicos. La zona de domicilios sí es pública.
4. Cruce entre agendas: `openWindows` de un contexto resta además las **citas y turnos** del mismo profesional en sus
   otros contextos (su espacio independiente y las sedes con vínculo activo). Jornadas, bloqueos, ausencias y cierres
   siguen siendo por contexto. Como la exclusión de la BD es por contexto (no hay exclusión global por profesional, por
   regla del proyecto), la reserva toma un `pg_advisory_xact_lock` por profesional antes de revalidar la franja, para
   que dos reservas simultáneas en agendas distintas no queden ambas confirmadas.
   Esto reemplaza lo dicho en ADR-0011/0012 de que una cita en un contexto no impide otra a la misma hora en otro: las
   advertencias de cruce de la vista consolidada se mantienen para jornadas y disponibilidad.
5. Fila propia del independiente: el mismo motor de fila (ADR-0013) con una fila por contexto INDEPENDENT
   (`queue.branch_id` y `tenant_id` nulos; `queue_ticket_service.independent_service_id`). Nace CERRADA; el dueño la abre
   "por hoy" (`queue.opened_on`), la pausa o la cierra; si no la abrió hoy, no recibe turnos. Una sola fila de un
   profesional; solo él la opera (llamar, empezar, terminar, no-show). Endpoints: `GET /public/professionals/{id}/queue`,
   `POST /queue-tickets` con `independentProfessionalUserId`, y `/me/independent-workspace/queue` (tablero, estado,
   llamar al siguiente). Los avisos de turno enlazan a `/fila-profesional/{id}`.

## Consecuencias
- Un profesional con varios vínculos y sin espacio independiente ve solo las pestañas de sus negocios.
- Las reservas de negocio no cambian de flujo ni de dueño; los negocios siguen sin ver la agenda independiente.
- La dirección del lugar es un dato personal: no se expone en el perfil ni en la búsqueda.
- Pendiente: mapa/validación de la dirección a domicilio y costo de desplazamiento (no se fija precio comercial).
