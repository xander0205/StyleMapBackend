package co.stylemap.professionals.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.notifications.application.Outbox;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Experiencia laboral verificada. El profesional la pide desde su perfil independiente; el negocio la verifica o
 * la rechaza y puede dejar una reseña de su trabajo. El profesional decide si se muestran el negocio y la reseña.
 * Privacidad: cada negocio solo ve las solicitudes dirigidas a el; el perfil publico solo muestra lo verificado y
 * lo que el profesional eligio mostrar.
 */
@Service
public class WorkHistoryService {

    public record Claim(UUID id, UUID businessId, String businessName, String roleTitle, LocalDate startedOn,
            LocalDate endedOn, String status, String rejectReason, Integer businessRating, String businessComment,
            boolean showBusiness, boolean showReview, OffsetDateTime createdAt, OffsetDateTime decidedAt) {
    }

    /** Vista del negocio: solo datos del profesional necesarios para decidir. */
    public record BusinessClaim(UUID id, UUID professionalUserId, String professionalName, String roleTitle,
            LocalDate startedOn, LocalDate endedOn, String status, Integer businessRating, String businessComment,
            OffsetDateTime createdAt) {
    }

    /** Lo que se publica: tiempo de vinculacion y reputacion del profesional en ese negocio. */
    public record PublicExperience(String businessName, String roleTitle, LocalDate startedOn, LocalDate endedOn, long months,
            BigDecimal ratingInBusiness, long reviewsInBusiness, Integer businessRating, String businessComment) {
    }

    public record NewClaim(UUID businessId, String roleTitle, LocalDate startedOn, LocalDate endedOn) {
    }

    public record Decision(LocalDate startedOn, LocalDate endedOn, Integer rating, String comment, String reason) {
    }

    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    private static final String SELECT = """
            select c.id, c.business_id, b.name, c.role_title, c.started_on, c.ended_on, c.status, c.reject_reason,
                   c.business_rating, c.business_comment, c.show_business, c.show_review, c.created_at, c.decided_at
            from work_history_claim c join business b on b.id = c.business_id
            """;

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final Outbox outbox;
    private final Clock clock;
    private final ManagedProfiles managed;

