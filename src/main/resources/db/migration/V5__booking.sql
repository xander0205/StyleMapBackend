-- Fase 5: reservas (ADR-0004, ADR-0012).
-- La no-superposicion de citas se garantiza en BD por (operating_context_id, professional_user_id, periodo):
-- una cita en Negocio A NO bloquea Negocio B ni el espacio independiente (ADR-0003).

-- Politica de reserva por contexto. Sin fila = valores por defecto de la aplicacion.
CREATE TABLE booking_policy (
    operating_context_id         UUID PRIMARY KEY REFERENCES operating_context (id),
    min_notice_minutes           INT         NOT NULL DEFAULT 60,
    cancellation_cutoff_minutes  INT         NOT NULL DEFAULT 120,
    hold_minutes                 INT         NOT NULL DEFAULT 10,
    updated_by                   UUID REFERENCES user_account (id),
    updated_at                   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_bp_notice CHECK (min_notice_minutes BETWEEN 0 AND 10080),
    CONSTRAINT ck_bp_cutoff CHECK (cancellation_cutoff_minutes BETWEEN 0 AND 10080),
    CONSTRAINT ck_bp_hold CHECK (hold_minutes BETWEEN 1 AND 60)
);

CREATE TABLE appointment (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID          NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID,                         -- NULL en contexto INDEPENDENT
    branch_id             UUID,
    customer_user_id      UUID          NOT NULL REFERENCES user_account (id),
    status                VARCHAR(30)   NOT NULL,
    starts_at             TIMESTAMPTZ   NOT NULL,       -- inicio del primer servicio
    ends_at               TIMESTAMPTZ   NOT NULL,       -- fin del ultimo servicio
    total_price           NUMERIC(12,2) NOT NULL,
    currency              VARCHAR(3)    NOT NULL,
    hold_expires_at       TIMESTAMPTZ,                  -- solo en HELD
    notes                 VARCHAR(500),
    rescheduled_from_id   UUID REFERENCES appointment (id),
    created_by            UUID          NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version               BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ck_appt_status CHECK (status IN ('HELD', 'CONFIRMED', 'CHECKED_IN', 'IN_PROGRESS', 'COMPLETED',
        'CANCELLED_BY_CUSTOMER', 'CANCELLED_BY_BUSINESS', 'CANCELLED_BY_PROFESSIONAL', 'NO_SHOW', 'EXPIRED', 'RESCHEDULED')),
    CONSTRAINT ck_appt_times CHECK (starts_at < ends_at),
    CONSTRAINT ck_appt_price CHECK (total_price >= 0),
    CONSTRAINT ck_appt_hold CHECK ((status = 'HELD') = (hold_expires_at IS NOT NULL)),
    CONSTRAINT fk_appt_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE INDEX ix_appt_context_start ON appointment (operating_context_id, starts_at);
CREATE INDEX ix_appt_customer ON appointment (customer_user_id, starts_at DESC);
CREATE INDEX ix_appt_hold ON appointment (hold_expires_at) WHERE status = 'HELD';

-- Servicios de la cita, en secuencia. period = tiempo ocupado (buffers incluidos).
CREATE TABLE appointment_item (
    id                      UUID PRIMARY KEY,
    appointment_id          UUID          NOT NULL REFERENCES appointment (id),
    operating_context_id    UUID          NOT NULL REFERENCES operating_context (id),
    sequence                SMALLINT      NOT NULL,
    service_id              UUID REFERENCES service (id),
    independent_service_id  UUID REFERENCES independent_service (id),
    service_name            VARCHAR(120)  NOT NULL,      -- copia historica
    professional_user_id    UUID          NOT NULL REFERENCES user_account (id),
    period                  TSTZRANGE     NOT NULL,
    service_starts_at       TIMESTAMPTZ   NOT NULL,
    service_ends_at         TIMESTAMPTZ   NOT NULL,
    duration_minutes        INT           NOT NULL,
    price                   NUMERIC(12,2) NOT NULL,      -- precio acordado
    currency                VARCHAR(3)    NOT NULL,
    assignment_mode         VARCHAR(20)   NOT NULL,      -- CUSTOMER_CHOICE | AUTOMATIC | STAFF
    assignment_reason       VARCHAR(300),
    occupies                BOOLEAN       NOT NULL DEFAULT TRUE,  -- false cuando la cita ya no ocupa agenda
    CONSTRAINT uq_item_sequence UNIQUE (appointment_id, sequence),
    CONSTRAINT ck_item_service CHECK ((service_id IS NULL) <> (independent_service_id IS NULL)),
    CONSTRAINT ck_item_mode CHECK (assignment_mode IN ('CUSTOMER_CHOICE', 'AUTOMATIC', 'STAFF')),
    CONSTRAINT ck_item_period CHECK (NOT isempty(period) AND lower_inc(period) AND NOT upper_inc(period)),
    -- Sin doble reserva del profesional DENTRO del mismo contexto. Nunca global.
    CONSTRAINT ex_item_no_double_booking EXCLUDE USING gist (
        operating_context_id WITH =, professional_user_id WITH =, period WITH &&) WHERE (occupies)
);
CREATE INDEX ix_item_appt ON appointment_item (appointment_id);
CREATE INDEX ix_item_professional ON appointment_item (professional_user_id);

-- Historial append-only de estados.
CREATE TABLE appointment_status_history (
    id                    BIGSERIAL PRIMARY KEY,
    appointment_id        UUID        NOT NULL REFERENCES appointment (id),
    operating_context_id  UUID        NOT NULL REFERENCES operating_context (id),
    from_status           VARCHAR(30),
    to_status             VARCHAR(30) NOT NULL,
    actor_user_id         UUID REFERENCES user_account (id),   -- NULL = sistema (p. ej. expiracion de hold)
    reason                VARCHAR(300),
    occurred_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_ash_appt ON appointment_status_history (appointment_id, occurred_at);

CREATE OR REPLACE FUNCTION forbid_history_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'appointment_status_history es append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ash_append_only BEFORE UPDATE OR DELETE ON appointment_status_history
    FOR EACH ROW EXECUTE FUNCTION forbid_history_change();
