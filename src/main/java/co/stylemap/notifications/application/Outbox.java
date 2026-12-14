package co.stylemap.notifications.application;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

/**
 * Publica un evento en el outbox DENTRO de la transaccion de negocio del llamador. La deduplicacion por dedup_key
 * evita notificar dos veces el mismo hecho. El worker (NotificationWorker) lo entrega despues del commit.
 */
@Component
public class Outbox {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Outbox(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void publish(String aggregateType, UUID aggregateId, String type, UUID tenantId, String dedup, Map<String, ?> payload) {
        jdbc.sql("""
                insert into outbox_event (aggregate_type, aggregate_id, event_type, payload, dedup_key, tenant_id)
                values (:at, :id, :type, cast(:payload as jsonb), :dedup, :tenant)
                on conflict (dedup_key) do nothing
                """)
                .param("at", aggregateType).param("id", aggregateId.toString()).param("type", type)
                .param("payload", json.writeValueAsString(payload)).param("dedup", dedup).param("tenant", tenantId)
                .update();
    }
}
