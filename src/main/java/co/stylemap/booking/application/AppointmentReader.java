package co.stylemap.booking.application;

import co.stylemap.booking.domain.AppointmentStatus;
import co.stylemap.shared.web.NotFound;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Lecturas de citas. Cada listado filtra por UN contexto o por el propio cliente: nunca mezcla contextos ajenos. */
@Component
public class AppointmentReader {

    /** Cita con su contexto resuelto desde la BD. */
    record Row(UUID id, UUID contextId, String contextType, String contextName, ZoneId zone, UUID tenantId,
            UUID businessId, UUID branchId, UUID ownerUserId, UUID customerId, AppointmentStatus status, Instant startsAt,
            Instant endsAt, Instant holdExpiresAt, long version) {
        boolean independent() {
            return "INDEPENDENT".equals(contextType);
        }
    }

    record ItemRow(UUID id, UUID appointmentId, int sequence, UUID serviceId, UUID independentServiceId,
            String serviceName, UUID professionalUserId, String professionalName, Instant windowStart, Instant windowEnd,
            Instant startsAt, Instant endsAt, int durationMinutes, BigDecimal price, String currency, String assignmentMode,
            String assignmentReason) {
    }

    public record ItemView(UUID id, int sequence, UUID serviceId, String serviceName, UUID professionalUserId,
            String professionalName, OffsetDateTime startsAt, OffsetDateTime endsAt, int durationMinutes, BigDecimal price,
            String currency, String assignmentMode, String assignmentReason) {
    }

    /** customerEmail solo se llena para el personal del contexto o el duenno del espacio independiente. */
    public record AppointmentView(UUID id, String status, UUID contextId, String contextType, String contextName,
            UUID branchId, String timezone, OffsetDateTime startsAt, OffsetDateTime endsAt, BigDecimal totalPrice,
            String currency, OffsetDateTime holdExpiresAt, OffsetDateTime cancellableUntil, String notes,
            UUID rescheduledFromId, String customerName, String customerEmail, List<ItemView> items,
            String serviceMode, String serviceAddress, String placeAddress, String checkInCode, String checkInMethod) {
    }

    private static final String ROW_SELECT = """
            select a.id, a.operating_context_id, c.type, c.display_name, c.timezone, a.tenant_id, b.business_id,
                   a.branch_id, c.owner_user_id, a.customer_user_id, a.status, a.starts_at, a.ends_at,
                   a.hold_expires_at, a.version
            from appointment a join operating_context c on c.id = a.operating_context_id
            left join branch b on b.id = a.branch_id
            """;

    private final JdbcClient jdbc;

    AppointmentReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Row row(UUID id) {
        return jdbc.sql(ROW_SELECT + " where a.id = :id").param("id", id).query((rs, i) -> new Row(
                        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                        ZoneId.of(rs.getString(5)), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                        rs.getObject(8, UUID.class), rs.getObject(9, UUID.class), rs.getObject(10, UUID.class),
                        AppointmentStatus.valueOf(rs.getString(11)), rs.getObject(12, OffsetDateTime.class).toInstant(),
                        rs.getObject(13, OffsetDateTime.class).toInstant(),
                        rs.getObject(14, OffsetDateTime.class) == null ? null : rs.getObject(14, OffsetDateTime.class).toInstant(),
                        rs.getLong(15)))
                .optional().orElseThrow(NotFound::resource);
    }

