package co.stylemap.tenancy.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Contextos operativos (ADR-0003). Reglas de visibilidad:
 * <ul>
 *   <li>INDEPENDENT: solo lo ve su duenno (el profesional). Ningun rol de negocio lo cubre, ni siquiera PLATFORM.</li>
 *   <li>BUSINESS_BRANCH: lo ve quien tenga SCHEDULE_READ sobre esa sede o el profesional vinculado y asignado a ella.</li>
 * </ul>
 */
@Service
public class ContextService {

    public record ContextView(UUID id, String type, String displayName, String timezone, UUID branchId, UUID businessId,
            String status) {
    }

    private record Row(ContextView view, UUID tenantId, UUID ownerUserId) {
    }

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;

    private final co.stylemap.professionals.application.ManagedProfiles managed;

    public ContextService(JdbcClient jdbc, AccessPolicy access, AuditService audit,
            co.stylemap.professionals.application.ManagedProfiles managed) {
        this.managed = managed;
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    /** Un unico espacio independiente por persona: identidad global, sin cuentas duplicadas. */
    @Transactional
    public ContextView createIndependentWorkspace(UUID actor, String displayName, String timezone) {
        managed.requireSelfManaged(actor);
        String tz = validTimezone(timezone);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    insert into operating_context (id, type, owner_user_id, display_name, timezone)
                    values (:id, 'INDEPENDENT', :owner, :name, :tz)
                    """)
                    .param("id", id).param("owner", actor).param("name", displayName.trim()).param("tz", tz).update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "INDEPENDENT_WORKSPACE_EXISTS", "Ya tienes un espacio independiente.");
        }
        audit.record(new Entry(actor, "INDEPENDENT_WORKSPACE_CREATED", "operating_context", id, null, id, Outcome.SUCCESS,
                null, Map.of("displayName", displayName)));
        return load(id).view();
    }

    /** Direccion del lugar (solo se entrega a quien tiene cita o turno alli) y zona que cubre a domicilio (publica). */
    public record Place(String placeAddress, String placeReference, String homeServiceArea) {
    }

    @Transactional(readOnly = true)
    public Place place(UUID actor) {
        return jdbc.sql("""
                select place_address, place_reference, home_service_area from operating_context
                where type = 'INDEPENDENT' and owner_user_id = :u
                """).param("u", actor).query((rs, n) -> new Place(rs.getString(1), rs.getString(2), rs.getString(3)))
                .optional().orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "INDEPENDENT_WORKSPACE_REQUIRED",
                        "Primero crea tu espacio independiente."));
    }

    @Transactional
    public Place savePlace(UUID actor, String address, String reference, String area) {
        int n = jdbc.sql("""
                update operating_context set place_address = :a, place_reference = :r, home_service_area = :z
                where type = 'INDEPENDENT' and owner_user_id = :u
                """).param("a", blankToNull(address)).param("r", blankToNull(reference)).param("z", blankToNull(area))
                .param("u", actor).update();
        if (n == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "INDEPENDENT_WORKSPACE_REQUIRED", "Primero crea tu espacio independiente.");
        }
        audit.record(new Entry(actor, "INDEPENDENT_PLACE_SAVED", "operating_context", null, null, null, Outcome.SUCCESS,
                null, Map.of("hasAddress", blankToNull(address) != null, "hasArea", blankToNull(area) != null)));
        return place(actor);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    @Transactional(readOnly = true)
    public ContextView get(UUID actor, UUID contextId) {
        Row row = load(contextId);
        if (!canRead(actor, row)) {
            audit.recordIndependent(new Entry(actor, "ACCESS_DENIED:CONTEXT_READ", "operating_context", contextId,
                    row.tenantId(), null, Outcome.DENIED, null, null));
            throw NotFound.resource();
        }
        return row.view();
    }

    /** Contextos que el usuario puede operar: su espacio independiente + sedes donde tiene SCHEDULE_READ. */
    @Transactional(readOnly = true)
    public List<ContextView> listMine(UUID actor) {
        return jdbc.sql(SELECT + """
                where (c.type = 'INDEPENDENT' and c.owner_user_id = :user)
                   or (c.type = 'BUSINESS_BRANCH' and exists (
                        select 1 from user_role_assignment a
                        join role_permission rp on rp.role_code = a.role_code and rp.permission_code = 'SCHEDULE_READ'
                        where a.user_id = :user and a.revoked_at is null
                          and ( a.scope_type = 'PLATFORM'
                             or (a.tenant_id = c.tenant_id and ( a.scope_type = 'ORGANIZATION'
                                   or (a.scope_type = 'BUSINESS' and a.scope_id = s.business_id)
                                   or (a.scope_type = 'BRANCH' and a.scope_id = s.id))))))
                   or (c.type = 'BUSINESS_BRANCH' and exists (
                        select 1 from branch_assignment ba
                        join business_professional bp on bp.id = ba.business_professional_id and bp.status = 'ACTIVE'
                        where ba.branch_id = c.branch_id and ba.active and bp.professional_user_id = :user))
                order by c.type desc, c.display_name
                """)
                .param("user", actor).query(ContextService::map).list().stream().map(Row::view).toList();
    }

    private boolean canRead(UUID actor, Row row) {
        if ("INDEPENDENT".equals(row.view().type())) {
            return actor.equals(row.ownerUserId());
        }
        return access.can(actor, Permission.SCHEDULE_READ,
                ResourceScope.branch(row.tenantId(), row.view().businessId(), row.view().branchId()))
                || isAssignedProfessional(actor, row.view().branchId());
    }

    /** El profesional vinculado (ACTIVE) y asignado a la sede opera ese contexto, sin ver otros contextos del negocio. */
    private boolean isAssignedProfessional(UUID actor, UUID branchId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists (select 1 from branch_assignment ba
                  join business_professional bp on bp.id = ba.business_professional_id and bp.status = 'ACTIVE'
                  where ba.branch_id = :branch and ba.active and bp.professional_user_id = :user)
                """).param("branch", branchId).param("user", actor).query(Boolean.class).single());
    }

    private Row load(UUID id) {
        return jdbc.sql(SELECT + " where c.id = :id").param("id", id).query(ContextService::map).optional()
                .orElseThrow(NotFound::resource);
    }

    private static String validTimezone(String tz) {
        if (tz == null || tz.isBlank()) {
            return "America/Bogota";
        }
        try {
            return ZoneId.of(tz.trim()).getId();
        } catch (DateTimeException e) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_TIMEZONE", "Zona horaria IANA no valida.");
        }
    }

    private static final String SELECT = """
            select c.id, c.type, c.display_name, c.timezone, c.branch_id, s.business_id, c.status, c.tenant_id, c.owner_user_id
            from operating_context c left join branch s on s.id = c.branch_id
            """;

    private static Row map(ResultSet rs, int i) throws SQLException {
        return new Row(new ContextView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getString(7)),
                rs.getObject(8, UUID.class), rs.getObject(9, UUID.class));
    }
}
