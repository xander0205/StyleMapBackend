-- StyleMap V2 - Identidad, control de acceso, tenancy y contextos operativos (Fase 2)
-- Ver ADR-0002 (multi-tenancy), ADR-0003 (contextos), ADR-0007 (autenticacion).

-- ============ Identity ============
CREATE TABLE user_account (
    id              UUID PRIMARY KEY,
    email           VARCHAR(254) NOT NULL,
    password_hash   VARCHAR(255) NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_login_at   TIMESTAMPTZ,
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_user_status CHECK (status IN ('ACTIVE', 'LOCKED', 'DISABLED')),
    CONSTRAINT ck_user_email_lower CHECK (email = lower(email))
);
CREATE UNIQUE INDEX uq_user_account_email ON user_account (email);

CREATE TABLE user_profile (
    user_id     UUID PRIMARY KEY REFERENCES user_account (id),
    full_name   VARCHAR(150) NOT NULL,
    phone       VARCHAR(30),
    locale      VARCHAR(10)  NOT NULL DEFAULT 'es-CO',
    timezone    VARCHAR(64)  NOT NULL DEFAULT 'America/Bogota',
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version     BIGINT       NOT NULL DEFAULT 0
);

-- Refresh tokens opacos: solo se guarda el hash. family_id agrupa rotaciones para detectar reutilizacion.
CREATE TABLE refresh_token (
    id           UUID PRIMARY KEY,
    user_id      UUID         NOT NULL REFERENCES user_account (id),
    family_id    UUID         NOT NULL,
    token_hash   VARCHAR(128) NOT NULL,
    issued_at    TIMESTAMPTZ  NOT NULL,
    expires_at   TIMESTAMPTZ  NOT NULL,
    rotated_at   TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ,
    revoke_reason VARCHAR(40),
    CONSTRAINT uq_refresh_token_hash UNIQUE (token_hash)
);
CREATE INDEX ix_refresh_token_family ON refresh_token (family_id);
CREATE INDEX ix_refresh_token_user ON refresh_token (user_id);

-- ============ Tenancy / Organization ============
CREATE TABLE tenant (
    id          UUID PRIMARY KEY,
    name        VARCHAR(150) NOT NULL,
    kind        VARCHAR(20)  NOT NULL,   -- ORGANIZATION | BUSINESS
    status      VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_tenant_kind CHECK (kind IN ('ORGANIZATION', 'BUSINESS')),
    CONSTRAINT ck_tenant_status CHECK (status IN ('ACTIVE', 'SUSPENDED'))
);

CREATE TABLE organization (
    id          UUID PRIMARY KEY,
    tenant_id   UUID         NOT NULL REFERENCES tenant (id),
    name        VARCHAR(150) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_organization_tenant UNIQUE (tenant_id, id)
);

CREATE TABLE brand (
    id               UUID PRIMARY KEY,
    tenant_id        UUID         NOT NULL,
    organization_id  UUID         NOT NULL,
    name             VARCHAR(150) NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_brand_tenant UNIQUE (tenant_id, id),
    -- FK compuesta: una marca nunca cruza de tenant.
    CONSTRAINT fk_brand_org FOREIGN KEY (tenant_id, organization_id) REFERENCES organization (tenant_id, id)
);

CREATE TABLE business (
    id          UUID PRIMARY KEY,
    tenant_id   UUID         NOT NULL REFERENCES tenant (id),
    brand_id    UUID,
    name        VARCHAR(150) NOT NULL,
    legal_name  VARCHAR(200),
    tax_id      VARCHAR(30),
    status      VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_business_tenant UNIQUE (tenant_id, id),
    CONSTRAINT fk_business_brand FOREIGN KEY (tenant_id, brand_id) REFERENCES brand (tenant_id, id),
    CONSTRAINT ck_business_status CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CLOSED'))
);