    List<ItemRow> items(List<UUID> appointmentIds) {
        if (appointmentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                select i.id, i.appointment_id, i.sequence, i.service_id, i.independent_service_id, i.service_name,
                       i.professional_user_id, coalesce(pp.display_name, up.full_name), lower(i.period), upper(i.period),
                       i.service_starts_at, i.service_ends_at, i.duration_minutes, i.price, i.currency,
                       i.assignment_mode, i.assignment_reason
                from appointment_item i
                join user_profile up on up.user_id = i.professional_user_id
                left join professional_profile pp on pp.user_id = i.professional_user_id
                where i.appointment_id in (:ids)
                order by i.appointment_id, i.sequence
                """)
                .param("ids", appointmentIds)
                .query((rs, i) -> new ItemRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getString(6), rs.getObject(7, UUID.class),
                        rs.getString(8), rs.getObject(9, OffsetDateTime.class).toInstant(),
                        rs.getObject(10, OffsetDateTime.class).toInstant(), rs.getObject(11, OffsetDateTime.class).toInstant(),
                        rs.getObject(12, OffsetDateTime.class).toInstant(), rs.getInt(13), rs.getBigDecimal(14),
                        rs.getString(15), rs.getString(16), rs.getString(17)))
                .list();
    }

    AppointmentView view(UUID id, boolean withCustomerEmail, int cancellationCutoffMinutes) {
        return views(List.of(id), withCustomerEmail, cancellationCutoffMinutes).getFirst();
    }

    List<AppointmentView> views(List<UUID> ids, boolean withCustomerEmail, int cancellationCutoffMinutes) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<ItemRow>> items = new LinkedHashMap<>();
        for (ItemRow r : items(ids)) {
            items.computeIfAbsent(r.appointmentId(), k -> new ArrayList<>()).add(r);
        }
        return jdbc.sql("""
                select a.id, a.status, a.operating_context_id, c.type, c.display_name, a.branch_id, c.timezone,
                       a.starts_at, a.ends_at, a.total_price, a.currency, a.hold_expires_at, a.notes,
                       a.rescheduled_from_id, up.full_name, ua.email, a.service_mode, a.service_address,
                       case when a.service_mode = 'AT_PLACE' then concat_ws(' · ', c.place_address, c.place_reference) end,
                       a.check_in_code, a.check_in_method
                from appointment a join operating_context c on c.id = a.operating_context_id
                join user_profile up on up.user_id = a.customer_user_id
                join user_account ua on ua.id = a.customer_user_id
                where a.id in (:ids)
                order by a.starts_at
                """)
                .param("ids", ids)
                .query((rs, i) -> {
                    ZoneId zone = ZoneId.of(rs.getString(7));
                    UUID id = rs.getObject(1, UUID.class);
                    OffsetDateTime start = at(rs.getObject(8, OffsetDateTime.class), zone);
                    OffsetDateTime hold = rs.getObject(12, OffsetDateTime.class);
                    return new AppointmentView(id, rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4),
                            rs.getString(5), rs.getObject(6, UUID.class), zone.getId(), start,
                            at(rs.getObject(9, OffsetDateTime.class), zone), rs.getBigDecimal(10), rs.getString(11),
                            hold == null ? null : at(hold, zone), start.minusMinutes(cancellationCutoffMinutes),
                            rs.getString(13), rs.getObject(14, UUID.class), rs.getString(15),
                            withCustomerEmail ? rs.getString(16) : null,
                            items.getOrDefault(id, List.of()).stream().map(it -> item(it, zone)).toList(),
                            rs.getString(17), rs.getString(18), rs.getString(19),
                            // El codigo de llegada solo lo ve el cliente: es lo que entrega al llegar (ADR-0022).
                            withCustomerEmail ? null : rs.getString(20), rs.getString(21));
                })
                .list();
    }

    List<UUID> idsForCustomer(UUID customer) {
        return jdbc.sql("select id from appointment where customer_user_id = :c order by starts_at desc limit 100")
                .param("c", customer).query(UUID.class).list();
    }

    /** Citas de UN contexto que empiezan en la fecha local indicada. */
    List<UUID> idsForContextOn(UUID contextId, LocalDate date, ZoneId zone) {
        return jdbc.sql("""
                select id from appointment where operating_context_id = :ctx and starts_at >= :f and starts_at < :t
                order by starts_at
                """)
                .param("ctx", contextId)
                .param("f", date.atStartOfDay(zone).toOffsetDateTime())
                .param("t", date.plusDays(1).atStartOfDay(zone).toOffsetDateTime())
                .query(UUID.class).list();
    }

    boolean isProfessionalOf(UUID appointmentId, UUID userId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists(select 1 from appointment_item where appointment_id = :a and professional_user_id = :u)
                """).param("a", appointmentId).param("u", userId).query(Boolean.class).single());
    }

    private static ItemView item(ItemRow r, ZoneId zone) {
        return new ItemView(r.id(), r.sequence(), r.serviceId() != null ? r.serviceId() : r.independentServiceId(),
                r.serviceName(), r.professionalUserId(), r.professionalName(), OffsetDateTime.ofInstant(r.startsAt(), zone),
                OffsetDateTime.ofInstant(r.endsAt(), zone), r.durationMinutes(), r.price(), r.currency(),
                r.assignmentMode(), r.assignmentReason());
    }

    private static OffsetDateTime at(OffsetDateTime t, ZoneId zone) {
        return t.atZoneSameInstant(zone).toOffsetDateTime();
    }
}
