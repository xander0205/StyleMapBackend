-- Fase 11: enlace corto por sede (https://<dominio>/s/<slug>) para los QR de reservas y fila.
-- El slug es unico en toda la plataforma: minusculas, numeros y guiones (3 a 50 caracteres). Se genera del nombre del
-- negocio y de la sede (sin repetir si uno ya contiene al otro); si choca, se agrega un sufijo numerico. El negocio lo
-- puede cambiar desde su panel.
alter table branch add column slug varchar(50);

with parts as (
    select s.id, s.created_at,
           trim(both '-' from regexp_replace(translate(lower(b.name), 'áéíóúüñàèìòùâêîôûäëïöç', 'aeiouunaeiouaeiouaeioc'),
               '[^a-z0-9]+', '-', 'g')) as biz,
           trim(both '-' from regexp_replace(translate(lower(s.name), 'áéíóúüñàèìòùâêîôûäëïöç', 'aeiouunaeiouaeiouaeioc'),
               '[^a-z0-9]+', '-', 'g')) as sede
    from branch s join business b on b.id = s.business_id
), base as (
    select id, created_at,
           trim(both '-' from left(case
               when sede = '' or position(sede in biz) > 0 then biz
               when biz = '' or position(biz in sede) > 0 then sede
               else biz || '-' || sede end, 44)) as slug
    from parts
), cleaned as (
    select id, created_at,
           case when length(slug) >= 3 then slug else 'sede-' || left(id::text, 8) end as slug
    from base
), numbered as (
    select id, slug, row_number() over (partition by slug order by created_at, id) as n from cleaned
)
update branch s set slug = case when n.n = 1 then n.slug else n.slug || '-' || n.n end
from numbered n where n.id = s.id;

alter table branch alter column slug set not null;
create unique index ux_branch_slug on branch (slug);
