package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.payments.application.PaymentService;
import co.stylemap.support.Api;
import co.stylemap.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ajuste de la Fase 8: planes para negocios (Free, Basic, Pro, Enterprise) y para profesionales (Free, Basic, Pro)
 * con suscripciones independientes, y pago por PSE (asincrono: banco simulado en local).
 */
@Import({TestcontainersConfiguration.class, PlansAndPseIntegrationTests.ClockConfig.class})
@SpringBootTest(properties = "stylemap.payments.service-deposits-enabled=true") // anticipos: apagados por defecto (ADR-0024)
@ActiveProfiles("test")
@AutoConfigureMockMvc
class PlansAndPseIntegrationTests {

    static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    static final LocalDate MONDAY = LocalDate.now(BOGOTA).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    static final Instant NINE = MONDAY.atTime(9, 0).atZone(BOGOTA).toInstant();
    static final String PSE = "\"method\":\"PSE\",\"pse\":{\"bankCode\":\"SIM-BANCOLOMBIA\",\"personType\":\"NATURAL\","
            + "\"documentType\":\"CC\",\"documentNumber\":\"1020304050\"}";

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NINE);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired JdbcClient jdbc;
    @Autowired MutableClock clock;
    @Autowired PaymentService payments;
    Api api;

    String owner;
    String bizId;
    String pro;
    String proId;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(NINE);
        api = new Api(mvc);
        limiter.reset();
        String tag = UUID.randomUUID().toString().substring(0, 6);
        owner = api.userToken("owner");
        bizId = api.createBusiness(owner, "Negocio " + tag);
        String branch = api.createBranch(owner, bizId, "Sede " + tag);
        String proEmail = api.newUser("pro");
        pro = api.login(proEmail);
        api.put(pro, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Pro %s\",\"publicProfileEnabled\":true}".formatted(tag)).andExpect(status().isOk());
        proId = Api.json(api.get(pro, "/api/v1/me"), "$.id");
        api.post(pro, "/api/v1/me/independent-workspace", "{\"displayName\":\"Pro a domicilio\"}").andExpect(status().isCreated());
        // Vinculado al negocio: ocupa un cupo del negocio, sin tocar su propio plan.
        api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(proEmail), bizId)
                .andExpect(status().isAccepted());
        String eng = Api.json(api.get(pro, "/api/v1/me/engagements"),
                "$[?(@.businessId == '%s')].engagementId".formatted(bizId)).replaceAll("[\\[\\]\"]", "");
        api.post(pro, "/api/v1/me/engagements/{id}/accept", "", eng).andExpect(status().isNoContent());
        api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, branch).andExpect(status().isNoContent());
        String admin = platformAdmin();
        for (String[] p : new String[][] {{"BASIC", "49900"}, {"PRO", "89900"}, {"PRO_BASIC", "19900"}, {"PRO_PLUS", "34900"}}) {
            api.put(admin, "/api/v1/platform/plans/{c}", "{\"monthlyPrice\":%s}".formatted(p[1]), p[0]).andExpect(status().isOk());
        }
    }

    @AfterEach
    void tearDown() {
        jdbc.sql("update plan set monthly_price = null where code in ('BASIC', 'PRO', 'BUSINESS', 'PRO_BASIC', 'PRO_PLUS')").update();
    }

    private String platformAdmin() throws Exception {
        String token = api.userToken("plataforma");
        UUID id = UUID.fromString(Api.json(api.get(token, "/api/v1/me"), "$.id"));
        jdbc.sql("insert into user_role_assignment (id, user_id, role_code, scope_type) values (:id, :u, 'PLATFORM_ADMIN', 'PLATFORM')")
                .param("id", UUID.randomUUID()).param("u", id).update();
        return token;
    }

    private void independentService(int n) throws Exception {
        api.post(pro, "/api/v1/me/independent-workspace/services",
                "{\"name\":\"Servicio %d\",\"durationMinutes\":30,\"price\":40000}".formatted(n)).andExpect(status().isCreated());
    }

    @Test
    void professionalPlanIsIndependentFromTheBusinessPlanAndPaidByPse() throws Exception {
        for (int i = 1; i <= 5; i++) {
            independentService(i);
        }
        api.post(pro, "/api/v1/me/independent-workspace/services", "{\"name\":\"Sexto\",\"durationMinutes\":30,\"price\":1}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_LIMIT_REACHED"));
        // Un plan de negocio no se puede comprar como profesional.
        api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/me/professional-subscription", "{\"planCode\":\"PRO\"}")
                .andExpect(status().isNotFound());

        String key = UUID.randomUUID().toString();
        String body = "{\"planCode\":\"PRO_BASIC\",%s}".formatted(PSE);
        String paymentId = Api.json(api.postIdem(pro, key, "/api/v1/me/professional-subscription", body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.status").value("PENDING"))
                .andExpect(jsonPath("$.payment.pseBankName").value("Bancolombia"))
                .andExpect(jsonPath("$.overview.plan.code").value("PRO_FREE")), "$.payment.id");
        assertThat(Api.json(api.postIdem(pro, key, "/api/v1/me/professional-subscription", body), "$.payment.id"))
                .isEqualTo(paymentId);
        // Nadie mas puede responder por el pagador en el banco simulado.
        api.post(owner, "/api/v1/payments/{id}/simulated-bank", "{\"approve\":true}", paymentId).andExpect(status().isNotFound());
        api.post(pro, "/api/v1/payments/{id}/simulated-bank", "{\"approve\":true}", paymentId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        api.post(pro, "/api/v1/payments/{id}/simulated-bank", "{\"approve\":false}", paymentId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));

        api.get(pro, "/api/v1/me/professional-billing").andExpect(jsonPath("$.plan.code").value("PRO_BASIC"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.usage[?(@.feature == 'MAX_INDEPENDENT_SERVICES')].limit").value(15));
        independentService(6);
        // El negocio sigue en su plan y cuenta al profesional en su cupo.
        api.get(owner, "/api/v1/businesses/{id}/billing", bizId).andExpect(jsonPath("$.plan.code").value("FREE"))
                .andExpect(jsonPath("$.usage[?(@.feature == 'MAX_PROFESSIONALS')].used").value(1))
                .andExpect(jsonPath("$.payments", hasSize(0)));
        api.get(owner, "/api/v1/payments/{id}", paymentId).andExpect(status().isNotFound());
    }

    @Test
    void pseDeclinedOrExpiredLeavesThePlanAsItWas() throws Exception {
        api.postIdem(owner, UUID.randomUUID().toString(), "/api/v1/businesses/{id}/subscription",
                        "{\"planCode\":\"BASIC\",\"method\":\"PSE\",\"pse\":{\"bankCode\":\"NO-EXISTE\",\"personType\":\"NATURAL\","
                                + "\"documentType\":\"CC\",\"documentNumber\":\"1020304050\"}}", bizId)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("PSE_BANK_INVALID"));

        String declined = Api.json(api.postIdem(owner, UUID.randomUUID().toString(), "/api/v1/businesses/{id}/subscription",
                "{\"planCode\":\"BASIC\",%s}".formatted(PSE), bizId).andExpect(status().isOk()), "$.payment.id");
        api.post(owner, "/api/v1/payments/{id}/simulated-bank", "{\"approve\":false}", declined)
                .andExpect(jsonPath("$.status").value("DECLINED"));
        api.get(owner, "/api/v1/businesses/{id}/billing", bizId).andExpect(jsonPath("$.plan.code").value("FREE"));

        String pending = Api.json(api.postIdem(owner, UUID.randomUUID().toString(), "/api/v1/businesses/{id}/subscription",
                "{\"planCode\":\"PRO\",%s}".formatted(PSE), bizId).andExpect(status().isOk()), "$.payment.id");
        api.postIdem(owner, UUID.randomUUID().toString(), "/api/v1/businesses/{id}/subscription",
                        "{\"planCode\":\"PRO\",%s}".formatted(PSE), bizId)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));
        clock.advance(Duration.ofMinutes(31));
        assertThat(payments.expirePending(Duration.ofMinutes(30))).isGreaterThanOrEqualTo(1);
        api.get(owner, "/api/v1/payments/{id}", pending).andExpect(jsonPath("$.status").value("EXPIRED"));
        // Una confirmacion tardia del banco ya no cambia nada.
        api.post(owner, "/api/v1/payments/{id}/simulated-bank", "{\"approve\":true}", pending)
                .andExpect(jsonPath("$.status").value("EXPIRED"));
        api.get(owner, "/api/v1/businesses/{id}/billing", bizId).andExpect(jsonPath("$.plan.code").value("FREE"));
    }

    @Test
    void independentDepositsFollowTheProfessionalPlanAndOnlyTheProfessionalRefunds() throws Exception {
        api.put(pro, "/api/v1/me/independent-workspace/deposit-policy", "{\"depositPercent\":30}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_FEATURE_NOT_INCLUDED"));
        api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/me/professional-subscription", "{\"planCode\":\"PRO_BASIC\"}")
                .andExpect(jsonPath("$.payment.status").value("APPROVED"))
                .andExpect(jsonPath("$.overview.plan.code").value("PRO_BASIC"));
        api.put(pro, "/api/v1/me/independent-workspace/deposit-policy", "{\"depositPercent\":30}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.includedInPlan").value(true));

        String service = Api.id(api.post(pro, "/api/v1/me/independent-workspace/services",
                "{\"name\":\"Corte a domicilio\",\"durationMinutes\":30,\"price\":40000}").andExpect(status().isCreated()));
        api.post(pro, "/api/v1/me/independent-workspace/availability-rules",
                "{\"weekday\":1,\"startTime\":\"08:00\",\"endTime\":\"18:00\"}").andExpect(status().isCreated());
        String customer = api.userToken("cliente");
        String appt = Api.id(api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"independentProfessionalUserId\":\"%s\",\"serviceIds\":[\"%s\"],\"startsAt\":\"%s\"}"
                        .formatted(proId, service, MONDAY.atTime(LocalTime.of(14, 0)).atZone(BOGOTA).toOffsetDateTime()))
                .andExpect(status().isCreated()));
        api.get(customer, "/api/v1/me/pending-deposits").andExpect(jsonPath("$[0].amount").value(12000));

        String payment = Api.json(api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments/{id}/deposit",
                "{%s}".formatted(PSE), appt).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING")), "$.id");
        api.get(customer, "/api/v1/me/pending-deposits").andExpect(jsonPath("$[0].pendingPaymentId").value(payment));
        api.post(customer, "/api/v1/payments/{id}/simulated-bank", "{\"approve\":true}", payment)
                .andExpect(jsonPath("$.status").value("APPROVED"));
        api.get(customer, "/api/v1/me/pending-deposits").andExpect(jsonPath("$", hasSize(0)));
        api.get(pro, "/api/v1/me/independent-workspace/payments").andExpect(jsonPath("$[0].id").value(payment));

        api.postIdem(owner, UUID.randomUUID().toString(), "/api/v1/payments/{id}/refunds",
                "{\"amount\":5000,\"reason\":\"x\"}", payment).andExpect(status().isNotFound());
        api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/payments/{id}/refunds",
                "{\"amount\":5000,\"reason\":\"Ajuste\"}", payment).andExpect(status().isCreated());
        api.get(customer, "/api/v1/payments/{id}", payment).andExpect(jsonPath("$.status").value("PARTIALLY_REFUNDED"));
    }

    @Test
    void platformConfiguresPlansPerAudienceAndProPlanFeaturesTheProfile() throws Exception {
        api.get(owner, "/api/v1/public/plans?audience=PROFESSIONAL").andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].code").value("PRO_FREE"));
        api.get(owner, "/api/v1/public/plans?audience=BUSINESS").andExpect(jsonPath("$[*].code").value(
                org.hamcrest.Matchers.contains("FREE", "BASIC", "PRO", "BUSINESS")));
        String admin = platformAdmin();
        api.put(admin, "/api/v1/platform/plans/PRO_BASIC", "{\"monthlyPrice\":19900,\"features\":{\"MAX_BRANCHES\":{\"enabled\":true,\"limit\":3}}}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("FEATURE_NOT_FOR_AUDIENCE"));
        api.put(admin, "/api/v1/platform/plans/PRO_BASIC",
                        "{\"monthlyPrice\":19900,\"features\":{\"FEATURED_PROFILE\":{\"enabled\":false},\"MAX_PORTFOLIO_ITEMS\":{\"enabled\":true,\"limit\":20}}}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.features[?(@.feature == 'MAX_PORTFOLIO_ITEMS')].limit").value(20))
                .andExpect(jsonPath("$.features[?(@.feature == 'MAX_BRANCHES')]", hasSize(0)));
        api.get(admin, "/api/v1/platform/subscriptions")
                .andExpect(jsonPath("$[?(@.businessId == '%s')].audience".formatted(proId)).value("PROFESSIONAL"));

        api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/me/professional-subscription", "{\"planCode\":\"PRO_PLUS\"}")
                .andExpect(jsonPath("$.overview.plan.code").value("PRO_PLUS"));
        api.get(owner, "/api/v1/public/search/professionals?size=50")
                .andExpect(jsonPath("$.items[0].featured").value(true))
                .andExpect(jsonPath("$.items[0].userId").value(proId));
    }
}
