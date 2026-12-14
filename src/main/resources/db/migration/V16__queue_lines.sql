-- Filas por grupo de servicios dentro de la fila de una sede o de un profesional independiente (ADR-0021).
-- Ejemplo: "Corte y barba" agrupa Corte y Corte + Barba; "Color" agrupa Corte + Tinte. Los servicios sin grupo van
-- a la "Fila general" (la fila unica de siempre). Las filas que se quitan se desactivan; nunca se borran, porque
-- los turnos guardan a que fila entraron.
CREATE TABLE queue_line (
    id         UUID PRIMARY KEY,
    queue_id   UUID         NOT NULL REFERENCES queue (id),
    name       VARCHAR(80)  NOT NULL,
    position   INTEGER      NOT NULL,
    active     BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by UUID,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_queue_line_name CHECK (length(trim(name)) > 0)
);
CREATE UNIQUE INDEX uq_queue_line_name ON queue_line (queue_id, lower(name)) WHERE active;
CREATE INDEX ix_queue_line_queue ON queue_line (queue_id, position) WHERE active;

-- Un servicio pertenece como maximo a una fila de la cola. service_id es un servicio de sede o uno independiente.
CREATE TABLE queue_line_service (
    line_id    UUID NOT NULL REFERENCES queue_line (id),
    queue_id   UUID NOT NULL REFERENCES queue (id),
    service_id UUID NOT NULL,
    PRIMARY KEY (line_id, service_id)
);
CREATE UNIQUE INDEX uq_queue_line_service ON queue_line_service (queue_id, service_id);

-- Fila a la que entro el turno; NULL = fila general.
ALTER TABLE queue_ticket ADD COLUMN line_id UUID REFERENCES queue_line (id);
CREATE INDEX ix_ticket_line_day ON queue_ticket (queue_id, service_date, line_id);
