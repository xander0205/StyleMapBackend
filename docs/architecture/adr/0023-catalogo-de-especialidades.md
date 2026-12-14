# ADR-0023: Catálogo de 15 especialidades y máximo 5 por profesional

- Estado: aceptado (2026-12-14)
- Contexto: Alexander pidió:
  - Aclarar el campo "Titular" del perfil profesional.
  - Una lista de especialidades actualizada según lo más pedido en el mercado, de unas 15.
  - Que cada profesional pueda elegir como máximo 5.

## Decisiones
- **"Titular" pasa a llamarse "Título profesional".** El dato no cambia (`headline`, 160 caracteres). Es una frase
  libre que dice a qué se dedica y en qué se destaca, por ejemplo "Barbero especialista en degradados y barba". Se
  muestra bajo el nombre en las tarjetas y en el perfil público. Las especialidades son las etiquetas fijas que usan
  los filtros de búsqueda.
- **Catálogo curado de 15** (V18), en orden aproximado de demanda:
  1. Corte de cabello
  2. Barbería y barba
  3. Colorimetría y mechas
  4. Alisados y keratina (nueva)
  5. Peinados y cepillados
  6. Tratamientos capilares
  7. Manicure
  8. Uñas acrílicas, en gel y nail art (nueva)
  9. Pedicure y spa de pies
  10. Cejas y pestañas
  11. Maquillaje
  12. Limpieza facial y cuidado de la piel
  13. Depilación
  14. Masajes y spa
  15. Micropigmentación (nueva)
- **Sin pérdida de datos:** no se borra ni se renombra ningún código. Las 12 especialidades anteriores siguen con
  su código y solo cambian de nombre visible. Se agregan 3 códigos nuevos. La tabla gana `position` (orden) y
  `description` (qué incluye).
- **Máximo 5:** el servidor responde 422 `TOO_MANY_SPECIALTIES` si llegan más de 5. La web y la app desactivan las
  opciones restantes al llegar a 5 y muestran el contador (n/5). Ningún profesional existente tenía más de 3, así
  que nadie queda por encima del límite.
- **Fuente:** no se encontró un ranking público de servicios por demanda para Colombia o Latinoamérica. El orden se
  armó con notas del sector (Portafolio, Zenoti, La República) que destacan corte, barbería, color, alisados
  (keratina), uñas, cejas y pestañas, cuidado facial y estética. Es una decisión de producto revisable: el catálogo
  vive en una tabla y se puede ajustar con una migración.

## Consecuencias
- El buscador por especialidad sigue funcionando con los mismos códigos.
- El orden de las especialidades en tarjetas y perfiles sigue el del catálogo, no el alfabético.
- PENDIENTE: revisar el orden con datos reales de reservas de StyleMap cuando existan.
