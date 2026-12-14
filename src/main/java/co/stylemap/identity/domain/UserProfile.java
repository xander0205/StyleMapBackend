package co.stylemap.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_profile")
public class UserProfile {

    @Id
    @Column(name = "user_id")
    private UUID userId;
    @Column(name = "full_name", nullable = false, length = 150)
    private String fullName;
    @Column(length = 30)
    private String phone;
    @Column(nullable = false, length = 10)
    private String locale;
    @Column(nullable = false, length = 64)
    private String timezone;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    private long version;

    protected UserProfile() {
    }

    public static UserProfile create(UUID userId, String fullName, Instant now) {
        UserProfile p = new UserProfile();
        p.userId = userId;
        p.fullName = fullName.trim();
        p.locale = "es-CO";
        p.timezone = "America/Bogota";
        p.updatedAt = now;
        return p;
    }

    public String getFullName() {
        return fullName;
    }

    public String getLocale() {
        return locale;
    }

    public String getTimezone() {
        return timezone;
    }
}
