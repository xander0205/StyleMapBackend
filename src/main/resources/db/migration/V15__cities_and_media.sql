-- Ajuste (2026-12-13): catalogo de ciudades de Colombia para la busqueda con autocompletar, y logos de negocios y
-- fotos de profesionales.
--
-- Ciudades: lista curada de capitales y municipios principales. No es todavia el DIVIPOLA completo del DANE
-- (1.122 municipios); dane_code solo se llena donde se conoce con certeza (capitales). branch.city se conserva como
-- texto para no romper nada, y branch.city_id enlaza con el catalogo cuando la ciudad se reconoce.
--
-- Imagenes: se guardan en la base (bytea), ya recodificadas por el backend (sin metadatos EXIF ni GPS, tamano
-- acotado). Es suficiente para el MVP; en produccion con mucho trafico conviene moverlas a un almacenamiento de objetos.

-- Clave de busqueda sin tildes ni mayusculas ("Bogotá" -> "bogota").
CREATE FUNCTION sm_search_key(t TEXT) RETURNS TEXT
    LANGUAGE sql IMMUTABLE PARALLEL SAFE RETURNS NULL ON NULL INPUT
    RETURN lower(translate(btrim(t), 'ÁÀÄÂÉÈËÊÍÌÏÎÓÒÖÔÚÙÜÛÑáàäâéèëêíìïîóòöôúùüûñ', 'AAAAEEEEIIIIOOOOUUUUNaaaaeeeeiiiioooouuuun'));

CREATE TABLE city (
    id          VARCHAR(80)  PRIMARY KEY,           -- slug estable: "cartagena-bolivar"
    name        VARCHAR(100) NOT NULL,
    department  VARCHAR(100) NOT NULL,
    dane_code   VARCHAR(5),
    capital     BOOLEAN      NOT NULL DEFAULT FALSE,
    search_key  VARCHAR(220) NOT NULL,              -- nombre y departamento sin tildes
    CONSTRAINT uq_city_name UNIQUE (name, department)
);
CREATE INDEX ix_city_search ON city (search_key text_pattern_ops);

