package co.stylemap.booking.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Vence retenciones (HELD) pasadas: libera la agenda y deja historial con actor = sistema. */
@Component
public class HoldExpiry {

    private static final Logger log = LoggerFactory.getLogger(HoldExpiry.class);

    private final JdbcClient jdbc;
    private final Clock clock;

    public HoldExpiry(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "PT60S", initialDelayString = "PT30S")
    @Transactional
    public void expireAll() {
        int n = expire(null);
        if (n > 0) {
            log.info("Retenciones vencidas: {}", n);
        }
    }

    /** contextId = null vence en todos los contextos. Debe correr dentro de una transaccion. */
    int expire(UUID contextId) {
        return jdbc.sql("""
                with exp as (
                  update appointment set status = 'EXPIRED', hold_expires_at = null, updated_at = now(),
                         version = version + 1
                  where status = 'HELD' and hold_expires_at <= :now
                    and (cast(:ctx as uuid) is null or operating_context_id = :ctx)
                  returning id, operating_context_id),
                free as (update appointment_item set occupies = false where appointment_id in (select id from exp)),
                hist as (insert into appointment_status_history (appointment_id, operating_context_id, from_status,
                                                                 to_status, reason)
                         select id, operating_context_id, 'HELD', 'EXPIRED', 'Retencion vencida' from exp)
                select count(*) from exp
                """)
                .param("now", OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC)).param("ctx", contextId)
                .query(Integer.class).single();
    }
}
