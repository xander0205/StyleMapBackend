package co.stylemap.feedback.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Comentarios y reportes de fallas (prueba piloto). Cualquier cuenta envia (maximo 20 por dia) y ve los suyos con su
 * estado; la plataforma (PLATFORM_ADMIN) los lista, los marca y les deja una nota que la persona ve.
 */
@Service
public class FeedbackService {

    public static final Set<String> KINDS = Set.of("BUG", "SUGGESTION", "EXPERIENCE", "OTHER");
    public static final Set<String> STATUSES = Set.of("OPEN", "IN_REVIEW", "FIXED", "DISMISSED");
    static final int DAILY_LIMIT = 20;

    public record CreateCommand(String kind, String message, String page, String appVersion) {
    }

    public record FeedbackView(UUID id, String kind, String message, String page, String channel, String appVersion,
            String status, String platformNote, OffsetDateTime createdAt, OffsetDateTime resolvedAt,
            String authorName, String authorEmail) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccessPolicy access;
    private final AuditService audit;

    public FeedbackService(JdbcClient jdbc, Clock clock, AccessPolicy access, AuditService audit) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.access = access;
        this.audit = audit;
    }

    @Transactional
    public FeedbackView create(UUID actor, CreateCommand cmd, String channel) {
        String kind = cmd.kind() == null ? "" : cmd.kind().trim().toUpperCase();
        if (!KINDS.contains(kind)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_FEEDBACK_KIND",
                    "Tipo: BUG, SUGGESTION, EXPERIENCE u OTHER.");
        }
        String message = cmd.message() == null ? "" : cmd.message().trim();
        if (message.length() < 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "FEEDBACK_MESSAGE_REQUIRED",
                    "Cuéntanos con al menos unas palabras qué pasó o qué opinas.");
        }
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int today = jdbc.sql("select count(*) from feedback_report where user_id = :u and created_at > :since")
                .param("u", actor).param("since", now.minus(Duration.ofDays(1))).query(Integer.class).single();
        if (today >= DAILY_LIMIT) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_FEEDBACK",
                    "Ya enviaste muchos reportes hoy. Escríbenos por los canales de ayuda si es urgente.");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into feedback_report (id, user_id, kind, message, page, channel, app_version, status, created_at, updated_at)
                values (:id, :u, :k, :m, :p, :ch, :v, 'OPEN', :now, :now)
                """).param("id", id).param("u", actor).param("k", kind).param("m", cut(message, 2000))
                .param("p", cut(blankToNull(cmd.page()), 300)).param("ch", "mobile".equalsIgnoreCase(channel) ? "MOBILE" : "WEB")
                .param("v", cut(blankToNull(cmd.appVersion()), 40)).param("now", now).update();
        audit.record(new Entry(actor, "FEEDBACK_SENT", "feedback_report", id, null, null, Outcome.SUCCESS, null,
                Map.of("kind", kind)));
        return find(id);
    }

    @Transactional(readOnly = true)
    public List<FeedbackView> mine(UUID actor) {
        return jdbc.sql(SELECT + " where f.user_id = :u order by f.created_at desc limit 100").param("u", actor)
                .query(FeedbackService::map).list();
    }

    @Transactional(readOnly = true)
    public List<FeedbackView> platformList(UUID actor, String status) {
        requirePlatform(actor);
        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)) {
            return jdbc.sql(SELECT + " order by f.created_at desc limit 300").query(FeedbackService::map).list();
        }
        return jdbc.sql(SELECT + " where f.status = :st order by f.created_at limit 300").param("st", status.toUpperCase())
                .query(FeedbackService::map).list();
    }

    @Transactional
    public FeedbackView review(UUID actor, UUID id, String status, String note) {
        requirePlatform(actor);
        String st = status == null ? "" : status.trim().toUpperCase();
        if (!STATUSES.contains(st)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_FEEDBACK_STATUS",
                    "Estado: OPEN, IN_REVIEW, FIXED o DISMISSED.");
        }
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        boolean closed = st.equals("FIXED") || st.equals("DISMISSED");
        int n = jdbc.sql("""
                update feedback_report set status = :st, platform_note = coalesce(:note, platform_note), updated_at = :now,
                       resolved_at = case when :closed then :now else null end,
                       resolved_by = case when :closed then :by else null end
                where id = :id
                """).param("st", st).param("note", cut(blankToNull(note), 1000)).param("now", now)
                .param("closed", closed)
                .param("by", actor).param("id", id).update();
        if (n == 0) {
            throw NotFound.resource();
        }
        audit.record(new Entry(actor, "FEEDBACK_REVIEWED", "feedback_report", id, null, null, Outcome.SUCCESS, null,
                Map.of("status", st)));
        return find(id);
    }

    private FeedbackView find(UUID id) {
        return jdbc.sql(SELECT + " where f.id = :id").param("id", id).query(FeedbackService::map).optional()
                .orElseThrow(NotFound::resource);
    }

    private void requirePlatform(UUID actor) {
        access.require(actor, Permission.PLATFORM_ADMIN, new ResourceScope(null, null, null, null), "platform", "feedback");
    }

    private static final String SELECT = """
            select f.id, f.kind, f.message, f.page, f.channel, f.app_version, f.status, f.platform_note, f.created_at,
                   f.resolved_at, p.full_name, a.email
            from feedback_report f join user_account a on a.id = f.user_id left join user_profile p on p.user_id = f.user_id
            """;

    private static FeedbackView map(ResultSet rs, int i) throws SQLException {
        return new FeedbackView(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("message"),
                rs.getString("page"), rs.getString("channel"), rs.getString("app_version"), rs.getString("status"),
                rs.getString("platform_note"), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("resolved_at", OffsetDateTime.class), rs.getString("full_name"), rs.getString("email"));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.substring(0, Math.min(s.length(), max));
    }
}