CREATE TEMP TABLE city_seed (name TEXT, department TEXT, dane TEXT) ON COMMIT DROP;
INSERT INTO city_seed (name, department, dane) VALUES
 ('Bogotá', 'Bogotá, D.C.', '11001'),
 ('Medellín', 'Antioquia', '05001'), ('Bello', 'Antioquia', NULL), ('Itagüí', 'Antioquia', NULL),
 ('Envigado', 'Antioquia', NULL), ('Sabaneta', 'Antioquia', NULL), ('La Estrella', 'Antioquia', NULL),
 ('Caldas', 'Antioquia', NULL), ('Copacabana', 'Antioquia', NULL), ('Girardota', 'Antioquia', NULL),
 ('Rionegro', 'Antioquia', NULL), ('La Ceja', 'Antioquia', NULL), ('Marinilla', 'Antioquia', NULL),
 ('El Retiro', 'Antioquia', NULL), ('Guarne', 'Antioquia', NULL), ('Apartadó', 'Antioquia', NULL),
 ('Turbo', 'Antioquia', NULL), ('Caucasia', 'Antioquia', NULL), ('Santa Fe de Antioquia', 'Antioquia', NULL),
 ('Guatapé', 'Antioquia', NULL), ('Jardín', 'Antioquia', NULL),
 ('Barranquilla', 'Atlántico', '08001'), ('Soledad', 'Atlántico', NULL), ('Malambo', 'Atlántico', NULL),
 ('Puerto Colombia', 'Atlántico', NULL), ('Galapa', 'Atlántico', NULL), ('Sabanalarga', 'Atlántico', NULL),
 ('Cartagena', 'Bolívar', '13001'), ('Magangué', 'Bolívar', NULL), ('Turbaco', 'Bolívar', NULL),
 ('Arjona', 'Bolívar', NULL), ('El Carmen de Bolívar', 'Bolívar', NULL), ('Mompox', 'Bolívar', NULL),
 ('Tunja', 'Boyacá', '15001'), ('Duitama', 'Boyacá', NULL), ('Sogamoso', 'Boyacá', NULL),
 ('Chiquinquirá', 'Boyacá', NULL), ('Paipa', 'Boyacá', NULL), ('Villa de Leyva', 'Boyacá', NULL),
 ('Manizales', 'Caldas', '17001'), ('Villamaría', 'Caldas', NULL), ('La Dorada', 'Caldas', NULL),
 ('Chinchiná', 'Caldas', NULL), ('Riosucio', 'Caldas', NULL),
 ('Florencia', 'Caquetá', '18001'), ('San Vicente del Caguán', 'Caquetá', NULL),
 ('Popayán', 'Cauca', '19001'), ('Santander de Quilichao', 'Cauca', NULL), ('Puerto Tejada', 'Cauca', NULL),
 ('Valledupar', 'Cesar', '20001'), ('Aguachica', 'Cesar', NULL), ('Agustín Codazzi', 'Cesar', NULL),
 ('Montería', 'Córdoba', '23001'), ('Cereté', 'Córdoba', NULL), ('Lorica', 'Córdoba', NULL),
 ('Sahagún', 'Córdoba', NULL), ('Montelíbano', 'Córdoba', NULL),
 ('Soacha', 'Cundinamarca', NULL), ('Chía', 'Cundinamarca', NULL), ('Zipaquirá', 'Cundinamarca', NULL),
 ('Facatativá', 'Cundinamarca', NULL), ('Fusagasugá', 'Cundinamarca', NULL), ('Girardot', 'Cundinamarca', NULL),
 ('Mosquera', 'Cundinamarca', NULL), ('Madrid', 'Cundinamarca', NULL), ('Funza', 'Cundinamarca', NULL),
 ('Cajicá', 'Cundinamarca', NULL), ('Cota', 'Cundinamarca', NULL), ('Tocancipá', 'Cundinamarca', NULL),
 ('Sopó', 'Cundinamarca', NULL), ('La Calera', 'Cundinamarca', NULL), ('Tenjo', 'Cundinamarca', NULL),
 ('Tabio', 'Cundinamarca', NULL), ('Villeta', 'Cundinamarca', NULL), ('Anapoima', 'Cundinamarca', NULL),
 ('La Mesa', 'Cundinamarca', NULL), ('Ubaté', 'Cundinamarca', NULL),
 ('Quibdó', 'Chocó', '27001'), ('Istmina', 'Chocó', NULL), ('Bahía Solano', 'Chocó', NULL), ('Nuquí', 'Chocó', NULL),
 ('Neiva', 'Huila', '41001'), ('Pitalito', 'Huila', NULL), ('Garzón', 'Huila', NULL), ('La Plata', 'Huila', NULL),
 ('Riohacha', 'La Guajira', '44001'), ('Maicao', 'La Guajira', NULL), ('Uribia', 'La Guajira', NULL),
 ('Fonseca', 'La Guajira', NULL),
 ('Santa Marta', 'Magdalena', '47001'), ('Ciénaga', 'Magdalena', NULL), ('Fundación', 'Magdalena', NULL),
 ('El Banco', 'Magdalena', NULL),
 ('Villavicencio', 'Meta', '50001'), ('Acacías', 'Meta', NULL), ('Granada', 'Meta', NULL),
 ('Puerto López', 'Meta', NULL), ('Restrepo', 'Meta', NULL),
 ('Pasto', 'Nariño', '52001'), ('Tumaco', 'Nariño', NULL), ('Ipiales', 'Nariño', NULL), ('Túquerres', 'Nariño', NULL),
 ('Cúcuta', 'Norte de Santander', '54001'), ('Ocaña', 'Norte de Santander', NULL),
 ('Pamplona', 'Norte de Santander', NULL), ('Villa del Rosario', 'Norte de Santander', NULL),
 ('Los Patios', 'Norte de Santander', NULL),
 ('Armenia', 'Quindío', '63001'), ('Calarcá', 'Quindío', NULL), ('Montenegro', 'Quindío', NULL),
 ('Quimbaya', 'Quindío', NULL), ('Salento', 'Quindío', NULL), ('Circasia', 'Quindío', NULL),
 ('La Tebaida', 'Quindío', NULL),
 ('Pereira', 'Risaralda', '66001'), ('Dosquebradas', 'Risaralda', NULL), ('Santa Rosa de Cabal', 'Risaralda', NULL),
 ('La Virginia', 'Risaralda', NULL),
 ('Bucaramanga', 'Santander', '68001'), ('Floridablanca', 'Santander', NULL), ('Girón', 'Santander', NULL),
 ('Piedecuesta', 'Santander', NULL), ('Barrancabermeja', 'Santander', NULL), ('San Gil', 'Santander', NULL),
 ('Socorro', 'Santander', NULL), ('Barichara', 'Santander', NULL),
 ('Sincelejo', 'Sucre', '70001'), ('Corozal', 'Sucre', NULL), ('Tolú', 'Sucre', NULL), ('Sampués', 'Sucre', NULL),
 ('Ibagué', 'Tolima', '73001'), ('Espinal', 'Tolima', NULL), ('Melgar', 'Tolima', NULL), ('Honda', 'Tolima', NULL),
 ('Mariquita', 'Tolima', NULL), ('Chaparral', 'Tolima', NULL),
 ('Cali', 'Valle del Cauca', '76001'), ('Palmira', 'Valle del Cauca', NULL), ('Buenaventura', 'Valle del Cauca', NULL),
 ('Tuluá', 'Valle del Cauca', NULL), ('Cartago', 'Valle del Cauca', NULL), ('Buga', 'Valle del Cauca', NULL),
 ('Jamundí', 'Valle del Cauca', NULL), ('Yumbo', 'Valle del Cauca', NULL), ('Candelaria', 'Valle del Cauca', NULL),
 ('Florida', 'Valle del Cauca', NULL), ('Zarzal', 'Valle del Cauca', NULL), ('Sevilla', 'Valle del Cauca', NULL),
 ('Arauca', 'Arauca', '81001'), ('Saravena', 'Arauca', NULL), ('Tame', 'Arauca', NULL),
 ('Yopal', 'Casanare', '85001'), ('Aguazul', 'Casanare', NULL), ('Villanueva', 'Casanare', NULL),
 ('Paz de Ariporo', 'Casanare', NULL),
 ('Mocoa', 'Putumayo', '86001'), ('Puerto Asís', 'Putumayo', NULL), ('Orito', 'Putumayo', NULL),
 ('San Andrés', 'San Andrés y Providencia', '88001'), ('Providencia', 'San Andrés y Providencia', NULL),
 ('Leticia', 'Amazonas', '91001'), ('Puerto Nariño', 'Amazonas', NULL),
 ('Inírida', 'Guainía', '94001'),
 ('San José del Guaviare', 'Guaviare', '95001'),
 ('Mitú', 'Vaupés', '97001'),
 ('Puerto Carreño', 'Vichada', '99001'), ('La Primavera', 'Vichada', NULL);

