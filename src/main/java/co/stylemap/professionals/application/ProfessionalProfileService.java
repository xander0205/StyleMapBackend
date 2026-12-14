package co.stylemap.professionals.application;

import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.media.application.ImageStore;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Perfil profesional global (uno por identidad). El perfil publico solo expone lo que el profesional decide
 * publicar y NUNCA sus vinculos con negocios ni su agenda (doc 05).
 */
@Service
public class ProfessionalProfileService {

    public record Specialty(String code, String name, String description) {

        public Specialty(String code, String name) {
            this(code, name, null);
        }
    }

    /** Un profesional elige como maximo 5 especialidades del catalogo (ADR-0023). */
    public static final int MAX_SPECIALTIES = 5;

    public record PortfolioItem(UUID id, String title, String description, String imageUrl) {
    }

    public record ProfileView(UUID userId, String displayName, String headline, String bio, boolean publicProfileEnabled,
            List<Specialty> specialties, List<PortfolioItem> portfolio, ManagedProfiles.ManagedBy managedBy, String photoUrl) {
    }

    public record PublicProfile(UUID userId, String displayName, String headline, String bio, List<Specialty> specialties,
            List<PortfolioItem> portfolio, String photoUrl) {
    }

    private final JdbcClient jdbc;
    private final AuditService audit;

    private final Entitlements entitlements;
    private final ManagedProfiles managed;

    private final ImageStore images;

