-- StyleMap V9 - Planes para negocios y para profesionales, suscripciones independientes y pago PSE (ajuste Fase 8)
-- Cada negocio y cada profesional tiene SU suscripcion. El plan del profesional rige solo su espacio independiente;
-- el plan del negocio rige sus sedes. Un vinculo laboral no mezcla ni altera ninguno de los dos.
-- Precios: siguen en NULL en la migracion (no se fijan precios comerciales); los valores de prueba los pone el
-- seeder demo SOLO en el perfil local.

-- ---------------------------------------------------------------- Planes por publico

ALTER TABLE plan ADD COLUMN audience VARCHAR(20) NOT NULL DEFAULT 'BUSINESS';
ALTER TABLE plan ADD CONSTRAINT ck_plan_audience CHECK (audience IN ('BUSINESS', 'PROFESSIONAL'));
DROP INDEX uq_plan_default;
CREATE UNIQUE INDEX uq_plan_default ON plan (audience) WHERE is_default;

-- Negocios: Free, Basic, Pro, Enterprise. Profesionales: Free, Basic, Pro. Codigos existentes se conservan.
UPDATE plan SET name = 'Negocio Free', description = 'Para empezar: agenda, fila y reseñas para un negocio pequeño.', sort_order = 0 WHERE code = 'FREE';
UPDATE plan SET name = 'Negocio Pro', description = 'Más sedes y profesionales, cobro de anticipos y más reservas al mes.', sort_order = 2 WHERE code = 'PRO';
UPDATE plan SET name = 'Negocio Enterprise', description = 'Sin límites de sedes, profesionales ni reservas.', sort_order = 3 WHERE code = 'BUSINESS';

INSERT INTO plan (code, name, description, monthly_price, is_default, sort_order, audience) VALUES
 ('BASIC', 'Negocio Basic', 'Para crecer: una sede más, más profesionales y cobro de anticipos.', NULL, false, 1, 'BUSINESS'),
 ('PRO_FREE', 'Profesional Free', 'Tu perfil público y tu agenda independiente, sin costo.', 0, true, 10, 'PROFESSIONAL'),
 ('PRO_BASIC', 'Profesional Basic', 'Más servicios y fotos, y cobro de anticipos en tu agenda.', NULL, false, 11, 'PROFESSIONAL'),
 ('PRO_PLUS', 'Profesional Pro', 'Servicios ilimitados, anticipos, portafolio ampliado y perfil destacado en la búsqueda.', NULL, false, 12, 'PROFESSIONAL');

INSERT INTO plan_feature (plan_code, feature, enabled, limit_value) VALUES
 ('BASIC', 'MAX_BRANCHES', true, 3),
 ('BASIC', 'MAX_PROFESSIONALS', true, 10),
 ('BASIC', 'MAX_MONTHLY_APPOINTMENTS', true, 1000),
 ('BASIC', 'EMAIL_NOTIFICATIONS', true, NULL),
 ('BASIC', 'APPOINTMENT_DEPOSITS', true, NULL),
 ('PRO_FREE', 'MAX_INDEPENDENT_SERVICES', true, 5),
 ('PRO_FREE', 'MAX_PORTFOLIO_ITEMS', true, 6),
 ('PRO_FREE', 'INDEPENDENT_DEPOSITS', false, NULL),
 ('PRO_FREE', 'FEATURED_PROFILE', false, NULL),
 ('PRO_FREE', 'EMAIL_NOTIFICATIONS', true, NULL),
 ('PRO_BASIC', 'MAX_INDEPENDENT_SERVICES', true, 15),
 ('PRO_BASIC', 'MAX_PORTFOLIO_ITEMS', true, 15),
 ('PRO_BASIC', 'INDEPENDENT_DEPOSITS', true, NULL),
 ('PRO_BASIC', 'FEATURED_PROFILE', false, NULL),
 ('PRO_BASIC', 'EMAIL_NOTIFICATIONS', true, NULL),
 ('PRO_PLUS', 'MAX_INDEPENDENT_SERVICES', true, NULL),
 ('PRO_PLUS', 'MAX_PORTFOLIO_ITEMS', true, 30),
 ('PRO_PLUS', 'INDEPENDENT_DEPOSITS', true, NULL),
 ('PRO_PLUS', 'FEATURED_PROFILE', true, NULL),
 ('PRO_PLUS', 'EMAIL_NOTIFICATIONS', true, NULL);

