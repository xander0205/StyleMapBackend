package co.stylemap.notifications.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.booking.application.CustomerOverlaps;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Bandeja in-app, preferencias por categoria/canal, recordatorios y estado del outbox para la plataforma. */
@Service
public class NotificationService {

    public record InboxItem(UUID id, String eventType, String category, String title, String body, String link,
            OffsetDateTime createdAt, OffsetDateTime readAt) {
    }

    /** total = cuántas hay en el filtro pedido (para paginar); unread = sin leer en toda la bandeja. */
    public record Inbox(List<InboxItem> items, int unread, int total) {
    }

    /** Qué parte de la bandeja: todas, solo las nuevas o solo las ya leídas (historial). */
    public enum InboxState {
        ALL, UNREAD, READ
    }

    public record Preference(String category, String channel, boolean enabled, boolean locked, boolean available) {
    }

    public record PreferenceChange(String category, String channel, Boolean enabled) {
    }

    public record OutboxStats(Map<String, Integer> byStatus, List<DeadEvent> dead, Map<String, Integer> deliveries) {
    }

    public record DeadEvent(UUID id, String eventType, String aggregateType, int attempts, String lastError, OffsetDateTime occurredAt) {
    }

    private static final ResourceScope PLATFORM = new ResourceScope(null, null, null, null);

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final Outbox outbox;
    private final Clock clock;
    private final CustomerOverlaps overlaps;

    public NotificationService(JdbcClient jdbc, AccessPolicy access, AuditService audit, Outbox outbox, Clock clock,
            CustomerOverlaps overlaps) {
        this.overlaps = overlaps;
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Inbox inbox(UUID user, int limit) {
        return inbox(user, limit, 0, InboxState.ALL);
    }

    @Transactional(readOnly = true)
    public Inbox inbox(UUID user, int limit, int offset, InboxState state) {
        String filter = switch (state) {
            case ALL -> "";
            case UNREAD -> " and read_at is null";
            case READ -> " and read_at is not null";
        };
        String where = "where user_id = :u and channel = 'IN_APP' and status = 'SENT'" + filter;
        int total = jdbc.sql("select count(*) from notification " + where).param("u", user).query(Integer.class).single();
        List<InboxItem> items = jdbc.sql("select id, event_type, category, title, body, link, created_at, read_at from notification "
                + where + " order by created_at desc, id limit :l offset :o")
                .param("u", user).param("l", Math.max(1, Math.min(limit, 100))).param("o", Math.max(0, offset))
                .query((rs, n) -> new InboxItem(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class), rs.getObject(8, OffsetDateTime.class)))
                .list();
        return new Inbox(items, unread(user), total);
    }

    @Transactional(readOnly = true)
    public int unread(UUID user) {
        return jdbc.sql("select count(*) from notification where user_id = :u and channel = 'IN_APP' and status = 'SENT' and read_at is null")
                .param("u", user).query(Integer.class).single();
    }

    @Transactional
    public void markRead(UUID user, UUID id) {
        int n = jdbc.sql("update notification set read_at = coalesce(read_at, :now) where id = :id and user_id = :u and channel = 'IN_APP'")
                .param("now", now()).param("id", id).param("u", user).update();
        if (n == 0) {
            throw NotFound.resource();
        }
    }

    @Transactional
    public int markAllRead(UUID user) {
        return jdbc.sql("update notification set read_at = :now where user_id = :u and channel = 'IN_APP' and read_at is null")
                .param("now", now()).param("u", user).update();
    }

    @Transactional(readOnly = true)
    public List<Preference> preferences(UUID user) {
        Map<String, Boolean> saved = new java.util.HashMap<>();
        jdbc.sql("select category, channel, enabled from notification_preference where user_id = :u").param("u", user)
                .query((rs, n) -> saved.put(rs.getString(1) + ":" + rs.getString(2), rs.getBoolean(3))).list();
        List<Preference> out = new ArrayList<>();
        for (Category c : Category.values()) {
            for (Channel ch : List.of(Channel.IN_APP, Channel.EMAIL, Channel.PUSH)) {
                boolean enabled = c.locked() || saved.getOrDefault(c.name() + ":" + ch.name(), c.defaultEnabled(ch));
                out.add(new Preference(c.name(), ch.name(), enabled, c.locked(), ch != Channel.PUSH));
            }
        }
        return out;
    }

