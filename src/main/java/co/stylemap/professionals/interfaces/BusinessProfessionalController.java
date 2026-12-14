package co.stylemap.professionals.interfaces;

import co.stylemap.catalog.application.CatalogService;
import co.stylemap.professionals.application.EngagementService;
import co.stylemap.professionals.application.EngagementService.BusinessSideProfessional;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Business professionals")
public class BusinessProfessionalController {

    private final EngagementService engagements;
    private final CatalogService catalog;

    public BusinessProfessionalController(EngagementService engagements, CatalogService catalog) {
        this.engagements = engagements;
        this.catalog = catalog;
    }

    public record InviteRequest(@NotBlank @Email @Size(max = 254) String email) {
    }

    public record EndRequest(@Size(max = 300) String reason) {
    }

    public record ProfessionalServiceRequest(@DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal priceOverride,
            @Min(5) @Max(720) Integer durationOverride) {
    }

    @PostMapping("/businesses/{id}/professionals")
    @Operation(summary = "Invitar profesional por correo (respuesta identica exista o no)", operationId = "inviteProfessional")
    public ResponseEntity<Map<String, String>> invite(@PathVariable UUID id, @Valid @RequestBody InviteRequest req) {
        engagements.invite(CurrentUser.id(), id, req.email());
        return ResponseEntity.accepted().body(Map.of("message",
                "Si el correo corresponde a una cuenta de StyleMap, la persona vera la invitacion al ingresar."));
    }

    @GetMapping("/businesses/{id}/professionals")
    @Operation(summary = "Profesionales vinculados a ESTE negocio", operationId = "listBusinessProfessionals")
    public List<BusinessSideProfessional> list(@PathVariable UUID id) {
        return engagements.listForBusiness(CurrentUser.id(), id);
    }

    @PutMapping("/business-professionals/{id}/branches/{branchId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "assignProfessionalToBranch")
    public void assign(@PathVariable UUID id, @PathVariable UUID branchId) {
        engagements.assignToBranch(CurrentUser.id(), id, branchId);
    }

    @DeleteMapping("/business-professionals/{id}/branches/{branchId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "unassignProfessionalFromBranch")
    public void unassign(@PathVariable UUID id, @PathVariable UUID branchId) {
        engagements.unassignFromBranch(CurrentUser.id(), id, branchId);
    }

    @PostMapping("/business-professionals/{id}/end")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Terminar el vinculo con el profesional", operationId = "endEngagement")
    public void end(@PathVariable UUID id, @Valid @RequestBody(required = false) EndRequest req) {
        engagements.endByBusiness(CurrentUser.id(), id, req == null ? null : req.reason());
    }

    @PutMapping("/business-professionals/{id}/services/{serviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Habilitar un servicio para el profesional (precio/duracion propios opcionales)",
            operationId = "setProfessionalService")
    public void setService(@PathVariable UUID id, @PathVariable UUID serviceId,
            @Valid @RequestBody(required = false) ProfessionalServiceRequest req) {
        catalog.setProfessionalService(CurrentUser.id(), id, serviceId, req == null ? null : req.priceOverride(),
                req == null ? null : req.durationOverride());
    }

    @GetMapping("/business-professionals/{id}/services")
    @Operation(summary = "Servicios que realiza el profesional en ESTE negocio", operationId = "listProfessionalServices")
    public List<co.stylemap.catalog.application.CatalogService.ProfessionalServiceView> services(@PathVariable UUID id) {
        return catalog.professionalServices(CurrentUser.id(), id);
    }

    @DeleteMapping("/business-professionals/{id}/services/{serviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "removeProfessionalService")
    public void removeService(@PathVariable UUID id, @PathVariable UUID serviceId) {
        catalog.removeProfessionalService(CurrentUser.id(), id, serviceId);
    }
}
