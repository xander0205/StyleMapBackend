# ADR-0001 — Monolito modular con arquitectura hexagonal

- Estado: Aceptado (2026-12-10)

## Contexto
Equipo pequeño, dominio aún en descubrimiento y necesidad de entregar rápido. Doc 04 y 10 cierran "monolito modular inicial".

## Decisión
Un solo servicio Spring Boot (`co.stylemap`) con un paquete por módulo de negocio (identity, accesscontrol, tenancy, organizations, professionals, catalog, scheduling, booking, queue, attendance, marketplace, reviews, notifications, billing, payments, reporting, audit, platformadmin) y un paquete `shared` transversal. Cada módulo se divide en `domain`, `application`, `infrastructure`, `interfaces`. Un módulo solo usa los servicios de aplicación de otro, nunca sus repositorios.

## Consecuencias
- Despliegue y transacciones simples. Extraer un módulo a servicio queda posible si hay evidencia medible.
- Hay que vigilar dependencias entre módulos: se agregarán pruebas de arquitectura (ArchUnit o Spring Modulith) en Fase 2.
