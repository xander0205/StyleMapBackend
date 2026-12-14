package co.stylemap.notifications.application;

import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.notifications.application.EventResolver.Event;
import co.stylemap.notifications.application.EventResolver.Recipient;
import co.stylemap.notifications.application.EventResolver.Resolved;
import co.stylemap.notifications.infrastructure.EmailSender;
import co.stylemap.notifications.infrastructure.PushSender;
import co.stylemap.payments.application.PaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Worker del Transactional Outbox. Toma lotes con FOR UPDATE SKIP LOCKED (varias instancias no se pisan), procesa
 * cada evento en su propia transaccion y es idempotente: cada entrega (evento, destinatario, canal) se registra una
 * sola vez y un reintento solo reenvia lo que fallo. Reintentos con backoff exponencial; tras MAX_ATTEMPTS el evento
 * queda DEAD (dead-letter logico) con su ultimo error, visible para la plataforma.
 */
@Service
public class NotificationWorker {

    private static final Logger log = LoggerFactory.getLogger(NotificationWorker.class);
    public static final int MAX_ATTEMPTS = 6;
    private static final Duration LEASE = Duration.ofMinutes(5);

    private final JdbcClient jdbc;
    private final EventResolver resolver;
    private final EmailSender email;
    private final PushSender push;
    private final Entitlements entitlements;
    private final PaymentService payments;
    private final JsonMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;

    public NotificationWorker(JdbcClient jdbc, EventResolver resolver, EmailSender email, PushSender push,
            Entitlements entitlements, PaymentService payments, JsonMapper json, Clock clock, PlatformTransactionManager tm) {
        this.jdbc = jdbc;
        this.resolver = resolver;
        this.email = email;
        this.push = push;
        this.entitlements = entitlements;
        this.payments = payments;
        this.json = json;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
    }

    /** Procesa hasta {@code max} eventos pendientes. Devuelve cuantos tomo. */
    public int processBatch(int max) {
        List<Event> batch = tx.execute(s -> claim(max));
        for (Event e : batch) {
            try {
                tx.executeWithoutResult(s -> process(e));
            } catch (RuntimeException ex) {
                log.warn("Evento {} {} fallo: {}", e.type(), e.id(), ex.getMessage());
                tx.executeWithoutResult(s -> retryOrDead(e.id(), ex.getMessage()));
            }
        }
        return batch.size();
    }

    private List<Event> claim(int max) {
        OffsetDateTime now = now();
        // Recupera eventos de un worker que murio a mitad de camino (lease vencido).
        jdbc.sql("update outbox_event set status = 'PENDING' where status = 'PROCESSING' and next_attempt_at <= :now")
                .param("now", now).update();
        return jdbc.sql("""
                update outbox_event set status = 'PROCESSING', attempts = attempts + 1, next_attempt_at = :lease
                where id in (select id from outbox_event where status = 'PENDING' and next_attempt_at <= :now
                             order by next_attempt_at, occurred_at limit :max for update skip locked)
                returning id, aggregate_type, aggregate_id, event_type, payload::text
                """).param("now", now).param("lease", now.plus(LEASE)).param("max", max)
                .query((rs, n) -> new Event(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        json.readValue(rs.getString(5), new TypeReference<Map<String, Object>>() { })))
                .list();
    }

    private void process(Event e) {
        // Efectos de negocio derivados (no son notificaciones): reembolso automatico del anticipo al cancelar.
        if ("APPOINTMENT_CANCELLED".equals(e.type())) {
            payments.refundDepositOnCancellation(UUID.fromString(e.aggregateId()));
        }
        boolean allDelivered = resolver.resolve(e).map(r -> deliver(e, r)).orElse(true);
        if (allDelivered) {
            jdbc.sql("update outbox_event set status = 'SENT', processed_at = :now, last_error = null where id = :id")
                    .param("now", now()).param("id", e.id()).update();
        } else {
            retryOrDead(e.id(), "Falla de entrega en uno o mas canales");
        }
    }

    private record Template(String channel, String category, int version, String title, String body) {
    }

