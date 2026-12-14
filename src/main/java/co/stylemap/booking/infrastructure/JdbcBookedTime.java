package co.stylemap.booking.infrastructure;

import co.stylemap.scheduling.application.BookedTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/** Tiempo ocupado por citas en UN contexto. Las retenciones vencidas ya no cuentan aunque el job aun no corra. */
@Component
class JdbcBookedTime implements BookedTime {

    private final JdbcClient jdbc;
    private final Clock clock;

    JdbcBookedTime(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public List<BookedItem> booked(UUID contextId, UUID professionalUserId, Instant from, Instant to) {
        return jdbc.sql("""
                select i.appointment_id, lower(i.period), upper(i.period), i.service_name, up.full_name
                from appointment_item i join appointment a on a.id = i.appointment_id
                left join user_profile up on up.user_id = a.customer_user_id
                where i.operating_context_id = :ctx and i.professional_user_id = :p and i.occupies
                  and i.period && tstzrange(:f, :t, '[)')
                  and not (a.status = 'HELD' and a.hold_expires_at <= :now)
                order by lower(i.period)
                """)
                .param("ctx", contextId).param("p", professionalUserId)
                .param("f", utc(from)).param("t", utc(to)).param("now", utc(clock.instant()))
                .query((rs, i) -> new BookedItem(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class).toInstant(),
                        rs.getObject(3, OffsetDateTime.class).toInstant(), "Cita: " + rs.getString(4) + who(rs.getString(5)), "APPOINTMENT"))
                .list();
    }

    /** El nombre del cliente solo llega a la agenda privada del profesional que lo atiende. */
    static String who(String name) {
        return name == null || name.isBlank() ? "" : " · " + name.strip();
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
