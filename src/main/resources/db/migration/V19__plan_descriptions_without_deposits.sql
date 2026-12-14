-- ADR-0024: StyleMap solo cobra la suscripcion; los planes dejan de anunciar "cobro de anticipos".
-- Solo cambia el texto visible, y solo si sigue siendo el original (si la plataforma ya lo edito, se respeta).
UPDATE plan SET description = 'Más sedes y profesionales, y más reservas al mes.', updated_at = now()
 WHERE code = 'PRO' AND description = 'Más sedes y profesionales, cobro de anticipos y más reservas al mes.';
UPDATE plan SET description = 'Para crecer: una sede más y más profesionales.', updated_at = now()
 WHERE code = 'BASIC' AND description = 'Para crecer: una sede más, más profesionales y cobro de anticipos.';
UPDATE plan SET description = 'Más servicios y más fotos en tu portafolio.', updated_at = now()
 WHERE code = 'PRO_BASIC' AND description = 'Más servicios y fotos, y cobro de anticipos en tu agenda.';
UPDATE plan SET description = 'Servicios ilimitados, portafolio ampliado y perfil destacado en la búsqueda.', updated_at = now()
 WHERE code = 'PRO_PLUS' AND description = 'Servicios ilimitados, anticipos, portafolio ampliado y perfil destacado en la búsqueda.';
