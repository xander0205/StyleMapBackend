package co.stylemap.billing.application;

import java.util.Arrays;
import java.util.List;

/**
 * Funciones y limites que un plan puede incluir, y a que publico aplican. Sus valores viven en plan_feature, no en
 * el codigo: la plataforma los activa, desactiva y ajusta por plan.
 */
public enum Feature {
    MAX_BRANCHES("sedes", Audience.BUSINESS),
    MAX_PROFESSIONALS("profesionales", Audience.BUSINESS),
    MAX_MONTHLY_APPOINTMENTS("reservas al mes", Audience.BUSINESS),
    APPOINTMENT_DEPOSITS("cobro de anticipos", Audience.BUSINESS),
    MAX_INDEPENDENT_SERVICES("servicios en tu agenda independiente", Audience.PROFESSIONAL),
    MAX_PORTFOLIO_ITEMS("fotos en el portafolio", Audience.PROFESSIONAL),
    INDEPENDENT_DEPOSITS("cobro de anticipos en tu agenda", Audience.PROFESSIONAL),
    FEATURED_PROFILE("perfil destacado en la búsqueda", Audience.PROFESSIONAL),
    EMAIL_NOTIFICATIONS("avisos por correo", null);

    /** Publico de un plan: negocios o profesionales. */
    public enum Audience {
        BUSINESS, PROFESSIONAL
    }

    private final String label;
    private final Audience audience;

    Feature(String label, Audience audience) {
        this.label = label;
        this.audience = audience;
    }

    public String label() {
        return label;
    }

    /** null = aplica a ambos publicos. */
    public boolean appliesTo(Audience a) {
        return audience == null || audience == a;
    }

    /** Cobro de servicios a clientes: apagado mientras StyleMap solo cobre la suscripcion (ADR-0024). */
    public boolean isServicePayment() {
        return this == APPOINTMENT_DEPOSITS || this == INDEPENDENT_DEPOSITS;
    }

    public boolean isLimit() {
        return name().startsWith("MAX_");
    }

    public static List<Feature> forAudience(Audience a) {
        return Arrays.stream(values()).filter(f -> f.appliesTo(a)).toList();
    }
}
