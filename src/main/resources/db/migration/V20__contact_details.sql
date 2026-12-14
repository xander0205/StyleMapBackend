-- Datos de contacto del usuario (pedido 2026-12-14). El correo principal sigue ligado a la cuenta y no se cambia aqui.
-- phone ya existia en user_profile. Solo los ve el propio usuario; no se exponen en vistas publicas ni de negocio.
ALTER TABLE user_profile ADD COLUMN address VARCHAR(250);
ALTER TABLE user_profile ADD COLUMN alt_email VARCHAR(254);
