-- ADR-0022: codigo de llegada y tiempos reales de atencion (base de las metricas).
-- El cliente recibe un codigo al reservar una cita o al entrar a la fila. Al llegar, el profesional o la sede lo
-- ingresa para aceptar el servicio; desde ahi queda en atencion hasta que se cierra.

-- Codigo corto de 6 caracteres sin letras ni numeros que se confunden (0/O, 1/I/L, 5/S, 2/Z, 8/B, 6/G).
CREATE OR REPLACE FUNCTION sm_check_in_code() RETURNS VARCHAR(6) AS $$
DECLARE
    alphabet CONSTANT TEXT := 'ACDEFHJKMNPRTUVWXY3479';
    out TEXT := '';
BEGIN
    FOR i IN 1..6 LOOP
        out := out || substr(alphabet, 1 + floor(random() * length(alphabet))::INT, 1);
    END LOOP;
    RETURN out;
END;
$$ LANGUAGE plpgsql VOLATILE;

-- La default volatil se evalua por fila: las citas y turnos existentes tambien quedan con codigo.
ALTER TABLE appointment ADD COLUMN check_in_code VARCHAR(6) NOT NULL DEFAULT sm_check_in_code();
ALTER TABLE queue_ticket ADD COLUMN check_in_code VARCHAR(6) NOT NULL DEFAULT sm_check_in_code();

-- Como se acepto el servicio: CODE (con el codigo del cliente) o MANUAL (boton "Iniciar sin codigo").
ALTER TABLE appointment ADD COLUMN check_in_method VARCHAR(10)
    CONSTRAINT ck_appt_check_in_method CHECK (check_in_method IN ('CODE', 'MANUAL'));
ALTER TABLE queue_ticket ADD COLUMN check_in_method VARCHAR(10)
    CONSTRAINT ck_ticket_check_in_method CHECK (check_in_method IN ('CODE', 'MANUAL'));

-- Tiempos reales de la cita (el turno de fila ya tiene started_at y finished_at).
ALTER TABLE appointment ADD COLUMN service_started_at TIMESTAMPTZ;
ALTER TABLE appointment ADD COLUMN service_finished_at TIMESTAMPTZ;

-- Las citas ya atendidas toman sus tiempos del historial de estados (append-only).
UPDATE appointment a SET service_started_at = h.occurred_at, check_in_method = 'MANUAL'
FROM (SELECT appointment_id, min(occurred_at) occurred_at FROM appointment_status_history
      WHERE to_status = 'IN_PROGRESS' GROUP BY appointment_id) h
WHERE h.appointment_id = a.id;
UPDATE appointment a SET service_finished_at = h.occurred_at
FROM (SELECT appointment_id, min(occurred_at) occurred_at FROM appointment_status_history
      WHERE to_status = 'COMPLETED' GROUP BY appointment_id) h
WHERE h.appointment_id = a.id;
UPDATE queue_ticket SET check_in_method = 'MANUAL' WHERE started_at IS NOT NULL;

CREATE INDEX ix_appt_check_in_code ON appointment (check_in_code) WHERE status IN ('CONFIRMED', 'CHECKED_IN');
CREATE INDEX ix_ticket_check_in_code ON queue_ticket (check_in_code) WHERE status IN ('WAITING', 'CALLED');
