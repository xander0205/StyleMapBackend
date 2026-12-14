package co.stylemap.professionals.interfaces;

import co.stylemap.professionals.application.ManagedProfessionalService;
import co.stylemap.professionals.application.ManagedProfessionalService.ManagedView;
import co.stylemap.professionals.application.ManagedProfessionalService.NewManaged;
import co.stylemap.professionals.application.ProfessionalProfileService.PortfolioItem;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/businesses/{id}/managed-professionals")
@Tag(name = "Profesionales gestionados por el negocio")
public class ManagedProfessionalController {

    public record CreateRequest(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 150) String fullName,
            @Size(max = 120) String displayName, @Size(max = 160) String headline, @Size(max = 2000) String bio,
            List<String> specialties) {
    }

    public record UpdateRequest(@NotBlank @Size(max = 120) String displayName, @Size(max = 160) String headline,
            @Size(max = 2000) String bio, boolean publicProfileEnabled, List<String> specialties) {
    }

    public record PortfolioRequest(@NotBlank @Size(max = 120) String title, @Size(max = 500) String description,
            @NotBlank @Size(max = 500) String imageUrl) {
    }

    private final ManagedProfessionalService managed;

    public ManagedProfessionalController(ManagedProfessionalService managed) {
        this.managed = managed;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Crear profesional con correo corporativo (o invitar si el correo ya tiene cuenta)", operationId = "createManaged")
    public Map<String, String> create(@PathVariable UUID id, @Valid @RequestBody CreateRequest req) {
        managed.create(CurrentUser.id(), id, new NewManaged(req.email(), req.fullName(), req.displayName(), req.headline(),
                req.bio(), req.specialties()));
        return Map.of("message", "Si el correo no tenía cuenta, creamos el perfil y enviamos el enlace de activación; "
                + "si ya tenía, le enviamos la invitación.");
    }

    @GetMapping
    @Operation(summary = "Perfiles que gestiona el negocio", operationId = "listManaged")
    public List<ManagedView> list(@PathVariable UUID id) {
        return managed.list(CurrentUser.id(), id);
    }

    @PutMapping("/{userId}")
    @Operation(summary = "Editar el perfil gestionado", operationId = "updateManaged")
    public ManagedView update(@PathVariable UUID id, @PathVariable UUID userId, @Valid @RequestBody UpdateRequest req) {
        return managed.update(CurrentUser.id(), id, userId, req.displayName(), req.headline(), req.bio(),
                req.publicProfileEnabled(), req.specialties());
    }

    @PostMapping("/{userId}/portfolio")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Agregar foto al portafolio del perfil gestionado", operationId = "addManagedPortfolio")
    public PortfolioItem addPortfolio(@PathVariable UUID id, @PathVariable UUID userId, @Valid @RequestBody PortfolioRequest req) {
        return managed.addPortfolio(CurrentUser.id(), id, userId, req.title(), req.description(), req.imageUrl());
    }

    @DeleteMapping("/{userId}/portfolio/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Quitar foto del portafolio del perfil gestionado", operationId = "deleteManagedPortfolio")
    public void deletePortfolio(@PathVariable UUID id, @PathVariable UUID userId, @PathVariable UUID itemId) {
        managed.deletePortfolio(CurrentUser.id(), id, userId, itemId);
    }

    @PutMapping(value = "/{userId}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Subir o reemplazar la foto del perfil gestionado (PNG o JPG)", operationId = "setManagedPhoto")
    public ManagedView setPhoto(@PathVariable UUID id, @PathVariable UUID userId, @RequestParam("file") MultipartFile file)
            throws IOException {
        return managed.setPhoto(CurrentUser.id(), id, userId, file.getBytes());
    }

    @DeleteMapping("/{userId}/photo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Quitar la foto del perfil gestionado", operationId = "removeManagedPhoto")
    public void removePhoto(@PathVariable UUID id, @PathVariable UUID userId) {
        managed.removePhoto(CurrentUser.id(), id, userId);
    }

    @PostMapping("/{userId}/activation")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Reenviar enlace de activación", operationId = "resendActivation")
    public void resend(@PathVariable UUID id, @PathVariable UUID userId) {
        managed.resendActivation(CurrentUser.id(), id, userId);
    }
}
