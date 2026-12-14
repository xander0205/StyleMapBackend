package co.stylemap.booking.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.booking.application.AppointmentReader.AppointmentView;
import co.stylemap.booking.application.AppointmentReader.ItemRow;
import co.stylemap.booking.application.AppointmentReader.Row;
import co.stylemap.booking.application.BookingPolicyService.Policy;
import co.stylemap.booking.domain.AppointmentStatus;
import co.stylemap.catalog.application.OfferQueries;
import co.stylemap.catalog.application.OfferQueries.ProfessionalOffer;
import co.stylemap.catalog.application.OfferQueries.Step;
import co.stylemap.scheduling.application.AgendaService;
import co.stylemap.scheduling.application.TimeReleased;
import co.stylemap.scheduling.domain.TimeWindow;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reservas (ADR-0004, ADR-0012). Reglas:
 * <ul>
 *   <li>Se revalida la disponibilidad dentro de la transaccion y la BD impide la doble reserva del profesional
 *       en el MISMO contexto (exclusion compuesta). Choque -&gt; 409 SLOT_TAKEN.</li>
 *   <li>Servicios de una misma cita: secuenciales, mismo profesional, sin huecos.</li>
 *   <li>Asignacion automatica determinista y explicable usando solo datos del contexto: menor carga del dia,
 *       luego nombre, luego id.</li>
 *   <li>Toda transicion pasa por {@link AppointmentStatus} y deja historial, auditoria y evento en outbox.</li>
 * </ul>
 */
@Service
public class BookingService {

    public record BookCommand(UUID branchId, UUID independentProfessionalUserId, List<UUID> serviceIds,
            UUID professionalUserId, OffsetDateTime startsAt, boolean hold, String notes, String serviceMode,
            String serviceAddress) {

        public BookCommand(UUID branchId, UUID independentProfessionalUserId, List<UUID> serviceIds,
                UUID professionalUserId, OffsetDateTime startsAt, boolean hold, String notes) {
            this(branchId, independentProfessionalUserId, serviceIds, professionalUserId, startsAt, hold, notes, null, null);
        }
    }

    static final int MAX_DAYS_AHEAD = 90;
    private static final Set<AppointmentStatus> STAFF_TARGETS = Set.of(AppointmentStatus.CHECKED_IN,
            AppointmentStatus.IN_PROGRESS, AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW);

    /** Contexto destino de una reserva. */
    private record Target(UUID contextId, UUID tenantId, UUID businessId, UUID branchId, ZoneId zone, boolean independent,
            List<ProfessionalOffer> offers, String mode) {
    }

    /** Ventana planificada de cada servicio. */
    private record PlannedItem(Step step, Instant windowStart, Instant serviceStart, Instant serviceEnd, Instant windowEnd) {
    }

    private final JdbcClient jdbc;
    private final AppointmentReader reader;
    private final BookingPolicyService policies;
    private final HoldExpiry holds;
    private final OfferQueries offers;
    private final AgendaService agenda;
    private final AccessPolicy access;
    private final AuditService audit;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final CustomerOverlaps overlaps;
    private final CustomerAccounts accounts;

    public BookingService(JdbcClient jdbc, AppointmentReader reader, BookingPolicyService policies, HoldExpiry holds,
            OfferQueries offers, AgendaService agenda, AccessPolicy access, AuditService audit,
            JsonMapper json, ApplicationEventPublisher events, Clock clock, CustomerOverlaps overlaps, CustomerAccounts accounts) {
        this.accounts = accounts;
        this.overlaps = overlaps;
        this.jdbc = jdbc;
        this.reader = reader;
        this.policies = policies;
        this.holds = holds;
        this.offers = offers;
        this.agenda = agenda;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.events = events;
        this.clock = clock;
    }

    // =============== Reservar ===============

