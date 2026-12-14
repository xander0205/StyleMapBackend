# 04 — Arquitectura y stack tecnológico

## 1. Arquitectura objetivo

Monolito modular con arquitectura hexagonal pragmática:
- `domain`: entidades, value objects, invariantes y políticas.
- `application`: casos de uso, comandos, queries, puertos.
- `infrastructure`: JPA, mensajería, proveedores, persistencia.
- `interfaces`: REST, validación, DTO, seguridad.
- Módulos de negocio con límites explícitos y dependencias controladas.

No separar en microservicios hasta que existan necesidades medibles de escala, despliegue independiente o ownership de equipos.

## 2. Stack de referencia

Verificar versiones estables y compatibilidad al iniciar; registrar las versiones exactas en `docs/architecture/technology-decisions.md`.

- Java 25 LTS como objetivo; Java 21 como fallback si un proveedor/dependencia esencial no es compatible.
- Spring Boot 4.2.x, solo si el ecosistema elegido (Spring Security, Spring Data, OpenAPI, migraciones, test libraries) confirma compatibilidad. Si no, escoger una línea estable soportada y documentar ADR.
- Maven Wrapper.
- Spring MVC para API HTTP.
- Spring Security; OAuth2/JWT o sesión segura según arquitectura elegida, con refresh token y rotación cuando se usen tokens.
- Spring Data JPA/Hibernate.
- PostgreSQL.
- Flyway.
- OpenAPI 3.
- Angular 22 + TypeScript para web.
- React Native + Expo SDK estable compatible para móvil; verificar matriz oficial.
- Docker y Docker Compose.
- GitHub Actions.
- JUnit 5, Mockito, Testcontainers, pruebas de contrato y Playwright para web.
- Observabilidad: Actuator, Micrometer, logs estructurados y OpenTelemetry cuando sea viable.

No adoptar dependencias experimentales sin ADR.

## 3. Backend: módulos sugeridos

- identity
- accesscontrol
- tenancy
- organizations
- professionals
- catalog
- scheduling
- booking
- queue
- attendance
- marketplace
- reviews
- notifications
- billing
- payments
- reporting
- audit
- platformadmin

Cada módulo publica interfaces de aplicación; evitar acceso directo a repositorios internos de otro módulo.

## 4. Frontend web

Áreas:
- público/marketplace;
- cliente;
- profesional;
- negocio/sede;
- organización;
- administración de plataforma.

Usar routing por áreas, guards como ayuda de UX (no seguridad), cliente API tipado, manejo de errores, formularios reactivos, accesibilidad WCAG 2.2 AA como objetivo, responsive y estados de carga/vacío/error.

## 5. Aplicación móvil

Expo + React Native. Compartir contratos y convenciones API, no forzar compartir UI con Angular.
Priorizar flujos de cliente y profesional: búsqueda, reservas, turnos, notificaciones, agenda y perfil.
Push notifications con adaptador y credenciales externas configurables; mock local si no hay credenciales.

## 6. Infraestructura inicial

Docker Compose local:
- PostgreSQL.
- Backend.
- Frontend web.
- Mailpit para correo local (opcional pero recomendado).
- Volúmenes persistentes y healthchecks.

No Redis, Kafka, RabbitMQ ni Kubernetes al inicio. Usar `outbox_event` + worker programado/ejecutor interno para notificaciones; extraer broker solo con evidencia.
No exponer PostgreSQL públicamente.

## 7. Integración entre repos

Backend y frontend son repos separados.
- Backend define OpenAPI como contrato.
- Frontend consume cliente generado o tipado desde OpenAPI.
- Versionar compatibilidad del contrato.
- Mantener documentación de producto/arquitectura en ambos repos en una copia sincronizada, con fuente canónica en `C:\StyleMap\_context`.
- En cada repo incluir `README`, `CONTRIBUTING`, `AGENTS.md`/instrucciones para Claude y `.env.example`.
