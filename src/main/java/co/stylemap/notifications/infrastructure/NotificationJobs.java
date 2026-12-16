package co.stylemap.notifications.infrastructure;

import co.stylemap.billing.application.BillingService;
import co.stylemap.payments.application.PaymentService;
import co.stylemap.notifications.application.NotificationService;
import co.stylemap.notifications.application.NotificationWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Jobs programados de la Fase 8. Se apagan con stylemap.jobs.enabled=false (las pruebas los invocan a mano para
 * ser deterministas). Con varias instancias es seguro: el worker usa SKIP LOCKED y los demas son idempotentes.
 */
@Component
@ConditionalOnProperty(name = "stylemap.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class NotificationJobs {

    private static final Logger log = LoggerFactory.getLogger(NotificationJobs.class);

    private final NotificationWorker worker;
    private final NotificationService notifications;
    private final BillingService billing;
    private final Duration reminderLead;
    private final PaymentService payments;
    private final Duration pendingPaymentTtl;
    private final Duration overlapLead;
    private final co.stylemap.organizations.application.BranchClosureService branches;

    public NotificationJobs(NotificationWorker worker, NotificationService notifications, BillingService billing,
            @Value("${stylemap.notifications.reminder-lead:PT24H}") Duration reminderLead, PaymentService payments,
            @Value("${stylemap.payments.pending-ttl:PT30M}") Duration pendingPaymentTtl,
            @Value("${stylemap.notifications.overlap-lead:PT30M}") Duration overlapLead,
            co.stylemap.organizations.application.BranchClosureService branches) {
        this.branches = branches;
        this.overlapLead = overlapLead;
        this.payments = payments;
        this.pendingPaymentTtl = pendingPaymentTtl;
        this.worker = worker;
        this.notifications = notifications;
        this.billing = billing;
        this.reminderLead = reminderLead;
    }

    @Scheduled(fixedDelayString = "${stylemap.notifications.worker-delay:PT5S}", initialDelayString = "PT20S")
    public void drainOutbox() {
        while (worker.processBatch(50) == 50) {
            // sigue mientras haya lotes llenos
        }
    }

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT40S")
    public void reminders() {
        int n = notifications.scheduleReminders(reminderLead);
        if (n > 0) {
            log.info("Recordatorios programados: {}", n);
        }
    }

    /** Aviso previo de citas cruzadas del cliente (por defecto 30 minutos antes). Solo avisa, no cancela. */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT50S")
    public void overlapReminders() {
        int n = notifications.scheduleOverlapReminders(overlapLead);
        if (n > 0) {
            log.info("Avisos de citas cruzadas: {}", n);
        }
    }

    /** Sedes cerradas cuya fecha de reapertura llegó: se le recuerda al negocio (no se reabren solas). */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT90S")
    public void reopenReminders() {
        try {
            int n = branches.remindDueReopenings();
            if (n > 0) {
                log.info("Recordatorios de reapertura de sedes: {}", n);
            }
        } catch (RuntimeException e) {
            log.warn("No se pudieron programar los recordatorios de reapertura: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT60S")
    public void subscriptions() {
        int n = billing.runLifecycle();
        if (n > 0) {
            log.info("Suscripciones actualizadas por vencimiento: {}", n);
        }
    }

    /** Respaldo del webhook: aplica la respuesta final del proveedor a pagos PSE pendientes de hace mas de 1 minuto. */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT75S")
    public void reconcilePendingPayments() {
        try {
            int n = payments.reconcilePending(Duration.ofMinutes(1), pendingPaymentTtl);
            if (n > 0) {
                log.info("Pagos PSE confirmados consultando al proveedor: {}", n);
            }
        } catch (RuntimeException e) {
            log.warn("No se pudo consultar el estado de pagos pendientes: {}", e.getMessage());
        }
    }

    /** Pagos PSE sin confirmacion del banco: vencen y se avisa al pagador. */
    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT90S")
    public void expirePendingPayments() {
        int n = payments.expirePending(pendingPaymentTtl);
        if (n > 0) {
            log.info("Pagos PSE vencidos sin confirmar: {}", n);
        }
    }
}
