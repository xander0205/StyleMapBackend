package co.stylemap.shared.security;

import co.stylemap.shared.config.StyleMapProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.time.Duration;
import java.util.List;

/**
 * Configuracion base de seguridad (Fase 1).
 *
 * <p>Deny-by-default: solo health, documentacion OpenAPI e informacion del sistema son publicos.
 * Todo lo demas exige un access token JWT valido (ADR-0007); la autorizacion fina la hace AccessPolicy.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .cors(cors -> {})
            // API stateless con Bearer: CSRF de Spring no aplica. La unica cookie (refresh, Path=/api/v1/auth) va con
            // SameSite=Strict y el endpoint exige la cabecera X-Requested-With (ver AuthController).
            .csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable())
            .logout(l -> l.disable())
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .headers(h -> h
                .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'self'; frame-ancestors 'none'"))
                .frameOptions(f -> f.deny())
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                .permissionsPolicyHeader(p -> p.policy("camera=(), microphone=(), geolocation=(self), payment=()")))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                // Metricas: nunca por el puerto publico (cualquier usuario con sesion podria leerlas). Se leen por el
                // puerto de administracion interno (MANAGEMENT_PORT), ver managementChain.
                .requestMatchers("/actuator/**").denyAll()
                .requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/system/info", "/api/v1/specialties", "/api/v1/public/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/activate",
                        "/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/v1/payments/webhooks/*").permitAll()
                .requestMatchers("/error").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(rs -> rs.jwt(jwt -> {}));
        return http.build();
    }

    /**
     * Puerto de administracion interno (MANAGEMENT_PORT distinto de SERVER_PORT): expone metricas solo dentro de la red
     * privada (no se publica en el proxy ni en el balanceador). Con el mismo puerto, esta cadena no aplica.
     */
    @Bean
    @Order(0)
    SecurityFilterChain managementChain(HttpSecurity http,
            @Value("${management.server.port:${server.port:8080}}") int managementPort,
            @Value("${server.port:8080}") int serverPort) throws Exception {
        http.securityMatcher(request -> managementPort != serverPort && request.getLocalPort() == managementPort)
            .csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/**").permitAll()
                .anyRequest().denyAll());
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(StyleMapProperties props) {
        CorsConfiguration cfg = new CorsConfiguration();
        cfg.setAllowedOrigins(props.cors().allowedOrigins());
        cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cfg.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "If-Match", "X-Request-Id"));
        cfg.setExposedHeaders(List.of("X-Request-Id", "ETag", "Location"));
        cfg.setAllowCredentials(false);
        cfg.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cfg);
        return source;
    }

    /** Delegating encoder: Argon2id por defecto en Spring Security moderno, con migracion transparente de hashes. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** La autenticacion es por JWT propio: no hay login por usuario/contrasena de Spring ni usuario generado. */
    @Bean
    UserDetailsService noUsersYet() {
        return username -> {
            throw new UsernameNotFoundException("Autenticacion no disponible todavia");
        };
    }
}
