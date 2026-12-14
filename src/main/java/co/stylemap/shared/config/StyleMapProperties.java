package co.stylemap.shared.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * Propiedades propias de StyleMap ({@code stylemap.*}).
 *
 * @param defaultTimezone zona horaria IANA por defecto para reglas de negocio (timestamps siempre en UTC)
 * @param defaultCurrency moneda ISO 4217 por defecto
 * @param defaultLocale   locale por defecto de textos y notificaciones
 * @param cors            allowlist CORS
 */
@ConfigurationProperties(prefix = "stylemap")
public record StyleMapProperties(
        @DefaultValue("America/Bogota") String defaultTimezone,
        @DefaultValue("COP") String defaultCurrency,
        @DefaultValue("es-CO") String defaultLocale,
        @DefaultValue Cors cors) {

    public record Cors(@DefaultValue("http://localhost:4280") List<String> allowedOrigins) {
    }
}
