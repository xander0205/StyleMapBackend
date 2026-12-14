package co.stylemap.identity.interfaces;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.identity.application.AuthService;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import co.stylemap.identity.application.ContactService;
import co.stylemap.identity.application.ContactService.Contact;
import co.stylemap.identity.application.ContactService.ContactChange;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/me")
@Tag(name = "Me")
public class MeController {

    private final AuthService auth;
    private final AccessPolicy access;
    private final co.stylemap.professionals.application.ProfessionalWorkService work;

    private final ContactService contact;

    public MeController(AuthService auth, AccessPolicy access,
            co.stylemap.professionals.application.ProfessionalWorkService work, ContactService contact) {
        this.contact = contact;
        this.work = work;
        this.auth = auth;
        this.access = access;
    }

    @GetMapping
    @Operation(summary = "Perfil y roles del usuario autenticado", operationId = "getMe")
    public Map<String, Object> me() {
        UUID userId = CurrentUser.id();
        Map<String, Object> result = new HashMap<>(auth.describe(userId));
        result.put("roles", access.assignmentsOf(userId));
        var flags = work.flags(userId);
        // Solo para armar el menu; la autorizacion real se decide en cada endpoint.
        result.put("professional", flags.professional());
        result.put("independent", flags.independent());
        return result;
    }

    @GetMapping("/contact")
    @Operation(summary = "Mis datos de contacto (telefono, direccion, correo alterno)", operationId = "getMyContact")
    public Contact myContact() {
        return contact.mine(CurrentUser.id());
    }

    @PutMapping("/contact")
    @Operation(summary = "Actualizar mis datos de contacto; el correo de la cuenta no cambia", operationId = "updateMyContact")
    public Contact updateContact(@RequestBody ContactChange change) {
        return contact.update(CurrentUser.id(), change);
    }
}
