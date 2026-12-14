package co.stylemap.notifications.interfaces;

import co.stylemap.notifications.application.PushTokenService;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Registro del telefono de la persona para notificaciones push (app movil con Expo). */
@RestController
@RequestMapping("/api/v1/me/push-tokens")
@Tag(name = "Notificaciones")
public class PushTokenController {

    public record PushTokenRequest(@NotBlank @Size(max = 255) String token, @NotBlank @Size(max = 10) String platform) {
    }

    private final PushTokenService tokens;

    public PushTokenController(PushTokenService tokens) {
        this.tokens = tokens;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Registrar el token push de este telefono (idempotente)", operationId = "registerPushToken")
    public void register(@Valid @RequestBody PushTokenRequest req) {
        tokens.register(CurrentUser.id(), req.token(), req.platform());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Quitar el token push de este telefono (al cerrar sesion)", operationId = "removePushToken")
    public void remove(@RequestParam String token) {
        tokens.remove(CurrentUser.id(), token);
    }
}
