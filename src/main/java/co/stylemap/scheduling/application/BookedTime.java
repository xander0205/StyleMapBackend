package co.stylemap.scheduling.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Puerto: tiempo ya comprometido de un profesional DENTRO de un contexto. Lo implementan reservas (citas) y
 * colas (turnos llamados o en atencion); scheduling no conoce sus tablas. Nunca se consulta "en todos los contextos".
 */
public interface BookedTime {

    record BookedItem(UUID sourceId, Instant start, Instant end, String label, String kind) {
    }

    List<BookedItem> booked(UUID contextId, UUID professionalUserId, Instant from, Instant to);
}
