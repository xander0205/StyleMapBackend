package co.stylemap.catalog.application;

import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Servicios que el profesional ofrece en SU espacio independiente. No se sincronizan con ningun negocio
 * (precios, duraciones ni disponibilidad) y ningun negocio puede consultarlos por la API de negocio.
 */
@Service
public class IndependentCatalogService {

    public record IndependentServiceView(UUID id, String name, String description, int durationMinutes, BigDecimal price,
            String currency, boolean active) {
    }

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Entitlements entitlements;

    public IndependentCatalogService(JdbcClient jdbc, AuditService audit, Entitlements entitlements) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.entitlements = entitlements;
    }

    @Transactional
    public IndependentServiceView create(UUID owner, String name, String description, int durationMinutes, BigDecimal price,
            String currency) {
        UUID contextId = workspaceOf(owner);
        // Lo limita el plan del PROFESIONAL (no el de ningun negocio donde trabaje).
        entitlements.requireProfessionalCapacity(owner, Feature.MAX_INDEPENDENT_SERVICES);
        String cur = CatalogService.currency(currency);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into independent_service (id, operating_context_id, name, description, duration_minutes, price, currency)
                values (:id, :ctx, :name, :desc, :dur, :price, :cur)
                """)
                .param("id", id).param("ctx", contextId).param("name", name.trim()).param("desc", description)
                .param("dur", durationMinutes).param("price", price).param("cur", cur).update();
        audit.record(new Entry(owner, "INDEPENDENT_SERVICE_CREATED", "independent_service", id, null, contextId,
                Outcome.SUCCESS, null, Map.of("name", name, "price", price.toPlainString())));
        return new IndependentServiceView(id, name.trim(), description, durationMinutes, price, cur, true);
    }

    @Transactional(readOnly = true)
    public List<IndependentServiceView> mine(UUID owner) {
        return list(workspaceOf(owner), false);
    }

    /** Publico: solo si el profesional publico su perfil; solo servicios activos. */
    @Transactional(readOnly = true)
    public List<IndependentServiceView> publicFor(UUID professionalUserId) {
        UUID ctx = jdbc.sql("""
                select c.id from operating_context c join professional_profile p on p.user_id = c.owner_user_id
                where c.type = 'INDEPENDENT' and c.owner_user_id = :u and c.status = 'ACTIVE' and p.public_profile_enabled
                """).param("u", professionalUserId).query(UUID.class).optional().orElseThrow(NotFound::resource);
        return list(ctx, true);
    }

    private List<IndependentServiceView> list(UUID contextId, boolean onlyActive) {
        return jdbc.sql("""
                select id, name, description, duration_minutes, price, currency, active from independent_service
                where operating_context_id = :ctx and (active or not :onlyActive) order by name
                """)
                .param("ctx", contextId).param("onlyActive", onlyActive)
                .query((rs, i) -> new IndependentServiceView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getBigDecimal(5), rs.getString(6), rs.getBoolean(7)))
                .list();
    }

    private UUID workspaceOf(UUID owner) {
        return jdbc.sql("select id from operating_context where type = 'INDEPENDENT' and owner_user_id = :u")
                .param("u", owner).query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "INDEPENDENT_WORKSPACE_REQUIRED",
                        "Primero crea tu espacio independiente."));
    }
}
