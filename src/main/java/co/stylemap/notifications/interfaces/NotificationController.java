package co.stylemap.notifications.interfaces;

import co.stylemap.notifications.application.NotificationService;
import co.stylemap.notifications.application.NotificationService.Inbox;
import co.stylemap.notifications.application.NotificationService.OutboxStats;
import co.stylemap.notifications.application.NotificationService.Preference;
import co.stylemap.notifications.application.NotificationService.PreferenceChange;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Notificaciones")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping("/me/notifications")
    @Operation(summary = "Bandeja in-app del usuario (state: ALL, UNREAD o READ; paginada con limit y offset)",
            operationId = "myNotifications")
    public Inbox inbox(@RequestParam(defaultValue = "30") int limit, @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "ALL") NotificationService.InboxState state) {
        return notifications.inbox(CurrentUser.id(), limit, offset, state);
    }

    @GetMapping("/me/notifications/unread-count")
    @Operation(summary = "Cantidad de notificaciones sin leer", operationId = "unreadNotifications")
    public Map<String, Integer> unread() {
        return Map.of("unread", notifications.unread(CurrentUser.id()));
    }

    @PostMapping("/me/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Marcar una notificacion como leida", operationId = "markNotificationRead")
    public void read(@PathVariable UUID id) {
        notifications.markRead(CurrentUser.id(), id);
    }

    @PostMapping("/me/notifications/read-all")
    @Operation(summary = "Marcar todas como leidas", operationId = "markAllNotificationsRead")
    public Map<String, Integer> readAll() {
        return Map.of("updated", notifications.markAllRead(CurrentUser.id()));
    }

    @GetMapping("/me/notification-preferences")
    @Operation(summary = "Preferencias por tipo y canal", operationId = "notificationPreferences")
    public List<Preference> preferences() {
        return notifications.preferences(CurrentUser.id());
    }

    @PutMapping("/me/notification-preferences")
    @Operation(summary = "Actualizar preferencias", operationId = "updateNotificationPreferences")
    public List<Preference> updatePreferences(@RequestBody List<PreferenceChange> changes) {
        return notifications.updatePreferences(CurrentUser.id(), changes);
    }

    @GetMapping("/platform/outbox")
    @Operation(summary = "Estado del outbox y entregas (plataforma)", operationId = "outboxStats")
    public OutboxStats stats() {
        return notifications.stats(CurrentUser.id());
    }

    @PostMapping("/platform/outbox/{id}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Reencolar un evento en dead-letter", operationId = "retryOutboxEvent")
    public void retry(@PathVariable UUID id) {
        notifications.retryDead(CurrentUser.id(), id);
    }
}
