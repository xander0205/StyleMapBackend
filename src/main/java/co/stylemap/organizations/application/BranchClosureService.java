package co.stylemap.organizations.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.notifications.application.Outbox;
import co.stylemap.organizations.application.OrganizationModels.BranchView;
import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Cierre y reapertura de sedes. Una sede cerrada (temporal o definitivamente) no sale en Explorar ni recibe reservas
 * ni turnos nuevos, pero las citas y turnos ya tomados NO se cancelan solos: el negocio decide y puede avisar a esos
 * clientes. Cerrar o reabrir temporalmente lo hace el dueño o administrador del negocio; una sede cerrada
 * definitivamente solo la reabre Plataforma. Al llegar la fecha de reapertura la sede no se abre sola: se le recuerda
 * al negocio.
 */
@Service
public class BranchClosureService {

    public static final String OPEN = "ACTIVE";
    public static final String TEMPORARY = "TEMPORARILY_CLOSED";
    public static final String PERMANENT = "CLOSED";

    /** Citas futuras y turnos activos de la sede: lo que el negocio debe revisar antes de cerrar. */
    public record ClosureImpact(int futureAppointments, int activeTickets, int customers) {
    }

    public record ClosureRequest(boolean permanent, LocalDate reopensOn, String reason, String confirmation) {
    }

    public record ClosureResult(BranchView branch, ClosureImpact impact) {
    }

    /** Sede cerrada definitivamente, para la lista de Plataforma. */
    public record ClosedBranch(UUID id, String businessName, String name, String city, OffsetDateTime closedAt) {
    }

    private static final ResourceScope PLATFORM = new ResourceScope(null, null, null, null);

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final AuditService audit;
    private final OrganizationService organizations;
    private final Entitlements entitlements;
    private final Outbox outbox;
    private final Clock clock;

