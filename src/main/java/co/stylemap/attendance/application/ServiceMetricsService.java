package co.stylemap.attendance.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Metricas de atencion (ADR-0022) a partir de los tiempos reales de citas y turnos: atendidos, ausencias,
 * cancelaciones, espera en fila, puntualidad de las citas, duracion real contra la planeada y cuantos se aceptaron con
 * el codigo del cliente. Una sede las ve con SCHEDULE_READ; cada profesional ve las suyas en todos sus contextos.
 * Solo lectura: nada de esto cambia el historial.
 */
@Service
public class ServiceMetricsService {

    static final int MAX_DAYS = 366;
    static final ZoneId DEFAULT_ZONE = ZoneId.of("America/Bogota");

    public record Summary(int attended, int noShows, int cancelled, int inService, Integer noShowPercent,
            Integer withCodePercent, Integer avgQueueWaitMinutes, Integer avgAppointmentDelayMinutes,
            Integer avgServiceMinutes, Integer avgPlannedMinutes, int queueAttended, int appointmentsAttended) {
    }

    public record ByService(String name, int attended, Integer avgServiceMinutes, Integer plannedMinutes) {
    }

    public record ByProfessional(UUID professionalUserId, String name, int attended, int noShows,
            Integer avgServiceMinutes, Integer withCodePercent) {
    }

    public record ByDay(LocalDate date, int attended, int noShows) {
    }

    public record Metrics(LocalDate from, LocalDate to, Summary summary, List<ByService> byService,
            List<ByProfessional> byProfessional, List<ByDay> byDay, String notice) {
    }

    /** Una cita o un turno con sus tiempos (minutos; null si aun no ocurrio). */
    record Rec(String kind, String status, UUID pro, String proName, String method, Double waitMinutes, Double service,
            double planned, LocalDate day, List<String> services) {

        boolean attended() {
            return "COMPLETED".equals(status);
        }

        boolean noShow() {
            return "NO_SHOW".equals(status);
        }
    }

    private static final String RECORDS = """
            with rec as (
              select 'QUEUE' kind, t.status, t.assigned_professional_user_id pro, t.check_in_method method,
                     extract(epoch from (t.started_at - t.joined_at)) / 60 wait,
                     extract(epoch from (t.finished_at - t.started_at)) / 60 service,
                     t.total_minutes planned, t.service_date as day, t.branch_id,
                     (select string_agg(s.service_name, '|' order by s.sequence) from queue_ticket_service s
                      where s.ticket_id = t.id) services
              from queue_ticket t
              where t.service_date between :from and :to
              union all
              select 'APPOINTMENT', a.status,
                     (select i.professional_user_id from appointment_item i where i.appointment_id = a.id
                      order by i.sequence limit 1),
                     a.check_in_method,
                     greatest(0, extract(epoch from (a.service_started_at - a.starts_at)) / 60),
                     extract(epoch from (a.service_finished_at - a.service_started_at)) / 60,
                     extract(epoch from (a.ends_at - a.starts_at)) / 60,
                     (a.starts_at at time zone c.timezone)::date, a.branch_id,
                     (select string_agg(i.service_name, '|' order by i.sequence) from appointment_item i
                      where i.appointment_id = a.id)
              from appointment a join operating_context c on c.id = a.operating_context_id
              where a.starts_at >= cast(:from as date) - interval '1 day'
                and a.starts_at < cast(:to as date) + interval '2 day'
                and a.status not in ('HELD', 'EXPIRED', 'RESCHEDULED')
            )
            select r.kind, r.status, r.pro, coalesce(pp.display_name, up.full_name), r.method, r.wait, r.service, r.planned, r.day, r.services
            from rec r left join user_profile up on up.user_id = r.pro left join professional_profile pp on pp.user_id = r.pro
            where r.day between :from and :to
            """;

    private final JdbcClient jdbc;
    private final AccessPolicy access;
    private final Clock clock;

    public ServiceMetricsService(JdbcClient jdbc, AccessPolicy access, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Metrics forBranch(UUID actor, UUID branchId, LocalDate from, LocalDate to) {
        var b = jdbc.sql("select tenant_id, business_id from branch where id = :id").param("id", branchId)
                .query((rs, i) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .optional().orElseThrow(NotFound::resource);
        access.require(actor, Permission.SCHEDULE_READ, ResourceScope.branch(b[0], b[1], branchId), "branch", branchId);
        LocalDate[] range = range(from, to);
        return build(range, load(RECORDS + " and r.branch_id = :scope", range, branchId), true);
    }

    /** Las metricas propias del profesional: lo que atendio en sus sedes y en su espacio independiente. */
    @Transactional(readOnly = true)
    public Metrics forProfessional(UUID actor, LocalDate from, LocalDate to) {
        LocalDate[] range = range(from, to);
        return build(range, load(RECORDS + " and r.pro = :scope", range, actor), false);
    }

    private LocalDate[] range(LocalDate from, LocalDate to) {
        LocalDate end = to != null ? to : LocalDate.now(clock.withZone(DEFAULT_ZONE));
        LocalDate start = from != null ? from : end.minusDays(29);
        if (start.isAfter(end) || ChronoUnit.DAYS.between(start, end) >= MAX_DAYS) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_RANGE",
                    "El rango debe ir de una fecha a otra igual o posterior, maximo " + MAX_DAYS + " dias.");
        }
        return new LocalDate[] {start, end};
    }

