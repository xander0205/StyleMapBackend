package co.stylemap.billing.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import co.stylemap.billing.application.Feature.Audience;

/**
 * Autoridad de entitlements: el plan vigente de un negocio decide funciones y limites. El frontend solo los refleja.
 * Los limites se aplican al CREAR (nunca se borran datos que ya excedan un plan menor). El limite de reservas
 * mensuales es informativo: el cliente nunca queda sin reservar por el plan del negocio (funcion esencial gratuita).
 */
@Service
public class Entitlements {

    public record Usage(int branches, int professionals, int monthlyAppointments) {
        public int of(Feature f) {
            return switch (f) {
                case MAX_BRANCHES -> branches;
                case MAX_PROFESSIONALS -> professionals;
                case MAX_MONTHLY_APPOINTMENTS -> monthlyAppointments;
                default -> 0;
            };
        }
    }

    public record ProfessionalUsage(int independentServices, int portfolioItems) {
        public int of(Feature f) {
            return switch (f) {
                case MAX_INDEPENDENT_SERVICES -> independentServices;
                case MAX_PORTFOLIO_ITEMS -> portfolioItems;
                default -> 0;
            };
        }
    }

    /** enabled + limit (null = ilimitado). */
    public record Grant(boolean enabled, Integer limit) {
    }

    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");

    private final JdbcClient jdbc;
    private final Clock clock;

    public Entitlements(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Plan vigente del negocio: el de su suscripcion (activa o en gracia) o el plan por defecto de negocios. */
    public String planOf(UUID businessId) {
        return jdbc.sql("select plan_code from subscription where business_id = :b and status in ('ACTIVE', 'GRACE')")
                .param("b", businessId).query(String.class).optional()
                .orElseGet(() -> defaultPlan(Audience.BUSINESS));
    }

    /**
     * Plan vigente del profesional (rige SOLO su espacio independiente y su perfil). Es independiente de los planes
     * de los negocios donde trabaja: ni los altera ni se ve alterado por ellos.
     */
    public String planOfProfessional(UUID userId) {
        return jdbc.sql("select plan_code from subscription where professional_user_id = :u and status in ('ACTIVE', 'GRACE')")
                .param("u", userId).query(String.class).optional()
                .orElseGet(() -> defaultPlan(Audience.PROFESSIONAL));
    }

    public String defaultPlan(Audience audience) {
        return jdbc.sql("select code from plan where is_default and audience = :a").param("a", audience.name())
                .query(String.class).single();
    }

    public Audience audienceOf(String planCode) {
        return Audience.valueOf(jdbc.sql("select audience from plan where code = :c").param("c", planCode)
                .query(String.class).single());
    }

    /** Funciones del plan, solo las de su publico (una funcion sin fila en plan_feature = no incluida). */
    public Map<Feature, Grant> grants(String planCode) {
        Audience audience = audienceOf(planCode);
        Map<Feature, Grant> out = new LinkedHashMap<>();
        for (Feature f : Feature.forAudience(audience)) {
            out.put(f, new Grant(false, 0));
        }
        jdbc.sql("select feature, enabled, limit_value from plan_feature where plan_code = :p").param("p", planCode)
                .query((rs, n) -> {
                    try {
                        Feature f = Feature.valueOf(rs.getString(1));
                        if (f.appliesTo(audience)) {
                            out.put(f, new Grant(rs.getBoolean(2), (Integer) rs.getObject(3)));
                        }
                    } catch (IllegalArgumentException ignored) {
                        // funcion configurada en BD que esta version no conoce
                    }
                    return null;
                }).list();
        return out;
    }

    public boolean enabled(UUID businessId, Feature feature) {
        return businessId == null || grants(planOf(businessId)).getOrDefault(feature, new Grant(false, 0)).enabled();
    }

    public boolean professionalEnabled(UUID userId, Feature feature) {
        return grants(planOfProfessional(userId)).getOrDefault(feature, new Grant(false, 0)).enabled();
    }

    public void requireProfessionalFeature(UUID userId, Feature feature) {
        if (!professionalEnabled(userId, feature)) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_FEATURE_NOT_INCLUDED",
                    "Tu plan no incluye " + feature.label() + ". Puedes cambiar de plan en Profesional > Mi plan.");
        }
    }

    /** Cupo del plan del PROFESIONAL para una creacion mas en su espacio independiente o perfil. */
    public void requireProfessionalCapacity(UUID userId, Feature feature) {
        String plan = planOfProfessional(userId);
        Grant g = grants(plan).getOrDefault(feature, new Grant(false, 0));
        int used = professionalUsage(userId).of(feature);
        if (!g.enabled() || (g.limit() != null && used >= g.limit())) {
            String planName = jdbc.sql("select name from plan where code = :p").param("p", plan).query(String.class).single();
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_LIMIT_REACHED",
                    "El plan " + planName + " permite hasta " + (g.limit() == null ? 0 : g.limit()) + " " + feature.label()
                            + ". Cambia de plan en Profesional > Mi plan.");
        }
    }

    public ProfessionalUsage professionalUsage(UUID userId) {
        return jdbc.sql("""
                select (select count(*) from independent_service s join operating_context c on c.id = s.operating_context_id
                         where c.owner_user_id = :u and c.type = 'INDEPENDENT' and s.active),
                       (select count(*) from professional_portfolio_item where user_id = :u)
                """).param("u", userId).query((rs, n) -> new ProfessionalUsage(rs.getInt(1), rs.getInt(2))).single();
    }

    public void requireFeature(UUID businessId, Feature feature) {
        if (!enabled(businessId, feature)) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_FEATURE_NOT_INCLUDED",
                    "Tu plan no incluye " + feature.label() + ". Puedes cambiar de plan en Negocio > Plan y facturación.");
        }
    }

    /** Exige cupo para UNA creacion mas del recurso limitado. */
    public void requireCapacity(UUID businessId, Feature feature) {
        String plan = planOf(businessId);
        Grant g = grants(plan).getOrDefault(feature, new Grant(false, 0));
        int used = usage(businessId).of(feature);
        if (!g.enabled() || (g.limit() != null && used >= g.limit())) {
            String planName = jdbc.sql("select name from plan where code = :p").param("p", plan).query(String.class).single();
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_LIMIT_REACHED",
                    "El plan " + planName + " permite hasta " + (g.limit() == null ? 0 : g.limit()) + " " + feature.label()
                            + ". Cambia de plan en Negocio > Plan y facturación.");
        }
    }

    public Usage usage(UUID businessId) {
        LocalDate today = LocalDate.now(clock.withZone(BOGOTA));
        var monthStart = today.withDayOfMonth(1).atStartOfDay(BOGOTA).toOffsetDateTime();
        return jdbc.sql("""
                select (select count(*) from branch where business_id = :b and status = 'ACTIVE'),
                       (select count(*) from business_professional where business_id = :b and status in ('INVITED', 'ACTIVE')),
                       (select count(*) from appointment a join branch s on s.id = a.branch_id
                         where s.business_id = :b and a.created_at >= :from and a.status not in ('HELD', 'EXPIRED'))
                """).param("b", businessId).param("from", monthStart)
                .query((rs, n) -> new Usage(rs.getInt(1), rs.getInt(2), rs.getInt(3))).single();
    }
}
