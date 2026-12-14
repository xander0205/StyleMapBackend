package co.stylemap.scheduling.interfaces;

import co.stylemap.scheduling.application.AgendaService;
import co.stylemap.scheduling.application.AgendaService.AgendaView;
import co.stylemap.scheduling.application.AgendaService.Availability;
import co.stylemap.scheduling.application.ScheduleService;
import co.stylemap.scheduling.application.ScheduleService.ItemRequest;
import co.stylemap.scheduling.application.ScheduleService.ScheduleItem;
import co.stylemap.scheduling.application.ScheduleService.ScheduleView;
import co.stylemap.scheduling.domain.ScheduleKind;
import co.stylemap.shared.security.CurrentUser;
import co.stylemap.shared.web.NotFound;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Agenda", description = "Jornadas, disponibilidad publicada, bloqueos, ausencias y cierres por contexto")
public class ScheduleController {

    private static final String KINDS =
            "{kind:work-shifts|availability-rules|availability-extras|schedule-blocks|time-off|closures}";

    /**
     * Recurrentes (work-shifts, availability-rules): weekday 1-7, startTime, endTime, validFrom, validTo.
     * Intervalos (availability-extras, schedule-blocks, time-off, closures): startsAt y endsAt en hora local del contexto.
     */
    public record ItemBody(UUID professionalUserId, Integer weekday, LocalTime startTime, LocalTime endTime,
            LocalDate validFrom, LocalDate validTo, LocalDateTime startsAt, LocalDateTime endsAt,
            @Size(max = 200) String reason, @Size(max = 10) String serviceMode) {
        ItemRequest toRequest() {
            return new ItemRequest(professionalUserId, weekday, startTime, endTime, validFrom, validTo, startsAt, endsAt,
                    reason, serviceMode);
        }
    }

    private final ScheduleService schedules;
    private final AgendaService agenda;

    public ScheduleController(ScheduleService schedules, AgendaService agenda) {
        this.schedules = schedules;
        this.agenda = agenda;
    }

    // ---- Sede ----

    @GetMapping("/branches/{branchId}/agenda")
    @Operation(summary = "Calendario semanal de la sede, por profesional (solo este contexto)", operationId = "getBranchAgenda")
    public AgendaService.BranchAgendaView branchAgenda(@PathVariable UUID branchId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return agenda.branchAgenda(CurrentUser.id(), branchId, from, to);
    }

    @GetMapping("/branches/{branchId}/schedule")
    @Operation(summary = "Agenda de la sede (solo este contexto)", operationId = "getBranchSchedule")
    public ScheduleView branchSchedule(@PathVariable UUID branchId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return schedules.branchSchedule(CurrentUser.id(), branchId, from, to);
    }

    @PostMapping("/branches/{branchId}/" + KINDS)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear elemento de agenda en la sede", operationId = "createBranchScheduleItem")
    public ScheduleItem createInBranch(@PathVariable UUID branchId, @PathVariable String kind,
            @Valid @RequestBody ItemBody body) {
        return schedules.createInBranch(CurrentUser.id(), branchId, kind(kind), body.toRequest());
    }

    @DeleteMapping("/branches/{branchId}/" + KINDS + "/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteBranchScheduleItem")
    public void deleteInBranch(@PathVariable UUID branchId, @PathVariable String kind, @PathVariable UUID itemId) {
        schedules.deleteInBranch(CurrentUser.id(), branchId, kind(kind), itemId);
    }

    // ---- Espacio independiente (solo el profesional duenno) ----

    @GetMapping("/me/independent-workspace/schedule")
    @Operation(operationId = "getIndependentSchedule")
    public ScheduleView independentSchedule(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return schedules.independentSchedule(CurrentUser.id(), from, to);
    }

    @PostMapping("/me/independent-workspace/" + KINDS)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createIndependentScheduleItem")
    public ScheduleItem createInIndependent(@PathVariable String kind, @Valid @RequestBody ItemBody body) {
        return schedules.createInIndependent(CurrentUser.id(), kind(kind), body.toRequest());
    }

    @DeleteMapping("/me/independent-workspace/" + KINDS + "/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteIndependentScheduleItem")
    public void deleteInIndependent(@PathVariable String kind, @PathVariable UUID itemId) {
        schedules.deleteInIndependent(CurrentUser.id(), kind(kind), itemId);
    }

    // ---- Vista consolidada privada ----

    @GetMapping("/me/agenda")
    @Operation(summary = "Mi agenda consolidada privada (todos mis contextos, con advertencias de cruce)",
            operationId = "getMyAgenda")
    public AgendaView myAgenda(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return agenda.myAgenda(CurrentUser.id(), from, to);
    }

    // ---- Publico ----

    @GetMapping("/public/branches/{branchId}/availability")
    @Operation(summary = "Franjas disponibles de un servicio en la sede (orientativas)", operationId = "getBranchAvailability")
    public Availability branchAvailability(@PathVariable UUID branchId, @RequestParam("serviceId") java.util.List<UUID> serviceIds,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) UUID professionalUserId) {
        return agenda.branchAvailability(branchId, serviceIds, date, professionalUserId);
    }

    @GetMapping("/public/branches/{branchId}/calendar")
    @Operation(summary = "Dias con cupo para los servicios elegidos (calendario)", operationId = "getBranchCalendar")
    public java.util.List<AgendaService.CalendarDay> branchCalendar(@PathVariable UUID branchId,
            @RequestParam("serviceId") java.util.List<UUID> serviceIds,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) UUID professionalUserId) {
        return agenda.branchCalendar(branchId, serviceIds, from, to, professionalUserId);
    }

    @GetMapping("/public/branches/{branchId}/hours")
    @Operation(summary = "Horario publicado de la sede y de cada profesional", operationId = "getBranchHours")
    public AgendaService.BranchHours branchHours(@PathVariable UUID branchId) {
        return agenda.branchHours(branchId);
    }

    @GetMapping("/public/professionals/{userId}/independent-availability")
    @Operation(summary = "Franjas del espacio independiente del profesional", operationId = "getIndependentAvailability")
    public Availability independentAvailability(@PathVariable UUID userId, @RequestParam("serviceId") java.util.List<UUID> serviceIds,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) String mode) {
        return agenda.independentAvailability(userId, serviceIds, date, mode);
    }

    @GetMapping("/public/professionals/{userId}/independent-calendar")
    @Operation(summary = "Dias con cupo en la agenda independiente (por modalidad)", operationId = "getIndependentCalendar")
    public java.util.List<AgendaService.CalendarDay> independentCalendar(@PathVariable UUID userId,
            @RequestParam("serviceId") java.util.List<UUID> serviceIds, @RequestParam(required = false) String mode) {
        return agenda.independentCalendar(userId, serviceIds, mode);
    }

    @GetMapping("/public/professionals/{userId}/agendas")
    @Operation(summary = "Agendas donde se puede reservar o tomar turno con el profesional", operationId = "getProfessionalAgendas")
    public AgendaService.ProfessionalAgendas professionalAgendas(@PathVariable UUID userId) {
        return agenda.professionalAgendas(userId);
    }

    private static ScheduleKind kind(String path) {
        return ScheduleKind.fromPath(path).orElseThrow(NotFound::resource);
    }
}
