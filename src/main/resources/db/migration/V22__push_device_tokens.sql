-- Fase 11 (preproductivo). Tokens de notificaciones push de la app movil (Expo Push Service). Un token pertenece a un
-- solo usuario a la vez: si otra persona inicia sesion en el mismo telefono, el token pasa a esa persona. Se borra al
-- cerrar sesion o cuando Expo responde DeviceNotRegistered.
CREATE TABLE device_push_token (
    id            UUID         PRIMARY KEY,
    user_id       UUID         NOT NULL REFERENCES user_account (id),
    token         VARCHAR(255) NOT NULL,
    platform      VARCHAR(10)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    last_used_at  TIMESTAMPTZ,
    CONSTRAINT uq_device_push_token UNIQUE (token),
    CONSTRAINT ck_device_platform CHECK (platform IN ('ANDROID', 'IOS', 'WEB'))
);
CREATE INDEX ix_device_push_token_user ON device_push_token (user_id);

-- Pagos con proveedor real (Wompi): el webhook busca el pago por la referencia del proveedor.
CREATE INDEX ix_payment_provider_ref ON payment (provider, provider_ref);

-- Plantillas push para los avisos que conviene recibir en el telefono (copian el texto del aviso in-app vigente). Las
-- preferencias por categoria siguen aplicando: por defecto el push solo va activo para FILA y RECORDATORIOS.
INSERT INTO notification_template (id, event_type, channel, locale, version, category, title, body)
SELECT gen_random_uuid(), t.event_type, 'PUSH', t.locale, 1, t.category, t.title, left(t.body, 400)
FROM (SELECT DISTINCT ON (event_type) event_type, locale, category, title, body
      FROM notification_template
      WHERE channel = 'IN_APP' AND locale = 'es-CO' AND active
        AND event_type IN ('QUEUE_TICKET_CALLED', 'QUEUE_TICKET_CANCELLED', 'APPOINTMENT_CANCELLED', 'APPOINTMENT_RESCHEDULED',
                           'APPOINTMENT_REASSIGNED', 'APPOINTMENT_ADVANCE_OFFERED', 'WAITLIST_SLOT_AVAILABLE', 'PAYMENT_APPROVED',
                           'PAYMENT_DECLINED')
      ORDER BY event_type, version DESC) t
WHERE NOT EXISTS (SELECT 1 FROM notification_template p WHERE p.event_type = t.event_type AND p.channel = 'PUSH');
