# ADR-0008 — Despliegue local y nube portable

- Estado: Aceptado (2026-12-10)

## Decisión
- Local: `C:\StyleMap\compose.yaml` (fuera de los repos) con PostgreSQL 18, Mailpit, backend y web; puertos solo en `127.0.0.1` y configurables, elegidos para no chocar con contenedores existentes del equipo (5432, 3000, 8000, 9000 ya ocupados): API 8085, web 4280, PostgreSQL 55432, Mailpit 8025/1025.
- La web llama `/api` en el mismo origen (proxy nginx en contenedor, proxy de `ng serve` en desarrollo): sin CORS para la web.
- Imágenes multi-stage, no-root, con healthcheck. Nube: contenedores + PostgreSQL administrado, sin acoplarse a un proveedor (guía en Fase 10). No se publican imágenes ni se despliega sin autorización.
