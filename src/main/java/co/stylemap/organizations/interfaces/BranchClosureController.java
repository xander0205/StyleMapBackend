package co.stylemap.organizations.interfaces;

import co.stylemap.organizations.application.BranchClosureService;
import co.stylemap.organizations.application.BranchClosureService.ClosedBranch;
import co.stylemap.organizations.application.BranchClosureService.ClosureImpact;
import co.stylemap.organizations.application.BranchClosureService.ClosureRequest;
import co.stylemap.organizations.application.BranchClosureService.ClosureResult;
import co.stylemap.organizations.application.OrganizationModels.BranchView;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Cerrar (temporal o definitivamente), reabrir y avisar a los clientes de una sede. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Organizations")
public class BranchClosureController {

    private final BranchClosureService service;

    public BranchClosureController(BranchClosureService service) {
        this.service = service;
    }

    public record CloseBranchRequest(boolean permanent, LocalDate reopensOn, @Size(max = 140) String reason,
            @Size(max = 150) String confirmation) {
    }

    public record NoticeRequest(@Size(max = 300) String message) {
    }

    public record NoticeResult(int notified) {
    }

    @GetMapping("/branches/{id}/closure-impact")
    @Operation(summary = "Citas futuras y turnos activos de la sede (antes de cerrarla)", operationId = "branchClosureImpact")
    public ClosureImpact impact(@PathVariable UUID id) {
        return service.impact(CurrentUser.id(), id);
    }

    @PostMapping("/branches/{id}/close")
    @Operation(summary = "Cerrar la sede temporal o definitivamente (no cancela las citas existentes)", operationId = "closeBranch")
    public ClosureResult close(@PathVariable UUID id, @Valid @RequestBody CloseBranchRequest req) {
        return service.close(CurrentUser.id(), id, new ClosureRequest(req.permanent(), req.reopensOn(), req.reason(),
                req.confirmation()));
    }

    @PostMapping("/branches/{id}/reopen")
    @Operation(summary = "Reabrir la sede (si se cerró definitivamente, solo Plataforma)", operationId = "reopenBranch")
    public BranchView reopen(@PathVariable UUID id) {
        return service.reopen(CurrentUser.id(), id);
    }

    @PostMapping("/branches/{id}/closure-notice")
    @Operation(summary = "Avisar del cierre a los clientes con citas o turnos en la sede", operationId = "notifyBranchClosure")
    public NoticeResult notifyCustomers(@PathVariable UUID id, @Valid @RequestBody(required = false) NoticeRequest req) {
        return new NoticeResult(service.notifyCustomers(CurrentUser.id(), id, req == null ? null : req.message()));
    }

    @GetMapping("/platform/branches/closed")
    @Operation(summary = "Sedes cerradas definitivamente (Plataforma)", operationId = "closedBranches")
    public List<ClosedBranch> closed() {
        return service.permanentlyClosed(CurrentUser.id());
    }
}
