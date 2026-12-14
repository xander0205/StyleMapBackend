package co.stylemap.catalog.application;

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

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Catalogo del negocio. Precio y duracion efectivos con precedencia explicita:
 * <b>profesional &gt; sede &gt; base del servicio</b> (doc 02 seccion 2). Reglas por horario/promocion: PENDIENTE.
 */
@Service
public class CatalogService {

    public record CategoryView(UUID id, String name, int sortOrder) {
    }

    public record ServiceView(UUID id, UUID categoryId, String name, String description, int durationMinutes,
            int bufferBeforeMin, int bufferAfterMin, BigDecimal basePrice, String currency, boolean active, long version) {
    }

    public record NewService(UUID categoryId, String name, String description, int durationMinutes, Integer bufferBeforeMin,
            Integer bufferAfterMin, BigDecimal basePrice, String currency) {
    }

    public record ServiceChanges(String name, String description, Integer durationMinutes, Integer bufferBeforeMin,
            Integer bufferAfterMin, BigDecimal basePrice, Boolean active) {
    }

    /** Oferta efectiva de un servicio en una sede (vista de administracion). */
    public record BranchOffering(UUID serviceId, String name, boolean offered, boolean serviceActive,
            BigDecimal priceOverride, Integer durationOverride, BigDecimal effectivePrice, int effectiveDurationMinutes,
            String currency) {
    }

    public record ProfessionalPrice(UUID professionalUserId, String displayName, BigDecimal price, int durationMinutes) {
    }

    public record PublicService(UUID serviceId, String category, String name, String description, BigDecimal price,
            int durationMinutes, String currency, List<ProfessionalPrice> professionals) {
    }

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;

    public CatalogService(JdbcClient jdbc, AccessPolicy access, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    // ---------------- Categorias ----------------

    @Transactional
    public CategoryView createCategory(UUID actor, UUID businessId, String name, int sortOrder) {
        UUID tenantId = requireBusiness(actor, businessId, Permission.BUSINESS_MANAGE);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("insert into service_category (id, tenant_id, business_id, name, sort_order) values (:id, :t, :b, :n, :o)")
                    .param("id", id).param("t", tenantId).param("b", businessId).param("n", name.trim()).param("o", sortOrder)
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_EXISTS", "Ya existe una categoria con ese nombre.");
        }
        return new CategoryView(id, name.trim(), sortOrder);
    }

