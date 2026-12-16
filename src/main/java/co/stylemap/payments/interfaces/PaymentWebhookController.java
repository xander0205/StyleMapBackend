package co.stylemap.payments.interfaces;

import co.stylemap.payments.application.PaymentGateway;
import co.stylemap.payments.application.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Eventos del proveedor de pagos (webhook publico, sin sesion). Wompi: configurar en su panel la URL de eventos
 * https://DOMINIO/api/v1/payments/webhooks/wompi. La autenticidad la da el checksum del evento (secreto de eventos),
 * validado en el adaptador. Idempotente: un evento repetido no cambia nada. Responde 200 a todo evento valido (aunque
 * no aplique) para que el proveedor no reintente; 400 si la firma no es valida.
 */
@RestController
@Tag(name = "Pagos")
public class PaymentWebhookController {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookController.class);

    private final PaymentGateway gateway;
    private final PaymentService payments;

    public PaymentWebhookController(PaymentGateway gateway, PaymentService payments) {
        this.gateway = gateway;
        this.payments = payments;
    }

    @PostMapping("/api/v1/payments/webhooks/{provider}")
    @Operation(summary = "Eventos firmados del proveedor de pagos", operationId = "paymentWebhook")
    public ResponseEntity<Void> event(@PathVariable String provider, @RequestBody(required = false) String body,
            @RequestHeader(value = "X-Event-Checksum", required = false) String checksum) {
        if (!gateway.provider().equals(provider) || body == null || body.length() > 64_000) {
            return ResponseEntity.notFound().build();
        }
        return gateway.parseEvent(body, checksum).map(status -> {
            log.info("Evento de pagos recibido: proveedor={}, transaccion={}, estado={}", provider, status.providerRef(), status.status());
            payments.applyProviderStatus(status);
            return ResponseEntity.ok().<Void>build();
        }).orElseGet(() -> {
            log.warn("Evento de pagos descartado (firma invalida o evento no soportado)");
            return ResponseEntity.badRequest().build();
        });
    }
}