    /** Devuelve true si no quedo ninguna entrega pendiente de reintento. */
    private boolean deliver(Event e, Resolved r) {
        List<Template> templates = jdbc.sql("""
                select distinct on (channel) channel, category, version, title, body from notification_template
                where event_type = :t and locale = 'es-CO' and active order by channel, version desc
                """).param("t", e.type()).query((rs, n) -> new Template(rs.getString(1), rs.getString(2), rs.getInt(3),
                rs.getString(4), rs.getString(5))).list();
        boolean emailInPlan = entitlements.enabled(r.businessId(), Feature.EMAIL_NOTIFICATIONS);
        for (Recipient to : r.recipients()) {
            for (Template t : templates) {
                Channel channel = Channel.valueOf(t.channel());
                Category category = Category.valueOf(t.category());
                if (to.userId() == null && channel != Channel.EMAIL) {
                    continue; // destinatario solo por correo (p. ej. aviso de intento de registro)
                }
                String status = "PENDING";
                String skip = null;
                String provider = null;
                if (to.userId() != null && !category.locked() && !preference(to.userId(), category, channel)) {
                    status = "SKIPPED";
                    skip = "OPTED_OUT";
                } else if (channel == Channel.EMAIL && !emailInPlan) {
                    status = "SKIPPED";
                    skip = "NOT_IN_PLAN";
                } else if (channel == Channel.IN_APP) {
                    status = "SENT";
                    provider = "in-app";
                } else if (channel == Channel.PUSH && !push.configured() || channel == Channel.SMS || channel == Channel.WHATSAPP) {
                    status = "SKIPPED";
                    skip = "NO_PROVIDER";
                }
                Map<String, String> vars = new java.util.HashMap<>(r.vars());
                vars.put("name", to.name() == null ? "" : to.name());
                jdbc.sql("""
                        insert into notification (id, outbox_event_id, user_id, email, channel, category, event_type,
                                                  template_version, title, body, link, status, provider, skip_reason, created_at, sent_at)
                        values (:id, :ev, :u, :email, :ch, :cat, :type, :v, :title, :body, :link, :status, :provider, :skip, :now,
                                case when :status = 'SENT' then cast(:now as timestamptz) end)
                        on conflict do nothing
                        """).param("id", UUID.randomUUID()).param("ev", e.id()).param("u", to.userId())
                        .param("email", channel == Channel.EMAIL ? to.email() : null).param("ch", channel.name())
                        .param("cat", category.name()).param("type", e.type()).param("v", t.version())
                        .param("title", render(t.title(), vars, 200)).param("body", render(t.body(), vars, 2000))
                        .param("link", r.link()).param("status", status).param("provider", provider).param("skip", skip)
                        .param("now", now()).update();
            }
        }
        boolean emails = sendPendingEmails(e.id());
        return sendPendingPush(e.id()) && emails;
    }

    private boolean sendPendingEmails(UUID eventId) {
        record Pending(UUID id, String to, String title, String body) {
        }
        List<Pending> pending = jdbc.sql("""
                select id, email, title, body from notification
                where outbox_event_id = :ev and channel = 'EMAIL' and status in ('PENDING', 'FAILED')
                """).param("ev", eventId).query((rs, n) -> new Pending(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getString(3), rs.getString(4))).list();
        boolean ok = true;
        for (Pending p : pending) {
            try {
                email.send(p.to(), p.title(), p.body());
                jdbc.sql("update notification set status = 'SENT', provider = :p, sent_at = :now where id = :id")
                        .param("p", email.provider()).param("now", now()).param("id", p.id()).update();
            } catch (RuntimeException ex) {
                ok = false;
                jdbc.sql("update notification set status = 'FAILED', provider = :p where id = :id")
                        .param("p", email.provider()).param("id", p.id()).update();
                log.warn("Correo {} no enviado: {}", p.id(), ex.getMessage());
            }
        }
        return ok;
    }

