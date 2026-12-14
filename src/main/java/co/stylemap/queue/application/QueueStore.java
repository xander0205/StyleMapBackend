package co.stylemap.queue.application;

import co.stylemap.queue.domain.TicketStatus;
import co.stylemap.shared.web.NotFound;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Acceso a datos de la fila. Toda lectura filtra por la fila (= contexto de UNA sede) o por el propio cliente. */
@Component
class QueueStore {

    /** Fila de una sede con su configuracion y su contexto resuelto desde la BD. */
    record Queue(UUID id, UUID contextId, UUID tenantId, UUID businessId, UUID branchId, String branchName,
            ZoneId zone, boolean branchQueueEnabled, boolean branchActive, String strategy, boolean allowProfessionalChoice,
            String status, int noShowToleranceMinutes, boolean professionalCanMarkNoShow, int approachPositions,
            int etaChangeNotifyMinutes, Map<UUID, String> serviceStrategies, UUID ownerUserId, LocalDate openedOn,
            String placeAddress) {

        /** Fila propia de un profesional independiente (sin sede ni negocio). */
        boolean independent() {
            return branchId == null;
        }

        String strategyFor(List<UUID> serviceIds) {
            // Si algun servicio pide fila por profesional, el turno completo va por profesional.
            for (UUID s : serviceIds) {
                if ("PER_PROFESSIONAL".equals(serviceStrategies.get(s))) {
                    return "PER_PROFESSIONAL";
                }
            }
            boolean anyShared = serviceIds.stream().anyMatch(s -> "SHARED".equals(serviceStrategies.get(s)));
            return anyShared ? "SHARED" : strategy;
        }
    }

    record Ticket(UUID id, UUID queueId, UUID contextId, UUID tenantId, UUID branchId, LocalDate serviceDate, int number,
            UUID customerId, String customerName, String strategy, UUID pinnedProfessional, UUID assignedProfessional,
            String assignmentReason, TicketStatus status, int priority, String priorityReason, int totalMinutes,
            int extraMinutes, Instant joinedAt, Instant calledAt, Instant startedAt, Instant finishedAt, Instant etaAt,
            Instant etaNotifiedAt, boolean approachingNotified, long version, UUID lineId) {
    }

    /** Fila de un grupo de servicios. id null = fila general (servicios sin grupo). */
    record Line(UUID id, String name, int position, List<UUID> serviceIds) {
    }

    record ServiceLine(UUID serviceId, String name, int minutes) {
    }

    private static final String QUEUE_SELECT = """
            select q.id, c.id, q.tenant_id, br.business_id, br.id, coalesce(br.name, c.display_name), c.timezone,
                   coalesce(br.queue_enabled, true), coalesce(br.status = 'ACTIVE', c.status = 'ACTIVE'), q.strategy,
                   q.allow_professional_choice, q.status, q.no_show_tolerance_minutes,
                   q.professional_can_mark_no_show, q.approach_positions, q.eta_change_notify_minutes,
                   case when br.id is null then c.owner_user_id end, q.opened_on,
                   concat_ws(' · ', c.place_address, c.place_reference)
            from queue q join operating_context c on c.id = q.operating_context_id left join branch br on br.id = q.branch_id
            """;

    private static final String TICKET_SELECT = """
            select t.id, t.queue_id, t.operating_context_id, t.tenant_id, t.branch_id, t.service_date, t.number,
                   t.customer_user_id, cu.full_name, t.strategy, t.preferred_professional_user_id,
                   t.assigned_professional_user_id, t.assignment_reason, t.status, t.priority, t.priority_reason,
                   t.total_minutes, t.extra_minutes, t.joined_at, t.called_at, t.started_at, t.finished_at, t.eta_at,
                   t.eta_notified_at, t.approaching_notified, t.version, t.line_id
            from queue_ticket t join user_profile cu on cu.user_id = t.customer_user_id
            """;

    /** Orden de la fila: prioridad legitima, luego llegada, luego numero. */
    static final String QUEUE_ORDER = " order by t.priority desc, t.joined_at, t.number";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    QueueStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Fila de la sede; se crea con valores por defecto la primera vez. 404 si la sede no existe. */
    Queue forBranch(UUID branchId) {
        Boolean exists = jdbc.sql("select exists(select 1 from queue where branch_id = :b)").param("b", branchId)
                .query(Boolean.class).single();
        if (!Boolean.TRUE.equals(exists)) {
            jdbc.sql("""
                    insert into queue (id, operating_context_id, tenant_id, branch_id)
                    select :id, c.id, br.tenant_id, br.id from branch br
                    join operating_context c on c.branch_id = br.id and c.type = 'BUSINESS_BRANCH'
                    where br.id = :b
                    on conflict do nothing
                    """).param("id", UUID.randomUUID()).param("b", branchId).update();
        }
        return jdbc.sql(QUEUE_SELECT + " where q.branch_id = :b").param("b", branchId).query(this::queue).optional()
                .orElseThrow(NotFound::resource);
    }

