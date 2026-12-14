package co.stylemap.billing.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.billing.application.Entitlements.Grant;
import co.stylemap.billing.application.Feature.Audience;
import co.stylemap.payments.application.PaymentService.PaymentApproved;
import co.stylemap.payments.application.PaymentService.PayWith;
import org.springframework.context.event.EventListener;
import co.stylemap.billing.application.Entitlements.Usage;
import co.stylemap.notifications.application.Outbox;
import co.stylemap.payments.application.PaymentService;
import co.stylemap.payments.application.PaymentService.ChargeOrder;
import co.stylemap.payments.application.PaymentService.PaymentView;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Planes (configurables por la plataforma), suscripcion de cada negocio y su ciclo de vida:
 * ACTIVE -> (vence) GRACE por {@link #GRACE} -> (no renueva) vuelve al plan por defecto. Nunca se borran datos.
 */
@Service
public class BillingService {

    public static final Duration GRACE = Duration.ofDays(7);
    private static final ResourceScope PLATFORM = new ResourceScope(null, null, null, null);

    public record FeatureGrant(String feature, String label, boolean enabled, Integer limit) {
    }

    public record PlanView(String code, String name, String description, BigDecimal monthlyPrice, String currency,
            boolean isDefault, boolean active, boolean purchasable, List<FeatureGrant> features, String audience) {
    }

    public record UsageLine(String feature, String label, int used, Integer limit, boolean exceeded) {
    }

    public record Overview(UUID businessId, String businessName, PlanView plan, String status, OffsetDateTime periodEnd,
            OffsetDateTime graceUntil, List<UsageLine> usage, List<PaymentView> payments, List<HistoryLine> history) {
    }

    public record HistoryLine(String fromPlan, String toPlan, String toStatus, String reason, OffsetDateTime occurredAt) {
    }

    public record ChangeResult(Overview overview, PaymentView payment) {
    }

    public record PlanUpdate(String name, String description, BigDecimal monthlyPrice, Boolean active,
            Map<String, FeatureValue> features) {
    }

    public record FeatureValue(boolean enabled, Integer limit) {
    }

    /** businessId/businessName: el negocio, o el profesional (audience PROFESSIONAL; businessId = su usuario). */
    public record SubscriptionLine(UUID businessId, String businessName, String plan, String status,
            OffsetDateTime periodEnd, OffsetDateTime graceUntil, String audience) {
    }

    /** Quien tiene la suscripcion: un negocio o un profesional (cada uno la suya, sin mezclarse). */
    private record Subject(Audience audience, UUID business, UUID tenant, UUID professional, String name) {
        String column() {
            return audience == Audience.BUSINESS ? "business_id" : "professional_user_id";
        }

        UUID key() {
            return audience == Audience.BUSINESS ? business : professional;
        }
    }

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final Entitlements entitlements;
    private final PaymentService payments;
    private final Outbox outbox;
    private final Clock clock;

    private final co.stylemap.professionals.application.ManagedProfiles managed;

    public BillingService(JdbcClient jdbc, AccessPolicy access, AuditService audit, Entitlements entitlements,
            PaymentService payments, Outbox outbox, Clock clock,
            co.stylemap.professionals.application.ManagedProfiles managed) {
        this.managed = managed;
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.entitlements = entitlements;
        this.payments = payments;
        this.outbox = outbox;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ planes

    @Transactional(readOnly = true)
    public List<PlanView> publicPlans() {
        return plans(true, null);
    }

    @Transactional(readOnly = true)
    public List<PlanView> publicPlans(String audience) {
        return plans(true, audience == null || audience.isBlank() ? null : Audience.valueOf(audience.trim().toUpperCase(java.util.Locale.ROOT)));
    }

    private List<PlanView> plans(boolean onlyActive, Audience audience) {
        return jdbc.sql("select code from plan where (not :only or active) and (cast(:aud as varchar) is null or audience = cast(:aud as varchar)) "
                        + "order by audience, sort_order, code")
                .param("only", onlyActive).param("aud", audience == null ? null : audience.name())
                .query(String.class).list().stream().map(this::plan).toList();
    }

    private PlanView plan(String code) {
        Map<Feature, Grant> grants = entitlements.grants(code);
        List<FeatureGrant> features = new ArrayList<>();
        grants.forEach((f, g) -> {
            if (!f.isServicePayment() || payments.serviceDepositsEnabled()) {
                features.add(new FeatureGrant(f.name(), f.label(), g.enabled(), g.limit()));
            }
        });
        return jdbc.sql("select code, name, description, monthly_price, currency, is_default, active, audience from plan where code = :c")
                .param("c", code).query((rs, n) -> {
                    BigDecimal price = rs.getBigDecimal(4);
                    return new PlanView(rs.getString(1), rs.getString(2), rs.getString(3), price, rs.getString(5),
                            rs.getBoolean(6), rs.getBoolean(7), rs.getBoolean(7) && price != null, features, rs.getString(8));
                }).optional().orElseThrow(NotFound::resource);
    }

    @Transactional(readOnly = true)
    public List<PlanView> adminPlans(UUID actor) {
        access.require(actor, Permission.PLATFORM_ADMIN, PLATFORM, "plan", "*");
        return plans(false, null);
    }

    @Transactional
    public PlanView updatePlan(UUID actor, String code, PlanUpdate u) {
        access.require(actor, Permission.PLATFORM_ADMIN, PLATFORM, "plan", code);
        PlanView before = plan(code);
        if (u.monthlyPrice() != null && u.monthlyPrice().signum() < 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PRICE", "El precio no puede ser negativo.");
        }
        if (before.isDefault() && Boolean.FALSE.equals(u.active())) {
            throw new ApiException(HttpStatus.CONFLICT, "DEFAULT_PLAN_REQUIRED", "El plan por defecto no se puede desactivar.");
        }
        if (before.isDefault() && u.monthlyPrice() != null && u.monthlyPrice().signum() > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "DEFAULT_PLAN_IS_FREE", "El plan por defecto debe ser gratis.");
        }
        jdbc.sql("""
                update plan set name = coalesce(:name, name), description = coalesce(:d, description), monthly_price = :price,
                    active = coalesce(:active, active), updated_at = now() where code = :c
                """).param("name", blankToNull(u.name())).param("d", blankToNull(u.description()))
                .param("price", before.isDefault() ? BigDecimal.ZERO : u.monthlyPrice()).param("active", u.active())
                .param("c", code).update();
        if (u.features() != null) {
            u.features().forEach((name, v) -> {
                Feature f;
                try {
                    f = Feature.valueOf(name);
                } catch (IllegalArgumentException e) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNKNOWN_FEATURE", "Función desconocida: " + name);
                }
                if (!f.appliesTo(Audience.valueOf(before.audience()))) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "FEATURE_NOT_FOR_AUDIENCE",
                            "La función " + f.label() + " no aplica a este tipo de plan.");
                }
                if (v.limit() != null && v.limit() < 0) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_LIMIT", "Los límites no pueden ser negativos.");
                }
                jdbc.sql("""
                        insert into plan_feature (plan_code, feature, enabled, limit_value) values (:c, :f, :e, :l)
                        on conflict (plan_code, feature) do update set enabled = excluded.enabled, limit_value = excluded.limit_value
                        """).param("c", code).param("f", f.name()).param("e", v.enabled()).param("l", v.limit()).update();
            });
        }
        PlanView after = plan(code);
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("monthlyPrice", after.monthlyPrice() == null ? "sin precio" : after.monthlyPrice().toPlainString());
        state.put("active", after.active());
        state.put("features", after.features().stream().map(f -> f.feature() + "=" + (f.enabled() ? (f.limit() == null ? "ilimitado" : f.limit()) : "no")).toList());
        audit.record(new Entry(actor, "PLAN_UPDATED", "plan", code, null, null, Outcome.SUCCESS, null, state));
        return after;
    }

    @Transactional(readOnly = true)
    public List<SubscriptionLine> subscriptions(UUID actor) {
        access.require(actor, Permission.PLATFORM_ADMIN, PLATFORM, "subscription", "*");
        return jdbc.sql("""
                select * from (
                  select b.id, b.name, coalesce(s.plan_code, (select code from plan where is_default and audience = 'BUSINESS')) as plan,
                         coalesce(s.status, 'ACTIVE') as status, s.current_period_end, s.grace_until, 'BUSINESS' as audience
                  from business b left join subscription s on s.business_id = b.id
                  union all
                  select pp.user_id, pp.display_name,
                         coalesce(s.plan_code, (select code from plan where is_default and audience = 'PROFESSIONAL')),
                         coalesce(s.status, 'ACTIVE'), s.current_period_end, s.grace_until, 'PROFESSIONAL'
                  from professional_profile pp left join subscription s on s.professional_user_id = pp.user_id
                ) x order by audience, name limit 1000
                """).query((rs, n) -> new SubscriptionLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getObject(5, OffsetDateTime.class), rs.getObject(6, OffsetDateTime.class),
                rs.getString(7))).list();
    }

    // ------------------------------------------------------------------ suscripcion (negocio o profesional)

    @Transactional(readOnly = true)
    public Overview overview(UUID actor, UUID businessId) {
        Biz biz = business(businessId);
        access.require(actor, Permission.BUSINESS_READ, ResourceScope.business(biz.tenant(), businessId), "business", businessId);
        return overview(subjectOf(biz), actor);
    }

    /** Plan del profesional: rige solo su espacio independiente y su perfil, nunca los negocios donde trabaja. */
    @Transactional(readOnly = true)
    public Overview professionalOverview(UUID actor) {
        return overview(professional(actor), actor);
    }

    private Overview overview(Subject sub, UUID actor) {
        String planCode = currentPlan(sub);
        PlanView plan = plan(planCode);
        List<UsageLine> lines = new ArrayList<>();
        for (FeatureGrant f : plan.features()) {
            Feature feature = Feature.valueOf(f.feature());
            if (feature.isLimit()) {
                int used = sub.audience() == Audience.BUSINESS ? entitlements.usage(sub.business()).of(feature)
                        : entitlements.professionalUsage(sub.professional()).of(feature);
                lines.add(new UsageLine(f.feature(), f.label(), used, f.limit(), f.limit() != null && used > f.limit()));
            }
        }
        var row = jdbc.sql("select id, status, current_period_end, grace_until from subscription where " + sub.column() + " = :k")
                .param("k", sub.key()).query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, OffsetDateTime.class), rs.getObject(4, OffsetDateTime.class)}).optional();
        List<HistoryLine> history = row.map(s -> jdbc.sql("""
                select from_plan, to_plan, to_status, reason, occurred_at from subscription_history
                where subscription_id = :s order by occurred_at desc limit 20
                """).param("s", s[0]).query((rs, n) -> new HistoryLine(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getObject(5, OffsetDateTime.class))).list()).orElse(List.of());
        List<PaymentView> pays = sub.audience() == Audience.BUSINESS ? payments.forBusiness(actor, sub.business())
                : payments.mine(actor).stream().filter(p -> "SUBSCRIPTION".equals(p.purpose())).toList();
        return new Overview(sub.audience() == Audience.BUSINESS ? sub.business() : null, sub.name(), plan,
                row.map(s -> (String) s[1]).orElse("ACTIVE"), row.map(s -> (OffsetDateTime) s[2]).orElse(null),
                row.map(s -> (OffsetDateTime) s[3]).orElse(null), lines, pays, history);
    }

    @Transactional
    public ChangeResult changePlan(UUID actor, UUID businessId, String planCode, String idempotencyKey, String simulate) {
        return changePlan(actor, businessId, planCode, idempotencyKey, PayWith.card(simulate));
    }

    /**
     * Cambiar o renovar el plan del negocio. Plan gratis: inmediato. Plan pago: cobra por la pasarela (idempotente);
     * tarjeta simulada aplica al instante si se aprueba; PSE aplica cuando el banco confirma. Rechazo: no cambia nada.
     */
    @Transactional
    public ChangeResult changePlan(UUID actor, UUID businessId, String planCode, String idempotencyKey, PayWith with) {
        Biz biz = business(businessId);
        access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(biz.tenant(), businessId), "business", businessId);
        return change(subjectOf(biz), actor, planCode, idempotencyKey, with, "/negocio");
    }

    /** Cambiar o renovar el plan propio del profesional (no toca a ningun negocio). */
    @Transactional
    public ChangeResult changeProfessionalPlan(UUID actor, String planCode, String idempotencyKey, PayWith with) {
        managed.requireSelfManaged(actor);
        return change(professional(actor), actor, planCode, idempotencyKey, with, "/profesional");
    }

    private ChangeResult change(Subject sub, UUID actor, String planCode, String idempotencyKey, PayWith with, String returnPath) {
        PlanView target = plan(planCode);
        if (!target.active() || !target.audience().equals(sub.audience().name())) {
            throw NotFound.resource();
        }
        if (target.monthlyPrice() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PLAN_PRICE_NOT_SET",
                    "Este plan todavía no tiene precio definido por la plataforma.");
        }
        String current = currentPlan(sub);
        String status = jdbc.sql("select status from subscription where " + sub.column() + " = :k").param("k", sub.key())
                .query(String.class).optional().orElse("ACTIVE");
        UUID subId = ensureSubscription(sub, current);
        if (target.monthlyPrice().signum() == 0) {
            if (current.equals(planCode) && "ACTIVE".equals(status)) {
                throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ON_PLAN", "Ya tienes ese plan.");
            }
            switchTo(subId, sub, current, status, planCode, null, null, actor, "CHANGED_BY_" + sub.audience().name());
            return new ChangeResult(overview(sub, actor), null);
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Falta el encabezado Idempotency-Key.");
        }
        Boolean pending = jdbc.sql("""
                select exists(select 1 from payment where reference_id = :s and purpose = 'SUBSCRIPTION' and status = 'PENDING'
                              and idempotency_key <> :k)
                """).param("s", subId).param("k", idempotencyKey).query(Boolean.class).single();
        if (pending) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_IN_PROGRESS",
                    "Ya hay un pago PSE de plan en curso. Termínalo en tu banco o espera a que venza.");
        }
        // El evento PaymentApproved (inmediato o al confirmar PSE) aplica el plan en onPaymentApproved.
        PaymentView payment = payments.charge(new ChargeOrder(sub.tenant(), sub.business(), null, actor, "SUBSCRIPTION", subId,
                planCode, "Plan " + target.name() + " (1 mes) " + sub.name(), target.monthlyPrice(), target.currency(),
                idempotencyKey, with, returnPath));
        return new ChangeResult(overview(sub, actor), payment);
    }

    /** Aplica el plan pagado (idempotente por pago). Corre en la transaccion que aprueba el pago. */
    @EventListener
    public void onPaymentApproved(PaymentApproved e) {
        if (!"SUBSCRIPTION".equals(e.purpose())) {
            return;
        }
        boolean applied = jdbc.sql("select exists(select 1 from subscription_history where payment_id = :p)")
                .param("p", e.paymentId()).query(Boolean.class).single();
        if (applied) {
            return;
        }
        record S(UUID business, UUID tenant, UUID professional, String plan, String status, OffsetDateTime end) {
        }
        S s = jdbc.sql("""
                select business_id, tenant_id, professional_user_id, plan_code, status, current_period_end
                from subscription where id = :id for update
                """).param("id", e.referenceId()).query((rs, n) -> new S(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getObject(6, OffsetDateTime.class))).single();
        Subject sub = s.business() != null ? subjectOf(business(s.business())) : professionalSubject(s.professional());
        String toPlan = e.itemCode() == null ? s.plan() : e.itemCode();
        boolean renewal = s.plan().equals(toPlan) && "ACTIVE".equals(s.status());
        OffsetDateTime now = now();
        OffsetDateTime base = renewal && s.end() != null && s.end().isAfter(now) ? s.end() : now;
        switchTo(e.referenceId(), sub, s.plan(), s.status(), toPlan, base.plusMonths(1), e.paymentId(), e.payer(),
                renewal ? "RENEWED" : "CHANGED_BY_" + sub.audience().name());
    }

    private String currentPlan(Subject sub) {
        return sub.audience() == Audience.BUSINESS ? entitlements.planOf(sub.business())
                : entitlements.planOfProfessional(sub.professional());
    }

    private UUID ensureSubscription(Subject sub, String planCode) {
        String find = "select id from subscription where " + sub.column() + " = :k";
        return jdbc.sql(find).param("k", sub.key()).query(UUID.class).optional()
                .orElseGet(() -> {
                    jdbc.sql("""
                            insert into subscription (id, tenant_id, business_id, professional_user_id, plan_code, status,
                                                      current_period_start)
                            values (:id, :t, :b, :pro, :p, 'ACTIVE', :now) on conflict do nothing
                            """).param("id", UUID.randomUUID()).param("t", sub.tenant()).param("b", sub.business())
                            .param("pro", sub.professional()).param("p", planCode).param("now", now()).update();
                    return jdbc.sql(find).param("k", sub.key()).query(UUID.class).single();
                });
    }

    private void switchTo(UUID subId, Subject sub, String fromPlan, String fromStatus, String toPlan, OffsetDateTime periodEnd,
            UUID paymentId, UUID actor, String reason) {
        jdbc.sql("""
                update subscription set plan_code = :p, status = 'ACTIVE', current_period_start = :now,
                    current_period_end = :end, grace_until = null, updated_at = :now, version = version + 1 where id = :id
                """).param("p", toPlan).param("now", now()).param("end", periodEnd).param("id", subId).update();
        history(subId, fromPlan, toPlan, fromStatus, "ACTIVE", reason, paymentId, actor);
        audit.record(new Entry(actor, "SUBSCRIPTION_CHANGED", "subscription", subId, sub.tenant(), null, Outcome.SUCCESS, reason,
                Map.of("from", fromPlan, "to", toPlan, "audience", sub.audience().name())));
        outbox.publish("subscription", subId, "SUBSCRIPTION_CHANGED", sub.tenant(), "subscription.changed:" + subId + ":" + now().toInstant().toEpochMilli() + ":" + toPlan,
                Map.of("plan", toPlan));
    }

    private void history(UUID subId, String fromPlan, String toPlan, String fromStatus, String toStatus, String reason,
            UUID paymentId, UUID actor) {
        jdbc.sql("""
                insert into subscription_history (subscription_id, from_plan, to_plan, from_status, to_status, reason, payment_id,
                                                  actor_user_id, occurred_at)
                values (:s, :fp, :tp, :fs, :ts, :r, :pay, :a, :now)
                """).param("s", subId).param("fp", fromPlan).param("tp", toPlan).param("fs", fromStatus).param("ts", toStatus)
                .param("r", reason).param("pay", paymentId).param("a", actor).param("now", now()).update();
    }

    /**
     * Ciclo de vida (lo corre un job programado; idempotente). Vencidos -> GRACE; gracia vencida -> plan por defecto.
     * Devuelve cuantas suscripciones cambio.
     */
    @Transactional
    public int runLifecycle() {
        OffsetDateTime now = now();
        int changed = 0;
        record Sub(UUID id, UUID tenant, String plan, OffsetDateTime end) {
        }
        List<Sub> expired = jdbc.sql("""
                select id, tenant_id, plan_code, current_period_end from subscription
                where status = 'ACTIVE' and current_period_end is not null and current_period_end <= :now for update skip locked
                """).param("now", now).query((rs, n) -> new Sub(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getObject(4, OffsetDateTime.class))).list();
        for (Sub s : expired) {
            OffsetDateTime until = s.end().plus(GRACE);
            jdbc.sql("update subscription set status = 'GRACE', grace_until = :g, updated_at = :now, version = version + 1 where id = :id")
                    .param("g", until).param("now", now).param("id", s.id()).update();
            history(s.id(), s.plan(), s.plan(), "ACTIVE", "GRACE", "PERIOD_ENDED", null, null);
            outbox.publish("subscription", s.id(), "SUBSCRIPTION_GRACE", s.tenant(), "subscription.grace:" + s.id() + ":" + s.end(),
                    Map.of("plan", s.plan()));
            changed++;
        }
        List<Sub> lapsed = jdbc.sql("""
                select id, tenant_id, plan_code, grace_until from subscription
                where status = 'GRACE' and grace_until <= :now for update skip locked
                """).param("now", now).query((rs, n) -> new Sub(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getObject(4, OffsetDateTime.class))).list();
        for (Sub s : lapsed) {
            String defaultPlan = entitlements.defaultPlan(entitlements.audienceOf(s.plan()));
            jdbc.sql("""
                    update subscription set plan_code = :p, status = 'ACTIVE', current_period_start = :now, current_period_end = null,
                        grace_until = null, updated_at = :now, version = version + 1 where id = :id
                    """).param("p", defaultPlan).param("now", now).param("id", s.id()).update();
            history(s.id(), s.plan(), defaultPlan, "GRACE", "ACTIVE", "GRACE_EXPIRED", null, null);
            outbox.publish("subscription", s.id(), "SUBSCRIPTION_DOWNGRADED", s.tenant(), "subscription.downgraded:" + s.id() + ":" + s.end(),
                    Map.of("plan", s.plan()));
            changed++;
        }
        return changed;
    }

    // ------------------------------------------------------------------ helpers

    private record Biz(UUID id, UUID tenant, String name) {
    }

    private Subject subjectOf(Biz b) {
        return new Subject(Audience.BUSINESS, b.id(), b.tenant(), null, b.name());
    }

    /** El profesional necesita su perfil profesional para tener plan propio. */
    private Subject professional(UUID userId) {
        return professionalSubject(userId);
    }

    private Subject professionalSubject(UUID userId) {
        String name = jdbc.sql("select display_name from professional_profile where user_id = :u").param("u", userId)
                .query(String.class).optional().orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                        "PROFESSIONAL_PROFILE_REQUIRED", "Primero crea tu perfil profesional."));
        return new Subject(Audience.PROFESSIONAL, null, null, userId, name);
    }

    private Biz business(UUID id) {
        return jdbc.sql("select id, tenant_id, name from business where id = :id").param("id", id)
                .query((rs, n) -> new Biz(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)))
                .optional().orElseThrow(NotFound::resource);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
