package co.stylemap.notifications.infrastructure;

/** Puerto de correo. Local: SMTP de Mailpit. Pruebas: en memoria. Produccion: el SMTP/proveedor configurado. */
public interface EmailSender {

    /** Nombre del proveedor que queda registrado en la notificacion (p. ej. smtp, memory). */
    String provider();

    void send(String to, String subject, String body);
}
