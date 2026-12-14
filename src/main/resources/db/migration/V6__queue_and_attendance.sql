-- Fase 6: fila virtual (turnos), no-show con liberacion parcial y lista de espera (ADR-0013).
-- Un turno de fila NO es una cita: vive en sus propias tablas y nunca se mezcla con la agenda publicada.

-- No-show: tolerancia y quien puede declararlo, por contexto.
ALTER TABLE booking_policy
    ADD COLUMN no_show_tolerance_minutes     INTEGER NOT NULL DEFAULT 10,
    ADD COLUMN professional_can_mark_no_show BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_bp_no_show CHECK (no_show_tolerance_minutes BETWEEN 0 AND 120);

-- Una fila por sede (su contexto). La estrategia se fija aqui (y por servicio), nunca la elige el cliente.
CREATE TABLE queue (
    id                            UUID PRIMARY KEY,
    operating_context_id          UUID        NOT NULL UNIQUE REFERENCES operating_context (id),
    tenant_id                     UUID        NOT NULL,
    branch_id                     UUID        NOT NULL UNIQUE REFERENCES branch (id),
    strategy                      VARCHAR(20) NOT NULL DEFAULT 'SHARED',
    allow_professional_choice     BOOLEAN     NOT NULL DEFAULT TRUE,
    status                        VARCHAR(10) NOT NULL DEFAULT 'OPEN',
    no_show_tolerance_minutes     INTEGER     NOT NULL DEFAULT 10,
    professional_can_mark_no_show BOOLEAN     NOT NULL DEFAULT FALSE,
    approach_positions            INTEGER     NOT NULL DEFAULT 2,
    eta_change_notify_minutes     INTEGER     NOT NULL DEFAULT 10,
    updated_by                    UUID,
    created_at                    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                    TIMESTAMPTZ NOT NULL DEFAULT now(),
    version                       BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT ck_queue_strategy CHECK (strategy IN ('PER_PROFESSIONAL', 'SHARED')),
    CONSTRAINT ck_queue_status CHECK (status IN ('OPEN', 'PAUSED', 'CLOSED')),
    CONSTRAINT ck_queue_numbers CHECK (no_show_tolerance_minutes BETWEEN 0 AND 120
        AND approach_positions BETWEEN 1 AND 10 AND eta_change_notify_minutes BETWEEN 1 AND 120)
);

-- Estrategia distinta para un servicio concreto de la sede.
CREATE TABLE queue_service_strategy (
    queue_id   UUID        NOT NULL REFERENCES queue (id) ON DELETE CASCADE,
    service_id UUID        NOT NULL REFERENCES service (id),
    strategy   VARCHAR(20) NOT NULL,
    PRIMARY KEY (queue_id, service_id),
    CONSTRAINT ck_qss_strategy CHECK (strategy IN ('PER_PROFESSIONAL', 'SHARED'))
);

CREATE TABLE queue_ticket (
    id                             UUID PRIMARY KEY,
    queue_id                       UUID         NOT NULL REFERENCES queue (id),
    operating_context_id           UUID         NOT NULL REFERENCES operating_context (id),
    tenant_id                      UUID         NOT NULL,
    branch_id                      UUID         NOT NULL REFERENCES branch (id),
    service_date                   DATE         NOT NULL,
    number                         INTEGER      NOT NULL,
    customer_user_id               UUID         NOT NULL REFERENCES user_account (id),
    strategy                       VARCHAR(20)  NOT NULL,
    preferred_professional_user_id UUID,
    assigned_professional_user_id  UUID,
    assignment_reason              VARCHAR(300),
    status                         VARCHAR(25)  NOT NULL,
    priority                       INTEGER      NOT NULL DEFAULT 0,
    priority_reason                VARCHAR(300),
    total_minutes                  INTEGER      NOT NULL,
    extra_minutes                  INTEGER      NOT NULL DEFAULT 0,
    joined_at                      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    called_at                      TIMESTAMPTZ,
    started_at                     TIMESTAMPTZ,
    finished_at                    TIMESTAMPTZ,
    eta_at                         TIMESTAMPTZ,
    eta_notified_at                TIMESTAMPTZ,
    approaching_notified           BOOLEAN      NOT NULL DEFAULT FALSE,
    updated_at                     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version                        BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_ticket_number UNIQUE (queue_id, service_date, number),
    CONSTRAINT ck_ticket_status CHECK (status IN ('WAITING', 'CALLED', 'IN_SERVICE', 'COMPLETED',
        'CANCELLED_BY_CUSTOMER', 'CANCELLED_BY_BUSINESS', 'NO_SHOW')),
    CONSTRAINT ck_ticket_strategy CHECK (strategy IN ('PER_PROFESSIONAL', 'SHARED')),
    CONSTRAINT ck_ticket_minutes CHECK (total_minutes > 0 AND extra_minutes BETWEEN 0 AND 240),
    CONSTRAINT ck_ticket_priority CHECK (priority BETWEEN 0 AND 10)
);

