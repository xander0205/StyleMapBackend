# Decisiones tecnológicas y versiones verificadas

Verificado el **2026-12-10** contra Maven Central, el registro npm y la documentación oficial. No se usan versiones prerelease.

| Componente | Versión | Fuente / verificación |
|---|---|---|
| Java | 25 LTS (Temurin 25.0.4 en contenedor) | [Adoptium releases](https://api.adoptium.net/v3/info/available_releases): LTS disponibles 8, 11, 17, 21, 25 |
| Spring Boot | 4.2.0 (GA) | `maven-metadata.xml` de `org.springframework.boot:spring-boot` en Maven Central (`<release>4.2.0`) |
| Spring Framework / Security / Data | gestionados por el BOM de Boot 4.2.0 | `spring-boot-dependencies-4.2.0.pom` |
| Hibernate ORM | 7.4.15.Final | BOM Boot 4.2.0 |
| Flyway | 12.11.0 | BOM Boot 4.2.0 (la 13.x existe pero no está gestionada por Boot: no se fuerza) |
| PostgreSQL JDBC | 42.7.14 | BOM Boot 4.2.0 |
| JUnit | Jupiter 6.1.3 (JUnit 6) | BOM Boot 4.2.0. Nota: el prompt dice "JUnit 5"; Boot 4.2 trae JUnit 6, misma API Jupiter |
| Testcontainers | 2.0.5 | BOM Boot 4.2.0 |
| Spring Security OAuth2 Resource Server (Nimbus JOSE) | gestionado por Boot 4.2.0 | JWT HS256 propios (ADR-0007) |
| springdoc-openapi | 3.2.1 | Maven Central; su POM hereda de `spring-boot-starter-parent` 4.2.0 |
| Maven | 3.10.2 vía Maven Wrapper 3.3.4 | `.mvn/wrapper/maven-wrapper.properties` |
| PostgreSQL | 18 (`postgres:18-alpine`, 18.7) | Docker Hub; probado con Testcontainers |
| Angular | 22.3.x (CLI 22.3.1) | npm `@angular/core` dist-tag `latest` = 22.3.3. Angular 23 está prevista para ~junio 2027 (ciclo anual) |
| TypeScript (web) | ~6.0 | generado por Angular CLI 22 |
| Vitest | 5.x | runner por defecto de Angular 22 |
| Node.js | 24 LTS (local 24.16.0; imagen `node:24-alpine`) | engines de Angular 22: `^22.22.3 \|\| ^24.15.0 \|\| >=26` |
| Expo SDK | 58 (`expo` 58.1.2) | npm `expo` dist-tag `latest` = 58.1.2 |
| React Native | 0.88.2 / React 19.3.0 | fijadas por la plantilla de Expo SDK 58; `expo-doctor` 20/20 OK |
| nginx (web) | 1.29-alpine | Docker Hub |
| Mailpit | `axllent/mailpit:latest` | solo local |

## Compatibilidad

- Spring Boot 4.2 declara compatibilidad Java 17–26 ([system requirements](https://docs.spring.io/spring-boot/4.2/system-requirements.html)); Java 25 queda dentro del rango.
- Todas las pruebas del backend se ejecutaron con Java 25 dentro de `maven:3.9-eclipse-temurin-25`.
- **No fue necesario aplicar el fallback a Java 21 ni cambiar de línea de Spring Boot.**

## Equipo local (Windows)

- No hay JDK 25 instalado (existe JDK 21 en `JAVA_HOME`, y `java` del PATH apunta a Java 8). El backend se compila y prueba en contenedor; ver `README.md`.
- Docker Desktop 4.102 / Engine 29.10 / Compose v5.8.

## Fuera del MVP (doc 04)

Sin Redis, Kafka, RabbitMQ ni Kubernetes. Notificaciones con `outbox_event` + worker interno.
