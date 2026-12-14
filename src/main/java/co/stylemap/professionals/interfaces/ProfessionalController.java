package co.stylemap.professionals.interfaces;

import co.stylemap.catalog.application.IndependentCatalogService;
import co.stylemap.catalog.application.IndependentCatalogService.IndependentServiceView;
import co.stylemap.professionals.application.EngagementService;
import co.stylemap.professionals.application.EngagementService.MyEngagement;
import co.stylemap.professionals.application.ProfessionalProfileService;
import co.stylemap.professionals.application.ProfessionalProfileService.PortfolioItem;
import co.stylemap.professionals.application.ProfessionalProfileService.ProfileView;
import co.stylemap.professionals.application.ProfessionalProfileService.PublicProfile;
import co.stylemap.professionals.application.ProfessionalProfileService.Specialty;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Professionals")
public class ProfessionalController {

    private final ProfessionalProfileService profiles;
    private final EngagementService engagements;
    private final IndependentCatalogService independent;
    private final co.stylemap.professionals.application.ProfessionalWorkService work;

    public ProfessionalController(ProfessionalProfileService profiles, EngagementService engagements,
            IndependentCatalogService independent, co.stylemap.professionals.application.ProfessionalWorkService work) {
        this.work = work;
        this.profiles = profiles;
        this.engagements = engagements;
        this.independent = independent;
    }

    public record ProfileRequest(@NotBlank @Size(max = 120) String displayName, @Size(max = 160) String headline,
            @Size(max = 2000) String bio, Boolean publicProfileEnabled, @Size(max = 12) List<String> specialties) {
    }

    public record PortfolioRequest(@NotBlank @Size(max = 120) String title, @Size(max = 500) String description,
            @NotBlank @Size(max = 500) String imageUrl) {
    }

    public record IndependentServiceRequest(@NotBlank @Size(max = 120) String name, @Size(max = 1000) String description,
            @Min(5) @Max(720) int durationMinutes,
            @NotNull @DecimalMin("0") @DecimalMax("9999999999.99") @Digits(integer = 10, fraction = 2) BigDecimal price,
            @Size(max = 3) String currency) {
    }

    @GetMapping("/specialties")
    @Operation(summary = "Catalogo de especialidades (publico)", operationId = "listSpecialties")
    public List<Specialty> specialties() {
        return profiles.specialties();
    }

    @PutMapping("/me/professional-profile")
    @Operation(summary = "Crear o actualizar mi perfil profesional", operationId = "saveMyProfessionalProfile")
    public ProfileView saveProfile(@Valid @RequestBody ProfileRequest req) {
        return profiles.upsert(CurrentUser.id(), req.displayName(), req.headline(), req.bio(), Boolean.TRUE.equals(req.publicProfileEnabled()),
                req.specialties());
    }

    @GetMapping("/me/professional-profile")
    @Operation(operationId = "getMyProfessionalProfile")
    public ProfileView myProfile() {
        return profiles.mine(CurrentUser.id());
    }

    @PutMapping(value = "/me/professional-profile/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Subir o reemplazar mi foto de perfil (PNG o JPG, maximo 5 MB)", operationId = "setMyPhoto")
    public ProfileView setPhoto(@RequestParam("file") MultipartFile file) throws IOException {
        return profiles.setMyPhoto(CurrentUser.id(), file.getBytes());
    }

    @DeleteMapping("/me/professional-profile/photo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Quitar mi foto de perfil", operationId = "removeMyPhoto")
    public void removePhoto() {
        profiles.removeMyPhoto(CurrentUser.id());
    }

    @PostMapping("/me/professional-profile/portfolio")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "addPortfolioItem")
    public PortfolioItem addPortfolio(@Valid @RequestBody PortfolioRequest req) {
        return profiles.addPortfolioItem(CurrentUser.id(), req.title(), req.description(), req.imageUrl());
    }

    @DeleteMapping("/me/professional-profile/portfolio/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deletePortfolioItem")
    public void deletePortfolio(@PathVariable UUID itemId) {
        profiles.deletePortfolioItem(CurrentUser.id(), itemId);
    }

    @GetMapping("/me/engagements")
    @Operation(summary = "Mis vinculos con negocios (solo los ve el profesional)", operationId = "listMyEngagements")
    public List<MyEngagement> myEngagements() {
        return engagements.mine(CurrentUser.id());
    }

    @GetMapping("/me/engagements/{id}/relationship")
    @Operation(summary = "Mi relacion con un negocio: sedes, servicios, jornadas, citas y valor atendido",
            operationId = "getMyEngagementRelationship")
    public co.stylemap.professionals.application.ProfessionalWorkService.Relationship relationship(@PathVariable UUID id) {
        return work.relationship(CurrentUser.id(), id);
    }

    @GetMapping("/me/professional-history")
    @Operation(summary = "Mi historial de atenciones (todas o solo independiente)", operationId = "getMyProfessionalHistory")
    public List<co.stylemap.professionals.application.ProfessionalWorkService.HistoryItem> history(
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false") boolean independentOnly,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "50") int limit) {
        return work.history(CurrentUser.id(), independentOnly, limit);
    }

    @PostMapping("/me/engagements/{id}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "acceptEngagement")
    public void accept(@PathVariable UUID id) {
        engagements.respond(CurrentUser.id(), id, true);
    }

    @PostMapping("/me/engagements/{id}/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "declineEngagement")
    public void decline(@PathVariable UUID id) {
        engagements.respond(CurrentUser.id(), id, false);
    }

    @PostMapping("/me/engagements/{id}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "leaveEngagement")
    public void leave(@PathVariable UUID id) {
        engagements.leave(CurrentUser.id(), id);
    }

    @PostMapping("/me/independent-workspace/services")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear servicio en mi espacio independiente", operationId = "createIndependentService")
    public IndependentServiceView createIndependentService(@Valid @RequestBody IndependentServiceRequest req) {
        return independent.create(CurrentUser.id(), req.name(), req.description(), req.durationMinutes(), req.price(),
                req.currency());
    }

    @GetMapping("/me/independent-workspace/services")
    @Operation(operationId = "listMyIndependentServices")
    public List<IndependentServiceView> myIndependentServices() {
        return independent.mine(CurrentUser.id());
    }

    @GetMapping("/public/professionals/{userId}")
    @Operation(summary = "Perfil publico del profesional (sin vinculos ni agenda)", operationId = "getPublicProfessional")
    public PublicProfile publicProfile(@PathVariable UUID userId) {
        return profiles.publicProfile(userId);
    }

    @GetMapping("/public/professionals/{userId}/independent-services")
    @Operation(operationId = "listPublicIndependentServices")
    public List<IndependentServiceView> publicIndependentServices(@PathVariable UUID userId) {
        return independent.publicFor(userId);
    }
}
