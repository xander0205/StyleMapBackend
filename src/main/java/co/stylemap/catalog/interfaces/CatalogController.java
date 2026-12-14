package co.stylemap.catalog.interfaces;

import co.stylemap.catalog.application.CatalogService;
import co.stylemap.catalog.application.CatalogService.BranchOffering;
import co.stylemap.catalog.application.CatalogService.CategoryView;
import co.stylemap.catalog.application.CatalogService.NewService;
import co.stylemap.catalog.application.CatalogService.PublicService;
import co.stylemap.catalog.application.CatalogService.ServiceChanges;
import co.stylemap.catalog.application.CatalogService.ServiceView;
import co.stylemap.shared.security.CurrentUser;
import co.stylemap.shared.web.ApiException;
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
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Catalog")
public class CatalogController {

    private final CatalogService catalog;

    public CatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    public record CategoryRequest(@NotBlank @Size(max = 100) String name, @Min(0) @Max(10_000) Integer sortOrder) {
    }

    public record ServiceRequest(UUID categoryId, @NotBlank @Size(max = 120) String name,
            @Size(max = 1000) String description, @Min(5) @Max(720) int durationMinutes,
            @Min(0) @Max(240) Integer bufferBeforeMin, @Min(0) @Max(240) Integer bufferAfterMin,
            @NotNull @DecimalMin("0") @DecimalMax("9999999999.99") @Digits(integer = 10, fraction = 2) BigDecimal basePrice,
            @Size(max = 3) String currency) {
    }

    public record ServicePatch(@Size(max = 120) String name, @Size(max = 1000) String description,
            @Min(5) @Max(720) Integer durationMinutes, @Min(0) @Max(240) Integer bufferBeforeMin,
            @Min(0) @Max(240) Integer bufferAfterMin,
            @DecimalMin("0") @DecimalMax("9999999999.99") @Digits(integer = 10, fraction = 2) BigDecimal basePrice,
            Boolean active) {
    }

    public record OfferingRequest(@DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal priceOverride,
            @Min(5) @Max(720) Integer durationOverride, Boolean active) {
    }

    @PostMapping("/businesses/{id}/service-categories")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createServiceCategory")
    public CategoryView createCategory(@PathVariable UUID id, @Valid @RequestBody CategoryRequest req) {
        return catalog.createCategory(CurrentUser.id(), id, req.name(), req.sortOrder() == null ? 0 : req.sortOrder());
    }

    @GetMapping("/businesses/{id}/service-categories")
    @Operation(operationId = "listServiceCategories")
    public List<CategoryView> listCategories(@PathVariable UUID id) {
        return catalog.listCategories(CurrentUser.id(), id);
    }

    @PostMapping("/businesses/{id}/services")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createService")
    public ServiceView createService(@PathVariable UUID id, @Valid @RequestBody ServiceRequest req) {
        return catalog.createService(CurrentUser.id(), id, new NewService(req.categoryId(), req.name(), req.description(),
                req.durationMinutes(), req.bufferBeforeMin(), req.bufferAfterMin(), req.basePrice(), req.currency()));
    }

    @GetMapping("/businesses/{id}/services")
    @Operation(operationId = "listServices")
    public List<ServiceView> listServices(@PathVariable UUID id) {
        return catalog.listServices(CurrentUser.id(), id);
    }

    @PatchMapping("/services/{id}")
    @Operation(summary = "Actualizar servicio (requiere If-Match con la version)", operationId = "updateService")
    public ResponseEntity<ServiceView> updateService(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String ifMatch, @Valid @RequestBody ServicePatch req) {
        ServiceView s = catalog.updateService(CurrentUser.id(), id, version(ifMatch), new ServiceChanges(req.name(),
                req.description(), req.durationMinutes(), req.bufferBeforeMin(), req.bufferAfterMin(), req.basePrice(),
                req.active()));
        return ResponseEntity.ok().eTag(Long.toString(s.version())).body(s);
    }

    @PutMapping("/branches/{branchId}/services/{serviceId}")
    @Operation(summary = "Ofrecer (o retirar) un servicio en la sede con precio/duracion propios opcionales",
            operationId = "setBranchOffering")
    public BranchOffering setOffering(@PathVariable UUID branchId, @PathVariable UUID serviceId,
            @Valid @RequestBody OfferingRequest req) {
        return catalog.setBranchOffering(CurrentUser.id(), branchId, serviceId, req.priceOverride(), req.durationOverride(),
                req.active() == null || req.active());
    }

    @GetMapping("/branches/{branchId}/services")
    @Operation(operationId = "listBranchOfferings")
    public List<BranchOffering> listOfferings(@PathVariable UUID branchId) {
        return catalog.listBranchOfferings(CurrentUser.id(), branchId);
    }

    @GetMapping("/public/branches")
    @Operation(summary = "Directorio minimo de sedes activas", operationId = "listPublicBranches")
    public List<CatalogService.PublicBranch> publicBranches() {
        return catalog.publicBranches();
    }

    @GetMapping("/public/branches/{branchId}/catalog")
    @Operation(summary = "Catalogo publico de la sede con precios efectivos", operationId = "getPublicBranchCatalog")
    public List<PublicService> publicCatalog(@PathVariable UUID branchId) {
        return catalog.publicCatalog(branchId);
    }

    static long version(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "IF_MATCH_REQUIRED", "Falta la cabecera If-Match.");
        }
        try {
            return Long.parseLong(ifMatch.replace("W/", "").replace("\"", "").trim());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "VERSION_CONFLICT", "Version no valida.");
        }
    }
}
