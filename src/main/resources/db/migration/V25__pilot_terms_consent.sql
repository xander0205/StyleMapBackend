-- Prueba piloto de 60 dias. La aceptacion de los terminos del piloto se guarda igual que la autorizacion de datos
-- (una fila por aceptacion, nunca se borra), pero como documento aparte: PRIVACY (politica de datos, Ley 1581) o
-- PILOT_TERMS (terminos de la prueba piloto). Las filas existentes son de la politica de datos.
ALTER TABLE user_data_consent ADD COLUMN document VARCHAR(20) NOT NULL DEFAULT 'PRIVACY';
ALTER TABLE user_data_consent ADD CONSTRAINT ck_consent_document CHECK (document IN ('PRIVACY', 'PILOT_TERMS'));
CREATE INDEX ix_consent_user_document ON user_data_consent (user_id, document, accepted_at DESC);