    /** Fila del espacio independiente del profesional (cerrada hasta que la abra). 404 si no tiene espacio. */
    Queue forIndependent(UUID professionalUserId) {
        jdbc.sql("""
                insert into queue (id, operating_context_id, status, strategy)
                select :id, c.id, 'CLOSED', 'PER_PROFESSIONAL' from operating_context c
                where c.type = 'INDEPENDENT' and c.owner_user_id = :u
                on conflict do nothing
                """).param("id", UUID.randomUUID()).param("u", professionalUserId).update();
        return jdbc.sql(QUEUE_SELECT + " where c.type = 'INDEPENDENT' and c.owner_user_id = :u")
                .param("u", professionalUserId).query(this::queue).optional().orElseThrow(NotFound::resource);
    }

    Queue byId(UUID queueId) {
        return jdbc.sql(QUEUE_SELECT + " where q.id = :q").param("q", queueId).query(this::queue).single();
    }

    java.util.Optional<UUID> queueOfContext(UUID contextId) {
        return jdbc.sql("select id from queue where operating_context_id = :c").param("c", contextId)
                .query(UUID.class).optional();
    }

    /** Serializa numeracion y llamados de una fila (dos "llamar siguiente" no compiten por el mismo turno). */
    void lock(UUID queueId) {
        jdbc.sql("select id from queue where id = :q for update").param("q", queueId).query(UUID.class).single();
    }