    @Transactional
    public AppointmentView book(UUID actor, BookCommand cmd) {
        accounts.requireCanBook(actor);
        if ((cmd.branchId() == null) == (cmd.independentProfessionalUserId() == null)) {
            throw invalid("TARGET_REQUIRED", "Indica una sede o un profesional independiente (solo uno).");
        }
        if (cmd.serviceIds() == null || cmd.serviceIds().isEmpty() || cmd.serviceIds().size() > 5) {
            throw invalid("SERVICES_REQUIRED", "Elige entre 1 y 5 servicios.");
        }
        if (actor.equals(cmd.professionalUserId())) {
            throw invalid("CANNOT_BOOK_YOURSELF", "No puedes reservar una cita contigo mismo.");
        }
        Target target = cmd.branchId() != null ? branchTarget(cmd.branchId(), cmd.serviceIds(), cmd.professionalUserId())
                : independentTarget(actor, cmd.independentProfessionalUserId(), cmd.serviceIds(), cmd.serviceMode());
        String address = null;
        if ("AT_HOME".equals(target.mode())) {
            address = cmd.serviceAddress() == null ? "" : cmd.serviceAddress().trim();
            if (address.length() < 5 || address.length() > 250) {
                throw invalid("SERVICE_ADDRESS_REQUIRED", "Escribe la dirección donde quieres que te atiendan (5 a 250 caracteres).");
            }
        }
        holds.expire(target.contextId());
        Policy policy = policies.of(target.contextId());
        Instant start = cmd.startsAt().toInstant();
        checkTiming(start, policy);

        String mode;
        String reason;
        ProfessionalOffer chosen;
        if (cmd.professionalUserId() != null || target.independent()) {
            chosen = target.offers().stream().findFirst()
                    .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_AVAILABLE",
                            "Ese profesional no realiza todos los servicios elegidos en esta sede."));
            lockProfessional(chosen.professionalUserId());
            if (!fits(target, chosen, start)) {
                throw slotNotAvailable();
            }
            mode = "CUSTOMER_CHOICE";
            reason = target.independent() ? "Espacio independiente del profesional" : "Elegido por el cliente";
        } else {
            chosen = autoAssign(target, start);
            lockProfessional(chosen.professionalUserId());
            if (!fits(target, chosen, start)) {
                throw slotNotAvailable();
            }
            mode = "AUTOMATIC";
            reason = "Asignacion automatica: profesional libre con menor carga ese dia en esta sede ("
                    + bookedMinutes(target, chosen.professionalUserId(), start) + " min reservados); desempate por nombre.";
        }
        AppointmentStatus status = cmd.hold() ? AppointmentStatus.HELD : AppointmentStatus.CONFIRMED;
        UUID id = insert(actor, actor, target, chosen, start, status, mode, reason, cmd.notes(), null, policy);
        if (target.mode() != null) {
            jdbc.sql("update appointment set service_mode = :m, service_address = :a where id = :id")
                    .param("m", target.mode()).param("a", address).param("id", id).update();
        }
        return reader.view(id, false, policy.cancellationCutoffMinutes());
    }

    private Target branchTarget(UUID branchId, List<UUID> serviceIds, UUID professional) {
        record B(UUID ctx, UUID tenant, UUID business, String tz) {
        }
        B b = jdbc.sql("""
                select c.id, br.tenant_id, br.business_id, c.timezone from branch br
                join operating_context c on c.branch_id = br.id and c.type = 'BUSINESS_BRANCH'
                where br.id = :b and br.status = 'ACTIVE' and br.appointments_enabled and br.online_booking_enabled
                """).param("b", branchId)
                .query((rs, i) -> new B(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getString(4)))
                .optional().orElseThrow(NotFound::resource);
        if (!offers.allOfferedInBranch(branchId, serviceIds)) {
            throw NotFound.resource();
        }
        return new Target(b.ctx(), b.tenant(), b.business(), branchId, ZoneId.of(b.tz()), false,
                offers.branchOffers(branchId, serviceIds, professional), null);
    }

    /**
     * Espacio independiente. Si el profesional separa sus franjas por modalidad, el cliente elige una (a domicilio o en
     * su lugar) y solo se valida contra esas franjas.
     */
    private Target independentTarget(UUID actor, UUID professional, List<UUID> serviceIds, String requestedMode) {
        if (professional.equals(actor)) {
            throw invalid("CANNOT_BOOK_YOURSELF", "No puedes reservar en tu propio espacio.");
        }
        ProfessionalOffer offer = offers.independentOffer(professional, serviceIds).orElseThrow(NotFound::resource);
        record C(UUID id, String tz) {
        }
        C c = jdbc.sql("select id, timezone from operating_context where type = 'INDEPENDENT' and owner_user_id = :u")
                .param("u", professional).query((rs, i) -> new C(rs.getObject(1, UUID.class), rs.getString(2)))
                .single();
        String mode = requestedMode == null || requestedMode.isBlank() ? null : requestedMode.trim().toUpperCase();
        if (mode != null && !mode.equals("AT_HOME") && !mode.equals("AT_PLACE")) {
            throw invalid("INVALID_SERVICE_MODE", "Elige a domicilio o en el lugar del profesional.");
        }
        boolean byMode = Boolean.TRUE.equals(jdbc.sql(
                "select exists(select 1 from availability_rule where operating_context_id = :c and service_mode is not null)")
                .param("c", c.id()).query(Boolean.class).single());
        if (byMode && mode == null) {
            throw invalid("SERVICE_MODE_REQUIRED", "Elige si quieres que te atienda a domicilio o en su lugar.");
        }
        return new Target(c.id(), null, null, null, ZoneId.of(c.tz()), true, List.of(offer), mode);
    }

    /**
     * Serializa las reservas de UNA persona en todas sus agendas (la exclusion de la BD es por contexto): dos clientes
     * que reservan a la vez la misma hora en dos agendas distintas no pueden quedar los dos confirmados.
     */
    private void lockProfessional(UUID professional) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(cast(:p as text), 7))").param("p", professional)
                .query((rs, i) -> 1).list();
    }

    private String modeOf(UUID appointmentId) {
        return jdbc.sql("select service_mode from appointment where id = :id").param("id", appointmentId)
                .query(String.class).optional().orElse(null);
    }

    private void checkTiming(Instant start, Policy policy) {
        Instant now = clock.instant();
        if (start.isBefore(now.plus(Duration.ofMinutes(policy.minNoticeMinutes())))) {
            throw invalid("TOO_SOON", "Se requiere reservar con al menos " + policy.minNoticeMinutes()
                    + " minutos de antelacion.");
        }
        if (start.isAfter(now.plus(Duration.ofDays(MAX_DAYS_AHEAD)))) {
            throw invalid("TOO_FAR", "Solo se puede reservar dentro de los proximos " + MAX_DAYS_AHEAD + " dias.");
        }
    }

    private static List<PlannedItem> plan(ProfessionalOffer offer, Instant firstServiceStart) {
        List<PlannedItem> out = new ArrayList<>();
        Instant cursor = firstServiceStart.minus(Duration.ofMinutes(offer.steps().getFirst().bufferBeforeMin()));
        for (Step s : offer.steps()) {
            Instant serviceStart = cursor.plus(Duration.ofMinutes(s.bufferBeforeMin()));
            Instant serviceEnd = serviceStart.plus(Duration.ofMinutes(s.durationMinutes()));
            Instant windowEnd = serviceEnd.plus(Duration.ofMinutes(s.bufferAfterMin()));
            out.add(new PlannedItem(s, cursor, serviceStart, serviceEnd, windowEnd));
            cursor = windowEnd;
        }
        return out;
    }

    /** Revalidacion: el bloque completo cabe en una ventana libre del profesional en ESTE contexto. */
    private boolean fits(Target target, ProfessionalOffer offer, Instant start) {
        List<PlannedItem> items = plan(offer, start);
        TimeWindow block = new TimeWindow(items.getFirst().windowStart(), items.getLast().windowEnd());
        LocalDate date = start.atZone(target.zone()).toLocalDate();
        return agenda.openWindows(target.contextId(), offer.professionalUserId(), date, target.mode()).stream()
                .anyMatch(w -> w.contains(block));
    }

    private ProfessionalOffer autoAssign(Target target, Instant start) {
        return target.offers().stream()
                .filter(o -> fits(target, o, start))
                .min(Comparator.<ProfessionalOffer>comparingLong(o -> bookedMinutes(target, o.professionalUserId(), start))
                        .thenComparing(ProfessionalOffer::displayName)
                        .thenComparing(o -> o.professionalUserId().toString()))
                .orElseThrow(BookingService::slotNotAvailable);
    }

    private long bookedMinutes(Target target, UUID professional, Instant start) {
        LocalDate date = start.atZone(target.zone()).toLocalDate();
        return agenda.booked(target.contextId(), professional, date.atStartOfDay(target.zone()).toInstant(),
                        date.plusDays(1).atStartOfDay(target.zone()).toInstant()).stream()
                .mapToLong(b -> Duration.between(b.start(), b.end()).toMinutes()).sum();
    }

    private UUID insert(UUID actor, UUID customer, Target target, ProfessionalOffer offer, Instant start,
            AppointmentStatus status, String mode, String reason, String notes, UUID rescheduledFrom, Policy policy) {
        List<PlannedItem> items = plan(offer, start);
        String currency = items.getFirst().step().currency();
        if (items.stream().anyMatch(i -> !i.step().currency().equals(currency))) {
            throw invalid("MIXED_CURRENCY", "Los servicios elegidos tienen monedas distintas.");
        }
        BigDecimal total = items.stream().map(i -> i.step().price()).reduce(BigDecimal.ZERO, BigDecimal::add);
        UUID id = UUID.randomUUID();
        Instant holdUntil = status == AppointmentStatus.HELD
                ? clock.instant().plus(Duration.ofMinutes(policy.holdMinutes())) : null;
        jdbc.sql("""
                insert into appointment (id, operating_context_id, tenant_id, branch_id, customer_user_id, status, starts_at,
                                         ends_at, total_price, currency, hold_expires_at, notes, rescheduled_from_id, created_by)
                values (:id, :ctx, :tenant, :branch, :customer, :status, :s, :e, :total, :cur, :hold, :notes, :from, :by)
                """)
                .param("id", id).param("ctx", target.contextId()).param("tenant", target.tenantId())
                .param("branch", target.branchId()).param("customer", customer).param("status", status.name())
                .param("s", utc(items.getFirst().serviceStart())).param("e", utc(items.getLast().serviceEnd()))
                .param("total", total).param("cur", currency).param("hold", holdUntil == null ? null : utc(holdUntil))
                .param("notes", notes == null || notes.isBlank() ? null : notes.trim()).param("from", rescheduledFrom)
                .param("by", actor).update();
        int seq = 1;
        for (PlannedItem p : items) {
            insertItem(id, target.contextId(), seq++, p, offer.professionalUserId(), mode, reason);
        }
        history(id, target.contextId(), null, status, actor, rescheduledFrom == null ? null : "Reprogramada");
        Map<String, Object> state = new HashMap<>();
        state.put("status", status.name());
        state.put("startsAt", start.toString());
        state.put("professionalUserId", offer.professionalUserId().toString());
        state.put("assignmentMode", mode);
        audit.record(new Entry(actor, "APPOINTMENT_CREATED", "appointment", id, target.tenantId(), target.contextId(),
                Outcome.SUCCESS, null, state));
        if (status == AppointmentStatus.CONFIRMED) {
            outbox(id, target.tenantId(), "APPOINTMENT_CONFIRMED", Map.of("appointmentId", id.toString()));
            warnOverlaps(id, target.tenantId(), customer, items.getFirst().serviceStart(), items.getLast().serviceEnd(),
                    rescheduledFrom);
        }
        return id;
    }

    private void insertItem(UUID appointmentId, UUID contextId, int seq, PlannedItem p, UUID professional, String mode,
            String reason) {
        try {
            jdbc.sql("""
                    insert into appointment_item (id, appointment_id, operating_context_id, sequence, service_id,
                        independent_service_id, service_name, professional_user_id, period, service_starts_at,
                        service_ends_at, duration_minutes, price, currency, assignment_mode, assignment_reason)
                    values (:id, :a, :ctx, :seq, :svc, :isvc, :name, :pro, tstzrange(:ws, :we, '[)'), :ss, :se, :dur,
                            :price, :cur, :mode, :reason)
                    """)
                    .param("id", UUID.randomUUID()).param("a", appointmentId).param("ctx", contextId).param("seq", seq)
                    .param("svc", p.step().independent() ? null : p.step().serviceId())
                    .param("isvc", p.step().independent() ? p.step().serviceId() : null)
                    .param("name", p.step().name()).param("pro", professional)
                    .param("ws", utc(p.windowStart())).param("we", utc(p.windowEnd()))
                    .param("ss", utc(p.serviceStart())).param("se", utc(p.serviceEnd()))
                    .param("dur", p.step().durationMinutes()).param("price", p.step().price())
                    .param("cur", p.step().currency()).param("mode", mode).param("reason", reason)
                    .update();
        } catch (DataAccessException e) {
            throw slotTakenIfExclusion(e);
        }
    }

    // =============== Ciclo de vida ===============

    @Transactional
    public AppointmentView confirm(UUID actor, UUID id) {
        Row row = reader.row(id);
        if (!row.customerId().equals(actor)) {
            throw deny(actor, row);
        }
        if (row.status() == AppointmentStatus.HELD && row.holdExpiresAt() != null
                && !row.holdExpiresAt().isAfter(clock.instant())) {
            throw new ApiException(HttpStatus.CONFLICT, "HOLD_EXPIRED", "La retencion vencio. Elige de nuevo un horario.");
        }
        transition(row, AppointmentStatus.CONFIRMED, actor, null);
        outbox(id, row.tenantId(), "APPOINTMENT_CONFIRMED", Map.of("appointmentId", id.toString()));
        warnOverlaps(id, row.tenantId(), row.customerId(), row.startsAt(), row.endsAt(), null);
        return view(actor, row);
    }

    /** Cliente: dentro del limite de la politica. Sede (o duenno del espacio independiente): siempre, con motivo. */
    @Transactional
    public AppointmentView cancel(UUID actor, UUID id, String reason) {
        Row row = reader.row(id);
        AppointmentStatus target;
        if (row.customerId().equals(actor)) {
            if (row.status() != AppointmentStatus.HELD) {
                checkCutoff(row);
            }
            target = AppointmentStatus.CANCELLED_BY_CUSTOMER;
        } else if (canManage(actor, row)) {
            target = row.independent() ? AppointmentStatus.CANCELLED_BY_PROFESSIONAL
                    : AppointmentStatus.CANCELLED_BY_BUSINESS;
        } else {
            throw deny(actor, row);
        }
        transition(row, target, actor, reason);
        outbox(id, row.tenantId(), "APPOINTMENT_CANCELLED", Map.of("appointmentId", id.toString(), "status", target.name()));
        return view(actor, row);
    }

    /** Misma secuencia y mismo profesional a otra hora. La cita original queda RESCHEDULED (no se borra). */
    @Transactional
    public AppointmentView reschedule(UUID actor, UUID id, OffsetDateTime newStart) {
        Row row = reader.row(id);
        boolean isCustomer = row.customerId().equals(actor);
        if (!isCustomer && !canManage(actor, row)) {
            throw deny(actor, row);
        }
        if (row.status() != AppointmentStatus.CONFIRMED) {
            throw invalidTransition(row.status(), AppointmentStatus.RESCHEDULED);
        }
        if (isCustomer) {
            checkCutoff(row);
        }
        List<ItemRow> items = reader.items(List.of(id));
        UUID professional = items.getFirst().professionalUserId();
        List<UUID> serviceIds = items.stream()
                .map(i -> i.serviceId() != null ? i.serviceId() : i.independentServiceId()).toList();
        // Primero se libera la agenda de la cita original para poder moverla a un horario que se cruce con ella.
        transition(row, AppointmentStatus.RESCHEDULED, actor, "Reprogramada");
        holds.expire(row.contextId());
        Target target;
        if (row.independent()) {
            ProfessionalOffer offer = offers.independentOffer(professional, serviceIds)
                    .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "SERVICE_NO_LONGER_OFFERED",
                            "El servicio ya no esta disponible."));
            target = new Target(row.contextId(), null, null, null, row.zone(), true, List.of(offer), modeOf(id));
        } else {
            target = new Target(row.contextId(), row.tenantId(), row.businessId(), row.branchId(), row.zone(), false,
                    offers.branchOffers(row.branchId(), serviceIds, professional), null);
        }
        Policy policy = policies.of(row.contextId());
        Instant start = newStart.toInstant();
        checkTiming(start, policy);
        ProfessionalOffer offer = target.offers().stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_AVAILABLE",
                        "El profesional ya no realiza estos servicios aqui."));
        lockProfessional(offer.professionalUserId());
        if (!fits(target, offer, start)) {
            throw slotNotAvailable();
        }
        UUID newId = insert(actor, row.customerId(), target, offer, start, AppointmentStatus.CONFIRMED,
                items.getFirst().assignmentMode(), items.getFirst().assignmentReason(), null, id, policy);
        // La cita reprogramada conserva la modalidad y la direccion del cliente.
        jdbc.sql("""
                update appointment n set service_mode = o.service_mode, service_address = o.service_address
                from appointment o where o.id = :old and n.id = :new
                """).param("old", id).param("new", newId).update();
        outbox(id, row.tenantId(), "APPOINTMENT_RESCHEDULED", Map.of("appointmentId", id.toString(),
                "newAppointmentId", newId.toString()));
        return reader.view(newId, !isCustomer, policy.cancellationCutoffMinutes());
    }

    /** Operacion de la sede (o del duenno del espacio independiente): llegada, inicio, fin, no-show. */
    @Transactional
    public AppointmentView changeStatus(UUID actor, UUID id, AppointmentStatus target, String reason) {
        Row row = reader.row(id);
        Policy policy = policies.of(row.contextId());
        boolean manager = canManage(actor, row);
        boolean assigned = !manager && reader.isProfessionalOf(id, actor);
        // El profesional asignado marca inicio y fin; el no-show solo si la politica del contexto se lo permite.
        boolean allowed = manager || assigned && (target == AppointmentStatus.IN_PROGRESS
                || target == AppointmentStatus.COMPLETED
                || target == AppointmentStatus.NO_SHOW && policy.professionalCanMarkNoShow());
        if (!allowed) {
            throw deny(actor, row);
        }
        if (!STAFF_TARGETS.contains(target)) {
            throw invalid("INVALID_STATUS", "Estado no permitido en esta operacion.");
        }
        if (target == AppointmentStatus.NO_SHOW
                && clock.instant().isBefore(row.startsAt().plus(Duration.ofMinutes(policy.noShowToleranceMinutes())))) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_SHOW_TOO_EARLY",
                    "Aun no vence la tolerancia de " + policy.noShowToleranceMinutes() + " minutos.");
        }
        transition(row, target, actor, reason);
        if (target == AppointmentStatus.NO_SHOW) {
            releaseRemaining(row, actor);
            outbox(id, row.tenantId(), "APPOINTMENT_NO_SHOW", Map.of("appointmentId", id.toString()));
        }
        return view(actor, row);
    }

    /**
     * Acepta la cita con el codigo de llegada del cliente (ADR-0022): queda en atencion y registrada como validada.
     * Los permisos son los mismos de "Iniciar".
     */
    @Transactional
    public AppointmentView startWithCode(UUID actor, UUID id) {
        changeStatus(actor, id, AppointmentStatus.IN_PROGRESS, "Validada con el codigo del cliente");
        jdbc.sql("update appointment set check_in_method = 'CODE' where id = :id").param("id", id).update();
        return view(actor, reader.row(id));
    }

    /** Reasignacion manual por la sede. Revalida la agenda del nuevo profesional en este contexto. */
    @Transactional
    public AppointmentView reassign(UUID actor, UUID id, UUID itemId, UUID newProfessional) {
        Row row = reader.row(id);
        if (row.independent() || !canManage(actor, row)) {
            throw deny(actor, row);
        }
        if (!Set.of(AppointmentStatus.HELD, AppointmentStatus.CONFIRMED, AppointmentStatus.CHECKED_IN)
                .contains(row.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_REASSIGNABLE", "La cita ya no se puede reasignar.");
        }
        ItemRow item = reader.items(List.of(id)).stream().filter(i -> i.id().equals(itemId)).findFirst()
                .orElseThrow(NotFound::resource);
        if (offers.branchOffers(row.branchId(), List.of(item.serviceId()), newProfessional).isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "PROFESSIONAL_NOT_AVAILABLE",
                    "Ese profesional no realiza este servicio en esta sede.");
        }
        holds.expire(row.contextId());
        TimeWindow window = new TimeWindow(item.windowStart(), item.windowEnd());
        LocalDate date = item.windowStart().atZone(row.zone()).toLocalDate();
        boolean free = agenda.openWindows(row.contextId(), newProfessional, date).stream()
                .anyMatch(w -> w.contains(window));
        if (!free) {
            throw slotNotAvailable();
        }
        try {
            jdbc.sql("""
                    update appointment_item set professional_user_id = :p, assignment_mode = 'STAFF',
                           assignment_reason = 'Reasignada por la sede' where id = :id
                    """).param("p", newProfessional).param("id", itemId).update();
        } catch (DataAccessException e) {
            throw slotTakenIfExclusion(e);
        }
        bumpVersion(row);
        audit.record(new Entry(actor, "APPOINTMENT_REASSIGNED", "appointment", id, row.tenantId(), row.contextId(),
                Outcome.SUCCESS, null, Map.of("itemId", itemId.toString(), "from", item.professionalUserId().toString(),
                "to", newProfessional.toString())));
        outbox(id, row.tenantId(), "APPOINTMENT_REASSIGNED", Map.of("appointmentId", id.toString()));
        return view(actor, row);
    }

    // =============== Lecturas ===============

    @Transactional(readOnly = true)
    public AppointmentView get(UUID actor, UUID id) {
        Row row = reader.row(id);
        if (!row.customerId().equals(actor) && !canRead(actor, row)) {
            throw deny(actor, row);
        }
        return view(actor, row);
    }

    @Transactional(readOnly = true)
    public List<AppointmentView> mine(UUID actor) {
        return reader.views(reader.idsForCustomer(actor), false, Policy.DEFAULT.cancellationCutoffMinutes()).stream()
                .map(v -> withCutoff(v, policies.of(v.contextId()))).toList();
    }

    @Transactional(readOnly = true)
    public List<AppointmentView> forBranch(UUID actor, UUID branchId, LocalDate date) {
        record B(UUID ctx, UUID tenant, UUID business, String tz) {
        }
        B b = jdbc.sql("""
                select c.id, br.tenant_id, br.business_id, c.timezone from branch br
                join operating_context c on c.branch_id = br.id and c.type = 'BUSINESS_BRANCH' where br.id = :b
                """).param("b", branchId)
                .query((rs, i) -> new B(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getString(4)))
                .optional().orElseThrow(NotFound::resource);
        access.require(actor, Permission.SCHEDULE_READ, ResourceScope.branch(b.tenant(), b.business(), branchId),
                "branch", branchId);
        return reader.views(reader.idsForContextOn(b.ctx(), date, ZoneId.of(b.tz())), true,
                policies.of(b.ctx()).cancellationCutoffMinutes());
    }

    @Transactional(readOnly = true)
    public List<AppointmentView> forIndependent(UUID owner, LocalDate date) {
        record C(UUID id, String tz) {
        }
        C c = jdbc.sql("select id, timezone from operating_context where type = 'INDEPENDENT' and owner_user_id = :u")
                .param("u", owner).query((rs, i) -> new C(rs.getObject(1, UUID.class), rs.getString(2))).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "INDEPENDENT_WORKSPACE_REQUIRED",
                        "Primero crea tu espacio independiente."));
        return reader.views(reader.idsForContextOn(c.id(), date, ZoneId.of(c.tz())), true,
                policies.of(c.id()).cancellationCutoffMinutes());
    }

    // =============== Helpers ===============

    /** El correo del cliente solo se muestra a quien opera o atiende la cita, nunca a terceros. */
    private AppointmentView view(UUID actor, Row row) {
        boolean staff = !row.customerId().equals(actor) && canRead(actor, row);
        return reader.view(row.id(), staff, policies.of(row.contextId()).cancellationCutoffMinutes());
    }

    private static AppointmentView withCutoff(AppointmentView v, Policy p) {
        return new AppointmentView(v.id(), v.status(), v.contextId(), v.contextType(), v.contextName(), v.branchId(),
                v.timezone(), v.startsAt(), v.endsAt(), v.totalPrice(), v.currency(), v.holdExpiresAt(),
                v.startsAt().minusMinutes(p.cancellationCutoffMinutes()), v.notes(), v.rescheduledFromId(),
                v.customerName(), v.customerEmail(), v.items(), v.serviceMode(), v.serviceAddress(), v.placeAddress(),
                v.checkInCode(), v.checkInMethod());
    }

    private boolean canManage(UUID actor, Row row) {
        if (row.independent()) {
            return row.ownerUserId().equals(actor);
        }
        return access.can(actor, Permission.SCHEDULE_MANAGE,
                ResourceScope.branch(row.tenantId(), row.businessId(), row.branchId()));
    }

    /** Personal de la sede, duenno del espacio independiente o profesional asignado a la cita. */
    private boolean canRead(UUID actor, Row row) {
        if (canManage(actor, row) || reader.isProfessionalOf(row.id(), actor)) {
            return true;
        }
        return !row.independent() && access.can(actor, Permission.SCHEDULE_READ,
                ResourceScope.branch(row.tenantId(), row.businessId(), row.branchId()));
    }

    private void checkCutoff(Row row) {
        Policy p = policies.of(row.contextId());
        if (clock.instant().isAfter(row.startsAt().minus(Duration.ofMinutes(p.cancellationCutoffMinutes())))) {
            throw new ApiException(HttpStatus.CONFLICT, "CANCELLATION_WINDOW_CLOSED",
                    "Ya paso el limite para cancelar o reprogramar en linea. Contacta a la sede.");
        }
    }

    private void transition(Row row, AppointmentStatus target, UUID actor, String reason) {
        if (!row.status().canMoveTo(target)) {
            throw invalidTransition(row.status(), target);
        }
        int n = jdbc.sql("""
                update appointment set status = :s, hold_expires_at = null, updated_at = now(), version = version + 1
                where id = :id and version = :v
                """).param("s", target.name()).param("id", row.id()).param("v", row.version()).update();
        if (n == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", "La cita cambio mientras tanto. Recarga.");
        }
        // Tiempos reales de atencion (ADR-0022): base de las metricas del profesional y del negocio.
        if (target == AppointmentStatus.IN_PROGRESS) {
            jdbc.sql("""
                    update appointment set service_started_at = coalesce(service_started_at, :now),
                           check_in_method = coalesce(check_in_method, 'MANUAL') where id = :id
                    """).param("now", utc(clock.instant())).param("id", row.id()).update();
        } else if (target == AppointmentStatus.COMPLETED) {
            jdbc.sql("update appointment set service_finished_at = :now where id = :id")
                    .param("now", utc(clock.instant())).param("id", row.id()).update();
        }
        if (!target.occupiesSchedule()) {
            jdbc.sql("update appointment_item set occupies = false where appointment_id = :id").param("id", row.id())
                    .update();
            releaseAll(row, reader.items(List.of(row.id())), target.name());
        }
        history(row.id(), row.contextId(), row.status(), target, actor, reason);
        Map<String, Object> state = new HashMap<>();
        state.put("from", row.status().name());
        state.put("to", target.name());
        state.put("reason", reason);
        audit.record(new Entry(actor, "APPOINTMENT_STATUS_CHANGED", "appointment", row.id(), row.tenantId(),
                row.contextId(), Outcome.SUCCESS, reason, state));
    }

    /**
     * No-show con liberacion parcial: la cita y su historial se conservan; solo se libera el tiempo que aun se puede
     * aprovechar (desde ahora, redondeado a 5 min, hasta el fin del bloque). Lo ya transcurrido sigue ocupado.
     */
    private void releaseRemaining(Row row, UUID actor) {
        Instant now = clock.instant();
        long epochMin = (now.getEpochSecond() + 299) / 300 * 300;
        Instant from = Instant.ofEpochSecond(epochMin);
        List<ItemRow> items = reader.items(List.of(row.id()));
        Instant to = items.getLast().windowEnd();
        if (!from.isBefore(to)) {
            return;
        }
        jdbc.sql("""
                update appointment_item set occupies = false where appointment_id = :id and lower(period) >= :from
                """).param("id", row.id()).param("from", utc(from)).update();
        jdbc.sql("""
                update appointment_item set period = tstzrange(lower(period), :from, '[)')
                where appointment_id = :id and occupies and lower(period) < :from and upper(period) > :from
                """).param("id", row.id()).param("from", utc(from)).update();
        long minutes = Duration.between(from, to).toMinutes();
        history(row.id(), row.contextId(), AppointmentStatus.NO_SHOW, AppointmentStatus.NO_SHOW, actor,
                "Liberacion parcial: " + minutes + " min desde " + OffsetDateTime.ofInstant(from, row.zone()).toLocalTime());
        for (UUID pro : items.stream().map(ItemRow::professionalUserId).distinct().toList()) {
            events.publishEvent(new TimeReleased(row.contextId(), pro, from, to, "NO_SHOW", row.id()));
        }
    }

    /** Al cancelar o reprogramar se libera todo el bloque que aun no paso. */
    private void releaseAll(Row row, List<ItemRow> items, String cause) {
        Instant now = clock.instant();
        for (ItemRow i : items) {
            Instant from = i.windowStart().isAfter(now) ? i.windowStart() : now;
            if (from.isBefore(i.windowEnd())) {
                events.publishEvent(new TimeReleased(row.contextId(), i.professionalUserId(), from, i.windowEnd(), cause,
                        row.id()));
            }
        }
    }

    private void bumpVersion(Row row) {
        int n = jdbc.sql("update appointment set updated_at = now(), version = version + 1 where id = :id and version = :v")
                .param("id", row.id()).param("v", row.version()).update();
        if (n == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", "La cita cambio mientras tanto. Recarga.");
        }
    }

    private void history(UUID id, UUID ctx, AppointmentStatus from, AppointmentStatus to, UUID actor, String reason) {
        jdbc.sql("""
                insert into appointment_status_history (appointment_id, operating_context_id, from_status, to_status,
                                                        actor_user_id, reason)
                values (:a, :ctx, :f, :t, :actor, :reason)
                """)
                .param("a", id).param("ctx", ctx).param("f", from == null ? null : from.name()).param("t", to.name())
                .param("actor", actor).param("reason", reason).update();
    }

    /** Evento para notificaciones (las envia el worker de outbox en la Fase 8). */
    /**
     * Si la cita confirmada se cruza con otra cita o turno del mismo cliente (en cualquier negocio o profesional), le
     * deja un aviso. Solo avisa: no bloquea ni cancela nada (la reconfirmación la pide la web o la app antes de reservar).
     */
    private void warnOverlaps(UUID id, UUID tenantId, UUID customer, Instant start, Instant end, UUID rescheduledFrom) {
        List<CustomerOverlaps.Overlap> found = overlaps.between(customer, start, end, id, null).stream()
                .filter(o -> rescheduledFrom == null || !o.id().equals(rescheduledFrom)).toList();
        if (!found.isEmpty()) {
            outbox(id, tenantId, "APPOINTMENT_OVERLAP_BOOKED",
                    Map.of("appointmentId", id.toString(), "others", CustomerOverlaps.encode(found)));
        }
    }

    private void outbox(UUID appointmentId, UUID tenantId, String type, Map<String, String> payload) {
        jdbc.sql("""
                insert into outbox_event (aggregate_type, aggregate_id, event_type, payload, dedup_key, tenant_id)
                values ('appointment', :id, :type, cast(:payload as jsonb), :dedup, :tenant)
                """)
                .param("id", appointmentId.toString()).param("type", type)
                .param("payload", json.writeValueAsString(payload))
                .param("dedup", type + ":" + appointmentId + ":" + UUID.randomUUID()).param("tenant", tenantId)
                .update();
    }

    private ApiException deny(UUID actor, Row row) {
        audit.recordIndependent(new Entry(actor, "ACCESS_DENIED:APPOINTMENT", "appointment", row.id(), row.tenantId(),
                null, Outcome.DENIED, null, null));
        return NotFound.resource();
    }

    private static ApiException invalidTransition(AppointmentStatus from, AppointmentStatus to) {
        return new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION",
                "No se puede pasar de " + from + " a " + to + ".");
    }

    private static ApiException slotNotAvailable() {
        return new ApiException(HttpStatus.CONFLICT, "SLOT_NOT_AVAILABLE", "Ese horario ya no esta disponible.");
    }

    private static RuntimeException slotTakenIfExclusion(DataAccessException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && "23P01".equals(sql.getSQLState())) {
                return new ApiException(HttpStatus.CONFLICT, "SLOT_TAKEN", "Otra persona acaba de tomar ese horario.");
            }
        }
        return e;
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
