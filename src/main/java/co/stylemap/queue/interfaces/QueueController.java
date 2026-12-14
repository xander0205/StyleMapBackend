package co.stylemap.queue.interfaces;

import co.stylemap.booking.application.WaitlistService;
import co.stylemap.booking.application.WaitlistService.JoinWaitlist;
import co.stylemap.booking.application.WaitlistService.WaitlistView;
import co.stylemap.queue.application.QueueService;
import co.stylemap.queue.application.QueueService.Board;
import co.stylemap.queue.application.QueueService.JoinCommand;
import co.stylemap.queue.application.QueueService.PublicQueue;
import co.stylemap.queue.application.QueueService.ServiceStrategy;
import co.stylemap.queue.application.QueueService.Settings;
import co.stylemap.queue.application.QueueService.TicketView;
import co.stylemap.shared.idempotency.IdempotencyService;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/**
 * Fila virtual (turnos) y lista de espera. Tomar turno, cancelarlo y entrar a la lista de espera exigen
 * Idempotency-Key. La estrategia de la fila la define la sede; el cliente nunca la elige.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Fila y lista de espera")
public class QueueController {

    /** branchId para la fila de una sede, o independentProfessionalUserId para la fila propia del profesional. */
    public record JoinRequest(UUID branchId, @NotEmpty @Size(max = 3) List<@NotNull UUID> serviceIds,
            UUID preferredProfessionalUserId, UUID independentProfessionalUserId) {
    }

    public record IndependentQueueStatus(@NotNull String status) {
    }

    public record CancelRequest(@Size(max = 300) String reason) {
    }

    public record CallNextRequest(@NotNull UUID professionalUserId) {
    }

    public record DelayRequest(@Min(1) @Max(120) int minutes) {
    }

    public record PriorityRequest(@Min(0) @Max(10) int priority, @NotNull @Size(min = 3, max = 300) String reason) {
    }

    public record ReassignRequest(UUID professionalUserId) {
    }

    public record SettingsRequest(@NotNull String strategy, Boolean allowProfessionalChoice, @NotNull String status,
            @Min(0) @Max(120) Integer noShowToleranceMinutes, Boolean professionalCanMarkNoShow,
            @Min(1) @Max(10) Integer approachPositions, @Min(1) @Max(120) Integer etaChangeNotifyMinutes,
            List<@Valid ServiceStrategyRequest> serviceStrategies) {
        Settings toSettings() {
            return new Settings(strategy, !Boolean.FALSE.equals(allowProfessionalChoice), status,
                    noShowToleranceMinutes == null ? 10 : noShowToleranceMinutes, Boolean.TRUE.equals(professionalCanMarkNoShow),
                    approachPositions == null ? 2 : approachPositions, etaChangeNotifyMinutes == null ? 10 : etaChangeNotifyMinutes,
                    serviceStrategies == null ? List.of()
                            : serviceStrategies.stream().map(s -> new ServiceStrategy(s.serviceId(), s.strategy())).toList());
        }
    }

    public record ServiceStrategyRequest(@NotNull UUID serviceId, @NotNull String strategy) {
    }

    public record WaitlistRequest(@NotNull UUID branchId, @NotNull UUID serviceId,
            @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, @NotNull LocalTime fromTime,
            @NotNull LocalTime toTime) {
    }

    private final QueueService queues;
    private final WaitlistService waitlist;
    private final IdempotencyService idempotency;

    public QueueController(QueueService queues, WaitlistService waitlist, IdempotencyService idempotency) {
        this.queues = queues;
        this.waitlist = waitlist;
        this.idempotency = idempotency;
    }

    // ---------------- Cliente ----------------

    @GetMapping("/public/branches/{branchId}/queue")
    @Operation(summary = "Estado publico de la fila de una sede", operationId = "getPublicQueue")
    public PublicQueue publicQueue(@PathVariable UUID branchId) {
        return queues.publicQueue(branchId);
    }

    @GetMapping("/public/queues/load")
    @Operation(summary = "Semaforo de la fila de hoy en varias sedes (verde, amarillo, rojo)", operationId = "getQueueLoads")
    public java.util.List<QueueService.QueueLoad> loads(@RequestParam("branchId") java.util.List<UUID> branchIds) {
        return queues.publicLoads(branchIds);
    }

    @PostMapping("/queue-tickets")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(summary = "Tomar turno en la fila de una sede", operationId = "joinQueue")
    public TicketView join(@RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody JoinRequest req) {
        UUID me = CurrentUser.id();
        return idempotency.run("queue.join", me, key, req, TicketView.class,
                () -> queues.join(me, new JoinCommand(req.branchId(), req.serviceIds(), req.preferredProfessionalUserId(),
                        req.independentProfessionalUserId())));
    }

    @GetMapping("/public/professionals/{userId}/queue")
    @Operation(summary = "Estado publico de la fila propia de un profesional independiente",
            operationId = "getPublicIndependentQueue")
    public PublicQueue publicIndependentQueue(@PathVariable UUID userId) {
        return queues.publicIndependentQueue(userId);
    }

    @GetMapping("/me/independent-workspace/queue")
    @Operation(summary = "Mi fila de hoy (espacio independiente)", operationId = "getIndependentQueueBoard")
    public Board independentBoard() {
        return queues.independentBoard(CurrentUser.id());
    }

    @PutMapping("/me/independent-workspace/queue/status")
    @Operation(summary = "Abrir por hoy, pausar o cerrar mi fila", operationId = "setIndependentQueueStatus")
    public Board independentStatus(@Valid @RequestBody IndependentQueueStatus req) {
        return queues.independentStatus(CurrentUser.id(), req.status());
    }

    @PostMapping("/me/independent-workspace/queue/call-next")
    @Operation(summary = "Llamar al siguiente turno de mi fila", operationId = "callNextIndependentTicket")
    public TicketView independentCallNext() {
        return queues.independentCallNext(CurrentUser.id());
    }

    @GetMapping("/me/queue-tickets")
    @Operation(summary = "Mis turnos (recientes)", operationId = "listMyQueueTickets")
    public List<TicketView> mine() {
        return queues.mine(CurrentUser.id());
    }

    @GetMapping("/queue-tickets/{id}")
    @Operation(summary = "Turno en vivo: posicion y ETA estimada", operationId = "getQueueTicket")
    public TicketView get(@PathVariable UUID id) {
        return queues.get(CurrentUser.id(), id);
    }

    @PostMapping("/queue-tickets/{id}/cancel")
    @Transactional
    @Operation(summary = "Cancelar turno (cliente) o retirarlo (sede, con motivo)", operationId = "cancelQueueTicket")
    public TicketView cancel(@RequestHeader(value = "Idempotency-Key", required = false) String key, @PathVariable UUID id,
            @Valid @RequestBody(required = false) CancelRequest req) {
        UUID me = CurrentUser.id();
        CancelRequest body = req == null ? new CancelRequest(null) : req;
        return idempotency.run("queue.cancel:" + id, me, key, body, TicketView.class,
                () -> queues.cancel(me, id, body.reason()));
    }

    // ---------------- Sede y profesional ----------------

    @GetMapping("/branches/{branchId}/queue")
    @Operation(summary = "Tablero de la fila de hoy (solo esta sede)", operationId = "getQueueBoard")
    public Board board(@PathVariable UUID branchId) {
        return queues.board(CurrentUser.id(), branchId);
    }

    @PutMapping("/branches/{branchId}/queue")
    @Operation(summary = "Configurar la fila: estrategia, pausa/cierre, tolerancia de no-show, avisos",
            operationId = "updateQueueSettings")
    public Board updateSettings(@PathVariable UUID branchId, @Valid @RequestBody SettingsRequest req) {
        return queues.updateSettings(CurrentUser.id(), branchId, req.toSettings());
    }

    public record LinesRequest(@jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Size(max = 10)
            List<@Valid LineRequest> lines) {
    }

    public record LineRequest(UUID id, @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 80) String name,
            @jakarta.validation.constraints.NotEmpty @jakarta.validation.constraints.Size(max = 30) List<UUID> serviceIds) {
    }

    /** Filas por grupo de servicios de la sede (ADR-0021). Reemplaza la lista completa. */
    @PutMapping("/branches/{branchId}/queue/lines")
    @Operation(summary = "Definir las filas por grupo de servicios de una sede", operationId = "updateQueueLines")
    public Board updateLines(@PathVariable UUID branchId, @Valid @RequestBody LinesRequest req) {
        return queues.updateLines(CurrentUser.id(), branchId,
                req.lines().stream().map(l -> new QueueService.LineInput(l.id(), l.name(), l.serviceIds())).toList());
    }

    @PostMapping("/branches/{branchId}/queue/call-next")
    @Operation(summary = "Llamar al siguiente turno que cabe para un profesional", operationId = "callNextTicket")
    public TicketView callNext(@PathVariable UUID branchId, @Valid @RequestBody CallNextRequest req) {
        return queues.callNext(CurrentUser.id(), branchId, req.professionalUserId());
    }

    @GetMapping("/me/queue-branches")
    @Operation(summary = "Sedes con fila donde atiendo (profesional)", operationId = "listMyQueueBranches")
    public List<QueueService.MyQueueBranch> myQueueBranches() {
        return queues.myQueueBranches(CurrentUser.id());
    }

    @GetMapping("/me/queue-work")
    @Operation(summary = "Turnos que puedo atender hoy en una sede (profesional)", operationId = "listMyQueueWork")
    public List<TicketView> myWork(@RequestParam UUID branchId) {
        return queues.myWork(CurrentUser.id(), branchId);
    }

    @PostMapping("/queue-tickets/{id}/start")
    @Operation(operationId = "startQueueTicket")
    public TicketView start(@PathVariable UUID id) {
        return queues.start(CurrentUser.id(), id);
    }

    @PostMapping("/queue-tickets/{id}/finish")
    @Operation(operationId = "finishQueueTicket")
    public TicketView finish(@PathVariable UUID id) {
        return queues.finish(CurrentUser.id(), id);
    }

    @PostMapping("/queue-tickets/{id}/no-show")
    @Operation(summary = "No se presento (tras la tolerancia)", operationId = "markQueueTicketNoShow")
    public TicketView noShow(@PathVariable UUID id) {
        return queues.noShow(CurrentUser.id(), id);
    }

    @PostMapping("/queue-tickets/{id}/delay")
    @Operation(summary = "Registrar retraso de la atencion en curso", operationId = "delayQueueTicket")
    public TicketView delay(@PathVariable UUID id, @Valid @RequestBody DelayRequest req) {
        return queues.delay(CurrentUser.id(), id, req.minutes());
    }

    @PostMapping("/queue-tickets/{id}/priority")
    @Operation(summary = "Prioridad legitima con motivo (personal de la sede)", operationId = "prioritizeQueueTicket")
    public TicketView priority(@PathVariable UUID id, @Valid @RequestBody PriorityRequest req) {
        return queues.prioritize(CurrentUser.id(), id, req.priority(), req.reason());
    }

    @PutMapping("/queue-tickets/{id}/professional")
    @Operation(summary = "Mover un turno en espera a otro profesional (null = fila compartida)",
            operationId = "reassignQueueTicket")
    public TicketView reassign(@PathVariable UUID id, @RequestBody ReassignRequest req) {
        return queues.reassign(CurrentUser.id(), id, req.professionalUserId());
    }

    // ---------------- Lista de espera de citas ----------------

    @PostMapping("/waitlist")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(summary = "Avisarme si se libera un horario", operationId = "joinWaitlist")
    public WaitlistView joinWaitlist(@RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody WaitlistRequest req) {
        UUID me = CurrentUser.id();
        return idempotency.run("waitlist.join", me, key, req, WaitlistView.class, () -> waitlist.join(me,
                new JoinWaitlist(req.branchId(), req.serviceId(), req.date(), req.fromTime(), req.toTime())));
    }

    @GetMapping("/me/waitlist")
    @Operation(operationId = "listMyWaitlist")
    public List<WaitlistView> myWaitlist() {
        return waitlist.mine(CurrentUser.id());
    }

    @DeleteMapping("/waitlist/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "leaveWaitlist")
    public void leaveWaitlist(@PathVariable UUID id) {
        waitlist.cancel(CurrentUser.id(), id);
    }

    @GetMapping("/branches/{branchId}/waitlist")
    @Operation(summary = "Lista de espera de la sede en una fecha", operationId = "listBranchWaitlist")
    public List<WaitlistView> branchWaitlist(@PathVariable UUID branchId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return waitlist.forBranch(CurrentUser.id(), branchId, date);
    }
}
