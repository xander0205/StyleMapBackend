package co.stylemap.queue.domain;

import co.stylemap.scheduling.domain.TimeWindow;
import co.stylemap.scheduling.domain.Timeline;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Motor UNICO de la fila (ADR-0013): sirve para PER_PROFESSIONAL y SHARED. La diferencia es solo si el turno esta
 * fijado a un profesional o puede ir con cualquiera habilitado. Simula el dia en orden de fila: cada turno toma el
 * hueco libre mas temprano en el que cabe COMPLETO (las citas y bloqueos ya vienen descontados en las ventanas).
 * Es una estimacion: se recalcula ante cada inicio, fin, retraso, cancelacion, no-show o reasignacion.
 */
public final class EtaPlanner {

    /** Profesional con sus ventanas libres del dia en el contexto. */
    public record Professional(UUID id, String name, List<TimeWindow> open) {
    }

    /** Turno en espera: minutos por profesional habilitado (pueden diferir por duraciones propias). */
    public record Waiting(UUID ticketId, UUID pinnedProfessional, Map<UUID, Integer> minutesByProfessional) {
    }

    /** eta = null significa que hoy no alcanza con la disponibilidad publicada. */
    public record Estimate(UUID ticketId, Instant eta, UUID professionalId) {
    }

    private EtaPlanner() {
    }

    public static Map<UUID, Estimate> plan(Instant now, List<Professional> pros, List<Waiting> ordered) {
        Map<UUID, List<TimeWindow>> free = new HashMap<>();
        Map<UUID, Professional> byId = new LinkedHashMap<>();
        Map<UUID, Long> load = new HashMap<>();
        for (Professional p : pros) {
            free.put(p.id(), Timeline.subtract(p.open(), List.of(new TimeWindow(Instant.EPOCH, now))));
            byId.put(p.id(), p);
            load.put(p.id(), 0L);
        }
        Map<UUID, Estimate> out = new LinkedHashMap<>();
        for (Waiting w : ordered) {
            record Option(UUID pro, Instant start, int minutes) {
            }
            List<Option> options = new ArrayList<>();
            for (Map.Entry<UUID, Integer> m : w.minutesByProfessional().entrySet()) {
                if (w.pinnedProfessional() != null && !w.pinnedProfessional().equals(m.getKey())) {
                    continue;
                }
                List<TimeWindow> windows = free.get(m.getKey());
                if (windows == null) {
                    continue;
                }
                earliest(windows, m.getValue()).ifPresent(s -> options.add(new Option(m.getKey(), s, m.getValue())));
            }
            Option best = options.stream()
                    .min(Comparator.comparing(Option::start)
                            .thenComparing(o -> load.get(o.pro()))
                            .thenComparing(o -> byId.get(o.pro()).name())
                            .thenComparing(o -> o.pro().toString()))
                    .orElse(null);
            if (best == null) {
                out.put(w.ticketId(), new Estimate(w.ticketId(), null, w.pinnedProfessional()));
                continue;
            }
            TimeWindow taken = new TimeWindow(best.start(), best.start().plusSeconds(best.minutes() * 60L));
            free.put(best.pro(), Timeline.subtract(free.get(best.pro()), List.of(taken)));
            load.merge(best.pro(), (long) best.minutes(), Long::sum);
            out.put(w.ticketId(), new Estimate(w.ticketId(), best.start(), best.pro()));
        }
        return out;
    }

    /** Inicio mas temprano en el que caben {@code minutes} seguidos. */
    public static java.util.Optional<Instant> earliest(List<TimeWindow> windows, int minutes) {
        return Timeline.normalize(windows).stream()
                .filter(w -> !w.start().plusSeconds(minutes * 60L).isAfter(w.end()))
                .map(TimeWindow::start).findFirst();
    }
}
