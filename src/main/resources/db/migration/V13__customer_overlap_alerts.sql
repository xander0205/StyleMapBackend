-- Avisos de citas y turnos cruzados del cliente (ajuste de la Fase 9). Solo se avisa: nunca se cancela nada
-- automaticamente; las cancelaciones las hace el cliente.

-- Aviso previo de cruce: una sola vez por cita (si se reprograma, es otra cita).
CREATE TABLE appointment_overlap_alert (
    appointment_id  UUID        PRIMARY KEY REFERENCES appointment (id),
    sent_for        TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO notification_template (event_type, channel, category, title, body) VALUES
 ('APPOINTMENT_OVERLAP_BOOKED', 'IN_APP', 'BOOKING', 'Tu nueva cita se cruza con otra',
  'Tu cita del {{when}} en {{place}} se cruza con: {{others}}. Revisa cuál priorizar. StyleMap no cancela nada: si decides no ir a alguna, cancélala tú en Mis turnos.'),
 ('APPOINTMENT_OVERLAP_BOOKED', 'EMAIL', 'BOOKING', 'Tu cita en {{place}} se cruza con otra',
  'Hola {{name}}, tu cita del {{when}} en {{place}} se cruza con: {{others}}.\nRevisa cuál priorizar. StyleMap no cancela nada automáticamente: si decides no ir a alguna, cancélala tú en Mis turnos.'),
 ('APPOINTMENT_OVERLAP_REMINDER', 'IN_APP', 'REMINDER', 'Tienes citas cruzadas',
  'Tu cita del {{when}} en {{place}} empieza pronto y se cruza con: {{others}}. Decide cuál priorizar; si no vas a ir a alguna, cancélala tú en Mis turnos.'),
 ('APPOINTMENT_OVERLAP_REMINDER', 'EMAIL', 'REMINDER', 'Tienes citas cruzadas: {{place}}',
  'Hola {{name}}, tu cita del {{when}} en {{place}} empieza pronto y se cruza con: {{others}}.\nDecide cuál priorizar. StyleMap no cancela nada automáticamente: si no vas a ir a alguna, cancélala tú en Mis turnos.'),
 ('APPOINTMENT_OVERLAP_REMINDER', 'PUSH', 'REMINDER', 'Citas cruzadas {{when}}', '{{place}} se cruza con: {{others}}'),
 ('QUEUE_TICKET_OVERLAP', 'IN_APP', 'QUEUE', 'Tu turno de fila podría cruzarse',
  'Tomaste el turno {{ticket}} en {{place}} y hoy también tienes: {{others}}. La fila no tiene hora fija; revisa cuál priorizar. StyleMap no cancela nada automáticamente.');
