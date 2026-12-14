# ADR-0005 — Un solo motor de colas con estrategias

- Estado: Aceptado (2026-12-10)

## Decisión
Un único agregado `queue` con `strategy` (`PER_PROFESSIONAL` | `SHARED`) configurada por sede/servicio; la estrategia es un objeto de dominio (patrón Strategy) que decide elegibilidad y asignación. El cliente nunca elige la estrategia. `queue_event` y `attendance_event` son append-only. La ETA es un rango estimado recalculado ante inicio/fin, retraso, cancelación, no-show y reasignación, nunca una hora garantizada. El no-show libera solo el tiempo remanente aprovechable tras validar duración, buffers, recursos y cierre.
