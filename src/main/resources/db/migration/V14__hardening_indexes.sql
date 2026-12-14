-- Fase 10 (rendimiento): indices para los jobs que recorren toda la tabla cada pocos minutos.

-- Recordatorios y aviso de citas cruzadas: citas confirmadas que empiezan pronto.
CREATE INDEX ix_appt_upcoming ON appointment (starts_at) WHERE status IN ('CONFIRMED', 'CHECKED_IN');

-- Metricas y vista de plataforma del outbox: eventos atascados o muertos (pocos, en una tabla que crece mucho).
CREATE INDEX ix_outbox_attention ON outbox_event (status, occurred_at) WHERE status IN ('PROCESSING', 'DEAD');
