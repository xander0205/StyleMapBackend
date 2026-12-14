-- Fase 8: notificaciones (outbox -> worker -> canales) y facturacion (planes, entitlements, suscripciones, pagos).
-- Ver ADR-0015. Ningun proveedor real: email va a SMTP local (Mailpit) y los demas canales/pasarela son mock o
-- quedan "sin proveedor" (SKIPPED), nunca se marca como enviado algo que no se envio.

-- ---------------------------------------------------------------- Notificaciones

-- Plantillas versionadas por evento, canal y locale. La version activa es la mayor con active = true.
CREATE TABLE notification_template (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    event_type  VARCHAR(60)   NOT NULL,
    channel     VARCHAR(20)   NOT NULL,
    locale      VARCHAR(10)   NOT NULL DEFAULT 'es-CO',
    version     INT           NOT NULL DEFAULT 1,
    category    VARCHAR(20)   NOT NULL,
    title       VARCHAR(200)  NOT NULL,
    body        VARCHAR(2000) NOT NULL,
    active      BOOLEAN       NOT NULL DEFAULT true,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_template UNIQUE (event_type, channel, locale, version),
    CONSTRAINT ck_template_channel CHECK (channel IN ('IN_APP', 'EMAIL', 'PUSH', 'SMS', 'WHATSAPP')),
    CONSTRAINT ck_template_category CHECK (category IN ('BOOKING', 'REMINDER', 'QUEUE', 'REVIEW', 'ACCOUNT', 'BILLING'))
);

-- Bandeja in-app y registro de entrega de cada canal. Una fila por evento, destinatario y canal (idempotencia).
CREATE TABLE notification (
    id                UUID PRIMARY KEY,
    outbox_event_id   UUID          NOT NULL REFERENCES outbox_event (id),
    user_id           UUID REFERENCES user_account (id),
    email             VARCHAR(254),
    channel           VARCHAR(20)   NOT NULL,
    category          VARCHAR(20)   NOT NULL,
    event_type        VARCHAR(60)   NOT NULL,
    template_version  INT           NOT NULL,
    title             VARCHAR(200)  NOT NULL,
    body              VARCHAR(2000) NOT NULL,
    link              VARCHAR(300),
    status            VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    provider          VARCHAR(40),
    skip_reason       VARCHAR(60),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    sent_at           TIMESTAMPTZ,
    read_at           TIMESTAMPTZ,
    CONSTRAINT ck_notification_status CHECK (status IN ('PENDING', 'SENT', 'SKIPPED', 'FAILED')),
    CONSTRAINT ck_notification_channel CHECK (channel IN ('IN_APP', 'EMAIL', 'PUSH', 'SMS', 'WHATSAPP')),
    CONSTRAINT ck_notification_target CHECK (user_id IS NOT NULL OR email IS NOT NULL)
);
CREATE UNIQUE INDEX uq_notification_delivery ON notification (outbox_event_id, coalesce(user_id::text, email), channel);
CREATE INDEX ix_notification_inbox ON notification (user_id, created_at DESC) WHERE channel = 'IN_APP';
CREATE INDEX ix_notification_unread ON notification (user_id) WHERE channel = 'IN_APP' AND read_at IS NULL;

-- Preferencias por categoria y canal. Sin fila = valor por defecto del codigo (NotificationDefaults).
CREATE TABLE notification_preference (
    user_id     UUID        NOT NULL REFERENCES user_account (id),
    category    VARCHAR(20) NOT NULL,
    channel     VARCHAR(20) NOT NULL,
    enabled     BOOLEAN     NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, category, channel)
);


