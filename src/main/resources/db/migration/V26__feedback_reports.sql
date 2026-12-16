-- Prueba piloto: comentarios y reportes de fallas enviados desde la web o la app por cualquier cuenta (cliente,
-- profesional o negocio). La plataforma los revisa y los marca en revision, corregidos o descartados. No se borran.
CREATE TABLE feedback_report (
    id             UUID          PRIMARY KEY,
    user_id        UUID          NOT NULL REFERENCES user_account (id),
    kind           VARCHAR(20)   NOT NULL,
    message        VARCHAR(2000) NOT NULL,
    page           VARCHAR(300),
    channel        VARCHAR(10)   NOT NULL,
    app_version    VARCHAR(40),
    status         VARCHAR(20)   NOT NULL DEFAULT 'OPEN',
    platform_note  VARCHAR(1000),
    created_at     TIMESTAMPTZ   NOT NULL,
    updated_at     TIMESTAMPTZ   NOT NULL,
    resolved_at    TIMESTAMPTZ,
    resolved_by    UUID          REFERENCES user_account (id),
    CONSTRAINT ck_feedback_kind CHECK (kind IN ('BUG', 'SUGGESTION', 'EXPERIENCE', 'OTHER')),
    CONSTRAINT ck_feedback_channel CHECK (channel IN ('WEB', 'MOBILE')),
    CONSTRAINT ck_feedback_status CHECK (status IN ('OPEN', 'IN_REVIEW', 'FIXED', 'DISMISSED'))
);
CREATE INDEX ix_feedback_user ON feedback_report (user_id, created_at DESC);
CREATE INDEX ix_feedback_status ON feedback_report (status, created_at);