    public BranchClosureService(JdbcClient jdbc, AccessPolicy access, AuditService audit, OrganizationService organizations,
            Entitlements entitlements, Outbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.organizations = organizations;
        this.entitlements = entitlements;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public ClosureImpact impact(UUID actor, UUID branchId) {
        Loc b = requireManager(actor, branchId);
        return impactOf(b.contextId(), branchId);
    }

    @Transactional
    public ClosureResult close(UUID actor, UUID branchId, ClosureRequest req) {
        Loc b = requireManager(actor, branchId);
        BranchView cur = b.view();
        if (PERMANENT.equals(cur.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "BRANCH_ALREADY_CLOSED", "La sede ya está cerrada definitivamente.");
        }
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
        if (reason != null && reason.length() > 140) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CLOSURE_REASON_TOO_LONG",
                    "El motivo puede tener hasta 140 caracteres.");
        }
        if (req.permanent()) {
            String typed = req.confirmation() == null ? "" : req.confirmation().trim();
            if (!typed.toLowerCase(Locale.ROOT).equals(cur.name().trim().toLowerCase(Locale.ROOT))) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CLOSURE_CONFIRMATION_REQUIRED",
                        "Para cerrar definitivamente escribe el nombre de la sede tal como aparece.");
            }
        }
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(cur.timezone())));
        if (!req.permanent() && req.reopensOn() != null && !req.reopensOn().isAfter(today)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_REOPEN_DATE",
                    "La fecha de reapertura debe ser posterior a hoy.");
        }
        jdbc.sql("""
                update branch set status = :status, reopens_on = :reopens, closure_reason = :reason,
                       closed_at = coalesce(case when status = 'ACTIVE' then null else closed_at end, :now),
                       reopen_reminded_on = null, version = version + 1
                where id = :id
                """)
                .param("status", req.permanent() ? PERMANENT : TEMPORARY)
                .param("reopens", req.permanent() ? null : req.reopensOn())
                .param("reason", reason).param("now", now()).param("id", branchId).update();
        ClosureImpact impact = impactOf(b.contextId(), branchId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("status", req.permanent() ? PERMANENT : TEMPORARY);
        detail.put("reopensOn", req.reopensOn() == null || req.permanent() ? "" : req.reopensOn().toString());
        detail.put("futureAppointments", impact.futureAppointments());
        detail.put("activeTickets", impact.activeTickets());
        audit.record(new Entry(actor, req.permanent() ? "BRANCH_CLOSED_PERMANENTLY" : "BRANCH_CLOSED_TEMPORARILY", "branch",
                branchId, b.tenantId(), b.contextId(), Outcome.SUCCESS, reason, detail));
        return new ClosureResult(organizations.findBranch(branchId).orElseThrow().view(), impact);
    }

    /** Reabrir: un clic. Si la cerraron definitivamente, solo Plataforma. Reabrir cuenta de nuevo en el limite del plan. */
    @Transactional
    public BranchView reopen(UUID actor, UUID branchId) {
        Loc b = load(branchId);
        String status = b.view().status();
        if (OPEN.equals(status)) {
            return b.view();
        }
        if (PERMANENT.equals(status)) {
            if (!access.can(actor, Permission.PLATFORM_ADMIN, PLATFORM)) {
                requireManager(actor, branchId); // a quien no es del negocio: 404, sin revelar la sede
                throw new ApiException(HttpStatus.FORBIDDEN, "BRANCH_CLOSED_PERMANENTLY",
                        "Esta sede se cerró definitivamente. Para reabrirla escribe al equipo de StyleMap.");
            }
        } else {
            requireManager(actor, branchId);
        }
        entitlements.requireCapacity(b.view().businessId(), Feature.MAX_BRANCHES);
        jdbc.sql("""
                update branch set status = 'ACTIVE', reopens_on = null, closure_reason = null, closed_at = null,
                       reopen_reminded_on = null, version = version + 1
                where id = :id
                """).param("id", branchId).update();
        audit.record(new Entry(actor, "BRANCH_REOPENED", "branch", branchId, b.tenantId(), b.contextId(), Outcome.SUCCESS,
                null, Map.of("from", status)));
        return organizations.findBranch(branchId).orElseThrow().view();
    }

    /**
     * Avisa por la bandeja, correo y push (segun las preferencias de cada uno) a los clientes con citas futuras o turnos
     * activos en la sede cerrada. Cada cliente recibe un solo aviso por cierre aunque el negocio repita el envio.
     */
    @Transactional
    public int notifyCustomers(UUID actor, UUID branchId, String message) {
        Loc b = requireManager(actor, branchId);
        BranchView cur = b.view();
        if (OPEN.equals(cur.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "BRANCH_NOT_CLOSED", "La sede está abierta: no hay cierre que avisar.");
        }
        String text = message == null ? "" : message.trim();
        if (text.length() > 300) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "MESSAGE_TOO_LONG", "El mensaje puede tener hasta 300 caracteres.");
        }
        List<UUID> customers = jdbc.sql("""
                select a.customer_user_id from appointment a
                where a.operating_context_id = :ctx and a.status in ('HELD', 'CONFIRMED') and a.starts_at > :now
                union
                select t.customer_user_id from queue_ticket t
                where t.branch_id = :b and t.status in ('WAITING', 'CALLED', 'IN_SERVICE')
                """).param("ctx", b.contextId()).param("b", branchId).param("now", now()).query(UUID.class).list();
        String closure = cur.closedAt() == null ? "0" : Long.toString(cur.closedAt().toEpochSecond());
        for (UUID customer : customers) {
            outbox.publish("branch", branchId, "BRANCH_CLOSURE_NOTICE", b.tenantId(),
                    "branch.closure:" + branchId + ":" + cur.status() + ":" + closure + ":" + customer,
                    Map.of("customerId", customer.toString(), "message", text));
        }
        audit.record(new Entry(actor, "BRANCH_CLOSURE_NOTIFIED", "branch", branchId, b.tenantId(), b.contextId(),
                Outcome.SUCCESS, null, Map.of("customers", customers.size())));
        return customers.size();
    }

    /** Recordatorio al negocio cuando llega la fecha de reapertura programada (la sede NO se abre sola). */
    @Transactional
    public int remindDueReopenings() {
        List<Object[]> due = jdbc.sql("""
                select s.id, s.tenant_id, s.reopens_on from branch s
                where s.status = 'TEMPORARILY_CLOSED' and s.reopens_on is not null and s.reopen_reminded_on is null
                  and s.reopens_on <= cast(:now at time zone s.timezone as date)
                limit 100
                """).param("now", now()).query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, LocalDate.class)}).list();
        for (Object[] r : due) {
            UUID id = (UUID) r[0];
            outbox.publish("branch", id, "BRANCH_REOPEN_DUE", (UUID) r[1], "branch.reopen-due:" + id + ":" + r[2],
                    Map.of("reopensOn", r[2].toString()));
            jdbc.sql("update branch set reopen_reminded_on = :d where id = :id").param("d", r[2]).param("id", id).update();
        }
        return due.size();
    }

    @Transactional(readOnly = true)
    public List<ClosedBranch> permanentlyClosed(UUID actor) {
        access.require(actor, Permission.PLATFORM_ADMIN, PLATFORM, "branch", "*");
        return jdbc.sql("""
                select s.id, b.name, s.name, s.city, s.closed_at from branch s join business b on b.id = s.business_id
                where s.status = 'CLOSED' order by s.closed_at desc nulls last limit 200
                """).query((rs, i) -> new ClosedBranch(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getObject(5, OffsetDateTime.class))).list();
    }

    // ---------------- helpers ----------------

    private record Loc(UUID tenantId, UUID contextId, BranchView view) {
    }

    private Loc load(UUID branchId) {
        var row = organizations.findBranch(branchId).orElseThrow(co.stylemap.shared.web.NotFound::resource);
        return new Loc(row.tenantId(), row.view().operatingContextId(), row.view());
    }

    /** Cerrar, reabrir y avisar: dueño o administrador del negocio (no la recepción ni el admin de una sola sede). */
    private Loc requireManager(UUID actor, UUID branchId) {
        Loc b = load(branchId);
        // Primero que pueda ver la sede (si no, 404 y no se revela que existe); luego que administre el negocio.
        access.require(actor, Permission.BRANCH_READ, ResourceScope.branch(b.tenantId(), b.view().businessId(), branchId),
                "branch", branchId);
        access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(b.tenantId(), b.view().businessId()),
                "branch", branchId);
        return b;
    }

    private ClosureImpact impactOf(UUID contextId, UUID branchId) {
        return jdbc.sql("""
                select (select count(*) from appointment a where a.operating_context_id = :ctx
                          and a.status in ('HELD', 'CONFIRMED') and a.starts_at > :now),
                       (select count(*) from queue_ticket t where t.branch_id = :b and t.status in ('WAITING', 'CALLED', 'IN_SERVICE')),
                       (select count(*) from (
                          select a.customer_user_id from appointment a where a.operating_context_id = :ctx
                            and a.status in ('HELD', 'CONFIRMED') and a.starts_at > :now
                          union
                          select t.customer_user_id from queue_ticket t where t.branch_id = :b
                            and t.status in ('WAITING', 'CALLED', 'IN_SERVICE')) c)
                """).param("ctx", contextId).param("b", branchId).param("now", now())
                .query((rs, i) -> new ClosureImpact(rs.getInt(1), rs.getInt(2), rs.getInt(3))).single();
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
