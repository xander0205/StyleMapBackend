package co.stylemap.professionals.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.identity.application.TokenService;
import co.stylemap.notifications.application.Outbox;
import co.stylemap.professionals.application.ProfessionalProfileService.PortfolioItem;
import co.stylemap.professionals.application.ProfessionalProfileService.Specialty;
import co.stylemap.shared.web.NotFound;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Perfiles profesionales gestionados por un negocio (cuentas con correo corporativo). El negocio crea la cuenta, edita
 * el perfil y el portafolio; la persona activa su cuenta con un enlace de un solo uso y atiende en ese negocio.
 * Si el correo ya tiene cuenta, no se crea nada nuevo: se envía la invitación normal (respuesta idéntica, sin revelar
 * si la cuenta existe) y esa persona conserva su perfil propio.
 */
@Service
public class ManagedProfessionalService {

    public record NewManaged(String email, String fullName, String displayName, String headline, String bio,
            List<String> specialties) {
    }

    public record ManagedView(UUID userId, String email, String displayName, String headline, String bio,
            boolean publicProfileEnabled, List<Specialty> specialties, List<PortfolioItem> portfolio, boolean activated,
            String engagementStatus, String photoUrl) {
    }

    static final Duration ACTIVATION_TTL = Duration.ofHours(72);

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final Entitlements entitlements;
    private final EngagementService engagements;
    private final ProfessionalProfileService profiles;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final Outbox outbox;
    private final Clock clock;

