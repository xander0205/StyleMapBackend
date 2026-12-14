# ADR-0016 — Planes por tipo de cuenta, pago PSE y experiencia laboral verificada

Estado: aceptado (2026-12-11). Complementa ADR-0015.

## Contexto
El dueño del producto pidió, antes de la Fase 9:
- Planes separados para negocios (Free, Basic, Pro, Enterprise) y para profesionales (Free, Basic, Pro), administrables
  desde Plataforma (precio, límites y funciones que se activan o desactivan por plan). Precios iniciales de prueba.
- Suscripciones independientes: el plan de un profesional nunca se mezcla con el de un negocio. Si un negocio vincula a
  un profesional, este **siempre ocupa un cupo del negocio**, tenga o no plan propio, y su agenda independiente no cambia.
- Pago por **PSE** eligiendo el banco del pagador.
- Vínculo por correo: con correo corporativo es una cuenta nueva y separada; con el correo personal es la misma cuenta y
  el profesional cambia de vista ("Ver como") entre su perfil independiente y cada negocio.
- Experiencia laboral verificada: el profesional pide a un negocio actual o pasado que verifique su experiencia; el
  negocio la aprueba y puede dejar una reseña; el profesional decide si se muestran el negocio y la reseña.

## Decisión
1. `plan.audience` (BUSINESS | PROFESSIONAL) y un plan por defecto por tipo. Las funciones (`Feature`) declaran a qué
   tipo aplican; la plataforma no puede activar una función de otro tipo (422 `FEATURE_NOT_FOR_AUDIENCE`).
   - Negocio: FREE (2 sedes, 5 profesionales), BASIC, PRO, BUSINESS (mostrado como "Enterprise"). Se mantuvieron los
     límites del Free existente para no romper negocios y pruebas actuales.
   - Profesional: PRO_FREE (5 servicios independientes, 6 fotos), PRO_BASIC (15/15 y anticipos en su agenda), PRO_PLUS
     (ilimitado, 30 fotos, anticipos y perfil destacado en la búsqueda).
   - Precios: la migración deja los pagos en NULL (sin precio comercial); el seeder local pone precios de PRUEBA solo
     donde no hay precio. La plataforma los cambia en Plataforma > Planes.
2. `subscription` tiene sujeto negocio **o** profesional (`ck_subscription_subject`). El cupo `MAX_PROFESSIONALS` del
   negocio cuenta todos los vínculos activos, sin mirar el plan del profesional.
3. PSE por el adaptador `PaymentGateway` (`pseBanks`, `startPse`). El pago queda `PENDING` con `redirect_url`; el
   banco confirma (`settle`, idempotente: solo actúa sobre PENDING) y entonces se aplica lo pagado mediante el evento
   `PaymentApproved` (el plan, por `subscription_history.payment_id`, sin duplicar). Un trabajo vence los PENDING tras
   `stylemap.payments.pending-ttl` (30 min). El documento del pagador se envía a la pasarela y no se guarda.
   En local el `MockPaymentGateway` lista bancos con códigos ficticios `SIM-*` y una página de "banco simulado"
   (`/pagos/banco-simulado/:id`) para autorizar o rechazar. Proveedor real (PSE vía Wompi, PayU, ePayco, Mercado Pago
   u otro) y su webhook: **PENDIENTE de decisión**; el punto de entrada ya existe (`settleFromProvider`).
4. `work_history_claim`: PENDING → VERIFIED | REJECTED; WITHDRAWN por el profesional (nunca se borra). Una sola
   solicitud viva por profesional y negocio. El negocio (permiso STAFF_MANAGE en su contexto) puede corregir fechas al
   verificar y dejar calificación 1–5 y comentario. Visibilidad: `show_business` (por defecto sí) y `show_review` (por
   defecto no; solo si el negocio se muestra). El perfil público muestra cargo, periodo, meses y la reputación del
   profesional en ese negocio (reseñas publicadas de clientes con ese `business_id`).

5. Perfil gestionado por el negocio (correo corporativo): `professional_profile.managed_by_business_id`. El negocio
   (STAFF_MANAGE) crea la cuenta y la activa con `account_activation` (hash del token, 72 h, un solo uso; enlace por
   correo con `stylemap.web.base-url`). La cuenta gestionada no edita su perfil ni tiene plan, espacio independiente
   ni historial propios (409 `PROFILE_MANAGED_BY_BUSINESS`). Si el correo ya existe se usa la invitación normal, sin
   revelar si la cuenta existía.

## Consecuencias
- Pagos de planes, anticipos de sede y anticipos de la agenda independiente usan el mismo flujo CARD/PSE.
- Los anticipos de la agenda independiente solo los reembolsa el dueño de esa agenda.
- Pendiente: proveedor real de PSE, prorrateo y facturación electrónica.
