package co.stylemap.professionals.application;

import co.stylemap.shared.web.NotFound;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Vista privada del profesional sobre su trabajo: la relacion con cada negocio con el que tiene vinculo y su
 * historial de atenciones. Solo la consulta el propio profesional; un negocio nunca ve vinculos ni citas de otros.
 */
@Service
public class ProfessionalWorkService {

    public record Flags(boolean professional, boolean independent) {
    }

    public record ServiceTerm(String name, int durationMinutes, BigDecimal price, String currency, boolean ownPrice) {
    }

    public record ShiftView(String branchName, int weekday, String from, String to) {
    }

    public record Stats(long completed, long upcoming, long noShows, long cancelled, BigDecimal completedValue,
            String currency) {
    }

    public record HistoryItem(UUID appointmentId, String contextType, String contextName, OffsetDateTime startsAt,
            OffsetDateTime endsAt, String services, String customerFirstName, String status, BigDecimal value,
            String currency) {
    }

    public record Relationship(UUID engagementId, UUID businessId, String businessName, String status,
            OffsetDateTime invitedAt, OffsetDateTime respondedAt, OffsetDateTime endedAt, List<String> branches,
            List<ServiceTerm> services, List<ShiftView> shifts, Stats stats, List<HistoryItem> recent, String notice) {
    }

    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    private static final String HISTORY_SELECT = """
            select a.id, c.type, c.display_name, c.timezone, a.starts_at, a.ends_at, a.status, a.currency,
                   split_part(coalesce(up.full_name, ''), ' ', 1) as first_name,
                   string_agg(i.service_name, ', ' order by i.sequence) as services,
                   sum(i.price) as value
            from appointment a
            join appointment_item i on i.appointment_id = a.id and i.professional_user_id = :me
            join operating_context c on c.id = a.operating_context_id
            left join user_profile up on up.user_id = a.customer_user_id
            """;
    private static final String HISTORY_GROUP =
            " group by a.id, c.type, c.display_name, c.timezone, a.starts_at, a.ends_at, a.status, a.currency, first_name ";

    private final JdbcClient jdbc;

    public ProfessionalWorkService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Flags flags(UUID me) {
        return jdbc.sql("""
                select exists(select 1 from professional_profile where user_id = :u) as pro,
                       exists(select 1 from operating_context where type = 'INDEPENDENT' and owner_user_id = :u
                              and status = 'ACTIVE') as ind
                """).param("u", me).query((rs, i) -> new Flags(rs.getBoolean("pro"), rs.getBoolean("ind"))).single();
    }