-- Recordatorios: una sola vez por cita y hora de inicio (si se reprograma, es otra cita).
CREATE TABLE appointment_reminder (
    appointment_id  UUID        PRIMARY KEY REFERENCES appointment (id),
    sent_for        TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO notification_template (event_type, channel, category, title, body) VALUES
 ('APPOINTMENT_CONFIRMED', 'IN_APP', 'BOOKING', 'Turno confirmado', 'Tu turno en {{place}} quedó confirmado para el {{when}} ({{services}}).'),
 ('APPOINTMENT_CONFIRMED', 'EMAIL', 'BOOKING', 'Tu turno en {{place}} está confirmado', 'Hola {{name}}, tu turno en {{place}} quedó confirmado para el {{when}}.\nServicios: {{services}}.\nPuedes verlo o cancelarlo en StyleMap, en Mis turnos.'),
 ('APPOINTMENT_CANCELLED', 'IN_APP', 'BOOKING', 'Turno cancelado', 'Tu turno en {{place}} del {{when}} fue cancelado.'),
 ('APPOINTMENT_CANCELLED', 'EMAIL', 'BOOKING', 'Tu turno en {{place}} fue cancelado', 'Hola {{name}}, tu turno en {{place}} del {{when}} fue cancelado. Puedes tomar otro turno en StyleMap.'),
 ('APPOINTMENT_RESCHEDULED', 'IN_APP', 'BOOKING', 'Turno reprogramado', 'Tu turno en {{place}} se movió al {{when}}.'),
 ('APPOINTMENT_RESCHEDULED', 'EMAIL', 'BOOKING', 'Tu turno en {{place}} cambió de hora', 'Hola {{name}}, tu turno en {{place}} ahora es el {{when}} ({{services}}).'),
 ('APPOINTMENT_REASSIGNED', 'IN_APP', 'BOOKING', 'Cambio de profesional', 'Tu turno del {{when}} en {{place}} ahora lo atiende {{professionals}}.'),
 ('APPOINTMENT_NO_SHOW', 'IN_APP', 'BOOKING', 'Turno marcado como no asistido', 'Tu turno del {{when}} en {{place}} se marcó como no asistido.'),
 ('APPOINTMENT_REMINDER', 'IN_APP', 'REMINDER', 'Recordatorio de turno', 'Te esperamos el {{when}} en {{place}} ({{services}}).'),
 ('APPOINTMENT_REMINDER', 'EMAIL', 'REMINDER', 'Recordatorio: tu turno en {{place}}', 'Hola {{name}}, te recordamos tu turno el {{when}} en {{place}} ({{services}}). Si no puedes ir, cancélalo en StyleMap para liberar el espacio.'),
 ('APPOINTMENT_REMINDER', 'PUSH', 'REMINDER', 'Turno {{when}}', '{{place}}: {{services}}'),
 ('APPOINTMENT_ADVANCE_OFFERED', 'IN_APP', 'BOOKING', 'Puedes adelantar tu turno', 'Se liberó tiempo en {{place}}. Si quieres llegar antes de tu turno del {{when}}, avisa en la sede.'),
 ('WAITLIST_SLOT_AVAILABLE', 'IN_APP', 'BOOKING', 'Se liberó un espacio', 'Hay un espacio disponible en {{place}}. Tómalo pronto, se asigna al primero que reserve.'),
 ('WAITLIST_SLOT_AVAILABLE', 'EMAIL', 'BOOKING', 'Se liberó un espacio en {{place}}', 'Hola {{name}}, se liberó un espacio en {{place}}. Entra a StyleMap para tomarlo; se asigna al primero que reserve.'),
 ('QUEUE_TICKET_CREATED', 'IN_APP', 'QUEUE', 'Estás en la fila', 'Tu turno {{ticket}} en {{place}} quedó en la fila de hoy.'),
 ('QUEUE_TICKET_APPROACHING', 'IN_APP', 'QUEUE', 'Tu turno se acerca', 'Tu turno {{ticket}} en {{place}} se acerca. Ve preparándote para llegar.'),
 ('QUEUE_TICKET_APPROACHING', 'PUSH', 'QUEUE', 'Tu turno se acerca', '{{place}}: turno {{ticket}}'),
 ('QUEUE_TICKET_CALLED', 'IN_APP', 'QUEUE', '¡Es tu turno!', 'Te llamaron en {{place}}: acércate ahora con el turno {{ticket}}.'),
 ('QUEUE_TICKET_CALLED', 'EMAIL', 'QUEUE', 'Es tu turno en {{place}}', 'Hola {{name}}, te llamaron en {{place}}. Acércate ahora con el turno {{ticket}}.'),
 ('QUEUE_TICKET_CALLED', 'PUSH', 'QUEUE', '¡Es tu turno!', '{{place}}: acércate con el turno {{ticket}}'),
 ('QUEUE_TICKET_NO_SHOW', 'IN_APP', 'QUEUE', 'Turno no atendido', 'Tu turno {{ticket}} en {{place}} se cerró porque no te presentaste a tiempo.'),
 ('QUEUE_TICKET_CANCELLED', 'IN_APP', 'QUEUE', 'Saliste de la fila', 'Tu turno {{ticket}} en {{place}} se cerró.'),
 ('REVIEW_RESPONDED', 'IN_APP', 'REVIEW', 'Respondieron tu reseña', '{{responder}} respondió tu reseña de {{place}}.'),
 ('REVIEW_CREATED', 'IN_APP', 'REVIEW', 'Nueva calificación', 'Un cliente te calificó con {{rating}}★ por una atención en {{place}}.'),
 ('REGISTRATION_ATTEMPT_EXISTING_EMAIL', 'EMAIL', 'ACCOUNT', 'Intento de registro con tu correo', 'Alguien intentó crear una cuenta en StyleMap con este correo, que ya tiene cuenta. Si fuiste tú, ingresa o recupera tu clave. Si no, puedes ignorar este mensaje.'),
 ('PAYMENT_APPROVED', 'IN_APP', 'BILLING', 'Pago aprobado', 'Se aprobó tu pago de {{amount}} ({{concept}}).'),
 ('PAYMENT_APPROVED', 'EMAIL', 'BILLING', 'Pago aprobado: {{amount}}', 'Hola {{name}}, se aprobó tu pago de {{amount}} por {{concept}}. Referencia: {{reference}}.'),
 ('PAYMENT_DECLINED', 'IN_APP', 'BILLING', 'Pago rechazado', 'Tu pago de {{amount}} ({{concept}}) fue rechazado. No se hizo ningún cobro.'),
 ('REFUND_ISSUED', 'IN_APP', 'BILLING', 'Reembolso registrado', 'Se registró un reembolso de {{amount}} ({{concept}}).'),
 ('REFUND_ISSUED', 'EMAIL', 'BILLING', 'Reembolso de {{amount}}', 'Hola {{name}}, registramos un reembolso de {{amount}} por {{concept}}. Referencia: {{reference}}.'),
 ('SUBSCRIPTION_CHANGED', 'IN_APP', 'BILLING', 'Plan actualizado', '{{business}} ahora está en el plan {{plan}}.'),
 ('SUBSCRIPTION_GRACE', 'IN_APP', 'BILLING', 'Tu plan venció', 'El plan {{plan}} de {{business}} venció. Tienes hasta el {{until}} para renovarlo antes de pasar al plan Gratis.'),
 ('SUBSCRIPTION_GRACE', 'EMAIL', 'BILLING', 'El plan de {{business}} venció', 'Hola {{name}}, el plan {{plan}} de {{business}} venció. Tienes hasta el {{until}} para renovarlo; después pasará al plan Gratis sin perder datos.'),
 ('SUBSCRIPTION_DOWNGRADED', 'IN_APP', 'BILLING', 'Pasaste al plan Gratis', '{{business}} pasó al plan Gratis porque el plan {{plan}} no se renovó. No se borró ningún dato.');

-- ---------------------------------------------------------------- Planes y entitlements

CREATE TABLE plan (
    code           VARCHAR(30)   PRIMARY KEY,
    name           VARCHAR(80)   NOT NULL,
    description    VARCHAR(300),
    -- Precio configurable por la plataforma. NULL = sin precio definido (no se puede comprar todavia).
    monthly_price  NUMERIC(12,2),
    currency       VARCHAR(3)    NOT NULL DEFAULT 'COP',
    is_default     BOOLEAN       NOT NULL DEFAULT false,
    active         BOOLEAN       NOT NULL DEFAULT true,
    sort_order     INT           NOT NULL DEFAULT 0,
    updated_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_plan_price CHECK (monthly_price IS NULL OR monthly_price >= 0)
);
CREATE UNIQUE INDEX uq_plan_default ON plan (is_default) WHERE is_default;

-- Funcion o limite por plan. limit_value NULL = ilimitado; enabled = false = la funcion no esta incluida.
CREATE TABLE plan_feature (
    plan_code    VARCHAR(30) NOT NULL REFERENCES plan (code),
    feature      VARCHAR(40) NOT NULL,
    enabled      BOOLEAN     NOT NULL DEFAULT true,
    limit_value  INT,
    PRIMARY KEY (plan_code, feature),
    CONSTRAINT ck_feature_limit CHECK (limit_value IS NULL OR limit_value >= 0)
);

-- Precios en NULL a proposito: el documento de producto pide no fijar precios comerciales todavia.
INSERT INTO plan (code, name, description, monthly_price, is_default, sort_order) VALUES
 ('FREE', 'Gratis', 'Para empezar: agenda, fila y reseñas para un negocio pequeño.', 0, true, 0),
 ('PRO', 'Profesional', 'Más sedes y profesionales, anticipos y recordatorios por correo.', NULL, false, 1),
 ('BUSINESS', 'Empresarial', 'Sin límites de sedes ni profesionales.', NULL, false, 2);

INSERT INTO plan_feature (plan_code, feature, enabled, limit_value) VALUES
 ('FREE', 'MAX_BRANCHES', true, 2),
 ('FREE', 'MAX_PROFESSIONALS', true, 5),
 ('FREE', 'MAX_MONTHLY_APPOINTMENTS', true, 300),
 ('FREE', 'EMAIL_NOTIFICATIONS', true, NULL),
 ('FREE', 'APPOINTMENT_DEPOSITS', false, NULL),
 ('PRO', 'MAX_BRANCHES', true, 5),
 ('PRO', 'MAX_PROFESSIONALS', true, 20),
 ('PRO', 'MAX_MONTHLY_APPOINTMENTS', true, 3000),
 ('PRO', 'EMAIL_NOTIFICATIONS', true, NULL),
 ('PRO', 'APPOINTMENT_DEPOSITS', true, NULL),
 ('BUSINESS', 'MAX_BRANCHES', true, NULL),
 ('BUSINESS', 'MAX_PROFESSIONALS', true, NULL),
 ('BUSINESS', 'MAX_MONTHLY_APPOINTMENTS', true, NULL),
 ('BUSINESS', 'EMAIL_NOTIFICATIONS', true, NULL),
 ('BUSINESS', 'APPOINTMENT_DEPOSITS', true, NULL);

-- Una suscripcion vigente por negocio. Sin fila = plan por defecto (Gratis).
CREATE TABLE subscription (
    id                    UUID PRIMARY KEY,
    tenant_id             UUID        NOT NULL REFERENCES tenant (id),
    business_id           UUID        NOT NULL REFERENCES business (id),
    plan_code             VARCHAR(30) NOT NULL REFERENCES plan (code),
    status                VARCHAR(20) NOT NULL,
    current_period_start  TIMESTAMPTZ NOT NULL,
    current_period_end    TIMESTAMPTZ,
    grace_until           TIMESTAMPTZ,
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    version               BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_subscription_business UNIQUE (business_id),
    CONSTRAINT ck_subscription_status CHECK (status IN ('ACTIVE', 'GRACE', 'CANCELLED'))
);

CREATE TABLE subscription_history (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    subscription_id  UUID        NOT NULL REFERENCES subscription (id),
    from_plan        VARCHAR(30),
    to_plan          VARCHAR(30) NOT NULL,
    from_status      VARCHAR(20),
    to_status        VARCHAR(20) NOT NULL,
    reason           VARCHAR(60) NOT NULL,
    payment_id       UUID,
    actor_user_id    UUID REFERENCES user_account (id),
    occurred_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_subscription_history ON subscription_history (subscription_id, occurred_at DESC);

-- ---------------------------------------------------------------- Pagos (pasarela por adaptador; local = mock)

ALTER TABLE booking_policy ADD COLUMN deposit_percent INT NOT NULL DEFAULT 0;
ALTER TABLE booking_policy ADD CONSTRAINT ck_bp_deposit CHECK (deposit_percent BETWEEN 0 AND 100);

CREATE TABLE payment (
    id                 UUID PRIMARY KEY,
    tenant_id          UUID          NOT NULL REFERENCES tenant (id),
    business_id        UUID          NOT NULL REFERENCES business (id),
    payer_user_id      UUID          NOT NULL REFERENCES user_account (id),
    purpose            VARCHAR(30)   NOT NULL,
    reference_id       UUID          NOT NULL,     -- cita (anticipo) o suscripcion
    description        VARCHAR(200)  NOT NULL,
    amount             NUMERIC(12,2) NOT NULL,
    refunded_amount    NUMERIC(12,2) NOT NULL DEFAULT 0,
    currency           VARCHAR(3)    NOT NULL,
    status             VARCHAR(30)   NOT NULL,
    provider           VARCHAR(30)   NOT NULL,
    provider_ref       VARCHAR(100),
    failure_reason     VARCHAR(200),
    idempotency_key    VARCHAR(100)  NOT NULL,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_payment_idem UNIQUE (payer_user_id, idempotency_key),
    CONSTRAINT ck_payment_purpose CHECK (purpose IN ('APPOINTMENT_DEPOSIT', 'SUBSCRIPTION')),
    CONSTRAINT ck_payment_status CHECK (status IN ('APPROVED', 'DECLINED', 'REFUNDED', 'PARTIALLY_REFUNDED')),
    CONSTRAINT ck_payment_amount CHECK (amount > 0 AND refunded_amount >= 0 AND refunded_amount <= amount)
);
CREATE INDEX ix_payment_business ON payment (business_id, created_at DESC);
CREATE INDEX ix_payment_reference ON payment (reference_id);

CREATE TABLE refund (
    id               UUID PRIMARY KEY,
    payment_id       UUID          NOT NULL REFERENCES payment (id),
    amount           NUMERIC(12,2) NOT NULL,
    reason           VARCHAR(300)  NOT NULL,
    status           VARCHAR(20)   NOT NULL,
    provider_ref     VARCHAR(100),
    idempotency_key  VARCHAR(100)  NOT NULL,
    requested_by     UUID REFERENCES user_account (id),            -- NULL = reembolso automatico (cancelacion)
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_refund_idem UNIQUE (payment_id, idempotency_key),
    CONSTRAINT ck_refund_amount CHECK (amount > 0),
    CONSTRAINT ck_refund_status CHECK (status IN ('SUCCEEDED', 'FAILED'))
);
