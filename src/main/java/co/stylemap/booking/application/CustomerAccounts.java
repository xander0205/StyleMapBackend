package co.stylemap.booking.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Quien reserva citas o toma turnos es un cliente o un profesional (que tambien puede ser cliente). Una cuenta de
 * negocio (duena, administradora o recepcion de un negocio) sin perfil profesional no reserva ni toma turnos: opera
 * su negocio, no es clienta de otros (decision de producto 2026-12-13).
 */
@Service
public class CustomerAccounts {

    private final JdbcClient jdbc;

    public CustomerAccounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isBusinessAccount(UUID user) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists(select 1 from user_role_assignment
                              where user_id = :u and revoked_at is null
                                and role_code in ('BUSINESS_OWNER', 'BUSINESS_ADMIN', 'BRANCH_ADMIN', 'BRANCH_RECEPTION'))
                   and not exists(select 1 from professional_profile where user_id = :u)
                """).param("u", user).query(Boolean.class).single());
    }

    public void requireCanBook(UUID actor) {
        if (isBusinessAccount(actor)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BUSINESS_ACCOUNT_CANNOT_BOOK",
                    "Las cuentas de negocio no reservan citas ni toman turnos. Usa una cuenta de cliente o de profesional.");
        }
    }
}
