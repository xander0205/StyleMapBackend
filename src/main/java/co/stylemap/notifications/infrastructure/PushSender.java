package co.stylemap.notifications.infrastructure;

import java.util.List;
import java.util.Map;

/**
 * Puerto de notificaciones push. PUSH_PROVIDER=none (por defecto): no envia nada y la notificacion queda SKIPPED con
 * motivo NO_PROVIDER. PUSH_PROVIDER=expo: Expo Push Service (app movil). Nunca se marca como enviada si no se envio.
 */
public interface PushSender {

    /** to: token del dispositivo. data: datos para abrir la pantalla al tocar el aviso (p. ej. link). */
    record PushMessage(String to, String title, String body, Map<String, String> data) {
    }

    /** Resultado por mensaje, en el mismo orden. deviceGone: el token ya no sirve y debe borrarse. */
    record PushResult(String to, boolean ok, boolean deviceGone, String error) {
    }

    String provider();

    boolean configured();

    /** Envia en lotes. Lanza excepcion si el proveedor no respondio (el worker reintenta). */
    List<PushResult> send(List<PushMessage> messages);
}
