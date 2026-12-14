-- StyleMap V1 - Fundacion transversal (Fase 1)
-- Convenciones:
--   * PK UUID generadas en la aplicacion o con gen_random_uuid() (PostgreSQL 13+).
--   * Timestamps TIMESTAMPTZ en UTC. Importes NUMERIC + moneda ISO 4217. Nunca FLOAT.
--   * Las tablas de negocio llevan tenant_id / operating_context_id (Fase 2+).
--   * PROHIBIDO crear EXCLUDE global de agenda solo por professional_id (ver ADR-0003).

-- btree_gist permite exclusion constraints COMPUESTAS por contexto/recurso + rango de tiempo (Fase 4/5).
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Auditoria append-only de acciones sensibles.
CREATE TABLE audit_log (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    occurred_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    actor_user_id         UUID,
    actor_type            VARCHAR(32)  NOT NULL,          -- USER | SYSTEM | PLATFORM_ADMIN
    tenant_id             UUID,
    operating_context_id  UUID,
    action                VARCHAR(100) NOT NULL,
    entity_type           VARCHAR(100) NOT NULL,
    entity_id             VARCHAR(100),
    reason                VARCHAR(500),
    previous_state        JSONB,
    new_state             JSONB,
    request_id            VARCHAR(64),
    outcome               VARCHAR(32)  NOT NULL           -- SUCCESS | DENIED | FAILED
);
CREATE INDEX ix_audit_log_tenant_time  ON audit_log (tenant_id, occurred_at DESC);
CREATE INDEX ix_audit_log_context_time ON audit_log (operating_context_id, occurred_at DESC);
CREATE INDEX ix_audit_log_entity       ON audit_log (entity_type, entity_id);

-- Impide modificar o borrar registros de auditoria.
CREATE FUNCTION audit_log_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_log es append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_log_immutable
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_immutable();

-- Transactional outbox: se escribe en la misma transaccion del caso de uso (worker en Fase 8).
CREATE TABLE outbox_event (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_type   VARCHAR(100) NOT NULL,
    aggregate_id     VARCHAR(100) NOT NULL,
    event_type       VARCHAR(100) NOT NULL,
    payload          JSONB        NOT NULL,
    dedup_key        VARCHAR(200) NOT NULL,
    tenant_id        UUID,
    occurred_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    status           VARCHAR(20)  NOT NULL DEFAULT 'PENDING',  -- PENDING | PROCESSING | SENT | DEAD
    attempts         INT          NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_error       VARCHAR(1000),
    processed_at     TIMESTAMPTZ,
    CONSTRAINT uq_outbox_dedup UNIQUE (dedup_key),
    CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING', 'PROCESSING', 'SENT', 'DEAD'))
);
CREATE INDEX ix_outbox_pending ON outbox_event (next_attempt_at) WHERE status = 'PENDING';

-- Idempotencia de comandos criticos (creacion/cancelacion de citas, turnos, pagos).
CREATE TABLE idempotency_record (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    scope            VARCHAR(100) NOT NULL,     -- p.ej. appointment.create
    principal_id     UUID         NOT NULL,
    idempotency_key  VARCHAR(100) NOT NULL,
    request_hash     VARCHAR(128) NOT NULL,
    response_status  INT,
    response_body    JSONB,
    resource_id      VARCHAR(100),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at       TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_idempotency UNIQUE (scope, principal_id, idempotency_key)
);
CREATE INDEX ix_idempotency_expires ON idempotency_record (expires_at);
