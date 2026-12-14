package co.stylemap.queue;

import co.stylemap.queue.domain.EtaPlanner;
import co.stylemap.queue.domain.EtaPlanner.Professional;
import co.stylemap.queue.domain.EtaPlanner.Waiting;
import co.stylemap.queue.domain.TicketStatus;
import co.stylemap.scheduling.domain.TimeWindow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EtaPlannerTest {

    static final Instant NINE = Instant.parse("2026-12-14T14:00:00Z");
    final UUID ana = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    final UUID beto = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    static Instant at(int minutesAfterNine) {
        return NINE.plusSeconds(minutesAfterNine * 60L);
    }

    static TimeWindow w(int from, int to) {
        return new TimeWindow(at(from), at(to));
    }

    @Test
    void sharedTicketsGoToTheEarliestFreeProfessional() {
        var pros = List.of(new Professional(ana, "Ana", List.of(w(-60, 180))), new Professional(beto, "Beto", List.of(w(30, 180))));
        var plan = EtaPlanner.plan(NINE, pros, List.of(
                new Waiting(UUID.randomUUID(), null, Map.of(ana, 30, beto, 30)),
                new Waiting(UUID.randomUUID(), null, Map.of(ana, 30, beto, 30)),
                new Waiting(UUID.randomUUID(), null, Map.of(ana, 30, beto, 30))));
        assertThat(plan.values()).extracting(EtaPlanner.Estimate::eta).containsExactly(at(0), at(30), at(30));
        assertThat(plan.values()).extracting(EtaPlanner.Estimate::professionalId).containsExactly(ana, beto, ana); // empate en hora: menor carga primero
    }

    @Test
    void ticketsSkipGapsTooShortForThem() {
        // Ana tiene cita 09:20-09:50: un servicio de 30 min no cabe antes; uno de 20 si.
        var pros = List.of(new Professional(ana, "Ana", List.of(w(0, 20), w(50, 180))));
        var plan = EtaPlanner.plan(NINE, pros, List.of(new Waiting(UUID.randomUUID(), null, Map.of(ana, 30)),
                new Waiting(UUID.randomUUID(), null, Map.of(ana, 20))));
        assertThat(plan.values()).extracting(EtaPlanner.Estimate::eta).containsExactly(at(50), at(0));
    }

    @Test
    void pinnedTicketsOnlyUseTheirProfessionalAndMayNotFitToday() {
        var pros = List.of(new Professional(ana, "Ana", List.of(w(0, 40))), new Professional(beto, "Beto", List.of(w(0, 180))));
        var plan = EtaPlanner.plan(NINE, pros, List.of(new Waiting(UUID.randomUUID(), ana, Map.of(ana, 30, beto, 30)),
                new Waiting(UUID.randomUUID(), ana, Map.of(ana, 30, beto, 30))));
        assertThat(plan.values()).extracting(EtaPlanner.Estimate::eta).containsExactly(at(0), null);
    }

    @Test
    void ticketTransitions() {
        assertThat(TicketStatus.WAITING.canMoveTo(TicketStatus.CALLED)).isTrue();
        assertThat(TicketStatus.CALLED.canMoveTo(TicketStatus.NO_SHOW)).isTrue();
        assertThat(TicketStatus.WAITING.canMoveTo(TicketStatus.NO_SHOW)).isFalse();
        assertThat(TicketStatus.IN_SERVICE.canMoveTo(TicketStatus.CANCELLED_BY_CUSTOMER)).isFalse();
        assertThat(TicketStatus.COMPLETED.isActive()).isFalse();
    }
}
