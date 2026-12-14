package co.stylemap.identity.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Autorizacion de tratamiento de datos personales (Habeas Data, Ley 1581 de 2012). Guarda la prueba de cada aceptacion:
 * version de la politica, fecha UTC, canal y la IP si se conoce. Las cuentas anteriores a la Fase 11 quedan sin
 * autorizacion registrada (no se bloquean) y pueden aceptarla despues.
 */
@Service
public class PrivacyConsentService {

    /** channel: WEB o MOBILE. ip puede ser null. */
    public record Consent(String channel, String ip) {
        public static Consent of(String clientType, String ip) {
            return new Consent("mobile".equalsIgnoreCase(clientType) ? "MOBILE" : "WEB", ip);
        }
    }

    /** Informacion publica de la politica vigente y del responsable. */
    public record LegalInfo(String policyVersion, String controllerName, String controllerId, String contactEmail) {
    }

    public record ConsentStatus(String currentVersion, String acceptedVersion, OffsetDateTime acceptedAt, String channel,
            boolean upToDate) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final LegalInfo info;

    public PrivacyConsentService(JdbcClient jdbc, Clock clock,
            @Value("${stylemap.legal.policy-version:2026-12-14}") String policyVersion,
            @Value("${stylemap.legal.controller-name:StyleMap}") String controllerName,
            @Value("${stylemap.legal.controller-id:}") String controllerId,
            @Value("${stylemap.legal.contact-email:privacidad@stylemap.local}") String contactEmail) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.info = new LegalInfo(policyVersion, controllerName, controllerId.isBlank() ? null : controllerId, contactEmail);
    }

    public LegalInfo info() {
        return info;
    }

    public String currentVersion() {
        return info.policyVersion();
    }

    /** Registra la aceptacion de la version vigente. */
    @Transactional
    public void record(UUID userId, Consent consent) {
        String ip = consent.ip() == null ? null : consent.ip().substring(0, Math.min(consent.ip().length(), 64));
        jdbc.sql("""
                insert into user_data_consent (id, user_id, policy_version, accepted_at, channel, ip)
                values (:id, :u, :v, :at, :ch, :ip)
                """).param("id", UUID.randomUUID()).param("u", userId).param("v", currentVersion())
                .param("at", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)).param("ch", consent.channel())
                .param("ip", ip).update();
    }

    @Transactional(readOnly = true)
    public ConsentStatus status(UUID userId) {
        record Row(String version, OffsetDateTime at, String channel) {
        }
        Optional<Row> last = jdbc.sql("""
                select policy_version, accepted_at, channel from user_data_consent where user_id = :u
                order by accepted_at desc limit 1
                """).param("u", userId).query((rs, n) -> new Row(rs.getString(1), rs.getObject(2, OffsetDateTime.class),
                rs.getString(3))).optional();
        return new ConsentStatus(currentVersion(), last.map(Row::version).orElse(null), last.map(Row::at).orElse(null),
                last.map(Row::channel).orElse(null), last.map(r -> r.version().equals(currentVersion())).orElse(false));
    }
}
