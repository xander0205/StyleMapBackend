package co.stylemap.identity.application;

import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Datos de contacto propios: telefono, direccion y correo alterno. El correo principal es el de la cuenta y no se
 * cambia aqui. Solo los lee y edita el propio usuario.
 */
@Service
public class ContactService {

    public record Contact(String email, String fullName, String phone, String address, String altEmail) {
    }

    public record ContactChange(String phone, String address, String altEmail) {
    }

    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9][0-9 ()-]{5,22}[0-9]$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Clock clock;

    public ContactService(JdbcClient jdbc, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Contact mine(UUID user) {
        return jdbc.sql("""
                select u.email, coalesce(p.full_name, ''), p.phone, p.address, p.alt_email
                from user_account u left join user_profile p on p.user_id = u.id where u.id = :u
                """).param("u", user)
                .query((rs, n) -> new Contact(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                .optional().orElseThrow(NotFound::resource);
    }

    @Transactional
    public Contact update(UUID user, ContactChange change) {
        String phone = blankToNull(change.phone());
        String address = blankToNull(change.address());
        String alt = blankToNull(change.altEmail());
        if (phone != null && !PHONE.matcher(phone).matches()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PHONE",
                    "Escribe un teléfono válido, solo números (puede empezar con +).");
        }
        if (address != null && address.length() > 250) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "ADDRESS_TOO_LONG", "La dirección admite hasta 250 caracteres.");
        }
        if (alt != null) {
            alt = alt.toLowerCase(Locale.ROOT);
            if (alt.length() > 254 || !EMAIL.matcher(alt).matches()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_EMAIL", "Escribe un correo alterno válido.");
            }
            if (alt.equalsIgnoreCase(mine(user).email())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "ALT_EMAIL_SAME_AS_LOGIN",
                        "El correo alterno debe ser distinto al correo de tu cuenta.");
            }
        }
        int n = jdbc.sql("""
                update user_profile set phone = :phone, address = :address, alt_email = :alt, updated_at = :now, version = version + 1
                where user_id = :u
                """).param("phone", phone).param("address", address).param("alt", alt)
                .param("now", OffsetDateTime.now(clock)).param("u", user).update();
        if (n == 0) {
            throw NotFound.resource();
        }
        // La auditoria registra que campos cambiaron, no sus valores (datos personales).
        audit.record(new Entry(user, "CONTACT_DETAILS_UPDATED", "user_profile", user, null, null, Outcome.SUCCESS, null,
                Map.of("phone", phone != null, "address", address != null, "altEmail", alt != null)));
        return mine(user);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
