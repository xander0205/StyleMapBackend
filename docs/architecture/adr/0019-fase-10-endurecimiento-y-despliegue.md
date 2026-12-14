# ADR-0019 — Fase 10: endurecimiento, observabilidad y despliegue

- Estado: aceptada (2026-12-12)
- Contexto: última fase del roadmap (pruebas, seguridad, observabilidad, rendimiento, documentación y despliegue).
  Regla del proyecto: no desplegar ni publicar nada sin autorización; no romper el entorno local existente.

## Decisiones

1. **Métricas fuera del puerto público.** `/actuator/**` responde 401/403 en el puerto público salvo `health` e `info`.
   Antes, cualquier usuario con sesión podía leer `/actuator/metrics`. En un servidor las métricas se leen por un puerto
   de administración interno (`MANAGEMENT_PORT=8081`, no publicado). Se retiró `prometheus` de la exposición porque
   no hay registro Prometheus en las dependencias; se agrega junto con `micrometer-registry-prometheus` cuando haya un
   colector.
2. **Métricas de operación sin datos personales** (`stylemap.outbox.events{status}`,
   `stylemap.outbox.oldest.pending.seconds`, `stylemap.appointments.next24h`, `stylemap.queue.tickets.active`). Se calculan
   como máximo cada 30 s, sin importar cuántas lecturas haya.
3. **Guardia de producción** (`ProductionGuard`): fuera de los perfiles `local`/`test`, la aplicación no arranca con
   `DEMO_SEED=true` ni con `COOKIE_SECURE=false`. Advierte si la documentación OpenAPI está abierta o si CORS incluye
   localhost. El secreto JWT ya exigía 32 bytes.
4. **Cabeceras.** API: `Referrer-Policy` y `Permissions-Policy`, además de la CSP, `X-Frame-Options` y `nosniff` que ya
   tenía. Web (nginx): CSP estricta para scripts (`script-src 'self'`) con estilos en línea permitidos porque Angular
   los inserta por componente, `Permissions-Policy` y `Cross-Origin-Opener-Policy`. HSTS lo pone el proxy TLS.
5. **IP real del cliente detrás del proxy:** `server.forward-headers-strategy=native`. Tomcat acepta
   `X-Forwarded-For` solo desde redes privadas, así un cliente no puede falsear su IP para saltarse los límites de
   ingreso.
6. **Rendimiento:** migración V14 con índices parciales para los jobs que corren cada minuto (citas próximas
   confirmadas y outbox atascado o muerto). Prueba de carga sin dependencias en `perf/load-test.mjs` (solo lecturas).
7. **Despliegue de referencia, sin desplegar.** `deploy/compose.prod.yaml`: Caddy con HTTPS automático como único
   servicio con puertos, backend sin datos demo, cookies Secure y docs cerradas, y SMTP del proveedor por variables.
   Incluye `.env.prod.example` sin valores reales y `backup.sh` (pg_dump). En local, `backup.ps1`. La elección de nube
   y de proveedor de correo, push y pagos sigue PENDIENTE y es del dueño del proyecto.
8. **CI:** el frontend revisa con `npm audit --omit=dev --audit-level=high` que no haya vulnerabilidades altas en
   dependencias de producción. El backend valida la plantilla de despliegue. Las 3 alertas moderadas de `minimatch`
   (herramientas de Expo) se dejan documentadas: corregirlas obliga a bajar de versión `expo`.

## Consecuencias

- Las métricas ya no se leen por el puerto público (8085 en local). Para verlas, arrancar el backend con
  `MANAGEMENT_PORT=8081` y consultar `localhost:8081/actuator/metrics` desde dentro del contenedor o de la red
  interna. Verificado el 2026-12-12 en un contenedor temporal: 401 en el puerto público y métricas por el 8081.
- Un despliegue con la configuración de desarrollo falla al arrancar, con un mensaje claro de qué variable corregir.
