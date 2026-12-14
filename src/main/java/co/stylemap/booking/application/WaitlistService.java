package co.stylemap.booking.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.booking.application.AppointmentReader.ItemRow;
import co.stylemap.catalog.application.OfferQueries;
import co.stylemap.catalog.application.OfferQueries.ProfessionalOffer;
import co.stylemap.scheduling.application.AgendaService;
import co.stylemap.scheduling.application.TimeReleased;
import co.stylemap.scheduling.domain.TimeWindow;
import co.stylemap.scheduling.domain.Timeline;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Lista de espera y aprovechamiento del tiempo liberado (ADR-0013). Cuando se libera tiempo en un contexto:
 * <ol>
 *   <li>se ofrece adelantar la siguiente cita del mismo profesional si su bloque completo cabe;</li>
 *   <li>si no, se avisa a la primera persona de la lista de espera a la que le sirve ese hueco.</li>
 * </ol>
 * Nunca se mueve una cita sin que el cliente lo pida: solo se notifica (outbox). Todo se calcula despues del
 * commit, con la agenda real del contexto.
 */
@Service
public class WaitlistService {

    public record JoinWaitlist(UUID branchId, UUID serviceId, LocalDate date, LocalTime fromTime, LocalTime toTime) {
    }

    public record WaitlistView(UUID id, UUID branchId, String contextName, UUID serviceId, String serviceName,
            LocalDate date, LocalTime fromTime, LocalTime toTime, String status, OffsetDateTime offeredStart,
            String offeredProfessionalName, String customerName) {
    }

    private static final Logger log = LoggerFactory.getLogger(WaitlistService.class);
    private static final int STEP_MINUTES = 15;

    private final JdbcClient jdbc;
    private final AppointmentReader reader;
    private final OfferQueries offers;
    private final AgendaService agenda;
    private final AccessPolicy access;
    private final AuditService audit;
    private final JsonMapper json;
    private final Clock clock;