    private List<Rec> load(String sql, LocalDate[] range, UUID scope) {
        return jdbc.sql(sql).param("from", range[0]).param("to", range[1]).param("scope", scope)
                .query((rs, i) -> new Rec(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4),
                        rs.getString(5), num(rs.getObject(6)), num(rs.getObject(7)), rs.getDouble(8),
                        rs.getObject(9, LocalDate.class),
                        rs.getString(10) == null ? List.of() : Arrays.asList(rs.getString(10).split("\\|"))))
                .list();
    }

    private static Double num(Object o) {
        return o == null ? null : ((Number) o).doubleValue();
    }

    static Metrics build(LocalDate[] range, List<Rec> recs, boolean withProfessionals) {
        List<Rec> attended = recs.stream().filter(Rec::attended).toList();
        int noShows = (int) recs.stream().filter(Rec::noShow).count();
        int cancelled = (int) recs.stream().filter(r -> r.status().startsWith("CANCELLED")).count();
        int inService = (int) recs.stream().filter(r -> "IN_SERVICE".equals(r.status()) || "IN_PROGRESS".equals(r.status()))
                .count();
        Summary summary = new Summary(attended.size(), noShows, cancelled, inService,
                percent(noShows, attended.size() + noShows), codePercent(attended),
                avg(recs.stream().filter(r -> "QUEUE".equals(r.kind()) && r.waitMinutes() != null).map(Rec::waitMinutes).toList()),
                avg(recs.stream().filter(r -> "APPOINTMENT".equals(r.kind()) && r.waitMinutes() != null).map(Rec::waitMinutes).toList()),
                avg(attended.stream().map(Rec::service).filter(java.util.Objects::nonNull).toList()),
                avg(attended.stream().map(Rec::planned).toList()),
                (int) attended.stream().filter(r -> "QUEUE".equals(r.kind())).count(),
                (int) attended.stream().filter(r -> "APPOINTMENT".equals(r.kind())).count());

        // Por servicio: cuenta cada servicio atendido; la duracion real solo se mide cuando fue el unico servicio.
        Map<String, List<Rec>> perService = new LinkedHashMap<>();
        for (Rec r : attended) {
            for (String s : r.services()) {
                perService.computeIfAbsent(s, k -> new ArrayList<>()).add(r);
            }
        }
        List<ByService> byService = perService.entrySet().stream().map(e -> {
            List<Rec> alone = e.getValue().stream().filter(r -> r.services().size() == 1).toList();
            return new ByService(e.getKey(), e.getValue().size(),
                    avg(alone.stream().map(Rec::service).filter(java.util.Objects::nonNull).toList()),
                    avg(alone.stream().map(Rec::planned).toList()));
        }).sorted(Comparator.comparingInt(ByService::attended).reversed()).toList();

        List<ByProfessional> byProfessional = List.of();
        if (withProfessionals) {
            Map<UUID, List<Rec>> perPro = recs.stream().filter(r -> r.pro() != null)
                    .collect(Collectors.groupingBy(Rec::pro, LinkedHashMap::new, Collectors.toList()));
            byProfessional = perPro.values().stream().map(list -> {
                List<Rec> done = list.stream().filter(Rec::attended).toList();
                return new ByProfessional(list.getFirst().pro(), list.getFirst().proName(), done.size(),
                        (int) list.stream().filter(Rec::noShow).count(),
                        avg(done.stream().map(Rec::service).filter(java.util.Objects::nonNull).toList()),
                        codePercent(done));
            }).sorted(Comparator.comparingInt(ByProfessional::attended).reversed()).toList();
        }

        Map<LocalDate, List<Rec>> perDay = recs.stream()
                .collect(Collectors.groupingBy(Rec::day, java.util.TreeMap::new, Collectors.toList()));
        List<ByDay> byDay = perDay.entrySet().stream().map(e -> new ByDay(e.getKey(),
                (int) e.getValue().stream().filter(Rec::attended).count(),
                (int) e.getValue().stream().filter(Rec::noShow).count())).toList();

        return new Metrics(range[0], range[1], summary, byService, byProfessional, byDay,
                "Tiempos reales registrados al aceptar (con codigo o sin el) y al cerrar cada servicio. La espera en"
                        + " fila va de la llegada a la fila al inicio; el retraso de la cita, de la hora reservada al inicio.");
    }

    private static Integer codePercent(List<Rec> attended) {
        List<Rec> known = attended.stream().filter(r -> r.method() != null).toList();
        return percent((int) known.stream().filter(r -> "CODE".equals(r.method())).count(), known.size());
    }

    private static Integer percent(int part, int total) {
        return total == 0 ? null : (int) Math.round(100.0 * part / total);
    }

    private static Integer avg(List<Double> values) {
        return values.isEmpty() ? null
                : (int) Math.round(values.stream().mapToDouble(Double::doubleValue).average().orElse(0));
    }

}
