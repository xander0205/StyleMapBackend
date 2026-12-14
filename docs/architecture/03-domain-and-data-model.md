# 03 — Modelo de dominio y datos

## 1. Enfoque

DDD pragmático, monolito modular. Separar identidad global, organización/tenant, contexto operativo, agenda, booking, colas, catálogo, marketplace, reputación, billing y notificaciones.

## 2. Entidades principales

### Identity
- `user_account`
- `user_profile`
- `role`, `permission`, `role_permission`
- `user_role_assignment` (alcance explícito)

### Organization / Tenant
- `tenant`
- `organization`
- `brand`
- `business`
- `branch`
- `business_membership`
- `branch_membership`

### Professional
- `professional_profile`
- `professional_specialty`
- `professional_portfolio`
- `professional_engagement`
- `branch_assignment`
- `professional_service`

### Context / Workspace
- `operating_context`: raíz de aislamiento operativo; tipo `BUSINESS_BRANCH` o `INDEPENDENT`.
- `professional_workspace`: workspace independiente del profesional.
- `business_professional`: relación profesional-negocio con estado y condiciones propias.
- El contexto independiente pertenece al profesional; el de negocio pertenece al tenant/sede.
- Cada cita, cola, disponibilidad, bloqueo y regla operativa debe apuntar a un `operating_context_id` o a un agregado de contexto claramente definido.

### Scheduling
- `work_shift`
- `availability_calendar`
- `availability_rule`
- `availability_exception`
- `schedule_block`
- `schedule_closure`
- `professional_time_off`
- `resource`
- `resource_assignment`

### Catalog
- `service_category`
- `service`
- `branch_service`
- `service_price_rule`
- `service_requirement`

### Booking
- `appointment`
- `appointment_item`
- `appointment_status_history`
- `appointment_hold`
- `appointment_cancellation`
- `idempotency_record`
- `appointment_payment`

### Queue / Attendance
- `queue`
- `queue_ticket`
- `queue_event`
- `queue_policy`
- `attendance_event`
- `waitlist_entry`

### Marketplace / Reputation
- `business_review`
- `professional_review`
- `review_response`
- `review_report`
- `review_reaction`
- `favorite_business`
- `followed_professional`
- `business_rating_aggregate`
- `professional_rating_aggregate`

### Billing / SaaS
- `plan`
- `plan_feature`
- `subscription`
- `subscription_history`
- `subscription_usage`
- `payment`
- `refund`
- `coupon`
- `promotion`

### Operations
- `customer_business_profile`
- `customer_note`
- `loyalty_account`
- `loyalty_transaction`
- `notification`
- `notification_preference`
- `outbox_event`
- `audit_log`

## 3. Reglas de integridad

- Todas las tablas empresariales llevan `tenant_id` cuando corresponda.
- Las entidades operativas llevan `operating_context_id`.
- FK compuestas o validaciones de dominio impiden cruzar tenant/contexto.
- Un usuario puede tener múltiples roles y relaciones en diferentes tenants.
- Un profesional tiene identidad global única; no crear cuentas duplicadas para su actividad independiente.
- No establecer `EXCLUDE` global de PostgreSQL para agenda solo por `professional_id`.
- Solapamientos incompatibles deben prevenirse por contexto y por recurso compartido real. Evaluar PostgreSQL range types + exclusion constraints compuestas por contexto/recurso, o locking transaccional equivalente.
- `appointment_item` conserva secuencia, duración, precio acordado y profesional asignado cuando aplique.
- Importes como `NUMERIC`, nunca `FLOAT`; guardar moneda ISO 4217.
- Timestamps en UTC; reglas y visualización en zona horaria IANA de la sede/contexto.
- Fechas de negocio interpretadas con zona horaria explícita.
- Soft delete solo donde tenga sentido; reservas y eventos históricos no se borran.

## 4. Modelo de disponibilidad

La consulta de disponibilidad recibe:
- contexto operativo;
- sede;
- servicio(s);
- rango de fechas;
- profesional opcional;
- recursos requeridos.

Calcula:
1. reglas recurrentes del contexto;
2. jornadas relevantes;
3. excepciones y ausencias;
4. bloqueos;
5. reservas/holds vigentes;
6. duración y buffers de servicios secuenciales;
7. recursos compartidos dentro del contexto.

La confirmación revalida dentro de transacción. La búsqueda inicial no garantiza el slot.

## 5. Colas

`queue` define contexto, sede, servicio/ámbito, estrategia (`PER_PROFESSIONAL`, `SHARED`), estado y política.
`queue_ticket` mantiene número, posición, prioridad legítima, estado, ETA estimada, cliente, servicios y profesional asignado cuando exista.
`queue_event` es append-only para auditar cada cambio.
`attendance_event` registra check-in, llamado, inicio, finalización, retraso, no-show y liberación.

Las estimaciones son rangos/probabilidades operativas, no promesas de hora exacta.

## 6. Migraciones

Flyway como fuente de verdad del esquema. Migraciones pequeñas, versionadas y probadas desde base vacía. Datos demo mediante perfil/seed separado de producción.
