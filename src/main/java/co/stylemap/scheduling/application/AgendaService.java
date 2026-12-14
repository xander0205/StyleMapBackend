package co.stylemap.scheduling.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.catalog.application.OfferQueries;
import co.stylemap.catalog.application.OfferQueries.ProfessionalOffer;
import co.stylemap.scheduling.application.ScheduleQueries.Ctx;
import co.stylemap.scheduling.application.ScheduleQueries.IntervalRow;
import co.stylemap.scheduling.application.ScheduleQueries.RecurringRow;
import co.stylemap.scheduling.domain.ScheduleKind;
import co.stylemap.scheduling.domain.TimeWindow;
import co.stylemap.scheduling.domain.Timeline;
import co.stylemap.shared.web.NotFound;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Lecturas derivadas de la agenda:
 * <ul>
 *   <li>Vista consolidada PRIVADA del profesional: recorre sus contextos uno por uno; solo el propio profesional
 *       la obtiene (no hay endpoint para que un negocio la pida). Las advertencias de cruce entre contextos son
 *       informativas, nunca bloquean y nunca se comparten.</li>
 *   <li>Franjas publicas: se calculan dentro de UN contexto. En una sede = (disponibilidad publicada ∩ jornada)
 *       − bloqueos − ausencias − cierres. En el espacio independiente = disponibilidad publicada − bloqueos −
 *       ausencias. Nada de otro contexto interviene.</li>
 * </ul>
 * Las reservas aun no restan franjas: llegan en la Fase 5. La busqueda nunca garantiza el cupo.
 */
@Service
public class AgendaService {

    /** sourceId: la cita o el turno de fila (solo en APPOINTMENT y QUEUE_TICKET), para abrir su detalle. */
    public record AgendaEntry(UUID contextId, String contextType, String contextName, String kind, OffsetDateTime startsAt,
            OffsetDateTime endsAt, String reason, UUID sourceId) {
    }

    /** Entrada del calendario de UNA sede: de un profesional de la sede, o de toda la sede (cierres: sin profesional). */
    public record BranchAgendaEntry(UUID professionalUserId, String professionalName, String kind, OffsetDateTime startsAt,
            OffsetDateTime endsAt, String reason, UUID sourceId) {
    }

    public record BranchProfessional(UUID userId, String name) {
    }

    public record BranchAgendaView(UUID branchId, String branchName, LocalDate from, LocalDate to,
            List<BranchProfessional> professionals, List<BranchAgendaEntry> entries, String notice) {
    }

    public record CrossContextOverlap(String firstContext, String secondContext, OffsetDateTime startsAt,
            OffsetDateTime endsAt) {
    }

    public record AgendaView(LocalDate from, LocalDate to, List<AgendaEntry> entries, List<CrossContextOverlap> warnings,
            String notice) {
    }

    public record ProfessionalSlots(UUID professionalUserId, String displayName, int durationMinutes,
            List<OffsetDateTime> slots) {
    }

    public record Availability(LocalDate date, String timezone, List<ProfessionalSlots> professionals, String notice) {
    }

    public record CalendarDay(LocalDate date, int slotCount, OffsetDateTime firstSlot) {
    }

    /** Una agenda del profesional donde el cliente puede reservar: su espacio independiente o una sede donde trabaja. */
    public record AgendaOption(String type, UUID branchId, String businessName, String name, String city,
            boolean appointments, boolean queue, List<String> serviceModes, String homeServiceArea) {
    }

    public record ProfessionalAgendas(UUID professionalUserId, String displayName, List<AgendaOption> agendas) {
    }

    public record HourRange(String from, String to) {
    }

    public record WeekdayHours(int weekday, List<HourRange> ranges) {
    }

    public record ProfessionalHours(UUID professionalUserId, String displayName, List<WeekdayHours> week) {
    }

    /** Horario publicado de la sede: union de lo que atienden sus profesionales, y el de cada uno. */
    public record BranchHours(UUID branchId, String timezone, List<WeekdayHours> branch, List<ProfessionalHours> professionals,
            String notice) {
    }

