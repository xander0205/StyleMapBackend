# 09 — Despliegue local y nube

## 1. Workspace Windows

```text
C:\StyleMap\
├── _context\                 # documentación canónica compartida
├── StyleMapBackend\          # repo Git backend
│   ├── src\
│   ├── Dockerfile
│   ├── compose.yaml           # si se decide mantener compose aquí
│   ├── .env.example
│   └── docs\
└── StyleMapFrontend\         # repo Git frontend
    ├── web\
    ├── mobile\
    ├── Dockerfile             # web
    ├── .env.example
    └── docs\
```

Preferir un `compose.yaml` orquestador en `C:\StyleMap\` (no necesariamente versionado en uno de los repos) para levantar DB, backend, web y Mailpit. También generar instrucciones para levantar componentes por separado.

## 2. Perfil local

- PostgreSQL con volumen persistente y healthcheck.
- Backend con profile `local`.
- Web Angular servida por contenedor.
- Mailpit para inspeccionar correo.
- Datos demo no sensibles.
- Logs accesibles con `docker compose logs -f`.
- Puertos configurables y documentados.
- `.env` local fuera de Git; `.env.example` versionado.
- Script PowerShell para `up`, `down`, `logs`, `status`, `reset-db` con confirmación antes de borrar volumen.

## 3. Entregables locales

Claude debe:
1. Comprobar Docker Desktop/Engine y Compose.
2. Crear Dockerfiles multi-stage y compose.
3. Crear healthchecks y dependencias readiness.
4. Ejecutar build y pruebas.
5. Levantar contenedores.
6. Aplicar migraciones.
7. Ejecutar smoke tests HTTP.
8. Confirmar acceso a web/API/health.
9. Documentar credenciales demo solo para entorno local y obligar cambio/deshabilitar en producción.
10. Entregar comandos PowerShell exactos y diagnóstico de fallos.

## 4. Nube: arquitectura de referencia

No desplegar recursos pagos sin autorización explícita. Preparar guías reproducibles para proveedor cloud seleccionado:
- contenedores backend y frontend;
- PostgreSQL administrado;
- almacenamiento de objetos para imágenes;
- TLS y dominio;
- secretos en secret manager;
- logs, métricas, alertas;
- backups automáticos y restauración;
- CDN/WAF si aplica;
- CI/CD GitHub Actions con ambientes;
- migraciones controladas;
- rollback de aplicación y estrategia de migración compatible.

Diseñar despliegue portable en contenedores, sin acoplamiento obligatorio a un proveedor.
Claude puede recomendar AWS, Azure o GCP con matriz de costos/operación, pero no inventar precios ni desplegar nada sin aprobación.

## 5. Producción

- No usar credenciales demo.
- No publicar PostgreSQL.
- CORS restrictivo.
- TLS obligatorio.
- Backups y prueba de restore.
- Secrets manager.
- Escaneo de imágenes/dependencias.
- Health/readiness separados.
- Retención de logs y política de datos.
- Plan de incidentes.
- Capacidad de rollback.
