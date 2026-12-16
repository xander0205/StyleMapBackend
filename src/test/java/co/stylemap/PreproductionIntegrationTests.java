package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.notifications.application.NotificationWorker;
import co.stylemap.support.Api;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fase 11 (preproductivo): autorizacion de datos (Habeas Data), pagos PSE con Wompi y push con Expo. Wompi y Expo se
 * simulan con un servidor HTTP local que responde como sus APIs (no se contacta ningun servicio externo).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "stylemap.payments.provider=wompi",
        "stylemap.payments.wompi.public-key=pub_test_fake",
        "stylemap.payments.wompi.private-key=prv_test_fake",
        "stylemap.payments.wompi.integrity-secret=test_integrity_fake",
        "stylemap.payments.wompi.events-secret=test_events_fake",
        "stylemap.payments.wompi.poll-interval=PT0.01S",
        "stylemap.public-web-url=https://stylemap.example.test",
        "stylemap.push.provider=expo"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class PreproductionIntegrationTests {

    static final String INTEGRITY = "test_integrity_fake";
    static final String EVENTS = "test_events_fake";
    static final HttpServer FAKE = start();
    static final List<String> transactionsCreated = new CopyOnWriteArrayList<>();
    static final List<String> pushRequests = new CopyOnWriteArrayList<>();
    static final Map<String, String> txStatus = new ConcurrentHashMap<>();
    static final Map<String, Long> txAmount = new ConcurrentHashMap<>();
    static final AtomicInteger seq = new AtomicInteger();

    @DynamicPropertySource
    static void urls(DynamicPropertyRegistry r) {
        String base = "http://127.0.0.1:" + FAKE.getAddress().getPort();
        r.add("stylemap.payments.wompi.base-url", () -> base + "/v1");
        r.add("stylemap.push.expo.url", () -> base + "/--/api/v2/push/send");
    }

    @AfterAll
    static void stop() {
        FAKE.stop(0);
    }

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired JdbcClient jdbc;
    @Autowired NotificationWorker worker;
    @Autowired co.stylemap.payments.application.PaymentService payments;
    Api api;

    @BeforeEach
    void setUp() throws Exception {
        api = new Api(mvc);
        limiter.reset();
        String admin = platformAdmin();
        api.put(admin, "/api/v1/platform/plans/{c}", "{\"monthlyPrice\":19900}", "PRO_BASIC").andExpect(status().isOk());
    }

    @AfterEach
    void tearDown() {
        jdbc.sql("update plan set monthly_price = null where code in ('BASIC', 'PRO', 'BUSINESS', 'PRO_BASIC', 'PRO_PLUS')").update();
    }

    // ------------------------------------------------------------------ Habeas Data

    @Test
    void registrationRequiresDataConsentAndKeepsProofOfIt() throws Exception {
        String email = "habeas-" + UUID.randomUUID().toString().substring(0, 8) + "@test.local";
        String base = "{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"Habeas\"".formatted(email, Api.PASSWORD);
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(base + "}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PRIVACY_CONSENT_REQUIRED"));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(base + ",\"acceptPrivacyPolicy\":false}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PRIVACY_CONSENT_REQUIRED"));
        assertThat(jdbc.sql("select count(*) from user_account where email = :e").param("e", email).query(Integer.class).single())
                .isZero();
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).header("X-Client-Type", "mobile")
                .content(base + ",\"acceptPrivacyPolicy\":true,\"acceptPilotTerms\":true}")).andExpect(status().isAccepted());
        Map<String, Object> row = jdbc.sql("""
                select c.policy_version, c.channel, c.ip from user_data_consent c join user_account a on a.id = c.user_id
                where a.email = :e and c.document = 'PRIVACY'
                """).param("e", email).query().singleRow();
        assertThat(row.get("policy_version")).isEqualTo("2026-12-14");
        assertThat(row.get("channel")).isEqualTo("MOBILE");
        assertThat(row.get("ip")).isNotNull();

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/public/legal"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.policyVersion").value("2026-12-14"));
        String token = api.login(email);
        api.get(token, "/api/v1/me/privacy-consent").andExpect(jsonPath("$.upToDate").value(true));

        // Cuenta anterior a la Fase 11: sin autorizacion, no se bloquea y puede aceptarla despues.
        jdbc.sql("delete from user_data_consent where user_id = (select id from user_account where email = :e)").param("e", email).update();
        api.get(token, "/api/v1/me").andExpect(status().isOk());
        api.get(token, "/api/v1/me/privacy-consent").andExpect(jsonPath("$.upToDate").value(false));
        api.post(token, "/api/v1/me/privacy-consent", "{\"accept\":false}").andExpect(status().isBadRequest());
        api.post(token, "/api/v1/me/privacy-consent", "{\"accept\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.upToDate").value(true)).andExpect(jsonPath("$.channel").value("WEB"));
    }


    @Test
    void pilotTermsAreAcceptedApartAndOlderAccountsMustAcceptThem() throws Exception {
        String email = "piloto-" + UUID.randomUUID().toString().substring(0, 8) + "@test.local";
        String base = "{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"Piloto\",\"acceptPrivacyPolicy\":true".formatted(email, Api.PASSWORD);
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(base + "}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PILOT_TERMS_REQUIRED"));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(base + ",\"acceptPilotTerms\":false}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PILOT_TERMS_REQUIRED"));
        assertThat(jdbc.sql("select count(*) from user_account where email = :e").param("e", email).query(Integer.class).single())
                .isZero();
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(base + ",\"acceptPilotTerms\":true}")).andExpect(status().isAccepted());
        Map<String, Object> row = jdbc.sql("""
                select c.policy_version, c.channel from user_data_consent c join user_account a on a.id = c.user_id
                where a.email = :e and c.document = 'PILOT_TERMS'
                """).param("e", email).query().singleRow();
        assertThat(row.get("policy_version")).isEqualTo("2026-12-16");
        assertThat(row.get("channel")).isEqualTo("WEB");

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/public/legal"))
                .andExpect(jsonPath("$.pilot.enabled").value(true))
                .andExpect(jsonPath("$.pilot.termsVersion").value("2026-12-16"))
                .andExpect(jsonPath("$.pilot.startDate").value("2026-12-16"))
                .andExpect(jsonPath("$.pilot.endDate").value("2027-02-14"));
        String token = api.login(email);
        api.get(token, "/api/v1/me/legal-consents").andExpect(jsonPath("$.allUpToDate").value(true))
                .andExpect(jsonPath("$.pilotTerms.upToDate").value(true));

        // Cuenta anterior al piloto: tiene la politica de datos pero no los terminos del piloto.
        jdbc.sql("delete from user_data_consent where document = 'PILOT_TERMS' and user_id = (select id from user_account where email = :e)")
                .param("e", email).update();
        api.get(token, "/api/v1/me/legal-consents").andExpect(jsonPath("$.allUpToDate").value(false))
                .andExpect(jsonPath("$.privacy.upToDate").value(true)).andExpect(jsonPath("$.pilotTerms.upToDate").value(false));
        api.post(token, "/api/v1/me/legal-consents", "{\"acceptPilotTerms\":false}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PILOT_TERMS_REQUIRED"));
        api.post(token, "/api/v1/me/legal-consents", "{\"acceptPilotTerms\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.allUpToDate").value(true));
        // Sin nada pendiente no se duplican filas.
        api.post(token, "/api/v1/me/legal-consents", "{}").andExpect(status().isOk());
        assertThat(jdbc.sql("""
                select count(*) from user_data_consent c join user_account a on a.id = c.user_id where a.email = :e
                """).param("e", email).query(Integer.class).single()).isEqualTo(2);
    }
    // ------------------------------------------------------------------ Wompi PSE

    @Test
    void wompiPseChargesThePlanAndTheSignedEventAppliesItOnce() throws Exception {
        String pro = professional();
        String proId = Api.json(api.get(pro, "/api/v1/me"), "$.id");
        api.get(pro, "/api/v1/payments/pse/banks").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].code").value("1")).andExpect(jsonPath("$[0].name").value("Banco que aprueba"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/public/payments/info"))
                .andExpect(jsonPath("$.provider").value("wompi")).andExpect(jsonPath("$.sandbox").value(false))
                .andExpect(jsonPath("$.simulatedBank").value(false)).andExpect(jsonPath("$.termsRequired").value(true))
                .andExpect(jsonPath("$.termsUrl").value("https://wompi.test/terminos.pdf"))
                .andExpect(jsonPath("$.phoneRequired").value(true));

        // Sin aceptar los terminos de la pasarela, o sin celular, no se crea nada en Wompi.
        api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/me/professional-subscription", plan(false, "3001234567"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("PROVIDER_TERMS_REQUIRED"));
        api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/me/professional-subscription", plan(true, null))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("PSE_PHONE_REQUIRED"));
        assertThat(transactionsCreated).isEmpty();

        String key = UUID.randomUUID().toString();
        var res = api.postIdem(pro, key, "/api/v1/me/professional-subscription", plan(true, "300 123 4567"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.payment.status").value("PENDING"))
                .andExpect(jsonPath("$.payment.provider").value("wompi"))
                .andExpect(jsonPath("$.payment.pseBankName").value("Banco que aprueba"));
        String paymentId = Api.json(res, "$.payment.id");
        String txId = Api.json(res, "$.payment.providerRef");
        assertThat(Api.json(res, "$.payment.redirectUrl")).isEqualTo("https://banco.test/pse/" + txId);
        // Reintento con la misma clave: el mismo pago, sin una segunda transaccion en Wompi.
        assertThat(Api.json(api.postIdem(pro, key, "/api/v1/me/professional-subscription", plan(true, "3001234567")), "$.payment.id"))
                .isEqualTo(paymentId);
        assertThat(transactionsCreated).hasSize(1);

        String sent = transactionsCreated.getFirst();
        assertThat((Integer) JsonPath.read(sent, "$.amount_in_cents")).isEqualTo(1990000);
        assertThat((String) JsonPath.read(sent, "$.reference")).isEqualTo(paymentId);
        assertThat((String) JsonPath.read(sent, "$.signature")).isEqualTo(sha256(paymentId + "1990000COP" + INTEGRITY));
        assertThat((String) JsonPath.read(sent, "$.acceptance_token")).isEqualTo("tok_terms");
        assertThat((String) JsonPath.read(sent, "$.accept_personal_auth")).isEqualTo("tok_personal");
        assertThat((String) JsonPath.read(sent, "$.redirect_url"))
                .isEqualTo("https://stylemap.example.test/pagos/resultado/" + paymentId);
        assertThat((Integer) JsonPath.read(sent, "$.payment_method.user_type")).isZero();
        assertThat((String) JsonPath.read(sent, "$.payment_method.financial_institution_code")).isEqualTo("1");
        assertThat((String) JsonPath.read(sent, "$.customer_data.phone_number")).isEqualTo("573001234567");
        assertThat(((String) JsonPath.read(sent, "$.payment_method.payment_description")).length()).isLessThanOrEqualTo(30);

        // Push: la persona activa push de pagos y registra dos telefonos (uno ya no existe en Expo).
        jdbc.sql("insert into notification_preference (user_id, category, channel, enabled) values (:u, 'BILLING', 'PUSH', true)")
                .param("u", UUID.fromString(proId)).update();
        api.post(pro, "/api/v1/me/push-tokens", "{\"token\":\"no-es-un-token\",\"platform\":\"ANDROID\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("PUSH_TOKEN_INVALID"));
        api.post(pro, "/api/v1/me/push-tokens", "{\"token\":\"ExponentPushToken[telefonoActivo123]\",\"platform\":\"android\"}")
                .andExpect(status().isNoContent());
        api.post(pro, "/api/v1/me/push-tokens", "{\"token\":\"ExponentPushToken[telefonoGone12345]\",\"platform\":\"ANDROID\"}")
                .andExpect(status().isNoContent());

        // Evento con firma invalida: se rechaza y no cambia nada.
        String approved = event(txId, "APPROVED", 1990000, EVENTS);
        mvc.perform(post("/api/v1/payments/webhooks/wompi").contentType(MediaType.APPLICATION_JSON)
                .content(event(txId, "APPROVED", 1990000, "otro-secreto"))).andExpect(status().isBadRequest());
        api.get(pro, "/api/v1/payments/{id}", paymentId).andExpect(jsonPath("$.status").value("PENDING"));
        // Evento valido (sin sesion): aprueba y aplica el plan; repetido no hace nada mas.
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/v1/payments/webhooks/wompi").contentType(MediaType.APPLICATION_JSON).content(approved))
                    .andExpect(status().isOk());
        }
        api.get(pro, "/api/v1/payments/{id}", paymentId).andExpect(jsonPath("$.status").value("APPROVED"));
        api.get(pro, "/api/v1/me/professional-billing").andExpect(jsonPath("$.plan.code").value("PRO_BASIC"));
        assertThat(jdbc.sql("select count(*) from subscription_history where payment_id = :p")
                .param("p", UUID.fromString(paymentId)).query(Integer.class).single()).isEqualTo(1);

        while (worker.processBatch(50) == 50) {
            // vaciar el outbox
        }
        assertThat(pushRequests).anySatisfy(b -> assertThat(b).contains("ExponentPushToken[telefonoActivo123]"));
        assertThat(jdbc.sql("select token from device_push_token where user_id = :u").param("u", UUID.fromString(proId))
                .query(String.class).list()).containsExactly("ExponentPushToken[telefonoActivo123]");
        assertThat(jdbc.sql("""
                select status from notification where user_id = :u and channel = 'PUSH' and event_type = 'PAYMENT_APPROVED'
                """).param("u", UUID.fromString(proId)).query(String.class).single()).isEqualTo("SENT");

        // Cerrar sesion en el telefono quita su token.
        api.delete(pro, "/api/v1/me/push-tokens?token={t}", "ExponentPushToken[telefonoActivo123]").andExpect(status().isNoContent());
        assertThat(jdbc.sql("select count(*) from device_push_token where user_id = :u").param("u", UUID.fromString(proId))
                .query(Integer.class).single()).isZero();
    }

    @Test
    void returningFromTheBankChecksTheStatusWithWompiAndAWrongAmountIsNeverApproved() throws Exception {
        String pro = professional();
        String paymentId = Api.json(api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/me/professional-subscription",
                plan(true, "3001234567")).andExpect(status().isOk()), "$.payment.id");
        String txId = Api.json(api.get(pro, "/api/v1/payments/{id}", paymentId), "$.providerRef");

        // Un evento valido pero con otro valor no aprueba el pago.
        mvc.perform(post("/api/v1/payments/webhooks/wompi").contentType(MediaType.APPLICATION_JSON)
                .content(event(txId, "APPROVED", 100, EVENTS))).andExpect(status().isOk());
        api.get(pro, "/api/v1/payments/{id}", paymentId).andExpect(jsonPath("$.status").value("PENDING"));

        // Sin webhook: al volver del banco la web consulta y Wompi ya lo tiene rechazado.
        api.post(pro, "/api/v1/payments/{id}/check", "", paymentId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
        txStatus.put(txId, "DECLINED");
        api.post(pro, "/api/v1/payments/{id}/check", "", paymentId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.failureReason").value("Transacción rechazada por el banco"));
        // Otra persona no puede consultar ese pago.
        String other = api.userToken("otro");
        api.post(other, "/api/v1/payments/{id}/check", "", paymentId).andExpect(status().isNotFound());
        api.get(pro, "/api/v1/me/professional-billing").andExpect(jsonPath("$.plan.code").value("PRO_FREE"));
    }

    @Test
    void anEventThatArrivesBeforeThePaymentIsSavedIsRecoveredByTheReconciliationJob() throws Exception {
        String pro = professional();
        String paymentId = Api.json(api.postIdem(pro, UUID.randomUUID().toString(), "/api/v1/me/professional-subscription",
                plan(true, "3001234567")).andExpect(status().isOk()), "$.payment.id");
        String txId = Api.json(api.get(pro, "/api/v1/payments/{id}", paymentId), "$.providerRef");

        // El evento de Wompi se perdio (llego antes de guardar el pago) y el pagador no volvio a la pagina de resultado.
        txStatus.put(txId, "APPROVED");
        api.get(pro, "/api/v1/payments/{id}", paymentId).andExpect(jsonPath("$.status").value("PENDING"));

        // Los pagos mas recientes que la edad minima no se consultan todavia.
        assertThat(payments.reconcilePending(java.time.Duration.ofHours(1), java.time.Duration.ofHours(2))).isZero();
        api.get(pro, "/api/v1/payments/{id}", paymentId).andExpect(jsonPath("$.status").value("PENDING"));

        assertThat(payments.reconcilePending(java.time.Duration.ZERO, java.time.Duration.ofHours(1))).isGreaterThanOrEqualTo(1);
        api.get(pro, "/api/v1/payments/{id}", paymentId).andExpect(jsonPath("$.status").value("APPROVED"));
        api.get(pro, "/api/v1/me/professional-billing").andExpect(jsonPath("$.plan.code").value("PRO_BASIC"));
        // Idempotente: una segunda pasada no cambia nada.
        assertThat(payments.reconcilePending(java.time.Duration.ZERO, java.time.Duration.ofHours(1))).isZero();
    }

    // ------------------------------------------------------------------ apoyo

    private String professional() throws Exception {
        String pro = api.userToken("pro");
        api.put(pro, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Pro %s\",\"publicProfileEnabled\":true}".formatted(UUID.randomUUID().toString().substring(0, 6)))
                .andExpect(status().isOk());
        return pro;
    }

    private static String plan(boolean acceptTerms, String phone) {
        return """
                {"planCode":"PRO_BASIC","method":"PSE","pse":{"bankCode":"1","personType":"NATURAL","documentType":"CC",
                 "documentNumber":"1020304050","acceptProviderTerms":%s,"phone":%s}}
                """.formatted(acceptTerms, phone == null ? "null" : "\"" + phone + "\"");
    }

    private String platformAdmin() throws Exception {
        String token = api.userToken("plataforma");
        UUID id = UUID.fromString(Api.json(api.get(token, "/api/v1/me"), "$.id"));
        jdbc.sql("insert into user_role_assignment (id, user_id, role_code, scope_type) values (:id, :u, 'PLATFORM_ADMIN', 'PLATFORM')")
                .param("id", UUID.randomUUID()).param("u", id).update();
        return token;
    }

    /** Evento transaction.updated como lo envia Wompi, con su checksum. */
    private static String event(String txId, String status, long cents, String secret) {
        long ts = 1765000000L;
        String checksum = sha256(txId + status + cents + ts + secret);
        return """
                {"event":"transaction.updated","data":{"transaction":{"id":"%s","status":"%s","amount_in_cents":%d,
                 "reference":"x","currency":"COP","payment_method_type":"PSE"}},"environment":"test",
                 "signature":{"properties":["transaction.id","transaction.status","transaction.amount_in_cents"],"checksum":"%s"},
                 "timestamp":%d,"sent_at":"2026-12-14T21:00:00.000Z"}
                """.formatted(txId, status, cents, checksum.toUpperCase(), ts);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Servidor HTTP local que imita las respuestas de Wompi (sandbox) y de Expo Push. */
    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/v1/pse/financial_institutions", ex -> {
                if (!"Bearer pub_test_fake".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    reply(ex, 401, "{}");
                    return;
                }
                reply(ex, 200, """
                        {"data":[{"financial_institution_code":"0","financial_institution_name":"A continuación seleccione su banco"},
                         {"financial_institution_code":"1","financial_institution_name":"Banco que aprueba"},
                         {"financial_institution_code":"2","financial_institution_name":"Banco que rechaza"}]}
                        """);
            });
            s.createContext("/v1/merchants/info", ex -> reply(ex, 200, """
                    {"data":{"presigned_acceptance":{"acceptance_token":"tok_terms","permalink":"https://wompi.test/terminos.pdf","type":"END_USER_POLICY"},
                     "presigned_personal_data_auth":{"acceptance_token":"tok_personal","permalink":"https://wompi.test/datos.pdf","type":"PERSONAL_DATA_AUTH"}}}
                    """));
            s.createContext("/v1/transactions", ex -> {
                if (!"Bearer prv_test_fake".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    reply(ex, 404, "{}");
                    return;
                }
                if ("POST".equals(ex.getRequestMethod())) {
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    transactionsCreated.add(body);
                    String id = "15113-" + seq.incrementAndGet();
                    txStatus.put(id, "PENDING");
                    txAmount.put(id, ((Number) JsonPath.read(body, "$.amount_in_cents")).longValue());
                    reply(ex, 201, "{\"data\":{\"id\":\"%s\",\"status\":\"PENDING\"}}".formatted(id));
                    return;
                }
                String id = ex.getRequestURI().getPath().substring("/v1/transactions/".length());
                String st = txStatus.getOrDefault(id, "PENDING");
                reply(ex, 200, """
                        {"data":{"id":"%s","status":"%s","status_message":%s,"amount_in_cents":%d,
                         "payment_method":{"type":"PSE","extra":{"async_payment_url":"https://banco.test/pse/%s"}}}}
                        """.formatted(id, st, "DECLINED".equals(st) ? "\"Transacción rechazada por el banco\"" : "null",
                        txAmount.getOrDefault(id, 0L), id));
            });
            s.createContext("/--/api/v2/push/send", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                pushRequests.add(body);
                List<String> to = JsonPath.read(body, "$[*].to");
                StringBuilder data = new StringBuilder();
                for (String t : to) {
                    data.append(data.isEmpty() ? "" : ",").append(t.contains("Gone")
                            ? "{\"status\":\"error\",\"message\":\"no registrado\",\"details\":{\"error\":\"DeviceNotRegistered\"}}"
                            : "{\"status\":\"ok\",\"id\":\"ticket-" + UUID.randomUUID() + "\"}");
                }
                reply(ex, 200, "{\"data\":[" + data + "]}");
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void reply(HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(code, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