    @Transactional(readOnly = true)
    public List<CategoryView> listCategories(UUID actor, UUID businessId) {
        requireBusiness(actor, businessId, Permission.BUSINESS_READ);
        return jdbc.sql("select id, name, sort_order from service_category where business_id = :b order by sort_order, name")
                .param("b", businessId)
                .query((rs, i) -> new CategoryView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3))).list();
    }

    // ---------------- Servicios ----------------

    @Transactional
    public ServiceView createService(UUID actor, UUID businessId, NewService req) {
        UUID tenantId = requireBusiness(actor, businessId, Permission.BUSINESS_MANAGE);
        if (req.categoryId() != null) {
            requireInBusiness("service_category", req.categoryId(), businessId);
        }
        String currency = currency(req.currency());
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into service (id, tenant_id, business_id, category_id, name, description, duration_minutes,
                                     buffer_before_min, buffer_after_min, base_price, currency)
                values (:id, :t, :b, :cat, :name, :desc, :dur, :bb, :ba, :price, :cur)
                """)
                .param("id", id).param("t", tenantId).param("b", businessId).param("cat", req.categoryId())
                .param("name", req.name().trim()).param("desc", req.description()).param("dur", req.durationMinutes())
                .param("bb", nz(req.bufferBeforeMin())).param("ba", nz(req.bufferAfterMin()))
                .param("price", req.basePrice()).param("cur", currency).update();
        audit.record(new Entry(actor, "SERVICE_CREATED", "service", id, tenantId, null, Outcome.SUCCESS, null,
                Map.of("name", req.name(), "basePrice", req.basePrice().toPlainString(), "currency", currency)));
        return service(id);
    }

    @Transactional(readOnly = true)
    public List<ServiceView> listServices(UUID actor, UUID businessId) {
        requireBusiness(actor, businessId, Permission.BUSINESS_READ);
        return jdbc.sql(SERVICE_SELECT + " where business_id = :b order by name").param("b", businessId)
                .query(CatalogService::mapService).list();
    }

    @Transactional
    public ServiceView updateService(UUID actor, UUID serviceId, long expectedVersion, ServiceChanges c) {
        UUID[] loc = serviceLocation(serviceId);
        access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(loc[0], loc[1]), "service", serviceId);
        ServiceView cur = service(serviceId);
        int updated = jdbc.sql("""
                update service set name = :name, description = :desc, duration_minutes = :dur, buffer_before_min = :bb,
                       buffer_after_min = :ba, base_price = :price, active = :active, version = version + 1
                where id = :id and version = :version
                """)
                .param("name", c.name() != null && !c.name().isBlank() ? c.name().trim() : cur.name())
                .param("desc", c.description() != null ? c.description() : cur.description())
                .param("dur", c.durationMinutes() != null ? c.durationMinutes() : cur.durationMinutes())
                .param("bb", c.bufferBeforeMin() != null ? c.bufferBeforeMin() : cur.bufferBeforeMin())
                .param("ba", c.bufferAfterMin() != null ? c.bufferAfterMin() : cur.bufferAfterMin())
                .param("price", c.basePrice() != null ? c.basePrice() : cur.basePrice())
                .param("active", c.active() != null ? c.active() : cur.active())
                .param("id", serviceId).param("version", expectedVersion).update();
        if (updated == 0) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "VERSION_CONFLICT",
                    "El servicio fue modificado por otra persona. Recarga e intenta de nuevo.");
        }
        ServiceView after = service(serviceId);
        Map<String, Object> state = new HashMap<>();
        state.put("basePrice", after.basePrice().toPlainString());
        state.put("durationMinutes", after.durationMinutes());
        state.put("active", after.active());
        audit.record(new Entry(actor, "SERVICE_UPDATED", "service", serviceId, loc[0], null, Outcome.SUCCESS, null, state));
        return after;
    }

    // ---------------- Oferta por sede ----------------

    @Transactional
    public BranchOffering setBranchOffering(UUID actor, UUID branchId, UUID serviceId, BigDecimal priceOverride,
            Integer durationOverride, boolean active) {
        UUID[] branch = branchLocation(branchId); // tenant, business
        access.require(actor, Permission.BRANCH_MANAGE, ResourceScope.branch(branch[0], branch[1], branchId), "branch", branchId);
        requireInBusiness("service", serviceId, branch[1]);
        jdbc.sql("""
                insert into branch_service (id, tenant_id, branch_id, service_id, price_override, duration_override, active)
                values (:id, :t, :branch, :service, :price, :dur, :active)
                on conflict (branch_id, service_id) do update set price_override = excluded.price_override,
                    duration_override = excluded.duration_override, active = excluded.active, updated_at = now()
                """)
                .param("id", UUID.randomUUID()).param("t", branch[0]).param("branch", branchId).param("service", serviceId)
                .param("price", priceOverride).param("dur", durationOverride).param("active", active).update();
        Map<String, Object> state = new HashMap<>();
        state.put("serviceId", serviceId.toString());
        state.put("priceOverride", priceOverride == null ? null : priceOverride.toPlainString());
        state.put("durationOverride", durationOverride);
        state.put("active", active);
        audit.record(new Entry(actor, "BRANCH_OFFERING_SET", "branch", branchId, branch[0], null, Outcome.SUCCESS, null, state));
        return offerings(branchId).stream().filter(o -> o.serviceId().equals(serviceId)).findFirst().orElseThrow();
    }

    /** Todos los servicios del negocio con su estado en esta sede (vista de administracion de la sede). */
    @Transactional(readOnly = true)
    public List<BranchOffering> listBranchOfferings(UUID actor, UUID branchId) {
        UUID[] branch = branchLocation(branchId);
        access.require(actor, Permission.BRANCH_READ, ResourceScope.branch(branch[0], branch[1], branchId), "branch", branchId);
        return offerings(branchId);
    }

    private List<BranchOffering> offerings(UUID branchId) {
        return jdbc.sql("""
                select s.id, s.name, coalesce(bs.active, false), s.active, bs.price_override, bs.duration_override,
                       coalesce(bs.price_override, s.base_price), coalesce(bs.duration_override, s.duration_minutes), s.currency
                from branch br
                join service s on s.business_id = br.business_id
                left join branch_service bs on bs.service_id = s.id and bs.branch_id = br.id
                where br.id = :branch
                order by s.name
                """)
                .param("branch", branchId)
                .query((rs, i) -> new BranchOffering(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3),
                        rs.getBoolean(4), rs.getBigDecimal(5), (Integer) rs.getObject(6), rs.getBigDecimal(7), rs.getInt(8),
                        rs.getString(9)))
                .list();
    }

    // ---------------- Servicios por profesional (habilidad contextual) ----------------

    @Transactional
    public void setProfessionalService(UUID actor, UUID engagementId, UUID serviceId, BigDecimal priceOverride,
            Integer durationOverride) {
        var e = engagement(engagementId);
        access.require(actor, Permission.STAFF_MANAGE, ResourceScope.business(e.tenantId, e.businessId),
                "business_professional", engagementId);
        if (!"ACTIVE".equals(e.status)) {
            throw new ApiException(HttpStatus.CONFLICT, "ENGAGEMENT_NOT_ACTIVE", "El profesional aun no acepta o ya no esta vinculado.");
        }
        requireInBusiness("service", serviceId, e.businessId);
        jdbc.sql("""
                insert into professional_service (id, tenant_id, business_professional_id, service_id, price_override, duration_override)
                values (:id, :t, :bp, :service, :price, :dur)
                on conflict (business_professional_id, service_id) do update set price_override = excluded.price_override,
                    duration_override = excluded.duration_override, active = true, updated_at = now()
                """)
                .param("id", UUID.randomUUID()).param("t", e.tenantId).param("bp", engagementId).param("service", serviceId)
                .param("price", priceOverride).param("dur", durationOverride).update();
        audit.record(new Entry(actor, "PROFESSIONAL_SERVICE_SET", "business_professional", engagementId, e.tenantId, null,
                Outcome.SUCCESS, null, Map.of("serviceId", serviceId.toString())));
    }

    /** Servicios del negocio y cuales realiza ESTE profesional en el negocio (con su precio/duracion propios). */
    public record ProfessionalServiceView(UUID serviceId, String name, boolean enabled, BigDecimal basePrice,
            int baseDurationMinutes, BigDecimal priceOverride, Integer durationOverride, String currency) {
    }

    @Transactional(readOnly = true)
    public List<ProfessionalServiceView> professionalServices(UUID actor, UUID engagementId) {
        var e = engagement(engagementId);
        access.require(actor, Permission.STAFF_MANAGE, ResourceScope.business(e.tenantId, e.businessId),
                "business_professional", engagementId);
        return jdbc.sql("""
                select s.id, s.name, coalesce(ps.active, false), s.base_price, s.duration_minutes,
                       case when ps.active then ps.price_override end, case when ps.active then ps.duration_override end,
                       s.currency
                from service s
                left join professional_service ps on ps.service_id = s.id and ps.business_professional_id = :bp
                where s.business_id = :biz and s.active
                order by s.name
                """).param("bp", engagementId).param("biz", e.businessId)
                .query((rs, i) -> new ProfessionalServiceView(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3),
                        rs.getBigDecimal(4), rs.getInt(5), rs.getBigDecimal(6), (Integer) rs.getObject(7), rs.getString(8)))
                .list();
    }

    @Transactional
    public void removeProfessionalService(UUID actor, UUID engagementId, UUID serviceId) {
        var e = engagement(engagementId);
        access.require(actor, Permission.STAFF_MANAGE, ResourceScope.business(e.tenantId, e.businessId),
                "business_professional", engagementId);
        jdbc.sql("update professional_service set active = false, updated_at = now() where business_professional_id = :bp and service_id = :s")
                .param("bp", engagementId).param("s", serviceId).update();
    }

    // ---------------- Catalogo publico ----------------

    public record PublicBranch(UUID id, String businessName, String name, String addressLine, String city,
            boolean appointmentsEnabled, boolean queueEnabled) {
    }

    /** Directorio minimo de sedes activas (la busqueda del marketplace llega en la Fase 7). */
    @Transactional(readOnly = true)
    public List<PublicBranch> publicBranches() {
        return jdbc.sql("""
                select br.id, b.name, br.name, br.address_line, br.city, br.appointments_enabled, br.queue_enabled
                from branch br join business b on b.id = br.business_id
                where br.status = 'ACTIVE' and b.status = 'ACTIVE' order by b.name, br.name limit 200
                """)
                .query((rs, i) -> new PublicBranch(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getBoolean(6), rs.getBoolean(7)))
                .list();
    }

    /**
     * Catalogo publico de una sede activa: servicios ofrecidos y activos con su precio/duracion efectivos y los
     * profesionales vigentes del negocio asignados a la sede que lo realizan (con su precio propio si existe).
     */
    @Transactional(readOnly = true)
    public List<PublicService> publicCatalog(UUID branchId) {
        Boolean active = jdbc.sql("select exists(select 1 from branch where id = :id and status = 'ACTIVE')")
                .param("id", branchId).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(active)) {
            throw NotFound.resource();
        }
        List<Object[]> services = jdbc.sql("""
                select s.id, c.name, s.name, s.description, coalesce(bs.price_override, s.base_price),
                       coalesce(bs.duration_override, s.duration_minutes), s.currency
                from branch_service bs
                join service s on s.id = bs.service_id
                left join service_category c on c.id = s.category_id
                where bs.branch_id = :branch and bs.active and s.active
                order by c.sort_order nulls last, c.name, s.name
                """)
                .param("branch", branchId)
                .query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getInt(6), rs.getString(7)})
                .list();
        return services.stream().map(r -> new PublicService((UUID) r[0], (String) r[1], (String) r[2], (String) r[3],
                (BigDecimal) r[4], (Integer) r[5], (String) r[6], professionalsFor(branchId, (UUID) r[0]))).toList();
    }

    private List<ProfessionalPrice> professionalsFor(UUID branchId, UUID serviceId) {
        return jdbc.sql("""
                select bp.professional_user_id, coalesce(pp.display_name, up.full_name),
                       coalesce(ps.price_override, bs.price_override, s.base_price),
                       coalesce(ps.duration_override, bs.duration_override, s.duration_minutes)
                from professional_service ps
                join business_professional bp on bp.id = ps.business_professional_id and bp.status = 'ACTIVE'
                join branch_assignment ba on ba.business_professional_id = bp.id and ba.branch_id = :branch and ba.active
                join service s on s.id = ps.service_id
                join branch_service bs on bs.service_id = s.id and bs.branch_id = :branch
                join user_profile up on up.user_id = bp.professional_user_id
                left join professional_profile pp on pp.user_id = bp.professional_user_id
                where ps.service_id = :service and ps.active
                order by 2
                """)
                .param("branch", branchId).param("service", serviceId)
                .query((rs, i) -> new ProfessionalPrice(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3),
                        rs.getInt(4)))
                .list();
    }

    // ---------------- helpers ----------------

    private record EngagementRef(UUID tenantId, UUID businessId, String status) {
    }

    private EngagementRef engagement(UUID id) {
        return jdbc.sql("select tenant_id, business_id, status from business_professional where id = :id").param("id", id)
                .query((rs, i) -> new EngagementRef(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)))
                .optional().orElseThrow(NotFound::resource);
    }

    private UUID requireBusiness(UUID actor, UUID businessId, Permission permission) {
        UUID tenantId = jdbc.sql("select tenant_id from business where id = :id").param("id", businessId)
                .query(UUID.class).optional().orElseThrow(NotFound::resource);
        access.require(actor, permission, ResourceScope.business(tenantId, businessId), "business", businessId);
        return tenantId;
    }

    /** El recurso referenciado debe pertenecer al mismo negocio (impide mezclar catalogos entre tenants). */
    private void requireInBusiness(String table, UUID id, UUID businessId) {
        Boolean ok = jdbc.sql("select exists(select 1 from " + table + " where id = :id and business_id = :b)")
                .param("id", id).param("b", businessId).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(ok)) {
            throw NotFound.resource();
        }
    }

    private UUID[] serviceLocation(UUID serviceId) {
        return jdbc.sql("select tenant_id, business_id from service where id = :id").param("id", serviceId)
                .query((rs, i) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .optional().orElseThrow(NotFound::resource);
    }

    private UUID[] branchLocation(UUID branchId) {
        return jdbc.sql("select tenant_id, business_id from branch where id = :id").param("id", branchId)
                .query((rs, i) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .optional().orElseThrow(NotFound::resource);
    }

    private ServiceView service(UUID id) {
        return jdbc.sql(SERVICE_SELECT + " where id = :id").param("id", id).query(CatalogService::mapService).single();
    }

    static String currency(String c) {
        String value = c == null || c.isBlank() ? "COP" : c.trim().toUpperCase();
        try {
            java.util.Currency.getInstance(value);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_CURRENCY", "Moneda ISO 4217 no valida.");
        }
        return value;
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static final String SERVICE_SELECT = """
            select id, category_id, name, description, duration_minutes, buffer_before_min, buffer_after_min, base_price,
                   currency, active, version from service
            """;

    private static ServiceView mapService(ResultSet rs, int i) throws SQLException {
        return new ServiceView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getBigDecimal(8), rs.getString(9), rs.getBoolean(10), rs.getLong(11));
    }
}
