package co.stylemap.notifications.application;

import java.util.Set;

/** Tipos de notificacion que la persona puede activar o desactivar por canal. */
public enum Category {
    BOOKING, REMINDER, QUEUE, REVIEW, ACCOUNT, BILLING, WORK;

    /** Valor por defecto cuando la persona no ha elegido. ACCOUNT (seguridad) no se puede desactivar. */
    public boolean defaultEnabled(Channel channel) {
        return switch (channel) {
            case IN_APP -> true;
            case EMAIL -> this != REVIEW;
            case PUSH -> this == QUEUE || this == REMINDER;
            case SMS, WHATSAPP -> false;
        };
    }

    public boolean locked() {
        return this == ACCOUNT;
    }

    /** Canales que la persona puede configurar hoy (los demas no tienen proveedor). */
    public static final Set<Channel> CONFIGURABLE = Set.of(Channel.IN_APP, Channel.EMAIL, Channel.PUSH);
}