    /** Relacion comercial/laboral con UN negocio. 404 si el vinculo no es del profesional. */
    @Transactional(readOnly = true)
    public Relationship relationship(UUID me, UUID engagementId) {
        Map<String, Object> e = jdbc.sql("""
                select bp.id, bp.business_id, b.name, bp.status, bp.invited_at, bp.responded_at, bp.ended_at
                from business_professional bp join business b on b.id = bp.business_id
                where bp.id = :id and bp.professional_user_id = :me
                """).param("id", engagementId).param("me", me).query().listOfRows().stream().findFirst()
                .orElseThrow(NotFound::resource);
        UUID businessId = (UUID) e.get("business_id");

        List<String> branches = jdbc.sql("""
                select br.name from branch_assignment ba join branch br on br.id = ba.branch_id
                where ba.business_professional_id = :bp and ba.active order by br.name
                """).param("bp", engagementId).query(String.class).list();

        List<ServiceTerm> services = jdbc.sql("""
                select s.name, coalesce(ps.duration_override, s.duration_minutes) as minutes,
                       coalesce(ps.price_override, s.base_price) as price, s.currency, ps.price_override is not null as own
                from professional_service ps join service s on s.id = ps.service_id
                where ps.business_professional_id = :bp and ps.active and s.active order by s.name
                """).param("bp", engagementId).query((rs, i) -> new ServiceTerm(rs.getString("name"), rs.getInt("minutes"),
                rs.getBigDecimal("price"), rs.getString("currency"), rs.getBoolean("own"))).list();

        List<ShiftView> shifts = jdbc.sql("""
                select br.name, w.weekday, w.start_min, w.end_min
                from work_shift w join branch br on br.id = w.branch_id
                where w.professional_user_id = :me and br.business_id = :biz
                  and (w.valid_to is null or w.valid_to >= current_date)
                order by w.weekday, w.start_min, br.name
                """).param("me", me).param("biz", businessId).query((rs, i) -> new ShiftView(rs.getString("name"),
                rs.getInt("weekday"), hm(rs.getInt("start_min")), hm(rs.getInt("end_min")))).list();

        String scope = " where c.type = 'BUSINESS_BRANCH' and c.branch_id in (select id from branch where business_id = :biz) ";
        Stats stats = jdbc.sql("""
                select count(*) filter (where a.status = 'COMPLETED') as completed,
                       count(*) filter (where a.status in ('CONFIRMED', 'CHECKED_IN', 'IN_PROGRESS') and a.ends_at > now()) as upcoming,
                       count(*) filter (where a.status = 'NO_SHOW') as no_shows,
                       count(*) filter (where a.status like 'CANCELLED%') as cancelled,
                       coalesce(sum(i.price) filter (where a.status = 'COMPLETED'), 0) as value,
                       max(a.currency) as currency
                from appointment a
                join appointment_item i on i.appointment_id = a.id and i.professional_user_id = :me
                join operating_context c on c.id = a.operating_context_id
                """ + scope).param("me", me).param("biz", businessId).query((rs, i) -> new Stats(rs.getLong("completed"),
                rs.getLong("upcoming"), rs.getLong("no_shows"), rs.getLong("cancelled"), rs.getBigDecimal("value"),
                rs.getString("currency") == null ? "COP" : rs.getString("currency"))).single();

        List<HistoryItem> recent = jdbc.sql(HISTORY_SELECT + scope + HISTORY_GROUP + " order by a.starts_at desc limit 10")
                .param("me", me).param("biz", businessId).query(ProfessionalWorkService::history).list();

        return new Relationship(engagementId, businessId, (String) e.get("name"), (String) e.get("status"),
                odt(e.get("invited_at")), odt(e.get("responded_at")), odt(e.get("ended_at")), branches, services, shifts,
                stats, recent, "Vista privada: el negocio solo ve su propio vinculo contigo.");
    }

    /** Historial de atenciones del profesional; "independent" limita a su espacio independiente. */
    @Transactional(readOnly = true)
    public List<HistoryItem> history(UUID me, boolean onlyIndependent, int limit) {
        String scope = onlyIndependent ? " where c.type = 'INDEPENDENT' and c.owner_user_id = :me " : " where true ";
        return jdbc.sql(HISTORY_SELECT + scope + " and a.starts_at < now() " + HISTORY_GROUP
                        + " order by a.starts_at desc limit :limit")
                .param("me", me).param("limit", Math.max(1, Math.min(limit, 200)))
                .query(ProfessionalWorkService::history).list();
    }

    private static HistoryItem history(ResultSet rs, int i) throws SQLException {
        ZoneId zone = ZoneId.of(rs.getString("timezone"));
        return new HistoryItem(rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("display_name"),
                rs.getObject("starts_at", OffsetDateTime.class).atZoneSameInstant(zone).toOffsetDateTime(),
                rs.getObject("ends_at", OffsetDateTime.class).atZoneSameInstant(zone).toOffsetDateTime(),
                rs.getString("services"), rs.getString("first_name"), rs.getString("status"), rs.getBigDecimal("value"),
                rs.getString("currency"));
    }

    private static String hm(int minutes) {
        return "%02d:%02d".formatted(minutes / 60, minutes % 60);
    }

    private static OffsetDateTime odt(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof OffsetDateTime o) {
            return o.atZoneSameInstant(BOGOTA).toOffsetDateTime();
        }
        if (v instanceof java.sql.Timestamp t) {
            return t.toInstant().atZone(BOGOTA).toOffsetDateTime();
        }
        if (v instanceof java.time.Instant ins) {
            return ins.atZone(BOGOTA).toOffsetDateTime();
        }
        throw new IllegalStateException("Tipo de fecha no soportado: " + v.getClass());
    }
}