    @Transactional
    public List<Preference> updatePreferences(UUID user, List<PreferenceChange> changes) {
        for (PreferenceChange p : changes) {
            Category c;
            Channel ch;
            try {
                c = Category.valueOf(p.category());
                ch = Channel.valueOf(p.channel());
            } catch (IllegalArgumentException | NullPointerException e) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PREFERENCE", "Preferencia desconocida.");
            }
            if (p.enabled() == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PREFERENCE", "Preferencia desconocida.");
            }
            if (c.locked() || !Category.CONFIGURABLE.contains(ch)) {
                continue; // seguridad de la cuenta siempre se avisa; SMS/WhatsApp no tienen proveedor
            }
            jdbc.sql("""
                    insert into notification_preference (user_id, category, channel, enabled, updated_at) values (:u, :c, :ch, :e, :now)
                    on conflict (user_id, category, channel) do update set enabled = excluded.enabled, updated_at = excluded.updated_at
                    """).param("u", user).param("c", c.name()).param("ch", ch.name()).param("e", p.enabled()).param("now", now()).update();
        }
        return preferences(user);
    }

    /**
     * Crea el recordatorio de las citas confirmadas que empiezan dentro de {@code lead}. Una sola vez por cita
     * (tabla appointment_reminder). Lo corre un job programado.
     */
    @Transactional
    public int scheduleReminders(Duration lead) {
        OffsetDateTime now = now();
        record Due(UUID id, UUID tenant, OffsetDateTime start) {
        }
        List<Due> due = jdbc.sql("""
                select a.id, a.tenant_id, a.starts_at from appointment a
                where a.status = 'CONFIRMED' and a.starts_at > :now and a.starts_at <= :until
                  and not exists (select 1 from appointment_reminder r where r.appointment_id = a.id)
                order by a.starts_at limit 500
                """).param("now", now).param("until", now.plus(lead))
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, OffsetDateTime.class)))
                .list();
        int created = 0;
        for (Due d : due) {
            int inserted = jdbc.sql("insert into appointment_reminder (appointment_id, sent_for) values (:a, :s) on conflict do nothing")
                    .param("a", d.id()).param("s", d.start()).update();
            if (inserted == 1) {
                outbox.publish("appointment", d.id(), "APPOINTMENT_REMINDER", d.tenant(), "reminder:" + d.id(),
                        Map.of("appointmentId", d.id().toString()));
                created++;
            }
        }
        return created;
    }

    /**
     * Aviso previo de citas cruzadas: para cada cita confirmada que empieza dentro de {@code lead} y se cruza con otra
     * cita o turno activo del mismo cliente, deja UN aviso (que nombra todas las que se cruzan). Las citas mencionadas
     * quedan marcadas para no repetir el mismo aviso. Nunca cancela nada.
     */
    @Transactional
    public int scheduleOverlapReminders(Duration lead) {
        OffsetDateTime now = now();
        record Due(UUID id, UUID tenant, UUID customer, OffsetDateTime start, OffsetDateTime end) {
        }
        List<Due> due = jdbc.sql("""
                select a.id, a.tenant_id, a.customer_user_id, a.starts_at, a.ends_at from appointment a
                where a.status in ('CONFIRMED', 'CHECKED_IN') and a.starts_at > :now and a.starts_at <= :until
                  and not exists (select 1 from appointment_overlap_alert r where r.appointment_id = a.id)
                order by a.starts_at limit 500
                """).param("now", now).param("until", now.plus(lead))
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getObject(4, OffsetDateTime.class), rs.getObject(5, OffsetDateTime.class)))
                .list();
        int created = 0;
        for (Due d : due) {
            List<CustomerOverlaps.Overlap> found = overlaps.between(d.customer(), d.start().toInstant(), d.end().toInstant(), d.id(), null);
            if (found.isEmpty()) {
                continue; // se revisa de nuevo en la siguiente pasada por si el cliente reserva otra cita encima
            }
            int inserted = jdbc.sql("insert into appointment_overlap_alert (appointment_id, sent_for) values (:a, :s) on conflict do nothing")
                    .param("a", d.id()).param("s", d.start()).update();
            if (inserted == 0) {
                continue;
            }
            for (CustomerOverlaps.Overlap o : found) {
                if (o.kind().equals("APPOINTMENT")) {
                    jdbc.sql("insert into appointment_overlap_alert (appointment_id, sent_for) select id, starts_at from appointment where id = :a on conflict do nothing")
                            .param("a", o.id()).update();
                }
            }
            outbox.publish("appointment", d.id(), "APPOINTMENT_OVERLAP_REMINDER", d.tenant(), "overlap-reminder:" + d.id(),
                    Map.of("appointmentId", d.id().toString(), "others", CustomerOverlaps.encode(found)));
            created++;
        }
        return created;
    }

    @Transactional(readOnly = true)
    public OutboxStats stats(UUID actor) {
        access.require(actor, Permission.PLATFORM_ADMIN, PLATFORM, "outbox", "*");
        Map<String, Integer> byStatus = new java.util.TreeMap<>();
        jdbc.sql("select status, count(*) from outbox_event group by status").query((rs, n) -> byStatus.put(rs.getString(1), rs.getInt(2))).list();
        Map<String, Integer> deliveries = new java.util.TreeMap<>();
        jdbc.sql("select channel || ':' || status || coalesce(':' || skip_reason, ''), count(*) from notification group by 1")
                .query((rs, n) -> deliveries.put(rs.getString(1), rs.getInt(2))).list();
        List<DeadEvent> dead = jdbc.sql("""
                select id, event_type, aggregate_type, attempts, last_error, occurred_at from outbox_event
                where status = 'DEAD' order by occurred_at desc limit 50
                """).query((rs, n) -> new DeadEvent(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4),
                rs.getString(5), rs.getObject(6, OffsetDateTime.class))).list();
        return new OutboxStats(byStatus, dead, deliveries);
    }

    /** Reencola un evento DEAD (p. ej. despues de arreglar el proveedor de correo). */
    @Transactional
    public void retryDead(UUID actor, UUID eventId) {
        access.require(actor, Permission.PLATFORM_ADMIN, PLATFORM, "outbox_event", eventId);
        int n = jdbc.sql("update outbox_event set status = 'PENDING', attempts = 0, next_attempt_at = :now where id = :id and status = 'DEAD'")
                .param("now", now()).param("id", eventId).update();
        if (n == 0) {
            throw NotFound.resource();
        }
        audit.record(new Entry(actor, "OUTBOX_EVENT_REQUEUED", "outbox_event", eventId, null, null, Outcome.SUCCESS, null, null));
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
