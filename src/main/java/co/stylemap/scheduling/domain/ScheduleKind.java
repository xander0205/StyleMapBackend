package co.stylemap.scheduling.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * Tipos de elementos de agenda. Se mantienen separados a proposito (doc 02 §4): una jornada no es disponibilidad,
 * un bloqueo no es una ausencia y ninguno es una reserva.
 */
public enum ScheduleKind {
    /** Jornada laboral acordada con un negocio. No existe en el espacio independiente. */
    WORK_SHIFT("work-shifts", "work_shift", true, true, false, false),
    /** Disponibilidad publicada recurrente. */
    AVAILABILITY_RULE("availability-rules", "availability_rule", true, true, true, false),
    /** Disponibilidad publicada puntual adicional. */
    AVAILABILITY_EXTRA("availability-extras", "availability_extra", false, true, true, false),
    /** Intervalo no reservable de un profesional en el contexto. */
    BLOCK("schedule-blocks", "schedule_block", false, true, true, true),
    /** Ausencia del profesional en el contexto. */
    TIME_OFF("time-off", "professional_time_off", false, true, true, true),
    /** Cierre del contexto completo (sede). */
    CLOSURE("closures", "schedule_closure", false, false, false, true);

    private final String path;
    private final String table;
    private final boolean recurring;
    private final boolean perProfessional;
    private final boolean allowedInIndependent;
    private final boolean hasReason;

    ScheduleKind(String path, String table, boolean recurring, boolean perProfessional, boolean allowedInIndependent,
            boolean hasReason) {
        this.path = path;
        this.table = table;
        this.recurring = recurring;
        this.perProfessional = perProfessional;
        this.allowedInIndependent = allowedInIndependent;
        this.hasReason = hasReason;
    }

    public static Optional<ScheduleKind> fromPath(String path) {
        return Arrays.stream(values()).filter(k -> k.path.equals(path)).findFirst();
    }

    public String path() {
        return path;
    }

    /** Nombre de tabla fijo (nunca viene del cliente). */
    public String table() {
        return table;
    }

    public boolean recurring() {
        return recurring;
    }

    public boolean perProfessional() {
        return perProfessional;
    }

    public boolean allowedInIndependent() {
        return allowedInIndependent;
    }

    public boolean hasReason() {
        return hasReason;
    }
}
