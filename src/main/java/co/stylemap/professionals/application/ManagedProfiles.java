package co.stylemap.professionals.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/** Consulta comun: si el perfil profesional de una cuenta lo gestiona un negocio (cuenta corporativa). */
@Component
public class ManagedProfiles {

    public record ManagedBy(UUID businessId, String businessName) {
    }

    private final JdbcClient jdbc;

    public ManagedProfiles(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ManagedBy> of(UUID userId) {
        return jdbc.sql("""
                select b.id, b.name from professional_profile pp join business b on b.id = pp.managed_by_business_id
                where pp.user_id = :u
                """).param("u", userId).query((rs, n) -> new ManagedBy(rs.getObject(1, UUID.class), rs.getString(2))).optional();
    }

    /** Las cuentas gestionadas no tienen plan, espacio independiente ni historial propios. */
    public void requireSelfManaged(UUID userId) {
        of(userId).ifPresent(m -> {
            throw new ApiException(HttpStatus.CONFLICT, "PROFILE_MANAGED_BY_BUSINESS",
                    "Tu perfil lo gestiona " + m.businessName() + ". Pídele a ese negocio los cambios.");
        });
    }
}
