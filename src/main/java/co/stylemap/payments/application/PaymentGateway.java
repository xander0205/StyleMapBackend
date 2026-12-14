package co.stylemap.payments.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Puerto de pasarela de pagos. Adaptadores: MockPaymentGateway (simulado, por defecto) y WompiPaymentGateway (Wompi,
 * sandbox o produccion segun sus llaves). Se elige con PAYMENTS_PROVIDER=simulated|wompi sin tocar el dominio.
 *
 * <p>PSE es asincrono: {@link #startPse} devuelve la URL del banco y el pago queda PENDING; el proveedor confirma
 * despues (webhook firmado) y la aplicacion llama a {@code PaymentService.settleFromProvider}. Como respaldo,
 * {@link #status} consulta el estado directamente al proveedor.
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

    /** Quien paga: el proveedor real exige correo, nombre y celular. clientIp puede ser null. */
    record Payer(String email, String fullName, String phone, String clientIp) {
    }

    /**
     * Datos que PSE exige al pagador. El documento se envia al proveedor y NO se guarda en StyleMap.
     * returnPath: a donde vuelve el usuario cuando el banco termina. reference: referencia unica del pago.
     */
    record PseRequest(UUID paymentId, BigDecimal amount, String currency, String description, String idempotencyKey,
            String bankCode, String personType, String documentType, String documentNumber, String returnPath, Payer payer) {
    }

    record PseStart(String providerRef, String redirectUrl) {
    }

    /** Estado final o intermedio informado por el proveedor. status: APPROVED, DECLINED o PENDING. */
    record ProviderStatus(String providerRef, String status, String reason, Long amountInCents) {
        public boolean isFinal() {
            return "APPROVED".equals(status) || "DECLINED".equals(status);
        }
    }

    /**
     * Terminos del proveedor que el pagador debe aceptar antes de pagar (Wompi: reglamento y autorizacion de datos).
     * required = false en la pasarela simulada.
     */
    record ProviderTerms(boolean required, String termsUrl, String personalDataUrl) {
        public static final ProviderTerms NONE = new ProviderTerms(false, null, null);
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

    /** true si es un ambiente de pruebas del proveedor (no se mueve dinero real). */
    default boolean sandbox() {
        return true;
    }

    default ProviderTerms terms() {
        return ProviderTerms.NONE;
    }

    /** Consulta de estado como respaldo del webhook. Vacio si el proveedor no lo soporta o no respondio. */
    default Optional<ProviderStatus> status(String providerRef) {
        return Optional.empty();
    }

    /**
     * Valida y lee un evento (webhook) del proveedor. Vacio si la firma no es valida o el evento no aplica.
     * checksumHeader: cabecera de firma si el proveedor la envia.
     */
    default Optional<ProviderStatus> parseEvent(String rawBody, String checksumHeader) {
        return Optional.empty();
    }
}
