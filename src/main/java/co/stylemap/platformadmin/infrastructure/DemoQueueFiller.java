package co.stylemap.platformadmin.infrastructure;

import co.stylemap.identity.infrastructure.UserAccountRepository;
import co.stylemap.queue.application.QueueService;
import co.stylemap.queue.application.QueueService.JoinCommand;
import co.stylemap.queue.application.QueueService.PublicQueue;
import co.stylemap.queue.application.QueueService.ServiceLoad;
import co.stylemap.shared.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * SOLO LOCAL: llena la fila del dia de las sedes demo de "Turno Ya" para ver el semaforo funcionando. Galerias con tres
 * clientes repartidos en sus filas por servicio (verde), Teusaquillo hasta disponibilidad media (amarillo) y Kennedy hasta que no quepa nadie mas (rojo).
 * Usa el flujo real de la fila (las mismas reglas que un cliente), asi que nunca crea un turno imposible.
 * Los turnos de la fila son del dia: al dia siguiente vence lo anterior y se vuelve a llenar.
 */
@Component
@Profile("local")
@ConditionalOnProperty(name = "stylemap.demo.seed", havingValue = "true")
public class DemoQueueFiller {

    static final int CUSTOMERS = 20;
    private static final Logger log = LoggerFactory.getLogger(DemoQueueFiller.class);

    private final QueueService queues;
    private final UserAccountRepository users;
    private final JdbcClient jdbc;

    public DemoQueueFiller(QueueService queues, UserAccountRepository users, JdbcClient jdbc) {
        this.queues = queues;
        this.users = users;
        this.jdbc = jdbc;
    }

    static String customer(int i) {
        return "fila%02d".formatted(i);
    }

    @Scheduled(initialDelayString = "${stylemap.demo.queue-fill.initial-delay:PT1M}",
            fixedDelayString = "${stylemap.demo.queue-fill.every:PT10M}")
    public void fill() {
        try {
            List<UUID> branches = jdbc.sql("""
                    select br.id from branch br join business b on b.id = br.business_id
                    where b.name = 'Turno Ya' and br.name in ('Galerias', 'Teusaquillo', 'Kennedy')
                    order by case br.name when 'Galerias' then 1 when 'Teusaquillo' then 2 else 3 end
                    """).query(UUID.class).list();
            if (branches.size() != 3) {
                return;
            }
            List<UUID> people = new ArrayList<>();
            users.findByEmail("profesional" + LocalDemoSeeder.DOMAIN).ifPresent(u -> people.add(u.getId()));
            for (int i = 1; i <= CUSTOMERS; i++) {
                users.findByEmail(customer(i) + LocalDemoSeeder.DOMAIN).ifPresent(u -> people.add(u.getId()));
            }
            // Galerias tiene dos filas (Corte y barba, Color): se reparten tres clientes entre sus servicios.
            top(branches.get(0), people.subList(1, people.size()), "LOW", 3);
            top(branches.get(1), people, "MEDIUM", Integer.MAX_VALUE);
            top(branches.get(2), people.subList(1, people.size()), "FULL", Integer.MAX_VALUE);
        } catch (RuntimeException e) {
            log.warn("No se pudo llenar la fila demo de Turno Ya: {}", e.toString());
        }
    }

    /** Agrega clientes demo hasta llegar al nivel buscado (o hasta {@code maxWaiting} en espera). */
    private void top(UUID branch, List<UUID> people, String target, int maxWaiting) {
        for (UUID person : people) {
            PublicQueue q = queues.publicQueue(branch);
            if (!q.accepting() || q.waiting() >= maxWaiting || reached(q.load(), target)) {
                return;
            }
            List<UUID> open = q.services().stream().filter(ServiceLoad::available).map(ServiceLoad::serviceId).toList();
            if (open.isEmpty()) {
                return;
            }
            try {
                UUID service = maxWaiting == Integer.MAX_VALUE ? open.getLast() : open.get(q.waiting() % open.size());
                queues.join(person, new JoinCommand(branch, List.of(service), null));
            } catch (ApiException e) {
                // Ya tiene turno en esta fila o ya no cabe: se sigue con el siguiente cliente.
            }
        }
    }

    private static boolean reached(String load, String target) {
        return switch (target) {
            case "FULL" -> "FULL".equals(load);
            case "MEDIUM" -> "MEDIUM".equals(load) || "FULL".equals(load);
            default -> false;
        };
    }
}
