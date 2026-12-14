package co.stylemap.scheduling.domain;

import java.time.Instant;

/** Intervalo semiabierto [start, end) en instantes UTC. */
public record TimeWindow(Instant start, Instant end) {

    public TimeWindow {
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("start debe ser anterior a end");
        }
    }

    public boolean overlaps(TimeWindow o) {
        return start.isBefore(o.end) && o.start.isBefore(end);
    }

    public boolean contains(TimeWindow o) {
        return !o.start.isBefore(start) && !o.end.isAfter(end);
    }
}
