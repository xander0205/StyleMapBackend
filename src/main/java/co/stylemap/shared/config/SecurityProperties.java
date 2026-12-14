package co.stylemap.shared.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * {@code stylemap.security.*}
 *
 * @param jwtSecret           secreto HMAC (Base64, minimo 32 bytes). Obligatorio; nunca en Git.
 * @param accessTokenTtl      vida del access token (corto)
 * @param refreshTokenTtl     vida del refresh token rotatorio
 * @param cookieSecure        atributo Secure de la cookie de refresh (true en cualquier entorno con TLS)
 * @param loginMaxAttempts    intentos de login/registro por ventana, por IP y por email
 * @param loginWindow         ventana del rate limiting
 */
@ConfigurationProperties(prefix = "stylemap.security")
public record SecurityProperties(
        String jwtSecret,
        @DefaultValue("10m") Duration accessTokenTtl,
        @DefaultValue("30d") Duration refreshTokenTtl,
        @DefaultValue("true") boolean cookieSecure,
        @DefaultValue("10") int loginMaxAttempts,
        @DefaultValue("5m") Duration loginWindow) {
}
