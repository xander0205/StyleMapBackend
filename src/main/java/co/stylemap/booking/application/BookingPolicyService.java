package co.stylemap.booking.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.shared.web.NotFound;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

/** Politica de reserva por contexto: antelacion minima, limite para cancelar, minutos de retencion y tolerancia de no-show. */
@Service
public class BookingPolicyService {

    public record Policy(int minNoticeMinutes, int cancellationCutoffMinutes, int holdMinutes,
            int noShowToleranceMinutes, boolean professionalCanMarkNoShow) {
        static final Policy DEFAULT = new Policy(60, 120, 10, 10, false);
    }

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;

    public BookingPolicyService(JdbcClient jdbc, AccessPolicy access, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    Policy of(UUID contextId) {
        return jdbc.sql("""
                select min_notice_minutes, cancellation_cutoff_minutes, hold_minutes, no_show_tolerance_minutes,
                       professional_can_mark_no_show from booking_policy
                where operating_context_id = :ctx
                """).param("ctx", contextId)
                .query((rs, i) -> new Policy(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                        rs.getBoolean(5))).optional().orElse(Policy.DEFAULT);
    }

    @Transactional(readOnly = true)
    public Policy forBranch(UUID actor, UUID branchId) {
        return of(branchContext(actor, branchId, Permission.BRANCH_READ)[0]);
    }

    @Transactional
    public Policy updateBranch(UUID actor, UUID branchId, Policy p) {
        UUID[] ctx = branchContext(actor, branchId, Permission.BRANCH_MANAGE);
        return save(actor, ctx[0], ctx[1], p);
    }

    @Transactional(readOnly = true)
    public Policy forIndependent(UUID owner) {
        return of(independentContext(owner));
    }

    @Transactional
    public Policy updateIndependent(UUID owner, Policy p) {
        return save(owner, independentContext(owner), null, p);
    }

    /**
     * Antelacion minima permitida: una sola opcion entre 15, 30, 45 y 60 minutos (decision de producto 2026-12-13).
     * 0 (sin antelacion) se mantiene por compatibilidad; las pantallas no lo ofrecen.
     */
    public static final java.util.Set<Integer> MIN_NOTICE_OPTIONS = java.util.Set.of(0, 15, 30, 45, 60);

    private Policy save(UUID actor, UUID contextId, UUID tenantId, Policy p) {
        if (!MIN_NOTICE_OPTIONS.contains(p.minNoticeMinutes())) {
            throw new co.stylemap.shared.web.ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_MIN_NOTICE", "La antelacion minima debe ser 15, 30, 45 o 60 minutos.");
        }
        jdbc.sql("""
                insert into booking_policy (operating_context_id, min_notice_minutes, cancellation_cutoff_minutes,
                                            hold_minutes, no_show_tolerance_minutes, professional_can_mark_no_show, updated_by)
                values (:ctx, :n, :c, :h, :ns, :pns, :by)
                on conflict (operating_context_id) do update set min_notice_minutes = excluded.min_notice_minutes,
                    cancellation_cutoff_minutes = excluded.cancellation_cutoff_minutes,
                    hold_minutes = excluded.hold_minutes,
                    no_show_tolerance_minutes = excluded.no_show_tolerance_minutes,
                    professional_can_mark_no_show = excluded.professional_can_mark_no_show, updated_by = excluded.updated_by, updated_at = now()
                """)
                .param("ctx", contextId).param("n", p.minNoticeMinutes()).param("c", p.cancellationCutoffMinutes())
                .param("h", p.holdMinutes()).param("ns", p.noShowToleranceMinutes())
                .param("pns", p.professionalCanMarkNoShow()).param("by", actor).update();
        audit.record(new Entry(actor, "BOOKING_POLICY_UPDATED", "operating_context", contextId, tenantId, contextId,
                Outcome.SUCCESS, null, Map.of("minNoticeMinutes", p.minNoticeMinutes(),
                "cancellationCutoffMinutes", p.cancellationCutoffMinutes(), "holdMinutes", p.holdMinutes(),
                "noShowToleranceMinutes", p.noShowToleranceMinutes(),
                "professionalCanMarkNoShow", p.professionalCanMarkNoShow())));
        return of(contextId);
    }

    /** [contextId, tenantId] tras exigir el permiso sobre la sede. */
    private UUID[] branchContext(UUID actor, UUID branchId, Permission permission) {
        record Loc(UUID ctx, UUID tenant, UUID business) {
        }
        Loc loc = jdbc.sql("""
                select c.id, c.tenant_id, b.business_id from operating_context c join branch b on b.id = c.branch_id
                where c.branch_id = :b and c.type = 'BUSINESS_BRANCH'
                """).param("b", branchId)
                .query((rs, i) -> new Loc(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)))
                .optional().orElseThrow(NotFound::resource);
        access.require(actor, permission, ResourceScope.branch(loc.tenant(), loc.business(), branchId), "branch", branchId);
        return new UUID[] {loc.ctx(), loc.tenant()};
    }

    private UUID independentContext(UUID owner) {
        return jdbc.sql("select id from operating_context where type = 'INDEPENDENT' and owner_user_id = :u")
                .param("u", owner).query(UUID.class).optional().orElseThrow(NotFound::resource);
    }
}
