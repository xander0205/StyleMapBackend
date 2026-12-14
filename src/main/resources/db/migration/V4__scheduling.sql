-- Fase 4: scheduling contextual (ADR-0003, ADR-0011).
-- Todo cuelga de operating_context. Las exclusiones de solapamiento son SIEMPRE compuestas por
-- (operating_context_id, professional_user_id, ...): nunca existe una exclusion global por profesional.
-- Se modelan por separado: jornada (work_shift), disponibilidad publicada (availability_rule + availability_extra),
-- bloqueo (schedule_block), ausencia (professional_time_off) y cierre del contexto (schedule_closure).
-- Minutos del dia: 0..1440 en la zona horaria IANA del contexto. Sin jornadas que crucen medianoche (PENDIENTE).

-- ============ Jornada laboral: franja acordada en un negocio (solo BUSINESS_BRANCH) ============
CREATE TABLE work_shift (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID        NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID        NOT NULL,
    branch_id             UUID        NOT NULL,
    professional_user_id  UUID        NOT NULL REFERENCES user_account (id),
    weekday               SMALLINT    NOT NULL,           -- ISO 8601: 1 = lunes .. 7 = domingo
    start_min             SMALLINT    NOT NULL,
    end_min               SMALLINT    NOT NULL,
    valid_from            DATE        NOT NULL,
    valid_to              DATE,                           -- NULL = sin fecha de fin
    created_by            UUID        NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_ws_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
    CONSTRAINT ck_ws_weekday CHECK (weekday BETWEEN 1 AND 7),
    CONSTRAINT ck_ws_minutes CHECK (start_min >= 0 AND end_min <= 1440 AND start_min < end_min),
    CONSTRAINT ck_ws_validity CHECK (valid_to IS NULL OR valid_to >= valid_from),
    -- Solapamiento prohibido SOLO dentro del mismo contexto y profesional.
    CONSTRAINT ex_ws_overlap_in_context EXCLUDE USING gist (
        operating_context_id WITH =, professional_user_id WITH =, weekday WITH =,
        int4range(start_min, end_min) WITH &&, daterange(valid_from, valid_to, '[]') WITH &&)
);
CREATE INDEX ix_ws_professional ON work_shift (professional_user_id);

-- ============ Disponibilidad publicada recurrente (ambos tipos de contexto) ============
-- En BUSINESS_BRANCH solo es reservable la interseccion con la jornada: una jornada NO es disponibilidad
-- y una disponibilidad fuera de jornada no produce franjas.
CREATE TABLE availability_rule (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID        NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID,                           -- NULL en contexto INDEPENDENT
    professional_user_id  UUID        NOT NULL REFERENCES user_account (id),
    weekday               SMALLINT    NOT NULL,
    start_min             SMALLINT    NOT NULL,
    end_min               SMALLINT    NOT NULL,
    valid_from            DATE        NOT NULL,
    valid_to              DATE,
    created_by            UUID        NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_ar_weekday CHECK (weekday BETWEEN 1 AND 7),
    CONSTRAINT ck_ar_minutes CHECK (start_min >= 0 AND end_min <= 1440 AND start_min < end_min),
    CONSTRAINT ck_ar_validity CHECK (valid_to IS NULL OR valid_to >= valid_from),
    CONSTRAINT ex_ar_overlap_in_context EXCLUDE USING gist (
        operating_context_id WITH =, professional_user_id WITH =, weekday WITH =,
        int4range(start_min, end_min) WITH &&, daterange(valid_from, valid_to, '[]') WITH &&)
);
CREATE INDEX ix_ar_professional ON availability_rule (professional_user_id);

-- ============ Intervalos concretos (instantes UTC) ============
-- availability_extra: disponibilidad publicada puntual adicional (p. ej. un domingo especial).
CREATE TABLE availability_extra (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID        NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID,
    professional_user_id  UUID        NOT NULL REFERENCES user_account (id),
    period                TSTZRANGE   NOT NULL,
    created_by            UUID        NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_ax_period CHECK (NOT isempty(period) AND lower_inc(period) AND NOT upper_inc(period)),
    CONSTRAINT ex_ax_overlap_in_context EXCLUDE USING gist (
        operating_context_id WITH =, professional_user_id WITH =, period WITH &&)
);

-- schedule_block: intervalo no reservable de un profesional dentro de un contexto.
CREATE TABLE schedule_block (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID         NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID,
    professional_user_id  UUID         NOT NULL REFERENCES user_account (id),
    period                TSTZRANGE    NOT NULL,
    reason                VARCHAR(200),
    created_by            UUID         NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_sb_period CHECK (NOT isempty(period) AND lower_inc(period) AND NOT upper_inc(period))
);

-- professional_time_off: ausencia del profesional en ESTE contexto (no se propaga a otros contextos).
CREATE TABLE professional_time_off (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID         NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID,
    professional_user_id  UUID         NOT NULL REFERENCES user_account (id),
    period                TSTZRANGE    NOT NULL,
    reason                VARCHAR(200),
    created_by            UUID         NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_to_period CHECK (NOT isempty(period) AND lower_inc(period) AND NOT upper_inc(period))
);

-- schedule_closure: el contexto completo no atiende (festivo, remodelacion).
CREATE TABLE schedule_closure (
    id                    UUID PRIMARY KEY,
    operating_context_id  UUID         NOT NULL REFERENCES operating_context (id),
    tenant_id             UUID,
    period                TSTZRANGE    NOT NULL,
    reason                VARCHAR(200),
    created_by            UUID         NOT NULL REFERENCES user_account (id),
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_sc_period CHECK (NOT isempty(period) AND lower_inc(period) AND NOT upper_inc(period))
);

CREATE INDEX ix_ax_ctx ON availability_extra USING gist (operating_context_id, period);
CREATE INDEX ix_sb_ctx ON schedule_block USING gist (operating_context_id, period);
CREATE INDEX ix_to_ctx ON professional_time_off USING gist (operating_context_id, period);
CREATE INDEX ix_sc_ctx ON schedule_closure USING gist (operating_context_id, period);