    public ManagedProfessionalService(JdbcClient jdbc, AccessPolicy access, AuditService audit, Entitlements entitlements,
            EngagementService engagements, ProfessionalProfileService profiles, PasswordEncoder passwords,
            TokenService tokens, Outbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.entitlements = entitlements;
        this.engagements = engagements;
        this.profiles = profiles;
        this.passwords = passwords;
        this.tokens = tokens;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public void create(UUID actor, UUID businessId, NewManaged req) {
        UUID tenant = requireStaff(actor, businessId);
        entitlements.requireCapacity(businessId, Feature.MAX_PROFESSIONALS);
        String email = req.email().trim().toLowerCase();
        boolean exists = jdbc.sql("select exists(select 1 from user_account where email = :e)").param("e", email)
                .query(Boolean.class).single();
        if (exists) {
            engagements.invite(actor, businessId, email);
            return;
        }
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = now();
        try {
            // Clave aleatoria que nadie conoce: la cuenta no sirve hasta que la persona la active con su enlace.
            jdbc.sql("""
                    insert into user_account (id, email, password_hash, status, created_at, updated_at)
                    values (:id, :e, :h, 'ACTIVE', :now, :now)
                    """).param("id", userId).param("e", email).param("h", passwords.encode(tokens.newOpaqueToken()))
                    .param("now", now).update();
        } catch (DuplicateKeyException race) {
            engagements.invite(actor, businessId, email);
            return;
        }
        jdbc.sql("insert into user_profile (user_id, full_name) values (:id, :n)").param("id", userId)
                .param("n", req.fullName().trim()).update();
        profiles.save(actor, userId, req.displayName() == null || req.displayName().isBlank() ? req.fullName() : req.displayName(),
                req.headline(), req.bio(), false, req.specialties());
        jdbc.sql("update professional_profile set managed_by_business_id = :b, managed_since = :now where user_id = :u")
                .param("b", businessId).param("now", now).param("u", userId).update();
        UUID engagement = UUID.randomUUID();
        jdbc.sql("""
                insert into business_professional (id, tenant_id, business_id, professional_user_id, status, invited_by,
                                                   invited_at, responded_at)
                values (:id, :t, :b, :u, 'ACTIVE', :a, :now, :now)
                """).param("id", engagement).param("t", tenant).param("b", businessId).param("u", userId).param("a", actor)
                .param("now", now).update();
        audit.record(new Entry(actor, "MANAGED_PROFESSIONAL_CREATED", "user_account", userId, tenant, null, Outcome.SUCCESS,
                null, Map.of("businessId", businessId.toString(), "engagementId", engagement.toString())));
        sendActivation(actor, tenant, businessId, userId);
    }

    @Transactional(readOnly = true)
    public List<ManagedView> list(UUID actor, UUID businessId) {
        requireStaff(actor, businessId);
        return jdbc.sql("""
                select pp.user_id, u.email, pp.display_name, pp.headline, pp.bio, pp.public_profile_enabled,
                       exists(select 1 from account_activation a where a.user_id = pp.user_id and a.used_at is not null),
                       (select bp.status from business_professional bp where bp.business_id = :b
                          and bp.professional_user_id = pp.user_id order by bp.invited_at desc limit 1)
                from professional_profile pp join user_account u on u.id = pp.user_id
                where pp.managed_by_business_id = :b order by pp.display_name
                """).param("b", businessId).query((rs, n) -> {
            UUID id = rs.getObject(1, UUID.class);
            ProfessionalProfileService.ProfileView p = profiles.mine(id);
            return new ManagedView(id, rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBoolean(6),
                    p.specialties(), p.portfolio(), rs.getBoolean(7), rs.getString(8), p.photoUrl());
        }).list();
    }

    @Transactional
    public ManagedView update(UUID actor, UUID businessId, UUID userId, String displayName, String headline, String bio,
            boolean publicEnabled, List<String> specialties) {
        requireManaged(actor, businessId, userId);
        profiles.save(actor, userId, displayName, headline, bio, publicEnabled, specialties);
        return one(actor, businessId, userId);
    }

    @Transactional
    public PortfolioItem addPortfolio(UUID actor, UUID businessId, UUID userId, String title, String description, String url) {
        requireManaged(actor, businessId, userId);
        return profiles.addItem(userId, title, description, url);
    }

    @Transactional
    public ManagedView setPhoto(UUID actor, UUID businessId, UUID userId, byte[] upload) {
        requireManaged(actor, businessId, userId);
        profiles.setPhoto(actor, userId, upload);
        return one(actor, businessId, userId);
    }

    @Transactional
    public void removePhoto(UUID actor, UUID businessId, UUID userId) {
        requireManaged(actor, businessId, userId);
        profiles.removePhoto(actor, userId);
    }

    @Transactional
    public void deletePortfolio(UUID actor, UUID businessId, UUID userId, UUID itemId) {
        requireManaged(actor, businessId, userId);
        profiles.deleteItem(userId, itemId);
    }

    /** Nuevo enlace de activacion (anula los anteriores). No aplica si la cuenta ya se activo. */
    @Transactional
    public void resendActivation(UUID actor, UUID businessId, UUID userId) {
        UUID tenant = requireManaged(actor, businessId, userId);
        boolean activated = jdbc.sql("select exists(select 1 from account_activation where user_id = :u and used_at is not null)")
                .param("u", userId).query(Boolean.class).single();
        if (activated) {
            throw new co.stylemap.shared.web.ApiException(org.springframework.http.HttpStatus.CONFLICT, "ALREADY_ACTIVATED",
                    "Esta cuenta ya está activa. Si olvidó su clave debe recuperarla.");
        }
        sendActivation(actor, tenant, businessId, userId);
    }

    private void sendActivation(UUID actor, UUID tenant, UUID businessId, UUID userId) {
        OffsetDateTime now = now();
        jdbc.sql("update account_activation set revoked_at = :now where user_id = :u and used_at is null and revoked_at is null")
                .param("now", now).param("u", userId).update();
        String raw = tokens.newOpaqueToken();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into account_activation (id, user_id, token_hash, created_by, created_at, expires_at)
                values (:id, :u, :h, :a, :now, :exp)
                """).param("id", id).param("u", userId).param("h", TokenService.sha256(raw)).param("a", actor)
                .param("now", now).param("exp", now.plus(ACTIVATION_TTL)).update();
        // El token viaja en el evento para armar el enlace del correo; en BD solo queda su hash en account_activation.
        outbox.publish("user_account", userId, "MANAGED_ACCOUNT_CREATED", tenant, "managed.activation:" + id,
                Map.of("token", raw, "businessId", businessId.toString()));
        audit.record(new Entry(actor, "ACTIVATION_LINK_SENT", "user_account", userId, tenant, null, Outcome.SUCCESS, null,
                Map.of()));
    }

    private ManagedView one(UUID actor, UUID businessId, UUID userId) {
        return list(actor, businessId).stream().filter(v -> v.userId().equals(userId)).findFirst().orElseThrow(NotFound::resource);
    }

    private UUID requireManaged(UUID actor, UUID businessId, UUID userId) {
        UUID tenant = requireStaff(actor, businessId);
        boolean mine = jdbc.sql("select exists(select 1 from professional_profile where user_id = :u and managed_by_business_id = :b)")
                .param("u", userId).param("b", businessId).query(Boolean.class).single();
        if (!mine) {
            throw NotFound.resource();
        }
        return tenant;
    }

    private UUID requireStaff(UUID actor, UUID businessId) {
        UUID tenant = jdbc.sql("select tenant_id from business where id = :b").param("b", businessId).query(UUID.class)
                .optional().orElseThrow(NotFound::resource);
        access.require(actor, Permission.STAFF_MANAGE, ResourceScope.business(tenant, businessId), "business", businessId);
        return tenant;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
