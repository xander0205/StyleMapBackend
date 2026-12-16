package co.stylemap;

import co.stylemap.billing.application.BillingService;
import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.notifications.application.NotificationService;
import co.stylemap.notifications.application.NotificationWorker;
import co.stylemap.notifications.infrastructure.InMemoryEmailSender;
import co.stylemap.support.Api;
import co.stylemap.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fase 8: outbox -> worker -> canales (in-app, correo, push sin proveedor), preferencias, reintentos y dead-letter,
 * recordatorios; planes con entitlements, cambio de plan con pago simulado e idempotente, ciclo de vida de la
 * suscripcion, anticipos y reembolsos. Reloj controlado: el "ahora" es el proximo lunes 09:00 de Bogota.
 */
@Import({TestcontainersConfiguration.class, NotificationsAndBillingIntegrationTests.ClockConfig.class})
@SpringBootTest(properties = "stylemap.payments.service-deposits-enabled=true") // anticipos: apagados por defecto (ADR-0024)
@ActiveProfiles("test")
@AutoConfigureMockMvc
class NotificationsAndBillingIntegrationTests {

    static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    static final LocalDate MONDAY = LocalDate.now(BOGOTA).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    static final Instant NINE = MONDAY.atTime(9, 0).atZone(BOGOTA).toInstant();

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
    @Autowired NotificationWorker worker;
    @Autowired NotificationService notifications;
    @Autowired BillingService billing;
    @Autowired InMemoryEmailSender mail;
    Api api;