    public WorkHistoryService(JdbcClient jdbc, AccessPolicy access, AuditService audit, Outbox outbox, Clock clock,
            ManagedProfiles managed) {
        this.managed = managed;
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.outbox = outbox;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ profesional

    @Transactional
    public Claim request(UUID professional, NewClaim c) {
        requireProfile(professional);
        managed.requireSelfManaged(professional);
        if (c.roleTitle() == null || c.roleTitle().isBlank() || c.startedOn() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "WORK_HISTORY_INVALID", "Indica el cargo y la fecha de inicio.");
        }
        LocalDate today = LocalDate.now(clock.withZone(BOGOTA));
        if (c.startedOn().isAfter(today) || (c.endedOn() != null && (c.endedOn().isBefore(c.startedOn()) || c.endedOn().isAfter(today)))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "WORK_HISTORY_DATES_INVALID",
                    "Revisa las fechas: no pueden ser futuras y el fin va después del inicio.");
        }
        UUID tenant = jdbc.sql("select tenant_id from business where id = :b and status = 'ACTIVE'").param("b", c.businessId())
                .query(UUID.class).optional().orElseThrow(NotFound::resource);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    insert into work_history_claim (id, professional_user_id, tenant_id, business_id, role_title, started_on,
                                                    ended_on, created_at, updated_at)
                    values (:id, :u, :t, :b, :role, :from, :to, :now, :now)
                    """).param("id", id).param("u", professional).param("t", tenant).param("b", c.businessId())
                    .param("role", c.roleTitle().trim()).param("from", c.startedOn()).param("to", c.endedOn())
                    .param("now", now()).update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "WORK_HISTORY_EXISTS",
                    "Ya tienes una solicitud pendiente o verificada con este negocio.");
        }
        audit.record(new Entry(professional, "WORK_HISTORY_REQUESTED", "work_history_claim", id, tenant, null, Outcome.SUCCESS,
                null, Map.of("business", c.businessId().toString())));
        outbox.publish("work_history_claim", id, "WORK_HISTORY_REQUESTED", tenant, "work.requested:" + id, Map.of());
        return mine(professional, id);
    }

    @Transactional(readOnly = true)
    public List<Claim> mine(UUID professional) {
        return jdbc.sql(SELECT + " where c.professional_user_id = :u and c.status <> 'WITHDRAWN' order by c.started_on desc")
                .param("u", professional).query(WorkHistoryService::map).list();
    }

    private Claim mine(UUID professional, UUID id) {
        return jdbc.sql(SELECT + " where c.id = :id and c.professional_user_id = :u").param("id", id).param("u", professional)
                .query(WorkHistoryService::map).optional().orElseThrow(NotFound::resource);
    }

    /** El profesional decide si se muestran el negocio y la resena que este dejo. */
    @Transactional
    public Claim visibility(UUID professional, UUID id, boolean showBusiness, boolean showReview) {
        Claim c = mine(professional, id);
        jdbc.sql("""
                update work_history_claim set show_business = :sb, show_review = :sr, updated_at = :now, version = version + 1
                where id = :id
                """).param("sb", showBusiness).param("sr", showBusiness && showReview).param("now", now()).param("id", c.id()).update();
        audit.record(new Entry(professional, "WORK_HISTORY_VISIBILITY", "work_history_claim", id, null, null, Outcome.SUCCESS, null,
                Map.of("showBusiness", showBusiness, "showReview", showBusiness && showReview)));
        return mine(professional, id);
    }

    /** Retirar: queda en el historial como WITHDRAWN (nunca se borra). */
    @Transactional
    public void withdraw(UUID professional, UUID id) {
        Claim c = mine(professional, id);
        if ("WITHDRAWN".equals(c.status())) {
            return;
        }
        jdbc.sql("update work_history_claim set status = 'WITHDRAWN', updated_at = :now, version = version + 1 where id = :id")
                .param("now", now()).param("id", id).update();
        audit.record(new Entry(professional, "WORK_HISTORY_WITHDRAWN", "work_history_claim", id, null, null, Outcome.SUCCESS,
                null, Map.of("from", c.status())));
    }

    // ------------------------------------------------------------------ negocio

    @Transactional(readOnly = true)
    public List<BusinessClaim> forBusiness(UUID actor, UUID businessId, String status) {
        requireStaff(actor, businessId);
        return jdbc.sql("""
                select c.id, c.professional_user_id, coalesce(pp.display_name, up.full_name, 'Profesional'), c.role_title,
                       c.started_on, c.ended_on, c.status, c.business_rating, c.business_comment, c.created_at
                from work_history_claim c
                left join professional_profile pp on pp.user_id = c.professional_user_id
                left join user_profile up on up.user_id = c.professional_user_id
                where c.business_id = :b and c.status in ('PENDING', 'VERIFIED')
                  and (cast(:s as varchar) is null or c.status = cast(:s as varchar))
                order by c.status desc, c.created_at desc limit 200
                """).param("b", businessId).param("s", status == null || status.isBlank() ? null : status.trim().toUpperCase())
                .query((rs, n) -> new BusinessClaim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class), rs.getString(7),
                        (Integer) rs.getObject(8), rs.getString(9), rs.getObject(10, OffsetDateTime.class))).list();
    }

    /** Verificar (el negocio puede corregir las fechas y dejar una resena en el mismo paso). */
    @Transactional
    public BusinessClaim verify(UUID actor, UUID businessId, UUID id, Decision d) {
        requireStaff(actor, businessId);
        Row r = row(businessId, id);
        if (!"PENDING".equals(r.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "WORK_HISTORY_NOT_PENDING", "Esta solicitud ya fue respondida.");
        }
        LocalDate from = d == null || d.startedOn() == null ? r.startedOn() : d.startedOn();
        LocalDate to = d == null ? r.endedOn() : d.endedOn() != null ? d.endedOn() : r.endedOn();
        if (to != null && to.isBefore(from)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "WORK_HISTORY_DATES_INVALID", "El fin va después del inicio.");
        }
        jdbc.sql("""
                update work_history_claim set status = 'VERIFIED', started_on = :from, ended_on = :to, decided_by = :a,
                    decided_at = :now, updated_at = :now, version = version + 1 where id = :id
                """).param("from", from).param("to", to).param("a", actor).param("now", now()).param("id", id).update();
        audit.record(new Entry(actor, "WORK_HISTORY_VERIFIED", "work_history_claim", id, r.tenant(), null, Outcome.SUCCESS, null,
                Map.of("startedOn", from.toString(), "endedOn", to == null ? "actual" : to.toString())));
        outbox.publish("work_history_claim", id, "WORK_HISTORY_VERIFIED", r.tenant(), "work.verified:" + id, Map.of());
        if (d != null && d.rating() != null) {
            saveReview(actor, r, d.rating(), d.comment(), false);
        }
        return businessClaim(businessId, id);
    }

    @Transactional
    public BusinessClaim reject(UUID actor, UUID businessId, UUID id, String reason) {
        requireStaff(actor, businessId);
        Row r = row(businessId, id);
        if (!"PENDING".equals(r.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "WORK_HISTORY_NOT_PENDING", "Esta solicitud ya fue respondida.");
        }
        jdbc.sql("""
                update work_history_claim set status = 'REJECTED', reject_reason = :r, decided_by = :a, decided_at = :now,
                    updated_at = :now, version = version + 1 where id = :id
                """).param("r", reason == null || reason.isBlank() ? null : reason.trim()).param("a", actor).param("now", now())
                .param("id", id).update();
        audit.record(new Entry(actor, "WORK_HISTORY_REJECTED", "work_history_claim", id, r.tenant(), null, Outcome.SUCCESS, reason,
                Map.of()));
        outbox.publish("work_history_claim", id, "WORK_HISTORY_REJECTED", r.tenant(), "work.rejected:" + id, Map.of());
        return jdbc.sql("""
                select c.id, c.professional_user_id, coalesce(pp.display_name, 'Profesional'), c.role_title, c.started_on, c.ended_on,
                       c.status, c.business_rating, c.business_comment, c.created_at
                from work_history_claim c left join professional_profile pp on pp.user_id = c.professional_user_id where c.id = :id
                """).param("id", id).query((rs, n) -> new BusinessClaim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class),
                rs.getString(7), (Integer) rs.getObject(8), rs.getString(9), rs.getObject(10, OffsetDateTime.class))).single();
    }

    /** Resena del negocio sobre el trabajo del profesional (solo sobre experiencias verificadas). */
    @Transactional
    public BusinessClaim review(UUID actor, UUID businessId, UUID id, Integer rating, String comment) {
        requireStaff(actor, businessId);
        Row r = row(businessId, id);
        if (!"VERIFIED".equals(r.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "WORK_HISTORY_NOT_VERIFIED", "Primero verifica la experiencia.");
        }
        saveReview(actor, r, rating, comment, true);
        return businessClaim(businessId, id);
    }

    private void saveReview(UUID actor, Row r, Integer rating, String comment, boolean notify) {
        if (rating == null || rating < 1 || rating > 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_RATING", "La calificación va de 1 a 5.");
        }
        if (comment != null && comment.length() > 1000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "COMMENT_TOO_LONG", "Máximo 1000 caracteres.");
        }
        jdbc.sql("""
                update work_history_claim set business_rating = :r, business_comment = :c, reviewed_by = :a, reviewed_at = :now,
                    updated_at = :now, version = version + 1 where id = :id
                """).param("r", rating).param("c", comment == null || comment.isBlank() ? null : comment.trim())
                .param("a", actor).param("now", now()).param("id", r.id()).update();
        audit.record(new Entry(actor, "WORK_HISTORY_REVIEWED", "work_history_claim", r.id(), r.tenant(), null, Outcome.SUCCESS,
                null, Map.of("rating", rating)));
        // Siempre se avisa al profesional: decide si la muestra (por defecto oculta).
        outbox.publish("work_history_claim", r.id(), "WORK_HISTORY_REVIEWED", r.tenant(),
                "work.reviewed:" + r.id() + ":" + now().toInstant().toEpochMilli(), Map.of());
    }

    // ------------------------------------------------------------------ publico

    /** Solo verificadas y que el profesional eligio mostrar; la resena del negocio solo si tambien la eligio. */
    @Transactional(readOnly = true)
    public List<PublicExperience> publicFor(UUID professional) {
        LocalDate today = LocalDate.now(clock.withZone(BOGOTA));
        return jdbc.sql("""
                select b.name, c.role_title, c.started_on, c.ended_on, rv.avg, coalesce(rv.n, 0), c.show_review,
                       c.business_rating, c.business_comment
                from work_history_claim c join business b on b.id = c.business_id
                join professional_profile pp on pp.user_id = c.professional_user_id and pp.public_profile_enabled
                left join lateral (select round(avg(r.rating), 1) as avg, count(*) as n from review r
                                   where r.target_type = 'PROFESSIONAL' and r.professional_user_id = c.professional_user_id
                                     and r.business_id = c.business_id and r.status = 'PUBLISHED') rv on true
                where c.professional_user_id = :u and c.status = 'VERIFIED' and c.show_business
                order by c.ended_on desc nulls first, c.started_on desc
                """).param("u", professional).query((rs, n) -> {
            LocalDate from = rs.getObject(3, LocalDate.class);
            LocalDate to = rs.getObject(4, LocalDate.class);
            boolean showReview = rs.getBoolean(7);
            return new PublicExperience(rs.getString(1), rs.getString(2), from, to,
                    Math.max(1, ChronoUnit.MONTHS.between(from, to == null ? today : to)), rs.getBigDecimal(5), rs.getLong(6),
                    showReview ? (Integer) rs.getObject(8) : null, showReview ? rs.getString(9) : null);
        }).list();
    }

    // ------------------------------------------------------------------ helpers

    private record Row(UUID id, UUID tenant, String status, LocalDate startedOn, LocalDate endedOn) {
    }

    private Row row(UUID businessId, UUID id) {
        return jdbc.sql("""
                select id, tenant_id, status, started_on, ended_on from work_history_claim
                where id = :id and business_id = :b for update
                """).param("id", id).param("b", businessId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class)))
                .optional().filter(r -> !"WITHDRAWN".equals(r.status())).orElseThrow(NotFound::resource);
    }

    private BusinessClaim businessClaim(UUID businessId, UUID id) {
        return jdbc.sql("""
                select c.id, c.professional_user_id, coalesce(pp.display_name, 'Profesional'), c.role_title, c.started_on, c.ended_on,
                       c.status, c.business_rating, c.business_comment, c.created_at
                from work_history_claim c left join professional_profile pp on pp.user_id = c.professional_user_id
                where c.id = :id and c.business_id = :b
                """).param("id", id).param("b", businessId).query((rs, n) -> new BusinessClaim(rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class),
                rs.getObject(6, LocalDate.class), rs.getString(7), (Integer) rs.getObject(8), rs.getString(9),
                rs.getObject(10, OffsetDateTime.class))).single();
    }

    private void requireStaff(UUID actor, UUID businessId) {
        UUID tenant = jdbc.sql("select tenant_id from business where id = :b").param("b", businessId).query(UUID.class)
                .optional().orElseThrow(NotFound::resource);
        access.require(actor, Permission.STAFF_MANAGE, ResourceScope.business(tenant, businessId), "business", businessId);
    }

    private void requireProfile(UUID userId) {
        boolean exists = jdbc.sql("select exists(select 1 from professional_profile where user_id = :u)").param("u", userId)
                .query(Boolean.class).single();
        if (!exists) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_PROFILE_REQUIRED", "Primero crea tu perfil profesional.");
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Claim map(ResultSet rs, int n) throws SQLException {
        return new Claim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class), rs.getString(7), rs.getString(8),
                (Integer) rs.getObject(9), rs.getString(10), rs.getBoolean(11), rs.getBoolean(12),
                rs.getObject(13, OffsetDateTime.class), rs.getObject(14, OffsetDateTime.class));
    }

    /** Variables para los avisos (las usa el resolvedor de notificaciones). */
    public static Map<String, String> vars(String professional, String business, String role, LocalDate from, LocalDate to) {
        Map<String, String> v = new HashMap<>();
        v.put("professional", professional);
        v.put("business", business);
        v.put("role", role);
        v.put("period", from + " a " + (to == null ? "hoy" : to.toString()));
        return v;
    }
}
