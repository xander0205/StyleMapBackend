package co.stylemap.billing.interfaces;

import co.stylemap.billing.application.BillingService;
import co.stylemap.billing.application.BillingService.ChangeResult;
import co.stylemap.billing.application.BillingService.Overview;
import co.stylemap.billing.application.BillingService.PlanUpdate;
import co.stylemap.billing.application.BillingService.PlanView;
import co.stylemap.billing.application.BillingService.SubscriptionLine;
import co.stylemap.payments.application.PaymentService.PayWith;
import co.stylemap.payments.application.PaymentService.PseDetails;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Planes y facturacion")
public class BillingController {

    /** simulate: solo para la pasarela mock (APPROVE por defecto, DECLINE para probar rechazos). */
    /** method: CARD (simulada, por defecto) o PSE (con pse: banco, tipo de persona y documento). */
    public record ChangePlanRequest(@NotBlank String planCode, String simulate, String method, PseDetails pse) {
        PayWith with() {
            return new PayWith(method, pse, simulate);
        }
    }

    private final BillingService billing;

    public BillingController(BillingService billing) {
        this.billing = billing;
    }

    @GetMapping("/public/plans")
    @Operation(summary = "Planes disponibles con sus funciones y limites", operationId = "publicPlans")
    public List<PlanView> plans(@RequestParam(required = false) String audience) {
        return billing.publicPlans(audience);
    }

    @GetMapping("/me/professional-billing")
    @Operation(summary = "Mi plan de profesional, uso y pagos", operationId = "professionalBilling")
    public Overview professionalOverview() {
        return billing.professionalOverview(CurrentUser.id());
    }

    @PostMapping("/me/professional-subscription")
    @Operation(summary = "Cambiar o renovar mi plan de profesional (cobro idempotente)", operationId = "changeProfessionalPlan")
    public ChangeResult changeProfessional(@Valid @RequestBody ChangePlanRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return billing.changeProfessionalPlan(CurrentUser.id(), req.planCode(), key, req.with());
    }

    @GetMapping("/businesses/{id}/billing")
    @Operation(summary = "Plan, uso y pagos del negocio", operationId = "businessBilling")
    public Overview overview(@PathVariable UUID id) {
        return billing.overview(CurrentUser.id(), id);
    }

    @PostMapping("/businesses/{id}/subscription")
    @Operation(summary = "Cambiar o renovar el plan (cobro idempotente por la pasarela)", operationId = "changePlan")
    public ChangeResult change(@PathVariable UUID id, @Valid @RequestBody ChangePlanRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return billing.changePlan(CurrentUser.id(), id, req.planCode(), key, req.with());
    }

    @GetMapping("/platform/plans")
    @Operation(summary = "Planes (plataforma, incluye inactivos)", operationId = "adminPlans")
    public List<PlanView> adminPlans() {
        return billing.adminPlans(CurrentUser.id());
    }

    @PutMapping("/platform/plans/{code}")
    @Operation(summary = "Configurar precio, estado y limites de un plan", operationId = "updatePlan")
    public PlanView updatePlan(@PathVariable String code, @RequestBody PlanUpdate req) {
        return billing.updatePlan(CurrentUser.id(), code, req);
    }

    @GetMapping("/platform/subscriptions")
    @Operation(summary = "Plan de cada negocio", operationId = "subscriptions")
    public List<SubscriptionLine> subscriptions() {
        return billing.subscriptions(CurrentUser.id());
    }
}