CREATE TABLE branch (
    id                     UUID PRIMARY KEY,
    tenant_id              UUID         NOT NULL,
    business_id            UUID         NOT NULL,
    name                   VARCHAR(150) NOT NULL,
    address_line           VARCHAR(250) NOT NULL,
    city                   VARCHAR(100) NOT NULL,
    country_code           VARCHAR(2)   NOT NULL DEFAULT 'CO',
    latitude               NUMERIC(9, 6),
    longitude              NUMERIC(9, 6),
    timezone               VARCHAR(64)  NOT NULL DEFAULT 'America/Bogota',
    appointments_enabled   BOOLEAN      NOT NULL DEFAULT TRUE,
    queue_enabled          BOOLEAN      NOT NULL DEFAULT FALSE,
    online_booking_enabled BOOLEAN      NOT NULL DEFAULT TRUE,
    status                 VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version                BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_branch_tenant UNIQUE (tenant_id, id),
    CONSTRAINT fk_branch_business FOREIGN KEY (tenant_id, business_id) REFERENCES business (tenant_id, id),
    CONSTRAINT ck_branch_status CHECK (status IN ('ACTIVE', 'CLOSED')),
    CONSTRAINT ck_branch_modes CHECK (appointments_enabled OR queue_enabled)
);
CREATE INDEX ix_branch_business ON branch (business_id);

