-- Fase 11: el negocio edita su sede y la puede cerrar.
-- Estados: ACTIVE (abierta), TEMPORARILY_CLOSED (cerrada temporalmente, con fecha de reapertura y motivo opcionales) y
-- CLOSED (cerrada definitivamente; solo Plataforma la reabre). Una sede no abierta no sale en Explorar ni recibe
-- reservas ni turnos; su ficha y su enlace corto muestran el aviso. Las citas ya tomadas NO se cancelan solas.
alter table branch drop constraint ck_branch_status;
alter table branch add constraint ck_branch_status check (status in ('ACTIVE', 'TEMPORARILY_CLOSED', 'CLOSED'));

alter table branch
    add column phone              varchar(20),
    add column reopens_on         date,
    add column closure_reason     varchar(140),
    add column closed_at          timestamptz,
    add column reopen_reminded_on date;

alter table branch add constraint ck_branch_closure check (
    (status = 'ACTIVE' and reopens_on is null and closure_reason is null and closed_at is null)
    or (status = 'TEMPORARILY_CLOSED' and closed_at is not null)
    or (status = 'CLOSED' and reopens_on is null));

-- Sedes que ya estaban cerradas (estado anterior CLOSED): se conservan como cierre definitivo.
update branch set closed_at = coalesce(closed_at, created_at) where status = 'CLOSED';

-- Aviso del negocio a los clientes con citas o turnos en la sede cerrada, y recordatorio de reapertura al negocio.
INSERT INTO notification_template (event_type, channel, locale, version, category, title, body) VALUES
 ('BRANCH_CLOSURE_NOTICE', 'IN_APP', 'es-CO', 1, 'BOOKING', '{{branch}} está {{state}}',
  '{{branch}} está {{state}}{{reopen}}. {{message}} Tu cita o turno sigue registrado: entra a Mis turnos si quieres cambiarlo o cancelarlo.'),
 ('BRANCH_CLOSURE_NOTICE', 'EMAIL', 'es-CO', 1, 'BOOKING', 'Aviso de {{branch}}: sede {{state}}',
  'Hola {{name}}, {{branch}} está {{state}}{{reopen}}. {{message}} Tu cita o turno sigue registrado; si quieres cambiarlo o cancelarlo entra a {{link}}.'),
 ('BRANCH_CLOSURE_NOTICE', 'PUSH', 'es-CO', 1, 'BOOKING', '{{branch}} está {{state}}',
  '{{branch}} está {{state}}{{reopen}}. Revisa tu cita o turno en Mis turnos.'),
 ('BRANCH_REOPEN_DUE', 'IN_APP', 'es-CO', 1, 'BOOKING', 'Hoy era la reapertura de {{branch}}',
  'Programaste reabrir {{branch}} el {{reopenDate}}. La sede sigue cerrada: si ya abriste, reábrela en Mis negocios > Perfil > Sedes.'),
 ('BRANCH_REOPEN_DUE', 'EMAIL', 'es-CO', 1, 'BOOKING', 'Recuerda reabrir {{branch}} en StyleMap',
  'Hola {{name}}, programaste reabrir {{branch}} el {{reopenDate}}. La sede sigue cerrada para tus clientes hasta que la reabras en {{link}} (Mis negocios > Perfil > Sedes).');
