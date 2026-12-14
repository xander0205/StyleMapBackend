package co.stylemap.scheduling.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.scheduling.application.ScheduleQueries.Ctx;
import co.stylemap.scheduling.application.ScheduleQueries.IntervalRow;
import co.stylemap.scheduling.application.ScheduleQueries.RecurringRow;
import co.stylemap.scheduling.domain.ScheduleKind;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Administracion de la agenda de UN contexto (ADR-0003, ADR-0011).
 * <ul>
 *   <li>Sede: requiere SCHEDULE_READ / SCHEDULE_MANAGE sobre esa sede. Sin permiso: 404 auditado.</li>
 *   <li>Espacio independiente: solo su duenno. Ningun rol de negocio ni de plataforma lo cubre.</li>
 * </ul>
 * Los solapamientos se rechazan solo dentro del mismo contexto y profesional (exclusion compuesta en BD).
 */
@Service
public class ScheduleService {

    public record ItemRequest(UUID professionalUserId, Integer weekday, LocalTime startTime, LocalTime endTime,
            LocalDate validFrom, LocalDate validTo, LocalDateTime startsAt, LocalDateTime endsAt, String reason,
            String serviceMode) {

        public ItemRequest(UUID professionalUserId, Integer weekday, LocalTime startTime, LocalTime endTime,
                LocalDate validFrom, LocalDate validTo, LocalDateTime startsAt, LocalDateTime endsAt, String reason) {
            this(professionalUserId, weekday, startTime, endTime, validFrom, validTo, startsAt, endsAt, reason, null);
        }
    }

    /** Elemento de agenda. Recurrentes: weekday/startTime/endTime/valid*. Intervalos: startsAt/endsAt con offset. */
    public record ScheduleItem(UUID id, String kind, UUID professionalUserId, String professionalName, Integer weekday,
            LocalTime startTime, LocalTime endTime, LocalDate validFrom, LocalDate validTo, OffsetDateTime startsAt,
            OffsetDateTime endsAt, String reason, String serviceMode) {
    }

    public record ScheduleView(UUID contextId, String contextType, String contextName, String timezone, LocalDate from,
            LocalDate to, List<ScheduleItem> items) {
    }

    static final int MAX_RANGE_DAYS = 62;
    private static final Duration MAX_INTERVAL = Duration.ofDays(92);
    private static final Duration MAX_EXTRA = Duration.ofHours(24);

    private final JdbcClient jdbc;
    private final ScheduleQueries queries;
    private final AccessPolicy access;
    private final AuditService audit;
    private final Clock clock;

