package co.stylemap.audit.application;

import co.stylemap.shared.web.RequestIdFilter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

/** Escribe en audit_log (append-only). Nunca registrar contrasenas, tokens ni datos sensibles innecesarios. */
@Service
public class AuditService {

    public enum Outcome { SUCCESS, DENIED, FAILED }

    public record Entry(UUID actorUserId, String action, String entityType, Object entityId, UUID tenantId,
            UUID operatingContextId, Outcome outcome, String reason, Map<String, ?> newState) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AuditService(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Participa en la transaccion del caso de uso: si el caso de uso falla, su auditoria de exito tampoco queda. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Entry e) {
        insert(e);
    }

    /** Para denegaciones y fallos: se guarda aunque la transaccion de negocio haga rollback. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependent(Entry e) {
        insert(e);
    }

    private void insert(Entry e) {
        jdbc.sql("""
                insert into audit_log (actor_user_id, actor_type, tenant_id, operating_context_id, action, entity_type,
                                       entity_id, reason, new_state, request_id, outcome)
                values (:actor, :actorType, :tenant, :context, :action, :entityType, :entityId, :reason,
                        cast(:newState as jsonb), :requestId, :outcome)
                """)
                .param("actor", e.actorUserId())
                .param("actorType", e.actorUserId() == null ? "SYSTEM" : "USER")
                .param("tenant", e.tenantId())
                .param("context", e.operatingContextId())
                .param("action", e.action())
                .param("entityType", e.entityType())
                .param("entityId", e.entityId() == null ? null : e.entityId().toString())
                .param("reason", e.reason())
                .param("newState", e.newState() == null ? null : json.writeValueAsString(e.newState()))
                .param("requestId", RequestIdFilter.current())
                .param("outcome", e.outcome().name())
                .update();
    }
}
