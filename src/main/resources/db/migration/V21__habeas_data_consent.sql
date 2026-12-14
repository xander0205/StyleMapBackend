-- Fase 11 (preproductivo). Habeas Data (Ley 1581 de 2012 y Decreto 1377 de 2013): prueba de la autorizacion previa,
-- expresa e informada para el tratamiento de datos personales. Una fila por aceptacion (historial, nunca se borra):
-- version de la politica aceptada, fecha (UTC), canal y la IP si se conoce. Las cuentas creadas antes de esta fase no
-- tienen filas: no se bloquean y pueden aceptar despues (POST /api/v1/me/privacy-consent).
CREATE TABLE user_data_consent (
    id              UUID         PRIMARY KEY,
    user_id         UUID         NOT NULL REFERENCES user_account (id),
    policy_version  VARCHAR(40)  NOT NULL,
    accepted_at     TIMESTAMPTZ  NOT NULL,
    channel         VARCHAR(10)  NOT NULL,
    ip              VARCHAR(64),
    CONSTRAINT ck_consent_channel CHECK (channel IN ('WEB', 'MOBILE'))
);
CREATE INDEX ix_consent_user ON user_data_consent (user_id, accepted_at DESC);
