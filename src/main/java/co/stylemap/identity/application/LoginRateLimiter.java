package co.stylemap.identity.application;

import co.stylemap.shared.config.SecurityProperties;
import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate limiting en memoria por ventana deslizante (MVP de una sola instancia, ADR-0007).
 * Con varias replicas se debe mover a almacenamiento compartido (PostgreSQL o gateway).
 */
@Component
public class LoginRateLimiter {

    private final Map<String, Deque<Instant>> hits = new ConcurrentHashMap<>();
    private final SecurityProperties props;
    private final Clock clock;

    public LoginRateLimiter(SecurityProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
    }

    /** Registra un intento para cada clave y lanza 429 si alguna supera el limite. */
    public void check(String... keys) {
        Instant now = clock.instant();
        Instant from = now.minus(props.loginWindow());
        boolean exceeded = false;
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            Deque<Instant> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (q) {
                while (!q.isEmpty() && q.peekFirst().isBefore(from)) {
                    q.pollFirst();
                }
                q.addLast(now);
                exceeded |= q.size() > props.loginMaxAttempts();
            }
        }
        if (exceeded) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS",
                    "Demasiados intentos. Espera unos minutos e intenta de nuevo.");
        }
    }

    @Scheduled(fixedDelay = 300_000)
    void evictOld() {
        Instant from = clock.instant().minus(props.loginWindow());
        hits.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                return e.getValue().isEmpty() || e.getValue().peekLast().isBefore(from);
            }
        });
    }

    /** Solo para pruebas. */
    public void reset() {
        hits.clear();
    }
}
