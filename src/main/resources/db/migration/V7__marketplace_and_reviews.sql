-- Fase 7: marketplace y reputacion (ADR-0014).
-- Una resena SIEMPRE nace de una atencion completada (cita o turno de fila) del propio cliente.
-- Un solo registro sirve a la vez para el agregado global del profesional y para el contextual (por sede).

CREATE TABLE review (
    id                    UUID PRIMARY KEY,
    target_type           VARCHAR(20)  NOT NULL,          -- BRANCH | PROFESSIONAL
    customer_user_id      UUID         NOT NULL REFERENCES user_account (id),
    appointment_id        UUID REFERENCES appointment (id),
    queue_ticket_id       UUID REFERENCES queue_ticket (id),
    operating_context_id  UUID         NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID,                           -- NULL en contexto INDEPENDENT
    business_id           UUID,
    branch_id             UUID,
    professional_user_id  UUID REFERENCES user_account (id),
    rating                SMALLINT     NOT NULL,
    comment               VARCHAR(1000),
    status                VARCHAR(20)  NOT NULL DEFAULT 'PUBLISHED',
    attended_at           TIMESTAMPTZ  NOT NULL,          -- cuando ocurrio la atencion (para "visita verificada")
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version               BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_review_target CHECK (target_type IN ('BRANCH', 'PROFESSIONAL')),
    CONSTRAINT ck_review_source CHECK ((appointment_id IS NULL) <> (queue_ticket_id IS NULL)),
    CONSTRAINT ck_review_shape CHECK (
        (target_type = 'BRANCH' AND branch_id IS NOT NULL AND professional_user_id IS NULL)
     OR (target_type = 'PROFESSIONAL' AND professional_user_id IS NOT NULL)),
    CONSTRAINT ck_review_rating CHECK (rating BETWEEN 1 AND 5),
    CONSTRAINT ck_review_status CHECK (status IN ('PUBLISHED', 'HIDDEN'))
);
-- Una resena por objetivo y atencion (sede una vez; cada profesional de la atencion una vez).
CREATE UNIQUE INDEX uq_review_appointment ON review (appointment_id, target_type, coalesce(professional_user_id, branch_id))
    WHERE appointment_id IS NOT NULL;
CREATE UNIQUE INDEX uq_review_ticket ON review (queue_ticket_id, target_type, coalesce(professional_user_id, branch_id))
    WHERE queue_ticket_id IS NOT NULL;
CREATE INDEX ix_review_branch ON review (branch_id, created_at DESC) WHERE target_type = 'BRANCH';
CREATE INDEX ix_review_professional ON review (professional_user_id, created_at DESC) WHERE target_type = 'PROFESSIONAL';
CREATE INDEX ix_review_customer ON review (customer_user_id);

-- Respuesta publica: la sede responde resenas de la sede; el profesional, las suyas. Una por resena.
CREATE TABLE review_response (
    review_id          UUID PRIMARY KEY REFERENCES review (id),
    responder_user_id  UUID          NOT NULL REFERENCES user_account (id),
    responder_role     VARCHAR(20)   NOT NULL,     -- BUSINESS | PROFESSIONAL
    body               VARCHAR(1000) NOT NULL,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_response_role CHECK (responder_role IN ('BUSINESS', 'PROFESSIONAL'))
);

-- Reportes para moderacion de plataforma. Un reporte abierto por persona y resena.
CREATE TABLE review_report (
    id                UUID PRIMARY KEY,
    review_id         UUID         NOT NULL REFERENCES review (id),
    reporter_user_id  UUID         NOT NULL REFERENCES user_account (id),
    reason            VARCHAR(30)  NOT NULL,
    details           VARCHAR(500),
    status            VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    resolution_note   VARCHAR(500),
    resolved_by       UUID REFERENCES user_account (id),
    resolved_at       TIMESTAMPTZ,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_report_reason CHECK (reason IN ('OFFENSIVE', 'FALSE', 'PERSONAL_DATA', 'SPAM', 'OTHER')),
    CONSTRAINT ck_report_status CHECK (status IN ('OPEN', 'KEPT', 'HIDDEN'))
);
CREATE UNIQUE INDEX uq_report_open ON review_report (review_id, reporter_user_id) WHERE status = 'OPEN';
CREATE INDEX ix_report_status ON review_report (status, created_at);

-- Favoritos (sedes) y profesionales seguidos. Privados del cliente.
CREATE TABLE favorite_branch (
    user_id     UUID        NOT NULL REFERENCES user_account (id),
    branch_id   UUID        NOT NULL REFERENCES branch (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, branch_id)
);

CREATE TABLE followed_professional (
    user_id               UUID        NOT NULL REFERENCES user_account (id),
    professional_user_id  UUID        NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, professional_user_id),
    CONSTRAINT ck_follow_self CHECK (user_id <> professional_user_id)
);

-- Busqueda por texto sin dependencias externas: indice trigram sobre nombres.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX ix_branch_name_trgm ON branch USING gin (lower(name) gin_trgm_ops);
CREATE INDEX ix_business_name_trgm ON business USING gin (lower(name) gin_trgm_ops);
CREATE INDEX ix_service_name_trgm ON service USING gin (lower(name) gin_trgm_ops);
