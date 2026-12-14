-- StyleMap V3 - Profesionales, vinculos con negocios y catalogo (Fase 3)
-- Privacidad (doc 05): un negocio solo ve SU vinculo con el profesional; nunca los vinculos con otros negocios
-- ni el espacio independiente. Importes NUMERIC + ISO 4217.

-- ============ Professional ============
CREATE TABLE specialty (
    code  VARCHAR(40) PRIMARY KEY,
    name  VARCHAR(100) NOT NULL
);
INSERT INTO specialty (code, name) VALUES
 ('BARBERIA', 'Barberia'),
 ('CORTE_CABELLO', 'Corte de cabello'),
 ('COLORIMETRIA', 'Colorimetria'),
 ('PEINADOS', 'Peinados'),
 ('TRATAMIENTO_CAPILAR', 'Tratamiento capilar'),
 ('MANICURE', 'Manicure'),
 ('PEDICURE', 'Pedicure'),
 ('CEJAS_PESTANAS', 'Cejas y pestanas'),
 ('MAQUILLAJE', 'Maquillaje'),
 ('ESTETICA_FACIAL', 'Estetica facial'),
 ('DEPILACION', 'Depilacion'),
 ('MASAJES', 'Masajes');

-- Perfil profesional global: uno por identidad (no hay cuentas duplicadas por contexto).
CREATE TABLE professional_profile (
    user_id                 UUID PRIMARY KEY REFERENCES user_account (id),
    display_name            VARCHAR(120) NOT NULL,
    headline                VARCHAR(160),
    bio                     VARCHAR(2000),
    public_profile_enabled  BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version                 BIGINT       NOT NULL DEFAULT 0
);

CREATE TABLE professional_specialty (
    user_id         UUID        NOT NULL REFERENCES professional_profile (user_id),
    specialty_code  VARCHAR(40) NOT NULL REFERENCES specialty (code),
    PRIMARY KEY (user_id, specialty_code)
);

CREATE TABLE professional_portfolio_item (
    id           UUID PRIMARY KEY,
    user_id      UUID         NOT NULL REFERENCES professional_profile (user_id),
    title        VARCHAR(120) NOT NULL,
    description  VARCHAR(500),
    image_url    VARCHAR(500) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_portfolio_https CHECK (image_url LIKE 'https://%')
);
CREATE INDEX ix_portfolio_user ON professional_portfolio_item (user_id);

-- Vinculo profesional-negocio (professional_engagement / business_professional del doc 03).
-- Lo crea el negocio como invitacion; el profesional lo acepta. Cada vinculo vive en el tenant del negocio.
CREATE TABLE business_professional (
    id                    UUID PRIMARY KEY,
    tenant_id             UUID        NOT NULL,
    business_id           UUID        NOT NULL,
    professional_user_id  UUID        NOT NULL REFERENCES user_account (id),
    status                VARCHAR(20) NOT NULL DEFAULT 'INVITED',
    invited_by            UUID REFERENCES user_account (id),
    invited_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    responded_at          TIMESTAMPTZ,
    ended_at              TIMESTAMPTZ,
    version               BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_business_professional_tenant UNIQUE (tenant_id, id),
    CONSTRAINT fk_bp_business FOREIGN KEY (tenant_id, business_id) REFERENCES business (tenant_id, id),
    CONSTRAINT ck_bp_status CHECK (status IN ('INVITED', 'ACTIVE', 'DECLINED', 'ENDED'))
);
-- Un solo vinculo vigente por negocio y profesional.
CREATE UNIQUE INDEX uq_bp_current ON business_professional (business_id, professional_user_id)
    WHERE status IN ('INVITED', 'ACTIVE');
CREATE INDEX ix_bp_professional ON business_professional (professional_user_id);

-- Asignacion del profesional (via su vinculo) a sedes del MISMO negocio/tenant.
CREATE TABLE branch_assignment (
    id                        UUID PRIMARY KEY,
    tenant_id                 UUID        NOT NULL,
    branch_id                 UUID        NOT NULL,
    business_professional_id  UUID        NOT NULL,
    active                    BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_ba_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
    CONSTRAINT fk_ba_bp FOREIGN KEY (tenant_id, business_professional_id) REFERENCES business_professional (tenant_id, id),
    CONSTRAINT uq_branch_assignment UNIQUE (branch_id, business_professional_id)
);