INSERT INTO city (id, name, department, dane_code, capital, search_key)
SELECT btrim(regexp_replace(sm_search_key(name || '-' || department), '[^a-z0-9]+', '-', 'g'), '-'),
       name, department, dane, dane IS NOT NULL, sm_search_key(name || ' ' || department)
FROM city_seed;

-- Sedes: enlace opcional con el catalogo. Las existentes se enlazan si su texto coincide con una ciudad.
ALTER TABLE branch ADD COLUMN city_id VARCHAR(80) REFERENCES city (id);
CREATE INDEX ix_branch_city ON branch (city_id);
UPDATE branch br SET city_id = c.id
FROM (SELECT DISTINCT ON (sm_search_key(name)) id, name FROM city ORDER BY sm_search_key(name), capital DESC, id) c
WHERE sm_search_key(br.city) = sm_search_key(c.name);

-- ============ Imagenes (logos y fotos) ============
CREATE TABLE media_image (
    id            UUID PRIMARY KEY,
    content_type  VARCHAR(20) NOT NULL,
    data          BYTEA       NOT NULL,
    byte_size     INTEGER     NOT NULL,
    width         INTEGER     NOT NULL,
    height        INTEGER     NOT NULL,
    created_by    UUID        REFERENCES user_account (id),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_media_type CHECK (content_type IN ('image/png', 'image/jpeg')),
    CONSTRAINT ck_media_size CHECK (byte_size > 0 AND byte_size <= 1048576)
);

ALTER TABLE business ADD COLUMN logo_image_id UUID REFERENCES media_image (id);
ALTER TABLE professional_profile ADD COLUMN photo_image_id UUID REFERENCES media_image (id);