    /**
     * Envia los push pendientes del evento a todos los telefonos registrados de cada destinatario (en lotes, ver
     * PushSender). Sin telefonos: SKIPPED (NO_DEVICE). Tokens que Expo reporta como no registrados se borran.
     * Devuelve false si algun envio fallo y debe reintentarse.
     */
    private boolean sendPendingPush(UUID eventId) {
        record Pending(UUID id, UUID user, String title, String body, String link) {
        }
        List<Pending> pending = jdbc.sql("""
                select id, user_id, title, body, link from notification
                where outbox_event_id = :ev and channel = 'PUSH' and status in ('PENDING', 'FAILED') and user_id is not null
                """).param("ev", eventId).query((rs, n) -> new Pending(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getString(5))).list();
        if (pending.isEmpty()) {
            return true;
        }
        List<PushSender.PushMessage> messages = new java.util.ArrayList<>();
        List<UUID> owner = new java.util.ArrayList<>();
        for (Pending p : pending) {
            List<String> tokens = jdbc.sql("select token from device_push_token where user_id = :u order by updated_at desc limit 10")
                    .param("u", p.user()).query(String.class).list();
            if (tokens.isEmpty()) {
                jdbc.sql("update notification set status = 'SKIPPED', skip_reason = 'NO_DEVICE', provider = :p where id = :id")
                        .param("p", push.provider()).param("id", p.id()).update();
                continue;
            }
            Map<String, String> data = new java.util.HashMap<>();
            data.put("notificationId", p.id().toString());
            if (p.link() != null) {
                data.put("link", p.link());
            }
            for (String t : tokens) {
                messages.add(new PushSender.PushMessage(t, p.title(), p.body(), data));
                owner.add(p.id());
            }
        }
        if (messages.isEmpty()) {
            return true;
        }
        List<PushSender.PushResult> results;
        try {
            results = push.send(messages);
        } catch (RuntimeException ex) {
            log.warn("Push no enviado (proveedor {}): {}", push.provider(), ex.getMessage());
            for (Pending p : pending) {
                jdbc.sql("update notification set status = 'FAILED', provider = :p where id = :id and status <> 'SKIPPED'")
                        .param("p", push.provider()).param("id", p.id()).update();
            }
            return false;
        }
        Map<UUID, int[]> tally = new java.util.HashMap<>(); // [enviados, sin dispositivo, fallidos]
        for (int i = 0; i < messages.size(); i++) {
            PushSender.PushResult r = i < results.size() ? results.get(i) : new PushSender.PushResult(messages.get(i).to(), false, false, "NO_RESULT");
            int[] t = tally.computeIfAbsent(owner.get(i), k -> new int[3]);
            if (r.ok()) {
                t[0]++;
                jdbc.sql("update device_push_token set last_used_at = :now where token = :t").param("now", now()).param("t", r.to()).update();
            } else if (r.deviceGone()) {
                t[1]++;
                jdbc.sql("delete from device_push_token where token = :t").param("t", r.to()).update();
            } else {
                t[2]++;
            }
        }
        boolean ok = true;
        for (var e : tally.entrySet()) {
            int[] t = e.getValue();
            String status = t[0] > 0 ? "SENT" : t[2] > 0 ? "FAILED" : "SKIPPED";
            if ("FAILED".equals(status)) {
                ok = false;
            }
            jdbc.sql("""
                    update notification set status = :s, provider = :p, skip_reason = :skip,
                        sent_at = case when :s = 'SENT' then cast(:now as timestamptz) end where id = :id
                    """).param("s", status).param("p", push.provider()).param("skip", "SKIPPED".equals(status) ? "NO_DEVICE" : null)
                    .param("now", now()).param("id", e.getKey()).update();
        }
        return ok;
    }

    private void retryOrDead(UUID eventId, String error) {
        int attempts = jdbc.sql("select attempts from outbox_event where id = :id").param("id", eventId).query(Integer.class).single();
        String msg = error == null ? "error" : error.substring(0, Math.min(error.length(), 1000));
        if (attempts >= MAX_ATTEMPTS) {
            jdbc.sql("update outbox_event set status = 'DEAD', last_error = :e, processed_at = :now where id = :id")
                    .param("e", msg).param("now", now()).param("id", eventId).update();
            return;
        }
        Duration backoff = Duration.ofSeconds(30L << Math.min(attempts - 1, 8)); // 30s, 1m, 2m, 4m, 8m...
        jdbc.sql("update outbox_event set status = 'PENDING', last_error = :e, next_attempt_at = :next where id = :id")
                .param("e", msg).param("next", now().plus(backoff)).param("id", eventId).update();
    }

    private boolean preference(UUID userId, Category category, Channel channel) {
        return jdbc.sql("select enabled from notification_preference where user_id = :u and category = :c and channel = :ch")
                .param("u", userId).param("c", category.name()).param("ch", channel.name()).query(Boolean.class).optional()
                .orElse(category.defaultEnabled(channel));
    }

    static String render(String template, Map<String, String> vars, int max) {
        String out = template;
        for (var v : vars.entrySet()) {
            out = out.replace("{{" + v.getKey() + "}}", v.getValue() == null ? "" : v.getValue());
        }
        out = out.replaceAll("\\{\\{[a-zA-Z]+}}", "").replace("Hola ,", "Hola,");
        return out.length() > max ? out.substring(0, max) : out;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
