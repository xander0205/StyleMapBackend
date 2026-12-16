package co.stylemap.identity.application;

import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.identity.domain.RefreshToken;
import co.stylemap.identity.domain.UserAccount;
import co.stylemap.identity.domain.UserProfile;
import co.stylemap.identity.infrastructure.RefreshTokenRepository;
import co.stylemap.identity.infrastructure.UserAccountRepository;
import co.stylemap.identity.infrastructure.UserProfileRepository;
import co.stylemap.shared.config.SecurityProperties;
import co.stylemap.shared.web.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuthService {

    public record Tokens(UUID userId, String accessToken, long expiresInSeconds, String refreshToken) {
    }

    private static final ApiException INVALID_CREDENTIALS =
            new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Correo o contrasena incorrectos.");
    private static final ApiException INVALID_REFRESH =
            new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "La sesion expiro. Inicia sesion de nuevo.");

    private final UserAccountRepository users;
    private final UserProfileRepository profiles;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final SecurityProperties props;
    private final AuditService audit;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final String dummyHash;
    private final PrivacyConsentService privacy;

    public AuthService(UserAccountRepository users, UserProfileRepository profiles, RefreshTokenRepository refreshTokens,
            PasswordEncoder passwordEncoder, TokenService tokenService, SecurityProperties props, AuditService audit,
            JdbcClient jdbc, Clock clock, PrivacyConsentService privacy) {
        this.privacy = privacy;
        this.users = users;
        this.profiles = profiles;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.props = props;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
        // Hash ficticio para igualar el tiempo de respuesta cuando el correo no existe (anti-enumeracion).
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * Registro sin enumeracion: la respuesta es identica exista o no el correo. Si ya existe se deja un evento
     * en el outbox para avisar al titular (se despacha en Fase 8).
     */
    @Transactional
    public void register(String email, String password, String fullName) {
        register(email, password, fullName, null);
    }

    /**
     * Igual que {@link #register(String, String, String)} pero guardando la autorizacion de tratamiento de datos
     * (Ley 1581 de 2012). El endpoint publico siempre la exige; null solo para usos internos (datos demo locales).
     * Si el correo ya existia no se guarda nada nuevo: la respuesta sigue siendo identica.
     */
    @Transactional
    public void register(String email, String password, String fullName, PrivacyConsentService.Consent consent) {
        Instant now = clock.instant();
        String normalized = UserAccount.normalizeEmail(email);
        if (users.existsByEmail(normalized)) {
            jdbc.sql("""
                    insert into outbox_event (aggregate_type, aggregate_id, event_type, payload, dedup_key)
                    values ('user_account', :email, 'REGISTRATION_ATTEMPT_EXISTING_EMAIL', cast(:payload as jsonb), :dedup)
                    on conflict (dedup_key) do nothing
                    """)
                    .param("email", normalized)
                    .param("payload", "{\"email\":\"" + normalized.replace("\"", "") + "\"}")
                    .param("dedup", "reg-existing:" + normalized + ":" + now.toEpochMilli() / 3_600_000)
                    .update();
            return;
        }
        UserAccount user = UserAccount.register(normalized, passwordEncoder.encode(password), now);
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException race) {
            return; // registro concurrente del mismo correo: misma respuesta
        }
        profiles.save(UserProfile.create(user.getId(), fullName, now));
        if (consent != null) {
            privacy.record(user.getId(), consent);
            if (privacy.pilotEnabled()) {
                privacy.record(user.getId(), consent, PrivacyConsentService.PILOT_TERMS);
            }
        }
        audit.record(new Entry(user.getId(), "USER_REGISTERED", "user_account", user.getId(), null, null,
                Outcome.SUCCESS, null, null));
    }

    private static final ApiException INVALID_ACTIVATION = new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
            "ACTIVATION_LINK_INVALID", "El enlace no es válido o ya venció. Pide al negocio que te envíe uno nuevo.");

    /** Activar una cuenta creada por un negocio: un solo uso, con vencimiento; deja la sesion iniciada. */
    @Transactional(noRollbackFor = ApiException.class)
    public Tokens activate(String rawToken, String password) {
        if (rawToken == null || rawToken.isBlank()) {
            throw INVALID_ACTIVATION;
        }
        Instant now = clock.instant();
        UUID userId = jdbc.sql("""
                update account_activation set used_at = :now
                where token_hash = :h and used_at is null and revoked_at is null and expires_at > :now
                returning user_id
                """).param("now", java.sql.Timestamp.from(now)).param("h", TokenService.sha256(rawToken))
                .query(UUID.class).optional().orElseThrow(() -> INVALID_ACTIVATION);
        UserAccount user = users.findById(userId).filter(UserAccount::isActive).orElseThrow(() -> INVALID_ACTIVATION);
        jdbc.sql("update user_account set password_hash = :h, updated_at = :now, version = version + 1 where id = :id")
                .param("h", passwordEncoder.encode(password)).param("now", java.sql.Timestamp.from(now)).param("id", userId).update();
        audit.record(new Entry(userId, "ACCOUNT_ACTIVATED", "user_account", userId, null, null, Outcome.SUCCESS, null, null));
        return issue(user.getId(), UUID.randomUUID(), now);
    }

    @Transactional
    public Tokens login(String email, String password) {
        Instant now = clock.instant();
        Optional<UserAccount> found = users.findByEmail(UserAccount.normalizeEmail(email));
        if (found.isEmpty()) {
            passwordEncoder.matches(password, dummyHash);
            throw INVALID_CREDENTIALS;
        }
        UserAccount user = found.get();
        if (!passwordEncoder.matches(password, user.getPasswordHash()) || !user.isActive()) {
            audit.recordIndependent(new Entry(user.getId(), "LOGIN", "user_account", user.getId(), null, null,
                    Outcome.DENIED, "invalid credentials or inactive", null));
            throw INVALID_CREDENTIALS;
        }
        user.loggedIn(now);
        return issue(user.getId(), UUID.randomUUID(), now);
    }

    /**
     * Rotacion: cada refresh token se usa una sola vez. Si llega uno ya usado o revocado se asume robo y se revoca
     * toda la familia (todas las sesiones derivadas de ese login).
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Tokens refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw INVALID_REFRESH;
        }
        Instant now = clock.instant();
        RefreshToken current = refreshTokens.findByTokenHash(TokenService.sha256(rawRefreshToken))
                .orElseThrow(() -> INVALID_REFRESH);
        if (current.isSpent()) {
            refreshTokens.revokeFamily(current.getFamilyId(), now, "REUSE_DETECTED");
            audit.recordIndependent(new Entry(current.getUserId(), "REFRESH_TOKEN_REUSE", "refresh_token",
                    current.getFamilyId(), null, null, Outcome.DENIED, "token family revoked", null));
            throw INVALID_REFRESH;
        }
        if (current.isExpired(now)) {
            current.revoke(now, "EXPIRED");
            throw INVALID_REFRESH;
        }
        UserAccount user = users.findById(current.getUserId()).filter(UserAccount::isActive).orElseThrow(() -> INVALID_REFRESH);
        current.markRotated(now);
        return issue(user.getId(), current.getFamilyId(), now);
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        refreshTokens.findByTokenHash(TokenService.sha256(rawRefreshToken))
                .ifPresent(t -> refreshTokens.revokeFamily(t.getFamilyId(), clock.instant(), "LOGOUT"));
    }

    private Tokens issue(UUID userId, UUID familyId, Instant now) {
        String raw = tokenService.newOpaqueToken();
        refreshTokens.save(RefreshToken.issue(userId, familyId, TokenService.sha256(raw), now, now.plus(props.refreshTokenTtl())));
        return new Tokens(userId, tokenService.accessToken(userId, now), props.accessTokenTtl().toSeconds(), raw);
    }

    public Map<String, Object> describe(UUID userId) {
        UserAccount user = users.findById(userId).orElseThrow(() -> INVALID_CREDENTIALS);
        UserProfile profile = profiles.findById(userId).orElse(null);
        return Map.of("id", user.getId(), "email", user.getEmail(),
                "fullName", profile == null ? "" : profile.getFullName(),
                "locale", profile == null ? "es-CO" : profile.getLocale(),
                "timezone", profile == null ? "America/Bogota" : profile.getTimezone());
    }
}
