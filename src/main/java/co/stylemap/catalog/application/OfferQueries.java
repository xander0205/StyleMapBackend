package co.stylemap.catalog.application;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Que puede hacer cada profesional en UN contexto, con duracion, buffers y precio efectivos
 * (profesional &gt; sede &gt; base). Lo usan el calculo de franjas y las reservas. Solo mira datos del propio contexto.
 */
@Service
public class OfferQueries {

    /** Un servicio dentro de la secuencia de una cita. */
    public record Step(UUID serviceId, boolean independent, String name, int durationMinutes, int bufferBeforeMin,
            int bufferAfterMin, BigDecimal price, String currency) {
    }

    /** Profesional que puede realizar TODOS los servicios pedidos, en el orden pedido. */
    public record ProfessionalOffer(UUID professionalUserId, String displayName, List<Step> steps) {

        public int totalMinutes() {
            return steps.stream().mapToInt(s -> s.bufferBeforeMin() + s.durationMinutes() + s.bufferAfterMin()).sum();
        }
    }

    private final JdbcClient jdbc;

    public OfferQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Servicios ofrecidos y activos en la sede; vacio si alguno no lo esta. */
    @Transactional(readOnly = true)
    public boolean allOfferedInBranch(UUID branchId, List<UUID> serviceIds) {
        Integer n = jdbc.sql("""
                select count(distinct s.id) from branch_service bs join service s on s.id = bs.service_id
                where bs.branch_id = :b and bs.service_id in (:ids) and bs.active and s.active
                """).param("b", branchId).param("ids", serviceIds).query(Integer.class).single();
        return n == serviceIds.stream().distinct().count();
    }

    /** Profesionales activos y asignados a la sede que tienen habilitados todos los servicios pedidos. */
    @Transactional(readOnly = true)
    public List<ProfessionalOffer> branchOffers(UUID branchId, List<UUID> serviceIds, UUID onlyProfessional) {
        record Row(UUID pro, String name, UUID service, String serviceName, int duration, int bb, int ba, BigDecimal price,
                String currency) {
        }
        List<Row> rows = jdbc.sql("""
                select bp.professional_user_id, coalesce(pp.display_name, up.full_name), s.id, s.name,
                       coalesce(ps.duration_override, bs.duration_override, s.duration_minutes),
                       s.buffer_before_min, s.buffer_after_min,
                       coalesce(ps.price_override, bs.price_override, s.base_price), s.currency
                from branch_service bs
                join service s on s.id = bs.service_id and s.active
                join professional_service ps on ps.service_id = s.id and ps.active
                join business_professional bp on bp.id = ps.business_professional_id and bp.status = 'ACTIVE'
                join branch_assignment ba on ba.business_professional_id = bp.id and ba.branch_id = bs.branch_id and ba.active
                join user_profile up on up.user_id = bp.professional_user_id
                left join professional_profile pp on pp.user_id = bp.professional_user_id
                where bs.branch_id = :b and bs.active and s.id in (:ids)
                  and (cast(:p as uuid) is null or bp.professional_user_id = :p)
                order by 2, 1
                """)
                .param("b", branchId).param("ids", serviceIds).param("p", onlyProfessional)
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getString(4), rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getBigDecimal(8), rs.getString(9)))
                .list();
        Map<UUID, Map<UUID, Row>> byPro = new LinkedHashMap<>();
        Map<UUID, String> names = new LinkedHashMap<>();
        for (Row r : rows) {
            byPro.computeIfAbsent(r.pro(), k -> new LinkedHashMap<>()).put(r.service(), r);
            names.put(r.pro(), r.name());
        }
        List<ProfessionalOffer> out = new ArrayList<>();
        byPro.forEach((pro, services) -> {
            if (services.keySet().containsAll(serviceIds)) {
                out.add(new ProfessionalOffer(pro, names.get(pro), serviceIds.stream().map(services::get)
                        .map(r -> new Step(r.service(), false, r.serviceName(), r.duration(), r.bb(), r.ba(), r.price(),
                                r.currency()))
                        .toList()));
            }
        });
        return out;
    }

    /** Oferta del espacio independiente; solo si el perfil es publico y todos los servicios son suyos y activos. */
    @Transactional(readOnly = true)
    public Optional<ProfessionalOffer> independentOffer(UUID professionalUserId, List<UUID> serviceIds) {
        record Row(UUID id, String serviceName, int duration, BigDecimal price, String currency, String proName) {
        }
        Map<UUID, Row> rows = new LinkedHashMap<>();
        jdbc.sql("""
                select s.id, s.name, s.duration_minutes, s.price, s.currency, pp.display_name
                from independent_service s
                join operating_context c on c.id = s.operating_context_id and c.type = 'INDEPENDENT'
                join professional_profile pp on pp.user_id = c.owner_user_id and pp.public_profile_enabled
                where c.owner_user_id = :u and s.active and s.id in (:ids)
                """)
                .param("u", professionalUserId).param("ids", serviceIds)
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getBigDecimal(4),
                        rs.getString(5), rs.getString(6)))
                .list().forEach(r -> rows.put(r.id(), r));
        if (rows.isEmpty() || !rows.keySet().containsAll(serviceIds)) {
            return Optional.empty();
        }
        return Optional.of(new ProfessionalOffer(professionalUserId, rows.values().iterator().next().proName(),
                serviceIds.stream().map(rows::get)
                        .map(r -> new Step(r.id(), true, r.serviceName(), r.duration(), 0, 0, r.price(), r.currency()))
                        .toList()));
    }

    /** Servicio que se puede pedir en una fila (sede o espacio independiente). */
    public record QueueService(UUID serviceId, String name, int minutes) {
    }

    /** Servicios activos de la sede que al menos un profesional activo y asignado realiza. */
    @Transactional(readOnly = true)
    public List<QueueService> branchQueueServices(UUID branchId) {
        return jdbc.sql("""
                select distinct s.id, s.name, coalesce(bs.duration_override, s.duration_minutes)
                from branch_service bs
                join service s on s.id = bs.service_id and s.active
                join professional_service ps on ps.service_id = s.id and ps.active
                join business_professional bp on bp.id = ps.business_professional_id and bp.status = 'ACTIVE'
                join branch_assignment ba on ba.business_professional_id = bp.id and ba.branch_id = bs.branch_id and ba.active
                where bs.branch_id = :b and bs.active
                order by 2
                """).param("b", branchId)
                .query((rs, i) -> new QueueService(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3))).list();
    }

    /** Servicios activos del espacio independiente con perfil publico. */
    @Transactional(readOnly = true)
    public List<QueueService> independentQueueServices(UUID professionalUserId) {
        return jdbc.sql("""
                select s.id, s.name, s.duration_minutes
                from independent_service s
                join operating_context c on c.id = s.operating_context_id and c.type = 'INDEPENDENT'
                join professional_profile pp on pp.user_id = c.owner_user_id and pp.public_profile_enabled
                where c.owner_user_id = :u and s.active
                order by 2
                """).param("u", professionalUserId)
                .query((rs, i) -> new QueueService(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3))).list();
    }
}
