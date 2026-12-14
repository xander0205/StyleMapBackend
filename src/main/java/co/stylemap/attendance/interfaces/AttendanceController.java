package co.stylemap.attendance.interfaces;

import co.stylemap.attendance.application.CheckInService;
import co.stylemap.attendance.application.CheckInService.CheckInResult;
import co.stylemap.attendance.application.ServiceMetricsService;
import co.stylemap.attendance.application.ServiceMetricsService.Metrics;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Codigo de llegada y metricas de atencion (ADR-0022). */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Atencion y metricas")
public class AttendanceController {

    public record CheckInRequest(@NotBlank @Size(max = 12) String code) {
    }

    private final CheckInService checkIns;
    private final ServiceMetricsService metrics;

    public AttendanceController(CheckInService checkIns, ServiceMetricsService metrics) {
        this.checkIns = checkIns;
        this.metrics = metrics;
    }

    @PostMapping("/check-ins")
    @Operation(summary = "Aceptar una cita o un turno llamado con el codigo de llegada del cliente",
            description = "Errores: INVALID_CHECK_IN_CODE (422), CHECK_IN_CODE_NOT_FOUND (404), TICKET_NOT_CALLED (409).",
            operationId = "checkIn")
    public CheckInResult checkIn(@Valid @RequestBody CheckInRequest req) {
        return checkIns.checkIn(CurrentUser.id(), req.code());
    }

    @GetMapping("/branches/{branchId}/service-metrics")
    @Operation(summary = "Metricas de atencion de una sede (por defecto, los ultimos 30 dias)",
            operationId = "branchServiceMetrics")
    public Metrics branchMetrics(@PathVariable UUID branchId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return metrics.forBranch(CurrentUser.id(), branchId, from, to);
    }

    @GetMapping("/me/service-metrics")
    @Operation(summary = "Mis metricas como profesional, en todas mis sedes y mi espacio independiente",
            operationId = "myServiceMetrics")
    public Metrics myMetrics(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return metrics.forProfessional(CurrentUser.id(), from, to);
    }
}
