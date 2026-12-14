# ADR-0002 — Multi-tenancy por columna con aislamiento en aplicación

- Estado: Aceptado (2026-12-10)

## Decisión
Esquema compartido; las tablas empresariales llevan `tenant_id` y las operativas `operating_context_id`. Toda consulta filtra por el alcance del usuario autenticado, derivado del token (nunca de IDs del frontend). FK compuestas (`tenant_id`, `id`) donde se crucen agregados. PostgreSQL Row Level Security se evaluará como defensa adicional, sin sustituir la autorización de aplicación.

## Consecuencias
Pruebas negativas IDOR/acceso cruzado obligatorias por endpoint (doc 08 casos 2, 3, 8, 15).
