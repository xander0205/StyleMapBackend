-- ADR-0023: catalogo curado de 15 especialidades; cada profesional elige como maximo 5 (se valida en el servidor).
-- No se borra ni se cambia ningun codigo: las especialidades que ya eligieron los profesionales se conservan.
ALTER TABLE specialty ADD COLUMN position SMALLINT NOT NULL DEFAULT 100;
ALTER TABLE specialty ADD COLUMN description VARCHAR(160);

UPDATE specialty SET name = 'Corte de cabello', position = 1, description = 'Cortes de dama, caballero y niños' WHERE code = 'CORTE_CABELLO';
UPDATE specialty SET name = 'Barbería y barba', position = 2, description = 'Degradados, perfilado y arreglo de barba' WHERE code = 'BARBERIA';
UPDATE specialty SET name = 'Colorimetría y mechas', position = 3, description = 'Tintes, mechas, balayage y matización' WHERE code = 'COLORIMETRIA';
INSERT INTO specialty (code, name, position, description) VALUES
 ('ALISADOS', 'Alisados y keratina', 4, 'Keratina, alisados progresivos y botox capilar');
UPDATE specialty SET name = 'Peinados y cepillados', position = 5, description = 'Cepillado, ondas y peinados para eventos' WHERE code = 'PEINADOS';
UPDATE specialty SET name = 'Tratamientos capilares', position = 6, description = 'Hidratación, reconstrucción y cuero cabelludo' WHERE code = 'TRATAMIENTO_CAPILAR';
UPDATE specialty SET name = 'Manicure', position = 7, description = 'Manicure tradicional y semipermanente' WHERE code = 'MANICURE';
INSERT INTO specialty (code, name, position, description) VALUES
 ('UNAS_ESCULPIDAS', 'Uñas acrílicas, en gel y nail art', 8, 'Esculpidas, press-on y decoración');
UPDATE specialty SET name = 'Pedicure y spa de pies', position = 9, description = 'Pedicure tradicional, semipermanente y spa' WHERE code = 'PEDICURE';
UPDATE specialty SET name = 'Cejas y pestañas', position = 10, description = 'Diseño y laminado de cejas, lifting y extensiones' WHERE code = 'CEJAS_PESTANAS';
UPDATE specialty SET name = 'Maquillaje', position = 11, description = 'Social, de novias y para eventos' WHERE code = 'MAQUILLAJE';
UPDATE specialty SET name = 'Limpieza facial y cuidado de la piel', position = 12, description = 'Limpiezas, hidratación y tratamientos faciales' WHERE code = 'ESTETICA_FACIAL';
UPDATE specialty SET name = 'Depilación', position = 13, description = 'Cera, hilo y depilación definitiva' WHERE code = 'DEPILACION';
UPDATE specialty SET name = 'Masajes y spa', position = 14, description = 'Relajantes, descontracturantes y spa' WHERE code = 'MASAJES';
INSERT INTO specialty (code, name, position, description) VALUES
 ('MICROPIGMENTACION', 'Micropigmentación', 15, 'Cejas, labios y delineado semipermanente');
