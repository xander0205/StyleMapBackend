package co.stylemap.professionals.interfaces;

import co.stylemap.professionals.application.WorkHistoryService;
import co.stylemap.professionals.application.WorkHistoryService.BusinessClaim;
import co.stylemap.professionals.application.WorkHistoryService.Claim;
import co.stylemap.professionals.application.WorkHistoryService.Decision;
import co.stylemap.professionals.application.WorkHistoryService.NewClaim;
import co.stylemap.professionals.application.WorkHistoryService.PublicExperience;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Experiencia laboral verificada")
public class WorkHistoryController {

    public record ClaimRequest(@NotNull UUID businessId, @NotBlank @Size(max = 120) String roleTitle, @NotNull LocalDate startedOn,
            LocalDate endedOn) {
    }

    public record VisibilityRequest(boolean showBusiness, boolean showReview) {
    }

    public record VerifyRequest(LocalDate startedOn, LocalDate endedOn, @Min(1) @Max(5) Integer rating,
            @Size(max = 1000) String comment) {
    }

    public record RejectRequest(@Size(max = 300) String reason) {
    }

    public record ReviewRequest(@NotNull @Min(1) @Max(5) Integer rating, @Size(max = 1000) String comment) {
    }

    public record BusinessOption(UUID id, String name) {
    }

    private final WorkHistoryService work;
    private final JdbcClient jdbc;

    public WorkHistoryController(WorkHistoryService work, JdbcClient jdbc) {
        this.work = work;
        this.jdbc = jdbc;
    }

    @PostMapping("/me/work-history")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Pedir a un negocio que verifique mi experiencia", operationId = "requestWorkHistory")
    public Claim request(@Valid @RequestBody ClaimRequest req) {
        return work.request(CurrentUser.id(), new NewClaim(req.businessId(), req.roleTitle(), req.startedOn(), req.endedOn()));
    }

    @GetMapping("/me/work-history")
    @Operation(summary = "Mi experiencia laboral (solicitudes y verificadas)", operationId = "myWorkHistory")
    public List<Claim> mine() {
        return work.mine(CurrentUser.id());
    }

    @PutMapping("/me/work-history/{id}/visibility")
    @Operation(summary = "Elegir si se muestran el negocio y su reseña", operationId = "workHistoryVisibility")
    public Claim visibility(@PathVariable UUID id, @RequestBody VisibilityRequest req) {
        return work.visibility(CurrentUser.id(), id, req.showBusiness(), req.showReview());
    }

    @DeleteMapping("/me/work-history/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Retirar una solicitud o experiencia (queda en el historial)", operationId = "withdrawWorkHistory")
    public void withdraw(@PathVariable UUID id) {
        work.withdraw(CurrentUser.id(), id);
    }

    @GetMapping("/businesses/{id}/work-history-claims")
    @Operation(summary = "Solicitudes de experiencia dirigidas a mi negocio", operationId = "businessWorkHistory")
    public List<BusinessClaim> forBusiness(@PathVariable UUID id, @RequestParam(required = false) String status) {
        return work.forBusiness(CurrentUser.id(), id, status);
    }

    @PostMapping("/businesses/{id}/work-history-claims/{claimId}/verify")
    @Operation(summary = "Verificar (y opcionalmente reseñar) la experiencia", operationId = "verifyWorkHistory")
    public BusinessClaim verify(@PathVariable UUID id, @PathVariable UUID claimId, @Valid @RequestBody(required = false) VerifyRequest req) {
        return work.verify(CurrentUser.id(), id, claimId, req == null ? null
                : new Decision(req.startedOn(), req.endedOn(), req.rating(), req.comment(), null));
    }

    @PostMapping("/businesses/{id}/work-history-claims/{claimId}/reject")
    @Operation(summary = "Rechazar la solicitud", operationId = "rejectWorkHistory")
    public BusinessClaim reject(@PathVariable UUID id, @PathVariable UUID claimId, @Valid @RequestBody(required = false) RejectRequest req) {
        return work.reject(CurrentUser.id(), id, claimId, req == null ? null : req.reason());
    }

    @PutMapping("/businesses/{id}/work-history-claims/{claimId}/review")
    @Operation(summary = "Reseña del negocio sobre el trabajo del profesional", operationId = "reviewWorkHistory")
    public BusinessClaim review(@PathVariable UUID id, @PathVariable UUID claimId, @Valid @RequestBody ReviewRequest req) {
        return work.review(CurrentUser.id(), id, claimId, req.rating(), req.comment());
    }

    @GetMapping("/public/professionals/{userId}/experience")
    @Operation(summary = "Experiencia verificada que el profesional eligió mostrar", operationId = "publicExperience")
    public List<PublicExperience> publicExperience(@PathVariable UUID userId) {
        return work.publicFor(userId);
    }

    /** Para elegir el negocio al pedir la verificacion: solo nombre e id de negocios activos. */
    @GetMapping("/public/businesses")
    @Operation(summary = "Buscar negocios por nombre", operationId = "searchBusinesses")
    public List<BusinessOption> businesses(@RequestParam String q) {
        String term = q == null ? "" : q.strip().toLowerCase();
        if (term.length() < 2) {
            return List.of();
        }
        String pat = "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql("select id, name from business where status = 'ACTIVE' and lower(name) like :p order by name limit 20")
                .param("p", pat).query((rs, n) -> new BusinessOption(rs.getObject(1, UUID.class), rs.getString(2))).list();
    }
}