-- ============ Catalog (por negocio) ============
CREATE TABLE service_category (
    id           UUID PRIMARY KEY,
    tenant_id    UUID         NOT NULL,
    business_id  UUID         NOT NULL,
    name         VARCHAR(100) NOT NULL,
    sort_order   INT          NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_service_category_tenant UNIQUE (tenant_id, id),
    CONSTRAINT fk_category_business FOREIGN KEY (tenant_id, business_id) REFERENCES business (tenant_id, id),
    CONSTRAINT uq_category_name UNIQUE (business_id, name)
);

CREATE TABLE service (
    id                 UUID PRIMARY KEY,
    tenant_id          UUID          NOT NULL,
    business_id        UUID          NOT NULL,
    category_id        UUID,
    name               VARCHAR(120)  NOT NULL,
    description        VARCHAR(1000),
    duration_minutes   INT           NOT NULL,
    buffer_before_min  INT           NOT NULL DEFAULT 0,
    buffer_after_min   INT           NOT NULL DEFAULT 0,
    base_price         NUMERIC(12,2) NOT NULL,
    currency           VARCHAR(3)    NOT NULL DEFAULT 'COP',
    active             BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version            BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uq_service_tenant UNIQUE (tenant_id, id),
    CONSTRAINT fk_service_business FOREIGN KEY (tenant_id, business_id) REFERENCES business (tenant_id, id),
    CONSTRAINT fk_service_category FOREIGN KEY (tenant_id, category_id) REFERENCES service_category (tenant_id, id),
    CONSTRAINT ck_service_duration CHECK (duration_minutes BETWEEN 5 AND 720),
    CONSTRAINT ck_service_buffers CHECK (buffer_before_min BETWEEN 0 AND 240 AND buffer_after_min BETWEEN 0 AND 240),
    CONSTRAINT ck_service_price CHECK (base_price >= 0),
    CONSTRAINT ck_service_currency CHECK (currency ~ '^[A-Z]{3}$')
);
CREATE INDEX ix_service_business ON service (business_id);

-- Oferta del servicio en una sede, con precio/duracion propios opcionales.
CREATE TABLE branch_service (
    id                 UUID PRIMARY KEY,
    tenant_id          UUID          NOT NULL,
    branch_id          UUID          NOT NULL,
    service_id         UUID          NOT NULL,
    price_override     NUMERIC(12,2),
    duration_override  INT,
    active             BOOLEAN       NOT NULL DEFAULT TRUE,
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT fk_bs_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
    CONSTRAINT fk_bs_service FOREIGN KEY (tenant_id, service_id) REFERENCES service (tenant_id, id),
    CONSTRAINT uq_branch_service UNIQUE (branch_id, service_id),
    CONSTRAINT ck_bs_price CHECK (price_override IS NULL OR price_override >= 0),
    CONSTRAINT ck_bs_duration CHECK (duration_override IS NULL OR duration_override BETWEEN 5 AND 720)
);

-- Que servicios realiza cada profesional dentro del negocio (habilidad contextual) y su precio propio opcional.
CREATE TABLE professional_service (
    id                        UUID PRIMARY KEY,
    tenant_id                 UUID          NOT NULL,
    business_professional_id  UUID          NOT NULL,
    service_id                UUID          NOT NULL,
    price_override            NUMERIC(12,2),
    duration_override         INT,
    active                    BOOLEAN       NOT NULL DEFAULT TRUE,
    updated_at                TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT fk_ps_bp FOREIGN KEY (tenant_id, business_professional_id) REFERENCES business_professional (tenant_id, id),
    CONSTRAINT fk_ps_service FOREIGN KEY (tenant_id, service_id) REFERENCES service (tenant_id, id),
    CONSTRAINT uq_professional_service UNIQUE (business_professional_id, service_id),
    CONSTRAINT ck_ps_price CHECK (price_override IS NULL OR price_override >= 0),
    CONSTRAINT ck_ps_duration CHECK (duration_override IS NULL OR duration_override BETWEEN 5 AND 720)
);

-- ============ Catalogo del espacio independiente (pertenece al profesional, no a un tenant) ============
CREATE TABLE independent_service (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID          NOT NULL REFERENCES operating_context (id),
    name                  VARCHAR(120)  NOT NULL,
    description           VARCHAR(1000),
    duration_minutes      INT           NOT NULL,
    price                 NUMERIC(12,2) NOT NULL,
    currency              VARCHAR(3)    NOT NULL DEFAULT 'COP',
    active                BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_is_duration CHECK (duration_minutes BETWEEN 5 AND 720),
    CONSTRAINT ck_is_price CHECK (price >= 0),
    CONSTRAINT ck_is_currency CHECK (currency ~ '^[A-Z]{3}$')
);
CREATE INDEX ix_independent_service_context ON independent_service (operating_context_id);
