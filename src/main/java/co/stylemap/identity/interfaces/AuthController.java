package co.stylemap.identity.interfaces;

import co.stylemap.identity.application.AuthService;
import co.stylemap.identity.application.AuthService.Tokens;
import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.identity.application.PrivacyConsentService;
import co.stylemap.identity.application.PrivacyConsentService.Consent;
import co.stylemap.shared.config.SecurityProperties;
import co.stylemap.shared.security.ClientIp;
import co.stylemap.shared.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;

/**
 * Autenticacion (ADR-0007).
 * <ul>
 *   <li>Web: el refresh token viaja solo en cookie HttpOnly + SameSite=Strict limitada a /api/v1/auth. Para
 *   refresh/logout con cookie se exige la cabecera {@code X-Requested-With} (defensa CSRF adicional).</li>
 *   <li>Movil: envia {@code X-Client-Type: mobile}; recibe el refresh token en el cuerpo y lo guarda en SecureStore.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth")
public class AuthController {

    static final String COOKIE = "sm_rt";
    private static final String COOKIE_PATH = "/api/v1/auth";

    private final AuthService auth;
    private final LoginRateLimiter limiter;
    private final SecurityProperties props;
    private final PrivacyConsentService legal;

    public AuthController(AuthService auth, LoginRateLimiter limiter, SecurityProperties props, PrivacyConsentService legal) {
        this.legal = legal;
        this.auth = auth;
        this.limiter = limiter;
        this.props = props;
    }

    public record RegisterRequest(@NotBlank @Email @Size(max = 254) String email,
                                  @NotBlank @Size(min = 10, max = 128) String password,
                                  @NotBlank @Size(max = 150) String fullName,
                                  // Habeas Data: autorizacion expresa (en la web y la app la casilla no viene marcada).
                                  Boolean acceptPrivacyPolicy,
                                  // Prueba piloto: aceptacion de sus terminos, aparte (obligatoria mientras el piloto este activo).
                                  Boolean acceptPilotTerms) {
    }

    public record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 128) String password) {
    }

    public record ActivateRequest(@NotBlank @Size(max = 200) String token, @NotBlank @Size(min = 10, max = 128) String password) {
    }

    public record RefreshRequest(String refreshToken) {
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresIn, String refreshToken) {
    }

    @PostMapping("/register")
    @Operation(summary = "Registrar cuenta (respuesta identica exista o no el correo)", operationId = "register")
    public ResponseEntity<Map<String, String>> register(@Valid @RequestBody RegisterRequest req, HttpServletRequest http,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType) {
        if (!Boolean.TRUE.equals(req.acceptPrivacyPolicy())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRIVACY_CONSENT_REQUIRED",
                    "Para crear la cuenta debes autorizar el tratamiento de tus datos personales.");
        }
        if (legal.pilotEnabled() && !Boolean.TRUE.equals(req.acceptPilotTerms())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PILOT_TERMS_REQUIRED",
                    "Para crear la cuenta debes aceptar los términos de la prueba piloto.");
        }
        limiter.check("register:ip:" + ClientIp.of(http));
        auth.register(req.email(), req.password(), req.fullName(), Consent.of(clientType, ClientIp.of(http)));
        return ResponseEntity.accepted().body(Map.of("message",
                "Si el correo es valido, ya puedes iniciar sesion. Si ya tenias cuenta, te enviaremos un aviso."));
    }

    @PostMapping("/login")
    @Operation(summary = "Iniciar sesion", operationId = "login")
    public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest req, HttpServletRequest http,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType) {
        limiter.check("login:ip:" + ClientIp.of(http), "login:email:" + req.email().trim().toLowerCase());
        return respond(auth.login(req.email(), req.password()), clientType);
    }

    @PostMapping("/activate")
    @Operation(summary = "Activar cuenta creada por un negocio y elegir clave", operationId = "activate")
    public ResponseEntity<TokenResponse> activate(@Valid @RequestBody ActivateRequest req, HttpServletRequest http,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType) {
        limiter.check("activate:ip:" + ClientIp.of(http));
        return respond(auth.activate(req.token(), req.password()), clientType);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotar refresh token y obtener nuevo access token", operationId = "refresh")
    public ResponseEntity<TokenResponse> refresh(@RequestBody(required = false) RefreshRequest body,
            @CookieValue(value = COOKIE, required = false) String cookie,
            @RequestHeader(value = "X-Requested-With", required = false) String requestedWith,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType) {
        return respond(auth.refresh(resolveToken(body, cookie, requestedWith)), clientType);
    }

    @PostMapping("/logout")
    @Operation(summary = "Cerrar sesion (revoca la familia de tokens)", operationId = "logout")
    public ResponseEntity<Void> logout(@RequestBody(required = false) RefreshRequest body,
            @CookieValue(value = COOKIE, required = false) String cookie,
            @RequestHeader(value = "X-Requested-With", required = false) String requestedWith) {
        auth.logout(resolveToken(body, cookie, requestedWith));
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    private String resolveToken(RefreshRequest body, String cookie, String requestedWith) {
        if (body != null && body.refreshToken() != null && !body.refreshToken().isBlank()) {
            return body.refreshToken();
        }
        if (cookie != null && !cookie.isBlank()) {
            if (requestedWith == null || requestedWith.isBlank()) {
                throw new ApiException(HttpStatus.FORBIDDEN, "CSRF_HEADER_REQUIRED", "Solicitud no permitida.");
            }
            return cookie;
        }
        return null;
    }

    private ResponseEntity<TokenResponse> respond(Tokens t, String clientType) {
        boolean mobile = "mobile".equalsIgnoreCase(clientType);
        TokenResponse body = new TokenResponse(t.accessToken(), "Bearer", t.expiresInSeconds(), mobile ? t.refreshToken() : null);
        return ResponseEntity.status(HttpStatus.OK)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, cookie(t.refreshToken(), props.refreshTokenTtl()).toString())
                .body(body);
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE, value)
                .httpOnly(true)
                .secure(props.cookieSecure())
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }
}
