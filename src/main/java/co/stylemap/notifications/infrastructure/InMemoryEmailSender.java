package co.stylemap.notifications.infrastructure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Solo para pruebas: guarda los correos en memoria y puede simular fallas del proveedor. */
@Component
@ConditionalOnProperty(name = "stylemap.notifications.email.provider", havingValue = "memory")
public class InMemoryEmailSender implements EmailSender {

    public record Mail(String to, String subject, String body) {
    }

    private final List<Mail> sent = new CopyOnWriteArrayList<>();
    private volatile boolean failing;

    @Override
    public String provider() {
        return "memory";
    }

    @Override
    public void send(String to, String subject, String body) {
        if (failing) {
            throw new IllegalStateException("Proveedor de correo caido (simulado)");
        }
        sent.add(new Mail(to, subject, body));
    }

    public List<Mail> sent() {
        return List.copyOf(sent);
    }

    public void failing(boolean failing) {
        this.failing = failing;
    }
}