    private Queue queue(ResultSet rs, int i) throws SQLException {
        UUID id = rs.getObject(1, UUID.class);
        Map<UUID, String> overrides = new HashMap<>();
        jdbc.sql("select service_id, strategy from queue_service_strategy where queue_id = :q").param("q", id)
                .query((r, n) -> overrides.put(r.getObject(1, UUID.class), r.getString(2))).list();
        return new Queue(id, rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class),
                rs.getObject(5, UUID.class), rs.getString(6), ZoneId.of(rs.getString(7)), rs.getBoolean(8),
                rs.getBoolean(9), rs.getString(10), rs.getBoolean(11), rs.getString(12), rs.getInt(13),
                rs.getBoolean(14), rs.getInt(15), rs.getInt(16), overrides, rs.getObject(17, UUID.class),
                rs.getObject(18, LocalDate.class), rs.getString(19));
    }

    Ticket ticket(UUID id) {
        return jdbc.sql(TICKET_SELECT + " where t.id = :id").param("id", id).query(this::ticketRow).optional()
                .orElseThrow(NotFound::resource);
    }

    List<Ticket> waiting(UUID queueId, LocalDate date) {
        return jdbc.sql(TICKET_SELECT + " where t.queue_id = :q and t.service_date = :d and t.status = 'WAITING'"
                        + QUEUE_ORDER)
                .param("q", queueId).param("d", date).query(this::ticketRow).list();
    }

    List<Ticket> ofDay(UUID queueId, LocalDate date) {
        return jdbc.sql(TICKET_SELECT + " where t.queue_id = :q and t.service_date = :d" + QUEUE_ORDER)
                .param("q", queueId).param("d", date).query(this::ticketRow).list();
    }

    List<Ticket> ofCustomer(UUID customer) {
        return jdbc.sql(TICKET_SELECT + " where t.customer_user_id = :u order by t.joined_at desc limit 30")
                .param("u", customer).query(this::ticketRow).list();
    }

    private Ticket ticketRow(ResultSet rs, int i) throws SQLException {
        return new Ticket(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getObject(6, LocalDate.class), rs.getInt(7),
                rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10), rs.getObject(11, UUID.class),
                rs.getObject(12, UUID.class), rs.getString(13), TicketStatus.valueOf(rs.getString(14)), rs.getInt(15),
                rs.getString(16), rs.getInt(17), rs.getInt(18), instant(rs, 19), instant(rs, 20), instant(rs, 21),
                instant(rs, 22), instant(rs, 23), instant(rs, 24), rs.getBoolean(25), rs.getLong(26),
                rs.getObject(27, UUID.class));
    }

    /** Filas activas de la cola con sus servicios, en el orden que definio el negocio. */
    List<Line> lines(UUID queueId) {
        Map<UUID, List<UUID>> services = new HashMap<>();
        jdbc.sql("select line_id, service_id from queue_line_service where queue_id = :q").param("q", queueId)
                .query((rs, i) -> services.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                        .add(rs.getObject(2, UUID.class))).list();
        return jdbc.sql("select id, name, position from queue_line where queue_id = :q and active order by position, name")
                .param("q", queueId)
                .query((rs, i) -> new Line(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3),
                        services.getOrDefault(rs.getObject(1, UUID.class), List.of())))
                .list();
    }

    /** Nombres de filas (tambien inactivas: un turno antiguo conserva la fila a la que entro). */
    Map<UUID, String> lineNames(java.util.Collection<UUID> lineIds) {
        Map<UUID, String> out = new HashMap<>();
        if (lineIds.isEmpty()) {
            return out;
        }
        jdbc.sql("select id, name from queue_line where id in (:ids)").param("ids", lineIds)
                .query((rs, i) -> out.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
        return out;
    }

    Map<UUID, List<ServiceLine>> services(List<UUID> ticketIds) {
        Map<UUID, List<ServiceLine>> out = new HashMap<>();
        if (ticketIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                select ticket_id, coalesce(service_id, independent_service_id), service_name, duration_minutes
                from queue_ticket_service
                where ticket_id in (:ids) order by ticket_id, sequence
                """).param("ids", ticketIds)
                .query((rs, i) -> out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                        .add(new ServiceLine(rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4))))
                .list();
        return out;
    }

    Map<UUID, String> names(java.util.Collection<UUID> userIds) {
        Map<UUID, String> out = new HashMap<>();
        if (userIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                select up.user_id, coalesce(pp.display_name, up.full_name) from user_profile up
                left join professional_profile pp on pp.user_id = up.user_id where up.user_id in (:ids)
                """).param("ids", userIds)
                .query((rs, i) -> out.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
        return out;
    }

    boolean isActiveInBranch(UUID professional, UUID branchId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists (select 1 from branch_assignment ba
                  join business_professional bp on bp.id = ba.business_professional_id
                  where ba.branch_id = :b and ba.active and bp.status = 'ACTIVE' and bp.professional_user_id = :u)
                """).param("b", branchId).param("u", professional).query(Boolean.class).single());
    }

    /** Profesionales activos en la sede (para el tablero). */
    List<UUID> activeProfessionals(UUID branchId) {
        return jdbc.sql("""
                select distinct bp.professional_user_id from branch_assignment ba
                join business_professional bp on bp.id = ba.business_professional_id
                where ba.branch_id = :b and ba.active and bp.status = 'ACTIVE'
                """).param("b", branchId).query(UUID.class).list();
    }

    /** Cambio de estado con control optimista. */
    boolean move(Ticket t, TicketStatus to, String extraSet, Map<String, Object> params) {
        var spec = jdbc.sql("update queue_ticket set status = :s, updated_at = now(), version = version + 1"
                        + (extraSet == null ? "" : ", " + extraSet) + " where id = :id and version = :v")
                .param("s", to.name()).param("id", t.id()).param("v", t.version());
        for (Map.Entry<String, Object> p : params.entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        return spec.update() == 1;
    }

    void event(UUID queueId, UUID ticketId, UUID contextId, String type, TicketStatus from, TicketStatus to, UUID actor,
            String reason, Map<String, ?> data) {
        jdbc.sql("""
                insert into queue_event (queue_id, ticket_id, operating_context_id, event_type, from_status, to_status,
                                         actor_user_id, reason, data)
                values (:q, :t, :ctx, :type, :f, :to, :actor, :reason, cast(:data as jsonb))
                """)
                .param("q", queueId).param("t", ticketId).param("ctx", contextId).param("type", type)
                .param("f", from == null ? null : from.name()).param("to", to == null ? null : to.name())
                .param("actor", actor).param("reason", reason)
                .param("data", data == null ? null : json.writeValueAsString(data)).update();
    }

    /** Evento para notificaciones (las envia el worker en la Fase 8). dedup evita duplicados ante reintentos. */
    void outbox(UUID ticketId, UUID tenantId, String type, String dedup, Map<String, String> payload) {
        jdbc.sql("""
                insert into outbox_event (aggregate_type, aggregate_id, event_type, payload, dedup_key, tenant_id)
                values ('queue_ticket', :id, :type, cast(:payload as jsonb), :dedup, :tenant)
                on conflict (dedup_key) do nothing
                """)
                .param("id", ticketId.toString()).param("type", type).param("payload", json.writeValueAsString(payload))
                .param("dedup", dedup).param("tenant", tenantId).update();
    }

    static OffsetDateTime utc(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        OffsetDateTime v = rs.getObject(col, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }
}
