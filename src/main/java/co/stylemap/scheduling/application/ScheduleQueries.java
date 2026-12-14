package co.stylemap.scheduling.application;

import co.stylemap.scheduling.domain.ScheduleKind;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * Lecturas de agenda. TODA consulta filtra por operating_context_id: no existe ninguna lectura de agenda
 * "por profesional en todos los contextos" salvo la vista consolidada del propio profesional, que recorre
 * explicitamente sus contextos uno a uno.
 */
@Component
class ScheduleQueries {

    /** Contexto operativo resuelto desde la BD (nunca desde datos del cliente). */
    record Ctx(UUID id, String type, String name, ZoneId zone, UUID tenantId, UUID businessId, UUID branchId,
            UUID ownerUserId) {
        boolean independent() {
            return "INDEPENDENT".equals(type);
        }
    }

    record RecurringRow(ScheduleKind kind, UUID id, UUID professionalUserId, String professionalName, int weekday,
            int startMin, int endMin, LocalDate validFrom, LocalDate validTo, String serviceMode) {
    }

    record IntervalRow(ScheduleKind kind, UUID id, UUID professionalUserId, String professionalName, Instant start,
            Instant end, String reason) {
    }

    private static final String CTX_SELECT = """
            select c.id, c.type, c.display_name, c.timezone, c.tenant_id, b.business_id, c.branch_id, c.owner_user_id
            from operating_context c left join branch b on b.id = c.branch_id
            """;

    private final JdbcClient jdbc;

    ScheduleQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Ctx contextById(UUID contextId) {
        return jdbc.sql(CTX_SELECT + " where c.id = :id").param("id", contextId)
                .query((rs, i) -> ctx(rs)).optional().orElseThrow(NotFound::resource);
    }

    Ctx branchContext(UUID branchId) {
        return jdbc.sql(CTX_SELECT + " where c.type = 'BUSINESS_BRANCH' and c.branch_id = :b").param("b", branchId)
                .query((rs, i) -> ctx(rs)).optional().orElseThrow(NotFound::resource);
    }

    java.util.Optional<Ctx> findIndependentContextOf(UUID userId) {
        return jdbc.sql(CTX_SELECT + " where c.type = 'INDEPENDENT' and c.owner_user_id = :u").param("u", userId)
                .query((rs, i) -> ctx(rs)).optional();
    }

    Ctx independentContextOf(UUID userId) {
        return findIndependentContextOf(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "INDEPENDENT_WORKSPACE_REQUIRED",
                        "Primero crea tu espacio independiente."));
    }

    /** Sedes donde el profesional tiene vinculo ACTIVO y asignacion activa: las unicas que entran en su vista privada. */
    List<Ctx> activeBusinessContextsOf(UUID professionalUserId) {
        return jdbc.sql(CTX_SELECT + """
                 where c.type = 'BUSINESS_BRANCH' and exists (
                   select 1 from branch_assignment ba
                   join business_professional bp on bp.id = ba.business_professional_id
                   where ba.branch_id = c.branch_id and ba.active and bp.status = 'ACTIVE'
                     and bp.professional_user_id = :u)
                 order by c.display_name
                """).param("u", professionalUserId).query((rs, i) -> ctx(rs)).list();
    }

    boolean isActiveInBranch(UUID professionalUserId, UUID branchId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists (select 1 from branch_assignment ba
                  join business_professional bp on bp.id = ba.business_professional_id
                  where ba.branch_id = :b and ba.active and bp.status = 'ACTIVE' and bp.professional_user_id = :u)
                """).param("b", branchId).param("u", professionalUserId).query(Boolean.class).single());
    }

    /** Reglas recurrentes vigentes en [from, to]. professional = null trae todas las del contexto. */
    List<RecurringRow> recurring(ScheduleKind kind, UUID contextId, UUID professional, LocalDate from, LocalDate to) {
        String mode = kind == ScheduleKind.AVAILABILITY_RULE ? "r.service_mode" : "cast(null as varchar)";
        return jdbc.sql("select r.id, r.professional_user_id, " + NAME + ", r.weekday, r.start_min, r.end_min,"
                        + " r.valid_from, r.valid_to, " + mode + " from " + kind.table() + " r " + NAME_JOIN + """
                         where r.operating_context_id = :ctx and r.valid_from <= :to
                           and (r.valid_to is null or r.valid_to >= :from)
                           and (cast(:p as uuid) is null or r.professional_user_id = :p)
                         order by r.weekday, r.start_min
                        """)
                .param("ctx", contextId).param("from", from).param("to", to).param("p", professional)
                .query((rs, i) -> new RecurringRow(kind, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getObject(7, LocalDate.class),
                        rs.getObject(8, LocalDate.class), rs.getString(9)))
                .list();
    }

    /**
     * Intervalos del contexto que se cruzan con [from, to). Para tipos por profesional, professional = null trae
     * todos; los cierres aplican a todo el contexto y siempre se incluyen.
     */
    List<IntervalRow> intervals(ScheduleKind kind, UUID contextId, UUID professional, Instant from, Instant to) {
        String prof = kind.perProfessional() ? "r.professional_user_id" : "cast(null as uuid)";
        String name = kind.perProfessional() ? NAME : "cast(null as varchar)";
        String join = kind.perProfessional() ? NAME_JOIN : "";
        String reason = kind.hasReason() ? "r.reason" : "cast(null as varchar)";
        String filter = kind.perProfessional() ? " and (cast(:p as uuid) is null or r.professional_user_id = :p)" : "";
        var spec = jdbc.sql("select r.id, " + prof + ", " + name + ", lower(r.period), upper(r.period), " + reason
                        + " from " + kind.table() + " r " + join
                        + " where r.operating_context_id = :ctx and r.period && tstzrange(:from, :to, '[)')" + filter
                        + " order by lower(r.period)")
                .param("ctx", contextId)
                .param("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC))
                .param("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
        if (kind.perProfessional()) {
            spec = spec.param("p", professional);
        }
        return spec.query((rs, i) -> new IntervalRow(kind, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, OffsetDateTime.class).toInstant(),
                        rs.getObject(5, OffsetDateTime.class).toInstant(), rs.getString(6)))
                .list();
    }

    private static final String NAME = "coalesce(pp.display_name, up.full_name)";
    private static final String NAME_JOIN = """
             join user_profile up on up.user_id = r.professional_user_id
             left join professional_profile pp on pp.user_id = r.professional_user_id
            """;

    private static Ctx ctx(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Ctx(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), ZoneId.of(rs.getString(4)),
                rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getObject(8, UUID.class));
    }
}
