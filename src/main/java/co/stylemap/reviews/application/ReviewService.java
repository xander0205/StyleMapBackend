package co.stylemap.reviews.application;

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
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Resenas verificadas (ADR-0014): solo de una atencion completada del propio cliente, una por objetivo y atencion.
 * La misma resena de un profesional cuenta para su promedio global y para el de la sede donde ocurrio.
 * Lo publico nunca expone correo ni apellido completo; lo oculto por moderacion no cuenta en los promedios.
 */
@Service
public class ReviewService {

    public static final Duration REVIEW_WINDOW = Duration.ofDays(90);
    public static final int MAX_PAGE = 50;

    public enum Target { BRANCH, PROFESSIONAL }

    public enum Source { APPOINTMENT, QUEUE_TICKET }

    public record CreateCommand(Source sourceType, UUID sourceId, Target targetType, UUID professionalUserId, int rating,
            String comment) {
    }

    public record Response(String body, String role, OffsetDateTime createdAt) {
    }

    public record ReviewView(UUID id, Target targetType, int rating, String comment, String authorName, LocalDate visitDate,
            String contextName, UUID branchId, UUID professionalUserId, String professionalName, String status,
            Response response, OffsetDateTime createdAt) {
    }

    public record Summary(BigDecimal average, long count, List<Long> distribution) {
        static final Summary EMPTY = new Summary(null, 0, List.of(0L, 0L, 0L, 0L, 0L));
    }

    public record ContextSummary(String contextName, UUID branchId, Summary summary) {
    }

    public record ProfessionalReputation(UUID professionalUserId, Summary global, List<ContextSummary> byContext) {
    }

    public record Page<T>(List<T> items, int page, int size, long total) {
    }

    public record ReviewTarget(Target targetType, UUID professionalUserId, String name, UUID reviewId, Integer rating) {
    }

    public record Reviewable(Source sourceType, UUID sourceId, String contextName, UUID branchId, OffsetDateTime attendedAt,
            String services, List<ReviewTarget> targets) {
    }

    public record ReportView(UUID id, UUID reviewId, String reason, String details, String status, OffsetDateTime createdAt,
            ReviewView review, long openReportsForReview) {
    }

    /** Fuente cargada desde la BD: ids y contexto NUNCA vienen del cliente. */
    private record Attendance(Source type, UUID id, UUID customer, String status, UUID contextId, UUID tenantId,
            UUID businessId, UUID branchId, Instant attendedAt, List<UUID> professionals) {
    }

    private static final String VIEW_SELECT = """
            select r.id, r.target_type, r.rating, r.comment, r.status, r.attended_at, r.created_at, r.branch_id,
                   r.professional_user_id, c.display_name as context_name, c.timezone,
                   coalesce(pp.display_name, pu.full_name) as professional_name, au.full_name as author,
                   rr.body as response_body, rr.responder_role, rr.created_at as response_at
            from review r
            join operating_context c on c.id = r.operating_context_id
            join user_profile au on au.user_id = r.customer_user_id
            left join professional_profile pp on pp.user_id = r.professional_user_id
            left join user_profile pu on pu.user_id = r.professional_user_id
            left join review_response rr on rr.review_id = r.id
            """;

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final JsonMapper json;
    private final Clock clock;