    String owner;
    String bizId;
    String branchId;
    String serviceId;
    String pro;
    String proId;
    String customer;
    String customerEmail;
    String customerId;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(NINE);
        mail.failing(false);
        api = new Api(mvc);
        limiter.reset();
        String tag = UUID.randomUUID().toString().substring(0, 6);
        owner = api.userToken("owner");
        String proEmail = api.newUser("pro");
        pro = api.login(proEmail);
        api.put(pro, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Pro %s\",\"publicProfileEnabled\":true}".formatted(tag)).andExpect(status().isOk());
        proId = Api.json(api.get(pro, "/api/v1/me"), "$.id");
        bizId = api.createBusiness(owner, "Negocio " + tag);
        branchId = api.createBranch(owner, bizId, "Sede " + tag);
        serviceId = Api.id(api.post(owner, "/api/v1/businesses/{id}/services",
                "{\"name\":\"Corte %s\",\"durationMinutes\":30,\"basePrice\":25000}".formatted(tag), bizId)
                .andExpect(status().isCreated()));
        api.put(owner, "/api/v1/branches/{b}/services/{s}", "{}", branchId, serviceId).andExpect(status().isOk());
        api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(proEmail), bizId)
                .andExpect(status().isAccepted());
        String eng = Api.json(api.get(pro, "/api/v1/me/engagements"),
                "$[?(@.businessId == '%s')].engagementId".formatted(bizId)).replaceAll("[\\[\\]\"]", "");
        api.post(pro, "/api/v1/me/engagements/{id}/accept", "", eng).andExpect(status().isNoContent());
        api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, branchId).andExpect(status().isNoContent());
        api.put(owner, "/api/v1/business-professionals/{id}/services/{s}", "{}", eng, serviceId).andExpect(status().isNoContent());
        for (String kind : List.of("work-shifts", "availability-rules")) {
            api.post(owner, "/api/v1/branches/" + branchId + "/" + kind,
                    "{\"professionalUserId\":\"%s\",\"weekday\":1,\"startTime\":\"08:00\",\"endTime\":\"18:00\"}"
                            .formatted(proId)).andExpect(status().isCreated());
        }
        api.put(owner, "/api/v1/branches/{b}/booking-policy",
                "{\"minNoticeMinutes\":0,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}", branchId).andExpect(status().isOk());
        customerEmail = api.newUser("cliente");
        customer = api.login(customerEmail);
        customerId = Api.json(api.get(customer, "/api/v1/me"), "$.id");
        drain(); // lo que dejaron otras pruebas no debe confundir las aserciones de esta
    }

    @AfterEach
    void tearDown() {
        mail.failing(false);
        jdbc.sql("update plan set monthly_price = null where code in ('PRO', 'BUSINESS')").update();
    }

    // ---------------- helpers ----------------

    private void drain() {
        while (worker.processBatch(200) > 0) {
            // procesa todo lo vencido
        }
    }

    private String book(String hhmm) throws Exception {
        return Api.id(api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"],\"professionalUserId\":\"%s\",\"startsAt\":\"%s\"}"
                        .formatted(branchId, serviceId, proId, MONDAY.atTime(LocalTime.parse(hhmm)).atZone(BOGOTA)
                                .toOffsetDateTime())).andExpect(status().isCreated()));
    }

    private long mailsTo(String email, String subjectPart) {
        return mail.sent().stream().filter(m -> m.to().equals(email) && m.subject().contains(subjectPart)).count();
    }

    private String deliveryStatus(String userId, String eventType, String channel) {
        return jdbc.sql("""
                select status || coalesce(':' || skip_reason, '') from notification
                where user_id = cast(:u as uuid) and event_type = :t and channel = :c order by created_at desc limit 1
                """).param("u", userId).param("t", eventType).param("c", channel).query(String.class).optional().orElse("NONE");
    }

    private String platformAdmin() throws Exception {
        String token = api.userToken("plataforma");
        UUID id = UUID.fromString(Api.json(api.get(token, "/api/v1/me"), "$.id"));
        jdbc.sql("insert into user_role_assignment (id, user_id, role_code, scope_type) values (:id, :u, 'PLATFORM_ADMIN', 'PLATFORM')")
                .param("id", UUID.randomUUID()).param("u", id).update();
        return token;
    }

    private void setPrice(String admin, String plan, int price) throws Exception {
        api.put(admin, "/api/v1/platform/plans/{c}", "{\"monthlyPrice\":%d}".formatted(price), plan).andExpect(status().isOk());
    }

    private String upgradeToPro() throws Exception {
        setPrice(platformAdmin(), "PRO", 90000);
        return Api.json(api.postIdem(owner, UUID.randomUUID().toString(), "/api/v1/businesses/{id}/subscription",
                "{\"planCode\":\"PRO\"}", bizId).andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.status").value("APPROVED"))
                .andExpect(jsonPath("$.overview.plan.code").value("PRO")), "$.payment.id");
    }

    // ---------------- notificaciones ----------------

    @Nested
    class Notifications {

        @Test
        void confirmedAppointmentReachesInboxAndEmailExactlyOnce() throws Exception {
            book("10:00");
            drain();
            api.get(customer, "/api/v1/me/notifications").andExpect(status().isOk())
                    .andExpect(jsonPath("$.unread").value(1))
                    .andExpect(jsonPath("$.items[0].title").value("Turno confirmado"))
                    .andExpect(jsonPath("$.items[0].link").value("/cliente"));
            assertThat(mailsTo(customerEmail, "está confirmado")).isEqualTo(1);

            // Reprocesar (o un segundo worker) no duplica nada.
            jdbc.sql("update outbox_event set status = 'PENDING', next_attempt_at = now() - interval '1 minute' where event_type = 'APPOINTMENT_CONFIRMED' and payload->>'appointmentId' in (select a.id::text from appointment a where a.customer_user_id = cast(:c as uuid))")
                    .param("c", customerId).update();
            drain();
            assertThat(mailsTo(customerEmail, "está confirmado")).isEqualTo(1);
            api.get(customer, "/api/v1/me/notifications/unread-count").andExpect(jsonPath("$.unread").value(1));

            // Otra persona no puede tocar la bandeja ajena.
            String id = Api.json(api.get(customer, "/api/v1/me/notifications"), "$.items[0].id");
            api.post(api.userToken("intruso"), "/api/v1/me/notifications/{id}/read", "", id).andExpect(status().isNotFound());
            api.get(customer, "/api/v1/me/notifications?state=UNREAD").andExpect(jsonPath("$.total").value(1));
            api.get(customer, "/api/v1/me/notifications?state=READ").andExpect(jsonPath("$.total").value(0));
            api.post(customer, "/api/v1/me/notifications/{id}/read", "", id).andExpect(status().isNoContent());
            api.get(customer, "/api/v1/me/notifications/unread-count").andExpect(jsonPath("$.unread").value(0));
            // La leída pasa al historial y sale de las nuevas; la paginación respeta el filtro.
            api.get(customer, "/api/v1/me/notifications?state=UNREAD").andExpect(jsonPath("$.total").value(0))
                    .andExpect(jsonPath("$.items", org.hamcrest.Matchers.hasSize(0)));
            api.get(customer, "/api/v1/me/notifications?state=READ&limit=5&offset=0").andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].id").value(id));
            api.get(customer, "/api/v1/me/notifications?state=READ&limit=5&offset=5").andExpect(jsonPath("$.items", org.hamcrest.Matchers.hasSize(0)));
        }

        @Test
        void preferencesSilenceEmailButKeepInAppAndAccountSecurityCannotBeDisabled() throws Exception {
            api.put(customer, "/api/v1/me/notification-preferences",
                    "[{\"category\":\"BOOKING\",\"channel\":\"EMAIL\",\"enabled\":false},{\"category\":\"ACCOUNT\",\"channel\":\"EMAIL\",\"enabled\":false}]")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.category=='BOOKING' && @.channel=='EMAIL')].enabled").value(hasItem(false)))
                    .andExpect(jsonPath("$[?(@.category=='ACCOUNT' && @.channel=='EMAIL')].enabled").value(hasItem(true)));
            String appt = book("10:00");
            api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments/{id}/cancel", "{\"reason\":\"no puedo\"}", appt)
                    .andExpect(status().isOk());
            drain();
            assertThat(deliveryStatus(customerId, "APPOINTMENT_CANCELLED", "IN_APP")).isEqualTo("SENT");
            assertThat(deliveryStatus(customerId, "APPOINTMENT_CANCELLED", "EMAIL")).isEqualTo("SKIPPED:OPTED_OUT");
            assertThat(mailsTo(customerEmail, "cancelado")).isZero();

            // Registro con un correo existente: el aviso de seguridad siempre se envia (anti-enumeracion: la API responde igual).
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/register")
                    .contentType("application/json")
                    .content("{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"X\",\"acceptPrivacyPolicy\":true,\"acceptPilotTerms\":true}".formatted(customerEmail, Api.PASSWORD)));
            drain();
            assertThat(mailsTo(customerEmail, "Intento de registro")).isEqualTo(1);
        }

        @Test
        void providerOutageRetriesWithBackoffThenDeadLetterAndPlatformRequeues() throws Exception {
            mail.failing(true);
            book("10:00");
            drain();
            assertThat(deliveryStatus(customerId, "APPOINTMENT_CONFIRMED", "IN_APP")).isEqualTo("SENT");
            assertThat(deliveryStatus(customerId, "APPOINTMENT_CONFIRMED", "EMAIL")).isEqualTo("FAILED");
            String eventId = jdbc.sql("""
                    select o.id::text from outbox_event o join notification n on n.outbox_event_id = o.id
                    where n.user_id = cast(:u as uuid) and o.event_type = 'APPOINTMENT_CONFIRMED' limit 1
                    """).param("u", customerId).query(String.class).single();
            assertThat(outboxStatus(eventId)).isEqualTo("PENDING:1");

            // Sigue fallando: tras MAX_ATTEMPTS queda en dead-letter.
            for (int i = 0; i < NotificationWorker.MAX_ATTEMPTS; i++) {
                clock.advance(Duration.ofHours(2));
                drain();
            }
            assertThat(outboxStatus(eventId)).isEqualTo("DEAD:" + NotificationWorker.MAX_ATTEMPTS);
            String admin = platformAdmin();
            api.get(admin, "/api/v1/platform/outbox").andExpect(status().isOk())
                    .andExpect(jsonPath("$.dead[*].id").value(hasItem(eventId)));
            api.get(customer, "/api/v1/platform/outbox").andExpect(status().isNotFound());

            // El proveedor vuelve: la plataforma reencola y se envia UNA vez; el in-app no se duplica.
            mail.failing(false);
            api.post(admin, "/api/v1/platform/outbox/{id}/retry", "", eventId).andExpect(status().isNoContent());
            drain();
            assertThat(outboxStatus(eventId)).startsWith("SENT");
            assertThat(mailsTo(customerEmail, "está confirmado")).isEqualTo(1);
            assertThat(jdbc.sql("select count(*) from notification where outbox_event_id = cast(:e as uuid) and channel = 'IN_APP'")
                    .param("e", eventId).query(Integer.class).single()).isEqualTo(1);
        }

        private String outboxStatus(String id) {
            return jdbc.sql("select status || ':' || attempts from outbox_event where id = cast(:id as uuid)").param("id", id)
                    .query(String.class).single();
        }

        @Test
        void reminderIsCreatedOnceAndPushIsNeverFakedWithoutProvider() throws Exception {
            String appt = book("15:00");
            assertThat(notifications.scheduleReminders(Duration.ofHours(24))).isGreaterThanOrEqualTo(1);
            assertThat(notifications.scheduleReminders(Duration.ofHours(24))).isZero();
            drain();
            assertThat(deliveryStatus(customerId, "APPOINTMENT_REMINDER", "IN_APP")).isEqualTo("SENT");
            assertThat(deliveryStatus(customerId, "APPOINTMENT_REMINDER", "EMAIL")).isEqualTo("SENT");
            assertThat(deliveryStatus(customerId, "APPOINTMENT_REMINDER", "PUSH")).isEqualTo("SKIPPED:NO_PROVIDER");
            assertThat(jdbc.sql("select count(*) from outbox_event where event_type = 'APPOINTMENT_REMINDER' and aggregate_id = :a")
                    .param("a", appt).query(Integer.class).single()).isEqualTo(1);
            // La notificacion del cliente no menciona datos de otros contextos del profesional.
            api.get(customer, "/api/v1/me/notifications").andExpect(jsonPath("$.items[0].body").value(org.hamcrest.Matchers.containsString("Sede")));
        }
    }

    // ---------------- planes, pagos y anticipos ----------------

    @Nested
    class Billing {

        @Test
        void freePlanLimitsBranchesAndPaidPlanNeedsAConfiguredPrice() throws Exception {
            api.createBranch(owner, bizId, "Segunda");
            api.post(owner, "/api/v1/businesses/{id}/branches",
                    "{\"name\":\"Tercera\",\"addressLine\":\"x\",\"city\":\"Bogota\",\"queueEnabled\":true}", bizId)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_LIMIT_REACHED"));
            api.get(owner, "/api/v1/businesses/{id}/billing", bizId).andExpect(status().isOk())
                    .andExpect(jsonPath("$.plan.code").value("FREE"))
                    .andExpect(jsonPath("$.usage[?(@.feature=='MAX_BRANCHES')].used").value(hasItem(2)));
            api.get(api.userToken("ajeno"), "/api/v1/businesses/{id}/billing", bizId).andExpect(status().isNotFound());
            api.postIdem(owner, "k1", "/api/v1/businesses/{id}/subscription", "{\"planCode\":\"PRO\"}", bizId)
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("PLAN_PRICE_NOT_SET"));
            // Solo la plataforma configura precios.
            api.put(owner, "/api/v1/platform/plans/PRO", "{\"monthlyPrice\":1}").andExpect(status().isNotFound());
        }

        @Test
        void declinedPaymentKeepsPlanAndApprovedOneIsIdempotent() throws Exception {
            setPrice(platformAdmin(), "PRO", 90000);
            api.postIdem(owner, "decline-1", "/api/v1/businesses/{id}/subscription", "{\"planCode\":\"PRO\",\"simulate\":\"DECLINE\"}", bizId)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.payment.status").value("DECLINED"))
                    .andExpect(jsonPath("$.overview.plan.code").value("FREE"));
            String key = UUID.randomUUID().toString();
            String first = Api.json(api.postIdem(owner, key, "/api/v1/businesses/{id}/subscription", "{\"planCode\":\"PRO\"}", bizId)
                    .andExpect(jsonPath("$.overview.plan.code").value("PRO")), "$.payment.id");
            String again = Api.json(api.postIdem(owner, key, "/api/v1/businesses/{id}/subscription", "{\"planCode\":\"PRO\"}", bizId)
                    .andExpect(status().isOk()), "$.payment.id");
            assertThat(again).isEqualTo(first);
            assertThat(jdbc.sql("select count(*) from payment where business_id = cast(:b as uuid) and status = 'APPROVED'")
                    .param("b", bizId).query(Integer.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("select count(*) from subscription_history h join subscription s on s.id = h.subscription_id where s.business_id = cast(:b as uuid)")
                    .param("b", bizId).query(Integer.class).single()).isEqualTo(1);
            api.createBranch(owner, bizId, "Segunda");
            api.createBranch(owner, bizId, "Tercera"); // el plan PRO permite mas sedes
            drain();
            api.get(owner, "/api/v1/me/notifications").andExpect(jsonPath("$.items[*].title").value(hasItem("Plan actualizado")))
                    .andExpect(jsonPath("$.items[*].title").value(hasItem("Pago aprobado")));
        }

        @Test
        void unpaidPlanGoesToGraceAndThenBackToFreeWithoutLosingData() throws Exception {
            upgradeToPro();
            api.createBranch(owner, bizId, "Segunda");
            api.createBranch(owner, bizId, "Tercera");
            clock.advance(Duration.ofDays(32));
            billing.runLifecycle();
            api.get(owner, "/api/v1/businesses/{id}/billing", bizId)
                    .andExpect(jsonPath("$.status").value("GRACE")).andExpect(jsonPath("$.plan.code").value("PRO"));
            clock.advance(Duration.ofDays(8));
            billing.runLifecycle();
            api.get(owner, "/api/v1/businesses/{id}/billing", bizId)
                    .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.plan.code").value("FREE"))
                    .andExpect(jsonPath("$.usage[?(@.feature=='MAX_BRANCHES')].exceeded").value(hasItem(true)))
                    .andExpect(jsonPath("$.history[0].reason").value("GRACE_EXPIRED"));
            // Las sedes siguen ahi; solo no se pueden crear mas.
            assertThat(jdbc.sql("select count(*) from branch where business_id = cast(:b as uuid)").param("b", bizId)
                    .query(Integer.class).single()).isEqualTo(3);
            api.post(owner, "/api/v1/businesses/{id}/branches", "{\"name\":\"Cuarta\",\"addressLine\":\"x\",\"city\":\"y\",\"queueEnabled\":true}", bizId)
                    .andExpect(status().isConflict());
            drain();
            api.get(owner, "/api/v1/me/notifications").andExpect(jsonPath("$.items[*].title").value(hasItem("Tu plan venció")))
                    .andExpect(jsonPath("$.items[*].title").value(hasItem("Pasaste al plan Gratis")));
        }

        @Test
        void depositsNeedPlanArePaidOnceAndRefundedAutomaticallyOnCancellation() throws Exception {
            api.put(owner, "/api/v1/branches/{b}/deposit-policy", "{\"depositPercent\":30}", branchId)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLAN_FEATURE_NOT_INCLUDED"));
            upgradeToPro();
            api.put(owner, "/api/v1/branches/{b}/deposit-policy", "{\"depositPercent\":30}", branchId).andExpect(status().isOk());
            String appt = book("11:00");
            api.get(customer, "/api/v1/me/pending-deposits").andExpect(jsonPath("$[0].appointmentId").value(appt))
                    .andExpect(jsonPath("$[0].amount").value(7500.0));

            api.postIdem(api.userToken("otro"), "x", "/api/v1/appointments/{id}/deposit", "{}", appt).andExpect(status().isNotFound());
            api.postIdem(customer, null, "/api/v1/appointments/{id}/deposit", "{}", appt).andExpect(status().isBadRequest());
            String key = UUID.randomUUID().toString();
            String pay = Api.id(api.postIdem(customer, key, "/api/v1/appointments/{id}/deposit", "{}", appt)
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("APPROVED"))
                    .andExpect(jsonPath("$.provider").value("mock")));
            assertThat(Api.id(api.postIdem(customer, key, "/api/v1/appointments/{id}/deposit", "{}", appt))).isEqualTo(pay);
            api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments/{id}/deposit", "{}", appt)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEPOSIT_ALREADY_PAID"));
            api.get(customer, "/api/v1/me/pending-deposits").andExpect(jsonPath("$[*].appointmentId").value(not(hasItem(appt))));

            api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments/{id}/cancel", "{\"reason\":\"viaje\"}", appt)
                    .andExpect(status().isOk());
            drain();
            drain(); // el reembolso genera su propio evento
            api.get(owner, "/api/v1/businesses/{id}/billing", bizId)
                    .andExpect(jsonPath("$.payments[?(@.id=='%s')].status".formatted(pay)).value(hasItem("REFUNDED")));
            api.get(customer, "/api/v1/payments/{id}/refunds", pay).andExpect(jsonPath("$[0].amount").value(7500.0));
            assertThat(mailsTo(customerEmail, "Reembolso")).isEqualTo(1);
            // Reprocesar la cancelacion no reembolsa dos veces.
            jdbc.sql("update outbox_event set status = 'PENDING', next_attempt_at = now() - interval '1 minute' where event_type = 'APPOINTMENT_CANCELLED' and aggregate_id = :a")
                    .param("a", appt).update();
            drain();
            assertThat(jdbc.sql("select count(*) from refund where payment_id = cast(:p as uuid)").param("p", pay)
                    .query(Integer.class).single()).isEqualTo(1);
        }

        @Test
        void businessRefundsPartiallyWithIdempotencyAndOnlyItsOwnPayments() throws Exception {
            upgradeToPro();
            api.put(owner, "/api/v1/branches/{b}/deposit-policy", "{\"depositPercent\":50}", branchId).andExpect(status().isOk());
            String appt = book("12:00");
            String pay = Api.id(api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments/{id}/deposit", "{}", appt));
            String key = UUID.randomUUID().toString();
            String body = "{\"amount\":5000,\"reason\":\"Cortesia\"}";
            api.postIdem(api.userToken("ajeno"), key, "/api/v1/payments/{id}/refunds", body, pay).andExpect(status().isNotFound());
            String r1 = Api.id(api.postIdem(owner, key, "/api/v1/payments/{id}/refunds", body, pay).andExpect(status().isCreated()));
            assertThat(Api.id(api.postIdem(owner, key, "/api/v1/payments/{id}/refunds", body, pay))).isEqualTo(r1);
            api.postIdem(owner, UUID.randomUUID().toString(), "/api/v1/payments/{id}/refunds", "{\"amount\":999999,\"reason\":\"x\"}", pay)
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("INVALID_REFUND_AMOUNT"));
            api.get(customer, "/api/v1/me/payments").andExpect(jsonPath("$[?(@.id=='%s')].status".formatted(pay)).value(hasItem("PARTIALLY_REFUNDED")))
                    .andExpect(jsonPath("$[?(@.id=='%s')].refundedAmount".formatted(pay)).value(hasItem(5000.0)));
        }
    }
}
