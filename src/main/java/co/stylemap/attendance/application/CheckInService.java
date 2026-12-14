package co.stylemap.attendance.application;

import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.booking.application.AppointmentReader.AppointmentView;
import co.stylemap.booking.application.BookingService;
import co.stylemap.queue.application.QueueService;
import co.stylemap.queue.application.QueueService.TicketView;
import co.stylemap.shared.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Codigo de llegada (ADR-0022). El cliente recibe un codigo al reservar o al entrar a la fila; al llegar lo entrega y
 * el profesional o la sede lo ingresa para aceptar el servicio. Solo encuentra citas y turnos que quien ingresa el
 * codigo puede atender (los permisos son los de "Iniciar"); un codigo ajeno se responde igual que uno inexistente.
 *
 * <p>No es transaccional a proposito: cada intento corre en su propia transaccion, asi un candidato sin permiso no
 * deja marcada para rollback la aceptacion del candidato correcto.
 */
@Service
public class CheckInService {

    private static final Pattern CODE = Pattern.compile("[A-Z0-9]{6}");
    /** Una cita se puede aceptar desde 12 h antes hasta 12 h despues de su hora (cubre llegadas tempranas y tarde). */
    private static final Duration APPOINTMENT_WINDOW = Duration.ofHours(12);

    public record CheckInResult(String kind, TicketView ticket, AppointmentView appointment) {
    }

    private final JdbcClient jdbc;
    private final QueueService queues;
    private final BookingService bookings;
    private final AuditService audit;
    private final Clock clock;

    public CheckInService(JdbcClient jdbc, QueueService queues, BookingService bookings, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.queues = queues;
        this.bookings = bookings;
        this.audit = audit;
        this.clock = clock;
    }

    public CheckInResult checkIn(UUID actor, String raw) {
        String code = raw == null ? "" : raw.toUpperCase().replaceAll("[\\s-]", "");
        if (!CODE.matcher(code).matches()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CHECK_IN_CODE",
                    "El codigo tiene 6 letras o numeros.");
        }
        Instant now = clock.instant();
        ApiException pending = null;
        List<UUID> tickets = jdbc.sql("""
                select id from queue_ticket where check_in_code = :c and status in ('WAITING', 'CALLED')
                  and service_date between :d1 and :d2 order by joined_at desc
                """).param("c", code)
                .param("d1", java.time.LocalDate.ofInstant(now, ZoneOffset.UTC).minusDays(1))
                .param("d2", java.time.LocalDate.ofInstant(now, ZoneOffset.UTC).plusDays(1))
                .query(UUID.class).list();
        for (UUID id : tickets) {
            try {
                return new CheckInResult("QUEUE_TICKET", queues.startWithCode(actor, id), null);
            } catch (ApiException e) {
                pending = relevant(pending, e);
            }
        }
        List<UUID> appointments = jdbc.sql("""
                select id from appointment where check_in_code = :c and status in ('CONFIRMED', 'CHECKED_IN')
                  and starts_at between :from and :to order by starts_at
                """).param("c", code)
                .param("from", OffsetDateTime.ofInstant(now.minus(APPOINTMENT_WINDOW), ZoneOffset.UTC))
                .param("to", OffsetDateTime.ofInstant(now.plus(APPOINTMENT_WINDOW), ZoneOffset.UTC))
                .query(UUID.class).list();
        for (UUID id : appointments) {
            try {
                return new CheckInResult("APPOINTMENT", null, bookings.startWithCode(actor, id));
            } catch (ApiException e) {
                pending = relevant(pending, e);
            }
        }
        if (pending != null) {
            throw pending;
        }
        audit.recordIndependent(new Entry(actor, "CHECK_IN_CODE_REJECTED", "check_in", null, null, null,
                Outcome.DENIED, null, Map.of()));
        throw new ApiException(HttpStatus.NOT_FOUND, "CHECK_IN_CODE_NOT_FOUND",
                "Ese codigo no corresponde a una cita o a un turno llamado que puedas atender ahora.");
    }

    /** Un 404 (sin permiso) no revela nada; cualquier otro error (p. ej. turno aun no llamado) si se informa. */
    private static ApiException relevant(ApiException current, ApiException e) {
        if (e.status() == HttpStatus.NOT_FOUND) {
            return current;
        }
        return current == null ? e : current;
    }
}