    public ReviewService(JdbcClient jdbc, AccessPolicy access, AuditService audit, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    // ---------------- Cliente ----------------

    /** Atenciones completadas en la ventana de resena, con lo que ya califico y lo que le falta. */
    @Transactional(readOnly = true)
    public List<Reviewable> reviewable(UUID customer) {
        Instant since = clock.instant().minus(REVIEW_WINDOW);
        List<Reviewable> out = new ArrayList<>();
        for (Attendance a : attendancesOf(customer, since)) {
            Map<String, Object[]> done = new LinkedHashMap<>();
            jdbc.sql("""
                    select target_type, professional_user_id, id, rating from review
                    where (appointment_id = :id or queue_ticket_id = :id)
                    """).param("id", a.id())
                    .query((rs, i) -> done.put(rs.getString(1) + ":" + rs.getObject(2, UUID.class),
                            new Object[] {rs.getObject(3, UUID.class), rs.getInt(4)}))
                    .list();
            List<ReviewTarget> targets = new ArrayList<>();
            if (a.branchId() != null) {
                Object[] d = done.get("BRANCH:null");
                targets.add(new ReviewTarget(Target.BRANCH, null, contextName(a.contextId()), d == null ? null : (UUID) d[0],
                        d == null ? null : (Integer) d[1]));
            }
            for (UUID pro : a.professionals()) {
                Object[] d = done.get("PROFESSIONAL:" + pro);
                targets.add(new ReviewTarget(Target.PROFESSIONAL, pro, professionalName(pro), d == null ? null : (UUID) d[0],
                        d == null ? null : (Integer) d[1]));
            }
            ZoneId zone = zoneOf(a.contextId());
            out.add(new Reviewable(a.type(), a.id(), contextName(a.contextId()), a.branchId(),
                    a.attendedAt().atZone(zone).toOffsetDateTime(), servicesOf(a), targets));
        }
        return out;
    }

    @Transactional
    public ReviewView create(UUID customer, CreateCommand cmd) {
        if (cmd.rating() < 1 || cmd.rating() > 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_RATING", "La calificacion va de 1 a 5.");
        }
        Attendance a = attendance(cmd.sourceType(), cmd.sourceId());
        if (a == null || !a.customer().equals(customer)) {
            throw NotFound.resource();
        }
        if (!"COMPLETED".equals(a.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "ATTENTION_NOT_COMPLETED",
                    "Solo puedes calificar una atencion que ya se completo.");
        }
        if (a.attendedAt().isBefore(clock.instant().minus(REVIEW_WINDOW))) {
            throw new ApiException(HttpStatus.CONFLICT, "REVIEW_WINDOW_CLOSED",
                    "El plazo para calificar esta atencion (" + REVIEW_WINDOW.toDays() + " dias) ya termino.");
        }
        UUID professional = null;
        if (cmd.targetType() == Target.BRANCH) {
            if (a.branchId() == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "NO_BRANCH_TO_REVIEW",
                        "Esta atencion fue en un espacio independiente: califica al profesional.");
            }
        } else {
            professional = cmd.professionalUserId();
            if (professional == null || !a.professionals().contains(professional)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PROFESSIONAL_NOT_IN_ATTENTION",
                        "Solo puedes calificar a quien te atendio.");
            }
        }
        String comment = cmd.comment() == null || cmd.comment().isBlank() ? null : cmd.comment().strip();
        if (comment != null && comment.length() > 1000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "COMMENT_TOO_LONG", "Maximo 1000 caracteres.");
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    insert into review (id, target_type, customer_user_id, appointment_id, queue_ticket_id, operating_context_id,
                                        tenant_id, business_id, branch_id, professional_user_id, rating, comment, attended_at)
                    values (:id, :target, :customer, :appt, :ticket, :ctx, :tenant, :biz, :branch, :pro, :rating, :comment, :at)
                    """)
                    .param("id", id).param("target", cmd.targetType().name()).param("customer", customer)
                    .param("appt", a.type() == Source.APPOINTMENT ? a.id() : null)
                    .param("ticket", a.type() == Source.QUEUE_TICKET ? a.id() : null)
                    .param("ctx", a.contextId()).param("tenant", a.tenantId()).param("biz", a.businessId())
                    .param("branch", cmd.targetType() == Target.BRANCH ? a.branchId() : a.branchId())
                    .param("pro", professional).param("rating", cmd.rating()).param("comment", comment)
                    .param("at", java.sql.Timestamp.from(a.attendedAt()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_REVIEWED", "Ya calificaste esto para esta atencion.");
        }
        audit.record(new Entry(customer, "REVIEW_CREATED", "review", id, a.tenantId(), a.contextId(), Outcome.SUCCESS, null,
                Map.of("target", cmd.targetType().name(), "rating", cmd.rating())));
        outbox(id, "REVIEW_CREATED", "review.created:" + id, a.tenantId(), Map.of("reviewId", id.toString(),
                "target", cmd.targetType().name(), "rating", String.valueOf(cmd.rating())));
        return view(id, true);
    }

    // ---------------- Publico ----------------

    @Transactional(readOnly = true)
    public Summary branchSummary(UUID branchId) {
        return summary("r.target_type = 'BRANCH' and r.branch_id = :x", branchId);
    }

    @Transactional(readOnly = true)
    public Page<ReviewView> branchReviews(UUID branchId, int page, int size) {
        requireActiveBranch(branchId);
        return page("r.target_type = 'BRANCH' and r.branch_id = :x and r.status = 'PUBLISHED'", branchId, null, page, size,
                false);
    }

    @Transactional(readOnly = true)
    public ProfessionalReputation reputation(UUID professional) {
        List<ContextSummary> byContext = new ArrayList<>();
        jdbc.sql("""
                select distinct r.operating_context_id, c.display_name, r.branch_id from review r
                join operating_context c on c.id = r.operating_context_id
                where r.target_type = 'PROFESSIONAL' and r.professional_user_id = :p and r.status = 'PUBLISHED'
                order by c.display_name
                """).param("p", professional)
                .query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)})
                .list()
                .forEach(row -> byContext.add(new ContextSummary((String) row[1], (UUID) row[2],
                        summary2("r.target_type = 'PROFESSIONAL' and r.professional_user_id = :x and r.operating_context_id = :y",
                                professional, (UUID) row[0]))));
        return new ProfessionalReputation(professional,
                summary("r.target_type = 'PROFESSIONAL' and r.professional_user_id = :x", professional), byContext);
    }

    /** Resenas publicas del profesional; con branchId solo las de esa sede (reputacion contextual). */
    @Transactional(readOnly = true)
    public Page<ReviewView> professionalReviews(UUID professional, UUID branchId, int page, int size) {
        String where = "r.target_type = 'PROFESSIONAL' and r.professional_user_id = :x and r.status = 'PUBLISHED'"
                + (branchId == null ? "" : " and r.branch_id = :y");
        return page(where, professional, branchId, page, size, false);
    }

    // ---------------- Negocio y profesional ----------------

    /** Resenas de la sede (y de sus profesionales en ESA sede) para el equipo; incluye las ocultas. */
    @Transactional(readOnly = true)
    public Page<ReviewView> branchReviewsForStaff(UUID actor, UUID branchId, int page, int size) {
        Object[] b = branchScope(branchId);
        access.require(actor, Permission.BRANCH_READ, ResourceScope.branch((UUID) b[0], (UUID) b[1], branchId), "branch", branchId);
        return page("r.branch_id = :x", branchId, null, page, size, true);
    }

    /** Todas las resenas del propio profesional (todos sus contextos): vista privada suya. */
    @Transactional(readOnly = true)
    public Page<ReviewView> mineAsProfessional(UUID me, int page, int size) {
        return page("r.target_type = 'PROFESSIONAL' and r.professional_user_id = :x", me, null, page, size, true);
    }

    @Transactional
    public ReviewView respond(UUID actor, UUID reviewId, String body) {
        if (body == null || body.isBlank() || body.strip().length() > 1000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_RESPONSE", "La respuesta debe tener 1 a 1000 caracteres.");
        }
        Map<String, Object> r = row(reviewId);
        String role;
        if ("BRANCH".equals(r.get("target_type"))) {
            access.require(actor, Permission.BRANCH_MANAGE, ResourceScope.branch((UUID) r.get("tenant_id"),
                    (UUID) r.get("business_id"), (UUID) r.get("branch_id")), "review", reviewId);
            role = "BUSINESS";
        } else {
            if (!actor.equals(r.get("professional_user_id"))) {
                throw NotFound.resource();
            }
            role = "PROFESSIONAL";
        }
        jdbc.sql("""
                insert into review_response (review_id, responder_user_id, responder_role, body) values (:r, :u, :role, :body)
                on conflict (review_id) do update set body = excluded.body, responder_user_id = excluded.responder_user_id,
                    updated_at = now()
                """).param("r", reviewId).param("u", actor).param("role", role).param("body", body.strip()).update();
        audit.record(new Entry(actor, "REVIEW_RESPONDED", "review", reviewId, (UUID) r.get("tenant_id"),
                (UUID) r.get("operating_context_id"), Outcome.SUCCESS, null, Map.of("role", role)));
        return view(reviewId, true);
    }

    @Transactional
    public void report(UUID actor, UUID reviewId, String reason, String details) {
        Map<String, Object> r = row(reviewId);
        if (!"PUBLISHED".equals(r.get("status"))) {
            throw NotFound.resource();
        }
        if (reason == null || !List.of("OFFENSIVE", "FALSE", "PERSONAL_DATA", "SPAM", "OTHER").contains(reason)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_REASON", "Motivo de reporte no valido.");
        }
        try {
            jdbc.sql("""
                    insert into review_report (id, review_id, reporter_user_id, reason, details)
                    values (:id, :r, :u, :reason, :details)
                    """).param("id", UUID.randomUUID()).param("r", reviewId).param("u", actor).param("reason", reason)
                    .param("details", details == null || details.isBlank() ? null : details.strip()).update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_REPORTED", "Ya reportaste esta resena.");
        }
        audit.record(new Entry(actor, "REVIEW_REPORTED", "review", reviewId, (UUID) r.get("tenant_id"),
                (UUID) r.get("operating_context_id"), Outcome.SUCCESS, null, Map.of("reason", reason)));
    }

    // ---------------- Moderacion de plataforma ----------------

    @Transactional(readOnly = true)
    public List<ReportView> reports(UUID actor, String status) {
        requirePlatform(actor);
        String st = status == null || status.isBlank() ? "OPEN" : status;
        return jdbc.sql("""
                select p.id, p.review_id, p.reason, p.details, p.status, p.created_at,
                       (select count(*) from review_report o where o.review_id = p.review_id and o.status = 'OPEN') as open_count
                from review_report p where p.status = :st order by p.created_at limit 200
                """).param("st", st)
                .query((rs, i) -> new Object[] {rs.getObject("id", UUID.class), rs.getObject("review_id", UUID.class),
                        rs.getString("reason"), rs.getString("details"), rs.getString("status"),
                        rs.getObject("created_at", OffsetDateTime.class), rs.getLong("open_count")})
                .list().stream()
                .map(o -> new ReportView((UUID) o[0], (UUID) o[1], (String) o[2], (String) o[3], (String) o[4],
                        (OffsetDateTime) o[5], view((UUID) o[1], true), (Long) o[6]))
                .toList();
    }

    /** KEEP deja la resena; HIDE la oculta (no se borra: deja de verse y de contar). Cierra todos sus reportes abiertos. */
    @Transactional
    public ReviewView moderate(UUID actor, UUID reviewId, String decision, String note) {
        requirePlatform(actor);
        Map<String, Object> r = row(reviewId);
        String reportStatus = switch (decision == null ? "" : decision) {
            case "KEEP" -> "KEPT";
            case "HIDE" -> "HIDDEN";
            case "RESTORE" -> "KEPT";
            default -> throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_DECISION", "Decision: KEEP, HIDE o RESTORE.");
        };
        String reviewStatus = "HIDE".equals(decision) ? "HIDDEN" : "PUBLISHED";
        jdbc.sql("update review set status = :s, updated_at = now(), version = version + 1 where id = :id")
                .param("s", reviewStatus).param("id", reviewId).update();
        jdbc.sql("""
                update review_report set status = :st, resolution_note = :note, resolved_by = :u, resolved_at = now()
                where review_id = :id and status = 'OPEN'
                """).param("st", reportStatus).param("note", note).param("u", actor).param("id", reviewId).update();
        audit.record(new Entry(actor, "REVIEW_MODERATED", "review", reviewId, (UUID) r.get("tenant_id"),
                (UUID) r.get("operating_context_id"), Outcome.SUCCESS, note, Map.of("decision", decision,
                "previousStatus", r.get("status"))));
        return view(reviewId, true);
    }

    // ---------------- Internos ----------------

    private void requirePlatform(UUID actor) {
        access.require(actor, Permission.PLATFORM_ADMIN, new ResourceScope(null, null, null, null), "platform", "reviews");
    }

    private Summary summary(String where, UUID x) {
        return summary2(where, x, null);
    }

    private Summary summary2(String where, UUID x, UUID y) {
        return jdbc.sql("""
                select count(*) as n, avg(r.rating) as avg,
                       count(*) filter (where r.rating = 1) as s1, count(*) filter (where r.rating = 2) as s2,
                       count(*) filter (where r.rating = 3) as s3, count(*) filter (where r.rating = 4) as s4,
                       count(*) filter (where r.rating = 5) as s5
                from review r where r.status = 'PUBLISHED' and\s""" + where)
                .param("x", x).params(y == null ? Map.of() : Map.of("y", y))
                .query((rs, i) -> rs.getLong("n") == 0 ? Summary.EMPTY
                        : new Summary(rs.getBigDecimal("avg").setScale(1, RoundingMode.HALF_UP), rs.getLong("n"),
                        List.of(rs.getLong("s1"), rs.getLong("s2"), rs.getLong("s3"), rs.getLong("s4"), rs.getLong("s5"))))
                .single();
    }

    private Page<ReviewView> page(String where, UUID x, UUID y, int page, int size, boolean staff) {
        int p = Math.max(0, page);
        int s = Math.max(1, Math.min(size <= 0 ? 10 : size, MAX_PAGE));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("x", x);
        if (y != null) {
            params.put("y", y);
        }
        Long total = jdbc.sql("select count(*) from review r where " + where).params(params).query(Long.class).single();
        params.put("limit", s);
        params.put("offset", p * s);
        List<ReviewView> items = jdbc.sql(VIEW_SELECT + " where " + where + " order by r.created_at desc limit :limit offset :offset")
                .params(params).query((rs, i) -> view(rs, staff)).list();
        return new Page<>(items, p, s, total);
    }

    private ReviewView view(UUID id, boolean staff) {
        return jdbc.sql(VIEW_SELECT + " where r.id = :id").param("id", id).query((rs, i) -> view(rs, staff)).single();
    }

    private static ReviewView view(ResultSet rs, boolean staff) throws SQLException {
        ZoneId zone = ZoneId.of(rs.getString("timezone"));
        String body = rs.getString("response_body");
        return new ReviewView(rs.getObject("id", UUID.class), Target.valueOf(rs.getString("target_type")), rs.getInt("rating"),
                rs.getString("comment"), shortName(rs.getString("author")),
                rs.getObject("attended_at", OffsetDateTime.class).atZoneSameInstant(zone).toLocalDate(),
                rs.getString("context_name"), rs.getObject("branch_id", UUID.class),
                rs.getObject("professional_user_id", UUID.class), rs.getString("professional_name"),
                staff ? rs.getString("status") : null,
                body == null ? null : new Response(body, rs.getString("responder_role"),
                        rs.getObject("response_at", OffsetDateTime.class).atZoneSameInstant(zone).toOffsetDateTime()),
                rs.getObject("created_at", OffsetDateTime.class).atZoneSameInstant(zone).toOffsetDateTime());
    }

    /** "Camila Rojas Perez" -> "Camila R." : nunca el nombre completo ni el correo en lo publico. */
    static String shortName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return "Cliente";
        }
        String[] parts = fullName.strip().split("\\s+");
        return parts.length == 1 ? parts[0] : parts[0] + " " + parts[1].charAt(0) + ".";
    }

    private Map<String, Object> row(UUID reviewId) {
        return jdbc.sql("select * from review where id = :id").param("id", reviewId).query().listOfRows().stream()
                .findFirst().orElseThrow(NotFound::resource);
    }

    private Object[] branchScope(UUID branchId) {
        return jdbc.sql("select tenant_id, business_id from branch where id = :b").param("b", branchId)
                .query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .optional().orElseThrow(NotFound::resource);
    }

    private void requireActiveBranch(UUID branchId) {
        Boolean ok = jdbc.sql("select exists(select 1 from branch where id = :b and status = 'ACTIVE')").param("b", branchId)
                .query(Boolean.class).single();
        if (!Boolean.TRUE.equals(ok)) {
            throw NotFound.resource();
        }
    }

    private List<Attendance> attendancesOf(UUID customer, Instant since) {
        List<UUID> appts = jdbc.sql("""
                select id from appointment where customer_user_id = :c and status = 'COMPLETED' and starts_at >= :since
                order by starts_at desc limit 50
                """).param("c", customer).param("since", java.sql.Timestamp.from(since)).query(UUID.class).list();
        List<UUID> tickets = jdbc.sql("""
                select id from queue_ticket where customer_user_id = :c and status = 'COMPLETED' and finished_at >= :since
                order by finished_at desc limit 50
                """).param("c", customer).param("since", java.sql.Timestamp.from(since)).query(UUID.class).list();
        List<Attendance> out = new ArrayList<>();
        appts.forEach(id -> out.add(attendance(Source.APPOINTMENT, id)));
        tickets.forEach(id -> out.add(attendance(Source.QUEUE_TICKET, id)));
        out.sort((a, b) -> b.attendedAt().compareTo(a.attendedAt()));
        return out;
    }

    private Attendance attendance(Source type, UUID id) {
        if (type == null || id == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SOURCE", "Indica la atencion a calificar.");
        }
        if (type == Source.APPOINTMENT) {
            return jdbc.sql("""
                    select a.customer_user_id, a.status, a.operating_context_id, a.tenant_id, b.business_id, a.branch_id,
                           a.starts_at,
                           array(select distinct i.professional_user_id from appointment_item i where i.appointment_id = a.id) as pros
                    from appointment a left join branch b on b.id = a.branch_id where a.id = :id
                    """).param("id", id).query((rs, i) -> new Attendance(type, id, rs.getObject(1, UUID.class), rs.getString(2),
                    rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                    rs.getObject(6, UUID.class), rs.getObject(7, OffsetDateTime.class).toInstant(), uuids(rs))).optional()
                    .orElse(null);
        }
        return jdbc.sql("""
                select t.customer_user_id, t.status, t.operating_context_id, t.tenant_id, b.business_id, t.branch_id,
                       coalesce(t.finished_at, t.joined_at),
                       case when t.assigned_professional_user_id is null then array[]::uuid[]
                            else array[t.assigned_professional_user_id] end as pros
                from queue_ticket t left join branch b on b.id = t.branch_id where t.id = :id
                """).param("id", id).query((rs, i) -> new Attendance(type, id, rs.getObject(1, UUID.class), rs.getString(2),
                rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                rs.getObject(6, UUID.class), rs.getObject(7, OffsetDateTime.class).toInstant(), uuids(rs))).optional()
                .orElse(null);
    }

    private static List<UUID> uuids(ResultSet rs) throws SQLException {
        Object[] arr = (Object[]) rs.getArray("pros").getArray();
        List<UUID> out = new ArrayList<>();
        for (Object o : arr) {
            out.add((UUID) o);
        }
        return out;
    }

    private String servicesOf(Attendance a) {
        String sql = a.type() == Source.APPOINTMENT
                ? "select string_agg(service_name, ', ' order by sequence) from appointment_item where appointment_id = :id"
                : "select string_agg(service_name, ', ' order by sequence) from queue_ticket_service where ticket_id = :id";
        return jdbc.sql(sql).param("id", a.id()).query(String.class).optional().orElse("");
    }

    private String contextName(UUID ctx) {
        return jdbc.sql("select display_name from operating_context where id = :c").param("c", ctx).query(String.class).single();
    }

    private ZoneId zoneOf(UUID ctx) {
        return ZoneId.of(jdbc.sql("select timezone from operating_context where id = :c").param("c", ctx).query(String.class).single());
    }

    private String professionalName(UUID pro) {
        return jdbc.sql("""
                select coalesce(pp.display_name, u.full_name) from user_profile u
                left join professional_profile pp on pp.user_id = u.user_id where u.user_id = :p
                """).param("p", pro).query(String.class).optional().orElse("Profesional");
    }

    private void outbox(UUID id, String type, String dedup, UUID tenant, Map<String, String> payload) {
        jdbc.sql("""
                insert into outbox_event (aggregate_type, aggregate_id, event_type, payload, dedup_key, tenant_id)
                values ('review', :id, :type, cast(:payload as jsonb), :dedup, :tenant)
                on conflict (dedup_key) do nothing
                """).param("id", id.toString()).param("type", type).param("payload", json.writeValueAsString(payload))
                .param("dedup", dedup).param("tenant", tenant).update();
    }
}