    public ScheduleService(JdbcClient jdbc, ScheduleQueries queries, AccessPolicy access, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.queries = queries;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    // ---------------- Sede (contexto BUSINESS_BRANCH) ----------------

    @Transactional(readOnly = true)
    public ScheduleView branchSchedule(UUID actor, UUID branchId, LocalDate from, LocalDate to) {
        return view(branchCtx(actor, branchId, Permission.SCHEDULE_READ), from, to);
    }

    @Transactional
    public ScheduleItem createInBranch(UUID actor, UUID branchId, ScheduleKind kind, ItemRequest req) {
        return create(actor, branchCtx(actor, branchId, Permission.SCHEDULE_MANAGE), kind, req);
    }

    @Transactional
    public void deleteInBranch(UUID actor, UUID branchId, ScheduleKind kind, UUID itemId) {
        delete(actor, branchCtx(actor, branchId, Permission.SCHEDULE_MANAGE), kind, itemId);
    }

    // ---------------- Espacio independiente (solo el duenno) ----------------

    @Transactional(readOnly = true)
    public ScheduleView independentSchedule(UUID actor, LocalDate from, LocalDate to) {
        return view(queries.independentContextOf(actor), from, to);
    }

    @Transactional
    public ScheduleItem createInIndependent(UUID actor, ScheduleKind kind, ItemRequest req) {
        return create(actor, queries.independentContextOf(actor), kind, req);
    }

    @Transactional
    public void deleteInIndependent(UUID actor, ScheduleKind kind, UUID itemId) {
        delete(actor, queries.independentContextOf(actor), kind, itemId);
    }

    // ---------------- Nucleo ----------------

    private Ctx branchCtx(UUID actor, UUID branchId, Permission permission) {
        Ctx ctx = queries.branchContext(branchId);
        access.require(actor, permission, ResourceScope.branch(ctx.tenantId(), ctx.businessId(), branchId), "branch", branchId);
        return ctx;
    }

    private ScheduleView view(Ctx ctx, LocalDate from, LocalDate to) {
        checkRange(from, to);
        Instant f = from.atStartOfDay(ctx.zone()).toInstant();
        Instant t = to.plusDays(1).atStartOfDay(ctx.zone()).toInstant();
        List<ScheduleItem> items = new ArrayList<>();
        for (ScheduleKind kind : ScheduleKind.values()) {
            if (ctx.independent() && !kind.allowedInIndependent()) {
                continue;
            }
            if (kind.recurring()) {
                queries.recurring(kind, ctx.id(), null, from, to).forEach(r -> items.add(item(r)));
            } else {
                queries.intervals(kind, ctx.id(), null, f, t).forEach(r -> items.add(item(r, ctx)));
            }
        }
        return new ScheduleView(ctx.id(), ctx.type(), ctx.name(), ctx.zone().getId(), from, to, items);
    }

    private ScheduleItem create(UUID actor, Ctx ctx, ScheduleKind kind, ItemRequest req) {
        if (ctx.independent() && !kind.allowedInIndependent()) {
            throw invalid("KIND_NOT_ALLOWED", kind == ScheduleKind.WORK_SHIFT
                    ? "La jornada laboral solo existe en un negocio. En tu espacio publica disponibilidad."
                    : "En tu espacio independiente usa bloqueos o ausencias.");
        }
        UUID professional = resolveProfessional(ctx, kind, req.professionalUserId());
        UUID id = UUID.randomUUID();
        Map<String, Object> state = new HashMap<>();
        state.put("kind", kind.name());
        state.put("professionalUserId", professional == null ? null : professional.toString());
        try {
            if (kind.recurring()) {
                insertRecurring(actor, ctx, kind, id, professional, req, state);
            } else {
                insertInterval(actor, ctx, kind, id, professional, req, state);
            }
        } catch (DataAccessException e) {
            if (isExclusionViolation(e)) {
                throw new ApiException(HttpStatus.CONFLICT, "SCHEDULE_OVERLAP",
                        "Se cruza con otra franja del mismo tipo para este profesional en este mismo contexto.");
            }
            throw e;
        }
        audit.record(new Entry(actor, "SCHEDULE_ITEM_CREATED", kind.table(), id, ctx.tenantId(), ctx.id(),
                Outcome.SUCCESS, null, state));
        return find(ctx, kind, id);
    }

    private void insertRecurring(UUID actor, Ctx ctx, ScheduleKind kind, UUID id, UUID professional, ItemRequest req,
            Map<String, Object> state) {
        if (req.weekday() == null || req.weekday() < 1 || req.weekday() > 7) {
            throw invalid("INVALID_WEEKDAY", "El dia debe ir de 1 (lunes) a 7 (domingo).");
        }
        if (req.startTime() == null || req.endTime() == null || !req.startTime().isBefore(req.endTime())) {
            throw invalid("INVALID_TIME_RANGE", "La hora de inicio debe ser anterior a la de fin (sin cruzar medianoche).");
        }
        LocalDate validFrom = req.validFrom() != null ? req.validFrom() : LocalDate.now(clock.withZone(ctx.zone()));
        if (req.validTo() != null && req.validTo().isBefore(validFrom)) {
            throw invalid("INVALID_VALIDITY", "La vigencia final no puede ser anterior a la inicial.");
        }
        int startMin = req.startTime().getHour() * 60 + req.startTime().getMinute();
        int endMin = req.endTime().getHour() * 60 + req.endTime().getMinute();
        String mode = req.serviceMode() == null || req.serviceMode().isBlank() ? null : req.serviceMode().trim().toUpperCase();
        if (mode != null && (!ctx.independent() || kind != ScheduleKind.AVAILABILITY_RULE)) {
            throw invalid("SERVICE_MODE_NOT_ALLOWED", "La modalidad solo aplica a la disponibilidad de tu espacio independiente.");
        }
        if (mode != null && !mode.equals("AT_HOME") && !mode.equals("AT_PLACE")) {
            throw invalid("INVALID_SERVICE_MODE", "La modalidad es a domicilio (AT_HOME) o en tu lugar (AT_PLACE).");
        }
        String branchCol = kind == ScheduleKind.WORK_SHIFT ? ", branch_id" : "";
        String branchVal = kind == ScheduleKind.WORK_SHIFT ? ", :branch" : "";
        String modeCol = kind == ScheduleKind.AVAILABILITY_RULE ? ", service_mode" : "";
        String modeVal = kind == ScheduleKind.AVAILABILITY_RULE ? ", :mode" : "";
        state.put("serviceMode", mode);
        jdbc.sql("insert into " + kind.table() + " (id, operating_context_id, tenant_id" + branchCol
                        + ", professional_user_id, weekday, start_min, end_min, valid_from, valid_to, created_by" + modeCol + ")"
                        + " values (:id, :ctx, :tenant" + branchVal + ", :p, :wd, :s, :e, :vf, :vt, :by" + modeVal + ")")
                .param("mode", mode)
                .param("id", id).param("ctx", ctx.id()).param("tenant", ctx.tenantId()).param("branch", ctx.branchId())
                .param("p", professional).param("wd", req.weekday()).param("s", startMin).param("e", endMin)
                .param("vf", validFrom).param("vt", req.validTo()).param("by", actor)
                .update();
        state.put("weekday", req.weekday());
        state.put("start", req.startTime().toString());
        state.put("end", req.endTime().toString());
        state.put("validFrom", validFrom.toString());
        state.put("validTo", req.validTo() == null ? null : req.validTo().toString());
    }

    private void insertInterval(UUID actor, Ctx ctx, ScheduleKind kind, UUID id, UUID professional, ItemRequest req,
            Map<String, Object> state) {
        if (req.startsAt() == null || req.endsAt() == null || !req.startsAt().isBefore(req.endsAt())) {
            throw invalid("INVALID_TIME_RANGE", "El inicio debe ser anterior al fin.");
        }
        // Las fechas llegan en hora local del contexto (zona IANA de la sede o del espacio independiente).
        OffsetDateTime s = req.startsAt().atZone(ctx.zone()).toOffsetDateTime();
        OffsetDateTime e = req.endsAt().atZone(ctx.zone()).toOffsetDateTime();
        Duration length = Duration.between(s, e);
        if (length.compareTo(kind == ScheduleKind.AVAILABILITY_EXTRA ? MAX_EXTRA : MAX_INTERVAL) > 0) {
            throw invalid("INTERVAL_TOO_LONG", kind == ScheduleKind.AVAILABILITY_EXTRA
                    ? "Una disponibilidad puntual no puede superar 24 horas." : "El intervalo no puede superar 92 dias.");
        }
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
        String profCol = kind.perProfessional() ? ", professional_user_id" : "";
        String profVal = kind.perProfessional() ? ", :p" : "";
        String reasonCol = kind.hasReason() ? ", reason" : "";
        String reasonVal = kind.hasReason() ? ", :reason" : "";
        var spec = jdbc.sql("insert into " + kind.table() + " (id, operating_context_id, tenant_id" + profCol
                        + ", period" + reasonCol + ", created_by) values (:id, :ctx, :tenant" + profVal
                        + ", tstzrange(:s, :e, '[)')" + reasonVal + ", :by)")
                .param("id", id).param("ctx", ctx.id()).param("tenant", ctx.tenantId())
                .param("s", s.withOffsetSameInstant(ZoneOffset.UTC)).param("e", e.withOffsetSameInstant(ZoneOffset.UTC))
                .param("by", actor);
        if (kind.perProfessional()) {
            spec = spec.param("p", professional);
        }
        if (kind.hasReason()) {
            spec = spec.param("reason", reason);
        }
        spec.update();
        state.put("startsAt", s.toString());
        state.put("endsAt", e.toString());
        state.put("reason", reason);
    }

    private void delete(UUID actor, Ctx ctx, ScheduleKind kind, UUID itemId) {
        int n = jdbc.sql("delete from " + kind.table() + " where id = :id and operating_context_id = :ctx")
                .param("id", itemId).param("ctx", ctx.id()).update();
        if (n == 0) {
            throw NotFound.resource();
        }
        audit.record(new Entry(actor, "SCHEDULE_ITEM_DELETED", kind.table(), itemId, ctx.tenantId(), ctx.id(),
                Outcome.SUCCESS, null, Map.of("kind", kind.name())));
    }

    /**
     * En una sede, el profesional debe tener vinculo ACTIVO y asignacion activa a ESA sede. En el espacio
     * independiente, el unico profesional posible es su duenno.
     */
    private UUID resolveProfessional(Ctx ctx, ScheduleKind kind, UUID requested) {
        if (!kind.perProfessional()) {
            return null;
        }
        if (ctx.independent()) {
            if (requested != null && !requested.equals(ctx.ownerUserId())) {
                throw NotFound.resource();
            }
            return ctx.ownerUserId();
        }
        if (requested == null) {
            throw invalid("PROFESSIONAL_REQUIRED", "Indica el profesional.");
        }
        if (!queries.isActiveInBranch(requested, ctx.branchId())) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_ASSIGNED",
                    "El profesional no esta vinculado y asignado a esta sede.");
        }
        return requested;
    }

    private ScheduleItem find(Ctx ctx, ScheduleKind kind, UUID id) {
        if (kind.recurring()) {
            return queries.recurring(kind, ctx.id(), null, LocalDate.of(1900, 1, 1), LocalDate.of(9999, 12, 31)).stream()
                    .filter(r -> r.id().equals(id)).findFirst().map(ScheduleService::item).orElseThrow();
        }
        return queries.intervals(kind, ctx.id(), null, Instant.parse("1900-01-01T00:00:00Z"),
                        Instant.parse("9999-12-31T00:00:00Z")).stream()
                .filter(r -> r.id().equals(id)).findFirst().map(r -> item(r, ctx)).orElseThrow();
    }

    static ScheduleItem item(RecurringRow r) {
        return new ScheduleItem(r.id(), r.kind().name(), r.professionalUserId(), r.professionalName(), r.weekday(),
                minutes(r.startMin()), minutes(r.endMin()), r.validFrom(), r.validTo(), null, null, null, r.serviceMode());
    }

    static ScheduleItem item(IntervalRow r, Ctx ctx) {
        return new ScheduleItem(r.id(), r.kind().name(), r.professionalUserId(), r.professionalName(), null, null, null,
                null, null, OffsetDateTime.ofInstant(r.start(), ctx.zone()), OffsetDateTime.ofInstant(r.end(), ctx.zone()),
                r.reason(), null);
    }

    private static LocalTime minutes(int m) {
        return m >= 1440 ? LocalTime.MAX.truncatedTo(ChronoUnit.MINUTES) : LocalTime.of(m / 60, m % 60);
    }

    static void checkRange(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_RANGE_DAYS) {
            throw invalid("INVALID_DATE_RANGE", "Rango de fechas invalido (maximo " + MAX_RANGE_DAYS + " dias).");
        }
    }

    static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    private static boolean isExclusionViolation(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && "23P01".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

}