-- Un cliente tiene como maximo un turno activo por fila.
CREATE UNIQUE INDEX uq_ticket_active_customer ON queue_ticket (queue_id, customer_user_id)
    WHERE status IN ('WAITING', 'CALLED', 'IN_SERVICE');
-- Un profesional atiende (o tiene llamado) a un solo turno a la vez en el contexto: dos "llamar siguiente"
-- simultaneos no pueden asignarle dos personas.
CREATE UNIQUE INDEX uq_ticket_one_per_professional ON queue_ticket (operating_context_id, assigned_professional_user_id)
    WHERE status IN ('CALLED', 'IN_SERVICE');
CREATE INDEX ix_ticket_queue_day ON queue_ticket (queue_id, service_date, status);
CREATE INDEX ix_ticket_customer ON queue_ticket (customer_user_id, joined_at DESC);

CREATE TABLE queue_ticket_service (
    ticket_id        UUID         NOT NULL REFERENCES queue_ticket (id) ON DELETE CASCADE,
    sequence         INTEGER      NOT NULL,
    service_id       UUID         NOT NULL REFERENCES service (id),
    service_name     VARCHAR(160) NOT NULL,
    duration_minutes INTEGER      NOT NULL,
    PRIMARY KEY (ticket_id, sequence)
);

-- Bitacora append-only de la fila (turnos y cambios de la fila).
CREATE TABLE queue_event (
    id                   BIGSERIAL PRIMARY KEY,
    queue_id             UUID        NOT NULL REFERENCES queue (id),
    ticket_id            UUID REFERENCES queue_ticket (id),
    operating_context_id UUID        NOT NULL,
    event_type           VARCHAR(40) NOT NULL,
    from_status          VARCHAR(25),
    to_status            VARCHAR(25),
    actor_user_id        UUID,
    reason               VARCHAR(300),
    data                 JSONB,
    occurred_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_queue_event_ticket ON queue_event (ticket_id, id);

CREATE OR REPLACE FUNCTION forbid_queue_event_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'queue_event es append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_queue_event_append_only BEFORE UPDATE OR DELETE ON queue_event
    FOR EACH ROW EXECUTE FUNCTION forbid_queue_event_change();

-- Lista de espera de citas: "avisame si se libera algo de este servicio ese dia en esta franja".
CREATE TABLE waitlist_entry (
    id                   UUID PRIMARY KEY,
    operating_context_id UUID        NOT NULL REFERENCES operating_context (id),
    tenant_id            UUID        NOT NULL,
    branch_id            UUID        NOT NULL REFERENCES branch (id),
    customer_user_id     UUID        NOT NULL REFERENCES user_account (id),
    service_id           UUID        NOT NULL REFERENCES service (id),
    service_date         DATE        NOT NULL,
    from_time            TIME        NOT NULL,
    to_time              TIME        NOT NULL,
    status               VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
    offered_start        TIMESTAMPTZ,
    offered_professional_user_id UUID,
    notified_at          TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_wl_status CHECK (status IN ('ACTIVE', 'NOTIFIED', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT ck_wl_range CHECK (from_time < to_time)
);
CREATE UNIQUE INDEX uq_wl_active ON waitlist_entry (branch_id, customer_user_id, service_id, service_date)
    WHERE status = 'ACTIVE';
CREATE INDEX ix_wl_lookup ON waitlist_entry (operating_context_id, service_date, status, created_at);
