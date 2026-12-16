package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.support.Api;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fase 5: reservas. Doble reserva imposible dentro del contexto (y posible entre contextos), idempotencia,
 * retenciones, servicios secuenciales, asignacion automatica explicable, politica de cancelacion y privacidad.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class BookingIntegrationTests {

    static final ZoneId BOGOTA = ZoneId.of("America/Bogota");

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired JdbcClient jdbc;
    @Autowired co.stylemap.organizations.application.BranchClosureService closures;
    Api api;

    final LocalDate monday = LocalDate.now(BOGOTA).with(TemporalAdjusters.next(DayOfWeek.MONDAY));

    /** Sede A con Ana y Beto (corte 30 min y barba 20 min, lunes 08-12). Ana tambien trabaja en B y por su cuenta. */
    record World(String ownerA, String ownerB, String ana, String anaId, String beto, String betoId, String branchA,
            String branchB, String corte, String barba, String corteB, String anaIndependentService, String customer,
            String customer2) {
    }

    World w;

    @BeforeEach
    void setUp() throws Exception {
        api = new Api(mvc);
        limiter.reset();
        String ownerA = api.userToken("ownerA");
        String ownerB = api.userToken("ownerB");
        String anaEmail = api.newUser("ana");
        String ana = api.login(anaEmail);
        String betoEmail = api.newUser("beto");
        String beto = api.login(betoEmail);
        String anaId = profile(ana, "Ana Estilista");
        String betoId = profile(beto, "Beto Barbero");
        api.post(ana, "/api/v1/me/independent-workspace", "{\"displayName\":\"Ana a domicilio\"}").andExpect(status().isCreated());
        String anaInd = Api.id(api.post(ana, "/api/v1/me/independent-workspace/services",
                "{\"name\":\"Corte a domicilio\",\"durationMinutes\":30,\"price\":40000}").andExpect(status().isCreated()));
        recurring(ana, "/api/v1/me/independent-workspace/availability-rules", null, "08:00", "12:00");

        String bizA = api.createBusiness(ownerA, "Negocio A");
        String branchA = api.createBranch(ownerA, bizA, "Sede A");
        String corte = service(ownerA, bizA, branchA, "Corte", 30, "25000");
        String barba = service(ownerA, bizA, branchA, "Barba", 20, "15000");
        for (String[] p : new String[][] {{anaEmail, ana, anaId}, {betoEmail, beto, betoId}}) {
            String eng = engage(ownerA, bizA, branchA, p[0], p[1]);
            enable(ownerA, eng, corte);
            enable(ownerA, eng, barba);
            schedule(ownerA, branchA, p[2]);
        }
        String bizB = api.createBusiness(ownerB, "Negocio B");
        String branchB = api.createBranch(ownerB, bizB, "Sede B");
        String corteB = service(ownerB, bizB, branchB, "Corte B", 30, "30000");
        enable(ownerB, engage(ownerB, bizB, branchB, anaEmail, ana), corteB);
        schedule(ownerB, branchB, anaId);

        w = new World(ownerA, ownerB, ana, anaId, beto, betoId, branchA, branchB, corte, barba, corteB, anaInd,
                api.userToken("cliente"), api.userToken("cliente2"));
    }

    // ---------------- helpers ----------------

    private String profile(String token, String name) throws Exception {
        api.put(token, "/api/v1/me/professional-profile",
                "{\"displayName\":\"%s\",\"publicProfileEnabled\":true,\"specialties\":[\"BARBERIA\"]}".formatted(name))
                .andExpect(status().isOk());
        return Api.json(api.get(token, "/api/v1/me"), "$.id");
    }

    private String service(String owner, String biz, String branch, String name, int minutes, String price) throws Exception {
        String svc = Api.id(api.post(owner, "/api/v1/businesses/{id}/services",
                "{\"name\":\"%s\",\"durationMinutes\":%d,\"basePrice\":%s}".formatted(name, minutes, price), biz)
                .andExpect(status().isCreated()));
        api.put(owner, "/api/v1/branches/{b}/services/{s}", "{}", branch, svc).andExpect(status().isOk());
        return svc;
    }

    private String engage(String owner, String biz, String branch, String email, String pro) throws Exception {
        api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(email), biz)
                .andExpect(status().isAccepted());
        String eng = Api.json(api.get(pro, "/api/v1/me/engagements"),
                "$[?(@.businessId == '%s')].engagementId".formatted(biz)).replaceAll("[\\[\\]\"]", "");
        api.post(pro, "/api/v1/me/engagements/{id}/accept", "", eng).andExpect(status().isNoContent());
        api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, branch).andExpect(status().isNoContent());
        return eng;
    }

    private void enable(String owner, String eng, String svc) throws Exception {
        api.put(owner, "/api/v1/business-professionals/{id}/services/{s}", "{}", eng, svc).andExpect(status().isNoContent());
    }

    private void schedule(String owner, String branch, String proId) throws Exception {
        recurring(owner, "/api/v1/branches/" + branch + "/work-shifts", proId, "08:00", "12:00");
        recurring(owner, "/api/v1/branches/" + branch + "/availability-rules", proId, "08:00", "12:00");
    }

    private void recurring(String token, String url, String proId, String start, String end) throws Exception {
        String prof = proId == null ? "" : "\"professionalUserId\":\"%s\",".formatted(proId);
        api.post(token, url, "{%s\"weekday\":1,\"startTime\":\"%s\",\"endTime\":\"%s\"}".formatted(prof, start, end))
                .andExpect(status().isCreated());
    }

    private String at(String hhmm) {
        return monday.atTime(LocalTime.parse(hhmm)).atZone(BOGOTA).toOffsetDateTime().toString();
    }

    private String body(String branch, String pro, String startsAt, String... services) {
        String ids = String.join("\",\"", services);
        String p = pro == null ? "" : ",\"professionalUserId\":\"%s\"".formatted(pro);
        return "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"],\"startsAt\":\"%s\"%s}".formatted(branch, ids, startsAt, p);
    }

    private ResultActions book(String token, String json) throws Exception {
        return api.postIdem(token, UUID.randomUUID().toString(), "/api/v1/appointments", json);
    }

    private String bookOk(String token, String json) throws Exception {
        return Api.id(book(token, json).andExpect(status().isCreated()));
    }

    private List<LocalTime> slots(String branch, String service, String pro) throws Exception {
        String res = mvc.perform(get("/api/v1/public/branches/{b}/availability", branch).param("serviceId", service)
                        .param("date", monday.toString()).param("professionalUserId", pro))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> s = JsonPath.read(res, "$.professionals[0].slots");
        return s.stream().map(x -> OffsetDateTime.parse(x).toLocalTime()).toList();
    }

    private ResultActions cancel(String token, String id) throws Exception {
        return api.postIdem(token, UUID.randomUUID().toString(), "/api/v1/appointments/{id}/cancel",
                "{\"reason\":\"prueba\"}", id);
    }

    private static LocalTime t(String s) {
        return LocalTime.parse(s);
    }

    // ---------------- pruebas ----------------

    @Nested
    class Booking {

        @Test
        void confirmedBookingTakesTheSlotAndLeavesHistoryAndOutboxEvent() throws Exception {
            String id = Api.id(book(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("CONFIRMED"))
                    .andExpect(jsonPath("$.totalPrice").value(25000.0))
                    .andExpect(jsonPath("$.items[0].professionalName").value("Ana Estilista"))
                    .andExpect(jsonPath("$.items[0].assignmentMode").value("CUSTOMER_CHOICE"))
                    .andExpect(jsonPath("$.customerEmail").doesNotExist()));
            assertThat(slots(w.branchA(), w.corte(), w.anaId())).doesNotContain(t("08:45"), t("09:00"), t("09:15"))
                    .contains(t("08:30"), t("09:30"));
            assertThat(jdbc.sql("select count(*) from appointment_status_history where appointment_id = cast(:id as uuid)")
                    .param("id", id).query(Integer.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("select count(*) from outbox_event where aggregate_id = :id and event_type = 'APPOINTMENT_CONFIRMED'")
                    .param("id", id).query(Integer.class).single()).isEqualTo(1);
        }

        @Test
        void servicesInOneAppointmentRunInSequenceWithTheSameProfessional() throws Exception {
            book(w.customer(), body(w.branchA(), w.anaId(), at("08:00"), w.corte(), w.barba()))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.items", hasSize(2)))
                    .andExpect(jsonPath("$.items[0].serviceName").value("Corte"))
                    .andExpect(jsonPath("$.items[1].serviceName").value("Barba"))
                    .andExpect(jsonPath("$.items[1].startsAt", containsString("T08:30")))
                    .andExpect(jsonPath("$.endsAt", containsString("T08:50")))
                    .andExpect(jsonPath("$.totalPrice").value(40000.0));
            // La disponibilidad compuesta exige 50 minutos seguidos: 11:15 ya no alcanza antes de las 12.
            String res = mvc.perform(get("/api/v1/public/branches/{b}/availability", w.branchA())
                            .param("serviceId", w.corte()).param("serviceId", w.barba())
                            .param("date", monday.toString()).param("professionalUserId", w.anaId()))
                    .andReturn().getResponse().getContentAsString();
            List<String> s = JsonPath.read(res, "$.professionals[0].slots");
            assertThat(s.getFirst()).contains("T09:00"); // grilla de 15 min tras la cita que termina 08:50
            assertThat(s.getLast()).contains("T11:00");
        }

        @Test
        void automaticAssignmentIsDeterministicAndExplained() throws Exception {
            // Empate (sin carga) -> por nombre: Ana.
            book(w.customer(), body(w.branchA(), null, at("09:00"), w.corte())).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.items[0].professionalName").value("Ana Estilista"))
                    .andExpect(jsonPath("$.items[0].assignmentMode").value("AUTOMATIC"))
                    .andExpect(jsonPath("$.items[0].assignmentReason", containsString("menor carga")));
            // Misma hora: Ana ocupada -> Beto.
            book(w.customer2(), body(w.branchA(), null, at("09:00"), w.corte())).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.items[0].professionalName").value("Beto Barbero"));
            // Otra hora: Beto con 30 min y Ana con 30 min -> empate -> Ana.
            book(w.customer2(), body(w.branchA(), null, at("10:00"), w.corte())).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.items[0].professionalName").value("Ana Estilista"));
            // Nadie libre a las 09:00 -> 409.
            book(w.customer(), body(w.branchA(), null, at("09:00"), w.corte())).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("SLOT_NOT_AVAILABLE"));
        }

        @Test
        void timesOutsidePublishedAvailabilityAndTooFarOrTooSoonAreRejected() throws Exception {
            book(w.customer(), body(w.branchA(), w.anaId(), at("13:00"), w.corte())).andExpect(status().isConflict());
            book(w.customer(), body(w.branchA(), w.anaId(), OffsetDateTime.now(BOGOTA).plusMinutes(5).toString(), w.corte()))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("TOO_SOON"));
            book(w.customer(), body(w.branchA(), w.anaId(), OffsetDateTime.now(BOGOTA).plusDays(120).toString(), w.corte()))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("TOO_FAR"));
        }
    }

    @Nested
    class Concurrency {

        @Test
        void twoCustomersRacingForTheSameSlotOnlyOneWins() throws Exception {
            String json = body(w.branchA(), w.anaId(), at("10:00"), w.corte());
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            List<Future<Integer>> results = new ArrayList<>();
            for (String token : List.of(w.customer(), w.customer2())) {
                results.add(pool.submit(() -> {
                    go.await();
                    return book(token, json).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : results) {
                codes.add(f.get());
            }
            pool.shutdown();
            Collections.sort(codes);
            assertThat(codes).containsExactly(201, 409);
            assertThat(jdbc.sql("""
                    select count(*) from appointment_item i join appointment a on a.id = i.appointment_id
                    where a.branch_id = cast(:b as uuid) and i.occupies
                    """).param("b", w.branchA()).query(Integer.class).single()).isEqualTo(1);
        }

        @Test
        void sameIdempotencyKeyReturnsTheSameAppointmentAndAnotherBodyIsRejected() throws Exception {
            String key = UUID.randomUUID().toString();
            String json = body(w.branchA(), w.anaId(), at("09:00"), w.corte());
            String first = Api.id(api.postIdem(w.customer(), key, "/api/v1/appointments", json).andExpect(status().isCreated()));
            String again = Api.id(api.postIdem(w.customer(), key, "/api/v1/appointments", json).andExpect(status().isCreated()));
            assertThat(again).isEqualTo(first);
            api.postIdem(w.customer(), key, "/api/v1/appointments", body(w.branchA(), w.anaId(), at("10:00"), w.corte()))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
            api.postIdem(w.customer(), null, "/api/v1/appointments", json)
                    .andExpect(status().isPreconditionRequired()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
            api.get(w.customer(), "/api/v1/me/appointments").andExpect(jsonPath("$", hasSize(1)));
        }

        @Test
        void expiredHoldsReleaseTheSlot() throws Exception {
            String held = Api.id(api.postIdem(w.customer(), UUID.randomUUID().toString(), "/api/v1/appointments",
                    body(w.branchA(), w.anaId(), at("11:00"), w.corte()).replace("}", ",\"hold\":true}"))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("HELD"))
                    .andExpect(jsonPath("$.holdExpiresAt").exists()));
            book(w.customer2(), body(w.branchA(), w.anaId(), at("11:00"), w.corte())).andExpect(status().isConflict());
            jdbc.sql("update appointment set hold_expires_at = now() - interval '1 minute' where id = cast(:id as uuid)")
                    .param("id", held).update();
            api.post(w.customer(), "/api/v1/appointments/{id}/confirm", "", held)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_EXPIRED"));
            book(w.customer2(), body(w.branchA(), w.anaId(), at("11:00"), w.corte())).andExpect(status().isCreated());
            api.get(w.customer(), "/api/v1/appointments/{id}", held).andExpect(jsonPath("$.status").value("EXPIRED"));
        }
    }

    @Nested
    class Contexts {

        @Test
        void aBookingInOneAgendaIsNotOfferedInHerOtherAgendasButEachStaysInItsOwnContext() throws Exception {
            bookOk(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            // La persona no puede estar en dos lugares: esa hora ya no se ofrece en B ni en su espacio independiente.
            book(w.customer2(), body(w.branchB(), w.anaId(), at("09:00"), w.corteB())).andExpect(status().isConflict());
            book(w.customer(), "{\"independentProfessionalUserId\":\"%s\",\"serviceIds\":[\"%s\"],\"startsAt\":\"%s\"}"
                    .formatted(w.anaId(), w.anaIndependentService(), at("09:00"))).andExpect(status().isConflict());
            assertThat(slots(w.branchB(), w.corteB(), w.anaId())).doesNotContain(t("09:00"), t("08:45"))
                    .contains(t("08:30"), t("09:30"));
            bookOk(w.customer2(), body(w.branchB(), w.anaId(), at("10:00"), w.corteB()));
            bookOk(w.customer(), "{\"independentProfessionalUserId\":\"%s\",\"serviceIds\":[\"%s\"],\"startsAt\":\"%s\"}"
                    .formatted(w.anaId(), w.anaIndependentService(), at("11:00")));
            // Ana ve sus tres citas y advertencias privadas; los negocios solo ven la suya.
            api.get(w.ana(), "/api/v1/me/agenda?from={f}&to={t}", monday, monday)
                    .andExpect(jsonPath("$.entries[?(@.kind == 'APPOINTMENT')]", hasSize(3)))
                    // Cada cita trae su id para abrir el detalle, y el nombre del cliente (vista privada de Ana).
                    .andExpect(jsonPath("$.entries[?(@.kind == 'APPOINTMENT' && @.sourceId)]", hasSize(3)))
                    .andExpect(jsonPath("$.entries[?(@.kind == 'APPOINTMENT')].reason", everyItem(containsString(" · "))))
                    .andExpect(jsonPath("$.warnings", hasSize(3)));
            String a = api.get(w.ownerA(), "/api/v1/branches/{b}/appointments?date={d}", w.branchA(), monday)
                    .andExpect(jsonPath("$", hasSize(1))).andReturn().getResponse().getContentAsString();
            assertThat(a).doesNotContain("Corte B", "domicilio", "Negocio B");
            // Calendario de la sede para el negocio: solo lo de esta sede, por profesional; nada de B ni del espacio propio.
            String cal = api.get(w.ownerA(), "/api/v1/branches/{b}/agenda?from={f}&to={t}", w.branchA(), monday, monday)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.entries[?(@.kind == 'APPOINTMENT')]", hasSize(1)))
                    .andExpect(jsonPath("$.entries[?(@.kind == 'APPOINTMENT')].sourceId", everyItem(org.hamcrest.Matchers.notNullValue())))
                    .andExpect(jsonPath("$.professionals[?(@.userId == '%s')]".formatted(w.anaId()), hasSize(1)))
                    .andReturn().getResponse().getContentAsString();
            assertThat(cal).doesNotContain("Corte B", "Negocio B", "Independiente");
            api.get(w.ownerB(), "/api/v1/branches/{b}/agenda?from={f}&to={t}", w.branchA(), monday, monday)
                    .andExpect(status().is4xxClientError());
            api.get(w.customer(), "/api/v1/branches/{b}/agenda?from={f}&to={t}", w.branchA(), monday, monday)
                    .andExpect(status().is4xxClientError());
            api.get(w.ana(), "/api/v1/me/independent-workspace/appointments?date={d}", monday)
                    .andExpect(jsonPath("$", hasSize(1)));
        }

        @Test
        void appointmentsAreVisibleOnlyToTheCustomerTheContextStaffAndTheAssignedProfessional() throws Exception {
            String id = bookOk(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            api.get(w.customer(), "/api/v1/appointments/{id}", id).andExpect(status().isOk())
                    .andExpect(jsonPath("$.customerEmail").doesNotExist());
            api.get(w.ownerA(), "/api/v1/appointments/{id}", id).andExpect(status().isOk())
                    .andExpect(jsonPath("$.customerEmail", containsString("@test.local")));
            api.get(w.ana(), "/api/v1/appointments/{id}", id).andExpect(status().isOk());
            api.get(w.ownerB(), "/api/v1/appointments/{id}", id).andExpect(status().isNotFound());
            api.get(w.customer2(), "/api/v1/appointments/{id}", id).andExpect(status().isNotFound());
            api.get(w.beto(), "/api/v1/appointments/{id}", id).andExpect(status().isNotFound());
            api.get(w.ownerB(), "/api/v1/branches/{b}/appointments?date={d}", w.branchA(), monday)
                    .andExpect(status().isNotFound());
            cancel(w.ownerB(), id).andExpect(status().isNotFound());
            api.post(w.customer2(), "/api/v1/appointments/{id}/status", "{\"status\":\"CHECKED_IN\"}", id)
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    class Lifecycle {

        @Test
        void customerCancellationFreesTheSlotAndRespectsThePolicy() throws Exception {
            String id = bookOk(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            cancel(w.customer(), id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED_BY_CUSTOMER"));
            assertThat(slots(w.branchA(), w.corte(), w.anaId())).contains(t("09:00"));

            // Politica estricta: 7 dias. El cliente ya no puede cancelar en linea; la sede si.
            api.put(w.ownerA(), "/api/v1/branches/{b}/booking-policy",
                    "{\"minNoticeMinutes\":60,\"cancellationCutoffMinutes\":10080,\"holdMinutes\":10}", w.branchA())
                    .andExpect(status().isOk());
            String id2 = bookOk(w.customer(), body(w.branchA(), w.anaId(), at("10:00"), w.corte()));
            cancel(w.customer(), id2).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("CANCELLATION_WINDOW_CLOSED"));
            cancel(w.ownerA(), id2).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED_BY_BUSINESS"));
            assertThat(jdbc.sql("select count(*) from outbox_event where aggregate_id = :id and event_type = 'APPOINTMENT_CANCELLED'")
                    .param("id", id2).query(Integer.class).single()).isEqualTo(1);
        }

        @Test
        void rescheduleCreatesANewAppointmentAndKeepsTheOriginalAsHistory() throws Exception {
            String id = bookOk(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            String newId = Api.id(api.postIdem(w.customer(), UUID.randomUUID().toString(), "/api/v1/appointments/{id}/reschedule",
                            "{\"startsAt\":\"%s\"}".formatted(at("09:15")), id)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("CONFIRMED"))
                    .andExpect(jsonPath("$.rescheduledFromId").value(id))
                    .andExpect(jsonPath("$.startsAt", containsString("T09:15"))));
            assertThat(newId).isNotEqualTo(id);
            api.get(w.customer(), "/api/v1/appointments/{id}", id).andExpect(jsonPath("$.status").value("RESCHEDULED"));
            assertThat(slots(w.branchA(), w.corte(), w.anaId())).contains(t("08:30")).doesNotContain(t("09:00"));
        }

        @Test
        void staffDrivesTheVisitAndTransitionsAreValidated() throws Exception {
            String id = bookOk(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            api.post(w.customer(), "/api/v1/appointments/{id}/status", "{\"status\":\"CHECKED_IN\"}", id)
                    .andExpect(status().isNotFound());
            api.post(w.ownerA(), "/api/v1/appointments/{id}/status", "{\"status\":\"NO_SHOW\"}", id)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_SHOW_TOO_EARLY"));
            api.post(w.ownerA(), "/api/v1/appointments/{id}/status", "{\"status\":\"COMPLETED\"}", id)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
            for (String s : List.of("CHECKED_IN", "IN_PROGRESS", "COMPLETED")) {
                api.post(w.ownerA(), "/api/v1/appointments/{id}/status", "{\"status\":\"%s\"}".formatted(s), id)
                        .andExpect(status().isOk()).andExpect(jsonPath("$.status").value(s));
            }
            cancel(w.customer(), id).andExpect(status().isConflict());
            assertThat(jdbc.sql("select count(*) from appointment_status_history where appointment_id = cast(:id as uuid)")
                    .param("id", id).query(Integer.class).single()).isEqualTo(4);
        }

        @Test
        void staffCanReassignToAnotherFreeProfessionalOfTheBranch() throws Exception {
            String id = bookOk(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            String item = Api.json(api.get(w.ownerA(), "/api/v1/appointments/{id}", id), "$.items[0].id");
            api.put(w.ownerA(), "/api/v1/appointments/{id}/items/{item}/professional",
                    "{\"professionalUserId\":\"%s\"}".formatted(w.betoId()), id, item)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].professionalName").value("Beto Barbero"))
                    .andExpect(jsonPath("$.items[0].assignmentMode").value("STAFF"));
            assertThat(slots(w.branchA(), w.corte(), w.anaId())).contains(t("09:00"));
            // Beto ya no esta libre a esa hora; reasignar de vuelta a Ana si, porque quedo libre.
            String other = bookOk(w.customer2(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            String item2 = Api.json(api.get(w.ownerA(), "/api/v1/appointments/{id}", other), "$.items[0].id");
            api.put(w.ownerA(), "/api/v1/appointments/{id}/items/{item}/professional",
                    "{\"professionalUserId\":\"%s\"}".formatted(w.betoId()), other, item2)
                    .andExpect(status().isConflict());
        }
    }

    /** Fase 11: cerrar y reabrir una sede. Las citas tomadas no se cancelan solas; la sede deja de recibir reservas. */
    @Nested
    class BranchClosure {

        @Test
        void aTemporarilyClosedBranchStopsTakingBookingsButKeepsExistingOnesAndReopensInOneClick() throws Exception {
            String appt = bookOk(w.customer(), body(w.branchA(), w.anaId(), at("09:00"), w.corte()));
            api.get(w.ownerA(), "/api/v1/branches/{id}/closure-impact", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.futureAppointments").value(1)).andExpect(jsonPath("$.customers").value(1));
            // Otro negocio no ve ni cierra esta sede.
            api.post(w.ownerB(), "/api/v1/branches/{id}/close", "{\"permanent\":false}", w.branchA()).andExpect(status().isNotFound());
            api.post(w.ownerA(), "/api/v1/branches/{id}/close", "{\"permanent\":false,\"reopensOn\":\"%s\",\"reason\":\"Remodelación\"}"
                    .formatted(monday.plusDays(14)), w.branchA())
                    .andExpect(status().isOk()).andExpect(jsonPath("$.branch.status").value("TEMPORARILY_CLOSED"))
                    .andExpect(jsonPath("$.impact.futureAppointments").value(1));

            // Sin franjas ni reservas nuevas (tampoco para las agendas de sus profesionales en esa sede).
            mvc.perform(get("/api/v1/public/branches/{b}/availability", w.branchA()).param("serviceId", w.corte())
                    .param("date", monday.toString())).andExpect(status().isNotFound());
            book(w.customer2(), body(w.branchA(), w.betoId(), at("10:00"), w.corte())).andExpect(status().isNotFound());
            // La ficha publica muestra el aviso en vez de error, y no sale en Explorar.
            mvc.perform(get("/api/v1/public/branches/{b}", w.branchA())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("TEMPORARILY_CLOSED"))
                    .andExpect(jsonPath("$.reopensOn").value(monday.plusDays(14).toString()))
                    .andExpect(jsonPath("$.closureReason").value("Remodelación"));
            String slug = Api.json(api.get(w.ownerA(), "/api/v1/branches/{id}", w.branchA()), "$.slug");
            mvc.perform(get("/api/v1/public/branch-links/{s}", slug)).andExpect(jsonPath("$.branchId").value(w.branchA()));
            String found = mvc.perform(get("/api/v1/public/search/branches").param("q", "Sede A"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(found).doesNotContain(w.branchA());

            // La cita sigue confirmada: nunca se cancela automaticamente.
            api.get(w.customer(), "/api/v1/appointments/{id}", appt).andExpect(jsonPath("$.status").value("CONFIRMED"));
            // Aviso a los clientes: uno por cliente aunque el negocio repita el envio.
            api.post(w.ownerA(), "/api/v1/branches/{id}/closure-notice", "{\"message\":\"Te esperamos en la Sede B\"}", w.branchA())
                    .andExpect(jsonPath("$.notified").value(1));
            api.post(w.ownerA(), "/api/v1/branches/{id}/closure-notice", "{}", w.branchA()).andExpect(jsonPath("$.notified").value(1));
            assertThat(jdbc.sql("select count(*) from outbox_event where aggregate_id = :b and event_type = 'BRANCH_CLOSURE_NOTICE'")
                    .param("b", w.branchA()).query(Integer.class).single()).isEqualTo(1);

            api.post(w.ownerA(), "/api/v1/branches/{id}/reopen", "", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.reopensOn").isEmpty());
            assertThat(slots(w.branchA(), w.corte(), w.betoId())).contains(t("10:00"));
        }

        @Test
        void closingForGoodNeedsTheBranchNameAndOnlyThePlatformCanReopen() throws Exception {
            api.post(w.ownerA(), "/api/v1/branches/{id}/close", "{\"permanent\":true,\"confirmation\":\"otra\"}", w.branchA())
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("CLOSURE_CONFIRMATION_REQUIRED"));
            api.post(w.ownerA(), "/api/v1/branches/{id}/close", "{\"permanent\":true,\"confirmation\":\"sede a\"}", w.branchA())
                    .andExpect(status().isOk()).andExpect(jsonPath("$.branch.status").value("CLOSED"));
            mvc.perform(get("/api/v1/public/branches/{b}", w.branchA())).andExpect(jsonPath("$.status").value("CLOSED"))
                    .andExpect(jsonPath("$.team", hasSize(0)));
            api.post(w.ownerA(), "/api/v1/branches/{id}/reopen", "", w.branchA()).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("BRANCH_CLOSED_PERMANENTLY"));
            api.post(w.ownerB(), "/api/v1/branches/{id}/reopen", "", w.branchA()).andExpect(status().isNotFound());
            // El historial se conserva: la sede sigue en el panel del negocio.
            api.get(w.ownerA(), "/api/v1/branches/{id}", w.branchA()).andExpect(jsonPath("$.status").value("CLOSED"));
            // Plataforma la ve en su lista y la reabre.
            String admin = api.userToken("plataforma");
            jdbc.sql("insert into user_role_assignment (id, user_id, role_code, scope_type) values (:id, :u, 'PLATFORM_ADMIN', 'PLATFORM')")
                    .param("id", UUID.randomUUID()).param("u", UUID.fromString(Api.json(api.get(admin, "/api/v1/me"), "$.id"))).update();
            assertThat(api.get(admin, "/api/v1/platform/branches/closed").andReturn().getResponse().getContentAsString())
                    .contains(w.branchA());
            api.post(admin, "/api/v1/branches/{id}/reopen", "", w.branchA()).andExpect(jsonPath("$.status").value("ACTIVE"));
        }

        @Test
        void theReopeningDateOnlyRemindsTheBusinessItNeverReopensByItself() throws Exception {
            api.post(w.ownerA(), "/api/v1/branches/{id}/close", "{\"permanent\":false,\"reopensOn\":\"%s\"}"
                    .formatted(LocalDate.now(BOGOTA).plusDays(1)), w.branchA()).andExpect(status().isOk());
            api.post(w.ownerA(), "/api/v1/branches/{id}/close", "{\"permanent\":false,\"reopensOn\":\"%s\"}"
                    .formatted(LocalDate.now(BOGOTA)), w.branchA()).andExpect(jsonPath("$.code").value("INVALID_REOPEN_DATE"));
            jdbc.sql("update branch set reopens_on = current_date - 1 where id = cast(:b as uuid)").param("b", w.branchA()).update();
            closures.remindDueReopenings();
            closures.remindDueReopenings();
            assertThat(jdbc.sql("select count(*) from outbox_event where aggregate_id = :b and event_type = 'BRANCH_REOPEN_DUE'")
                    .param("b", w.branchA()).query(Integer.class).single()).isEqualTo(1);
            api.get(w.ownerA(), "/api/v1/branches/{id}", w.branchA()).andExpect(jsonPath("$.status").value("TEMPORARILY_CLOSED"));
        }

        @Test
        void theBusinessEditsItsBranchWithTheSameRulesAsWhenCreatingIt() throws Exception {
            api.patch(w.ownerA(), "/api/v1/branches/{id}", "0", """
                    {"name":"Sede A Norte","addressLine":"Cra 15 # 93-20","city":"Medellín","phone":"+57 300 123 4567",
                     "latitude":4.676,"longitude":-74.048}""", w.branchA())
                    .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Sede A Norte"))
                    .andExpect(jsonPath("$.addressLine").value("Cra 15 # 93-20")).andExpect(jsonPath("$.phone").value("+573001234567"))
                    .andExpect(jsonPath("$.latitude").value(4.676));
            mvc.perform(get("/api/v1/public/branches/{b}", w.branchA())).andExpect(jsonPath("$.name").value("Sede A Norte"))
                    .andExpect(jsonPath("$.phone").value("+573001234567"));
            api.patch(w.ownerA(), "/api/v1/branches/{id}", "1", "{\"addressLine\":\" \"}", w.branchA())
                    .andExpect(jsonPath("$.code").value("ADDRESS_REQUIRED"));
            api.patch(w.ownerA(), "/api/v1/branches/{id}", "1", "{\"phone\":\"12ab\"}", w.branchA())
                    .andExpect(jsonPath("$.code").value("INVALID_PHONE"));
            api.patch(w.ownerA(), "/api/v1/branches/{id}", "1", "{\"latitude\":120,\"longitude\":1}", w.branchA())
                    .andExpect(jsonPath("$.code").value("INVALID_LOCATION"));
            api.patch(w.ownerB(), "/api/v1/branches/{id}", "1", "{\"name\":\"Robada\"}", w.branchA()).andExpect(status().isNotFound());
        }
    }
}
