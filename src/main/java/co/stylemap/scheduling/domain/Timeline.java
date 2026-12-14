package co.stylemap.scheduling.domain;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Algebra de intervalos para calcular agenda y franjas. Pura y sin estado: no conoce contextos ni BD.
 * Todas las listas devueltas quedan normalizadas (ordenadas y sin solapes).
 */
public final class Timeline {

    private Timeline() {
    }

    /** Regla semanal (minutos del dia en la zona del contexto) proyectada sobre una fecha local concreta. */
    public static List<TimeWindow> project(int weekday, int startMin, int endMin, LocalDate validFrom, LocalDate validTo,
            LocalDate date, ZoneId zone) {
        if (date.getDayOfWeek() != DayOfWeek.of(weekday) || date.isBefore(validFrom)
                || (validTo != null && date.isAfter(validTo))) {
            return List.of();
        }
        // Se suma sobre la hora local (no sobre el instante) para respetar cambios de horario si la zona los tiene.
        Instant s = date.atStartOfDay(zone).plusMinutes(startMin).toInstant();
        Instant e = endMin >= 1440 ? date.plusDays(1).atStartOfDay(zone).toInstant()
                : date.atStartOfDay(zone).plusMinutes(endMin).toInstant();
        return s.isBefore(e) ? List.of(new TimeWindow(s, e)) : List.of();
    }

    public static List<TimeWindow> normalize(List<TimeWindow> windows) {
        List<TimeWindow> sorted = new ArrayList<>(windows);
        sorted.sort(Comparator.comparing(TimeWindow::start));
        List<TimeWindow> out = new ArrayList<>();
        for (TimeWindow w : sorted) {
            if (!out.isEmpty() && !w.start().isAfter(out.getLast().end())) {
                TimeWindow last = out.removeLast();
                out.add(new TimeWindow(last.start(), w.end().isAfter(last.end()) ? w.end() : last.end()));
            } else {
                out.add(w);
            }
        }
        return out;
    }

    public static List<TimeWindow> intersect(List<TimeWindow> a, List<TimeWindow> b) {
        List<TimeWindow> out = new ArrayList<>();
        for (TimeWindow x : normalize(a)) {
            for (TimeWindow y : normalize(b)) {
                Instant s = x.start().isAfter(y.start()) ? x.start() : y.start();
                Instant e = x.end().isBefore(y.end()) ? x.end() : y.end();
                if (s.isBefore(e)) {
                    out.add(new TimeWindow(s, e));
                }
            }
        }
        return normalize(out);
    }

    public static List<TimeWindow> subtract(List<TimeWindow> from, List<TimeWindow> remove) {
        List<TimeWindow> current = normalize(from);
        for (TimeWindow r : normalize(remove)) {
            List<TimeWindow> next = new ArrayList<>();
            for (TimeWindow w : current) {
                if (!w.overlaps(r)) {
                    next.add(w);
                    continue;
                }
                if (w.start().isBefore(r.start())) {
                    next.add(new TimeWindow(w.start(), r.start()));
                }
                if (r.end().isBefore(w.end())) {
                    next.add(new TimeWindow(r.end(), w.end()));
                }
            }
            current = next;
        }
        return current;
    }

    /**
     * Inicios posibles de un servicio dentro de las ventanas abiertas. Cada franja necesita
     * bufferBefore + duracion + bufferAfter libres; el inicio informado es el del servicio (tras el buffer previo).
     * Los inicios se alinean a multiplos de {@code stepMinutes} del reloj y nunca son anteriores a {@code notBefore}.
     */
    public static List<Instant> slots(List<TimeWindow> open, int durationMin, int bufferBeforeMin, int bufferAfterMin,
            int stepMinutes, Instant notBefore) {
        Duration step = Duration.ofMinutes(stepMinutes);
        Duration total = Duration.ofMinutes((long) bufferBeforeMin + durationMin + bufferAfterMin);
        List<Instant> out = new ArrayList<>();
        for (TimeWindow w : normalize(open)) {
            Instant serviceStart = alignUp(w.start().plus(Duration.ofMinutes(bufferBeforeMin)), step);
            while (true) {
                Instant windowStart = serviceStart.minus(Duration.ofMinutes(bufferBeforeMin));
                if (windowStart.plus(total).isAfter(w.end())) {
                    break;
                }
                if (!serviceStart.isBefore(notBefore)) {
                    out.add(serviceStart);
                }
                serviceStart = serviceStart.plus(step);
            }
        }
        return out;
    }

    private static Instant alignUp(Instant t, Duration step) {
        long s = step.toSeconds();
        long epoch = t.getEpochSecond() + (t.getNano() > 0 ? 1 : 0);
        long rem = Math.floorMod(epoch, s);
        return Instant.ofEpochSecond(rem == 0 ? epoch : epoch + (s - rem));
    }
}
