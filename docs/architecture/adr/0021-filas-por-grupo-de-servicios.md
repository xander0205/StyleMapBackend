# ADR-0021: Filas por grupo de servicios en los negocios

- Estado: aceptado (2026-12-13)
- Contexto:
  - Alexander pidió que un negocio pueda clasificar su fila del día por servicios. Por ejemplo, Corte y Corte +
    Barba van en una fila, y Corte + Tinte va en otra.
  - Cada cliente entra a la fila del servicio que elige.
  - El negocio debe ver de cada fila su estado, cuántos esperan, sus nombres y el tiempo promedio de espera.
  - Aclaró que el profesional independiente maneja una sola fila, porque una sola persona hace todo.

## Decisiones
- Las filas son grupos dentro de la cola de la sede (`queue`), no colas nuevas. Así la numeración del día, el
  "llamar siguiente", las estrategias (compartida o por profesional), las reglas de no-show y el historial siguen
  iguales.
- Tablas nuevas (V16):
  - `queue_line`: nombre, orden y si está activa.
  - `queue_line_service`: los servicios de cada fila; un servicio pertenece a una sola fila de la cola.
  - `queue_ticket.line_id`: la fila a la que entró el turno.
  - Quitar una fila la desactiva y no la borra; los turnos conservan su fila.
- Los servicios sin grupo van a la **fila general**, `line_id` NULL. Sin grupos definidos todo funciona como antes,
  con una sola fila llamada "Fila de hoy".
- Al tomar turno, la fila es la del primer servicio elegido que tenga grupo.
- La posición en la fila compartida se cuenta dentro de la fila del turno. En la estrategia por profesional sigue
  contándose dentro de la fila del profesional.
- La hora estimada se sigue calculando con toda la fila de la sede, porque los profesionales atienden todas las
  filas en orden de llegada (y por prioridad). Así la hora aproximada sigue siendo realista.
- Semáforo por fila, con la misma simulación del semáforo general:
  - Llena: ya no cabe ninguno de sus servicios.
  - Media: alguno no cabe, o lo que espera en ella ocupa la mitad o más del tiempo libre de hoy de los profesionales
    que la atienden.
  - Amplia: en los demás casos.
- Espera promedio de hoy por fila:
  - Para los turnos ya llamados, se cuenta de la llegada al llamado.
  - Para los que esperan, se cuenta lo que llevan hasta ahora.
  - Los cancelados no cuentan.
- Los nombres de quienes esperan solo aparecen en el tablero de la sede. La vista pública muestra las filas, el
  semáforo, cuántos esperan y el promedio, sin nombres.
- API:
  - `PUT /api/v1/branches/{branchId}/queue/lines` reemplaza la lista. Exige `SCHEDULE_MANAGE` en la sede y queda
    auditado y en la bitácora de la fila.
  - `GET /branches/{id}/queue` y `GET /public/branches/{id}/queue` traen `lines`.
  - Los turnos traen `lineId` y `lineName`.
  - Errores: `SERVICE_IN_TWO_LINES`, `LINE_WITHOUT_SERVICES`, `DUPLICATE_LINE`, `TOO_MANY_LINES` (máximo 10),
    `SERVICE_NOT_OFFERED` y `LINES_NOT_FOR_INDEPENDENT`.
- El profesional independiente no tiene grupos: su fila es una sola.

## Consecuencias
- Nada existente cambia de comportamiento mientras el negocio no defina filas.
- PENDIENTE: un "llamar siguiente" por fila, para profesionales dedicados a una fila. Hoy se llama en orden de
  llegada entre las filas que el profesional puede atender.
