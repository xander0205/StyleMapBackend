package co.stylemap.shared.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Revision al arrancar fuera de los perfiles local/test: impide subir a un entorno real con datos demo o con la cookie
 * de sesion sin Secure, y advierte de configuraciones de desarrollo (documentacion abierta, CORS a localhost).
 * El secreto JWT ya lo valida JwtConfig (minimo 32 bytes).
 */
@Component
public class ProductionGuard {

    private static final Logger log = LoggerFactory.getLogger(ProductionGuard.class);

    public ProductionGuard(Environment env) {
        if (env.acceptsProfiles(Profiles.of("local", "test"))) {
            return;
        }
        List<String> errors = check(env);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Configuracion insegura para un entorno real: " + String.join("; ", errors));
        }
        if (env.getProperty("springdoc.api-docs.enabled", Boolean.class, true)) {
            log.warn("La documentacion OpenAPI/Swagger esta publica. En produccion usa API_DOCS_ENABLED=false.");
        }
        if ("simulated".equals(env.getProperty("stylemap.payments.provider", "simulated"))) {
            log.warn("PAYMENTS_PROVIDER=simulated: cualquier usuario puede aprobar su propio pago en el banco simulado. "
                    + "Usalo solo en pruebas cerradas; con Wompi usa PAYMENTS_PROVIDER=wompi.");
        }
        if (env.getProperty("stylemap.cors.allowed-origins", "").contains("localhost")) {
            log.warn("CORS_ALLOWED_ORIGINS incluye localhost. En produccion deja solo el dominio real (https).");
        }
    }

    static List<String> check(Environment env) {
        List<String> errors = new ArrayList<>();
        if (env.getProperty("stylemap.demo.seed", Boolean.class, false)) {
            errors.add("DEMO_SEED debe ser false (las cuentas demo tienen clave conocida)");
        }
        if (!env.getProperty("stylemap.security.cookie-secure", Boolean.class, true)) {
            errors.add("COOKIE_SECURE debe ser true (la cookie de sesion solo debe viajar por HTTPS)");
        }
        return errors;
    }
}
