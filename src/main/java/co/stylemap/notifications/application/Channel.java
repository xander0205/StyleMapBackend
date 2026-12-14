package co.stylemap.notifications.application;

/** Canales de notificacion. SMS y WhatsApp solo existen como adaptador futuro (sin proveedor ni plantillas). */
public enum Channel {
    IN_APP, EMAIL, PUSH, SMS, WHATSAPP
}
