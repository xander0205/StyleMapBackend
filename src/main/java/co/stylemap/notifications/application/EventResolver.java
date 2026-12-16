package co.stylemap.notifications.application;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Traduce un evento del outbox en destinatarios y variables de plantilla. Cada notificacion habla solo de SU cita,
 * turno, reseña o pago: nunca incluye datos de otras agendas ni de otros contextos del profesional.
 * Eventos sin destinatario (p. ej. QUEUE_ETA_UPDATED, que la pantalla en vivo ya muestra) devuelven vacio.
 */
@Component
class EventResolver {

    static final Locale ES_CO = Locale.forLanguageTag("es-CO");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM, h:mm a", ES_CO);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", ES_CO);

    record Recipient(UUID userId, String email, String name) {
    }

    /** businessId sirve para revisar los entitlements del negocio (p. ej. correo incluido en su plan). */
    record Resolved(List<Recipient> recipients, Map<String, String> vars, String link, UUID businessId) {
    }

    record Event(UUID id, String aggregateType, String aggregateId, String type, Map<String, Object> payload) {
    }

    private final JdbcClient jdbc;

    private final String webBaseUrl;

    EventResolver(JdbcClient jdbc,
            @org.springframework.beans.factory.annotation.Value("${stylemap.web.base-url:http://localhost:4280}") String webBaseUrl) {
        this.jdbc = jdbc;
        this.webBaseUrl = webBaseUrl.endsWith("/") ? webBaseUrl.substring(0, webBaseUrl.length() - 1) : webBaseUrl;
    }

    Optional<Resolved> resolve(Event e) {
        return switch (e.type()) {
            case "APPOINTMENT_CONFIRMED", "APPOINTMENT_CANCELLED", "APPOINTMENT_RESCHEDULED", "APPOINTMENT_REASSIGNED",
                 "APPOINTMENT_NO_SHOW", "APPOINTMENT_REMINDER", "APPOINTMENT_ADVANCE_OFFERED" -> appointment(e);
            case "APPOINTMENT_OVERLAP_BOOKED", "APPOINTMENT_OVERLAP_REMINDER" -> withOthers(appointment(e), e);
            case "QUEUE_TICKET_OVERLAP" -> withOthers(ticket(e), e);
            case "WAITLIST_SLOT_AVAILABLE" -> waitlist(e);
            case "QUEUE_TICKET_CREATED", "QUEUE_TICKET_APPROACHING", "QUEUE_TICKET_CALLED", "QUEUE_TICKET_NO_SHOW",
                 "QUEUE_TICKET_CANCELLED" -> ticket(e);
            case "REVIEW_RESPONDED", "REVIEW_CREATED" -> review(e);
            case "REGISTRATION_ATTEMPT_EXISTING_EMAIL" -> registrationAttempt(e);
            case "PAYMENT_APPROVED", "PAYMENT_DECLINED", "PAYMENT_EXPIRED", "REFUND_ISSUED" -> payment(e);
            case "SUBSCRIPTION_CHANGED", "SUBSCRIPTION_GRACE", "SUBSCRIPTION_DOWNGRADED" -> subscription(e);
            case "MANAGED_ACCOUNT_CREATED" -> managedAccount(e);
            case "BRANCH_CLOSURE_NOTICE" -> branchClosure(e);
            case "BRANCH_REOPEN_DUE" -> branchReopenDue(e);
            case "WORK_HISTORY_REQUESTED", "WORK_HISTORY_VERIFIED", "WORK_HISTORY_REJECTED", "WORK_HISTORY_REVIEWED" -> workHistory(e);
            default -> Optional.empty();
        };
    }

    private Optional<Resolved> appointment(Event e) {
        UUID id = UUID.fromString(e.aggregateId());
        return jdbc.sql("""
                select a.customer_user_id, u.email, up.full_name, a.starts_at, oc.display_name, oc.timezone, b.business_id,
                       (select string_agg(i.service_name, ', ' order by i.sequence) from appointment_item i where i.appointment_id = a.id),
                       (select string_agg(distinct coalesce(pp.display_name, pu.full_name), ', ')
                          from appointment_item i left join professional_profile pp on pp.user_id = i.professional_user_id
                          left join user_profile pu on pu.user_id = i.professional_user_id where i.appointment_id = a.id)
                from appointment a
                join operating_context oc on oc.id = a.operating_context_id
                join user_account u on u.id = a.customer_user_id
                left join user_profile up on up.user_id = a.customer_user_id
                left join branch b on b.id = a.branch_id
                where a.id = :id
                """).param("id", id).query((rs, n) -> {
            ZoneId zone = ZoneId.of(rs.getString(6));
            Instant start = rs.getObject(4, OffsetDateTime.class).toInstant();
            Map<String, String> vars = new HashMap<>();
            vars.put("place", rs.getString(5));
            vars.put("when", WHEN.format(start.atZone(zone)));
            vars.put("services", nz(rs.getString(8)));
            vars.put("professionals", nz(rs.getString(9)));
            UUID business = rs.getObject(7, UUID.class);
            return new Resolved(List.of(new Recipient(rs.getObject(1, UUID.class), rs.getString(2), first(rs.getString(3)))),
                    vars, "/cliente", business);
        }).optional();
    }

    /**
     * Agrega {{others}}: las citas o turnos del MISMO cliente con los que se cruza (lugar y hora). Es informacion del
     * propio destinatario, no de otros clientes ni de otras agendas del profesional.
     */
    private Optional<Resolved> withOthers(Optional<Resolved> base, Event e) {
        return base.map(r -> {
            Map<String, String> vars = new HashMap<>(r.vars());
            vars.put("others", describe(String.valueOf(e.payload().getOrDefault("others", ""))));
            return new Resolved(r.recipients(), vars, "/cliente", r.businessId());
        });
    }

    private String describe(String encoded) {
        List<String> parts = new java.util.ArrayList<>();
        for (String token : encoded.split(",")) {
            if (token.length() < 3) {
                continue;
            }
            UUID id;
            try {
                id = UUID.fromString(token.substring(2));
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (token.startsWith("A:")) {
                jdbc.sql("""
                        select oc.display_name, a.starts_at, oc.timezone from appointment a
                        join operating_context oc on oc.id = a.operating_context_id where a.id = :id
                        """).param("id", id).query((rs, n) -> "tu cita en " + rs.getString(1) + " ("
                        + WHEN.format(rs.getObject(2, OffsetDateTime.class).toInstant().atZone(ZoneId.of(rs.getString(3)))) + ")")
                        .optional().ifPresent(parts::add);
            } else if (token.startsWith("T:")) {
                jdbc.sql("""
                        select oc.display_name, t.number, coalesce(t.started_at, t.called_at, t.eta_at, t.joined_at), oc.timezone
                        from queue_ticket t join operating_context oc on oc.id = t.operating_context_id where t.id = :id
                        """).param("id", id).query((rs, n) -> "tu turno #" + rs.getInt(2) + " en la fila de " + rs.getString(1)
                        + " (hora aproximada " + WHEN.format(rs.getObject(3, OffsetDateTime.class).toInstant().atZone(ZoneId.of(rs.getString(4)))) + ")")
                        .optional().ifPresent(parts::add);
            }
        }
        return parts.isEmpty() ? "otra de tus citas" : String.join("; ", parts);
    }

    private Optional<Resolved> waitlist(Event e) {
        return jdbc.sql("""
                select w.customer_user_id, u.email, up.full_name, oc.display_name, b.business_id, w.branch_id
                from waitlist_entry w join operating_context oc on oc.id = w.operating_context_id
                join branch b on b.id = w.branch_id
                join user_account u on u.id = w.customer_user_id left join user_profile up on up.user_id = u.id
                where w.id = :id
                """).param("id", UUID.fromString(e.aggregateId())).query((rs, n) -> new Resolved(
                List.of(new Recipient(rs.getObject(1, UUID.class), rs.getString(2), first(rs.getString(3)))),
                Map.of("place", rs.getString(4)), "/reservar/" + rs.getObject(6, UUID.class), rs.getObject(5, UUID.class)))
                .optional();
    }

    private Optional<Resolved> ticket(Event e) {
        return jdbc.sql("""
                select t.customer_user_id, u.email, up.full_name, oc.display_name, b.business_id, t.branch_id, t.number,
                       oc.owner_user_id
                from queue_ticket t join operating_context oc on oc.id = t.operating_context_id
                left join branch b on b.id = t.branch_id
                join user_account u on u.id = t.customer_user_id left join user_profile up on up.user_id = u.id
                where t.id = :id
                """).param("id", UUID.fromString(e.aggregateId())).query((rs, n) -> new Resolved(
                List.of(new Recipient(rs.getObject(1, UUID.class), rs.getString(2), first(rs.getString(3)))),
                Map.of("place", rs.getString(4), "ticket", "#" + rs.getInt(7)),
                rs.getObject(6, UUID.class) != null ? "/fila/" + rs.getObject(6, UUID.class)
                        : "/fila-profesional/" + rs.getObject(8, UUID.class),
                rs.getObject(5, UUID.class))).optional();
    }

    private Optional<Resolved> review(Event e) {
        UUID id = UUID.fromString(e.aggregateId());
        return jdbc.sql("""
                select r.customer_user_id, r.target_type, r.professional_user_id, r.rating, oc.display_name, r.business_id,
                       rr.responder_role
                from review r join operating_context oc on oc.id = r.operating_context_id
                left join review_response rr on rr.review_id = r.id
                where r.id = :id
                """).param("id", id).query((rs, n) -> {
            String place = rs.getString(5);
            UUID business = rs.getObject(6, UUID.class);
            if ("REVIEW_RESPONDED".equals(e.type())) {
                UUID customer = rs.getObject(1, UUID.class);
                String responder = "PROFESSIONAL".equals(rs.getString(7)) ? "El profesional" : "La sede";
                return Optional.of(new Resolved(List.of(recipient(customer)), Map.of("place", place, "responder", responder),
                        "/cliente", business));
            }
            if (!"PROFESSIONAL".equals(rs.getString(2))) {
                return Optional.<Resolved>empty(); // la sede ve sus reseñas en su panel; no se notifica a todo el equipo
            }
            UUID pro = rs.getObject(3, UUID.class);
            return Optional.of(new Resolved(List.of(recipient(pro)), Map.of("place", place, "rating", String.valueOf(rs.getInt(4))),
                    "/profesional", business));
        }).optional().flatMap(o -> o);
    }

    /** Enlace de activacion de una cuenta creada por un negocio: solo por correo, al correo de la cuenta. */
    private Optional<Resolved> managedAccount(Event e) {
        Object token = e.payload().get("token");
        Object business = e.payload().get("businessId");
        if (token == null || business == null) {
            return Optional.empty();
        }
        String name = jdbc.sql("select name from business where id = :b").param("b", UUID.fromString(business.toString()))
                .query(String.class).optional().orElse("Tu negocio");
        String link = webBaseUrl + "/activar?token=" + java.net.URLEncoder.encode(token.toString(), java.nio.charset.StandardCharsets.UTF_8);
        return Optional.of(new Resolved(List.of(recipient(UUID.fromString(e.aggregateId()))),
                Map.of("business", name, "link", link), "/activar", null));
    }

    /** Aviso del negocio a un cliente con cita o turno en una sede que cerró. */
    private Optional<Resolved> branchClosure(Event e) {
        Object customer = e.payload().get("customerId");
        if (customer == null) {
            return Optional.empty();
        }
        return branchInfo(UUID.fromString(e.aggregateId())).map(b -> {
            Map<String, String> vars = new HashMap<>();
            vars.put("branch", b.place());
            boolean temporary = "TEMPORARILY_CLOSED".equals(b.status());
            vars.put("state", temporary ? "cerrada temporalmente" : "cerrada");
            vars.put("reopen", temporary && b.reopensOn() != null ? ", reabre el " + DAY.format(b.reopensOn()) : "");
            Object msg = e.payload().get("message");
            String text = msg == null ? "" : msg.toString().trim();
            vars.put("message", text.isEmpty() ? "" : "Mensaje del negocio: \"" + text + "\".");
            vars.put("link", webBaseUrl + "/cliente");
            return new Resolved(List.of(recipient(UUID.fromString(customer.toString()))), vars, "/cliente", b.businessId());
        });
    }

    /** Llegó la fecha de reapertura programada: se recuerda al dueño y a los administradores (la sede sigue cerrada). */
    private Optional<Resolved> branchReopenDue(Event e) {
        UUID branchId = UUID.fromString(e.aggregateId());
        return branchInfo(branchId).filter(b -> "TEMPORARILY_CLOSED".equals(b.status())).flatMap(b -> {
            List<Recipient> to = jdbc.sql("""
                    select distinct a.user_id from user_role_assignment a
                    join user_account u on u.id = a.user_id and u.status = 'ACTIVE'
                    where a.revoked_at is null and ((a.role_code in ('BUSINESS_OWNER', 'BUSINESS_ADMIN') and a.scope_id = :biz)
                          or (a.role_code = 'BRANCH_ADMIN' and a.scope_id = :branch))
                    """).param("biz", b.businessId()).param("branch", branchId).query(UUID.class).list()
                    .stream().map(this::recipient).toList();
            if (to.isEmpty()) {
                return Optional.empty();
            }
            Map<String, String> vars = new HashMap<>();
            vars.put("branch", b.place());
            vars.put("reopenDate", b.reopensOn() == null ? "" : DAY.format(b.reopensOn()));
            vars.put("link", webBaseUrl + "/negocio");
            return Optional.of(new Resolved(to, vars, "/negocio", b.businessId()));
        });
    }

    private record BranchInfo(String place, String status, java.time.LocalDate reopensOn, UUID businessId) {
    }

    private Optional<BranchInfo> branchInfo(UUID branchId) {
        return jdbc.sql("""
                select bz.name || ' · ' || s.name, s.status, s.reopens_on, s.business_id
                from branch s join business bz on bz.id = s.business_id where s.id = :id
                """).param("id", branchId).query((rs, i) -> new BranchInfo(rs.getString(1), rs.getString(2),
                rs.getObject(3, java.time.LocalDate.class), rs.getObject(4, UUID.class))).optional();
    }

    private Optional<Resolved> registrationAttempt(Event e) {
        Object email = e.payload().get("email");
        if (email == null) {
            return Optional.empty();
        }
        return Optional.of(new Resolved(List.of(new Recipient(null, email.toString(), null)), Map.of(), "/ingresar", null));
    }

    private Optional<Resolved> payment(Event e) {
        UUID id = UUID.fromString(e.aggregateId());
        return jdbc.sql("""
                select p.payer_user_id, p.description, p.amount, p.currency, p.provider_ref, p.business_id
                from payment p where p.id = :id
                """).param("id", id).query((rs, n) -> {
            Object amount = e.payload().get("amount");
            BigDecimal value = amount != null ? new BigDecimal(amount.toString()) : rs.getBigDecimal(3);
            return new Resolved(List.of(recipient(rs.getObject(1, UUID.class))),
                    Map.of("amount", money(value, rs.getString(4)), "concept", rs.getString(2), "reference", nz(rs.getString(5))),
                    "/cliente", rs.getObject(6, UUID.class));
        }).optional();
    }

    /** Solicitud de experiencia: al negocio (duenos y administradores); respuestas y resenas: al profesional. */
    private Optional<Resolved> workHistory(Event e) {
        UUID id = UUID.fromString(e.aggregateId());
        return jdbc.sql("""
                select c.professional_user_id, coalesce(pp.display_name, 'Un profesional'), b.name, c.role_title, c.started_on,
                       c.ended_on, c.business_id
                from work_history_claim c join business b on b.id = c.business_id
                left join professional_profile pp on pp.user_id = c.professional_user_id where c.id = :id
                """).param("id", id).query((rs, n) -> {
            Map<String, String> vars = co.stylemap.professionals.application.WorkHistoryService.vars(rs.getString(2),
                    rs.getString(3), rs.getString(4), rs.getObject(5, java.time.LocalDate.class),
                    rs.getObject(6, java.time.LocalDate.class));
            UUID business = rs.getObject(7, UUID.class);
            if ("WORK_HISTORY_REQUESTED".equals(e.type())) {
                List<Recipient> owners = jdbc.sql("""
                        select distinct a.user_id from user_role_assignment a
                        where a.role_code in ('BUSINESS_OWNER', 'BUSINESS_ADMIN') and a.scope_id = :b and a.revoked_at is null
                        """).param("b", business).query(UUID.class).list().stream().map(this::recipient).toList();
                return new Resolved(owners, vars, "/negocio", business);
            }
            return new Resolved(List.of(recipient(rs.getObject(1, UUID.class))), vars, "/profesional", null);
        }).optional();
    }

    private Optional<Resolved> subscription(Event e) {
        UUID id = UUID.fromString(e.aggregateId());
        // Suscripcion de negocio (avisa a duenos y administradores) o de profesional (avisa al profesional).
        return jdbc.sql("""
                select s.business_id, coalesce(b.name, pp.display_name, 'Tu perfil'), p.name, s.grace_until, s.professional_user_id
                from subscription s left join business b on b.id = s.business_id
                left join professional_profile pp on pp.user_id = s.professional_user_id
                join plan p on p.code = :plan
                where s.id = :id
                """).param("id", id).param("plan", String.valueOf(e.payload().getOrDefault("plan", "FREE")))
                .query((rs, n) -> {
                    UUID business = rs.getObject(1, UUID.class);
                    UUID professional = rs.getObject(5, UUID.class);
                    OffsetDateTime grace = rs.getObject(4, OffsetDateTime.class);
                    Map<String, String> vars = new HashMap<>();
                    vars.put("business", rs.getString(2));
                    vars.put("plan", rs.getString(3));
                    vars.put("until", grace == null ? "" : DAY.format(grace.atZoneSameInstant(ZoneId.of("America/Bogota"))));
                    if (professional != null) {
                        return new Resolved(List.of(recipient(professional)), vars, "/profesional", null);
                    }
                    List<Recipient> owners = jdbc.sql("""
                            select distinct a.user_id from user_role_assignment a
                            where a.role_code in ('BUSINESS_OWNER', 'BUSINESS_ADMIN') and a.scope_id = :b and a.revoked_at is null
                            """).param("b", business).query(UUID.class).list().stream().map(this::recipient).toList();
                    return new Resolved(owners, vars, "/negocio", business);
                }).optional();
    }

    private Recipient recipient(UUID userId) {
        return jdbc.sql("""
                select u.email, up.full_name from user_account u left join user_profile up on up.user_id = u.id where u.id = :id
                """).param("id", userId).query((rs, n) -> new Recipient(userId, rs.getString(1), first(rs.getString(2))))
                .single();
    }

    static String money(BigDecimal v, String currency) {
        NumberFormat f = NumberFormat.getCurrencyInstance(ES_CO);
        f.setCurrency(java.util.Currency.getInstance(currency));
        f.setMaximumFractionDigits(0);
        return f.format(v);
    }

    private static String first(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return null;
        }
        return fullName.trim().split("\\s+")[0];
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
