package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.support.Api;
import co.stylemap.support.MutableClock;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Reservar o tomar turno desde el perfil del profesional: una agenda por espacio (independiente y cada sede),
 * franjas a domicilio o en su lugar, la direccion del lugar solo para quien reservo, y su fila propia del dia.
 * El reloj es controlado: el "ahora" es el domingo anterior al proximo lunes, a las 12:00 de Bogota.
 */
@Import({TestcontainersConfiguration.class, ProfessionalAgendasIntegrationTests.ClockConfig.class})
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ProfessionalAgendasIntegrationTests {

    static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    static final LocalDate MONDAY = LocalDate.now(BOGOTA).plusDays(2).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    static final Instant SUNDAY_NOON = MONDAY.minusDays(1).atTime(12, 0).atZone(BOGOTA).toInstant();

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(SUNDAY_NOON);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired MutableClock clock;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;
    @Autowired co.stylemap.notifications.application.NotificationService notifications;
    @Autowired co.stylemap.notifications.application.NotificationWorker worker;
    Api api;

    String owner;
    String ana;
    String anaId;
    String branch;
    String corte;
    String anaService;
    String customer;
    String engagement;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(SUNDAY_NOON);
        api = new Api(mvc);
        limiter.reset();
        owner = api.userToken("owner");
        String anaEmail = api.newUser("ana");
        ana = api.login(anaEmail);
        api.put(ana, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Ana Estilista\",\"publicProfileEnabled\":true,\"specialties\":[\"BARBERIA\"]}")
                .andExpect(status().isOk());
        anaId = Api.json(api.get(ana, "/api/v1/me"), "$.id");
        api.post(ana, "/api/v1/me/independent-workspace", "{\"displayName\":\"Ana por su cuenta\"}")
                .andExpect(status().isCreated());
        anaService = Api.id(api.post(ana, "/api/v1/me/independent-workspace/services",
                "{\"name\":\"Corte independiente\",\"durationMinutes\":30,\"price\":40000}").andExpect(status().isCreated()));
        api.put(ana, "/api/v1/me/independent-workspace/booking-policy",
                "{\"minNoticeMinutes\":0,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}").andExpect(status().isOk());
        // Lunes: 08-10 en su lugar, 10-12 a domicilio.
        rule(ana, "/api/v1/me/independent-workspace/availability-rules", null, "08:00", "10:00", "AT_PLACE")
                .andExpect(status().isCreated());
        rule(ana, "/api/v1/me/independent-workspace/availability-rules", null, "10:00", "12:00", "AT_HOME")
                .andExpect(status().isCreated());
        api.put(ana, "/api/v1/me/independent-workspace/place",
                "{\"placeAddress\":\"Calle 1 # 2-3\",\"placeReference\":\"Apto 401\",\"homeServiceArea\":\"Chapinero\"}")
                .andExpect(status().isOk());

        String biz = api.createBusiness(owner, "Negocio A");
        branch = api.createBranch(owner, biz, "Sede A");
        corte = Api.id(api.post(owner, "/api/v1/businesses/{id}/services",
                "{\"name\":\"Corte\",\"durationMinutes\":30,\"basePrice\":25000}", biz).andExpect(status().isCreated()));
        api.put(owner, "/api/v1/branches/{b}/services/{s}", "{}", branch, corte).andExpect(status().isOk());
        api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(anaEmail), biz)
                .andExpect(status().isAccepted());
        String eng = Api.json(api.get(ana, "/api/v1/me/engagements"),
                "$[?(@.businessId == '%s')].engagementId".formatted(biz)).replaceAll("[\\[\\]\"]", "");
        api.post(ana, "/api/v1/me/engagements/{id}/accept", "", eng).andExpect(status().isNoContent());
        engagement = eng;
        api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, branch).andExpect(status().isNoContent());
        api.put(owner, "/api/v1/business-professionals/{id}/services/{s}", "{}", eng, corte).andExpect(status().isNoContent());
        api.post(owner, "/api/v1/branches/" + branch + "/work-shifts",
                "{\"professionalUserId\":\"%s\",\"weekday\":1,\"startTime\":\"13:00\",\"endTime\":\"17:00\"}".formatted(anaId))
                .andExpect(status().isCreated());
        rule(owner, "/api/v1/branches/" + branch + "/availability-rules", anaId, "13:00", "17:00", null)
                .andExpect(status().isCreated());
        api.put(owner, "/api/v1/branches/{b}/booking-policy",
                "{\"minNoticeMinutes\":0,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}", branch)
                .andExpect(status().isOk());
        customer = api.userToken("cliente");
    }

    private ResultActions rule(String token, String url, String proId, String start, String end, String mode)
            throws Exception {
        String prof = proId == null ? "" : "\"professionalUserId\":\"%s\",".formatted(proId);
        String m = mode == null ? "" : ",\"serviceMode\":\"%s\"".formatted(mode);
        return api.post(token, url, "{%s\"weekday\":1,\"startTime\":\"%s\",\"endTime\":\"%s\"%s}".formatted(prof, start, end, m));
    }

    private String at(String hhmm) {
        return MONDAY.atTime(LocalTime.parse(hhmm)).atZone(BOGOTA).toOffsetDateTime().toString();
    }

    private List<LocalTime> independentSlots(String mode) throws Exception {
        var req = get("/api/v1/public/professionals/{id}/independent-availability", anaId)
                .param("serviceId", anaService).param("date", MONDAY.toString());
        if (mode != null) {
            req = req.param("mode", mode);
        }
        String res = mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> s = JsonPath.read(res, "$.professionals[0].slots");
        return s.stream().map(x -> OffsetDateTime.parse(x).toLocalTime()).toList();
    }

    private ResultActions bookIndependent(String token, String startsAt, String mode, String address) throws Exception {
        String extra = (mode == null ? "" : ",\"serviceMode\":\"%s\"".formatted(mode))
                + (address == null ? "" : ",\"serviceAddress\":\"%s\"".formatted(address));
        return api.postIdem(token, UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"independentProfessionalUserId\":\"%s\",\"serviceIds\":[\"%s\"],\"startsAt\":\"%s\"%s}"
                        .formatted(anaId, anaService, startsAt, extra));
    }

    private ResultActions bookBranch(String token, String startsAt) throws Exception {
        return api.postIdem(token, UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"],\"professionalUserId\":\"%s\",\"startsAt\":\"%s\"}"
                        .formatted(branch, corte, anaId, startsAt));
    }

    @Test
    void theProfileListsHerIndependentAgendaWithItsModesAndEachBranchWhereSheWorks() throws Exception {
        mvc.perform(get("/api/v1/public/professionals/{id}/agendas", anaId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.agendas", hasSize(2)))
                .andExpect(jsonPath("$.agendas[0].type").value("INDEPENDENT"))
                .andExpect(jsonPath("$.agendas[0].serviceModes", containsInAnyOrder("AT_HOME", "AT_PLACE")))
                .andExpect(jsonPath("$.agendas[0].homeServiceArea").value("Chapinero"))
                .andExpect(jsonPath("$.agendas[1].type").value("BUSINESS_BRANCH"))
                .andExpect(jsonPath("$.agendas[1].branchId").value(branch))
                .andExpect(jsonPath("$.agendas[1].businessName").value("Negocio A"));
        // La direccion del lugar no es publica.
        String body = mvc.perform(get("/api/v1/public/professionals/{id}/agendas", anaId)).andReturn().getResponse()
                .getContentAsString();
        assertThat(body).doesNotContain("Calle 1", "Apto 401");
    }

    @Test
    void sheChoosesWhichHoursAreAtHomeAndWhichAtHerPlace() throws Exception {
        assertThat(independentSlots("AT_PLACE")).startsWith(LocalTime.of(8, 0)).endsWith(LocalTime.of(9, 30));
        assertThat(independentSlots("AT_HOME")).startsWith(LocalTime.of(10, 0)).endsWith(LocalTime.of(11, 30));
        bookIndependent(customer, at("10:00"), null, null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("SERVICE_MODE_REQUIRED"));
        bookIndependent(customer, at("10:00"), "AT_HOME", null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("SERVICE_ADDRESS_REQUIRED"));
        bookIndependent(customer, at("10:00"), "AT_PLACE", null).andExpect(status().isConflict());
        bookIndependent(customer, at("10:00"), "AT_HOME", "Carrera 9 # 80-10").andExpect(status().isCreated())
                .andExpect(jsonPath("$.serviceMode").value("AT_HOME"))
                .andExpect(jsonPath("$.serviceAddress").value("Carrera 9 # 80-10"))
                .andExpect(jsonPath("$.placeAddress").doesNotExist());
        bookIndependent(customer, at("08:00"), "AT_PLACE", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.placeAddress").value("Calle 1 # 2-3 · Apto 401"));
        // La modalidad no aplica a la agenda de un negocio.
        rule(owner, "/api/v1/branches/" + branch + "/availability-rules", anaId, "17:00", "18:00", "AT_HOME")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("SERVICE_MODE_NOT_ALLOWED"));
    }

    @Test
    void anHourTakenInOneAgendaIsNotOfferedInTheOther() throws Exception {
        // Una franja a domicilio que se cruza con su jornada en el negocio (13-17).
        rule(ana, "/api/v1/me/independent-workspace/availability-rules", null, "14:00", "16:00", null)
                .andExpect(status().isCreated());
        bookBranch(customer, at("14:00")).andExpect(status().isCreated());
        assertThat(independentSlots("AT_HOME")).doesNotContain(LocalTime.of(14, 0), LocalTime.of(13, 45))
                .contains(LocalTime.of(14, 30));
        String other = api.userToken("otro");
        bookIndependent(other, at("14:00"), "AT_HOME", "Carrera 9 # 80-10").andExpect(status().isConflict());
        bookIndependent(other, at("15:00"), "AT_HOME", "Carrera 9 # 80-10").andExpect(status().isCreated());
        String branchSlots = mvc.perform(get("/api/v1/public/branches/{b}/availability", branch)
                        .param("serviceId", corte).param("date", MONDAY.toString()).param("professionalUserId", anaId))
                .andReturn().getResponse().getContentAsString();
        List<String> s = JsonPath.read(branchSlots, "$.professionals[0].slots");
        assertThat(s.stream().map(x -> OffsetDateTime.parse(x).toLocalTime()))
                .doesNotContain(LocalTime.of(15, 0)).contains(LocalTime.of(16, 0));
    }

    @Test
    void herOwnQueueOpensForTheDayAndOnlySheOperatesIt() throws Exception {
        clock.set(MONDAY.atTime(8, 30).atZone(BOGOTA).toInstant());
        String join = "{\"independentProfessionalUserId\":\"%s\",\"serviceIds\":[\"%s\"]}".formatted(anaId, anaService);
        mvc.perform(get("/api/v1/public/professionals/{id}/queue", anaId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.accepting").value(false)).andExpect(jsonPath("$.status").value("CLOSED"));
        api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/queue-tickets", join)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("QUEUE_NOT_ACCEPTING"));

        api.put(ana, "/api/v1/me/independent-workspace/queue/status", "{\"status\":\"OPEN\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.status").value("OPEN"))
                .andExpect(jsonPath("$.professionals", hasSize(1)));
        String ticket = Api.id(api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/queue-tickets", join)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.number").value(1))
                .andExpect(jsonPath("$.branchId").doesNotExist())
                .andExpect(jsonPath("$.independentProfessionalUserId").value(anaId))
                .andExpect(jsonPath("$.placeAddress").value("Calle 1 # 2-3 · Apto 401")));
        api.postIdem(ana, UUID.randomUUID().toString(), "/api/v1/queue-tickets", join)
                .andExpect(status().isUnprocessableContent());
        // El negocio no ve ni opera la fila propia de Ana.
        api.get(owner, "/api/v1/queue-tickets/{id}", ticket).andExpect(status().isNotFound());
        api.post(ana, "/api/v1/me/independent-workspace/queue/call-next", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CALLED"))
                .andExpect(jsonPath("$.customerName").exists());
        api.post(ana, "/api/v1/queue-tickets/{id}/start", "", ticket).andExpect(status().isOk());
        api.post(ana, "/api/v1/queue-tickets/{id}/finish", "", ticket).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        // Al dia siguiente la fila ya no esta abierta: se abre cada dia.
        clock.set(MONDAY.plusDays(1).atTime(8, 30).atZone(BOGOTA).toInstant());
        mvc.perform(get("/api/v1/public/professionals/{id}/queue", anaId))
                .andExpect(jsonPath("$.accepting").value(false)).andExpect(jsonPath("$.status").value("CLOSED"));
    }

    @Test
    void theBusinessSetsWhichServicesEachProfessionalDoesAndThePriceShowsInTheCatalog() throws Exception {
        api.get(owner, "/api/v1/business-professionals/{id}/services", engagement).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].enabled").value(true))
                .andExpect(jsonPath("$[0].priceOverride").doesNotExist());
        api.put(owner, "/api/v1/business-professionals/{id}/services/{s}", "{\"priceOverride\":32000,\"durationOverride\":40}",
                engagement, corte).andExpect(status().isNoContent());
        api.get(owner, "/api/v1/business-professionals/{id}/services", engagement)
                .andExpect(jsonPath("$[0].priceOverride").value(32000.0)).andExpect(jsonPath("$[0].durationOverride").value(40));
        mvc.perform(get("/api/v1/public/branches/{b}/catalog", branch))
                .andExpect(jsonPath("$[0].professionals[0].price").value(32000.0));
        // Otro usuario no ve los servicios del vinculo.
        api.get(customer, "/api/v1/business-professionals/{id}/services", engagement).andExpect(status().isNotFound());
    }

    @Test
    void theProfessionalListsOnlyHerBranchesWithAQueue() throws Exception {
        jdbc.sql("update branch set queue_enabled = true where id = cast(:b as uuid)").param("b", branch).update();
        api.get(ana, "/api/v1/me/queue-branches").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].branchId").value(branch)).andExpect(jsonPath("$[0].businessName").value("Negocio A"));
        jdbc.sql("update branch set queue_enabled = false where id = cast(:b as uuid)").param("b", branch).update();
        api.get(ana, "/api/v1/me/queue-branches").andExpect(jsonPath("$", hasSize(0)));
        api.get(customer, "/api/v1/me/queue-branches").andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void aCustomerIsWarnedAboutCrossedBookingsButNothingIsCancelled() throws Exception {
        // Otra profesional independiente (Bea), lunes 08-12.
        String bea = api.login(api.newUser("bea"));
        api.put(bea, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Bea Unas\",\"publicProfileEnabled\":true,\"specialties\":[\"BARBERIA\"]}")
                .andExpect(status().isOk());
        String beaId = Api.json(api.get(bea, "/api/v1/me"), "$.id");
        api.post(bea, "/api/v1/me/independent-workspace", "{\"displayName\":\"Bea por su cuenta\"}").andExpect(status().isCreated());
        String beaService = Api.id(api.post(bea, "/api/v1/me/independent-workspace/services",
                "{\"name\":\"Unas\",\"durationMinutes\":30,\"price\":30000}").andExpect(status().isCreated()));
        api.put(bea, "/api/v1/me/independent-workspace/booking-policy",
                "{\"minNoticeMinutes\":0,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}").andExpect(status().isOk());
        rule(bea, "/api/v1/me/independent-workspace/availability-rules", null, "08:00", "12:00", null).andExpect(status().isCreated());

        String first = Api.id(bookIndependent(customer, at("10:00"), "AT_HOME", "Carrera 7 # 80-10").andExpect(status().isCreated()));
        // Antes de reservar con Bea a las 10:15, la web/app consulta los cruces del cliente para pedir reconfirmacion.
        api.get(customer, "/api/v1/me/schedule-conflicts?startsAt=" + at("10:15")
                        + "&endsAt=" + at("10:45"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overlaps", hasSize(1)))
                .andExpect(jsonPath("$.overlaps[0].kind").value("APPOINTMENT"))
                .andExpect(jsonPath("$.overlaps[0].id").value(first))
                .andExpect(jsonPath("$.overlaps[0].place").value("Ana por su cuenta"));
        // Otro cliente no ve los cruces de este.
        api.get(owner, "/api/v1/me/schedule-conflicts?startsAt=" + at("10:15")
                        + "&endsAt=" + at("10:45"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overlaps", hasSize(0)));

        // Reconfirmo: la reserva NO se bloquea y queda un aviso de cruce.
        String second = Api.id(api.postIdem(customer, UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"independentProfessionalUserId\":\"%s\",\"serviceIds\":[\"%s\"],\"startsAt\":\"%s\"}"
                        .formatted(beaId, beaService, at("10:15"))).andExpect(status().isCreated()));
        assertThat(jdbc.sql("select count(*) from outbox_event where event_type = 'APPOINTMENT_OVERLAP_BOOKED' and aggregate_id = :id")
                .param("id", second).query(Integer.class).single()).isEqualTo(1);

        // Aviso previo: 30 minutos antes de la primera cita, un solo aviso que nombra la otra.
        clock.set(MONDAY.atTime(9, 20).atZone(BOGOTA).toInstant());
        assertThat(notifications.scheduleOverlapReminders(java.time.Duration.ofMinutes(30))).isZero();
        clock.set(MONDAY.atTime(9, 31).atZone(BOGOTA).toInstant());
        assertThat(notifications.scheduleOverlapReminders(java.time.Duration.ofMinutes(30))).isEqualTo(1);
        assertThat(notifications.scheduleOverlapReminders(java.time.Duration.ofMinutes(30))).isZero();
        clock.set(MONDAY.atTime(9, 50).atZone(BOGOTA).toInstant());
        assertThat(notifications.scheduleOverlapReminders(java.time.Duration.ofMinutes(30))).isZero(); // la de 10:15 ya se nombro

        while (worker.processBatch(50) > 0) {
            // entrega los avisos pendientes
        }
        String inbox = api.get(customer, "/api/v1/me/notifications?limit=50").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(inbox).contains("Tienes citas cruzadas").contains("Tu nueva cita se cruza con otra")
                .contains("tu cita en Bea por su cuenta (").contains("tu cita en Ana por su cuenta (");

        // Nada se cancela automaticamente.
        assertThat(jdbc.sql("select count(*) from appointment where id in (cast(:a as uuid), cast(:b as uuid)) and status = 'CONFIRMED'")
                .param("a", first).param("b", second).query(Integer.class).single()).isEqualTo(2);
    }
}
