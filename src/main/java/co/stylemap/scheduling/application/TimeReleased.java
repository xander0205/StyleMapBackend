package co.stylemap.scheduling.application;

import java.time.Instant;
import java.util.UUID;

/**
 * Evento de dominio: se libero tiempo de UN profesional en UN contexto (cancelacion, reprogramacion, no-show con
 * liberacion parcial, turno terminado antes de lo previsto). Los oyentes vuelven a calcular con el estado ya
 * confirmado (despues del commit): lista de espera, adelantos de citas y ETA de la fila.
 */
public record TimeReleased(UUID contextId, UUID professionalUserId, Instant from, Instant to, String cause,
        UUID sourceId) {
}
