# ADR-0015 — Notificaciones por outbox, planes con entitlements y pagos por adaptador

- Estado: Aceptado (2026-12-11), implementado en la Fase 8
- Relacionado: ADR-0006 (outbox), ADR-0012 (reservas), ADR-0013 (fila), ADR-0014 (reseñas)

## Notificaciones
1. **Outbox transaccional** (ya existente desde la Fase 1): cada módulo escribe el evento en `outbox_event` dentro de
   su transacción. Un **worker** (`NotificationWorker`) toma lotes con `FOR UPDATE SKIP LOCKED` y un *lease* de 5 min
   (seguro con varias instancias), procesa cada evento en su propia transacción y lo marca `SENT`.
2. **Idempotencia por entrega:** una fila `notification` por (evento, destinatario, canal) con índice único. Un
   reintento solo reenvía las entregas `PENDING/FAILED`; nunca duplica correos ni avisos in-app.
3. **Reintentos y dead-letter:** backoff exponencial (30 s, 1 min, 2 min…); al 6.º intento el evento queda `DEAD` con
   su último error. La plataforma lo ve y lo reencola.
4. **Canales por adaptador:** in-app (bandeja), correo (`EmailSender`: SMTP, local = Mailpit), push (`PushSender`, aún
   sin proveedor ni dispositivos). SMS/WhatsApp no tienen plantillas ni proveedor. Lo que no tiene proveedor queda
   `SKIPPED:NO_PROVIDER`: **nunca** se marca como enviado algo que no se envió.
5. **Plantillas versionadas** en BD (`notification_template`, es-CO) por evento y canal; se usa la versión activa
   mayor y la notificación guarda la versión usada.
6. **Preferencias** por categoría (turnos, recordatorios, fila, reseñas, pagos, cuenta) y canal. Seguridad de la
   cuenta no se puede desactivar. Valores por defecto en código (`Category.defaultEnabled`).
7. **Anti-spam:** dedup por `dedup_key` en el outbox; `QUEUE_ETA_UPDATED` no notifica (la pantalla en vivo ya lo
   muestra); recordatorio una sola vez por cita (`appointment_reminder`, 24 h antes, configurable).
8. **Privacidad:** cada aviso habla solo de su cita, turno, reseña o pago; nada de otras agendas o contextos.

## Planes y entitlements
- `plan` + `plan_feature` en BD: funciones (`EMAIL_NOTIFICATIONS`, `APPOINTMENT_DEPOSITS`) y límites
  (`MAX_BRANCHES`, `MAX_PROFESSIONALS`, `MAX_MONTHLY_APPOINTMENTS`). Ningún `if (plan == ...)` en el código: todo pasa
  por `Entitlements`.
- Planes semilla: Gratis (por defecto), Profesional y Empresarial. **Los precios de los planes pagos quedan sin
  definir** (el documento de producto pide no fijarlos); la plataforma los configura y hasta entonces no se compran.
- Los límites se aplican al **crear** (sedes, invitar profesionales). Nunca se borran datos que excedan un plan
  menor. El límite de reservas al mes es informativo: el cliente nunca queda sin reservar por el plan del negocio.
- Ciclo de vida: `ACTIVE` → vence → `GRACE` 7 días → vuelve al plan Gratis. Todo cambio va a `subscription_history`.

## Pagos
- Puerto `PaymentGateway`; único adaptador hoy: `MockPaymentGateway` (aprueba; `simulate=DECLINE` rechaza). No hay
  proveedor elegido (decisión de negocio pendiente: Wompi, PayU, Mercado Pago…). Un adaptador real se agrega
  implementando el puerto con credenciales sandbox por variables de entorno.
- Cobros y reembolsos idempotentes por `Idempotency-Key` (únicos por pagador / por pago).
- **Anticipos:** porcentaje por sede (`booking_policy.deposit_percent`, requiere plan con anticipos). El cliente lo
  paga desde Mis turnos. Si la cita se cancela, el worker lo **reembolsa automáticamente** (idempotente). El negocio
  puede reembolsar total o parcialmente; los pagos de plan solo los reembolsa la plataforma.

## Pendiente
Cupones, proveedor real de pagos y de push, SMS/WhatsApp, facturación electrónica, prorrateo al cambiar de plan,
contador materializado de uso (`subscription_usage`; hoy el uso se calcula al consultar).
