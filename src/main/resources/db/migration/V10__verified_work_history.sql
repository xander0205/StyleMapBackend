-- StyleMap V10 - Experiencia laboral verificada (ajuste Fase 8)
-- El profesional, desde su perfil independiente, pide vincular un negocio donde trabaja o trabajo. El negocio la
-- verifica (o la rechaza) y puede dejar una reseña de su trabajo. El profesional decide si muestra el negocio y si
-- muestra esa reseña. Nada se borra: retirar una solicitud la marca WITHDRAWN.

CREATE TABLE work_history_claim (
    id                    UUID PRIMARY KEY,
    professional_user_id  UUID          NOT NULL REFERENCES user_account (id),
    tenant_id             UUID          NOT NULL REFERENCES tenant (id),
    business_id           UUID          NOT NULL REFERENCES business (id),
    role_title            VARCHAR(120)  NOT NULL,
    started_on            DATE          NOT NULL,
    ended_on              DATE,                                -- NULL = trabaja ahi actualmente
    status                VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    decided_by            UUID REFERENCES user_account (id),
    decided_at            TIMESTAMPTZ,
    reject_reason         VARCHAR(300),
    business_rating       SMALLINT,
    business_comment      VARCHAR(1000),
    reviewed_by           UUID REFERENCES user_account (id),
    reviewed_at           TIMESTAMPTZ,
    show_business         BOOLEAN       NOT NULL DEFAULT true,
    show_review           BOOLEAN       NOT NULL DEFAULT false,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version               BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ck_whc_status CHECK (status IN ('PENDING', 'VERIFIED', 'REJECTED', 'WITHDRAWN')),
    CONSTRAINT ck_whc_dates CHECK (ended_on IS NULL OR ended_on >= started_on),
    CONSTRAINT ck_whc_rating CHECK (business_rating IS NULL OR business_rating BETWEEN 1 AND 5)
);
-- Una solicitud viva (pendiente o verificada) por profesional y negocio.
CREATE UNIQUE INDEX uq_whc_live ON work_history_claim (professional_user_id, business_id) WHERE status IN ('PENDING', 'VERIFIED');
CREATE INDEX ix_whc_business ON work_history_claim (business_id, status, created_at DESC);

ALTER TABLE notification_template DROP CONSTRAINT ck_template_category;
ALTER TABLE notification_template ADD CONSTRAINT ck_template_category
    CHECK (category IN ('BOOKING', 'REMINDER', 'QUEUE', 'REVIEW', 'ACCOUNT', 'BILLING', 'WORK'));

INSERT INTO notification_template (event_type, channel, locale, version, category, title, body) VALUES
 ('WORK_HISTORY_REQUESTED', 'IN_APP', 'es-CO', 1, 'WORK', 'Solicitud de experiencia laboral',
  '{{professional}} pide que {{business}} verifique que trabajó como {{role}} ({{period}}).'),
 ('WORK_HISTORY_REQUESTED', 'EMAIL', 'es-CO', 1, 'WORK', '{{professional}} pide verificar su experiencia en {{business}}',
  'Hola {{name}}, {{professional}} pide que {{business}} verifique que trabajó como {{role}} ({{period}}). Revísalo en Negocio > Experiencia laboral.'),
 ('WORK_HISTORY_VERIFIED', 'IN_APP', 'es-CO', 1, 'WORK', 'Experiencia verificada',
  '{{business}} verificó tu experiencia como {{role}}. Tú decides si se muestra en tu perfil.'),
 ('WORK_HISTORY_VERIFIED', 'EMAIL', 'es-CO', 1, 'WORK', '{{business}} verificó tu experiencia',
  'Hola {{name}}, {{business}} verificó tu experiencia como {{role}} ({{period}}). Tú decides si se muestra en tu perfil.'),
 ('WORK_HISTORY_REJECTED', 'IN_APP', 'es-CO', 1, 'WORK', 'Experiencia no verificada',
  '{{business}} no pudo verificar tu experiencia como {{role}}.'),
 ('WORK_HISTORY_REVIEWED', 'IN_APP', 'es-CO', 1, 'WORK', 'Nueva reseña de un negocio',
  '{{business}} dejó una reseña de tu trabajo. Tú decides si se muestra en tu perfil.');
