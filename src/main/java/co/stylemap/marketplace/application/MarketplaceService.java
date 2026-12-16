package co.stylemap.marketplace.application;

import co.stylemap.media.application.ImageStore;
import co.stylemap.reviews.application.ReviewService;
import co.stylemap.reviews.application.ReviewService.ProfessionalReputation;
import co.stylemap.reviews.application.ReviewService.Summary;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Marketplace publico (Fase 7): busqueda de sedes y de profesionales con perfil publico, fichas publicas,
 * favoritos y profesionales seguidos. Solo datos publicables: nada de agendas, clientes ni vinculos privados.
 */
@Service
public class MarketplaceService {

    public static final int MAX_PAGE = 50;
    private static final Set<String> BRANCH_SORTS = Set.of("relevance", "rating", "distance", "price", "name");
    private static final Set<String> PRO_SORTS = Set.of("relevance", "rating", "name");

    /** cityId (catalogo de ciudades) es la forma preferida; city (texto) se conserva por compatibilidad. */
    public record BranchQuery(String q, String city, String cityId, Double lat, Double lng, Double radiusKm, Double minRating, String sort,
            int page, int size) {
    }

    public record ProfessionalQuery(String q, String specialty, String city, String cityId, Double minRating, String sort, int page, int size) {
    }

    public record BranchCard(UUID id, String businessName, String name, String addressLine, String city, BigDecimal latitude,
            BigDecimal longitude, BigDecimal distanceKm, BigDecimal rating, long reviewCount, BigDecimal priceFrom,
            String currency, List<String> matchedServices, boolean appointmentsEnabled, boolean queueEnabled, String cityId,
            String department, String logoUrl) {
    }

    public record Place(UUID branchId, String businessName, String branchName, String city, String logoUrl) {
    }

    public record ProfessionalCard(UUID userId, String displayName, String headline, List<String> specialties,
            BigDecimal rating, long reviewCount, List<Place> places, boolean independent, boolean featured, String photoUrl) {
    }

    public record Page<T>(List<T> items, int page, int size, long total) {
    }

    public record TeamMember(UUID professionalUserId, String displayName, boolean publicProfile, Summary contextRating,
            String photoUrl) {
    }

    public record BranchDetail(UUID id, UUID businessId, String businessName, String name, String addressLine, String city,
            BigDecimal latitude, BigDecimal longitude, String timezone, boolean appointmentsEnabled, boolean queueEnabled,
            Summary rating, List<TeamMember> team, String cityId, String department, String logoUrl,
            /** ACTIVE, TEMPORARILY_CLOSED o CLOSED: cerrada no recibe reservas ni turnos (la ficha muestra el aviso). */
            String status, java.time.LocalDate reopensOn, String closureReason, String phone) {
    }

    public record ProfessionalOverview(UUID userId, ProfessionalReputation reputation, List<Place> places,
            boolean independent, String photoUrl) {
    }

    public record Favorites(List<BranchCard> branches, List<ProfessionalCard> professionals) {
    }

    private static final String DISTANCE = """
            (6371 * acos(least(1, greatest(-1, cos(radians(:lat)) * cos(radians(br.latitude))
              * cos(radians(br.longitude) - radians(:lng)) + sin(radians(:lat)) * sin(radians(br.latitude))))))""";

    private final JdbcClient jdbc;
    private final ReviewService reviews;

    public MarketplaceService(JdbcClient jdbc, ReviewService reviews) {
        this.jdbc = jdbc;
        this.reviews = reviews;
    }

    // ---------------- Busqueda ----------------

