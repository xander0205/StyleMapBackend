package co.stylemap.queue.application;

import co.stylemap.booking.application.CustomerOverlaps;
import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.catalog.application.OfferQueries;
import co.stylemap.catalog.application.OfferQueries.ProfessionalOffer;
import co.stylemap.queue.application.QueueStore.Queue;
import co.stylemap.queue.application.QueueStore.ServiceLine;
import co.stylemap.queue.application.QueueStore.Ticket;
import co.stylemap.queue.domain.EtaPlanner;
import co.stylemap.queue.domain.EtaPlanner.Estimate;
import co.stylemap.queue.domain.TicketStatus;
import co.stylemap.scheduling.application.AgendaService;
import co.stylemap.scheduling.application.TimeReleased;
import co.stylemap.scheduling.domain.TimeWindow;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Fila virtual de una sede (ADR-0013). Un solo motor para las dos estrategias: en PER_PROFESSIONAL el turno queda
 * fijado a un profesional al entrar; en SHARED se asigna al llamarlo, al primer profesional habilitado que lo pide
 * y en cuyo tiempo libre cabe. Todo ocurre dentro del contexto de la sede: nada de otros negocios ni de la agenda
 * independiente del profesional entra en el calculo.
 */
@Service
public class QueueService {

    public record JoinCommand(UUID branchId, List<UUID> serviceIds, UUID preferredProfessionalUserId,
            UUID independentProfessionalUserId) {

        public JoinCommand(UUID branchId, List<UUID> serviceIds, UUID preferredProfessionalUserId) {
            this(branchId, serviceIds, preferredProfessionalUserId, null);
        }
    }

    public record Settings(String strategy, boolean allowProfessionalChoice, String status, int noShowToleranceMinutes,
            boolean professionalCanMarkNoShow, int approachPositions, int etaChangeNotifyMinutes,
            List<ServiceStrategy> serviceStrategies) {
    }

    public record ServiceStrategy(UUID serviceId, String strategy) {
    }

    public record ServiceView(UUID serviceId, String name, int minutes) {
    }

    /** etaFrom/etaTo: rango estimado, nunca garantia. customerName solo para quien atiende. */
    public record TicketView(UUID id, int number, String status, UUID branchId, String branchName, String strategy,
            List<ServiceView> services, Integer position, OffsetDateTime etaFrom, OffsetDateTime etaTo,
            UUID professionalUserId, String professionalName, String assignmentReason, int priority,
            String priorityReason, int extraMinutes, OffsetDateTime joinedAt, OffsetDateTime calledAt,
            OffsetDateTime startedAt, OffsetDateTime finishedAt, String customerName, String notice,
            UUID independentProfessionalUserId, String placeAddress, UUID lineId, String lineName,
            String checkInCode, String checkInMethod) {
    }

    public record ProfessionalLane(UUID professionalUserId, String name, boolean availableNow, Integer currentNumber,
            String currentStatus, int waitingPinned) {
    }

    public record Board(UUID branchId, String branchName, boolean queueEnabled, Settings settings, LocalDate date,
            List<ProfessionalLane> professionals, List<TicketView> tickets, List<LineStatus> lines) {
    }

    /**
     * Estado de una fila (grupo de servicios): semaforo, cuantos esperan y espera promedio de hoy en minutos (de los
     * que ya fueron llamados y lo que llevan los que esperan). lineId null = fila general. Los nombres de quienes
     * esperan solo se entregan a quien atiende.
     */
    public record LineStatus(UUID lineId, String name, List<UUID> serviceIds, List<String> serviceNames, String load,
            String loadMessage, int waiting, List<String> waitingNames, Integer avgWaitMinutes) {
    }

    /** Fila que define el negocio o el profesional: nombre y servicios que agrupa. id null = fila nueva. */
    public record LineInput(UUID id, String name, List<UUID> serviceIds) {
    }

    public record PublicQueue(UUID branchId, String branchName, boolean accepting, String status, String strategy,
            boolean allowProfessionalChoice, int waiting, String notice, String load, String loadMessage,
            List<ServiceLoad> services, List<LineStatus> lines) {
    }

    /** Si hoy todavia cabe un turno de ese servicio despues de los que ya esperan. */
    public record ServiceLoad(UUID serviceId, String name, int minutes, boolean available) {
    }

    /**
     * Semaforo de la fila de hoy. LOW = amplia (verde), MEDIUM = media (amarillo), FULL = llena (rojo): con los turnos
     * en espera ya no cabe ningun servicio en lo que queda del horario publicado. CLOSED = no recibe turnos.
     */
    public record QueueLoad(UUID branchId, String load, String loadMessage, int waiting) {
    }

    /** Desde esta ocupacion (minutos en espera / minutos libres que quedan hoy) la fila se muestra como media. */
    static final double MEDIUM_LOAD_RATIO = 0.5;

    static final String ETA_NOTICE = "Tiempo estimado: puede cambiar segun la atencion. No es una hora garantizada.";
    private static final Logger log = LoggerFactory.getLogger(QueueService.class);

    private final QueueStore store;
    private final JdbcClient jdbc;
    private final OfferQueries offers;
    private final AgendaService agenda;
    private final AccessPolicy access;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final CustomerOverlaps overlaps;
    private final co.stylemap.booking.application.CustomerAccounts accounts;

