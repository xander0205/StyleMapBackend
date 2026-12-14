# ADR-0010 — Persistencia: JPA para agregados con comportamiento, JdbcClient para lecturas y autorización

- Estado: Aceptado (2026-12-10)

## Contexto
El stack pide Spring Data JPA/Hibernate. Las consultas de autorización y las vistas por alcance son SQL con `exists` y joins que en JPQL quedan forzadas.

## Decisión
- JPA (Hibernate 7, `ddl-auto=validate`) para agregados con invariantes y ciclo de vida (`UserAccount`, `UserProfile`, `RefreshToken`; en adelante agenda, reservas y colas).
- `JdbcClient` para lecturas de proyección, la política de acceso (`AccessPolicy`) y tablas de catálogo simples (organizaciones, negocios, sedes, contextos), siempre con parámetros enlazados.
- Flyway sigue siendo la única fuente del esquema.

## Consecuencias
Dos estilos de acceso a datos, cada uno con su caso de uso. Si un módulo de JdbcClient gana reglas de dominio, se migra a entidad JPA.
