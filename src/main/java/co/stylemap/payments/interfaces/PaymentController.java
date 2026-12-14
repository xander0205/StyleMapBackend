package co.stylemap.payments.interfaces;

import co.stylemap.payments.application.PaymentGateway.PseBank;
import co.stylemap.payments.application.PaymentService;
import co.stylemap.payments.application.PaymentService.PayWith;
import co.stylemap.payments.application.PaymentService.PseDetails;
import co.stylemap.payments.application.PaymentService.DepositPolicy;
import co.stylemap.payments.application.PaymentService.PaymentView;
import co.stylemap.payments.application.PaymentService.PaymentsInfo;
import co.stylemap.payments.application.PaymentService.PendingDeposit;
import co.stylemap.payments.application.PaymentService.RefundView;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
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
@Tag(name = "Pagos")
public class PaymentController {

    /** method: CARD (simulada, por defecto) o PSE (con pse). simulate solo aplica a la tarjeta simulada. */
    public record DepositRequest(String simulate, String method, PseDetails pse) {
        PayWith with() {
            return new PayWith(method, pse, simulate);
        }
    }

    public record BankDecision(boolean approve) {
    }

    public record RefundRequest(@DecimalMin("0.01") BigDecimal amount, @NotBlank @Size(max = 300) String reason) {
    }

    public record DepositPolicyRequest(@Min(0) @Max(100) int depositPercent) {
    }

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @GetMapping("/me/payments")
    @Operation(summary = "Mis pagos", operationId = "myPayments")
    public List<PaymentView> mine() {
        return payments.mine(CurrentUser.id());
    }

    @GetMapping("/me/pending-deposits")
    @Operation(summary = "Anticipos pendientes de mis turnos", operationId = "myPendingDeposits")
    public List<PendingDeposit> pending() {
        return payments.pendingDeposits(CurrentUser.id());
    }

    @PostMapping("/appointments/{id}/deposit")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Pagar el anticipo de mi turno (idempotente)", operationId = "payDeposit")
    public PaymentView payDeposit(@PathVariable UUID id, @RequestBody(required = false) DepositRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return payments.payDeposit(CurrentUser.id(), id, key, req == null ? PayWith.card(null) : req.with());
    }

    @GetMapping("/payments/pse/banks")
    @Operation(summary = "Bancos disponibles para pagar por PSE", operationId = "pseBanks")
    public List<PseBank> banks() {
        return payments.pseBanks();
    }

    @PostMapping("/payments/{id}/check")
    @Operation(summary = "Consultar al proveedor el estado de mi pago PSE (respaldo del webhook, al volver del banco)",
            operationId = "checkPayment")
    public PaymentView check(@PathVariable UUID id) {
        return payments.check(CurrentUser.id(), id);
    }

    @GetMapping("/public/payments/info")
    @Operation(summary = "Pasarela configurada: si es simulada o sandbox, terminos a aceptar y datos que exige",
            operationId = "paymentsInfo")
    public PaymentsInfo info() {
        return payments.info();
    }

    @GetMapping("/payments/{id}")
    @Operation(summary = "Estado de un pago (para volver del banco)", operationId = "getPayment")
    public PaymentView get(@PathVariable UUID id) {
        return payments.get(CurrentUser.id(), id);
    }

    @PostMapping("/payments/{id}/simulated-bank")
    @Operation(summary = "Solo pasarela simulada: aprobar o rechazar el pago PSE en el banco de prueba",
            operationId = "simulatedBankDecision")
    public PaymentView simulatedBank(@PathVariable UUID id, @RequestBody BankDecision req) {
        return payments.simulatedBankDecision(CurrentUser.id(), id, req.approve());
    }

    @GetMapping("/me/independent-workspace/deposit-policy")
    @Operation(summary = "Anticipo que pide mi agenda independiente", operationId = "independentDepositPolicy")
    public DepositPolicy independentPolicy() {
        return payments.independentDepositPolicy(CurrentUser.id());
    }

    @PutMapping("/me/independent-workspace/deposit-policy")
    @Operation(summary = "Configurar el anticipo de mi agenda independiente (requiere mi plan con anticipos)",
            operationId = "updateIndependentDepositPolicy")
    public DepositPolicy updateIndependentPolicy(@Valid @RequestBody DepositPolicyRequest req) {
        return payments.updateIndependentDepositPolicy(CurrentUser.id(), req.depositPercent());
    }

    @GetMapping("/me/independent-workspace/payments")
    @Operation(summary = "Pagos recibidos en mi agenda independiente", operationId = "independentPayments")
    public List<PaymentView> independentPayments() {
        return payments.forIndependent(CurrentUser.id());
    }

    @PostMapping("/payments/{id}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Reembolsar total o parcialmente (idempotente)", operationId = "refundPayment")
    public RefundView refund(@PathVariable UUID id, @Valid @RequestBody RefundRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return payments.refund(CurrentUser.id(), id, req.amount(), req.reason(), key);
    }

    @GetMapping("/payments/{id}/refunds")
    @Operation(summary = "Reembolsos de un pago", operationId = "paymentRefunds")
    public List<RefundView> refunds(@PathVariable UUID id) {
        return payments.refunds(CurrentUser.id(), id);
    }

    @GetMapping("/branches/{id}/deposit-policy")
    @Operation(summary = "Anticipo que pide la sede", operationId = "depositPolicy")
    public DepositPolicy policy(@PathVariable UUID id) {
        return payments.depositPolicy(CurrentUser.id(), id);
    }

    @PutMapping("/branches/{id}/deposit-policy")
    @Operation(summary = "Configurar el anticipo de la sede (requiere plan con anticipos)", operationId = "updateDepositPolicy")
    public DepositPolicy updatePolicy(@PathVariable UUID id, @Valid @RequestBody DepositPolicyRequest req) {
        return payments.updateDepositPolicy(CurrentUser.id(), id, req.depositPercent());
    }
}