    public QueueService(QueueStore store, JdbcClient jdbc, OfferQueries offers, AgendaService agenda, AccessPolicy access,
            AuditService audit, ApplicationEventPublisher events, Clock clock, CustomerOverlaps overlaps,
            co.stylemap.booking.application.CustomerAccounts accounts) {
        this.accounts = accounts;
        this.overlaps = overlaps;
        this.store = store;
        this.jdbc = jdbc;
        this.offers = offers;
        this.agenda = agenda;
        this.access = access;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    // =============== Cliente ===============

    @Transactional
    public PublicQueue publicQueue(UUID branchId) {
        Queue q = store.forBranch(branchId);
        if (!q.branchActive()) {
            throw NotFound.resource();
        }
        int waiting = store.waiting(q.id(), today(q)).size();
        Load l = load(q);
        return new PublicQueue(branchId, q.branchName(), accepting(q), q.status(), q.strategy(),
                q.allowProfessionalChoice(), waiting, ETA_NOTICE, l.level(), l.message(), l.services(),
                lineStatuses(q, l, false));
    }

    /** Fila propia del profesional independiente: la abre y la cierra el mismo dia para atender en su lugar. */
    @Transactional
    public PublicQueue publicIndependentQueue(UUID professionalUserId) {
        Queue q = store.forIndependent(professionalUserId);
        if (!q.branchActive()) {
            throw NotFound.resource();
        }
        int waiting = store.waiting(q.id(), today(q)).size();
        Load l = load(q);
        return new PublicQueue(null, q.branchName(), accepting(q), effectiveStatus(q), q.strategy(), false, waiting,
                ETA_NOTICE, l.level(), l.message(), l.services(), lineStatuses(q, l, false));
    }

    /** Semaforo de varias sedes a la vez (tarjetas del buscador). Omite las que no existen o no tienen fila. */
    @Transactional
    public List<QueueLoad> publicLoads(List<UUID> branchIds) {
        if (branchIds.size() > 30) {
            throw invalid("TOO_MANY_BRANCHES", "Consulta hasta 30 sedes a la vez.");
        }
        List<QueueLoad> out = new ArrayList<>();
        for (UUID id : new java.util.LinkedHashSet<>(branchIds)) {
            Queue q;
            try {
                q = store.forBranch(id);
            } catch (ApiException e) {
                continue;
            }
            if (!q.branchActive() || !q.branchQueueEnabled()) {
                continue;
            }
            Load l = load(q);
            out.add(new QueueLoad(id, l.level(), l.message(), store.waiting(q.id(), today(q)).size()));
        }
        return out;
    }

    @Transactional
    public TicketView join(UUID actor, JoinCommand cmd) {
        accounts.requireCanBook(actor);
        if (cmd.serviceIds() == null || cmd.serviceIds().isEmpty() || cmd.serviceIds().size() > 3) {
            throw invalid("SERVICES_REQUIRED", "Elige entre 1 y 3 servicios.");
        }
        if ((cmd.branchId() == null) == (cmd.independentProfessionalUserId() == null)) {
            throw invalid("TARGET_REQUIRED", "Indica una sede o un profesional independiente (solo uno).");
        }
        if (actor.equals(cmd.independentProfessionalUserId()) || actor.equals(cmd.preferredProfessionalUserId())) {
            throw invalid("CANNOT_JOIN_YOURSELF", "No puedes tomar turno en tu propia fila.");
        }
        Queue q = cmd.branchId() != null ? store.forBranch(cmd.branchId())
                : store.forIndependent(cmd.independentProfessionalUserId());
        if (!q.branchActive() || !q.branchQueueEnabled()) {
            throw NotFound.resource();
        }
        String status = effectiveStatus(q);
        if (!"OPEN".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT, "QUEUE_NOT_ACCEPTING",
                    "PAUSED".equals(status) ? "La fila esta en pausa. Intenta en unos minutos." : "La fila esta cerrada.");
        }
        if (!allOffered(q, cmd.serviceIds())) {
            throw NotFound.resource();
        }
        String strategy = q.strategyFor(cmd.serviceIds());
        if (cmd.preferredProfessionalUserId() != null && !q.independent()
                && (!"PER_PROFESSIONAL".equals(strategy) || !q.allowProfessionalChoice())) {
            throw invalid("PROFESSIONAL_CHOICE_NOT_ALLOWED",
                    "En esta sede la fila asigna profesional automaticamente para este servicio.");
        }
        List<ProfessionalOffer> eligible = offersOf(q, cmd.serviceIds(), cmd.preferredProfessionalUserId());
        if (eligible.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_AVAILABLE",
                    "Ningun profesional de la sede realiza todos esos servicios.");
        }
        store.lock(q.id());
        LocalDate date = today(q);
        expireOldDays(q, date);
        // Hoy tiene que quedar tiempo libre publicado para atenderlo; si no, no se entrega un turno imposible.
        Map<UUID, List<TimeWindow>> open = openNow(q, date, eligible);
        UUID pinned = cmd.preferredProfessionalUserId();
        String reason = pinned != null ? "Elegido por el cliente" : null;
        if ("PER_PROFESSIONAL".equals(strategy) && pinned == null) {
            pinned = shortestLane(q, date, eligible, open);
            reason = "Fila por profesional: asignado a la fila con menor espera estimada";
        }
        UUID finalPinned = pinned;
        boolean canServe = eligible.stream()
                .filter(o -> finalPinned == null || o.professionalUserId().equals(finalPinned))
                .anyMatch(o -> EtaPlanner.earliest(open.getOrDefault(o.professionalUserId(), List.of()),
                        o.totalMinutes()).isPresent());
        if (!canServe) {
            throw new ApiException(HttpStatus.CONFLICT, "QUEUE_NOT_SERVING_NOW",
                    q.independent() ? "Hoy ya no le queda tiempo disponible para ese servicio."
                            : "Hoy ya no queda tiempo disponible para ese servicio en esta sede.");
        }
        // Fila llena: con los turnos que ya esperan, el nuevo no alcanzaria a atenderse hoy.
        Map<UUID, List<TimeWindow>> afterQueue = freeAfterWaiting(q, date, open);
        boolean fits = eligible.stream()
                .filter(o -> finalPinned == null || o.professionalUserId().equals(finalPinned))
                .anyMatch(o -> EtaPlanner.earliest(afterQueue.getOrDefault(o.professionalUserId(), List.of()),
                        o.totalMinutes()).isPresent());
        if (!fits) {
            throw new ApiException(HttpStatus.CONFLICT, "QUEUE_FULL",
                    "La fila de hoy ya esta completa para ese servicio: los turnos en espera ocupan el tiempo que queda.");
        }
        int minutes = eligible.stream().filter(o -> finalPinned == null || o.professionalUserId().equals(finalPinned))
                .mapToInt(ProfessionalOffer::totalMinutes).max().orElseThrow();
        Integer number = jdbc.sql("""
                select coalesce(max(number), 0) + 1 from queue_ticket where queue_id = :q and service_date = :d
                """)
                .param("q", q.id()).param("d", date).query(Integer.class).single();
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    insert into queue_ticket (id, queue_id, operating_context_id, tenant_id, branch_id, service_date, number,
                        customer_user_id, strategy, preferred_professional_user_id, assignment_reason, status, total_minutes,
                        line_id)
                    values (:id, :q, :ctx, :tenant, :branch, :d, :n, :c, :strategy, :pinned, :reason, 'WAITING', :min,
                        :line)
                    """)
                    .param("id", id).param("q", q.id()).param("ctx", q.contextId()).param("tenant", q.tenantId())
                    .param("branch", q.branchId()).param("d", date).param("n", number).param("c", actor)
                    .param("strategy", strategy).param("pinned", pinned).param("reason", reason).param("min", minutes)
                    .param("line", lineOf(store.lines(q.id()), cmd.serviceIds())).update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_QUEUE", "Ya tienes un turno activo en esta fila.");
        }
        ProfessionalOffer sample = eligible.getFirst();
        int seq = 1;
        for (var step : sample.steps()) {
            jdbc.sql("""
                    insert into queue_ticket_service (ticket_id, sequence, service_id, independent_service_id, service_name,
                                                      duration_minutes)
                    values (:t, :s, :svc, :isvc, :name, :min)
                    """).param("t", id).param("s", seq++).param("svc", step.independent() ? null : step.serviceId())
                    .param("isvc", step.independent() ? step.serviceId() : null).param("name", step.name())
                    .param("min", step.durationMinutes()).update();
        }
        store.event(q.id(), id, q.contextId(), "TICKET_CREATED", null, TicketStatus.WAITING, actor, reason,
                Map.of("number", number, "strategy", strategy));
        audit.record(new Entry(actor, "QUEUE_TICKET_CREATED", "queue_ticket", id, q.tenantId(), q.contextId(),
                Outcome.SUCCESS, null, Map.of("number", number, "strategy", strategy)));
        store.outbox(id, q.tenantId(), "QUEUE_TICKET_CREATED", "queue.created:" + id,
                Map.of("ticketId", id.toString(), "number", String.valueOf(number)));
        recompute(q);
        warnOverlaps(actor, id, q);
        return view(store.ticket(id), q, false);
    }

    /**
     * La fila no tiene hora fija: si el cliente tiene otras citas o turnos activos en lo que queda del dia, se le avisa
     * que podrian cruzarse. Solo avisa; no cancela nada.
     */
    private void warnOverlaps(UUID customer, UUID ticketId, Queue q) {
        Instant now = clock.instant();
        Instant endOfDay = LocalDate.ofInstant(now, q.zone()).plusDays(1).atStartOfDay(q.zone()).toInstant();
        List<CustomerOverlaps.Overlap> found = overlaps.between(customer, now, endOfDay, null, ticketId);
        if (!found.isEmpty()) {
            store.outbox(ticketId, q.tenantId(), "QUEUE_TICKET_OVERLAP", "queue.overlap:" + ticketId,
                    Map.of("ticketId", ticketId.toString(), "others", CustomerOverlaps.encode(found)));
        }
    }

    @Transactional
    public TicketView cancel(UUID actor, UUID id, String reason) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        TicketStatus target;
        if (t.customerId().equals(actor)) {
            target = TicketStatus.CANCELLED_BY_CUSTOMER;
        } else if (canManage(actor, q)) {
            target = TicketStatus.CANCELLED_BY_BUSINESS;
        } else {
            throw deny(actor, t);
        }
        transition(q, t, target, actor, reason, null, Map.of());
        store.outbox(id, q.tenantId(), "QUEUE_TICKET_CANCELLED", "queue.cancelled:" + id,
                Map.of("ticketId", id.toString(), "status", target.name()));
        releaseIfBusy(q, t);
        recompute(q);
        return view(store.ticket(id), q, !t.customerId().equals(actor));
    }

    @Transactional(readOnly = true)
    public List<TicketView> mine(UUID actor) {
        List<Ticket> tickets = store.ofCustomer(actor);
        Map<UUID, Queue> queues = new HashMap<>();
        List<TicketView> out = new ArrayList<>();
        for (Ticket t : tickets) {
            out.add(view(t, queues.computeIfAbsent(t.queueId(), store::byId), false));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public TicketView get(UUID actor, UUID id) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        if (t.customerId().equals(actor)) {
            return view(t, q, false);
        }
        if (canRead(actor, q) || actor.equals(t.assignedProfessional()) || actor.equals(t.pinnedProfessional())) {
            return view(t, q, true);
        }
        throw deny(actor, t);
    }

    // =============== Operacion de la sede ===============

    @Transactional
    public Board board(UUID actor, UUID branchId) {
        Queue q = store.forBranch(branchId);
        access.require(actor, Permission.SCHEDULE_READ, scope(q), "branch", branchId);
        return boardOf(q);
    }

    @Transactional
    public Board updateSettings(UUID actor, UUID branchId, Settings s) {
        Queue q = store.forBranch(branchId);
        access.require(actor, Permission.SCHEDULE_MANAGE, scope(q), "branch", branchId);
        Set<String> strategies = Set.of("PER_PROFESSIONAL", "SHARED");
        if (!strategies.contains(s.strategy()) || !Set.of("OPEN", "PAUSED", "CLOSED").contains(s.status())
                || s.serviceStrategies().stream().anyMatch(x -> !strategies.contains(x.strategy()))) {
            throw invalid("INVALID_SETTINGS", "Estrategia o estado no valido.");
        }
        jdbc.sql("""
                update queue set strategy = :st, allow_professional_choice = :choice, status = :status,
                       no_show_tolerance_minutes = :tol, professional_can_mark_no_show = :pns, approach_positions = :ap,
                       eta_change_notify_minutes = :eta, updated_by = :by, updated_at = now(), version = version + 1
                where id = :id
                """)
                .param("st", s.strategy()).param("choice", s.allowProfessionalChoice()).param("status", s.status())
                .param("tol", s.noShowToleranceMinutes()).param("pns", s.professionalCanMarkNoShow())
                .param("ap", s.approachPositions()).param("eta", s.etaChangeNotifyMinutes()).param("by", actor)
                .param("id", q.id()).update();
        jdbc.sql("delete from queue_service_strategy where queue_id = :q").param("q", q.id()).update();
        for (ServiceStrategy x : s.serviceStrategies()) {
            if (!offers.allOfferedInBranch(branchId, List.of(x.serviceId()))) {
                throw invalid("SERVICE_NOT_OFFERED", "El servicio no se ofrece en esta sede.");
            }
            jdbc.sql("insert into queue_service_strategy (queue_id, service_id, strategy) values (:q, :s, :st)")
                    .param("q", q.id()).param("s", x.serviceId()).param("st", x.strategy()).update();
        }
        if (!s.status().equals(q.status())) {
            store.event(q.id(), null, q.contextId(), "QUEUE_" + s.status(), null, null, actor, null, null);
        }
        audit.record(new Entry(actor, "QUEUE_SETTINGS_UPDATED", "queue", q.id(), q.tenantId(), q.contextId(),
                Outcome.SUCCESS, null, Map.of("strategy", s.strategy(), "status", s.status())));
        Queue updated = store.byId(q.id());
        recompute(updated);
        return boardOf(updated);
    }

    /**
     * Llama al siguiente turno que el profesional puede atender YA: el primero en orden de fila que le corresponda
     * (fijado a el, o compartido y habilitado) y cuyo servicio completo quepa antes de su siguiente compromiso en la
     * sede. Si el primero no cabe y uno posterior si, ese se adelanta y queda registrado el motivo.
     */
    @Transactional
    public TicketView callNext(UUID actor, UUID branchId, UUID professional) {
        Queue q = store.forBranch(branchId);
        boolean manager = canManage(actor, q);
        if (!manager && !(actor.equals(professional) && store.isActiveInBranch(actor, branchId))) {
            access.require(actor, Permission.SCHEDULE_MANAGE, scope(q), "branch", branchId);
        }
        if (!store.isActiveInBranch(professional, branchId)) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_IN_BRANCH",
                    "El profesional no atiende en esta sede.");
        }
        return callNextIn(q, actor, professional);
    }

    // =============== Fila propia del profesional independiente ===============

    @Transactional
    public Board independentBoard(UUID actor) {
        return boardOf(store.forIndependent(actor));
    }

    /** OPEN abre la fila solo por hoy; PAUSED la pausa; CLOSED la cierra. Los turnos ya tomados no se borran. */
    @Transactional
    public Board independentStatus(UUID actor, String status) {
        Queue q = store.forIndependent(actor);
        if (!Set.of("OPEN", "PAUSED", "CLOSED").contains(status)) {
            throw invalid("INVALID_SETTINGS", "Estado no valido.");
        }
        if ("OPEN".equals(status) && !Boolean.TRUE.equals(jdbc.sql(
                "select exists(select 1 from independent_service where operating_context_id = :c and active)")
                .param("c", q.contextId()).query(Boolean.class).single())) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_SERVICES", "Primero publica al menos un servicio.");
        }
        jdbc.sql("""
                update queue set status = :s, opened_on = case when :s = 'OPEN' then cast(:d as date) else opened_on end,
                       updated_by = :by, updated_at = now(), version = version + 1
                where id = :id
                """).param("s", status).param("d", today(q)).param("by", actor).param("id", q.id()).update();
        store.event(q.id(), null, q.contextId(), "QUEUE_" + status, null, null, actor, null, null);
        audit.record(new Entry(actor, "QUEUE_SETTINGS_UPDATED", "queue", q.id(), null, q.contextId(),
                Outcome.SUCCESS, null, Map.of("status", status, "independent", true)));
        Queue updated = store.byId(q.id());
        recompute(updated);
        return boardOf(updated);
    }

    @Transactional
    public TicketView independentCallNext(UUID actor) {
        return callNextIn(store.forIndependent(actor), actor, actor);
    }

    private TicketView callNextIn(Queue q, UUID actor, UUID professional) {
        store.lock(q.id());
        LocalDate date = today(q);
        Instant now = clock.instant();
        Optional<TimeWindow> current = agenda.openWindows(q.contextId(), professional, date).stream()
                .filter(w -> !w.start().isAfter(now) && w.end().isAfter(now)).findFirst();
        if (current.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_AVAILABLE_NOW",
                    (q.independent() ? "No tienes tiempo libre publicado ahora " : "El profesional no tiene tiempo libre ahora en esta sede ")
                            + "(cita, bloqueo, fuera de horario o ya atiende).");
        }
        List<Ticket> waiting = store.waiting(q.id(), date);
        Map<String, List<ProfessionalOffer>> cache = new HashMap<>();
        boolean skipped = false;
        for (Ticket t : waiting) {
            if (t.pinnedProfessional() != null && !t.pinnedProfessional().equals(professional)) {
                continue;
            }
            Optional<ProfessionalOffer> offer = offersFor(q, t, cache).stream()
                    .filter(o -> o.professionalUserId().equals(professional)).findFirst();
            if (offer.isEmpty()) {
                continue;
            }
            int minutes = offer.get().totalMinutes();
            if (now.plus(Duration.ofMinutes(minutes)).isAfter(current.get().end())) {
                skipped = true;
                continue;
            }
            String reason = t.pinnedProfessional() != null ? t.assignmentReason()
                    : "Fila compartida: asignado al llamar (primer profesional libre y habilitado)";
            if (skipped) {
                reason = "Adelantado: los turnos anteriores no caben antes del siguiente compromiso del profesional";
            }
            boolean ok;
            try {
                ok = store.move(t, TicketStatus.CALLED,
                        "assigned_professional_user_id = :p, called_at = :now, total_minutes = :min, assignment_reason = :r",
                        Map.of("p", professional, "now", QueueStore.utc(now), "min", minutes, "r", reason));
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_BUSY",
                        "El profesional ya tiene un turno llamado o en atencion.");
            }
            if (!ok) {
                throw concurrent();
            }
            store.event(q.id(), t.id(), q.contextId(), "TICKET_CALLED", TicketStatus.WAITING, TicketStatus.CALLED, actor,
                    reason, Map.of("professionalUserId", professional.toString(), "advanced", skipped));
            store.outbox(t.id(), q.tenantId(), "QUEUE_TICKET_CALLED", "queue.called:" + t.id(),
                    Map.of("ticketId", t.id().toString(), "message", "Acercate ahora"));
            recompute(q);
            return view(store.ticket(t.id()), q, true);
        }
        throw new ApiException(HttpStatus.CONFLICT, skipped ? "NOTHING_FITS" : "QUEUE_EMPTY",
                skipped ? "Ningun turno en espera cabe antes del siguiente compromiso del profesional."
                        : "No hay turnos en espera para este profesional.");
    }

    @Transactional
    public TicketView start(UUID actor, UUID id) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        requireOperator(actor, q, t, false);
        transition(q, t, TicketStatus.IN_SERVICE, actor, null,
                "started_at = :now, check_in_method = coalesce(check_in_method, 'MANUAL')",
                Map.of("now", QueueStore.utc(clock.instant())));
        recompute(q);
        return view(store.ticket(id), q, true);
    }

    /**
     * Acepta el turno con el codigo de llegada del cliente (ADR-0022). El turno debe estar llamado: asi se respeta el
     * orden de la fila y la asignacion del profesional.
     */
    @Transactional
    public TicketView startWithCode(UUID actor, UUID id) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        if (t.status() == TicketStatus.WAITING && (canManage(actor, q) || actor.equals(t.pinnedProfessional()))) {
            throw new ApiException(HttpStatus.CONFLICT, "TICKET_NOT_CALLED",
                    "El turno #" + t.number() + " aun no ha sido llamado. Llama el siguiente y vuelve a ingresar el codigo.");
        }
        requireOperator(actor, q, t, false);
        transition(q, t, TicketStatus.IN_SERVICE, actor, "Validado con el codigo del cliente",
                "started_at = :now, check_in_method = 'CODE'", Map.of("now", QueueStore.utc(clock.instant())));
        recompute(q);
        return view(store.ticket(id), q, true);
    }

    @Transactional
    public TicketView finish(UUID actor, UUID id) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        requireOperator(actor, q, t, false);
        Instant now = clock.instant();
        transition(q, t, TicketStatus.COMPLETED, actor, null, "finished_at = :now", Map.of("now", QueueStore.utc(now)));
        store.outbox(id, q.tenantId(), "QUEUE_TICKET_COMPLETED", "queue.completed:" + id, Map.of("ticketId", id.toString()));
        releaseIfBusy(q, t);
        recompute(q);
        return view(store.ticket(id), q, true);
    }

    /** No-show de un turno llamado: solo al vencer la tolerancia configurada. Se conserva el turno y su historial. */
    @Transactional
    public TicketView noShow(UUID actor, UUID id) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        requireOperator(actor, q, t, true);
        if (t.status() == TicketStatus.CALLED && t.calledAt() != null
                && clock.instant().isBefore(t.calledAt().plus(Duration.ofMinutes(q.noShowToleranceMinutes())))) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_SHOW_TOO_EARLY",
                    "Aun no vence la tolerancia de " + q.noShowToleranceMinutes() + " minutos desde el llamado.");
        }
        transition(q, t, TicketStatus.NO_SHOW, actor, "No se presento al ser llamado", null, Map.of());
        store.outbox(id, q.tenantId(), "QUEUE_TICKET_NO_SHOW", "queue.no_show:" + id, Map.of("ticketId", id.toString()));
        releaseIfBusy(q, t);
        recompute(q);
        return view(store.ticket(id), q, true);
    }

    /** Retraso de la atencion en curso: mueve la ETA de quienes esperan. */
    @Transactional
    public TicketView delay(UUID actor, UUID id, int minutes) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        requireOperator(actor, q, t, false);
        if (t.status() != TicketStatus.IN_SERVICE && t.status() != TicketStatus.CALLED) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_IN_SERVICE",
                    "Solo se registra retraso de un turno llamado o en atencion.");
        }
        int extra = Math.min(240, t.extraMinutes() + minutes);
        if (!store.move(t, t.status(), "extra_minutes = :x", Map.of("x", extra))) {
            throw concurrent();
        }
        store.event(q.id(), id, q.contextId(), "DELAY_REPORTED", t.status(), t.status(), actor, null,
                Map.of("minutes", minutes, "extraMinutes", extra));
        recompute(q);
        return view(store.ticket(id), q, true);
    }

    /** Prioridad legitima (p. ej. adulto mayor, embarazo): solo personal de la sede y siempre con motivo auditado. */
    @Transactional
    public TicketView prioritize(UUID actor, UUID id, int priority, String reason) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        if (!canManage(actor, q)) {
            throw deny(actor, t);
        }
        if (t.status() != TicketStatus.WAITING) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_WAITING", "Solo se prioriza un turno en espera.");
        }
        if (reason == null || reason.isBlank()) {
            throw invalid("REASON_REQUIRED", "Indica el motivo de la prioridad.");
        }
        if (!store.move(t, TicketStatus.WAITING, "priority = :p, priority_reason = :r", Map.of("p", priority, "r", reason))) {
            throw concurrent();
        }
        store.event(q.id(), id, q.contextId(), "PRIORITY_CHANGED", TicketStatus.WAITING, TicketStatus.WAITING, actor,
                reason, Map.of("from", t.priority(), "to", priority));
        audit.record(new Entry(actor, "QUEUE_TICKET_PRIORITIZED", "queue_ticket", id, q.tenantId(), q.contextId(),
                Outcome.SUCCESS, reason, Map.of("priority", priority)));
        recompute(q);
        return view(store.ticket(id), q, true);
    }

    /** Mueve un turno en espera a la fila de otro profesional habilitado (o lo deja compartido con null). */
    @Transactional
    public TicketView reassign(UUID actor, UUID id, UUID professional) {
        Ticket t = store.ticket(id);
        Queue q = store.byId(t.queueId());
        if (!canManage(actor, q)) {
            throw deny(actor, t);
        }
        if (t.status() != TicketStatus.WAITING) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_WAITING", "Solo se reasigna un turno en espera.");
        }
        if (professional != null && offersFor(q, t, new HashMap<>()).stream()
                .noneMatch(o -> o.professionalUserId().equals(professional))) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_AVAILABLE",
                    "Ese profesional no realiza estos servicios en esta sede.");
        }
        String reason = professional == null ? "Devuelto a la fila compartida por la sede" : "Reasignado por la sede";
        if (!store.move(t, TicketStatus.WAITING, "preferred_professional_user_id = :p, assignment_reason = :r",
                java.util.Collections.unmodifiableMap(nullable("p", professional, "r", reason)))) {
            throw concurrent();
        }
        store.event(q.id(), id, q.contextId(), "TICKET_REASSIGNED", TicketStatus.WAITING, TicketStatus.WAITING, actor,
                reason, nullable("to", professional == null ? null : professional.toString()));
        recompute(q);
        return view(store.ticket(id), q, true);
    }

    /** Sedes con fila donde el profesional atiende hoy (vinculo y asignacion activos). Solo las suyas. */
    public record MyQueueBranch(UUID branchId, String businessName, String branchName, String status) {
    }

    @Transactional(readOnly = true)
    public List<MyQueueBranch> myQueueBranches(UUID actor) {
        return jdbc.sql("""
                select distinct br.id, b.name, br.name, coalesce(q.status, 'OPEN')
                from branch_assignment ba
                join business_professional bp on bp.id = ba.business_professional_id
                join branch br on br.id = ba.branch_id and br.status = 'ACTIVE' and br.queue_enabled
                join business b on b.id = br.business_id
                left join queue q on q.branch_id = br.id
                where ba.active and bp.status = 'ACTIVE' and bp.professional_user_id = :u
                order by 2, 3
                """).param("u", actor).query((rs, i) -> new MyQueueBranch(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getString(4))).list();
    }

    /** Turnos de hoy que el profesional puede atender en la sede (fijados a el o compartidos y habilitados). */
    @Transactional
    public List<TicketView> myWork(UUID actor, UUID branchId) {
        Queue q = store.forBranch(branchId);
        if (!store.isActiveInBranch(actor, branchId)) {
            throw NotFound.resource();
        }
        Map<String, List<ProfessionalOffer>> cache = new HashMap<>();
        List<TicketView> out = new ArrayList<>();
        for (Ticket t : store.ofDay(q.id(), today(q))) {
            boolean mine = actor.equals(t.assignedProfessional()) || actor.equals(t.pinnedProfessional());
            boolean shared = t.status() == TicketStatus.WAITING && t.pinnedProfessional() == null
                    && offersFor(q, t, cache).stream().anyMatch(o -> o.professionalUserId().equals(actor));
            if ((mine && t.status().isActive()) || shared) {
                out.add(view(t, q, true));
            }
        }
        return out;
    }

    // =============== Tiempo liberado en el contexto ===============

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onTimeReleased(TimeReleased e) {
        try {
            store.queueOfContext(e.contextId()).ifPresent(id -> recompute(store.byId(id)));
        } catch (RuntimeException ex) {
            log.warn("No se pudo recalcular la fila del contexto {}: {}", e.contextId(), ex.getMessage());
        }
    }

    // =============== ETA ===============

    /**
     * Recalcula posicion y ETA de los turnos en espera de hoy. Notifica (outbox, con deduplicacion) solo cambios
     * materiales de ETA y la aproximacion del turno, para no generar spam.
     */
    void recompute(Queue q) {
        LocalDate date = today(q);
        List<Ticket> waiting = store.waiting(q.id(), date);
        if (waiting.isEmpty()) {
            return;
        }
        Map<UUID, Estimate> plan = plan(q, date, waiting);
        Map<UUID, Integer> positions = positions(waiting);
        for (Ticket t : waiting) {
            Instant eta = plan.get(t.id()).eta();
            jdbc.sql("update queue_ticket set eta_at = :eta where id = :id").param("eta", QueueStore.utc(eta))
                    .param("id", t.id()).update();
            if (eta != null && t.etaNotifiedAt() == null) {
                jdbc.sql("update queue_ticket set eta_notified_at = :eta where id = :id")
                        .param("eta", QueueStore.utc(eta)).param("id", t.id()).update();
            } else if (eta != null && Math.abs(Duration.between(t.etaNotifiedAt(), eta).toMinutes())
                    >= q.etaChangeNotifyMinutes()) {
                jdbc.sql("update queue_ticket set eta_notified_at = :eta where id = :id")
                        .param("eta", QueueStore.utc(eta)).param("id", t.id()).update();
                store.outbox(t.id(), q.tenantId(), "QUEUE_ETA_UPDATED", "queue.eta:" + t.id() + ":" + eta,
                        Map.of("ticketId", t.id().toString(),
                                "etaFrom", OffsetDateTime.ofInstant(eta, q.zone()).toString()));
            }
            if (!t.approachingNotified() && positions.get(t.id()) <= q.approachPositions()) {
                jdbc.sql("update queue_ticket set approaching_notified = true where id = :id").param("id", t.id()).update();
                store.outbox(t.id(), q.tenantId(), "QUEUE_TICKET_APPROACHING", "queue.approaching:" + t.id(),
                        Map.of("ticketId", t.id().toString(), "message", "Se aproxima tu turno"));
            }
        }
    }

    private Map<UUID, Estimate> plan(Queue q, LocalDate date, List<Ticket> waiting) {
        Map<String, List<ProfessionalOffer>> cache = new HashMap<>();
        Map<UUID, String> names = new LinkedHashMap<>();
        List<EtaPlanner.Waiting> ordered = new ArrayList<>();
        for (Ticket t : waiting) {
            Map<UUID, Integer> minutes = new LinkedHashMap<>();
            for (ProfessionalOffer o : offersFor(q, t, cache)) {
                minutes.put(o.professionalUserId(), o.totalMinutes());
                names.put(o.professionalUserId(), o.displayName());
            }
            ordered.add(new EtaPlanner.Waiting(t.id(), t.pinnedProfessional(), minutes));
        }
        List<EtaPlanner.Professional> pros = new ArrayList<>();
        Instant now = clock.instant();
        for (Map.Entry<UUID, String> p : names.entrySet()) {
            List<TimeWindow> open = new ArrayList<>(agenda.openWindows(q.contextId(), p.getKey(), date));
            pros.add(new EtaPlanner.Professional(p.getKey(), p.getValue(), open));
        }
        return EtaPlanner.plan(now, pros, ordered);
    }

    /**
     * Posicion: en PER_PROFESSIONAL, dentro de la fila de ese profesional; en SHARED, dentro de la fila (grupo de
     * servicios) a la que entro. Sin grupos definidos todo es la fila general, como antes.
     */
    private static Map<UUID, Integer> positions(List<Ticket> waiting) {
        Map<UUID, Integer> out = new HashMap<>();
        Map<UUID, Integer> perPro = new HashMap<>();
        Map<Optional<UUID>, Integer> perLine = new HashMap<>();
        for (Ticket t : waiting) {
            if (t.pinnedProfessional() != null) {
                out.put(t.id(), perPro.merge(t.pinnedProfessional(), 1, Integer::sum));
            } else {
                out.put(t.id(), perLine.merge(Optional.ofNullable(t.lineId()), 1, Integer::sum));
            }
        }
        return out;
    }

    /** Fila del turno: la del primer servicio elegido que pertenezca a un grupo; si ninguno, la general (null). */
    static UUID lineOf(List<QueueStore.Line> lines, List<UUID> serviceIds) {
        for (UUID s : serviceIds) {
            for (QueueStore.Line l : lines) {
                if (l.serviceIds().contains(s)) {
                    return l.id();
                }
            }
        }
        return null;
    }

    private UUID shortestLane(Queue q, LocalDate date, List<ProfessionalOffer> eligible,
            Map<UUID, List<TimeWindow>> open) {
        List<Ticket> waiting = store.waiting(q.id(), date);
        Map<UUID, Estimate> plan = waiting.isEmpty() ? Map.of() : plan(q, date, waiting);
        UUID best = null;
        Instant bestStart = null;
        for (ProfessionalOffer o : eligible) {
            List<TimeWindow> free = new ArrayList<>(open.getOrDefault(o.professionalUserId(), List.of()));
            for (Ticket t : waiting) {
                Estimate e = plan.get(t.id());
                if (e != null && e.eta() != null && o.professionalUserId().equals(e.professionalId())) {
                    free = co.stylemap.scheduling.domain.Timeline.subtract(free,
                            List.of(new TimeWindow(e.eta(), e.eta().plus(Duration.ofMinutes(t.totalMinutes())))));
                }
            }
            Optional<Instant> start = EtaPlanner.earliest(free, o.totalMinutes());
            if (start.isPresent() && (bestStart == null || start.get().isBefore(bestStart))) {
                best = o.professionalUserId();
                bestStart = start.get();
            }
        }
        return best != null ? best : eligible.getFirst().professionalUserId();
    }

    /** capacity: minutos libres que le quedan hoy a cada profesional (para el semaforo de cada fila). */
    record Load(String level, String message, List<ServiceLoad> services, Map<UUID, Long> capacity) {
    }

    /** Calcula el semaforo con la misma simulacion de la fila que da las horas aproximadas. */
    private Load load(Queue q) {
        List<OfferQueries.QueueService> catalog = q.independent() ? offers.independentQueueServices(q.ownerUserId())
                : offers.branchQueueServices(q.branchId());
        if (!accepting(q)) {
            return new Load("CLOSED", "La fila no esta recibiendo turnos ahora.",
                    catalog.stream().map(c -> new ServiceLoad(c.serviceId(), c.name(), c.minutes(), false)).toList(),
                    Map.of());
        }
        LocalDate date = today(q);
        Instant now = clock.instant();
        List<UUID> pros = q.independent() ? List.of(q.ownerUserId()) : store.activeProfessionals(q.branchId());
        Map<UUID, List<TimeWindow>> open = new HashMap<>();
        long capacity = 0;
        Map<UUID, Long> perPro = new HashMap<>();
        for (UUID p : pros) {
            List<TimeWindow> w = co.stylemap.scheduling.domain.Timeline.subtract(
                    agenda.openWindows(q.contextId(), p, date), List.of(new TimeWindow(Instant.EPOCH, now)));
            open.put(p, w);
            long minutes = w.stream().mapToLong(x -> Duration.between(x.start(), x.end()).toMinutes()).sum();
            perPro.put(p, minutes);
            capacity += minutes;
        }
        List<Ticket> waiting = store.waiting(q.id(), date);
        long demand = waiting.stream().mapToLong(Ticket::totalMinutes).sum();
        Map<UUID, List<TimeWindow>> free = freeAfterWaiting(q, date, open);
        List<ServiceLoad> services = new ArrayList<>();
        for (OfferQueries.QueueService c : catalog) {
            boolean available = offersOf(q, List.of(c.serviceId()), null).stream()
                    .anyMatch(o -> EtaPlanner.earliest(free.getOrDefault(o.professionalUserId(), List.of()),
                            o.totalMinutes()).isPresent());
            services.add(new ServiceLoad(c.serviceId(), c.name(), c.minutes(), available));
        }
        boolean any = services.stream().anyMatch(ServiceLoad::available);
        if (!any && capacity == 0 && waiting.isEmpty()) {
            // Ya termino el horario de hoy y nadie espera: no esta "llena", esta cerrada por hoy (ajuste 2026-12-13).
            return new Load("CLOSED", "Cerrado por hoy: ya termino el horario de atencion.", services, perPro);
        }
        if (!any) {
            return new Load("FULL", capacity == 0 ? "Por hoy ya no queda horario de atencion para la fila."
                    : "La fila de hoy esta llena: los turnos en espera cubren el horario que queda.", services, perPro);
        }
        boolean someFull = services.stream().anyMatch(x -> !x.available());
        double ratio = capacity == 0 ? 1 : (double) demand / capacity;
        if (ratio >= MEDIUM_LOAD_RATIO || someFull) {
            return new Load("MEDIUM", someFull ? "Disponibilidad media: algunos servicios ya no alcanzan hoy."
                    : "Disponibilidad media: hay varias personas esperando.", services, perPro);
        }
        return new Load("LOW", "Disponibilidad amplia: hay tiempo para atenderte hoy.", services, perPro);
    }

    /**
     * Estado de cada fila con la misma simulacion del semaforo general. Una fila esta llena si ya no cabe ninguno de
     * sus servicios; media si alguno no cabe o si lo que espera en ella ocupa la mitad o mas del tiempo libre de los
     * profesionales que la atienden. La fila general solo aparece si tiene servicios o turnos.
     */
    private List<LineStatus> lineStatuses(Queue q, Load l, boolean staff) {
        List<QueueStore.Line> lines = new ArrayList<>(store.lines(q.id()));
        Set<UUID> grouped = new HashSet<>();
        lines.forEach(x -> grouped.addAll(x.serviceIds()));
        List<UUID> general = l.services().stream().map(ServiceLoad::serviceId).filter(id -> !grouped.contains(id)).toList();
        LocalDate date = today(q);
        List<Ticket> day = store.ofDay(q.id(), date);
        boolean generalHasTickets = day.stream().anyMatch(t -> t.lineId() == null && t.status() == TicketStatus.WAITING);
        if (!general.isEmpty() || generalHasTickets || lines.isEmpty()) {
            lines.add(new QueueStore.Line(null, lines.isEmpty() ? "Fila de hoy"
                    : general.isEmpty() ? "Sin fila asignada" : "Fila general", Integer.MAX_VALUE, general));
        }
        Map<UUID, ServiceLoad> byService = new HashMap<>();
        l.services().forEach(x -> byService.put(x.serviceId(), x));
        Instant now = clock.instant();
        List<LineStatus> out = new ArrayList<>();
        for (QueueStore.Line line : lines) {
            List<Ticket> mine = day.stream().filter(t -> java.util.Objects.equals(t.lineId(), line.id())).toList();
            List<Ticket> waiting = mine.stream().filter(t -> t.status() == TicketStatus.WAITING).toList();
            List<ServiceLoad> services = line.serviceIds().stream().map(byService::get).filter(java.util.Objects::nonNull).toList();
            long demand = waiting.stream().mapToLong(Ticket::totalMinutes).sum();
            Set<UUID> pros = new HashSet<>();
            for (ServiceLoad x : services) {
                offersOf(q, List.of(x.serviceId()), null).forEach(o -> pros.add(o.professionalUserId()));
            }
            long capacity = pros.stream().mapToLong(p -> l.capacity().getOrDefault(p, 0L)).sum();
            String level;
            String message;
            if ("CLOSED".equals(l.level())) {
                level = "CLOSED";
                message = l.message();
            } else if (line.id() == null && services.isEmpty()) {
                // Fila general sin servicios: solo quedan turnos que entraron antes de organizar las filas.
                level = l.level();
                message = "Turnos que llegaron antes de organizar las filas.";
            } else if (services.isEmpty() || services.stream().noneMatch(ServiceLoad::available)) {
                level = "FULL";
                message = "Fila llena por hoy: ya no cabe ninguno de sus servicios.";
            } else if (services.stream().anyMatch(x -> !x.available())
                    || capacity == 0 || (double) demand / capacity >= MEDIUM_LOAD_RATIO) {
                level = "MEDIUM";
                message = "Disponibilidad media en esta fila.";
            } else {
                level = "LOW";
                message = "Disponibilidad amplia en esta fila.";
            }
            List<Long> waits = mine.stream()
                    .filter(t -> t.status() != TicketStatus.CANCELLED_BY_CUSTOMER && t.status() != TicketStatus.CANCELLED_BY_BUSINESS)
                    .map(t -> Math.max(0, Duration.between(t.joinedAt(), t.calledAt() != null ? t.calledAt() : now).toMinutes()))
                    .toList();
            Integer avg = waits.isEmpty() ? null
                    : (int) Math.round(waits.stream().mapToLong(Long::longValue).average().orElse(0));
            out.add(new LineStatus(line.id(), line.name(), line.serviceIds(), services.stream().map(ServiceLoad::name).toList(),
                    level, message, waiting.size(), staff ? waiting.stream().map(Ticket::customerName).toList() : null, avg));
        }
        return out;
    }

    /**
     * Reemplaza las filas de la cola: cada servicio en a lo sumo una fila. Las filas que ya no vienen se desactivan
     * (los turnos conservan la fila a la que entraron); los servicios sin fila van a la fila general.
     */
    private void saveLines(UUID actor, Queue q, List<LineInput> input) {
        if (q.independent()) {
            // El profesional independiente atiende solo: una sola fila para todos sus servicios (decision 2026-12-13).
            throw invalid("LINES_NOT_FOR_INDEPENDENT", "Un profesional independiente maneja una sola fila.");
        }
        if (input.size() > 10) {
            throw invalid("TOO_MANY_LINES", "Puedes tener hasta 10 filas.");
        }
        Set<UUID> seen = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (LineInput in : input) {
            String name = in.name() == null ? "" : in.name().trim();
            if (name.isEmpty() || name.length() > 80) {
                throw invalid("INVALID_LINE", "Cada fila necesita un nombre de hasta 80 caracteres.");
            }
            if (!names.add(name.toLowerCase())) {
                throw invalid("DUPLICATE_LINE", "Ya hay una fila con el nombre " + name + ".");
            }
            if (in.serviceIds() == null || in.serviceIds().isEmpty()) {
                throw invalid("LINE_WITHOUT_SERVICES", "La fila " + name + " necesita al menos un servicio.");
            }
            for (UUID s : in.serviceIds()) {
                if (!seen.add(s)) {
                    throw invalid("SERVICE_IN_TWO_LINES", "Un servicio solo puede estar en una fila.");
                }
                if (!allOffered(q, List.of(s))) {
                    throw invalid("SERVICE_NOT_OFFERED", "Uno de los servicios no se ofrece aqui.");
                }
            }
        }
        Set<UUID> current = new HashSet<>(store.lines(q.id()).stream().map(QueueStore.Line::id).toList());
        jdbc.sql("delete from queue_line_service where queue_id = :q").param("q", q.id()).update();
        Set<UUID> kept = new HashSet<>();
        int position = 0;
        for (LineInput in : input) {
            UUID id = in.id() != null && current.contains(in.id()) ? in.id() : UUID.randomUUID();
            kept.add(id);
            if (current.contains(id)) {
                jdbc.sql("""
                        update queue_line set name = :n, position = :p, updated_by = :by, updated_at = now() where id = :id
                        """).param("n", in.name().trim()).param("p", position).param("by", actor).param("id", id).update();
            } else {
                jdbc.sql("""
                        insert into queue_line (id, queue_id, name, position, updated_by) values (:id, :q, :n, :p, :by)
                        """).param("id", id).param("q", q.id()).param("n", in.name().trim()).param("p", position)
                        .param("by", actor).update();
            }
            for (UUID s : new java.util.LinkedHashSet<>(in.serviceIds())) {
                jdbc.sql("insert into queue_line_service (line_id, queue_id, service_id) values (:l, :q, :s)")
                        .param("l", id).param("q", q.id()).param("s", s).update();
            }
            position++;
        }
        for (UUID old : current) {
            if (!kept.contains(old)) {
                jdbc.sql("update queue_line set active = false, updated_by = :by, updated_at = now() where id = :id")
                        .param("by", actor).param("id", old).update();
            }
        }
        store.event(q.id(), null, q.contextId(), "QUEUE_LINES_UPDATED", null, null, actor, null,
                Map.of("lines", input.size()));
        audit.record(new Entry(actor, "QUEUE_LINES_UPDATED", "queue", q.id(), q.tenantId(), q.contextId(),
                Outcome.SUCCESS, null, Map.of("lines", input.size())));
    }

    @Transactional
    public Board updateLines(UUID actor, UUID branchId, List<LineInput> lines) {
        Queue q = store.forBranch(branchId);
        access.require(actor, Permission.SCHEDULE_MANAGE, scope(q), "branch", branchId);
        saveLines(actor, q, lines);
        return boardOf(q);
    }

    /** Ventanas libres que quedan a cada profesional despues de atender, en orden, los turnos que ya esperan. */
    private Map<UUID, List<TimeWindow>> freeAfterWaiting(Queue q, LocalDate date, Map<UUID, List<TimeWindow>> open) {
        Map<UUID, List<TimeWindow>> free = new HashMap<>(open);
        List<Ticket> waiting = store.waiting(q.id(), date);
        if (waiting.isEmpty()) {
            return free;
        }
        Map<UUID, Estimate> plan = plan(q, date, waiting);
        for (Ticket t : waiting) {
            Estimate e = plan.get(t.id());
            if (e == null || e.eta() == null || e.professionalId() == null || !free.containsKey(e.professionalId())) {
                continue;
            }
            free.put(e.professionalId(), co.stylemap.scheduling.domain.Timeline.subtract(free.get(e.professionalId()),
                    List.of(new TimeWindow(e.eta(), e.eta().plus(Duration.ofMinutes(t.totalMinutes()))))));
        }
        return free;
    }

    private Map<UUID, List<TimeWindow>> openNow(Queue q, LocalDate date, List<ProfessionalOffer> eligible) {
        Instant now = clock.instant();
        Map<UUID, List<TimeWindow>> out = new HashMap<>();
        for (ProfessionalOffer o : eligible) {
            out.put(o.professionalUserId(), co.stylemap.scheduling.domain.Timeline.subtract(
                    agenda.openWindows(q.contextId(), o.professionalUserId(), date),
                    List.of(new TimeWindow(Instant.EPOCH, now))));
        }
        return out;
    }

    private List<ProfessionalOffer> offersFor(Queue q, Ticket t, Map<String, List<ProfessionalOffer>> cache) {
        List<UUID> services = store.services(List.of(t.id())).getOrDefault(t.id(), List.of()).stream()
                .map(ServiceLine::serviceId).toList();
        return cache.computeIfAbsent(services.toString(), k -> offersOf(q, services, null));
    }

    private List<ProfessionalOffer> offersOf(Queue q, List<UUID> services, UUID preferred) {
        if (q.independent()) {
            if (preferred != null && !preferred.equals(q.ownerUserId())) {
                return List.of();
            }
            return offers.independentOffer(q.ownerUserId(), services).map(List::of).orElse(List.of());
        }
        return offers.branchOffers(q.branchId(), services, preferred);
    }

    private boolean allOffered(Queue q, List<UUID> services) {
        return q.independent() ? offers.independentOffer(q.ownerUserId(), services).isPresent()
                : offers.allOfferedInBranch(q.branchId(), services);
    }

    /** La fila del independiente solo esta abierta el dia en que la abrio. */
    private String effectiveStatus(Queue q) {
        if (q.independent() && "OPEN".equals(q.status()) && !today(q).equals(q.openedOn())) {
            return "CLOSED";
        }
        return q.status();
    }

    /** Al terminar el dia, los turnos que quedaron sin atender se cierran (con historial), nunca se borran. */
    private void expireOldDays(Queue q, LocalDate today) {
        List<UUID> stale = jdbc.sql("""
                update queue_ticket set status = 'CANCELLED_BY_BUSINESS', updated_at = now(), version = version + 1
                where queue_id = :q and service_date < :d and status in ('WAITING', 'CALLED')
                returning id
                """).param("q", q.id()).param("d", today).query(UUID.class).list();
        for (UUID id : stale) {
            store.event(q.id(), id, q.contextId(), "TICKET_EXPIRED", null, TicketStatus.CANCELLED_BY_BUSINESS, null,
                    "Fila cerrada al final del dia", null);
        }
    }

    // =============== Helpers ===============

    private Board boardOf(Queue q) {
        LocalDate date = today(q);
        List<Ticket> tickets = store.ofDay(q.id(), date);
        Map<UUID, String> names = store.names(q.independent() ? List.of(q.ownerUserId())
                : store.activeProfessionals(q.branchId()));
        Instant now = clock.instant();
        List<ProfessionalLane> lanes = new ArrayList<>();
        for (Map.Entry<UUID, String> p : names.entrySet()) {
            Ticket current = tickets.stream().filter(t -> p.getKey().equals(t.assignedProfessional())
                    && (t.status() == TicketStatus.CALLED || t.status() == TicketStatus.IN_SERVICE)).findFirst().orElse(null);
            boolean available = agenda.openWindows(q.contextId(), p.getKey(), date).stream()
                    .anyMatch(w -> !w.start().isAfter(now) && w.end().isAfter(now));
            int pinned = (int) tickets.stream().filter(t -> t.status() == TicketStatus.WAITING
                    && p.getKey().equals(t.pinnedProfessional())).count();
            lanes.add(new ProfessionalLane(p.getKey(), p.getValue(), available, current == null ? null : current.number(),
                    current == null ? null : current.status().name(), pinned));
        }
        lanes.sort(java.util.Comparator.comparing(ProfessionalLane::name));
        Map<UUID, String> overrides = q.serviceStrategies();
        Settings settings = new Settings(q.strategy(), q.allowProfessionalChoice(), effectiveStatus(q), q.noShowToleranceMinutes(),
                q.professionalCanMarkNoShow(), q.approachPositions(), q.etaChangeNotifyMinutes(),
                overrides.entrySet().stream().map(e -> new ServiceStrategy(e.getKey(), e.getValue())).toList());
        return new Board(q.branchId(), q.branchName(), q.branchQueueEnabled(), settings, date, lanes,
                views(tickets, q, true), lineStatuses(q, load(q), true));
    }

    private TicketView view(Ticket t, Queue q, boolean staff) {
        return views(List.of(t), q, staff).getFirst();
    }

    private List<TicketView> views(List<Ticket> tickets, Queue q, boolean staff) {
        Map<UUID, List<ServiceLine>> services = store.services(tickets.stream().map(Ticket::id).toList());
        Set<UUID> pros = new HashSet<>();
        tickets.forEach(t -> {
            if (t.assignedProfessional() != null) {
                pros.add(t.assignedProfessional());
            }
            if (t.pinnedProfessional() != null) {
                pros.add(t.pinnedProfessional());
            }
        });
        Map<UUID, String> names = store.names(pros);
        // Codigo de llegada (solo para el cliente) y como se acepto el servicio (ADR-0022).
        Map<UUID, String[]> checkIn = new HashMap<>();
        if (!tickets.isEmpty()) {
            jdbc.sql("select id, check_in_code, check_in_method from queue_ticket where id in (:ids)")
                    .param("ids", tickets.stream().map(Ticket::id).toList())
                    .query((rs, i) -> checkIn.put(rs.getObject(1, UUID.class), new String[] {rs.getString(2), rs.getString(3)}))
                    .list();
        }
        Map<UUID, String> lineNames = store.lineNames(tickets.stream().map(Ticket::lineId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet()));
        // Posiciones con la fila completa del dia, aunque se pida un solo turno.
        Map<UUID, Map<UUID, Integer>> positionsByQueue = new HashMap<>();
        Instant now = clock.instant();
        List<TicketView> out = new ArrayList<>();
        for (Ticket t : tickets) {
            Integer position = null;
            OffsetDateTime etaFrom = null;
            OffsetDateTime etaTo = null;
            if (t.status() == TicketStatus.WAITING) {
                position = positionsByQueue.computeIfAbsent(t.queueId(),
                        k -> positions(store.waiting(t.queueId(), t.serviceDate()))).get(t.id());
                if (t.etaAt() != null) {
                    Instant from = t.etaAt().isBefore(now) ? now : t.etaAt();
                    long until = Math.max(0, Duration.between(now, from).toMinutes());
                    long margin = Math.max(5, Math.round(until * 0.2));
                    etaFrom = OffsetDateTime.ofInstant(from, q.zone());
                    etaTo = OffsetDateTime.ofInstant(from.plus(Duration.ofMinutes(margin)), q.zone());
                }
            }
            UUID pro = t.assignedProfessional() != null ? t.assignedProfessional() : t.pinnedProfessional();
            out.add(new TicketView(t.id(), t.number(), t.status().name(), t.branchId(), q.branchName(), t.strategy(),
                    services.getOrDefault(t.id(), List.of()).stream()
                            .map(s -> new ServiceView(s.serviceId(), s.name(), s.minutes())).toList(),
                    position, etaFrom, etaTo, pro, pro == null ? null : names.get(pro), t.assignmentReason(),
                    t.priority(), staff ? t.priorityReason() : null, t.extraMinutes(), at(t.joinedAt(), q),
                    at(t.calledAt(), q), at(t.startedAt(), q), at(t.finishedAt(), q),
                    staff ? t.customerName() : null, ETA_NOTICE, q.ownerUserId(),
                    q.independent() && q.placeAddress() != null && !q.placeAddress().isBlank() ? q.placeAddress() : null,
                    t.lineId(), t.lineId() == null ? null : lineNames.get(t.lineId()),
                    staff ? null : checkIn.getOrDefault(t.id(), new String[2])[0],
                    checkIn.getOrDefault(t.id(), new String[2])[1]));
        }
        return out;
    }

    private void transition(Queue q, Ticket t, TicketStatus to, UUID actor, String reason, String extraSet,
            Map<String, Object> params) {
        if (!t.status().canMoveTo(to)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION",
                    "No se puede pasar de " + t.status() + " a " + to + ".");
        }
        if (!store.move(t, to, extraSet, params)) {
            throw concurrent();
        }
        store.event(q.id(), t.id(), q.contextId(), "STATUS_CHANGED", t.status(), to, actor, reason, null);
        Map<String, Object> state = new HashMap<>();
        state.put("from", t.status().name());
        state.put("to", to.name());
        audit.record(new Entry(actor, "QUEUE_TICKET_STATUS_CHANGED", "queue_ticket", t.id(), q.tenantId(), q.contextId(),
                Outcome.SUCCESS, reason, state));
    }

    /** Si el profesional terminaba despues de ahora, ese tiempo queda libre para citas, lista de espera y la fila. */
    private void releaseIfBusy(Queue q, Ticket t) {
        if (t.assignedProfessional() == null || (t.status() != TicketStatus.CALLED && t.status() != TicketStatus.IN_SERVICE)) {
            return;
        }
        Instant base = t.startedAt() != null ? t.startedAt() : t.calledAt();
        Instant plannedEnd = base.plus(Duration.ofMinutes((long) t.totalMinutes() + t.extraMinutes()));
        Instant now = clock.instant();
        if (plannedEnd.isAfter(now)) {
            events.publishEvent(new TimeReleased(q.contextId(), t.assignedProfessional(), now, plannedEnd,
                    "QUEUE_" + t.status(), t.id()));
        }
    }

    private void requireOperator(UUID actor, Queue q, Ticket t, boolean noShow) {
        if (canManage(actor, q)) {
            return;
        }
        boolean assigned = actor.equals(t.assignedProfessional());
        if (assigned && (!noShow || q.professionalCanMarkNoShow())) {
            return;
        }
        throw deny(actor, t);
    }

    private boolean accepting(Queue q) {
        return q.branchActive() && q.branchQueueEnabled() && "OPEN".equals(effectiveStatus(q));
    }

    private boolean canManage(UUID actor, Queue q) {
        if (q.independent()) {
            return actor.equals(q.ownerUserId());
        }
        return access.can(actor, Permission.SCHEDULE_MANAGE, scope(q));
    }

    private boolean canRead(UUID actor, Queue q) {
        if (q.independent()) {
            return actor.equals(q.ownerUserId());
        }
        return access.can(actor, Permission.SCHEDULE_READ, scope(q));
    }

    private static ResourceScope scope(Queue q) {
        return ResourceScope.branch(q.tenantId(), q.businessId(), q.branchId());
    }

    private LocalDate today(Queue q) {
        return LocalDate.now(clock.withZone(q.zone()));
    }

    private ApiException deny(UUID actor, Ticket t) {
        audit.recordIndependent(new Entry(actor, "ACCESS_DENIED:QUEUE_TICKET", "queue_ticket", t.id(), t.tenantId(),
                null, Outcome.DENIED, null, null));
        return NotFound.resource();
    }

    private static OffsetDateTime at(Instant i, Queue q) {
        return i == null ? null : OffsetDateTime.ofInstant(i, q.zone());
    }

    private static Map<String, Object> nullable(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static ApiException concurrent() {
        return new ApiException(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", "El turno cambio mientras tanto. Recarga.");
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

}
