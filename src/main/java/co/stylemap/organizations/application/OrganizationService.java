package co.stylemap.organizations.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.accesscontrol.domain.Role;
import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.audit.application.AuditService;
import co.stylemap.media.application.ImageStore;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.organizations.application.OrganizationModels.BranchRow;
import co.stylemap.organizations.application.OrganizationModels.BranchView;
import co.stylemap.organizations.application.OrganizationModels.BrandView;
import co.stylemap.organizations.application.OrganizationModels.BusinessRow;
import co.stylemap.organizations.application.OrganizationModels.BusinessView;
import co.stylemap.organizations.application.OrganizationModels.OrganizationView;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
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
import java.util.Optional;
import java.util.UUID;

/**
 * Organizaciones, marcas, negocios y sedes. Cada sede nace con su operating_context BUSINESS_BRANCH (ADR-0003).
 * Toda lectura/escritura pasa por {@link AccessPolicy} con el alcance cargado desde la BD.
 */
@Service
public class OrganizationService {

    /** cityId (catalogo) es opcional; si llega, manda sobre el texto de city. */
    public record NewBranch(String name, String addressLine, String city, String cityId, String timezone,
            Boolean appointmentsEnabled, Boolean queueEnabled) {
    }

    /**
     * Cambios a la sede: lo que llega en null no cambia. phone "" lo borra. latitude y longitude van juntos; ambos ""
     * (clearLocation) quitan la ubicacion del mapa.
     */
    public record BranchChanges(String name, Boolean appointmentsEnabled, Boolean queueEnabled,
            Boolean onlineBookingEnabled, String slug, String addressLine, String city, String cityId, String phone,
            java.math.BigDecimal latitude, java.math.BigDecimal longitude, Boolean clearLocation) {

        public BranchChanges(String name, Boolean appointmentsEnabled, Boolean queueEnabled, Boolean onlineBookingEnabled,
                String slug) {
            this(name, appointmentsEnabled, queueEnabled, onlineBookingEnabled, slug, null, null, null, null, null, null, null);
        }
    }

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final ImageStore images;
    private final Entitlements entitlements;

    public OrganizationService(JdbcClient jdbc, AccessPolicy access, AuditService audit, Entitlements entitlements,
            ImageStore images) {
        this.images = images;
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.entitlements = entitlements;
    }

    // ---------------- Organizations & brands ----------------

    @Transactional
    public OrganizationView createOrganization(UUID actor, String name) {
        UUID tenantId = newTenant(name, "ORGANIZATION");
        UUID orgId = UUID.randomUUID();
        jdbc.sql("insert into organization (id, tenant_id, name) values (:id, :tenant, :name)")
                .param("id", orgId).param("tenant", tenantId).param("name", name.trim()).update();
        access.grant(actor, Role.ORGANIZATION_ADMIN, tenantId, orgId, actor);
        audit.record(new Entry(actor, "ORGANIZATION_CREATED", "organization", orgId, tenantId, null, Outcome.SUCCESS, null,
                Map.of("name", name)));
        return new OrganizationView(orgId, name.trim());
    }

    @Transactional(readOnly = true)
    public OrganizationView getOrganization(UUID actor, UUID orgId) {
        UUID tenantId = organizationTenant(orgId);
        access.require(actor, Permission.ORGANIZATION_READ, ResourceScope.organization(tenantId, orgId), "organization", orgId);
        return jdbc.sql("select id, name from organization where id = :id").param("id", orgId)
                .query((rs, i) -> new OrganizationView(rs.getObject(1, UUID.class), rs.getString(2))).single();
    }

