# 10 — Roadmap, decisiones y supuestos

## 1. Decisiones cerradas

- Producto SaaS + marketplace.
- Web + móvil.
- Clientes con funciones esenciales gratuitas.
- Negocios con plan gratuito y planes pagos escalables.
- Identidad global única para el profesional.
- Contextos operativos separados: negocio/sede e independiente.
- No hay exclusión global de agendas.
- No se comparten automáticamente disponibilidad, reservas, bloqueos, clientes, precios ni contratos entre contextos.
- El negocio solo ve su propio contexto.
- El profesional puede tener vista privada consolidada.
- Citas con hora y turnos inteligentes.
- Fila por profesional y fila compartida, configurables.
- Servicios múltiples secuenciales.
- Asignación manual y automática.
- Reputación global y contextual.
- Negocio con varias sedes y organización con múltiples marcas/sedes.
- Monolito modular inicial.
- Dos repositorios Git: backend y frontend.
- Workspace local `C:\StyleMap`.

## 2. Supuestos para avanzar sin bloquear

Claude debe implementar una primera versión razonable, registrar ADR y no detenerse por decisiones que puedan quedar configurables:
- Zona horaria inicial `America/Bogota`.
- Moneda inicial COP.
- Idioma inicial `es-CO`.
- Citas/turnos con políticas configurables por sede.
- Fila compartida y por profesional activables por configuración.
- Notificaciones locales mock/email mediante Mailpit; push/SMS/WhatsApp mediante adaptadores futuros.
- Pasarela de pagos mediante interfaz y sandbox/mock hasta definir proveedor.
- Precios SaaS aún no definitivos.
- Proveedor cloud aún no elegido: entregar arquitectura portable y guías comparativas.

## 3. Fases de ejecución

Fase 0 — Descubrimiento y setup:
- inspeccionar repos, equipo y Docker;
- crear inventario y ADR;
- validar versiones compatibles;
- inicializar ambos repos;
- copiar contexto.

Fase 1 — Fundación:
- backend modular, frontend web y móvil;
- PostgreSQL/Flyway;
- Docker Compose;
- CI;
- healthchecks y documentación.

Fase 2 — Identidad y tenancy:
- autenticación, perfiles, roles, permisos, tenants, organizaciones, sedes y contextos;
- pruebas de aislamiento.

Fase 3 — Profesionales y catálogo:
- perfiles, especialidades, portafolio, membresías, servicios y precios.

Fase 4 — Scheduling:
- jornadas, disponibilidad, excepciones, bloqueos, agenda independiente y empresarial;
- pruebas de superposición inter-contexto y no filtración.

Fase 5 — Booking:
- citas, servicios secuenciales, asignación manual/automática, concurrencia, idempotencia, cancelaciones.

Fase 6 — Queue & attendance:
- fila por profesional y compartida;
- ETA dinámica, no-show, liberación parcial, lista de espera y auditoría.

Fase 7 — Marketplace & reputation:
- búsqueda, perfiles públicos, reseñas y favoritos.

Fase 8 — Notifications & billing:
- outbox, canales mock y adaptadores, planes/entitlements, pagos mock/sandbox.

Fase 9 — Experiencias:
- completar paneles Angular y flujos móviles Expo.

Fase 10 — Hardening:
- pruebas, seguridad, observabilidad, rendimiento, documentación y despliegue.

## 4. Reglas de ejecución

- No quedarse en un documento o scaffold: implementar funcionalidad real de extremo a extremo.
- Trabajar en incrementos verticales funcionales.
- Mantener ambos repos sincronizados mediante contratos API.
- Commit lógico por fase; no hacer push sin autorización del usuario si no está expresamente autorizado.
- No destruir ni sobrescribir archivos existentes sin inspección.
- No inventar credenciales ni configurar servicios externos con secretos ficticios.
- Si una integración necesita credenciales, implementar adaptador y mock local, documentar cómo activarla.
- Si hay incompatibilidad de stack, proponer alternativa sustentada y registrar ADR.
- No pedir confirmación por cada archivo; avanzar autónomamente salvo decisión irreversible, gasto, publicación o riesgo de pérdida de datos.
