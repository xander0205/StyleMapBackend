package co.stylemap.accesscontrol.application;

import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.accesscontrol.domain.Role;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.shared.web.NotFound;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Autoridad de autorizacion (doc 05): deny-by-default, evaluada en BD en cada peticion.
 * <p>Cobertura de alcances: PLATFORM cubre todo; ORGANIZATION cubre su tenant completo; BUSINESS cubre el negocio y
 * sus sedes; BRANCH cubre solo esa sede. Nunca hay cobertura entre tenants distintos.
 */
@Service
public class AccessPolicy {

    public record Assignment(String role, String scopeType, UUID tenantId, UUID scopeId) {
    }

    private final JdbcClient jdbc;
    private final AuditService audit;

    public AccessPolicy(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public boolean can(UUID userId, Permission permission, ResourceScope scope) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists (
                  select 1 from user_role_assignment a
                  join role_permission rp on rp.role_code = a.role_code
                  where a.user_id = :user and a.revoked_at is null and rp.permission_code = :perm
                    and ( a.scope_type = 'PLATFORM'
                       or ( a.tenant_id = :tenant
                            and ( a.scope_type = 'ORGANIZATION'
                               or (a.scope_type = 'BUSINESS' and a.scope_id = :business)
                               or (a.scope_type = 'BRANCH' and a.scope_id = :branch) ) ) )
                )
                """)
                .param("user", userId)
                .param("perm", permission.name())
                .param("tenant", scope.tenantId())
                .param("business", scope.businessId())
                .param("branch", scope.branchId())
                .query(Boolean.class).single());
    }

    /**
     * Exige el permiso. Si falta responde 404 (no 403) para no revelar la existencia de recursos de otros
     * tenants/contextos, y deja constancia en auditoria.
     */
    public void require(UUID userId, Permission permission, ResourceScope scope, String entityType, Object entityId) {
        if (!can(userId, permission, scope)) {
            audit.recordIndependent(new Entry(userId, "ACCESS_DENIED:" + permission, entityType, entityId,
                    scope.tenantId(), null, Outcome.DENIED, null, null));
            throw NotFound.resource();
        }
    }

    public List<Assignment> assignmentsOf(UUID userId) {
        return jdbc.sql("""
                select role_code, scope_type, tenant_id, scope_id from user_role_assignment
                where user_id = :user and revoked_at is null order by granted_at
                """)
                .param("user", userId)
                .query((rs, i) -> new Assignment(rs.getString(1), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class)))
                .list();
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void grant(UUID userId, Role role, UUID tenantId, UUID scopeId, UUID grantedBy) {
        jdbc.sql("""
                insert into user_role_assignment (id, user_id, role_code, scope_type, tenant_id, scope_id, granted_by)
                values (:id, :user, :role, :scopeType, :tenant, :scope, :by)
                on conflict do nothing
                """)
                .param("id", UUID.randomUUID())
                .param("user", userId)
                .param("role", role.name())
                .param("scopeType", role.scope().name())
                .param("tenant", tenantId)
                .param("scope", scopeId)
                .param("by", grantedBy)
                .update();
        audit.record(new Entry(grantedBy, "ROLE_GRANTED", "user_role_assignment", userId, tenantId, null,
                Outcome.SUCCESS, null, java.util.Map.of("role", role.name(), "scopeId", String.valueOf(scopeId))));
    }
}