    public ProfessionalProfileService(JdbcClient jdbc, AuditService audit, Entitlements entitlements, ManagedProfiles managed,
            ImageStore images) {
        this.images = images;
        this.entitlements = entitlements;
        this.managed = managed;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public List<Specialty> specialties() {
        return jdbc.sql("select code, name, description from specialty order by position, name")
                .query((rs, i) -> new Specialty(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    @Transactional
    public ProfileView upsert(UUID userId, String displayName, String headline, String bio, boolean publicEnabled,
            List<String> specialtyCodes) {
        managed.requireSelfManaged(userId);
        return save(userId, userId, displayName, headline, bio, publicEnabled, specialtyCodes);
    }

    /** Guarda el perfil; actor es quien edita (el profesional o, en perfiles gestionados, el negocio). */
    ProfileView save(UUID actor, UUID userId, String displayName, String headline, String bio, boolean publicEnabled,
            List<String> specialtyCodes) {
        Set<String> codes = new LinkedHashSet<>(specialtyCodes == null ? List.of() : specialtyCodes);
        if (codes.size() > MAX_SPECIALTIES) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "TOO_MANY_SPECIALTIES",
                    "Puedes elegir hasta " + MAX_SPECIALTIES + " especialidades.");
        }
        if (!codes.isEmpty()) {
            Integer known = jdbc.sql("select count(*) from specialty where code in (:codes)").param("codes", codes)
                    .query(Integer.class).single();
            if (known != codes.size()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNKNOWN_SPECIALTY", "Especialidad no valida.");
            }
        }
        jdbc.sql("""
                insert into professional_profile (user_id, display_name, headline, bio, public_profile_enabled)
                values (:user, :name, :headline, :bio, :pub)
                on conflict (user_id) do update set display_name = excluded.display_name, headline = excluded.headline,
                    bio = excluded.bio, public_profile_enabled = excluded.public_profile_enabled,
                    updated_at = now(), version = professional_profile.version + 1
                """)
                .param("user", userId).param("name", displayName.trim()).param("headline", headline).param("bio", bio)
                .param("pub", publicEnabled).update();
        jdbc.sql("delete from professional_specialty where user_id = :user").param("user", userId).update();
        for (String code : codes) {
            jdbc.sql("insert into professional_specialty (user_id, specialty_code) values (:user, :code)")
                    .param("user", userId).param("code", code).update();
        }
        audit.record(new Entry(actor, "PROFESSIONAL_PROFILE_SAVED", "professional_profile", userId, null, null,
                Outcome.SUCCESS, null, Map.of("publicProfileEnabled", publicEnabled, "specialties", codes)));
        return mine(userId);
    }

    @Transactional(readOnly = true)
    public ProfileView mine(UUID userId) {
        return jdbc.sql("select display_name, headline, bio, public_profile_enabled, photo_image_id from professional_profile where user_id = :u")
                .param("u", userId)
                .query((rs, i) -> new ProfileView(userId, rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                        specialtiesOf(userId), portfolioOf(userId), managed.of(userId).orElse(null),
                        ImageStore.url(rs.getObject(5, UUID.class))))
                .optional().orElseThrow(NotFound::resource);
    }

    /** Publico (sin autenticacion). 404 si no existe o si el profesional no lo publico. */
    @Transactional(readOnly = true)
    public PublicProfile publicProfile(UUID userId) {
        return jdbc.sql("""
                select display_name, headline, bio, photo_image_id from professional_profile
                where user_id = :u and public_profile_enabled
                """)
                .param("u", userId)
                .query((rs, i) -> new PublicProfile(userId, rs.getString(1), rs.getString(2), rs.getString(3),
                        specialtiesOf(userId), portfolioOf(userId), ImageStore.url(rs.getObject(4, UUID.class))))
                .optional().orElseThrow(NotFound::resource);
    }

    @Transactional
    public PortfolioItem addPortfolioItem(UUID userId, String title, String description, String imageUrl) {
        managed.requireSelfManaged(userId);
        return addItem(userId, title, description, imageUrl);
    }

    PortfolioItem addItem(UUID userId, String title, String description, String imageUrl) {
        requireProfile(userId);
        if (imageUrl == null || !imageUrl.startsWith("https://")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_IMAGE_URL", "La imagen debe ser una URL https.");
        }
        Integer count = jdbc.sql("select count(*) from professional_portfolio_item where user_id = :u").param("u", userId)
                .query(Integer.class).single();
        if (count >= 30) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PORTFOLIO_LIMIT", "Maximo 30 elementos en el portafolio.");
        }
        entitlements.requireProfessionalCapacity(userId, Feature.MAX_PORTFOLIO_ITEMS);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into professional_portfolio_item (id, user_id, title, description, image_url)
                values (:id, :u, :title, :desc, :url)
                """).param("id", id).param("u", userId).param("title", title.trim()).param("desc", description)
                .param("url", imageUrl).update();
        return new PortfolioItem(id, title.trim(), description, imageUrl);
    }

    @Transactional
    public void deletePortfolioItem(UUID userId, UUID itemId) {
        managed.requireSelfManaged(userId);
        deleteItem(userId, itemId);
    }

    void deleteItem(UUID userId, UUID itemId) {
        int deleted = jdbc.sql("delete from professional_portfolio_item where id = :id and user_id = :u")
                .param("id", itemId).param("u", userId).update();
        if (deleted == 0) {
            throw NotFound.resource();
        }
    }

    // ---------------- Foto del profesional ----------------

    /** Foto propia (para que los clientes identifiquen al profesional). Las cuentas gestionadas la cambia su negocio. */
    @Transactional
    public ProfileView setMyPhoto(UUID userId, byte[] upload) {
        managed.requireSelfManaged(userId);
        return setPhoto(userId, userId, upload);
    }

    @Transactional
    public void removeMyPhoto(UUID userId) {
        managed.requireSelfManaged(userId);
        removePhoto(userId, userId);
    }

    ProfileView setPhoto(UUID actor, UUID userId, byte[] upload) {
        requireProfile(userId);
        UUID previous = photoOf(userId);
        UUID image = images.store(actor, upload, ImageStore.Kind.PHOTO);
        jdbc.sql("update professional_profile set photo_image_id = :img, updated_at = now() where user_id = :u")
                .param("img", image).param("u", userId).update();
        images.delete(previous);
        audit.record(new Entry(actor, "PROFESSIONAL_PHOTO_SET", "professional_profile", userId, null, null, Outcome.SUCCESS,
                null, Map.of("image", image)));
        return mine(userId);
    }

    void removePhoto(UUID actor, UUID userId) {
        requireProfile(userId);
        UUID previous = photoOf(userId);
        jdbc.sql("update professional_profile set photo_image_id = null, updated_at = now() where user_id = :u")
                .param("u", userId).update();
        images.delete(previous);
        audit.record(new Entry(actor, "PROFESSIONAL_PHOTO_REMOVED", "professional_profile", userId, null, null,
                Outcome.SUCCESS, null, Map.of()));
    }

    private UUID photoOf(UUID userId) {
        return jdbc.sql("select photo_image_id from professional_profile where user_id = :u").param("u", userId)
                .query((rs, i) -> rs.getObject(1, UUID.class)).optional().orElse(null);
    }

    public void requireProfile(UUID userId) {
        Boolean exists = jdbc.sql("select exists(select 1 from professional_profile where user_id = :u)").param("u", userId)
                .query(Boolean.class).single();
        if (!Boolean.TRUE.equals(exists)) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_PROFILE_REQUIRED", "Primero crea tu perfil profesional.");
        }
    }

    List<Specialty> specialtiesOf(UUID userId) {
        return jdbc.sql("""
                select s.code, s.name from professional_specialty ps join specialty s on s.code = ps.specialty_code
                where ps.user_id = :u order by s.position, s.name
                """).param("u", userId).query((rs, i) -> new Specialty(rs.getString(1), rs.getString(2))).list();
    }

    private List<PortfolioItem> portfolioOf(UUID userId) {
        return jdbc.sql("""
                select id, title, description, image_url from professional_portfolio_item where user_id = :u order by created_at
                """).param("u", userId).query((rs, i) -> new PortfolioItem(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getString(3), rs.getString(4))).list();
    }
}
