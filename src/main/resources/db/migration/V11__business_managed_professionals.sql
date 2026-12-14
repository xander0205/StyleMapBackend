-- Perfil profesional gestionado por un negocio (cuenta creada con correo corporativo).
-- El negocio edita sus datos; la persona solo activa su cuenta y atiende en ese negocio. Su vinculo ocupa un cupo
-- del negocio. No tiene plan ni espacio independiente propios. Nada se borra: al terminar el vinculo la cuenta queda.
ALTER TABLE professional_profile
    ADD COLUMN managed_by_business_id UUID REFERENCES business (id),
    ADD COLUMN managed_since          TIMESTAMPTZ;
CREATE INDEX ix_pp_managed ON professional_profile (managed_by_business_id) WHERE managed_by_business_id IS NOT NULL;

-- Enlaces de activacion de cuenta: solo se guarda el hash del token; un solo uso y con vencimiento.
CREATE TABLE account_activation (
    id          UUID PRIMARY KEY,
    user_id     UUID         NOT NULL REFERENCES user_account (id),
    token_hash  VARCHAR(128) NOT NULL,
    created_by  UUID REFERENCES user_account (id),
    created_at  TIMESTAMPTZ  NOT NULL,
    expires_at  TIMESTAMPTZ  NOT NULL,
    used_at     TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ,
    CONSTRAINT uq_activation_token UNIQUE (token_hash)
);
CREATE INDEX ix_activation_user ON account_activation (user_id);

INSERT INTO notification_template (event_type, channel, locale, version, category, title, body) VALUES
 ('MANAGED_ACCOUNT_CREATED', 'EMAIL', 'es-CO', 1, 'ACCOUNT', 'Activa tu cuenta de {{business}} en StyleMap',
  'Hola {{name}}, {{business}} creó tu perfil profesional en StyleMap con este correo. Para activar tu cuenta y elegir tu clave entra a {{link}} (el enlace vence en 72 horas y sirve una sola vez). Tu perfil lo gestiona {{business}}.');
