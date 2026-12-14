package co.stylemap.notifications.infrastructure;

import org.springframework.stereotype.Component;

/**
 * Adaptador de push. Aun no hay proveedor (FCM/APNs/Expo) ni registro de dispositivos (Fase 9, movil), asi que no
 * envia nada y la notificacion queda SKIPPED con motivo NO_PROVIDER: nunca se marca como enviada.
 */
@Component
public class PushSender {

    public boolean configured() {
        return false;
    }
}
