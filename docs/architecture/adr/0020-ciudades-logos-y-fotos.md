# ADR-0020: Catálogo de ciudades, logos de negocios y fotos de profesionales

- Estado: aceptado (2026-12-13)
- Contexto: Alexander pidió:
  - Elegir la ciudad en la búsqueda de forma interactiva, por ejemplo "cart" → "Cartagena, Bolívar".
  - Ver el logo de cada negocio y la foto de cada profesional, para identificar a quien se busca.

## Decisiones

### Ciudades
- La tabla `city` (V15) guarda el nombre, el departamento, un id estable (slug) y una clave de búsqueda sin tildes ni mayúsculas.
- La función `sm_search_key()` genera esa clave.
- La lista es curada: incluye todas las capitales y los municipios principales.
- `dane_code` solo se llena en las capitales, donde se conoce con certeza.
- El DIVIPOLA completo del DANE (1.122 municipios) queda PENDIENTE. Cargarlo exige descargar el archivo oficial.
- `branch.city` sigue siendo texto, para no romper nada. `branch.city_id` enlaza la sede con el catálogo:
  - Al crear una sede con `cityId`, se usa la ciudad del catálogo.
  - Si solo llega texto, se intenta reconocerlo.
  - Las sedes existentes se enlazaron en la migración.
- `GET /api/v1/public/cities?q=` es público y devuelve hasta 20 resultados, con el número de sedes activas de cada ciudad. El orden es:
  1. Ciudades cuyo nombre empieza por el texto.
  2. Ciudades con una palabra que empieza por el texto.
  3. Ciudades cuyo departamento coincide.
- La búsqueda de sedes y de profesionales acepta `cityId`. Además, el texto se compara sin tildes ("peluquería" encuentra "Peluqueria").

### Logos y fotos
- Las imágenes se guardan en `media_image` (bytea) y se sirven en `GET /api/v1/public/media/{id}`:
  - Con caché inmutable: cada imagen nueva tiene un id nuevo.
  - Con `Cross-Origin-Resource-Policy: cross-origin`.
- Solo se aceptan PNG y JPG reales: se revisan los bytes, no la extensión. SVG no se acepta.
- El backend recodifica cada imagen:
  - Elimina EXIF y GPS.
  - Rechaza imágenes de más de 8000 px por lado o de menos de 16 px.
  - Los logos caben en 512 px y conservan la transparencia.
  - Las fotos se recortan cuadradas a 640 px.
  - Ninguna queda por encima de 1 MB.
- Quién puede cambiar cada imagen:
  - El logo: quien tenga `BUSINESS_MANAGE` sobre el negocio.
  - La foto: el profesional.
  - La foto de las cuentas gestionadas: el negocio que las gestiona (`STAFF_MANAGE`).
- Cada cambio queda auditado. Al reemplazar una imagen se borra la anterior; no es historial de negocio.
- El navegador reduce la imagen antes de subirla (máximo 1600 px, respetando la orientación). Así una foto del iPhone pesa poco.
- Sin imagen, se muestran las iniciales sobre un color estable.

## Consecuencias
- Guardar las imágenes en la base es suficiente para el MVP y para los respaldos con `pg_dump`. Con mucho tráfico conviene moverlas a un almacenamiento de objetos con CDN (PENDIENTE).
- Las imágenes demo son ilustraciones generadas, no fotos de personas reales.
- En la app móvil todavía no se pueden subir fotos (PENDIENTE). Por ahora se suben desde la web; la app ya las muestra.
