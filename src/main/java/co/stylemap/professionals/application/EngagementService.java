package co.stylemap.professionals.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Vinculos profesional-negocio. Reglas de privacidad:
 * <ul>
 *   <li>El negocio solo ve su propio vinculo (estado, sedes y servicios en SU negocio).</li>
 *   <li>Solo el profesional ve la lista completa de sus vinculos.</li>
 *   <li>Invitar por correo responde igual exista o no la cuenta (anti-enumeracion).</li>
 * </ul>
 */
@Service
public class EngagementService {

    public record BusinessSideProfessional(UUID engagementId, UUID professionalUserId, String displayName, String status,
            List<ProfessionalProfileService.Specialty> specialties, List<UUID> branchIds,
            boolean managedByThisBusiness) {
    }

    public record MyEngagement(UUID engagementId, UUID businessId, String businessName, String status,
            List<String> branchNames) {
    }

    record Engagement(UUID id, UUID tenantId, UUID businessId, UUID professionalUserId, String status) {
    }

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final Entitlements entitlements;
    private final ProfessionalProfileService profiles;
    private final ManagedProfiles managed;

    public EngagementService(JdbcClient jdbc, AccessPolicy access, AuditService audit, ProfessionalProfileService profiles,
            Entitlements entitlements, ManagedProfiles managed) {
        this.managed = managed;
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.entitlements = entitlements;
        this.profiles = profiles;
    }

    // ---------------- Lado negocio ----------------

    @Transactional
    public void invite(UUID actor, UUID businessId, String email) {
        UUID tenantId = businessTenant(businessId);
        access.require(actor, Permission.STAFF_MANAGE, ResourceScope.business(tenantId, businessId), "business", businessId);
        // El cupo se revisa antes de buscar el correo: la respuesta no revela si la cuenta existe.
        entitlements.requireCapacity(businessId, Feature.MAX_PROFESSIONALS);
        jdbc.sql("select id from user_account where email = :email and status = 'ACTIVE'")
                .param("email", email.trim().toLowerCase()).query(UUID.class).optional()
                // Una cuenta corporativa gestionada por otro negocio no recibe invitaciones (misma respuesta).
                .filter(professionalId -> managed.of(professionalId).map(m -> m.businessId().equals(businessId)).orElse(true))
                .ifPresent(professionalId -> {
                    UUID id = UUID.randomUUID();
                    int created = jdbc.sql("""
                            insert into business_professional (id, tenant_id, business_id, professional_user_id, invited_by)
                            values (:id, :tenant, :business, :pro, :by)
                            on conflict do nothing
                            """)
                            .param("id", id).param("tenant", tenantId).param("business", businessId)
                            .param("pro", professionalId).param("by", actor).update();
                    if (created == 1) {
                        audit.record(new Entry(actor, "PROFESSIONAL_INVITED", "business_professional", id, tenantId, null,
                                Outcome.SUCCESS, null, null));
                    }
                });
    }

    @Transactional(readOnly = true)
    public List<BusinessSideProfessional> listForBusiness(UUID actor, UUID businessId) {
        UUID tenantId = businessTenant(businessId);
        access.require(actor, Permission.BUSINESS_READ, ResourceScope.business(tenantId, businessId), "business", businessId);
        return jdbc.sql("""
                select bp.id, bp.professional_user_id, coalesce(pp.display_name, up.full_name), bp.status,
                       coalesce(pp.managed_by_business_id = bp.business_id, false)
                from business_professional bp
                join user_profile up on up.user_id = bp.professional_user_id
                left join professional_profile pp on pp.user_id = bp.professional_user_id
                where bp.business_id = :business and bp.status in ('INVITED', 'ACTIVE')
                order by 3
                """)
                .param("business", businessId)
                .query((rs, i) -> {
                    UUID engagementId = rs.getObject(1, UUID.class);
                    UUID proId = rs.getObject(2, UUID.class);
                    return new BusinessSideProfessional(engagementId, proId, rs.getString(3), rs.getString(4),
                            profiles.specialtiesOf(proId), branchIdsOf(engagementId), rs.getBoolean(5));
                })
                .list();
    }

    @Transactional
    public void assignToBranch(UUID actor, UUID engagementId, UUID branchId) {
        Engagement e = manageable(actor, engagementId);
        requireActive(e);
        requireBranchOfBusiness(branchId, e.businessId());
        jdbc.sql("""
                insert into branch_assignment (id, tenant_id, branch_id, business_professional_id)
                values (:id, :tenant, :branch, :bp)
                on conflict (branch_id, business_professional_id) do update set active = true
                """)
                .param("id", UUID.randomUUID()).param("tenant", e.tenantId()).param("branch", branchId).param("bp", engagementId)
                .update();
        audit.record(new Entry(actor, "PROFESSIONAL_ASSIGNED_TO_BRANCH", "business_professional", engagementId, e.tenantId(),
                null, Outcome.SUCCESS, null, Map.of("branchId", branchId.toString())));
    }