    @Transactional
    public BrandView createBrand(UUID actor, UUID orgId, String name) {
        UUID tenantId = organizationTenant(orgId);
        access.require(actor, Permission.ORGANIZATION_MANAGE, ResourceScope.organization(tenantId, orgId), "organization", orgId);
        UUID brandId = UUID.randomUUID();
        jdbc.sql("insert into brand (id, tenant_id, organization_id, name) values (:id, :tenant, :org, :name)")
                .param("id", brandId).param("tenant", tenantId).param("org", orgId).param("name", name.trim()).update();
        audit.record(new Entry(actor, "BRAND_CREATED", "brand", brandId, tenantId, null, Outcome.SUCCESS, null, Map.of("name", name)));
        return new BrandView(brandId, orgId, name.trim());
    }

    @Transactional(readOnly = true)
    public List<BrandView> listBrands(UUID actor, UUID orgId) {
        UUID tenantId = organizationTenant(orgId);
        access.require(actor, Permission.ORGANIZATION_READ, ResourceScope.organization(tenantId, orgId), "organization", orgId);
        return jdbc.sql("select id, organization_id, name from brand where organization_id = :org order by name")
                .param("org", orgId)
                .query((rs, i) -> new BrandView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)))
                .list();
    }

    // ---------------- Businesses ----------------

    /**
     * Sin marca: negocio independiente -> tenant propio y el creador queda como BUSINESS_OWNER.
     * Con marca: el negocio nace en el tenant de la organizacion y se exige ORGANIZATION_MANAGE alli.
     */
    @Transactional
    public BusinessView createBusiness(UUID actor, String name, String legalName, String taxId, UUID brandId) {
        UUID tenantId;
        if (brandId == null) {
            tenantId = newTenant(name, "BUSINESS");
        } else {
            var brand = jdbc.sql("select tenant_id, organization_id from brand where id = :id").param("id", brandId)
                    .query((rs, i) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                    .optional().orElseThrow(NotFound::resource);
            tenantId = brand[0];
            access.require(actor, Permission.ORGANIZATION_MANAGE, ResourceScope.organization(tenantId, brand[1]), "brand", brandId);
        }
        UUID businessId = UUID.randomUUID();
        jdbc.sql("""
                insert into business (id, tenant_id, brand_id, name, legal_name, tax_id)
                values (:id, :tenant, :brand, :name, :legal, :tax)
                """)
                .param("id", businessId).param("tenant", tenantId).param("brand", brandId)
                .param("name", name.trim()).param("legal", legalName).param("tax", taxId).update();
        if (brandId == null) {
            access.grant(actor, Role.BUSINESS_OWNER, tenantId, businessId, actor);
        }
        audit.record(new Entry(actor, "BUSINESS_CREATED", "business", businessId, tenantId, null, Outcome.SUCCESS, null,
                Map.of("name", name)));
        return new BusinessView(businessId, brandId, name.trim(), legalName, taxId, "ACTIVE", null);
    }

    @Transactional(readOnly = true)
    public BusinessView getBusiness(UUID actor, UUID businessId) {
        BusinessRow row = business(businessId);
        access.require(actor, Permission.BUSINESS_READ, ResourceScope.business(row.tenantId(), businessId), "business", businessId);
        return row.view();
    }

    /**
     * Negocios donde el usuario tiene algun rol. Un admin de sede ve el negocio de su sede (solo nombre/estado),
     * nunca otros negocios.
     */
    @Transactional(readOnly = true)
    public List<BusinessView> listMyBusinesses(UUID actor) {
        return jdbc.sql(BUSINESS_SELECT + """
                where exists (
                  select 1 from user_role_assignment a
                  where a.user_id = :user and a.revoked_at is null
                    and ( a.scope_type = 'PLATFORM'
                       or (a.tenant_id = b.tenant_id and ( a.scope_type = 'ORGANIZATION'
                             or (a.scope_type = 'BUSINESS' and a.scope_id = b.id)
                             or (a.scope_type = 'BRANCH' and a.scope_id in (select s.id from branch s where s.business_id = b.id))))))
                order by b.name
                """)
                .param("user", actor).query(OrganizationService::mapBusiness).list().stream().map(BusinessRow::view).toList();
    }

    // ---------------- Branches ----------------

    @Transactional
    public BranchView createBranch(UUID actor, UUID businessId, NewBranch req) {
        BusinessRow biz = business(businessId);
        access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(biz.tenantId(), businessId), "business", businessId);
        String[] city = resolveCity(req.cityId(), req.city());
        entitlements.requireCapacity(businessId, Feature.MAX_BRANCHES);
        String tz = validTimezone(req.timezone());
        boolean appointments = req.appointmentsEnabled() == null || req.appointmentsEnabled();
        boolean queue = req.queueEnabled() != null && req.queueEnabled();
        if (!appointments && !queue) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "BRANCH_MODE_REQUIRED",
                    "La sede debe habilitar cita con hora, fila inteligente o ambas.");
        }
        UUID branchId = UUID.randomUUID();
        UUID contextId = UUID.randomUUID();
        jdbc.sql("""
                insert into branch (id, tenant_id, business_id, name, address_line, city, city_id, timezone, appointments_enabled,
                                    queue_enabled, slug)
                values (:id, :tenant, :business, :name, :address, :city, :cityId, :tz, :appt, :queue, :slug)
                """)
                .param("slug", BranchSlugs.unique(jdbc, biz.view().name(), req.name().trim()))
                .param("id", branchId).param("tenant", biz.tenantId()).param("business", businessId)
                .param("name", req.name().trim()).param("address", req.addressLine().trim()).param("city", city[0])
                .param("cityId", city[1])
                .param("tz", tz).param("appt", appointments).param("queue", queue).update();
        jdbc.sql("""
                insert into operating_context (id, type, tenant_id, branch_id, display_name, timezone)
                values (:id, 'BUSINESS_BRANCH', :tenant, :branch, :name, :tz)
                """)
                .param("id", contextId).param("tenant", biz.tenantId()).param("branch", branchId)
                .param("name", biz.view().name() + " - " + req.name().trim()).param("tz", tz).update();
        audit.record(new Entry(actor, "BRANCH_CREATED", "branch", branchId, biz.tenantId(), contextId, Outcome.SUCCESS, null,
                Map.of("name", req.name(), "timezone", tz)));
        return branch(branchId).view();
    }

    /** Sedes del negocio visibles para el usuario: un admin de sede solo ve la suya. */
    @Transactional(readOnly = true)
    public List<BranchView> listBranches(UUID actor, UUID businessId) {
        BusinessRow biz = business(businessId);
        List<BranchRow> rows = jdbc.sql(BRANCH_SELECT + " where s.business_id = :business order by s.name")
                .param("business", businessId).query(OrganizationService::mapBranch).list();
        List<BranchView> visible = rows.stream()
                .filter(r -> access.can(actor, Permission.BRANCH_READ, ResourceScope.branch(r.tenantId(), businessId, r.id())))
                .map(BranchRow::view).toList();
        if (visible.isEmpty() && !access.can(actor, Permission.BUSINESS_READ, ResourceScope.business(biz.tenantId(), businessId))) {
            access.require(actor, Permission.BUSINESS_READ, ResourceScope.business(biz.tenantId(), businessId), "business", businessId);
        }
        return visible;
    }

    @Transactional(readOnly = true)
    public BranchView getBranch(UUID actor, UUID branchId) {
        BranchRow row = branch(branchId);
        access.require(actor, Permission.BRANCH_READ, ResourceScope.branch(row.tenantId(), row.businessId(), branchId), "branch", branchId);
        return row.view();
    }

    @Transactional
    public BranchView updateBranch(UUID actor, UUID branchId, long expectedVersion, BranchChanges c) {
        BranchRow row = branch(branchId);
        access.require(actor, Permission.BRANCH_MANAGE, ResourceScope.branch(row.tenantId(), row.businessId(), branchId), "branch", branchId);
        BranchView cur = row.view();
        boolean appt = c.appointmentsEnabled() != null ? c.appointmentsEnabled() : cur.appointmentsEnabled();
        boolean queue = c.queueEnabled() != null ? c.queueEnabled() : cur.queueEnabled();
        if (!appt && !queue) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "BRANCH_MODE_REQUIRED",
                    "La sede debe habilitar cita con hora, fila inteligente o ambas.");
        }
        String slug = c.slug() == null || c.slug().isBlank() || c.slug().trim().equalsIgnoreCase(cur.slug())
                ? cur.slug() : BranchSlugs.validate(jdbc, c.slug(), branchId);
        String name = c.name() != null && !c.name().isBlank() ? c.name().trim() : cur.name();
        String address = cur.addressLine();
        if (c.addressLine() != null) {
            if (c.addressLine().isBlank()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "ADDRESS_REQUIRED", "Indica la direccion de la sede.");
            }
            address = c.addressLine().trim();
        }
        String[] city = c.cityId() != null || c.city() != null ? resolveCity(c.cityId(), c.city())
                : new String[] {cur.city(), cur.cityId()};
        String phone = c.phone() == null ? cur.phone() : BranchPhone.normalize(c.phone());
        java.math.BigDecimal lat = cur.latitude();
        java.math.BigDecimal lng = cur.longitude();
        if (Boolean.TRUE.equals(c.clearLocation())) {
            lat = null;
            lng = null;
        } else if (c.latitude() != null || c.longitude() != null) {
            if (c.latitude() == null || c.longitude() == null || c.latitude().abs().compareTo(java.math.BigDecimal.valueOf(90)) > 0
                    || c.longitude().abs().compareTo(java.math.BigDecimal.valueOf(180)) > 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_LOCATION",
                        "La ubicacion debe tener latitud (-90 a 90) y longitud (-180 a 180).");
            }
            lat = c.latitude().setScale(6, java.math.RoundingMode.HALF_UP);
            lng = c.longitude().setScale(6, java.math.RoundingMode.HALF_UP);
        }
        int updated = jdbc.sql("""
                update branch set name = :name, appointments_enabled = :appt, queue_enabled = :queue,
                       online_booking_enabled = :online, slug = :slug, address_line = :address, city = :city,
                       city_id = :cityId, phone = :phone, latitude = :lat, longitude = :lng, version = version + 1
                where id = :id and version = :version
                """)
                .param("slug", slug).param("address", address).param("city", city[0]).param("cityId", city[1])
                .param("phone", phone).param("lat", lat).param("lng", lng)
                .param("name", name)
                .param("appt", appt).param("queue", queue)
                .param("online", c.onlineBookingEnabled() != null ? c.onlineBookingEnabled() : cur.onlineBookingEnabled())
                .param("id", branchId).param("version", expectedVersion).update();
        if (updated == 0) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "VERSION_CONFLICT",
                    "La sede fue modificada por otra persona. Recarga e intenta de nuevo.");
        }
        if (!name.equals(cur.name())) {
            // El nombre visible del contexto de agenda acompana al de la sede.
            jdbc.sql("""
                    update operating_context set display_name = (select b.name from business b where b.id = :biz) || ' - ' || :name
                    where id = :ctx
                    """).param("biz", row.businessId()).param("name", name).param("ctx", cur.operatingContextId()).update();
        }
        BranchView after = branch(branchId).view();
        Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("appointmentsEnabled", appt);
        detail.put("queueEnabled", queue);
        detail.put("onlineBookingEnabled", after.onlineBookingEnabled());
        detail.put("slug", after.slug());
        detail.put("name", after.name());
        detail.put("addressLine", after.addressLine());
        detail.put("city", after.city());
        detail.put("location", after.latitude() != null);
        detail.put("phone", after.phone() != null);
        audit.record(new Entry(actor, "BRANCH_UPDATED", "branch", branchId, row.tenantId(), after.operatingContextId(),
                Outcome.SUCCESS, null, detail));
        return after;
    }

    /**
     * Enlace corto publico: la sede (de un negocio activo) que usa ese slug. Tambien si la sede esta cerrada: su ficha
     * muestra el aviso de cierre y el enlace queda reservado.
     */
    @Transactional(readOnly = true)
    public UUID branchBySlug(String slug) {
        String s = slug == null ? "" : slug.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty() || s.length() > BranchSlugs.MAX) {
            throw NotFound.resource();
        }
        return jdbc.sql("""
                select s.id from branch s join business b on b.id = s.business_id
                where s.slug = :slug and b.status = 'ACTIVE'
                """).param("slug", s).query(UUID.class).optional().orElseThrow(NotFound::resource);
    }

    /**
     * Asigna rol de sede a un usuario existente. Conceder BRANCH_ADMIN exige administrar el negocio;
     * un admin de sede solo puede conceder BRANCH_RECEPTION en su propia sede.
     */
    @Transactional
    public void assignBranchStaff(UUID actor, UUID branchId, String email, Role role) {
        if (role != Role.BRANCH_ADMIN && role != Role.BRANCH_RECEPTION) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_ROLE", "Rol no valido para una sede.");
        }
        BranchRow row = branch(branchId);
        ResourceScope scope = ResourceScope.branch(row.tenantId(), row.businessId(), branchId);
        access.require(actor, Permission.STAFF_MANAGE, scope, "branch", branchId);
        if (role == Role.BRANCH_ADMIN) {
            access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(row.tenantId(), row.businessId()), "branch", branchId);
        }
        UUID userId = jdbc.sql("select id from user_account where email = :email and status = 'ACTIVE'")
                .param("email", email.trim().toLowerCase()).query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "USER_NOT_ASSIGNABLE",
                        "No fue posible asignar el rol a ese correo."));
        access.grant(userId, role, row.tenantId(), branchId, actor);
    }

    // ---------------- helpers ----------------

    private UUID newTenant(String name, String kind) {
        UUID id = UUID.randomUUID();
        jdbc.sql("insert into tenant (id, name, kind) values (:id, :name, :kind)")
                .param("id", id).param("name", name.trim()).param("kind", kind).update();
        return id;
    }

    private UUID organizationTenant(UUID orgId) {
        return jdbc.sql("select tenant_id from organization where id = :id").param("id", orgId)
                .query(UUID.class).optional().orElseThrow(NotFound::resource);
    }

    private BusinessRow business(UUID businessId) {
        return jdbc.sql(BUSINESS_SELECT + " where b.id = :id").param("id", businessId)
                .query(OrganizationService::mapBusiness).optional().orElseThrow(NotFound::resource);
    }

    private BranchRow branch(UUID branchId) {
        return findBranch(branchId).orElseThrow(NotFound::resource);
    }

    public Optional<BranchRow> findBranch(UUID branchId) {
        return jdbc.sql(BRANCH_SELECT + " where s.id = :id").param("id", branchId)
                .query(OrganizationService::mapBranch).optional();
    }

    // ---------------- Logo del negocio ----------------

    /** Sube o reemplaza el logo (dueno o administrador del negocio). La imagen anterior se elimina. */
    @Transactional
    public BusinessView setLogo(UUID actor, UUID businessId, byte[] upload) {
        BusinessRow row = business(businessId);
        access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(row.tenantId(), businessId), "business", businessId);
        UUID previous = logoOf(businessId);
        UUID image = images.store(actor, upload, ImageStore.Kind.LOGO);
        jdbc.sql("update business set logo_image_id = :img where id = :id").param("img", image).param("id", businessId).update();
        images.delete(previous);
        audit.record(new Entry(actor, "BUSINESS_LOGO_SET", "business", businessId, row.tenantId(), null, Outcome.SUCCESS, null,
                Map.of("image", image)));
        return business(businessId).view();
    }

    @Transactional
    public void removeLogo(UUID actor, UUID businessId) {
        BusinessRow row = business(businessId);
        access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(row.tenantId(), businessId), "business", businessId);
        UUID previous = logoOf(businessId);
        jdbc.sql("update business set logo_image_id = null where id = :id").param("id", businessId).update();
        images.delete(previous);
        audit.record(new Entry(actor, "BUSINESS_LOGO_REMOVED", "business", businessId, row.tenantId(), null, Outcome.SUCCESS,
                null, Map.of()));
    }

    private UUID logoOf(UUID businessId) {
        return jdbc.sql("select logo_image_id from business where id = :id").param("id", businessId)
                .query((rs, i) -> rs.getObject(1, UUID.class)).optional().orElse(null);
    }

    /** [texto de ciudad, id del catalogo o null]. Con cityId exige que exista; con texto intenta reconocerlo. */
    private String[] resolveCity(String cityId, String cityText) {
        if (cityId != null && !cityId.isBlank()) {
            return jdbc.sql("select name, id from city where id = :id").param("id", cityId.strip())
                    .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)}).optional()
                    .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNKNOWN_CITY", "Ciudad no valida."));
        }
        if (cityText == null || cityText.isBlank()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CITY_REQUIRED", "Indica la ciudad de la sede.");
        }
        String id = jdbc.sql("""
                select id from city where sm_search_key(name) = sm_search_key(:t) order by capital desc, id limit 1
                """).param("t", cityText).query(String.class).optional().orElse(null);
        return new String[] {cityText.strip(), id};
    }

    static String validTimezone(String tz) {
        if (tz == null || tz.isBlank()) {
            return "America/Bogota";
        }
        try {
            return ZoneId.of(tz.trim()).getId();
        } catch (DateTimeException e) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_TIMEZONE", "Zona horaria IANA no valida.");
        }
    }

    private static final String BUSINESS_SELECT =
            "select b.id, b.tenant_id, b.brand_id, b.name, b.legal_name, b.tax_id, b.status, b.logo_image_id from business b ";

    private static BusinessRow mapBusiness(ResultSet rs, int i) throws SQLException {
        UUID id = rs.getObject(1, UUID.class);
        return new BusinessRow(id, rs.getObject(2, UUID.class), new BusinessView(id, rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                ImageStore.url(rs.getObject(8, UUID.class))));
    }

    private static final String BRANCH_SELECT = """
            select s.id, s.tenant_id, s.business_id, s.name, s.address_line, s.city, s.country_code, s.timezone,
                   s.appointments_enabled, s.queue_enabled, s.online_booking_enabled, s.status, c.id, s.version,
                   s.city_id, ci.department, s.slug, s.phone, s.latitude, s.longitude, s.reopens_on, s.closure_reason,
                   s.closed_at
            from branch s join operating_context c on c.branch_id = s.id and c.type = 'BUSINESS_BRANCH'
            left join city ci on ci.id = s.city_id
            """;

    private static BranchRow mapBranch(ResultSet rs, int i) throws SQLException {
        UUID id = rs.getObject(1, UUID.class);
        UUID businessId = rs.getObject(3, UUID.class);
        return new BranchRow(id, rs.getObject(2, UUID.class), businessId, new BranchView(id, businessId, rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(15), rs.getString(16), rs.getString(7), rs.getString(8), rs.getBoolean(9), rs.getBoolean(10),
                rs.getBoolean(11), rs.getString(12), rs.getObject(13, UUID.class), rs.getLong(14), rs.getString(17),
                rs.getString(18), rs.getBigDecimal(19), rs.getBigDecimal(20), rs.getObject(21, java.time.LocalDate.class),
                rs.getString(22), rs.getObject(23, java.time.OffsetDateTime.class)));
    }
}
