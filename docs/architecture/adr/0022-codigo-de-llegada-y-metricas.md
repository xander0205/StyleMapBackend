# ADR-0022: Código de llegada y métricas de atención

- Estado: aceptado (2026-12-13)
- Contexto: Alexander pidió:
  - Que el cliente reciba un código al reservar o al entrar a la fila.
  - Que, al llegar, el profesional o el negocio acepte el servicio con ese código. Desde ese momento el servicio
    queda en atención hasta que se cierra, y así se va vaciando la fila.
  - Medir los tiempos de cada paso, como base estadística para el profesional y el negocio.
  - "Sin romper nada ni mover lo realizado."

## Decisiones
- **Código:**
  - Cada cita y cada turno tienen un código de 6 caracteres (`check_in_code`, V17).
  - Lo genera la base con `sm_check_in_code()`, con un alfabeto sin caracteres que se confunden.
  - Las citas y turnos que ya existían recibieron su código en la migración.
- **Quién lo ve:** solo el cliente. Las vistas del personal no lo traen, porque es lo que el cliente entrega al
  llegar.
- **Aceptar con el código:** `POST /api/v1/check-ins {code}`.
  - Busca turnos llamados de hoy y citas confirmadas dentro de ±12 h, entre los que quien ingresa el código puede
    atender. Los permisos son los mismos de "Iniciar".
  - La cita pasa a `IN_PROGRESS` y el turno a `IN_SERVICE`. Queda registrado `check_in_method = CODE`.
  - Un código ajeno o inexistente responde 404 `CHECK_IN_CODE_NOT_FOUND`, sin revelar nada, y queda en la
    auditoría.
  - Un turno que aún no fue llamado responde 409 `TICKET_NOT_CALLED`: el código no salta la fila.
  - Un formato inválido responde 422 `INVALID_CHECK_IN_CODE`.
- **Compatibilidad:**
  - El botón "Iniciar" sigue existiendo como "Iniciar sin código", para quien no tiene su código. Queda registrado
    como `MANUAL`.
  - Ningún flujo anterior cambió.
  - Cerrar el servicio sigue siendo "Finalizar" o "Terminar".
- **Tiempos reales:**
  - Las citas ganan `service_started_at` y `service_finished_at`. Las citas ya atendidas los tomaron del historial
    de estados.
  - Los turnos ya tenían `joined_at`, `called_at`, `started_at` y `finished_at`.
- **Métricas:**
  - Endpoints:
    - `GET /api/v1/branches/{id}/service-metrics?from&to` exige `SCHEDULE_READ` en la sede.
    - `GET /api/v1/me/service-metrics` devuelve lo que atendió el profesional en todos sus contextos.
  - Por defecto cubren 30 días, con un máximo de 366 (`INVALID_RANGE`).
  - Qué miden:
    - Atendidos (citas y fila), no se presentaron (y su %) y cancelados.
    - Espera en fila: de la llegada a la fila al inicio.
    - Retraso de las citas: de la hora reservada al inicio.
    - Duración real contra la planeada.
    - % de servicios recibidos con código.
  - Desgloses:
    - Por servicio. La duración real solo se mide cuando fue el único servicio.
    - Por profesional (en la sede).
    - Atendidos por día.
- Las métricas son de solo lectura. No cambian el historial, que nunca se borra.

## Consecuencias
- PENDIENTE:
  - Exportar las métricas (CSV).
  - Comparar periodos.
  - Mostrar las métricas del negocio en la app; hoy la app muestra las del profesional.
