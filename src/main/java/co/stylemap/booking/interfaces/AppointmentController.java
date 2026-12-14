package co.stylemap.booking.interfaces;

import co.stylemap.booking.application.AppointmentReader.AppointmentView;
import co.stylemap.booking.application.BookingPolicyService;
import co.stylemap.booking.application.BookingPolicyService.Policy;
import co.stylemap.booking.application.BookingService;
import co.stylemap.booking.application.BookingService.BookCommand;
import co.stylemap.booking.application.CustomerOverlaps;
import co.stylemap.shared.web.ApiException;
import co.stylemap.booking.domain.AppointmentStatus;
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
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Citas. Crear, cancelar y reprogramar exigen la cabecera Idempotency-Key: reintentar con la misma clave
 * devuelve la misma respuesta sin duplicar efectos.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Reservas")
public class AppointmentController {

    public record BookRequest(UUID branchId, UUID independentProfessionalUserId,
            @NotEmpty @Size(max = 5) List<@NotNull UUID> serviceIds, UUID professionalUserId,
            @NotNull OffsetDateTime startsAt, Boolean hold, @Size(max = 500) String notes,
            @Size(max = 10) String serviceMode, @Size(max = 250) String serviceAddress) {
    }

    public record CancelRequest(@Size(max = 300) String reason) {
    }

    public record RescheduleRequest(@NotNull OffsetDateTime startsAt) {
    }

    public record StatusRequest(@NotNull AppointmentStatus status, @Size(max = 300) String reason) {
    }

    public record ReassignRequest(@NotNull UUID professionalUserId) {
    }

    public record PolicyRequest(@Min(0) @Max(10080) int minNoticeMinutes, @Min(0) @Max(10080) int cancellationCutoffMinutes,
            @Min(1) @Max(60) int holdMinutes, @Min(0) @Max(120) Integer noShowToleranceMinutes,
            Boolean professionalCanMarkNoShow) {
        Policy toPolicy() {
            return new Policy(minNoticeMinutes, cancellationCutoffMinutes, holdMinutes,
                    noShowToleranceMinutes == null ? 10 : noShowToleranceMinutes,
                    Boolean.TRUE.equals(professionalCanMarkNoShow));
        }
    }

    private final BookingService booking;
    private final BookingPolicyService policies;
    private final IdempotencyService idempotency;
    private final CustomerOverlaps overlaps;

    public AppointmentController(BookingService booking, BookingPolicyService policies, IdempotencyService idempotency,
            CustomerOverlaps overlaps) {
        this.overlaps = overlaps;
        this.booking = booking;
        this.policies = policies;
        this.idempotency = idempotency;
    }

    @PostMapping("/appointments")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(summary = "Reservar (sede o espacio independiente). hold=true retiene el horario unos minutos",
            operationId = "bookAppointment")
    public AppointmentView book(@RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody BookRequest req) {
        UUID me = CurrentUser.id();
        return idempotency.run("appointment.create", me, key, req, AppointmentView.class,
                () -> booking.book(me, new BookCommand(req.branchId(), req.independentProfessionalUserId(), req.serviceIds(),
                        req.professionalUserId(), req.startsAt(), Boolean.TRUE.equals(req.hold()), req.notes(),
                        req.serviceMode(), req.serviceAddress())));
    }

    @PostMapping("/appointments/{id}/confirm")
    @Operation(summary = "Confirmar una cita retenida", operationId = "confirmAppointment")
    public AppointmentView confirm(@PathVariable UUID id) {
        return booking.confirm(CurrentUser.id(), id);
    }

    @PostMapping("/appointments/{id}/cancel")
    @Transactional
    @Operation(summary = "Cancelar (cliente dentro de la politica; sede o profesional independiente con motivo)",
            operationId = "cancelAppointment")
    public AppointmentView cancel(@RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable UUID id, @Valid @RequestBody(required = false) CancelRequest req) {
        UUID me = CurrentUser.id();
        String reason = req == null ? null : req.reason();
        return idempotency.run("appointment.cancel:" + id, me, key, req == null ? new CancelRequest(null) : req,
                AppointmentView.class, () -> booking.cancel(me, id, reason));
    }