-- ============ Operating context (raiz de aislamiento operativo, ADR-0003) ============
CREATE TABLE operating_context (
    id              UUID PRIMARY KEY,
    type            VARCHAR(20)  NOT NULL,     -- BUSINESS_BRANCH | INDEPENDENT
    tenant_id       UUID,                      -- solo BUSINESS_BRANCH
    branch_id       UUID,                      -- solo BUSINESS_BRANCH
    owner_user_id   UUID REFERENCES user_account (id),  -- solo INDEPENDENT (el profesional)
    display_name    VARCHAR(150) NOT NULL,
    timezone        VARCHAR(64)  NOT NULL DEFAULT 'America/Bogota',
    status          VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_context_type CHECK (type IN ('BUSINESS_BRANCH', 'INDEPENDENT')),
    CONSTRAINT ck_context_shape CHECK (
        (type = 'BUSINESS_BRANCH' AND tenant_id IS NOT NULL AND branch_id IS NOT NULL AND owner_user_id IS NULL)
     OR (type = 'INDEPENDENT' AND tenant_id IS NULL AND branch_id IS NULL AND owner_user_id IS NOT NULL)),
    CONSTRAINT fk_context_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE UNIQUE INDEX uq_context_branch ON operating_context (branch_id) WHERE type = 'BUSINESS_BRANCH';
-- Un unico espacio independiente por profesional (identidad global, sin cuentas duplicadas).
CREATE UNIQUE INDEX uq_context_independent_owner ON operating_context (owner_user_id) WHERE type = 'INDEPENDENT';

-- ============ Access control ============
CREATE TABLE permission (
    code         VARCHAR(60) PRIMARY KEY,
    description  VARCHAR(200) NOT NULL
);

CREATE TABLE role (
    code         VARCHAR(40) PRIMARY KEY,
    scope_type   VARCHAR(20) NOT NULL,   -- PLATFORM | ORGANIZATION | BUSINESS | BRANCH
    description  VARCHAR(200) NOT NULL,
    CONSTRAINT ck_role_scope CHECK (scope_type IN ('PLATFORM', 'ORGANIZATION', 'BUSINESS', 'BRANCH'))
);

CREATE TABLE role_permission (
    role_code        VARCHAR(40) NOT NULL REFERENCES role (code),
    permission_code  VARCHAR(60) NOT NULL REFERENCES permission (code),
    PRIMARY KEY (role_code, permission_code)
);

-- Alcance explicito: scope_id es el id de la organizacion, negocio o sede (NULL solo para PLATFORM).
CREATE TABLE user_role_assignment (
    id          UUID PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES user_account (id),
    role_code   VARCHAR(40) NOT NULL REFERENCES role (code),
    scope_type  VARCHAR(20) NOT NULL,
    tenant_id   UUID REFERENCES tenant (id),
    scope_id    UUID,
    granted_by  UUID REFERENCES user_account (id),
    granted_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at  TIMESTAMPTZ,
    CONSTRAINT ck_assignment_scope CHECK (
        (scope_type = 'PLATFORM' AND tenant_id IS NULL AND scope_id IS NULL)
     OR (scope_type <> 'PLATFORM' AND tenant_id IS NOT NULL AND scope_id IS NOT NULL))
);
CREATE UNIQUE INDEX uq_assignment_active ON user_role_assignment (user_id, role_code, COALESCE(scope_id, '00000000-0000-0000-0000-000000000000'::uuid))
    WHERE revoked_at IS NULL;
CREATE INDEX ix_assignment_user ON user_role_assignment (user_id) WHERE revoked_at IS NULL;

INSERT INTO permission (code, description) VALUES
 ('ORGANIZATION_READ',   'Ver organizacion, marcas y negocios'),
 ('ORGANIZATION_MANAGE', 'Administrar organizacion y marcas, crear negocios'),
 ('BUSINESS_READ',       'Ver datos del negocio'),
 ('BUSINESS_MANAGE',     'Administrar negocio y crear sedes'),
 ('BRANCH_READ',         'Ver datos de la sede'),
 ('BRANCH_MANAGE',       'Administrar configuracion de la sede'),
 ('STAFF_MANAGE',        'Asignar roles del equipo en el alcance'),
 ('SCHEDULE_READ',       'Ver agenda del contexto'),
 ('SCHEDULE_MANAGE',     'Administrar agenda del contexto'),
 ('AUDIT_READ',          'Consultar auditoria del alcance'),
 ('PLATFORM_ADMIN',      'Administracion de plataforma');

INSERT INTO role (code, scope_type, description) VALUES
 ('PLATFORM_ADMIN',     'PLATFORM',     'Administrador de plataforma'),
 ('ORGANIZATION_ADMIN', 'ORGANIZATION', 'Administrador de organizacion (todas sus marcas, negocios y sedes)'),
 ('BUSINESS_OWNER',     'BUSINESS',     'Propietario del negocio'),
 ('BUSINESS_ADMIN',     'BUSINESS',     'Administrador del negocio'),
 ('BRANCH_ADMIN',       'BRANCH',       'Administrador de sede'),
 ('BRANCH_RECEPTION',   'BRANCH',       'Recepcion de sede (opera agenda y filas)');

INSERT INTO role_permission (role_code, permission_code)
SELECT 'PLATFORM_ADMIN', code FROM permission;
INSERT INTO role_permission (role_code, permission_code)
SELECT 'ORGANIZATION_ADMIN', code FROM permission WHERE code <> 'PLATFORM_ADMIN';
INSERT INTO role_permission (role_code, permission_code)
SELECT 'BUSINESS_OWNER', code FROM permission WHERE code NOT IN ('PLATFORM_ADMIN', 'ORGANIZATION_MANAGE', 'ORGANIZATION_READ');
INSERT INTO role_permission (role_code, permission_code)
SELECT 'BUSINESS_ADMIN', code FROM permission WHERE code NOT IN ('PLATFORM_ADMIN', 'ORGANIZATION_MANAGE', 'ORGANIZATION_READ');
INSERT INTO role_permission (role_code, permission_code) VALUES
 ('BRANCH_ADMIN', 'BRANCH_READ'), ('BRANCH_ADMIN', 'BRANCH_MANAGE'), ('BRANCH_ADMIN', 'STAFF_MANAGE'),
 ('BRANCH_ADMIN', 'SCHEDULE_READ'), ('BRANCH_ADMIN', 'SCHEDULE_MANAGE'), ('BRANCH_ADMIN', 'AUDIT_READ'),
 ('BRANCH_RECEPTION', 'BRANCH_READ'), ('BRANCH_RECEPTION', 'SCHEDULE_READ'), ('BRANCH_RECEPTION', 'SCHEDULE_MANAGE');
