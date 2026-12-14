# ADR-0014 — Marketplace, reseñas verificadas y favoritos

- Estado: Aceptado (2026-12-11), implementado en la Fase 7
- Relacionado: ADR-0002 (multitenancy), ADR-0003 (contextos), ADR-0012, ADR-0013

## Decisión

1. **Reseña verificada.** Solo se califica una atención **completada** del propio cliente (cita `COMPLETED` o turno de
   fila `COMPLETED`), dentro de 90 días. Se pueden calificar la sede y a cada profesional que atendió, una vez por
   objetivo y atención (índice único). Otra persona recibe 404 (no sabe que la atención existe).
2. **Una tabla `review` para sede y profesional** (`target_type`), con el contexto donde ocurrió la atención. Así una
   misma reseña alimenta el promedio **global** del profesional y el **contextual** (por sede) sin duplicar datos.
   Los promedios se calculan al consultar (sin tablas agregadas): con el volumen actual es simple y siempre exacto;
   si crece, se materializan sin cambiar el contrato.
3. **Privacidad.** Lo público muestra nombre y la inicial del apellido ("Camila R."), nunca el correo. El perfil
   público del profesional solo existe si él lo activa; si lo desactiva desaparece de la búsqueda, su ficha da 404 y
   no se le puede seguir. Favoritos y seguidos son privados del cliente.
4. **Respuestas.** La sede responde las reseñas de la sede (permiso `BRANCH_MANAGE` sobre esa sede); cada
   profesional responde las suyas. Un negocio no puede ver ni responder reseñas de otro (404, auditado).
5. **Moderación.** Cualquier usuario puede reportar una reseña publicada (una vez). La plataforma (`PLATFORM_ADMIN`)
   la mantiene, la oculta o la restaura. Ocultar **no borra**: deja de verse y de contar; el equipo la sigue viendo
   marcada. Todo queda en auditoría.
6. **Búsqueda.** `GET /public/search/branches` filtra por texto (negocio, sede, servicio, ciudad), ciudad, calificación
   mínima y radio; ordena solo por la lista permitida (`relevance`, `rating`, `price`, `distance`, `name`); la
   distancia usa la ubicación que el cliente comparte voluntariamente (no se guarda). `pg_trgm` indexa los nombres.
   `GET /public/search/professionals` busca solo perfiles públicos. Todo paginado (`items`, `page`, `size`, `total`).

## Consecuencias
- El cliente ve "Por calificar" en Mis turnos; la sede, "Reseñas de la sede"; el profesional, sus calificaciones;
  la plataforma, "Moderación de reseñas".
- Pendiente: editar o retirar una reseña propia, reacciones ("útil"), notificar la respuesta al cliente (Fase 8),
  mapa embebido (hoy se enlaza a OpenStreetMap).
