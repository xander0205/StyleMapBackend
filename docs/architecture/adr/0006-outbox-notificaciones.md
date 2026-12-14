# ADR-0006 — Transactional Outbox para notificaciones

- Estado: Aceptado (2026-12-10)

## Decisión
Los casos de uso escriben en `outbox_event` (V1) dentro de su transacción. Un worker interno (`@Scheduled` + `SELECT ... FOR UPDATE SKIP LOCKED`) despacha a adaptadores de canal (in-app, email, push; SMS/WhatsApp futuros) con reintentos exponenciales, estado `DEAD` como dead-letter lógico y `dedup_key` único. Local: email vía Mailpit, push/SMS mock que **no** afirman envío real. Sin broker externo hasta tener evidencia de necesidad.
