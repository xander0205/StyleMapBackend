package co.stylemap.organizations.interfaces;

import co.stylemap.accesscontrol.domain.Role;
import co.stylemap.organizations.application.OrganizationModels.BranchView;
import co.stylemap.organizations.application.OrganizationModels.BrandView;
import co.stylemap.organizations.application.OrganizationModels.BusinessView;
import co.stylemap.organizations.application.OrganizationModels.OrganizationView;
import co.stylemap.organizations.application.OrganizationService;
import co.stylemap.organizations.application.OrganizationService.BranchChanges;
import co.stylemap.organizations.application.OrganizationService.NewBranch;
import co.stylemap.shared.security.CurrentUser;
import co.stylemap.shared.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.MediaType;
import java.io.IOException;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Organizations")
public class OrganizationController {

    private final OrganizationService service;
    private final String androidAppUrl;

    public OrganizationController(OrganizationService service,
            @org.springframework.beans.factory.annotation.Value("${stylemap.public-android-app-url:}") String androidAppUrl) {
        this.service = service;
        this.androidAppUrl = androidAppUrl;
    }

    public record NameRequest(@NotBlank @Size(max = 150) String name) {
    }

    public record NewBusinessRequest(@NotBlank @Size(max = 150) String name, @Size(max = 200) String legalName,
            @Size(max = 30) String taxId, UUID brandId) {
    }

    public record NewBranchRequest(@NotBlank @Size(max = 150) String name, @NotBlank @Size(max = 250) String addressLine,
            @Size(max = 100) String city, @Size(max = 80) String cityId, @Size(max = 64) String timezone,
            Boolean appointmentsEnabled, Boolean queueEnabled) {
    }

    public record UpdateBranchRequest(@Size(max = 150) String name, Boolean appointmentsEnabled, Boolean queueEnabled,
            Boolean onlineBookingEnabled, @Size(max = 60) String slug, @Size(max = 250) String addressLine,
            @Size(max = 100) String city, @Size(max = 80) String cityId, @Size(max = 30) String phone,
            java.math.BigDecimal latitude, java.math.BigDecimal longitude, Boolean clearLocation) {
    }

    public record StaffRequest(@NotBlank @Email String email, @NotNull Role role) {
    }

    @PostMapping("/organizations")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear organizacion (multi-marca)", operationId = "createOrganization")
    public OrganizationView createOrganization(@Valid @RequestBody NameRequest req) {
        return service.createOrganization(CurrentUser.id(), req.name());
    }

    @GetMapping("/organizations/{id}")
    @Operation(operationId = "getOrganization")
    public OrganizationView getOrganization(@PathVariable UUID id) {
        return service.getOrganization(CurrentUser.id(), id);
    }

    @PostMapping("/organizations/{id}/brands")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createBrand")
    public BrandView createBrand(@PathVariable UUID id, @Valid @RequestBody NameRequest req) {
        return service.createBrand(CurrentUser.id(), id, req.name());
    }

    @GetMapping("/organizations/{id}/brands")
    @Operation(operationId = "listBrands")
    public List<BrandView> listBrands(@PathVariable UUID id) {
        return service.listBrands(CurrentUser.id(), id);
    }

    @PostMapping("/businesses")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear negocio (independiente o bajo una marca)", operationId = "createBusiness")
    public BusinessView createBusiness(@Valid @RequestBody NewBusinessRequest req) {
        return service.createBusiness(CurrentUser.id(), req.name(), req.legalName(), req.taxId(), req.brandId());
    }

    @GetMapping("/businesses")
    @Operation(summary = "Negocios donde tengo un rol", operationId = "listMyBusinesses")
    public List<BusinessView> listBusinesses() {
        return service.listMyBusinesses(CurrentUser.id());
    }

    @GetMapping("/businesses/{id}")
    @Operation(operationId = "getBusiness")
    public BusinessView getBusiness(@PathVariable UUID id) {
        return service.getBusiness(CurrentUser.id(), id);
    }

