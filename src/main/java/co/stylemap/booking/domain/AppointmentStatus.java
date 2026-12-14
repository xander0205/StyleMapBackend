package co.stylemap.booking.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Estados de una cita y sus transiciones validas, centralizadas aqui (doc 02 §5). */
public enum AppointmentStatus {
    HELD, CONFIRMED, CHECKED_IN, IN_PROGRESS, COMPLETED,
    CANCELLED_BY_CUSTOMER, CANCELLED_BY_BUSINESS, CANCELLED_BY_PROFESSIONAL, NO_SHOW, EXPIRED, RESCHEDULED;

    private static final Map<AppointmentStatus, Set<AppointmentStatus>> NEXT = Map.ofEntries(
            Map.entry(HELD, EnumSet.of(CONFIRMED, EXPIRED, CANCELLED_BY_CUSTOMER)),
            Map.entry(CONFIRMED, EnumSet.of(CHECKED_IN, IN_PROGRESS, NO_SHOW, RESCHEDULED, CANCELLED_BY_CUSTOMER,
                    CANCELLED_BY_BUSINESS, CANCELLED_BY_PROFESSIONAL)),
            Map.entry(CHECKED_IN, EnumSet.of(IN_PROGRESS, CANCELLED_BY_BUSINESS, CANCELLED_BY_PROFESSIONAL)),
            Map.entry(IN_PROGRESS, EnumSet.of(COMPLETED)),
            Map.entry(COMPLETED, EnumSet.noneOf(AppointmentStatus.class)),
            Map.entry(CANCELLED_BY_CUSTOMER, EnumSet.noneOf(AppointmentStatus.class)),
            Map.entry(CANCELLED_BY_BUSINESS, EnumSet.noneOf(AppointmentStatus.class)),
            Map.entry(CANCELLED_BY_PROFESSIONAL, EnumSet.noneOf(AppointmentStatus.class)),
            Map.entry(NO_SHOW, EnumSet.noneOf(AppointmentStatus.class)),
            Map.entry(EXPIRED, EnumSet.noneOf(AppointmentStatus.class)),
            Map.entry(RESCHEDULED, EnumSet.noneOf(AppointmentStatus.class)));

    public boolean canMoveTo(AppointmentStatus target) {
        return NEXT.get(this).contains(target);
    }

    public boolean isTerminal() {
        return NEXT.get(this).isEmpty();
    }

    /**
     * Si la cita sigue ocupando agenda en este estado. NO_SHOW conserva la ocupacion por ahora: la liberacion
     * parcial del tiempo remanente llega con la Fase 6.
     */
    public boolean occupiesSchedule() {
        return switch (this) {
            case CANCELLED_BY_CUSTOMER, CANCELLED_BY_BUSINESS, CANCELLED_BY_PROFESSIONAL, EXPIRED, RESCHEDULED -> false;
            default -> true;
        };
    }

    public boolean isCancellation() {
        return this == CANCELLED_BY_CUSTOMER || this == CANCELLED_BY_BUSINESS || this == CANCELLED_BY_PROFESSIONAL;
    }
}