-- ---------------------------------------------------------------- Suscripcion de negocio O de profesional

ALTER TABLE subscription ALTER COLUMN tenant_id DROP NOT NULL;
ALTER TABLE subscription ALTER COLUMN business_id DROP NOT NULL;
ALTER TABLE subscription ADD COLUMN professional_user_id UUID REFERENCES user_account (id);
ALTER TABLE subscription ADD CONSTRAINT ck_subscription_subject
    CHECK ((business_id IS NOT NULL AND tenant_id IS NOT NULL AND professional_user_id IS NULL)
        OR (business_id IS NULL AND tenant_id IS NULL AND professional_user_id IS NOT NULL));
CREATE UNIQUE INDEX uq_subscription_professional ON subscription (professional_user_id) WHERE professional_user_id IS NOT NULL;

-- ---------------------------------------------------------------- Pagos: PSE asincrono y pagos sin negocio

ALTER TABLE payment ALTER COLUMN tenant_id DROP NOT NULL;
ALTER TABLE payment ALTER COLUMN business_id DROP NOT NULL;
-- Contexto que recibe el pago (sede o espacio independiente); permite que el profesional gestione sus anticipos.
ALTER TABLE payment ADD COLUMN operating_context_id UUID REFERENCES operating_context (id);
-- Lo que se compra cuando aplica (codigo de plan), para aplicarlo al confirmarse un pago asincrono.
ALTER TABLE payment ADD COLUMN item_code VARCHAR(30);
-- Medio: CARD (simulada, sincrona) o PSE (redireccion al banco, se confirma despues).
ALTER TABLE payment ADD COLUMN method VARCHAR(20) NOT NULL DEFAULT 'CARD';
ALTER TABLE payment ADD COLUMN pse_bank_code VARCHAR(20);
ALTER TABLE payment ADD COLUMN pse_bank_name VARCHAR(100);
ALTER TABLE payment ADD COLUMN pse_person_type VARCHAR(10);
ALTER TABLE payment ADD COLUMN redirect_url VARCHAR(500);
ALTER TABLE payment ADD COLUMN settled_at TIMESTAMPTZ;
ALTER TABLE payment ADD CONSTRAINT ck_payment_method CHECK (method IN ('CARD', 'PSE'));
ALTER TABLE payment ADD CONSTRAINT ck_payment_person CHECK (pse_person_type IS NULL OR pse_person_type IN ('NATURAL', 'JURIDICA'));
ALTER TABLE payment DROP CONSTRAINT ck_payment_status;
ALTER TABLE payment ADD CONSTRAINT ck_payment_status
    CHECK (status IN ('PENDING', 'APPROVED', 'DECLINED', 'EXPIRED', 'REFUNDED', 'PARTIALLY_REFUNDED'));
CREATE INDEX ix_payment_pending ON payment (created_at) WHERE status = 'PENDING';
CREATE INDEX ix_payment_context ON payment (operating_context_id, created_at DESC);
UPDATE payment p SET operating_context_id = a.operating_context_id
FROM appointment a WHERE p.purpose = 'APPOINTMENT_DEPOSIT' AND a.id = p.reference_id AND p.operating_context_id IS NULL;
UPDATE payment p SET item_code = s.plan_code
FROM subscription s WHERE p.purpose = 'SUBSCRIPTION' AND s.id = p.reference_id AND p.item_code IS NULL AND p.status <> 'DECLINED';

-- Plantilla del aviso de pago pendiente que vence sin confirmarse.
INSERT INTO notification_template (event_type, channel, locale, version, category, title, body)
SELECT 'PAYMENT_EXPIRED', ch, 'es-CO', 1, 'BILLING', 'Pago no completado',
       'Tu pago de {{amount}} ({{concept}}) no se completó en el banco y quedó sin efecto. Puedes intentarlo de nuevo.'
FROM (VALUES ('IN_APP'), ('EMAIL')) AS c(ch);