    public WaitlistService(JdbcClient jdbc, AppointmentReader reader, OfferQueries offers, AgendaService agenda,
            AccessPolicy access, AuditService audit, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.reader = reader;
        this.offers = offers;
        this.agenda = agenda;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    // =============== Cliente ===============

    @Transactional
    public WaitlistView join(UUID actor, JoinWaitlist cmd) {
        record B(UUID ctx, UUID tenant, String tz) {
        }
        B b = jdbc.sql("""
                select c.id, br.tenant_id, c.timezone from branch br
                join operating_context c on c.branch_id = br.id and c.type = 'BUSINESS_BRANCH'
                where br.id = :b and br.status = 'ACTIVE' and br.appointments_enabled and br.online_booking_enabled
                """).param("b", cmd.branchId())
                .query((rs, i) -> new B(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)))
                .optional().orElseThrow(NotFound::resource);
        if (!offers.allOfferedInBranch(cmd.branchId(), List.of(cmd.serviceId()))) {
            throw NotFound.resource();
        }
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(b.tz())));
        if (cmd.date().isBefore(today) || cmd.date().isAfter(today.plusDays(90))) {
            throw invalid("INVALID_DATE", "La fecha debe estar entre hoy y los proximos 90 dias.");
        }
        if (!cmd.fromTime().isBefore(cmd.toTime())) {
            throw invalid("INVALID_RANGE", "La hora inicial debe ser anterior a la final.");
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    insert into waitlist_entry (id, operating_context_id, tenant_id, branch_id, customer_user_id, service_id,
                                                service_date, from_time, to_time)
                    values (:id, :ctx, :tenant, :branch, :customer, :svc, :d, :f, :t)
                    """)
                    .param("id", id).param("ctx", b.ctx()).param("tenant", b.tenant()).param("branch", cmd.branchId())
                    .param("customer", actor).param("svc", cmd.serviceId()).param("d", cmd.date())
                    .param("f", cmd.fromTime()).param("t", cmd.toTime()).update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ON_WAITLIST",
                    "Ya estas en la lista de espera de este servicio para ese dia.");
        }
        audit.record(new Entry(actor, "WAITLIST_JOINED", "waitlist_entry", id, b.tenant(), b.ctx(), Outcome.SUCCESS, null,
                Map.of("date", cmd.date().toString())));
        return views("e.id = :x", id, null, false).getFirst();
    }

    @Transactional(readOnly = true)
    public List<WaitlistView> mine(UUID actor) {
        return views("e.customer_user_id = :x", actor, null, false);
    }

    @Transactional
    public void cancel(UUID actor, UUID id) {
        int n = jdbc.sql("""
                update waitlist_entry set status = 'CANCELLED'
                where id = :id and customer_user_id = :u and status in ('ACTIVE', 'NOTIFIED')
                """).param("id", id).param("u", actor).update();
        if (n == 0) {
            throw NotFound.resource();
        }
    }

    // =============== Sede ===============

    @Transactional(readOnly = true)
    public List<WaitlistView> forBranch(UUID actor, UUID branchId, LocalDate date) {
        record B(UUID ctx, UUID tenant, UUID business) {
        }
        B b = jdbc.sql("""
                select c.id, br.tenant_id, br.business_id from branch br
                join operating_context c on c.branch_id = br.id and c.type = 'BUSINESS_BRANCH' where br.id = :b
                """).param("b", branchId)
                .query((rs, i) -> new B(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)))
                .optional().orElseThrow(NotFound::resource);
        access.require(actor, Permission.SCHEDULE_READ, ResourceScope.branch(b.tenant(), b.business(), branchId),
                "branch", branchId);
        return views("e.operating_context_id = :x and e.service_date = :d", b.ctx(), date, true);
    }

    // =============== Tiempo liberado ===============

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onTimeReleased(TimeReleased e) {
        try {
            if (!offerAdvance(e)) {
                offerToWaitlist(e);
            }
        } catch (RuntimeException ex) {
            // Un aviso fallido nunca debe afectar la operacion que libero el tiempo (ya confirmada).
            log.warn("No se pudo procesar tiempo liberado en {}: {}", e.contextId(), ex.getMessage());
        }
    }

    /** Ofrece adelantar la siguiente cita confirmada del profesional si TODO su bloque cabe desde el inicio liberado. */
    private boolean offerAdvance(TimeReleased e) {
        ZoneId zone = zoneOf(e.contextId());
        LocalDate date = e.from().atZone(zone).toLocalDate();
        Instant dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant();
        Optional<UUID> next = jdbc.sql("""
                select a.id from appointment a join appointment_item i on i.appointment_id = a.id
                where a.operating_context_id = :ctx and a.status = 'CONFIRMED' and i.professional_user_id = :p
                  and i.occupies and lower(i.period) >= :from and lower(i.period) < :end
                order by lower(i.period) limit 1
                """)
                .param("ctx", e.contextId()).param("p", e.professionalUserId()).param("from", utc(e.from()))
                .param("end", utc(dayEnd)).query(UUID.class).optional();
        if (next.isEmpty()) {
            return false;
        }
        List<ItemRow> items = reader.items(List.of(next.get()));
        Instant blockStart = items.getFirst().windowStart();
        Instant blockEnd = items.getLast().windowEnd();
        Duration block = Duration.between(blockStart, blockEnd);
        Optional<TimeWindow> window = agenda.openWindows(e.contextId(), e.professionalUserId(), date).stream()
                .filter(w -> !w.start().isAfter(e.from()) && w.end().isAfter(e.from())).findFirst();
        if (window.isEmpty()) {
            return false;
        }
        // Si el hueco termina justo donde empieza esa cita, al moverla tambien se libera su propio bloque.
        Instant usableEnd = window.get().end().equals(blockStart) ? blockEnd : window.get().end();
        Instant proposedBlockStart = window.get().start().isAfter(e.from()) ? window.get().start() : e.from();
        if (!proposedBlockStart.isBefore(blockStart) || proposedBlockStart.plus(block).isAfter(usableEnd)) {
            return false;
        }
        Instant proposedStart = proposedBlockStart.plus(Duration.between(blockStart, items.getFirst().startsAt()));
        Row a = jdbc.sql("select tenant_id, customer_user_id from appointment where id = :id").param("id", next.get())
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).single();
        outbox("appointment", next.get().toString(), "APPOINTMENT_ADVANCE_OFFERED", a.tenant(),
                "appointment.advance:" + next.get() + ":" + proposedStart,
                Map.of("appointmentId", next.get().toString(), "customerUserId", a.customer().toString(),
                        "proposedStartsAt", OffsetDateTime.ofInstant(proposedStart, zone).toString(),
                        "cause", e.cause()));
        return true;
    }

    private record Row(UUID tenant, UUID customer) {
    }

    /** Avisa a la primera persona en espera (orden de llegada) a la que le sirve el hueco con este profesional. */
    private void offerToWaitlist(TimeReleased e) {
        ZoneId zone = zoneOf(e.contextId());
        LocalDate date = e.from().atZone(zone).toLocalDate();
        record W(UUID id, UUID tenant, UUID branch, UUID customer, UUID service, LocalTime from, LocalTime to) {
        }
        List<W> waiting = jdbc.sql("""
                select id, tenant_id, branch_id, customer_user_id, service_id, from_time, to_time from waitlist_entry
                where operating_context_id = :ctx and service_date = :d and status = 'ACTIVE'
                order by created_at, id
                """).param("ctx", e.contextId()).param("d", date)
                .query((rs, i) -> new W(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                        rs.getObject(6, LocalTime.class), rs.getObject(7, LocalTime.class)))
                .list();
        if (waiting.isEmpty()) {
            return;
        }
        List<TimeWindow> open = agenda.openWindows(e.contextId(), e.professionalUserId(), date).stream()
                .filter(w -> w.overlaps(new TimeWindow(e.from(), e.to()))).toList();
        Instant notBefore = clock.instant().isAfter(e.from()) ? clock.instant() : e.from();
        for (W w : waiting) {
            List<ProfessionalOffer> offer = offers.branchOffers(w.branch(), List.of(w.service()), e.professionalUserId());
            if (offer.isEmpty()) {
                continue;
            }
            var step = offer.getFirst().steps().getFirst();
            Instant from = date.atTime(w.from()).atZone(zone).toInstant();
            Instant to = date.atTime(w.to()).atZone(zone).toInstant();
            Optional<Instant> start = Timeline.slots(open, step.durationMinutes(), step.bufferBeforeMin(),
                            step.bufferAfterMin(), STEP_MINUTES, notBefore).stream()
                    .filter(s -> !s.isBefore(from) && s.isBefore(to)).findFirst();
            if (start.isEmpty()) {
                continue;
            }
            int n = jdbc.sql("""
                    update waitlist_entry set status = 'NOTIFIED', notified_at = now(), offered_start = :s,
                           offered_professional_user_id = :p
                    where id = :id and status = 'ACTIVE'
                    """).param("s", utc(start.get())).param("p", e.professionalUserId()).param("id", w.id()).update();
            if (n == 1) {
                outbox("waitlist_entry", w.id().toString(), "WAITLIST_SLOT_AVAILABLE", w.tenant(),
                        "waitlist.offer:" + w.id(),
                        Map.of("waitlistEntryId", w.id().toString(), "customerUserId", w.customer().toString(),
                                "proposedStartsAt", OffsetDateTime.ofInstant(start.get(), zone).toString()));
                return;
            }
        }
    }

    // =============== Helpers ===============

    private List<WaitlistView> views(String where, UUID param, LocalDate date, boolean withCustomer) {
        return jdbc.sql("""
                select e.id, e.branch_id, c.display_name, e.service_id, s.name, e.service_date, e.from_time, e.to_time,
                       e.status, e.offered_start, coalesce(pp.display_name, op.full_name), cu.full_name, c.timezone
                from waitlist_entry e
                join operating_context c on c.id = e.operating_context_id
                join service s on s.id = e.service_id
                join user_profile cu on cu.user_id = e.customer_user_id
                left join user_profile op on op.user_id = e.offered_professional_user_id
                left join professional_profile pp on pp.user_id = e.offered_professional_user_id
                where\s""" + where + " order by e.service_date, e.created_at")
                .param("x", param).param("d", date)
                .query((rs, i) -> {
                    OffsetDateTime offered = rs.getObject(10, OffsetDateTime.class);
                    ZoneId zone = ZoneId.of(rs.getString(13));
                    return new WaitlistView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                            rs.getObject(4, UUID.class), rs.getString(5), rs.getObject(6, LocalDate.class),
                            rs.getObject(7, LocalTime.class), rs.getObject(8, LocalTime.class), rs.getString(9),
                            offered == null ? null : offered.atZoneSameInstant(zone).toOffsetDateTime(),
                            rs.getString(11), withCustomer ? rs.getString(12) : null);
                })
                .list();
    }

    private ZoneId zoneOf(UUID contextId) {
        return ZoneId.of(jdbc.sql("select timezone from operating_context where id = :id").param("id", contextId)
                .query(String.class).single());
    }

    private void outbox(String aggregateType, String aggregateId, String type, UUID tenantId, String dedup,
            Map<String, String> payload) {
        jdbc.sql("""
                insert into outbox_event (aggregate_type, aggregate_id, event_type, payload, dedup_key, tenant_id)
                values (:at, :id, :type, cast(:payload as jsonb), :dedup, :tenant)
                on conflict (dedup_key) do nothing
                """)
                .param("at", aggregateType).param("id", aggregateId).param("type", type)
                .param("payload", json.writeValueAsString(payload)).param("dedup", dedup).param("tenant", tenantId)
                .update();
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
