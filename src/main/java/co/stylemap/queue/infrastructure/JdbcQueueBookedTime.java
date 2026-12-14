package co.stylemap.queue.infrastructure;

import co.stylemap.scheduling.application.BookedTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Tiempo que ocupa en UN contexto el turno de fila que el profesional tiene llamado o en atencion. Asi una cita
 * nueva no se ofrece encima de una atencion en curso. Si la atencion se extiende mas de lo previsto, se considera
 * ocupado al menos hasta 5 minutos despues de ahora.
 */
@Component
class JdbcQueueBookedTime implements BookedTime {

    private final JdbcClient jdbc;
    private final Clock clock;

    JdbcQueueBookedTime(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public List<BookedItem> booked(UUID contextId, UUID professionalUserId, Instant from, Instant to) {
        record Row(UUID id, int number, Instant start, int minutes, String customer) {
        }
        List<Row> rows = jdbc.sql("""
                select t.id, t.number, coalesce(t.started_at, t.called_at), t.total_minutes + t.extra_minutes, up.full_name
                from queue_ticket t left join user_profile up on up.user_id = t.customer_user_id
                where t.operating_context_id = :ctx and t.assigned_professional_user_id = :p
                  and t.status in ('CALLED', 'IN_SERVICE')
                """).param("ctx", contextId).param("p", professionalUserId)
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getInt(2),
                        rs.getObject(3, OffsetDateTime.class).toInstant(), rs.getInt(4), rs.getString(5)))
                .list();
        Instant floor = clock.instant().plus(Duration.ofMinutes(5));
        List<BookedItem> out = new ArrayList<>();
        for (Row r : rows) {
            Instant end = r.start().plus(Duration.ofMinutes(r.minutes()));
            if (end.isBefore(floor)) {
                end = floor;
            }
            if (r.start().isBefore(to) && end.isAfter(from)) {
                out.add(new BookedItem(r.id(), r.start(), end, "Turno de fila #" + r.number()
                        + (r.customer() == null || r.customer().isBlank() ? "" : " · " + r.customer().strip()), "QUEUE_TICKET"));
            }
        }
        return out;
    }
}