    static final int MAX_CALENDAR_DAYS = 42;
    static final int SLOT_STEP_MINUTES = 15;
    static final int MAX_DAYS_AHEAD = 90;
    private static final String PRIVATE_NOTICE = "Vista privada: solo tu la ves. Los cruces entre contextos son una "
            + "advertencia y no bloquean nada; ningun negocio conoce tu agenda en otros contextos.";
    private static final String SLOTS_NOTICE = "Franjas orientativas: el cupo se confirma al reservar.";

    private final JdbcClient jdbc;
    private final ScheduleQueries queries;
    private final OfferQueries offers;
    private final List<BookedTime> bookedSources;
    private final Clock clock;
    private final AccessPolicy access;

    public AgendaService(JdbcClient jdbc, ScheduleQueries queries, OfferQueries offers, List<BookedTime> bookedSources,
            Clock clock, AccessPolicy access) {
        this.access = access;
        this.jdbc = jdbc;
        this.queries = queries;
        this.offers = offers;
        this.bookedSources = bookedSources;
        this.clock = clock;
    }

    // ---------------- Vista consolidada privada ----------------

    @Transactional(readOnly = true)
    public AgendaView myAgenda(UUID me, LocalDate from, LocalDate to) {
        ScheduleService.checkRange(from, to);
        List<Ctx> contexts = new ArrayList<>(queries.activeBusinessContextsOf(me));
        queries.findIndependentContextOf(me).ifPresent(contexts::add);
        List<AgendaEntry> entries = new ArrayList<>();
        List<List<TimeWindow>> committed = new ArrayList<>();
        for (Ctx ctx : contexts) {
            List<TimeWindow> ctxCommitted = new ArrayList<>();
            for (ScheduleKind kind : List.of(ScheduleKind.WORK_SHIFT, ScheduleKind.AVAILABILITY_RULE)) {
                if (ctx.independent() && !kind.allowedInIndependent()) {
                    continue;
                }
                List<RecurringRow> rows = queries.recurring(kind, ctx.id(), me, from, to);
                for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                    for (TimeWindow w : project(rows, d, ctx)) {
                        entries.add(entry(ctx, kind.name(), w, null));
                        // Tiempo comprometido: la jornada en sedes; la disponibilidad publicada en el espacio propio.
                        if (kind == ScheduleKind.WORK_SHIFT || ctx.independent()) {
                            ctxCommitted.add(w);
                        }
                    }
                }
            }
            Instant f = from.atStartOfDay(ctx.zone()).toInstant();
            Instant t = to.plusDays(1).atStartOfDay(ctx.zone()).toInstant();
            for (ScheduleKind kind : List.of(ScheduleKind.AVAILABILITY_EXTRA, ScheduleKind.BLOCK, ScheduleKind.TIME_OFF,
                    ScheduleKind.CLOSURE)) {
                for (IntervalRow r : queries.intervals(kind, ctx.id(), me, f, t)) {
                    TimeWindow w = new TimeWindow(r.start(), r.end());
                    entries.add(entry(ctx, kind.name(), w, r.reason()));
                    if (kind == ScheduleKind.AVAILABILITY_EXTRA && ctx.independent()) {
                        ctxCommitted.add(w);
                    }
                }
            }
            for (BookedTime.BookedItem b : booked(ctx.id(), me, f, t)) {
                TimeWindow w = new TimeWindow(b.start(), b.end());
                entries.add(entry(ctx, b.kind(), w, b.label(), b.sourceId()));
                ctxCommitted.add(w);
            }
            committed.add(Timeline.normalize(ctxCommitted));
        }
        List<CrossContextOverlap> warnings = new ArrayList<>();
        for (int i = 0; i < contexts.size(); i++) {
            for (int j = i + 1; j < contexts.size(); j++) {
                for (TimeWindow w : Timeline.intersect(committed.get(i), committed.get(j))) {
                    warnings.add(new CrossContextOverlap(contexts.get(i).name(), contexts.get(j).name(),
                            OffsetDateTime.ofInstant(w.start(), contexts.get(i).zone()),
                            OffsetDateTime.ofInstant(w.end(), contexts.get(i).zone())));
                }
            }
        }
        entries.sort(Comparator.comparing(AgendaEntry::startsAt).thenComparing(AgendaEntry::contextName));
        warnings.sort(Comparator.comparing(CrossContextOverlap::startsAt));
        return new AgendaView(from, to, entries, warnings, PRIVATE_NOTICE);
    }

    // ---------------- Calendario de la sede (para el negocio) ----------------

    private static final String BRANCH_NOTICE = "Solo lo de esta sede: jornadas, disponibilidad, citas, turnos en atencion, "
            + "bloqueos, ausencias y cierres de sus profesionales. Nada de otros negocios ni de sus espacios independientes.";

    /**
     * Calendario semanal de UNA sede, por profesional activo en ella. Solo datos de este contexto: nunca la agenda del
     * profesional en otros negocios ni en su espacio independiente. Requiere poder leer la agenda de la sede.
     */
    @Transactional(readOnly = true)
    public BranchAgendaView branchAgenda(UUID actor, UUID branchId, LocalDate from, LocalDate to) {
        ScheduleService.checkRange(from, to);
        Ctx ctx = queries.branchContext(branchId);
        access.require(actor, Permission.SCHEDULE_READ, ResourceScope.branch(ctx.tenantId(), ctx.businessId(), branchId),
                "branch", branchId);
        List<BranchProfessional> pros = jdbc.sql("""
                select bp.professional_user_id, coalesce(pp.display_name, up.full_name) from branch_assignment ba
                join business_professional bp on bp.id = ba.business_professional_id
                join user_profile up on up.user_id = bp.professional_user_id
                left join professional_profile pp on pp.user_id = bp.professional_user_id
                where ba.branch_id = :b and ba.active and bp.status = 'ACTIVE'
                order by 2
                """).param("b", branchId)
                .query((rs, i) -> new BranchProfessional(rs.getObject(1, UUID.class), rs.getString(2))).list();
        Instant f = from.atStartOfDay(ctx.zone()).toInstant();
        Instant t = to.plusDays(1).atStartOfDay(ctx.zone()).toInstant();
        List<BranchAgendaEntry> entries = new ArrayList<>();
        for (BranchProfessional p : pros) {
            for (ScheduleKind kind : List.of(ScheduleKind.WORK_SHIFT, ScheduleKind.AVAILABILITY_RULE)) {
                List<RecurringRow> rows = queries.recurring(kind, ctx.id(), p.userId(), from, to);
                for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                    for (TimeWindow w : project(rows, d, ctx)) {
                        entries.add(branchEntry(ctx, p, kind.name(), w, null, null));
                    }
                }
            }
            for (ScheduleKind kind : List.of(ScheduleKind.AVAILABILITY_EXTRA, ScheduleKind.BLOCK, ScheduleKind.TIME_OFF)) {
                for (IntervalRow r : queries.intervals(kind, ctx.id(), p.userId(), f, t)) {
                    entries.add(branchEntry(ctx, p, kind.name(), new TimeWindow(r.start(), r.end()), r.reason(), null));
                }
            }
            for (BookedTime.BookedItem b : booked(ctx.id(), p.userId(), f, t)) {
                entries.add(branchEntry(ctx, p, b.kind(), new TimeWindow(b.start(), b.end()), b.label(), b.sourceId()));
            }
        }
        for (IntervalRow r : queries.intervals(ScheduleKind.CLOSURE, ctx.id(), null, f, t)) {
            entries.add(branchEntry(ctx, null, ScheduleKind.CLOSURE.name(), new TimeWindow(r.start(), r.end()), r.reason(), null));
        }
        entries.sort(Comparator.comparing(BranchAgendaEntry::startsAt));
        return new BranchAgendaView(branchId, ctx.name(), from, to, pros, entries, BRANCH_NOTICE);
    }

    private static BranchAgendaEntry branchEntry(Ctx ctx, BranchProfessional p, String kind, TimeWindow w, String reason,
            UUID sourceId) {
        return new BranchAgendaEntry(p == null ? null : p.userId(), p == null ? null : p.name(), kind,
                OffsetDateTime.ofInstant(w.start(), ctx.zone()), OffsetDateTime.ofInstant(w.end(), ctx.zone()), reason, sourceId);
    }

    // ---------------- Franjas publicas por sede ----------------

    /**
     * Franjas para uno o varios servicios en secuencia (mismo profesional, sin huecos). Solo profesionales que
     * realizan TODOS los servicios. La franja es el inicio del primer servicio.
     */
    @Transactional(readOnly = true)
    public Availability branchAvailability(UUID branchId, List<UUID> serviceIds, LocalDate date, UUID onlyProfessional) {
        Boolean bookable = jdbc.sql("""
                select exists(select 1 from branch where id = :b and status = 'ACTIVE' and appointments_enabled
                              and online_booking_enabled)
                """).param("b", branchId).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(bookable) || serviceIds.isEmpty() || !offers.allOfferedInBranch(branchId, serviceIds)) {
            throw NotFound.resource();
        }
        Ctx ctx = queries.branchContext(branchId);
        checkDate(date, ctx);
        List<ProfessionalSlots> out = new ArrayList<>();
        for (ProfessionalOffer p : offers.branchOffers(branchId, serviceIds, onlyProfessional)) {
            out.add(new ProfessionalSlots(p.professionalUserId(), p.displayName(), serviceMinutes(p),
                    slots(openWindows(ctx, p.professionalUserId(), date), p, ctx)));
        }
        return new Availability(date, ctx.zone().getId(), out, SLOTS_NOTICE);
    }

    /**
     * Calendario: para cada dia del rango, cuantas franjas hay y la primera. Asi el cliente ve de un vistazo que dias
     * tienen cupo antes de elegir la hora. Mismo calculo que branchAvailability (no hay logica duplicada).
     */
    @Transactional(readOnly = true)
    public List<CalendarDay> branchCalendar(UUID branchId, List<UUID> serviceIds, LocalDate from, LocalDate to,
            UUID onlyProfessional) {
        Ctx ctx = queries.branchContext(branchId);
        LocalDate today = LocalDate.now(clock.withZone(ctx.zone()));
        LocalDate start = from == null || from.isBefore(today) ? today : from;
        LocalDate last = to == null ? start.plusDays(27) : to;
        if (last.isBefore(start) || start.plusDays(MAX_CALENDAR_DAYS).isBefore(last)) {
            throw ScheduleService.invalid("INVALID_RANGE", "El rango debe tener entre 1 y " + MAX_CALENDAR_DAYS + " dias.");
        }
        if (last.isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            last = today.plusDays(MAX_DAYS_AHEAD);
        }
        List<CalendarDay> out = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(1)) {
            List<OffsetDateTime> all = branchAvailability(branchId, serviceIds, d, onlyProfessional).professionals().stream()
                    .flatMap(p -> p.slots().stream()).distinct().sorted().toList();
            out.add(new CalendarDay(d, all.size(), all.isEmpty() ? null : all.getFirst()));
        }
        return out;
    }

    /**
     * Horario publicado de una sede para la semana que empieza hoy: disponibilidad dentro de la jornada de cada
     * profesional activo. No resta citas: es el horario de atencion, no el cupo.
     */
    @Transactional(readOnly = true)
    public BranchHours branchHours(UUID branchId) {
        Boolean visible = jdbc.sql("select exists(select 1 from branch where id = :b and status = 'ACTIVE')")
                .param("b", branchId).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(visible)) {
            throw NotFound.resource();
        }
        Ctx ctx = queries.branchContext(branchId);
        LocalDate today = LocalDate.now(clock.withZone(ctx.zone()));
        List<ProfessionalHours> pros = new ArrayList<>();
        java.util.Map<Integer, List<TimeWindow>> union = new java.util.TreeMap<>();
        for (var p : jdbc.sql("""
                select distinct bp.professional_user_id as id, coalesce(pp.display_name, u.full_name) as name
                from branch_assignment ba
                join business_professional bp on bp.id = ba.business_professional_id and bp.status = 'ACTIVE'
                join user_profile u on u.user_id = bp.professional_user_id
                left join professional_profile pp on pp.user_id = bp.professional_user_id
                where ba.branch_id = :b and ba.active
                order by name
                """).param("b", branchId).query((rs, i) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("name")}).list()) {
            UUID pro = (UUID) p[0];
            List<WeekdayHours> week = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                LocalDate d = today.plusDays(i);
                List<TimeWindow> w = published(ctx, pro, d);
                if (!w.isEmpty()) {
                    int wd = d.getDayOfWeek().getValue();
                    week.add(new WeekdayHours(wd, ranges(w, ctx)));
                    long shift = 86400L * i;
                    union.computeIfAbsent(wd, k -> new ArrayList<>()).addAll(w.stream()
                            .map(x -> new TimeWindow(x.start().minusSeconds(shift), x.end().minusSeconds(shift))).toList());
                }
            }
            week.sort(java.util.Comparator.comparingInt(WeekdayHours::weekday));
            pros.add(new ProfessionalHours(pro, (String) p[1], week));
        }
        List<WeekdayHours> branch = new ArrayList<>();
        union.forEach((wd, w) -> branch.add(new WeekdayHours(wd, ranges(Timeline.normalize(w), ctx))));
        return new BranchHours(branchId, ctx.zone().getId(), branch, pros,
                "Horario publicado de atencion. Las horas libres reales dependen de las citas ya tomadas.");
    }

    private List<HourRange> ranges(List<TimeWindow> w, Ctx ctx) {
        var fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
        return w.stream().map(x -> new HourRange(fmt.format(x.start().atZone(ctx.zone())), fmt.format(x.end().atZone(ctx.zone()))))
                .toList();
    }

    /** Lo publicado (y en sedes, dentro de la jornada) para un dia; sin restar nada. */
    private List<TimeWindow> published(Ctx ctx, UUID professional, LocalDate date) {
        return published(ctx, professional, date, null);
    }

    private List<TimeWindow> published(Ctx ctx, UUID professional, LocalDate date, String mode) {
        Instant dayStart = date.atStartOfDay(ctx.zone()).toInstant();
        Instant dayEnd = date.plusDays(1).atStartOfDay(ctx.zone()).toInstant();
        List<RecurringRow> rules = queries.recurring(ScheduleKind.AVAILABILITY_RULE, ctx.id(), professional, date, date)
                .stream().filter(r -> mode == null || r.serviceMode() == null || r.serviceMode().equals(mode)).toList();
        List<TimeWindow> published = new ArrayList<>(project(rules, date, ctx));
        published.addAll(windows(queries.intervals(ScheduleKind.AVAILABILITY_EXTRA, ctx.id(), professional, dayStart, dayEnd)));
        List<TimeWindow> open = Timeline.intersect(published, List.of(new TimeWindow(dayStart, dayEnd)));
        if (!ctx.independent()) {
            open = Timeline.intersect(open,
                    project(queries.recurring(ScheduleKind.WORK_SHIFT, ctx.id(), professional, date, date), date, ctx));
        }
        return open;
    }

    // ---------------- Franjas publicas del espacio independiente ----------------

    @Transactional(readOnly = true)
    public Availability independentAvailability(UUID professionalUserId, List<UUID> serviceIds, LocalDate date) {
        return independentAvailability(professionalUserId, serviceIds, date, null);
    }

    /** mode: AT_HOME o AT_PLACE; solo cuentan las franjas de esa modalidad (o las que sirven para ambas). */
    @Transactional(readOnly = true)
    public Availability independentAvailability(UUID professionalUserId, List<UUID> serviceIds, LocalDate date, String mode) {
        Ctx ctx = queries.findIndependentContextOf(professionalUserId).orElseThrow(NotFound::resource);
        ProfessionalOffer p = offers.independentOffer(professionalUserId, serviceIds).orElseThrow(NotFound::resource);
        checkDate(date, ctx);
        return new Availability(date, ctx.zone().getId(),
                List.of(new ProfessionalSlots(p.professionalUserId(), p.displayName(), serviceMinutes(p),
                        slots(openWindows(ctx, professionalUserId, date, normalizeMode(mode)), p, ctx))),
                SLOTS_NOTICE);
    }

    @Transactional(readOnly = true)
    public List<CalendarDay> independentCalendar(UUID professionalUserId, List<UUID> serviceIds, String mode) {
        Ctx ctx = queries.findIndependentContextOf(professionalUserId).orElseThrow(NotFound::resource);
        LocalDate today = LocalDate.now(clock.withZone(ctx.zone()));
        List<CalendarDay> out = new ArrayList<>();
        for (LocalDate d = today; d.isBefore(today.plusDays(28)); d = d.plusDays(1)) {
            List<OffsetDateTime> all = independentAvailability(professionalUserId, serviceIds, d, mode).professionals()
                    .stream().flatMap(p -> p.slots().stream()).sorted().toList();
            out.add(new CalendarDay(d, all.size(), all.isEmpty() ? null : all.getFirst()));
        }
        return out;
    }

    /**
     * Agendas publicas del profesional: su espacio independiente (si tiene disponibilidad publicada) y cada sede donde
     * trabaja con vinculo y asignacion activos. Lo que se reserva en una sede queda a cargo de ese negocio.
     */
    @Transactional(readOnly = true)
    public ProfessionalAgendas professionalAgendas(UUID professionalUserId) {
        String name = jdbc.sql("select display_name from professional_profile where user_id = :u and public_profile_enabled")
                .param("u", professionalUserId).query(String.class).optional().orElseThrow(NotFound::resource);
        List<AgendaOption> out = new ArrayList<>();
        queries.findIndependentContextOf(professionalUserId).ifPresent(ctx -> {
            List<RecurringRow> rules = queries.recurring(ScheduleKind.AVAILABILITY_RULE, ctx.id(), professionalUserId,
                    LocalDate.now(clock.withZone(ctx.zone())), LocalDate.now(clock.withZone(ctx.zone())).plusDays(90));
            boolean services = Boolean.TRUE.equals(jdbc.sql(
                    "select exists(select 1 from independent_service where operating_context_id = :c and active)")
                    .param("c", ctx.id()).query(Boolean.class).single());
            boolean queueOpen = Boolean.TRUE.equals(jdbc.sql(
                    "select exists(select 1 from queue where operating_context_id = :c and status = 'OPEN')")
                    .param("c", ctx.id()).query(Boolean.class).single());
            if (services && (!rules.isEmpty() || queueOpen)) {
                java.util.Set<String> modes = new java.util.TreeSet<>();
                for (RecurringRow r : rules) {
                    if (r.serviceMode() == null) {
                        modes.add("AT_HOME");
                        modes.add("AT_PLACE");
                    } else {
                        modes.add(r.serviceMode());
                    }
                }
                String area = jdbc.sql("select home_service_area from operating_context where id = :c").param("c", ctx.id())
                        .query(String.class).optional().orElse(null);
                out.add(new AgendaOption("INDEPENDENT", null, null, ctx.name(), null, !rules.isEmpty(), queueOpen,
                        List.copyOf(modes), area));
            }
        });
        jdbc.sql("""
                select distinct br.id, b.name, br.name, br.city, br.appointments_enabled and br.online_booking_enabled,
                       br.queue_enabled
                from branch_assignment ba
                join business_professional bp on bp.id = ba.business_professional_id
                join branch br on br.id = ba.branch_id and br.status = 'ACTIVE'
                join business b on b.id = br.business_id
                where ba.active and bp.status = 'ACTIVE' and bp.professional_user_id = :u
                order by b.name, br.name
                """).param("u", professionalUserId)
                .query((rs, i) -> new AgendaOption("BUSINESS_BRANCH", rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getBoolean(5), rs.getBoolean(6), List.of(), null))
                .list().forEach(out::add);
        return new ProfessionalAgendas(professionalUserId, name, out);
    }

    static String normalizeMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return null;
        }
        String m = mode.trim().toUpperCase();
        if (!m.equals("AT_HOME") && !m.equals("AT_PLACE")) {
            throw ScheduleService.invalid("INVALID_SERVICE_MODE", "La modalidad es a domicilio (AT_HOME) o en su lugar (AT_PLACE).");
        }
        return m;
    }

    // ---------------- Calculo ----------------

    /**
     * Ventanas libres de UN profesional en UN contexto para una fecha local: lo publicado (dentro de la jornada en
     * sedes) menos bloqueos, ausencias, cierres y citas que ocupan agenda en ese mismo contexto.
     * Lo usa tambien el modulo de reservas para revalidar dentro de su transaccion.
     */
    @Transactional(readOnly = true)
    public List<TimeWindow> openWindows(UUID contextId, UUID professional, LocalDate date) {
        return openWindows(queries.contextById(contextId), professional, date, null);
    }

    /** Igual, pero solo con las franjas de una modalidad del espacio independiente (null = todas). */
    @Transactional(readOnly = true)
    public List<TimeWindow> openWindows(UUID contextId, UUID professional, LocalDate date, String mode) {
        return openWindows(queries.contextById(contextId), professional, date, normalizeMode(mode));
    }

    private List<TimeWindow> openWindows(Ctx ctx, UUID professional, LocalDate date) {
        return openWindows(ctx, professional, date, null);
    }

    private List<TimeWindow> openWindows(Ctx ctx, UUID professional, LocalDate date, String mode) {
        Instant dayStart = date.atStartOfDay(ctx.zone()).toInstant();
        Instant dayEnd = date.plusDays(1).atStartOfDay(ctx.zone()).toInstant();
        // Una jornada NO es disponibilidad, pero tampoco se publica disponibilidad fuera de la jornada.
        List<TimeWindow> open = published(ctx, professional, date, mode);
        List<TimeWindow> closed = new ArrayList<>();
        closed.addAll(windows(queries.intervals(ScheduleKind.BLOCK, ctx.id(), professional, dayStart, dayEnd)));
        closed.addAll(windows(queries.intervals(ScheduleKind.TIME_OFF, ctx.id(), professional, dayStart, dayEnd)));
        closed.addAll(windows(queries.intervals(ScheduleKind.CLOSURE, ctx.id(), null, dayStart, dayEnd)));
        booked(ctx.id(), professional, dayStart, dayEnd)
                .forEach(b -> closed.add(new TimeWindow(b.start(), b.end())));
        // La persona no puede estar en dos lugares: lo ya reservado en sus OTRAS agendas no se ofrece aqui. Solo se
        // restan citas y turnos (no jornadas, bloqueos ni cierres, que siguen sin sincronizarse entre contextos).
        for (UUID other : otherContextsOf(professional, ctx.id())) {
            booked(other, professional, dayStart, dayEnd).forEach(b -> closed.add(new TimeWindow(b.start(), b.end())));
        }
        return Timeline.subtract(open, closed);
    }

    /** Contextos del profesional distintos de este: su espacio independiente y las sedes donde tiene vinculo. */
    private List<UUID> otherContextsOf(UUID professional, UUID contextId) {
        return jdbc.sql("""
                select c.id from operating_context c where c.type = 'INDEPENDENT' and c.owner_user_id = :u and c.id <> :ctx
                union
                select c.id from operating_context c
                join branch_assignment ba on ba.branch_id = c.branch_id
                join business_professional bp on bp.id = ba.business_professional_id
                where c.type = 'BUSINESS_BRANCH' and bp.professional_user_id = :u and bp.status = 'ACTIVE' and c.id <> :ctx
                """).param("u", professional).param("ctx", contextId).query(UUID.class).list();
    }

    /** Todo el tiempo comprometido (citas y turnos) de UN profesional en UN contexto. */
    public List<BookedTime.BookedItem> booked(UUID contextId, UUID professional, Instant from, Instant to) {
        List<BookedTime.BookedItem> out = new ArrayList<>();
        for (BookedTime source : bookedSources) {
            out.addAll(source.booked(contextId, professional, from, to));
        }
        out.sort(java.util.Comparator.comparing(BookedTime.BookedItem::start));
        return out;
    }

    /** La secuencia completa ocupa un bloque continuo: buffer previo del primero ... buffer posterior del ultimo. */
    private List<OffsetDateTime> slots(List<TimeWindow> open, ProfessionalOffer p, Ctx ctx) {
        int before = p.steps().getFirst().bufferBeforeMin();
        int after = p.steps().getLast().bufferAfterMin();
        // Solo horas que cumplen la antelacion minima de la politica de reserva: el cliente no ve horas que luego
        // el servidor rechazaria con TOO_SOON.
        Instant notBefore = clock.instant().plus(java.time.Duration.ofMinutes(minNoticeMinutes(ctx.id())));
        return Timeline.slots(open, p.totalMinutes() - before - after, before, after, SLOT_STEP_MINUTES, notBefore)
                .stream().map(i -> OffsetDateTime.ofInstant(i, ctx.zone())).toList();
    }

    /**
     * Antelacion minima de la politica de reserva del contexto. Sin politica guardada vale 60, el mismo valor por
     * defecto de BookingPolicyService.
     */
    private int minNoticeMinutes(UUID contextId) {
        return jdbc.sql("select min_notice_minutes from booking_policy where operating_context_id = :ctx")
                .param("ctx", contextId).query(Integer.class).optional().orElse(DEFAULT_MIN_NOTICE_MINUTES);
    }

    static final int DEFAULT_MIN_NOTICE_MINUTES = 60;

    /** Minutos desde el inicio del primer servicio hasta el fin del ultimo (lo que vive el cliente). */
    private static int serviceMinutes(ProfessionalOffer p) {
        return p.totalMinutes() - p.steps().getFirst().bufferBeforeMin() - p.steps().getLast().bufferAfterMin();
    }

    private static List<TimeWindow> project(List<RecurringRow> rows, LocalDate date, Ctx ctx) {
        List<TimeWindow> out = new ArrayList<>();
        for (RecurringRow r : rows) {
            out.addAll(Timeline.project(r.weekday(), r.startMin(), r.endMin(), r.validFrom(), r.validTo(), date, ctx.zone()));
        }
        return out;
    }

    private static List<TimeWindow> windows(List<IntervalRow> rows) {
        return rows.stream().map(r -> new TimeWindow(r.start(), r.end())).toList();
    }

    private static AgendaEntry entry(Ctx ctx, String kind, TimeWindow w, String reason) {
        return entry(ctx, kind, w, reason, null);
    }

    private static AgendaEntry entry(Ctx ctx, String kind, TimeWindow w, String reason, UUID sourceId) {
        return new AgendaEntry(ctx.id(), ctx.type(), ctx.name(), kind, OffsetDateTime.ofInstant(w.start(), ctx.zone()),
                OffsetDateTime.ofInstant(w.end(), ctx.zone()), reason, sourceId);
    }


    private void checkDate(LocalDate date, Ctx ctx) {
        LocalDate today = LocalDate.now(clock.withZone(ctx.zone()));
        if (date == null || date.isBefore(today) || date.isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            throw ScheduleService.invalid("INVALID_DATE", "La fecha debe estar entre hoy y los proximos "
                    + MAX_DAYS_AHEAD + " dias.");
        }
    }
}
