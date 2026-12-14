# ADR-0003 — Contextos operativos y agenda sin exclusión global

- Estado: Aceptado (2026-12-10) — regla no negociable (docs 02, 05, 10)

## Decisión
- `operating_context` (tipo `BUSINESS_BRANCH` | `INDEPENDENT`) es la raíz de aislamiento de toda jornada, disponibilidad, bloqueo, reserva y fila.
- El profesional tiene una única identidad global; sus contextos son independientes.
- **Prohibido** un `EXCLUDE` de PostgreSQL o cualquier validación que impida solapamientos solo por `professional_id`. Turnos superpuestos en Negocio A (07–11) y B (10–17) son válidos.
- La prevención de doble reserva usa exclusion constraints **compuestas** (`operating_context_id`, profesional/recurso, `tstzrange`) con `btree_gist` (habilitada en V1), más revalidación transaccional.
- Se modelan por separado: jornada, disponibilidad publicada, reserva, bloqueo, ausencia y turno de fila.
- Vista consolidada privada solo para el propio profesional; advertencias de conflicto entre contextos solo para él y sin bloquear.

## Consecuencias
Pruebas obligatorias: superposición A/B aceptada, no filtración entre A, B e independiente, doble reserva concurrente rechazada dentro del mismo contexto.
