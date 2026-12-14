package co.stylemap.payments.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Puerto de pasarela de pagos. No hay proveedor elegido todavia (decision de negocio pendiente: Wompi, PayU,
 * Mercado Pago...). El adaptador local es MockPaymentGateway; un adaptador real se agrega implementando esta
 * interfaz con las credenciales sandbox del proveedor (variables de entorno), sin tocar el dominio.
 *
 * <p>PSE es asincrono: {@link #startPse} devuelve la URL del banco y el pago queda PENDING; el proveedor confirma
 * despues (webhook firmado en un adaptador real) y la aplicacion llama a {@code PaymentService.settleFromProvider}.
 */
public interface PaymentGateway {

    /** simulate solo lo respeta el mock: "DECLINE" fuerza un rechazo para probar ese camino. */
    record Charge(BigDecimal amount, String currency, String description, String idempotencyKey, String simulate) {
    }

    record ChargeResult(boolean approved, String providerRef, String failureReason) {
    }

    record RefundResult(boolean succeeded, String providerRef) {
    }

    /** Banco de la lista PSE (en un proveedor real la lista y los codigos vienen de su API). */
    record PseBank(String code, String name) {
    }

    /**
     * Datos que PSE exige al pagador. El documento se envia al proveedor y NO se guarda en StyleMap.
     * returnPath: a donde vuelve el usuario cuando el banco termina.
     */
    record PseRequest(UUID paymentId, BigDecimal amount, String currency, String description, String idempotencyKey,
            String bankCode, String personType, String documentType, String documentNumber, String returnPath) {
    }

    record PseStart(String providerRef, String redirectUrl) {
    }

    String provider();

    ChargeResult charge(Charge charge);

    RefundResult refund(String providerRef, BigDecimal amount, String idempotencyKey);

    List<PseBank> pseBanks();

    PseStart startPse(PseRequest request);

    /** true solo en la pasarela simulada: habilita la pagina del "banco simulado" para aprobar o rechazar. */
    default boolean simulatedBank() {
        return false;
    }
}
