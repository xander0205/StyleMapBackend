# ADR-0004 — Concurrencia de reservas e idempotencia

- Estado: Aceptado (2026-12-10)

## Decisión
- Confirmación de cita/turno en una transacción que revalida disponibilidad; la base garantiza la no-superposición por contexto/recurso con exclusion constraints (ADR-0003). Violación → `409 SLOT_TAKEN`.
- Holds temporales (`appointment_hold`) con expiración para el checkout.
- Operaciones críticas exigen cabecera `Idempotency-Key`; tabla `idempotency_record` (V1) con unicidad (`scope`, `principal_id`, `idempotency_key`) y hash del request para detectar reutilización con otro cuerpo (`422`).
- Versionado optimista (`@Version` + ETag/If-Match) en agregados editables.
