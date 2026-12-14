# 05 — Seguridad, privacidad y multi-tenancy

## 1. Principios

- Denegar por defecto.
- Autorización en backend por recurso, acción, tenant, sede y contexto.
- Separar identidad global de membresías y espacios operativos.
- Minimización de datos.
- Auditoría de operaciones sensibles.
- No revelar a un negocio que un profesional trabaja con otro negocio ni exponer sus horarios, reservas, clientes, ingresos o contratos externos.
- No confiar en IDs enviados por frontend: verificar pertenencia y alcance.

## 2. Aislamiento

- Tenant identifica frontera empresarial.
- Operating context identifica calendario y operación específica.
- Independiente no pertenece al tenant del negocio.
- Toda consulta empresarial filtra tenant y contexto del usuario autenticado.
- Considerar PostgreSQL Row Level Security como defensa adicional, pero no reemplaza autorización de aplicación.
- Pruebas negativas obligatorias contra IDOR y acceso cruzado entre tenants/contextos.

## 3. Privacidad de agenda

Un administrador de Negocio A solo ve:
- jornadas definidas en A;
- disponibilidad publicada para A;
- reservas, clientes y colas de A;
- bloqueos y cierres de A;
- asignaciones y permisos de A.

No ve:
- agenda independiente;
- horarios de Negocio B;
- relaciones contractuales externas;
- clientes, precios, pagos o reservas de otros contextos.

El profesional sí puede consultar una vista privada consolidada de sus compromisos. Esta vista no se comparte con administradores. Alertas de conflicto entre contextos, si se implementan, se muestran solo al profesional y no bloquean automáticamente.

## 4. Identidad y autenticación

- Password hashing Argon2id o algoritmo actual recomendado por Spring Security.
- MFA opcional para administradores; diseñar para exigirlo en operaciones críticas.
- Rate limiting en login, OTP, recuperación y endpoints sensibles.
- Protección contra brute force, enumeration, CSRF cuando aplique, XSS, SSRF, injection y mass assignment.
- CORS por allowlist.
- Cookies Secure, HttpOnly, SameSite si se usan sesiones/tokens en cookies.
- Secretos por variables de entorno/secret manager; nunca en Git ni logs.
- Rotación y revocación de sesiones/tokens.
- Recuperación de cuenta con tokens de un solo uso y expiración.

## 5. Datos personales y Colombia

- Diseñar tratamiento compatible con Ley 1581 de 2012 y reglamentación colombiana aplicable: autorización, finalidad, minimización, derechos del titular, seguridad, retención y gestión de incidentes.
- No afirmar cumplimiento legal automático; preparar avisos, políticas y procesos para revisión legal.
- Consentimiento separado para marketing y comunicaciones transaccionales cuando corresponda.
- Registrar preferencias y opt-out de comunicaciones promocionales.
- Retención configurable y política de eliminación/anonimización compatible con obligaciones legales.

## 6. Auditoría

Registrar:
- actor;
- tenant/contexto;
- acción;
- entidad y referencia;
- timestamp;
- motivo;
- estado anterior/nuevo cuando aplique;
- correlación/request ID;
- resultado.

No guardar secretos, tokens, contraseñas ni datos sensibles innecesarios en logs.

## 7. Seguridad de entrega

- Dependabot o equivalente.
- Escaneo de dependencias, secretos e imágenes.
- SBOM cuando sea viable.
- Contenedores no-root, imágenes base mínimas y fijadas.
- Healthchecks y límites de recursos.
- Backups cifrados y pruebas de restauración.
