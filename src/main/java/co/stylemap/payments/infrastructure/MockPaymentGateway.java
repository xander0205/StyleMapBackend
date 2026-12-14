package co.stylemap.payments.infrastructure;

import co.stylemap.payments.application.PaymentGateway;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Pasarela SIMULADA para desarrollo y pruebas: no mueve dinero ni contacta a ningun banco. Tarjeta: aprueba por
 * defecto y rechaza con simulate = DECLINE. PSE: redirige a una pagina de "banco simulado" de la propia web donde
 * el usuario elige aprobar o rechazar. Las referencias son deterministas por clave de idempotencia.
 */
@Component
@ConditionalOnProperty(name = "stylemap.payments.provider", havingValue = "simulated", matchIfMissing = true)
public class MockPaymentGateway implements PaymentGateway {

    /** Lista de ejemplo con nombres de bancos colombianos; los codigos son ficticios (un proveedor real da los suyos). */
    private static final List<PseBank> BANKS = List.of(
            new PseBank("SIM-BANCOLOMBIA", "Bancolombia"),
            new PseBank("SIM-BOGOTA", "Banco de Bogotá"),
            new PseBank("SIM-DAVIVIENDA", "Davivienda"),
            new PseBank("SIM-BBVA", "BBVA Colombia"),
            new PseBank("SIM-OCCIDENTE", "Banco de Occidente"),
            new PseBank("SIM-POPULAR", "Banco Popular"),
            new PseBank("SIM-AVVILLAS", "Banco AV Villas"),
            new PseBank("SIM-COLPATRIA", "Scotiabank Colpatria"),
            new PseBank("SIM-CAJASOCIAL", "Banco Caja Social"),
            new PseBank("SIM-ITAU", "Itaú"),
            new PseBank("SIM-AGRARIO", "Banco Agrario"),
            new PseBank("SIM-FALABELLA", "Banco Falabella"),
            new PseBank("SIM-NEQUI", "Nequi"),
            new PseBank("SIM-NU", "Nu Colombia"),
            new PseBank("SIM-LULO", "Lulo Bank"));

    @Override
    public String provider() {
        return "mock";
    }

    @Override
    public ChargeResult charge(Charge c) {
        String ref = ref("mock_ch_", c.idempotencyKey());
        if ("DECLINE".equalsIgnoreCase(c.simulate())) {
            return new ChargeResult(false, ref, "Tarjeta de prueba rechazada (simulación)");
        }
        return new ChargeResult(true, ref, null);
    }

    @Override
    public RefundResult refund(String providerRef, BigDecimal amount, String idempotencyKey) {
        return new RefundResult(true, ref("mock_rf_", providerRef + idempotencyKey));
    }

    @Override
    public List<PseBank> pseBanks() {
        return BANKS;
    }

    @Override
    public PseStart startPse(PseRequest r) {
        return new PseStart(ref("mock_pse_", r.idempotencyKey()), "/pagos/banco-simulado/" + r.paymentId());
    }

    @Override
    public boolean simulatedBank() {
        return true;
    }

    private static String ref(String prefix, String seed) {
        return prefix + UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString().substring(0, 12);
    }
}
