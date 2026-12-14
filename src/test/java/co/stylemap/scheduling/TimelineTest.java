package co.stylemap.scheduling;

import co.stylemap.scheduling.domain.TimeWindow;
import co.stylemap.scheduling.domain.Timeline;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Pruebas unitarias del algebra de intervalos (sin Spring ni BD). */
class TimelineTest {

    static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    static final LocalDate MONDAY = LocalDate.of(2027, 1, 4);

    static Instant at(String hhmm) {
        return MONDAY.atTime(LocalTime.parse(hhmm)).atZone(BOGOTA).toInstant();
    }

    static TimeWindow w(String from, String to) {
        return new TimeWindow(at(from), at(to));
    }

    @Test
    void projectsWeeklyRuleOnlyOnItsWeekdayAndValidity() {
        assertThat(Timeline.project(1, 7 * 60, 11 * 60, MONDAY, null, MONDAY, BOGOTA)).containsExactly(w("07:00", "11:00"));
        assertThat(Timeline.project(2, 7 * 60, 11 * 60, MONDAY, null, MONDAY, BOGOTA)).isEmpty();
        assertThat(Timeline.project(1, 7 * 60, 11 * 60, MONDAY.plusDays(1), null, MONDAY, BOGOTA)).isEmpty();
        assertThat(Timeline.project(1, 7 * 60, 11 * 60, MONDAY.minusDays(7), MONDAY.minusDays(1), MONDAY, BOGOTA)).isEmpty();
    }

    @Test
    void intersectAndSubtract() {
        List<TimeWindow> open = Timeline.intersect(List.of(w("08:00", "12:00")), List.of(w("07:00", "11:00")));
        assertThat(open).containsExactly(w("08:00", "11:00"));
        assertThat(Timeline.subtract(open, List.of(w("09:00", "09:30"))))
                .containsExactly(w("08:00", "09:00"), w("09:30", "11:00"));
        assertThat(Timeline.normalize(List.of(w("10:00", "11:00"), w("08:00", "10:00")))).containsExactly(w("08:00", "11:00"));
    }

    @Test
    void slotsRespectDurationBuffersStepAndNotBefore() {
        List<TimeWindow> open = List.of(w("08:00", "09:00"));
        assertThat(Timeline.slots(open, 30, 0, 0, 15, Instant.EPOCH))
                .containsExactly(at("08:00"), at("08:15"), at("08:30"));
        // Buffer previo de 10 y posterior de 5: el servicio de 30 necesita 45 minutos libres.
        assertThat(Timeline.slots(open, 30, 10, 5, 15, Instant.EPOCH)).containsExactly(at("08:15"));
        // Nunca se ofrecen franjas en el pasado.
        assertThat(Timeline.slots(open, 30, 0, 0, 15, at("08:20"))).containsExactly(at("08:30"));
        // Ventana que empieza fuera de la grilla se alinea hacia arriba.
        assertThat(Timeline.slots(List.of(w("08:05", "09:00")), 30, 0, 0, 15, Instant.EPOCH))
                .containsExactly(at("08:15"), at("08:30"));
    }
}
