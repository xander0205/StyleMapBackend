package co.stylemap.payments.infrastructure;

import co.stylemap.payments.application.PaymentGateway;
import co.stylemap.shared.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Adaptador de Wompi (Colombia) para PSE. Se activa con PAYMENTS_PROVIDER=wompi; sandbox o produccion segun
 * WOMPI_BASE_URL y las llaves (pub_test_/prv_test_ en sandbox). Referencia: docs.wompi.co.
 * <ul>
 *   <li>Bancos: GET /pse/financial_institutions (llave publica).</li>
 *   <li>Tokens de aceptacion: GET /merchants/info (cabecera x-merchant-public-key); el pagador acepta el reglamento y la
 *   autorizacion de datos de Wompi en la pantalla de pago antes de enviarlos.</li>
 *   <li>Transaccion: POST /transactions (llave privada) con firma de integridad
 *   SHA256(referencia + monto en centavos + moneda + secreto de integridad). Luego GET /transactions/{id} hasta que
 *   aparezca payment_method.extra.async_payment_url (la pagina del banco).</li>
 *   <li>Eventos: transaction.updated con checksum SHA256(valores de signature.properties + timestamp + secreto de
 *   eventos), validado en {@link #parseEvent}.</li>
 * </ul>
 * Los secretos solo llegan por variables de entorno y nunca se registran en logs.
 */
@Component
@ConditionalOnProperty(name = "stylemap.payments.provider", havingValue = "wompi")
public class WompiPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(WompiPaymentGateway.class);
    private static final Duration BANKS_TTL = Duration.ofHours(1);
    private static final Duration TOKENS_TTL = Duration.ofMinutes(20);
    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");

    private final RestClient http;
    private final JsonMapper json;
    private final Clock clock;
    private final String baseUrl;
    private final String publicKey;
    private final String privateKey;
    private final String integritySecret;
    private final String eventsSecret;
    private final String publicWebUrl;
    private final Duration pollInterval;
    private final int pollAttempts;

    private volatile List<PseBank> banks = List.of();
    private volatile Instant banksAt = Instant.EPOCH;
    private volatile Merchant merchant;
    private volatile Instant merchantAt = Instant.EPOCH;

    private record Merchant(String acceptanceToken, String termsUrl, String personalDataToken, String personalDataUrl) {
    }

    public WompiPaymentGateway(JsonMapper json, Clock clock,
            @Value("${stylemap.payments.wompi.base-url:https://sandbox.wompi.co/v1}") String baseUrl,
            @Value("${stylemap.payments.wompi.public-key:}") String publicKey,
            @Value("${stylemap.payments.wompi.private-key:}") String privateKey,
            @Value("${stylemap.payments.wompi.integrity-secret:}") String integritySecret,
            @Value("${stylemap.payments.wompi.events-secret:}") String eventsSecret,
            @Value("${stylemap.public-web-url:http://localhost:4280}") String publicWebUrl,
            @Value("${stylemap.payments.wompi.poll-interval:PT0.7S}") Duration pollInterval,
            @Value("${stylemap.payments.wompi.poll-attempts:12}") int pollAttempts) {
        List<String> missing = new ArrayList<>();
        if (publicKey.isBlank()) missing.add("WOMPI_PUBLIC_KEY");
        if (privateKey.isBlank()) missing.add("WOMPI_PRIVATE_KEY");
        if (integritySecret.isBlank()) missing.add("WOMPI_INTEGRITY_SECRET");
        if (eventsSecret.isBlank()) missing.add("WOMPI_EVENTS_SECRET");
        if (!missing.isEmpty()) {
            throw new IllegalStateException("PAYMENTS_PROVIDER=wompi requiere " + String.join(", ", missing));
        }
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.json = json;
        this.clock = clock;
        this.publicKey = publicKey.trim();
        this.privateKey = privateKey.trim();
        this.integritySecret = integritySecret.trim();
        this.eventsSecret = eventsSecret.trim();
        this.publicWebUrl = publicWebUrl.endsWith("/") ? publicWebUrl.substring(0, publicWebUrl.length() - 1) : publicWebUrl;
        this.pollInterval = pollInterval;
        this.pollAttempts = Math.max(1, pollAttempts);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().baseUrl(this.baseUrl).requestFactory(factory).build();
        if (sandbox() != this.privateKey.startsWith("prv_test_")) {
            log.warn("Wompi: la URL ({}) y el tipo de llave privada no coinciden (sandbox vs produccion).", this.baseUrl);
        }
    }

    @Override
    public String provider() {
        return "wompi";
    }

    @Override
    public boolean sandbox() {
        return baseUrl.contains("sandbox");
    }

    @Override
    public ChargeResult charge(Charge charge) {
        throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PAYMENT_METHOD",
                "Con la pasarela configurada solo se puede pagar por PSE.");
    }

    /** Wompi no ofrece reembolsos automaticos de PSE por API: se registran como fallidos y se gestionan a mano. */
    @Override
    public RefundResult refund(String providerRef, BigDecimal amount, String idempotencyKey) {
        log.warn("Wompi: reembolso de {} solicitado; PSE no admite reembolso por API, se gestiona manualmente.", providerRef);
        return new RefundResult(false, null);
    }

    @Override
    public List<PseBank> pseBanks() {
        Instant now = clock.instant();
        if (!banks.isEmpty() && banksAt.plus(BANKS_TTL).isAfter(now)) {
            return banks;
        }
        try {
            JsonNode body = read(http.get().uri("/pse/financial_institutions")
                    .header("Authorization", "Bearer " + publicKey).retrieve().body(String.class));
            List<PseBank> list = new ArrayList<>();
            for (JsonNode b : body.path("data")) {
                String code = text(b, "financial_institution_code", "code");
                String name = text(b, "financial_institution_name", "name");
                // "0" es el texto guia "A continuacion seleccione su banco" que trae la lista de PSE.
                if (code != null && name != null && !"0".equals(code)) {
                    list.add(new PseBank(code, name));
                }
            }
            if (!list.isEmpty()) {
                banks = List.copyOf(list);
                banksAt = now;
            }
            return banks;
        } catch (RestClientException | IllegalArgumentException e) {
            log.warn("Wompi: no se pudo leer la lista de bancos PSE: {}", e.getMessage());
            if (!banks.isEmpty()) {
                return banks; // lista anterior mientras el proveedor se recupera
            }
            throw unavailable();
        }
    }

    @Override
    public ProviderTerms terms() {
        try {
            Merchant m = merchant();
            return new ProviderTerms(true, m.termsUrl(), m.personalDataUrl());
        } catch (ApiException e) {
            return new ProviderTerms(true, null, null);
        }
    }

    @Override
    public PseStart startPse(PseRequest r) {
        Merchant m = merchant();
        long cents = r.amount().movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
        String reference = r.paymentId().toString();
        Map<String, Object> method = new LinkedHashMap<>();
        method.put("type", "PSE");
        method.put("user_type", "JURIDICA".equals(r.personType()) ? 1 : 0);
        method.put("user_legal_id_type", r.documentType());
        method.put("user_legal_id", r.documentNumber());
        method.put("financial_institution_code", r.bankCode());
        method.put("payment_description", description(r.description()));
        // Campos de prevencion de fraude de PSE: IP del pagador, fecha del producto y documento del beneficiario.
        if (r.payer().clientIp() != null) {
            method.put("reference_one", r.payer().clientIp());
        }
        method.put("reference_two", LocalDate.now(clock.withZone(BOGOTA)).format(DateTimeFormatter.BASIC_ISO_DATE));
        method.put("reference_three", r.documentNumber());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("acceptance_token", m.acceptanceToken());
        if (m.personalDataToken() != null) {
            body.put("accept_personal_auth", m.personalDataToken());
        }
        body.put("amount_in_cents", cents);
        body.put("currency", r.currency());
        body.put("signature", integritySignature(reference, cents, r.currency(), integritySecret));
        body.put("customer_email", r.payer().email());
        body.put("reference", reference);
        body.put("redirect_url", publicWebUrl + "/pagos/resultado/" + r.paymentId());
        body.put("payment_method", method);
        body.put("customer_data", Map.of("phone_number", phone(r.payer().phone()), "full_name", r.payer().fullName()));
        if (r.payer().clientIp() != null) {
            body.put("ip", r.payer().clientIp());
        }
        String transactionId;
        try {
            JsonNode created = read(http.post().uri("/transactions").header("Authorization", "Bearer " + privateKey)
                    .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(body)).retrieve().body(String.class));
            transactionId = created.path("data").path("id").asString(null);
            String status = created.path("data").path("status").asString("");
            if (transactionId == null) {
                throw unavailable();
            }
            if ("DECLINED".equals(status) || "ERROR".equals(status)) {
                throw rejected(created.path("data").path("status_message").asString(null));
            }
        } catch (org.springframework.web.client.HttpClientErrorException e) {
            log.warn("Wompi rechazo la transaccion {}: HTTP {} {}", reference, e.getStatusCode().value(),
                    e.getResponseBodyAsString().length() > 500 ? e.getResponseBodyAsString().substring(0, 500) : e.getResponseBodyAsString());
            if (e.getStatusCode().value() == 422) {
                merchant = null; // por si el token de aceptacion vencio
            }
            throw rejected(null);
        } catch (RestClientException e) {
            log.warn("Wompi no respondio al crear la transaccion {}: {}", reference, e.getMessage());
            throw unavailable();
        }
        // La URL del banco aparece cuando PSE la asigna: se consulta varias veces (long polling).
        for (int i = 0; i < pollAttempts; i++) {
            Optional<JsonNode> tx = transaction(transactionId);
            if (tx.isPresent()) {
                String url = tx.get().path("payment_method").path("extra").path("async_payment_url").asString(null);
                if (url != null && !url.isBlank()) {
                    return new PseStart(transactionId, url);
                }
                String status = tx.get().path("status").asString("");
                if ("DECLINED".equals(status) || "ERROR".equals(status)) {
                    throw rejected(tx.get().path("status_message").asString(null));
                }
            }
            sleep();
        }
        log.warn("Wompi: la transaccion {} no entrego la URL del banco a tiempo", transactionId);
        throw unavailable();
    }

    @Override
    public Optional<ProviderStatus> status(String providerRef) {
        return transaction(providerRef).map(tx -> toStatus(tx));
    }

    @Override
    public Optional<ProviderStatus> parseEvent(String rawBody, String checksumHeader) {
        JsonNode event;
        try {
            event = read(rawBody);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        JsonNode signature = event.path("signature");
        String checksum = signature.path("checksum").asString(null);
        if (checksum == null && checksumHeader != null) {
            checksum = checksumHeader;
        }
        if (checksum == null || !signature.path("properties").isArray()) {
            return Optional.empty();
        }
        StringBuilder concat = new StringBuilder();
        JsonNode data = event.path("data");
        for (JsonNode p : signature.path("properties")) {
            JsonNode node = data;
            for (String part : p.asString("").split("\\.")) {
                node = node.path(part);
            }
            if (node.isMissingNode() || node.isNull()) {
                return Optional.empty();
            }
            concat.append(node.asString());
        }
        concat.append(event.path("timestamp").asString("")).append(eventsSecret);
        String expected = sha256(concat.toString());
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                checksum.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII))) {
            log.warn("Wompi: evento con checksum invalido descartado");
            return Optional.empty();
        }
        if (checksumHeader != null && !checksumHeader.equalsIgnoreCase(checksum)) {
            log.warn("Wompi: la cabecera X-Event-Checksum no coincide con el cuerpo; evento descartado");
            return Optional.empty();
        }
        if (!"transaction.updated".equals(event.path("event").asString(""))) {
            return Optional.empty();
        }
        return Optional.of(toStatus(data.path("transaction")));
    }

    // ------------------------------------------------------------------ apoyo

    /** Firma de integridad de Wompi: SHA256(referencia + centavos + moneda + secreto), en hexadecimal. */
    static String integritySignature(String reference, long cents, String currency, String secret) {
        return sha256(reference + cents + currency + secret);
    }

    private ProviderStatus toStatus(JsonNode tx) {
        String raw = tx.path("status").asString("PENDING");
        String status = switch (raw) {
            case "APPROVED" -> "APPROVED";
            case "DECLINED", "VOIDED", "ERROR" -> "DECLINED";
            default -> "PENDING";
        };
        String reason = tx.path("status_message").asString(null);
        if ("DECLINED".equals(status) && (reason == null || reason.isBlank())) {
            reason = "ERROR".equals(raw) ? "Error en el pago con el banco" : "Rechazado por el banco";
        }
        JsonNode cents = tx.path("amount_in_cents");
        return new ProviderStatus(tx.path("id").asString(null), status, reason, cents.isNumber() ? cents.asLong() : null);
    }

    private Optional<JsonNode> transaction(String id) {
        try {
            JsonNode body = read(http.get().uri("/transactions/{id}", id).header("Authorization", "Bearer " + privateKey)
                    .retrieve().body(String.class));
            JsonNode data = body.path("data");
            return data.isMissingNode() ? Optional.empty() : Optional.of(data);
        } catch (RestClientException | IllegalArgumentException e) {
            log.warn("Wompi: no se pudo consultar la transaccion {}: {}", id, e.getMessage());
            return Optional.empty();
        }
    }

    private Merchant merchant() {
        Merchant m = merchant;
        Instant now = clock.instant();
        if (m != null && merchantAt.plus(TOKENS_TTL).isAfter(now)) {
            return m;
        }
        JsonNode data;
        try {
            data = read(http.get().uri("/merchants/info").header("x-merchant-public-key", publicKey)
                    .retrieve().body(String.class)).path("data");
        } catch (RestClientException | IllegalArgumentException e) {
            try { // endpoint anterior, por si el ambiente aun no tiene el nuevo
                data = read(http.get().uri("/merchants/{key}", publicKey).retrieve().body(String.class)).path("data");
            } catch (RestClientException | IllegalArgumentException e2) {
                log.warn("Wompi: no se pudieron leer los tokens de aceptacion: {}", e2.getMessage());
                throw unavailable();
            }
        }
        JsonNode acceptance = data.path("presigned_acceptance");
        JsonNode personal = data.path("presigned_personal_data_auth");
        String token = acceptance.path("acceptance_token").asString(null);
        if (token == null) {
            throw unavailable();
        }
        m = new Merchant(token, acceptance.path("permalink").asString(null), personal.path("acceptance_token").asString(null),
                personal.path("permalink").asString(null));
        merchant = m;
        merchantAt = now;
        return m;
    }

    private JsonNode read(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("respuesta vacia");
        }
        try {
            return json.readTree(body);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("JSON invalido", e);
        }
    }

    private static String text(JsonNode node, String... names) {
        for (String n : names) {
            JsonNode v = node.path(n);
            if (!v.isMissingNode() && !v.isNull()) {
                return v.asString();
            }
        }
        return null;
    }

    /** PSE admite una descripcion corta (la documentacion indica 30 caracteres en algunos ejemplos): se recorta. */
    static String description(String d) {
        String clean = (d == null ? "StyleMap" : d).replace("'", "").replace("\"", "").trim();
        return clean.length() > 30 ? clean.substring(0, 30).trim() : clean;
    }

    /** Celular en formato 57XXXXXXXXXX (Colombia) si llega con 10 digitos. */
    static String phone(String raw) {
        String digits = raw == null ? "" : raw.replaceAll("[^0-9]", "");
        return digits.length() == 10 && digits.startsWith("3") ? "57" + digits : digits;
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void sleep() {
        try {
            Thread.sleep(pollInterval);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_UNAVAILABLE",
                "La pasarela de pagos no respondió. Intenta de nuevo en unos minutos; no se hizo ningún cobro.");
    }

    private static ApiException rejected(String reason) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT_REJECTED_BY_PROVIDER",
                "La pasarela no aceptó el pago" + (reason == null || reason.isBlank() ? "" : ": " + reason)
                        + ". Revisa tus datos e intenta de nuevo.");
    }
}