    @PutMapping(value = "/businesses/{id}/logo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Subir o reemplazar el logo del negocio (PNG o JPG, maximo 5 MB)", operationId = "setBusinessLogo")
    public BusinessView setLogo(@PathVariable UUID id, @RequestParam("file") MultipartFile file) throws IOException {
        return service.setLogo(CurrentUser.id(), id, file.getBytes());
    }

    @DeleteMapping("/businesses/{id}/logo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Quitar el logo del negocio", operationId = "removeBusinessLogo")
    public void removeLogo(@PathVariable UUID id) {
        service.removeLogo(CurrentUser.id(), id);
    }

    @PostMapping("/businesses/{id}/branches")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear sede (crea su contexto operativo)", operationId = "createBranch")
    public BranchView createBranch(@PathVariable UUID id, @Valid @RequestBody NewBranchRequest req) {
        return service.createBranch(CurrentUser.id(), id, new NewBranch(req.name(), req.addressLine(), req.city(),
                req.cityId(), req.timezone(), req.appointmentsEnabled(), req.queueEnabled()));
    }

    @GetMapping("/businesses/{id}/branches")
    @Operation(operationId = "listBranches")
    public List<BranchView> listBranches(@PathVariable UUID id) {
        return service.listBranches(CurrentUser.id(), id);
    }

    public record BranchLink(UUID branchId, String slug) {
    }

    @GetMapping("/public/branch-links/{slug}")
    @Operation(summary = "Resuelve el enlace corto de una sede (/s/<slug>, el de los QR)", operationId = "resolveBranchLink")
    public BranchLink branchLink(@PathVariable String slug) {
        return new BranchLink(service.branchBySlug(slug), slug.trim().toLowerCase(java.util.Locale.ROOT));
    }

    public record AppLinks(String androidAppUrl) {
    }

    /** Enlace de descarga de la app Android (vacio si aun no se publica): la web lo ofrece en la ficha de la sede. */
    @GetMapping("/public/app-links")
    @Operation(summary = "Enlaces de descarga de las apps", operationId = "appLinks")
    public AppLinks appLinks() {
        return new AppLinks(androidAppUrl == null || androidAppUrl.isBlank() ? null : androidAppUrl.trim());
    }

    @GetMapping("/branches/{id}")
    @Operation(operationId = "getBranch")
    public ResponseEntity<BranchView> getBranch(@PathVariable UUID id) {
        BranchView b = service.getBranch(CurrentUser.id(), id);
        return ResponseEntity.ok().eTag(Long.toString(b.version())).body(b);
    }

    @PatchMapping("/branches/{id}")
    @Operation(summary = "Actualizar sede (requiere If-Match con la version)", operationId = "updateBranch")
    public ResponseEntity<BranchView> updateBranch(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody UpdateBranchRequest req) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "IF_MATCH_REQUIRED", "Falta la cabecera If-Match.");
        }
        long version;
        try {
            version = Long.parseLong(ifMatch.replace("W/", "").replace("\"", "").trim());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "VERSION_CONFLICT", "Version no valida.");
        }
        BranchView b = service.updateBranch(CurrentUser.id(), id, version, new BranchChanges(req.name(),
                req.appointmentsEnabled(), req.queueEnabled(), req.onlineBookingEnabled(), req.slug(), req.addressLine(),
                req.city(), req.cityId(), req.phone(), req.latitude(), req.longitude(), req.clearLocation()));
        return ResponseEntity.ok().eTag(Long.toString(b.version())).body(b);
    }

    @PostMapping("/branches/{id}/staff")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Asignar rol de sede a un usuario", operationId = "assignBranchStaff")
    public void assignStaff(@PathVariable UUID id, @Valid @RequestBody StaffRequest req) {
        service.assignBranchStaff(CurrentUser.id(), id, req.email(), req.role());
    }
}
