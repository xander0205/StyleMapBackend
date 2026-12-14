# ADR-0007 — Autenticación y autorización

- Estado: Aceptado e implementado (2026-12-10, Fase 2)

## Decisión
- Spring Security como resource server stateless: access token JWT corto (≈10 min) firmado por el propio backend + refresh token opaco rotatorio, almacenado como hash, revocable y con detección de reutilización.
- Web: refresh token en cookie `Secure; HttpOnly; SameSite=Strict` limitada a `/api/v1/auth`, con protección CSRF en ese endpoint; access token solo en memoria. Móvil: refresh token en `expo-secure-store`.
- Hash de contraseñas con `DelegatingPasswordEncoder` (Argon2id/bcrypt según defaults de Spring Security 7), ya configurado en Fase 1.
- Autorización por recurso y alcance (`user_role_assignment` con tenant/sede/contexto), evaluada en la capa de aplicación.
- Rate limiting en login/recuperación con implementación en memoria (Bucket4j o equivalente) en el MVP.
- Alternativa descartada por ahora: Keycloak externo (más infraestructura de la necesaria para el MVP; reevaluar si se requiere SSO corporativo).

## Implementación (Fase 2)
- `POST /api/v1/auth/register` responde siempre 202 con el mismo mensaje (anti-enumeración); si el correo existe se encola `REGISTRATION_ATTEMPT_EXISTING_EMAIL` en el outbox para avisar al titular (envío en Fase 8).
- `POST /api/v1/auth/login|refresh|logout`. Access token JWT HS256 de 10 min con solo `sub` (los permisos se consultan en BD en cada petición, así una revocación de rol es inmediata). Refresh token opaco de 30 días, guardado como SHA-256, rotación de un solo uso y revocación de toda la familia ante reutilización.
- Web: cookie `sm_rt` HttpOnly, SameSite=Strict, Path=/api/v1/auth; `refresh`/`logout` con cookie exigen `X-Requested-With`. Móvil: `X-Client-Type: mobile` devuelve el refresh token en el cuerpo.
- Rate limiting en memoria: 10 intentos / 5 min por IP y por correo (login) y por IP (registro). Válido para una instancia; con réplicas hay que moverlo a almacenamiento compartido.
- `COOKIE_SECURE=false` solo en local sin TLS.