    @PostMapping("/appointments/{id}/reschedule")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(summary = "Reprogramar: crea una cita nueva y deja la original como RESCHEDULED",
            operationId = "rescheduleAppointment")
    public AppointmentView reschedule(@RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable UUID id, @Valid @RequestBody RescheduleRequest req) {
        UUID me = CurrentUser.id();
        return idempotency.run("appointment.reschedule:" + id, me, key, req, AppointmentView.class,
                () -> booking.reschedule(me, id, req.startsAt()));
    }

    @PostMapping("/appointments/{id}/status")
    @Operation(summary = "Llegada, inicio, fin o no-show (personal de la sede)", operationId = "changeAppointmentStatus")
    public AppointmentView status(@PathVariable UUID id, @Valid @RequestBody StatusRequest req) {
        return booking.changeStatus(CurrentUser.id(), id, req.status(), req.reason());
    }

    @PutMapping("/appointments/{id}/items/{itemId}/professional")
    @Operation(summary = "Reasignar profesional (personal de la sede)", operationId = "reassignAppointmentItem")
    public AppointmentView reassign(@PathVariable UUID id, @PathVariable UUID itemId, @Valid @RequestBody ReassignRequest req) {
        return booking.reassign(CurrentUser.id(), id, itemId, req.professionalUserId());
    }

    @GetMapping("/appointments/{id}")
    @Operation(operationId = "getAppointment")
    public AppointmentView get(@PathVariable UUID id) {
        return booking.get(CurrentUser.id(), id);
    }

    @GetMapping("/me/schedule-conflicts")
    @Operation(summary = "Mis citas y turnos activos que se cruzan con un horario (para reconfirmar antes de reservar)",
            operationId = "listMyScheduleConflicts")
    public CustomerOverlaps.Check conflicts(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startsAt,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime endsAt) {
        if (!endsAt.isAfter(startsAt) || java.time.Duration.between(startsAt, endsAt).toHours() > 48) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_RANGE", "Rango de horas invalido (maximo 48 horas).");
        }
        return overlaps.check(CurrentUser.id(), startsAt.toInstant(), endsAt.toInstant());
    }

    @GetMapping("/me/appointments")
    @Operation(summary = "Mis citas como cliente", operationId = "listMyAppointments")
    public List<AppointmentView> mine() {
        return booking.mine(CurrentUser.id());
    }

    @GetMapping("/branches/{branchId}/appointments")
    @Operation(summary = "Citas de la sede en una fecha (solo este contexto)", operationId = "listBranchAppointments")
    public List<AppointmentView> forBranch(@PathVariable UUID branchId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return booking.forBranch(CurrentUser.id(), branchId, date);
    }

    @GetMapping("/me/independent-workspace/appointments")
    @Operation(summary = "Citas de mi espacio independiente", operationId = "listIndependentAppointments")
    public List<AppointmentView> forIndependent(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return booking.forIndependent(CurrentUser.id(), date);
    }

    @GetMapping("/branches/{branchId}/booking-policy")
    @Operation(operationId = "getBranchBookingPolicy")
    public Policy branchPolicy(@PathVariable UUID branchId) {
        return policies.forBranch(CurrentUser.id(), branchId);
    }

    @PutMapping("/branches/{branchId}/booking-policy")
    @Operation(operationId = "updateBranchBookingPolicy")
    public Policy updateBranchPolicy(@PathVariable UUID branchId, @Valid @RequestBody PolicyRequest req) {
        return policies.updateBranch(CurrentUser.id(), branchId, req.toPolicy());
    }

    @GetMapping("/me/independent-workspace/booking-policy")
    @Operation(operationId = "getIndependentBookingPolicy")
    public Policy independentPolicy() {
        return policies.forIndependent(CurrentUser.id());
    }

    @PutMapping("/me/independent-workspace/booking-policy")
    @Operation(operationId = "updateIndependentBookingPolicy")
    public Policy updateIndependentPolicy(@Valid @RequestBody PolicyRequest req) {
        return policies.updateIndependent(CurrentUser.id(), req.toPolicy());
    }
}
