-- Reservar o tomar turno desde el perfil del profesional (ajuste previo a la Fase 9).
-- 1) Modalidad del espacio independiente: a domicilio del cliente o en el lugar del profesional, por franja.
-- 2) Lugar del profesional: la direccion solo se entrega a quien tiene cita o turno.
-- 3) Fila propia del profesional independiente (mismo motor de fila, contexto INDEPENDENT).

ALTER TABLE operating_context
    ADD COLUMN place_address     VARCHAR(250),
    ADD COLUMN place_reference   VARCHAR(250),
    ADD COLUMN home_service_area VARCHAR(250);

-- NULL = la franja sirve para ambas modalidades (y siempre NULL en sedes de negocio).
ALTER TABLE availability_rule
    ADD COLUMN service_mode VARCHAR(10),
    ADD CONSTRAINT ck_ar_service_mode CHECK (service_mode IS NULL OR service_mode IN ('AT_HOME', 'AT_PLACE'));

ALTER TABLE appointment
    ADD COLUMN service_mode    VARCHAR(10),
    ADD COLUMN service_address VARCHAR(250),
    ADD CONSTRAINT ck_appt_service_mode CHECK (service_mode IS NULL OR service_mode IN ('AT_HOME', 'AT_PLACE')),
    ADD CONSTRAINT ck_appt_home_address CHECK (service_mode IS DISTINCT FROM 'AT_HOME' OR service_address IS NOT NULL);

-- Fila del independiente: sin tenant ni sede.
ALTER TABLE queue ALTER COLUMN tenant_id DROP NOT NULL;
ALTER TABLE queue ALTER COLUMN branch_id DROP NOT NULL;
ALTER TABLE queue_ticket ALTER COLUMN tenant_id DROP NOT NULL;
ALTER TABLE queue_ticket ALTER COLUMN branch_id DROP NOT NULL;
ALTER TABLE queue_ticket_service ALTER COLUMN service_id DROP NOT NULL;
ALTER TABLE queue_ticket_service
    ADD COLUMN independent_service_id UUID REFERENCES independent_service (id),
    ADD CONSTRAINT ck_qts_service CHECK ((service_id IS NULL) <> (independent_service_id IS NULL));

-- La fila del independiente se abre por dia: si no se abrio hoy, no recibe turnos.
ALTER TABLE queue ADD COLUMN opened_on DATE;
