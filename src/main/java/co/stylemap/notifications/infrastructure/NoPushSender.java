package co.stylemap.notifications.infrastructure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/** Sin proveedor de push: las notificaciones push quedan SKIPPED (NO_PROVIDER). */
@Component
@ConditionalOnProperty(name = "stylemap.push.provider", havingValue = "none", matchIfMissing = true)
public class NoPushSender implements PushSender {

    @Override
    public String provider() {
        return "none";
    }

    @Override
    public boolean configured() {
        return false;
    }

    @Override
    public List<PushResult> send(List<PushMessage> messages) {
        return messages.stream().map(m -> new PushResult(m.to(), false, false, "NO_PROVIDER")).toList();
    }
}
