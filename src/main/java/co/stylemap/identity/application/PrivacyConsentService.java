package co.stylemap.identity.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Aceptaciones legales de cada cuenta. Dos documentos con prueba propia (version, fecha UTC, canal e IP si se conoce):
 * PRIVACY, la autorizacion de tratamiento de datos (Habeas Data, Ley 1581 de 2012), y PILOT_TERMS, los terminos de la
 * prueba piloto (mientras el piloto este activo). Las cuentas sin la version vigente no se bloquean en la API: la web y
 * la app les piden aceptar antes de seguir.
 */
@Service
public class PrivacyConsentService {

    public static final String PRIVACY = "PRIVACY";
    public static final String PILOT_TERMS = "PILOT_TERMS";

    /** channel: WEB o MOBILE. ip puede ser null. */
    public record Consent(String channel, String ip) {
        public static Consent of(String clientType, String ip) {
            return new Consent("mobile".equalsIgnoreCase(clientType) ? "MOBILE" : "WEB", ip);
        }
    }

    /** Prueba piloto: si esta activa, version de sus terminos y fechas (fin = inicio + dias). */
    public record PilotInfo(boolean enabled, String termsVersion, LocalDate startDate, LocalDate endDate, int days) {
    }

    /** Informacion publica de la politica vigente, del responsable y de la prueba piloto. */
    public record LegalInfo(String policyVersion, String controllerName, String controllerId, String contactEmail,
            PilotInfo pilot) {
    }

    public record ConsentStatus(String currentVersion, String acceptedVersion, OffsetDateTime acceptedAt, String channel,
            boolean upToDate) {
    }

    /** Estado de las dos aceptaciones. pilotTerms es null si no hay piloto activo. */
    public record LegalStatus(ConsentStatus privacy, ConsentStatus pilotTerms, boolean allUpToDate) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final LegalInfo info;

    public PrivacyConsentService(JdbcClient jdbc, Clock clock,
            @Value("${stylemap.legal.policy-version:2026-12-14}") String policyVersion,
            @Value("${stylemap.legal.controller-name:StyleMap}") String controllerName,
            @Value("${stylemap.legal.controller-id:}") String controllerId,
            @Value("${stylemap.legal.contact-email:privacidad@stylemap.local}") String contactEmail,
            @Value("${stylemap.legal.pilot.enabled:true}") boolean pilotEnabled,
            @Value("${stylemap.legal.pilot.terms-version:2026-12-16}") String pilotVersion,
            @Value("${stylemap.legal.pilot.start-date:2026-12-16}") String pilotStartDate,
            @Value("${stylemap.legal.pilot.days:60}") int pilotDays) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.info = new LegalInfo(policyVersion, controllerName, controllerId.isBlank() ? null : controllerId, contactEmail,
                new PilotInfo(pilotEnabled, pilotVersion, LocalDate.parse(pilotStartDate),
                        LocalDate.parse(pilotStartDate).plusDays(pilotDays), pilotDays));
    }

    public LegalInfo info() {
        return info;
    }

    public String currentVersion() {
        return info.policyVersion();
    }

    public boolean pilotEnabled() {
        return info.pilot().enabled();
    }

    private String versionOf(String document) {
        return PILOT_TERMS.equals(document) ? info.pilot().termsVersion() : info.policyVersion();
    }

    /** Registra la aceptacion de la version vigente de la politica de datos. */
    @Transactional
    public void record(UUID userId, Consent consent) {
        record(userId, consent, PRIVACY);
    }

    /** Registra la aceptacion de la version vigente del documento (PRIVACY o PILOT_TERMS). */
    @Transactional
    public void record(UUID userId, Consent consent, String document) {
        String ip = consent.ip() == null ? null : consent.ip().substring(0, Math.min(consent.ip().length(), 64));
        jdbc.sql("""
                insert into user_data_consent (id, user_id, policy_version, accepted_at, channel, ip, document)
                values (:id, :u, :v, :at, :ch, :ip, :doc)
                """).param("id", UUID.randomUUID()).param("u", userId).param("v", versionOf(document))
                .param("at", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)).param("ch", consent.channel())
                .param("ip", ip).param("doc", document).update();
    }

    @Transactional(readOnly = true)
    public ConsentStatus status(UUID userId) {
        return status(userId, PRIVACY);
    }

    @Transactional(readOnly = true)
    public ConsentStatus status(UUID userId, String document) {
        record Row(String version, OffsetDateTime at, String channel) {
        }
        String current = versionOf(document);
        Optional<Row> last = jdbc.sql("""
                select policy_version, accepted_at, channel from user_data_consent where user_id = :u and document = :doc
                order by accepted_at desc limit 1
                """).param("u", userId).param("doc", document)
                .query((rs, n) -> new Row(rs.getString(1), rs.getObject(2, OffsetDateTime.class), rs.getString(3)))
                .optional();
        return new ConsentStatus(current, last.map(Row::version).orElse(null), last.map(Row::at).orElse(null),
                last.map(Row::channel).orElse(null), last.map(r -> r.version().equals(current)).orElse(false));
    }

    @Transactional(readOnly = true)
    public LegalStatus legalStatus(UUID userId) {
        ConsentStatus privacy = status(userId, PRIVACY);
        ConsentStatus pilot = pilotEnabled() ? status(userId, PILOT_TERMS) : null;
        return new LegalStatus(privacy, pilot, privacy.upToDate() && (pilot == null || pilot.upToDate()));
    }
}
