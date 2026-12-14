package co.stylemap.shared.observability;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Metricas de operacion (Fase 10), visibles en /actuator/metrics por el puerto de administracion:
 * <ul>
 *   <li>stylemap.outbox.events{status}: eventos del outbox por estado (PENDING, PROCESSING, DEAD).</li>
 *   <li>stylemap.outbox.oldest.pending.seconds: antiguedad del evento pendiente mas viejo (atasco del worker).</li>
 *   <li>stylemap.appointments.next24h: citas confirmadas en las proximas 24 horas.</li>
 *   <li>stylemap.queue.tickets.active: turnos de fila activos (en espera, llamados o en atencion).</li>
 * </ul>
 * No contienen datos personales. Se calculan con una consulta cada 30 s como maximo, sin importar cuantas lecturas haya.
 */
@Component
public class OperationalMetrics {

    private static final Duration TTL = Duration.ofSeconds(30);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Map<String, Double> values = new ConcurrentHashMap<>();
    private volatile Instant refreshedAt = Instant.EPOCH;

    public OperationalMetrics(JdbcClient jdbc, Clock clock, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.clock = clock;
        for (String status : new String[] {"PENDING", "PROCESSING", "DEAD"}) {
            Gauge.builder("stylemap.outbox.events", () -> value("outbox." + status))
                    .description("Eventos del outbox por estado").tag("status", status).register(registry);
        }
        Gauge.builder("stylemap.outbox.oldest.pending.seconds", () -> value("outbox.oldest"))
                .description("Antiguedad del evento pendiente mas viejo").baseUnit("seconds").register(registry);
        Gauge.builder("stylemap.appointments.next24h", () -> value("appointments.next24h"))
                .description("Citas confirmadas en las proximas 24 horas").register(registry);
        Gauge.builder("stylemap.queue.tickets.active", () -> value("queue.active"))
                .description("Turnos de fila activos").register(registry);
    }

    private double value(String key) {
        refreshIfStale();
        return values.getOrDefault(key, 0d);
    }

    private synchronized void refreshIfStale() {
        Instant now = clock.instant();
        if (Duration.between(refreshedAt, now).compareTo(TTL) < 0) {
            return;
        }
        refreshedAt = now;
        OffsetDateTime n = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        try {
            values.put("outbox.PENDING", 0d);
            values.put("outbox.PROCESSING", 0d);
            values.put("outbox.DEAD", 0d);
            jdbc.sql("select status, count(*) from outbox_event where status in ('PENDING', 'PROCESSING', 'DEAD') group by status")
                    .query((rs, i) -> values.put("outbox." + rs.getString(1), (double) rs.getLong(2))).list();
            values.put("outbox.oldest", jdbc.sql("""
                    select coalesce(extract(epoch from (:now - min(occurred_at))), 0) from outbox_event where status = 'PENDING'
                    """).param("now", n).query(Double.class).single());
            values.put("appointments.next24h", (double) jdbc.sql("""
                    select count(*) from appointment where status = 'CONFIRMED' and starts_at >= :now and starts_at < :until
                    """).param("now", n).param("until", n.plusHours(24)).query(Long.class).single());
            values.put("queue.active", (double) jdbc.sql(
                    "select count(*) from queue_ticket where status in ('WAITING', 'CALLED', 'IN_SERVICE')").query(Long.class).single());
        } catch (RuntimeException ex) {
            // Sin base de datos la metrica conserva su ultimo valor; la salud de la BD la reporta /actuator/health.
        }
    }
}
