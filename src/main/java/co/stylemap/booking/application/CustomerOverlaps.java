package co.stylemap.booking.application;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Cruces de horario del propio cliente: sus citas activas y sus turnos de fila activos, en cualquier negocio o
 * profesional. Solo informa (para pedir reconfirmación y avisar); nunca bloquea ni cancela nada: las cancelaciones
 * las hace el cliente. Cada cliente solo ve SUS citas y turnos.
 */
@Service
public class CustomerOverlaps {

    /** kind: APPOINTMENT o QUEUE_TICKET. estimated = hora aproximada (turno de fila en espera). Horas en la zona del lugar. */
    public record Overlap(String kind, UUID id, String place, OffsetDateTime startsAt, OffsetDateTime endsAt,
            boolean estimated, String services) {
    }

    public record Check(List<Overlap> overlaps, String notice) {
    }

    static final String NOTICE = "Solo te avisamos: StyleMap no cancela nada automaticamente. Si decides no ir a alguna, "
            + "cancelala tu en Mis turnos.";

    private static final UUID NONE = new UUID(0, 0);

    private final JdbcClient jdbc;

    public CustomerOverlaps(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Check check(UUID customer, Instant start, Instant end) {
        return new Check(between(customer, start, end, null, null), NOTICE);
    }

    /** Citas y turnos activos del cliente que se cruzan con [start, end), sin contar los excluidos. */
    @Transactional(readOnly = true)
    public List<Overlap> between(UUID customer, Instant start, Instant end, UUID excludeAppointment, UUID excludeTicket) {
        List<Overlap> out = new ArrayList<>(jdbc.sql("""
                select a.id, oc.display_name, a.starts_at, a.ends_at, oc.timezone,
                       (select string_agg(i.service_name, ' + ' order by i.sequence) from appointment_item i where i.appointment_id = a.id)
                from appointment a join operating_context oc on oc.id = a.operating_context_id
                where a.customer_user_id = :c and a.status in ('HELD', 'CONFIRMED', 'CHECKED_IN', 'IN_PROGRESS')
                  and a.starts_at < :e and a.ends_at > :s and a.id <> :x
                """).param("c", customer).param("s", utc(start)).param("e", utc(end))
                .param("x", excludeAppointment == null ? NONE : excludeAppointment)
                .query((rs, n) -> {
                    ZoneId zone = ZoneId.of(rs.getString(5));
                    return new Overlap("APPOINTMENT", rs.getObject(1, UUID.class), rs.getString(2),
                            local(rs.getObject(3, OffsetDateTime.class), zone), local(rs.getObject(4, OffsetDateTime.class), zone),
                            false, rs.getString(6));
                }).list());
        out.addAll(jdbc.sql("""
                select t.id, oc.display_name, x.s, x.s + make_interval(mins => t.total_minutes + t.extra_minutes), oc.timezone,
                       t.status = 'WAITING',
                       (select string_agg(q.service_name, ' + ' order by q.sequence) from queue_ticket_service q where q.ticket_id = t.id)
                from queue_ticket t join operating_context oc on oc.id = t.operating_context_id
                cross join lateral (select coalesce(t.started_at, t.called_at, t.eta_at, t.joined_at) as s) x
                where t.customer_user_id = :c and t.status in ('WAITING', 'CALLED', 'IN_SERVICE')
                  and x.s < :e and x.s + make_interval(mins => t.total_minutes + t.extra_minutes) > :s and t.id <> :x
                """).param("c", customer).param("s", utc(start)).param("e", utc(end))
                .param("x", excludeTicket == null ? NONE : excludeTicket)
                .query((rs, n) -> {
                    ZoneId zone = ZoneId.of(rs.getString(5));
                    return new Overlap("QUEUE_TICKET", rs.getObject(1, UUID.class), rs.getString(2),
                            local(rs.getObject(3, OffsetDateTime.class), zone), local(rs.getObject(4, OffsetDateTime.class), zone),
                            rs.getBoolean(6), rs.getString(7));
                }).list());
        out.sort(Comparator.comparing(Overlap::startsAt));
        return out;
    }

    /** Codifica los cruces para el payload de un aviso: "A:uuid,T:uuid". */
    public static String encode(List<Overlap> overlaps) {
        return String.join(",", overlaps.stream().map(o -> (o.kind().equals("APPOINTMENT") ? "A:" : "T:") + o.id()).toList());
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static OffsetDateTime local(OffsetDateTime t, ZoneId zone) {
        return t.atZoneSameInstant(zone).toOffsetDateTime();
    }
}
