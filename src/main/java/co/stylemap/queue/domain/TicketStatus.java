package co.stylemap.queue.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Estados de un turno de fila. Un turno NO es una cita: no tiene hora fija, solo posicion y ETA estimada. */
public enum TicketStatus {
    WAITING, CALLED, IN_SERVICE, COMPLETED, CANCELLED_BY_CUSTOMER, CANCELLED_BY_BUSINESS, NO_SHOW;

    private static final Map<TicketStatus, Set<TicketStatus>> NEXT = Map.of(
            WAITING, EnumSet.of(CALLED, CANCELLED_BY_CUSTOMER, CANCELLED_BY_BUSINESS),
            CALLED, EnumSet.of(IN_SERVICE, NO_SHOW, CANCELLED_BY_CUSTOMER, CANCELLED_BY_BUSINESS),
            IN_SERVICE, EnumSet.of(COMPLETED));

    public boolean canMoveTo(TicketStatus target) {
        return NEXT.getOrDefault(this, Set.of()).contains(target);
    }

    public boolean isActive() {
        return this == WAITING || this == CALLED || this == IN_SERVICE;
    }
}