    @Transactional
    public void unassignFromBranch(UUID actor, UUID engagementId, UUID branchId) {
        Engagement e = manageable(actor, engagementId);
        jdbc.sql("update branch_assignment set active = false where business_professional_id = :bp and branch_id = :branch")
                .param("bp", engagementId).param("branch", branchId).update();
        audit.record(new Entry(actor, "PROFESSIONAL_UNASSIGNED_FROM_BRANCH", "business_professional", engagementId,
                e.tenantId(), null, Outcome.SUCCESS, null, Map.of("branchId", branchId.toString())));
    }

    @Transactional
    public void endByBusiness(UUID actor, UUID engagementId, String reason) {
        Engagement e = manageable(actor, engagementId);
        end(actor, e, reason);
    }

    // ---------------- Lado profesional ----------------

    @Transactional(readOnly = true)
    public List<MyEngagement> mine(UUID professionalId) {
        return jdbc.sql("""
                select bp.id, b.id, b.name, bp.status
                from business_professional bp join business b on b.id = bp.business_id
                where bp.professional_user_id = :pro
                order by bp.invited_at desc
                """)
                .param("pro", professionalId)
                .query((rs, i) -> {
                    UUID id = rs.getObject(1, UUID.class);
                    return new MyEngagement(id, rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), branchNamesOf(id));
                })
                .list();
    }

    @Transactional
    public void respond(UUID professionalId, UUID engagementId, boolean accept) {
        Engagement e = own(professionalId, engagementId);
        if (!"INVITED".equals(e.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "INVITATION_NOT_PENDING", "La invitacion ya fue respondida.");
        }
        jdbc.sql("update business_professional set status = :status, responded_at = now(), version = version + 1 where id = :id")
                .param("status", accept ? "ACTIVE" : "DECLINED").param("id", engagementId).update();
        audit.record(new Entry(professionalId, accept ? "INVITATION_ACCEPTED" : "INVITATION_DECLINED", "business_professional",
                engagementId, e.tenantId(), null, Outcome.SUCCESS, null, null));
    }

    @Transactional
    public void leave(UUID professionalId, UUID engagementId) {
        end(professionalId, own(professionalId, engagementId), "professional left");
    }

    // ---------------- helpers ----------------

    /** Carga el vinculo y exige STAFF_MANAGE sobre su negocio (404 si no). */
    Engagement manageable(UUID actor, UUID engagementId) {
        Engagement e = load(engagementId);
        access.require(actor, Permission.STAFF_MANAGE, ResourceScope.business(e.tenantId(), e.businessId()),
                "business_professional", engagementId);
        return e;
    }

    private Engagement own(UUID professionalId, UUID engagementId) {
        Engagement e = load(engagementId);
        if (!e.professionalUserId().equals(professionalId)) {
            throw NotFound.resource();
        }
        return e;
    }

    Engagement load(UUID engagementId) {
        return jdbc.sql("select id, tenant_id, business_id, professional_user_id, status from business_professional where id = :id")
                .param("id", engagementId)
                .query((rs, i) -> new Engagement(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5)))
                .optional().orElseThrow(NotFound::resource);
    }

    static void requireActive(Engagement e) {
        if (!"ACTIVE".equals(e.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "ENGAGEMENT_NOT_ACTIVE", "El profesional aun no acepta o ya no esta vinculado.");
        }
    }

    private void end(UUID actor, Engagement e, String reason) {
        if (!"ACTIVE".equals(e.status()) && !"INVITED".equals(e.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "ENGAGEMENT_NOT_ACTIVE", "El vinculo ya termino.");
        }
        jdbc.sql("update business_professional set status = 'ENDED', ended_at = now(), version = version + 1 where id = :id")
                .param("id", e.id()).update();
        jdbc.sql("update branch_assignment set active = false where business_professional_id = :id").param("id", e.id()).update();
        jdbc.sql("update professional_service set active = false, updated_at = now() where business_professional_id = :id")
                .param("id", e.id()).update();
        audit.record(new Entry(actor, "ENGAGEMENT_ENDED", "business_professional", e.id(), e.tenantId(), null,
                Outcome.SUCCESS, reason, null));
    }

    private void requireBranchOfBusiness(UUID branchId, UUID businessId) {
        Boolean ok = jdbc.sql("select exists(select 1 from branch where id = :id and business_id = :business)")
                .param("id", branchId).param("business", businessId).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(ok)) {
            throw NotFound.resource();
        }
    }

    private UUID businessTenant(UUID businessId) {
        return jdbc.sql("select tenant_id from business where id = :id").param("id", businessId)
                .query(UUID.class).optional().orElseThrow(NotFound::resource);
    }

    private List<UUID> branchIdsOf(UUID engagementId) {
        return jdbc.sql("select branch_id from branch_assignment where business_professional_id = :id and active")
                .param("id", engagementId).query(UUID.class).list();
    }

    private List<String> branchNamesOf(UUID engagementId) {
        return jdbc.sql("""
                select s.name from branch_assignment a join branch s on s.id = a.branch_id
                where a.business_professional_id = :id and a.active order by s.name
                """).param("id", engagementId).query(String.class).list();
    }
}
