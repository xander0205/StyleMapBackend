# 08 — Pruebas, aceptación y calidad

## 1. Estrategia de pruebas

Backend:
- unitarias de dominio y políticas;
- integración con PostgreSQL real mediante Testcontainers;
- repositorios y migraciones;
- API/seguridad;
- concurrencia e idempotencia;
- pruebas de aislamiento multi-tenant/contexto;
- pruebas de transiciones de estados;
- pruebas de outbox y reintentos.

Frontend:
- unitarias de servicios/componentes;
- pruebas de rutas/guards/roles;
- integración API;
- E2E con Playwright para flujos críticos;
- accesibilidad automatizada básica.

Móvil:
- pruebas de lógica y navegación;
- mocks de notificaciones;
- pruebas de flujos principales y build verificable.

## 2. Casos críticos obligatorios

1. El profesional puede tener turnos superpuestos en Negocio A y B; ambos contextos se guardan sin error.
2. Negocio A no puede consultar jornadas, citas, clientes ni bloqueos de B.
3. Negocio A no puede consultar agenda independiente.
4. Profesional puede consultar su vista privada consolidada.
5. Una reserva en A no bloquea automáticamente disponibilidad independiente.
6. Doble reserva incompatible dentro del mismo contexto no puede confirmarse, incluso con solicitudes concurrentes.
7. Reintento con misma idempotency key no duplica cita ni turno.
8. Un administrador solo modifica agenda de sedes autorizadas.
9. Turno compartido asigna solo profesional habilitado para servicio.
10. Fila por profesional mantiene orden y elegibilidad.
11. ETA cambia al registrar retrasos/terminaciones/cancelaciones.
12. No-show conserva historial y libera solo tiempo aprovechable.
13. El siguiente cliente solo se adelanta si duración y recursos caben en tiempo restante.
14. Outbox no duplica notificaciones ante reintentos.
15. Un usuario de un tenant no accede a recursos de otro alterando IDs.
16. Cita con múltiples servicios conserva orden y tiempos secuenciales.
17. La conversión de zonas horarias respeta cambios y horario de sede.
18. Entitlements se validan en backend.

## 3. Criterios de terminado

Una funcionalidad no está terminada hasta que:
- compila;
- pasa pruebas relevantes;
- tiene validación y autorización;
- tiene migración si modifica datos;
- actualiza OpenAPI/documentación;
- maneja errores;
- tiene logs/auditoría si corresponde;
- funciona en Docker Compose;
- incluye instrucciones y evidencia de ejecución.

No marcar tests como pasados si no se ejecutaron. Reportar explícitamente cualquier bloqueo.