    @Transactional(readOnly = true)
    public Page<BranchCard> searchBranches(BranchQuery query) {
        String sort = allow(query.sort(), BRANCH_SORTS, "branch");
        boolean geo = query.lat() != null && query.lng() != null;
        if (geo && (Math.abs(query.lat()) > 90 || Math.abs(query.lng()) > 180)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_LOCATION", "Ubicacion no valida.");
        }
        if ("distance".equals(sort) && !geo) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "LOCATION_REQUIRED",
                    "Para ordenar por distancia comparte tu ubicacion.");
        }
        Map<String, Object> p = new LinkedHashMap<>();
        String pat = pattern(query.q());
        p.put("pat", pat == null ? "%" : pat);
        List<String> where = new ArrayList<>(List.of("br.status = 'ACTIVE'", "b.status = 'ACTIVE'"));
        if (pat != null) {
            where.add("(sm_search_key(b.name) like :pat or sm_search_key(br.name) like :pat or sm_search_key(br.city) like :pat"
                    + " or sm_search_key(coalesce(ci.department, '')) like :pat or exists("
                    + "select 1 from branch_service bs join service s on s.id = bs.service_id where bs.branch_id = br.id "
                    + "and bs.active and s.active and sm_search_key(s.name) like :pat))");
        }
        if (query.cityId() != null && !query.cityId().isBlank()) {
            where.add("br.city_id = :cityId");
            p.put("cityId", query.cityId().strip());
        } else if (query.city() != null && !query.city().isBlank()) {
            where.add("sm_search_key(br.city) = sm_search_key(:city)");
            p.put("city", query.city().strip());
        }
        String distance = geo ? DISTANCE : "cast(null as numeric)";
        if (geo) {
            p.put("lat", query.lat());
            p.put("lng", query.lng());
            if (query.radiusKm() != null) {
                where.add("br.latitude is not null and " + DISTANCE + " <= :radius");
                p.put("radius", Math.max(0.5, Math.min(query.radiusKm(), 200)));
            }
        }
        String sql = """
                select br.id, b.name as biz, br.name, br.address_line, br.city, br.latitude, br.longitude,
                       br.appointments_enabled, br.queue_enabled, %s as distance,
                       rv.avg, coalesce(rv.n, 0) as n, px.price_from, px.currency, px.matched,
                       br.city_id, ci.department, b.logo_image_id,
                       (case when sm_search_key(b.name) like :pat or sm_search_key(br.name) like :pat then 2 else 0 end
                        + case when px.matched is not null and cardinality(px.matched) > 0 then 1 else 0 end) as score,
                       count(*) over () as total
                from branch br
                join business b on b.id = br.business_id
                left join city ci on ci.id = br.city_id
                left join lateral (select round(avg(r.rating), 1) as avg, count(*) as n from review r
                                   where r.target_type = 'BRANCH' and r.branch_id = br.id and r.status = 'PUBLISHED') rv on true
                left join lateral (select min(coalesce(bs.price_override, s.base_price)) filter (where sm_search_key(s.name) like :pat) as price_from,
                                          max(s.currency) as currency,
                                          (array_agg(s.name order by s.name) filter (where sm_search_key(s.name) like :pat and :pat <> '%%'))[1 : 3] as matched
                                   from branch_service bs join service s on s.id = bs.service_id
                                   where bs.branch_id = br.id and bs.active and s.active) px on true
                where %s
                """.formatted(distance, String.join(" and ", where));
        sql = "select x.*, count(*) over () as total_f from (" + sql + ") x";
        if (query.minRating() != null) {
            sql += " where x.avg >= :minRating";
            p.put("minRating", query.minRating());
        }
        sql += " order by " + switch (sort) {
            case "rating" -> "x.avg desc nulls last, x.n desc, x.biz, x.name";
            case "distance" -> "x.distance asc nulls last, x.biz, x.name";
            case "price" -> "x.price_from asc nulls last, x.biz, x.name";
            case "name" -> "x.biz, x.name";
            default -> "x.score desc, x.avg desc nulls last, x.biz, x.name";
        };
        int size = size(query.size());
        int page = Math.max(0, query.page());
        p.put("limit", size);
        p.put("offset", page * size);
        long[] total = {0};
        List<BranchCard> items = jdbc.sql(sql + " limit :limit offset :offset").params(p).query((rs, i) -> {
            total[0] = rs.getLong("total_f");
            return branchCard(rs);
        }).list();
        if (items.isEmpty() && page > 0) {
            total[0] = countOnly(sql, p);
        }
        return new Page<>(items, page, size, total[0]);
    }

    @Transactional(readOnly = true)
    public Page<ProfessionalCard> searchProfessionals(ProfessionalQuery query) {
        String sort = allow(query.sort(), PRO_SORTS, "professional");
        Map<String, Object> p = new LinkedHashMap<>();
        String pat = pattern(query.q());
        List<String> where = new ArrayList<>(List.of("pp.public_profile_enabled"));
        if (pat != null) {
            p.put("pat", pat);
            where.add("""
                    (sm_search_key(pp.display_name) like :pat or sm_search_key(coalesce(pp.headline, '')) like :pat
                     or exists(select 1 from professional_specialty ps join specialty sp on sp.code = ps.specialty_code
                               where ps.user_id = pp.user_id and sm_search_key(sp.name) like :pat))""");
        }
        if (query.specialty() != null && !query.specialty().isBlank()) {
            where.add("exists(select 1 from professional_specialty ps where ps.user_id = pp.user_id and ps.specialty_code = :sp)");
            p.put("sp", query.specialty().strip().toUpperCase(Locale.ROOT));
        }
        boolean byCityId = query.cityId() != null && !query.cityId().isBlank();
        if (byCityId || (query.city() != null && !query.city().isBlank())) {
            where.add("""
                    exists(select 1 from business_professional bp join branch_assignment ba on ba.business_professional_id = bp.id
                           and ba.active join branch br on br.id = ba.branch_id
                           where bp.professional_user_id = pp.user_id and bp.status = 'ACTIVE' and br.status = 'ACTIVE'
                             and %s)""".formatted(byCityId ? "br.city_id = :city" : "sm_search_key(br.city) = sm_search_key(:city)"));
            p.put("city", byCityId ? query.cityId().strip() : query.city().strip());
        }
        String sql = """
                select x.*, count(*) over () as total_f from (
                  select pp.user_id, pp.display_name, pp.headline, rv.avg, coalesce(rv.n, 0) as n, pp.photo_image_id,
                         exists(select 1 from subscription su join plan_feature pf on pf.plan_code = su.plan_code
                                and pf.feature = 'FEATURED_PROFILE' and pf.enabled
                                where su.professional_user_id = pp.user_id and su.status in ('ACTIVE', 'GRACE')) as featured,
                         count(*) over () as total
                  from professional_profile pp
                  left join lateral (select round(avg(r.rating), 1) as avg, count(*) as n from review r
                                     where r.target_type = 'PROFESSIONAL' and r.professional_user_id = pp.user_id
                                       and r.status = 'PUBLISHED') rv on true
                  where %s) x
                """.formatted(String.join(" and ", where));
        if (query.minRating() != null) {
            sql += " where x.avg >= :minRating";
            p.put("minRating", query.minRating());
        }
        sql += " order by " + ("name".equals(sort) ? "x.display_name" : "x.featured desc, x.avg desc nulls last, x.n desc, x.display_name");
        int size = size(query.size());
        int page = Math.max(0, query.page());
        p.put("limit", size);
        p.put("offset", page * size);
        long[] total = {0};
        List<Object[]> rows = jdbc.sql(sql + " limit :limit offset :offset").params(p).query((rs, i) -> {
            total[0] = rs.getLong("total_f");
            return new Object[] {rs.getObject("user_id", UUID.class), rs.getString("display_name"), rs.getString("headline"),
                    rs.getBigDecimal("avg"), rs.getLong("n"), rs.getObject("photo_image_id", UUID.class)};
        }).list();
        List<ProfessionalCard> items = rows.stream().map(r -> professionalCard((UUID) r[0], (String) r[1], (String) r[2],
                (BigDecimal) r[3], (Long) r[4], (UUID) r[5])).toList();
        return new Page<>(items, page, size, total[0]);
    }

    // ---------------- Fichas publicas ----------------

    @Transactional(readOnly = true)
    public BranchDetail branch(UUID branchId) {
        Object[] b = jdbc.sql("""
                select br.id, b.id, b.name, br.name, br.address_line, br.city, br.latitude, br.longitude, br.timezone,
                       br.appointments_enabled, br.queue_enabled, br.city_id, ci.department, b.logo_image_id,
                       br.status, br.reopens_on, br.closure_reason, br.phone
                from branch br join business b on b.id = br.business_id left join city ci on ci.id = br.city_id
                where br.id = :id and b.status = 'ACTIVE'
                """).param("id", branchId).query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getBigDecimal(8),
                rs.getString(9), rs.getBoolean(10), rs.getBoolean(11), rs.getString(12), rs.getString(13),
                rs.getObject(14, UUID.class), rs.getString(15), rs.getObject(16, java.time.LocalDate.class), rs.getString(17),
                rs.getString(18)}).optional().orElseThrow(NotFound::resource);
        boolean open = "ACTIVE".equals(b[14]);
        UUID ctx = jdbc.sql("select id from operating_context where type = 'BUSINESS_BRANCH' and branch_id = :b")
                .param("b", branchId).query(UUID.class).single();
        List<TeamMember> team = jdbc.sql("""
                select distinct bp.professional_user_id, coalesce(pp.display_name, u.full_name) as name,
                       coalesce(pp.public_profile_enabled, false) as pub, pp.photo_image_id
                from branch_assignment ba
                join business_professional bp on bp.id = ba.business_professional_id and bp.status = 'ACTIVE'
                join user_profile u on u.user_id = bp.professional_user_id
                left join professional_profile pp on pp.user_id = bp.professional_user_id
                where ba.branch_id = :b and ba.active order by name
                """).param("b", branchId).query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2),
                rs.getBoolean(3), rs.getObject(4, UUID.class)}).list().stream()
                .map(r -> new TeamMember((UUID) r[0], (String) r[1], (Boolean) r[2], contextRating((UUID) r[0], ctx),
                        ImageStore.url((UUID) r[3])))
                .toList();
        if (!open) {
            team = List.of(); // cerrada: solo el aviso, sin invitar a reservar con el equipo
        }
        return new BranchDetail((UUID) b[0], (UUID) b[1], (String) b[2], (String) b[3], (String) b[4], (String) b[5],
                (BigDecimal) b[6], (BigDecimal) b[7], (String) b[8], (Boolean) b[9], (Boolean) b[10],
                reviews.branchSummary(branchId), team, (String) b[11], (String) b[12], ImageStore.url((UUID) b[13]),
                (String) b[14], (java.time.LocalDate) b[15], (String) b[16], open ? (String) b[17] : null);
    }

    /** Reputacion y lugares de atencion del profesional. Solo si publico su perfil. */
    @Transactional(readOnly = true)
    public ProfessionalOverview professional(UUID userId) {
        requirePublic(userId);
        return new ProfessionalOverview(userId, reviews.reputation(userId), placesOf(userId), hasIndependent(userId),
                ImageStore.url(photoOf(userId)));
    }

    // ---------------- Favoritos y seguidos (privados del cliente) ----------------

    @Transactional
    public void addFavorite(UUID me, UUID branchId) {
        Boolean ok = jdbc.sql("select exists(select 1 from branch where id = :b and status = 'ACTIVE')").param("b", branchId)
                .query(Boolean.class).single();
        if (!Boolean.TRUE.equals(ok)) {
            throw NotFound.resource();
        }
        jdbc.sql("insert into favorite_branch (user_id, branch_id) values (:u, :b) on conflict do nothing")
                .param("u", me).param("b", branchId).update();
    }

    @Transactional
    public void removeFavorite(UUID me, UUID branchId) {
        jdbc.sql("delete from favorite_branch where user_id = :u and branch_id = :b").param("u", me).param("b", branchId).update();
    }

    @Transactional
    public void follow(UUID me, UUID professional) {
        requirePublic(professional);
        if (me.equals(professional)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CANNOT_FOLLOW_SELF", "No puedes seguirte a ti mismo.");
        }
        jdbc.sql("insert into followed_professional (user_id, professional_user_id) values (:u, :p) on conflict do nothing")
                .param("u", me).param("p", professional).update();
    }

    @Transactional
    public void unfollow(UUID me, UUID professional) {
        jdbc.sql("delete from followed_professional where user_id = :u and professional_user_id = :p")
                .param("u", me).param("p", professional).update();
    }

    @Transactional(readOnly = true)
    public Favorites favorites(UUID me) {
        List<BranchCard> branches = jdbc.sql("""
                select br.id, b.name as biz, br.name, br.address_line, br.city, br.latitude, br.longitude,
                       br.appointments_enabled, br.queue_enabled, cast(null as numeric) as distance,
                       rv.avg, coalesce(rv.n, 0) as n, cast(null as numeric) as price_from, cast(null as varchar) as currency,
                       cast(null as varchar[]) as matched, br.city_id, ci.department, b.logo_image_id
                from favorite_branch f join branch br on br.id = f.branch_id join business b on b.id = br.business_id
                left join city ci on ci.id = br.city_id
                left join lateral (select round(avg(r.rating), 1) as avg, count(*) as n from review r
                                   where r.target_type = 'BRANCH' and r.branch_id = br.id and r.status = 'PUBLISHED') rv on true
                where f.user_id = :u and br.status = 'ACTIVE' order by f.created_at desc
                """).param("u", me).query((rs, i) -> branchCard(rs)).list();
        List<ProfessionalCard> pros = jdbc.sql("""
                select pp.user_id, pp.display_name, pp.headline, pp.photo_image_id from followed_professional f
                join professional_profile pp on pp.user_id = f.professional_user_id and pp.public_profile_enabled
                where f.user_id = :u order by f.created_at desc
                """).param("u", me).query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class)})
                .list().stream().map(r -> {
                    Summary s = reviews.reputation((UUID) r[0]).global();
                    return professionalCard((UUID) r[0], (String) r[1], (String) r[2], s.average(), s.count(), (UUID) r[3]);
                }).toList();
        return new Favorites(branches, pros);
    }

    // ---------------- Internos ----------------

    private ProfessionalCard professionalCard(UUID id, String name, String headline, BigDecimal avg, long n, UUID photo) {
        List<String> specialties = jdbc.sql("""
                select sp.name from professional_specialty ps join specialty sp on sp.code = ps.specialty_code
                where ps.user_id = :u order by sp.position, sp.name
                """).param("u", id).query(String.class).list();
        // Destacado: solo si el plan PROPIO del profesional lo incluye (nunca por el plan de un negocio).
        boolean featured = jdbc.sql("""
                select exists(select 1 from subscription su join plan_feature pf on pf.plan_code = su.plan_code
                              and pf.feature = 'FEATURED_PROFILE' and pf.enabled
                              where su.professional_user_id = :u and su.status in ('ACTIVE', 'GRACE'))
                """).param("u", id).query(Boolean.class).single();
        return new ProfessionalCard(id, name, headline, specialties, avg, n, placesOf(id), hasIndependent(id), featured,
                ImageStore.url(photo));
    }

    private List<Place> placesOf(UUID userId) {
        return jdbc.sql("""
                select distinct br.id, b.name, br.name, br.city, b.logo_image_id
                from business_professional bp
                join branch_assignment ba on ba.business_professional_id = bp.id and ba.active
                join branch br on br.id = ba.branch_id and br.status = 'ACTIVE'
                join business b on b.id = br.business_id and b.status = 'ACTIVE'
                where bp.professional_user_id = :u and bp.status = 'ACTIVE'
                order by b.name, br.name
                """).param("u", userId).query((rs, i) -> new Place(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getString(3), rs.getString(4), ImageStore.url(rs.getObject(5, UUID.class)))).list();
    }

    private UUID photoOf(UUID userId) {
        return jdbc.sql("select photo_image_id from professional_profile where user_id = :u").param("u", userId)
                .query((rs, i) -> rs.getObject(1, UUID.class)).optional().orElse(null);
    }

    private boolean hasIndependent(UUID userId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists(select 1 from operating_context c join independent_service s on s.operating_context_id = c.id
                              where c.type = 'INDEPENDENT' and c.owner_user_id = :u and c.status = 'ACTIVE' and s.active)
                """).param("u", userId).query(Boolean.class).single());
    }

    private Summary contextRating(UUID professional, UUID ctx) {
        return reviews.reputation(professional).byContext().stream()
                .filter(c -> c.branchId() != null && ctxOfBranch(c.branchId()).equals(ctx)).map(c -> c.summary())
                .findFirst().orElse(new Summary(null, 0, List.of(0L, 0L, 0L, 0L, 0L)));
    }

    private UUID ctxOfBranch(UUID branch) {
        return jdbc.sql("select id from operating_context where type = 'BUSINESS_BRANCH' and branch_id = :b")
                .param("b", branch).query(UUID.class).single();
    }

    private void requirePublic(UUID userId) {
        Boolean ok = jdbc.sql("select exists(select 1 from professional_profile where user_id = :u and public_profile_enabled)")
                .param("u", userId).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(ok)) {
            throw NotFound.resource();
        }
    }

    private long countOnly(String sql, Map<String, Object> p) {
        Map<String, Object> params = new LinkedHashMap<>(p);
        params.remove("limit");
        params.remove("offset");
        return jdbc.sql("select count(*) from (" + sql + ") c").params(params).query(Long.class).single();
    }

    private static BranchCard branchCard(ResultSet rs) throws SQLException {
        BigDecimal distance = rs.getBigDecimal("distance");
        Array matched = rs.getArray("matched");
        return new BranchCard(rs.getObject("id", UUID.class), rs.getString("biz"), rs.getString("name"),
                rs.getString("address_line"), rs.getString("city"), rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"),
                distance == null ? null : distance.setScale(1, RoundingMode.HALF_UP), rs.getBigDecimal("avg"), rs.getLong("n"),
                rs.getBigDecimal("price_from"), rs.getString("currency"),
                matched == null ? List.of() : Arrays.stream((Object[]) matched.getArray()).map(String::valueOf).toList(),
                rs.getBoolean("appointments_enabled"), rs.getBoolean("queue_enabled"), rs.getString("city_id"),
                rs.getString("department"), ImageStore.url(rs.getObject("logo_image_id", UUID.class)));
    }

    private static String pattern(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        // Igual que sm_search_key en la base: sin tildes ni mayusculas ("peluquería" encuentra "Peluqueria").
        String clean = Normalizer.normalize(q.strip().toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .replace("\\", "").replace("%", "").replace("_", "");
        if (clean.length() > 80) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "QUERY_TOO_LONG", "Busqueda demasiado larga.");
        }
        return clean.isEmpty() ? null : "%" + clean + "%";
    }

    private static String allow(String sort, Set<String> allowed, String what) {
        String s = sort == null || sort.isBlank() ? "relevance" : sort;
        if (!allowed.contains(s)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SORT",
                    "Orden no permitido para " + what + ": " + String.join(", ", allowed.stream().sorted().toList()));
        }
        return s;
    }

    private static int size(int size) {
        return Math.max(1, Math.min(size <= 0 ? 20 : size, MAX_PAGE));
    }
}
