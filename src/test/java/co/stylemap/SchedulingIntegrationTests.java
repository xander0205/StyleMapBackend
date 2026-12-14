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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fase 4: agenda contextual. Demuestra las reglas no negociables (doc 05 / prompt §5):
 * superposicion valida entre contextos, jornada != disponibilidad, bloqueos/ausencias/cierres que no cruzan de
 * contexto, no filtracion entre negocios y vista consolidada privada del profesional.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SchedulingIntegrationTests {

    static final ZoneId BOGOTA = ZoneId.of("America/Bogota");

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    Api api;

    /** Siempre en el futuro y dentro de la ventana publica de 90 dias. */
    final LocalDate monday = LocalDate.now(BOGOTA).with(TemporalAdjusters.next(DayOfWeek.MONDAY));

    /** Profesional vinculado y asignado a Negocio A y Negocio B, con espacio independiente y un servicio en cada contexto. */
    record World(String ownerA, String ownerB, String pro, String proId, String branchA, String branchB, String serviceA,
            String serviceB, String independentService) {
    }

    World world;

    @BeforeEach
    void setUp() throws Exception {
        api = new Api(mvc);
        limiter.reset();
        world = buildWorld();
    }

    private World buildWorld() throws Exception {
        String ownerA = api.userToken("ownerA");
        String ownerB = api.userToken("ownerB");
        String proEmail = api.newUser("pro");
        String pro = api.login(proEmail);
        api.put(pro, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Pro Compartido\",\"publicProfileEnabled\":true,\"specialties\":[\"BARBERIA\"]}")
                .andExpect(status().isOk());
        String proId = Api.json(api.get(pro, "/api/v1/me"), "$.id");
        api.post(pro, "/api/v1/me/independent-workspace", "{\"displayName\":\"Pro a domicilio\"}").andExpect(status().isCreated());
        String indService = Api.id(api.post(pro, "/api/v1/me/independent-workspace/services",
                "{\"name\":\"Corte a domicilio\",\"durationMinutes\":30,\"price\":40000}").andExpect(status().isCreated()));

        String bizA = api.createBusiness(ownerA, "Negocio A");
        String bizB = api.createBusiness(ownerB, "Negocio B");
        String branchA = api.createBranch(ownerA, bizA, "Sede A");
        String branchB = api.createBranch(ownerB, bizB, "Sede B");
        String svcA = setUpBusiness(ownerA, bizA, branchA, proEmail, pro);
        String svcB = setUpBusiness(ownerB, bizB, branchB, proEmail, pro);
        return new World(ownerA, ownerB, pro, proId, branchA, branchB, svcA, svcB, indService);
    }

    private String setUpBusiness(String owner, String biz, String branch, String proEmail, String pro) throws Exception {
        api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(proEmail), biz)
                .andExpect(status().isAccepted());
        String eng = Api.json(api.get(pro, "/api/v1/me/engagements"),
                "$[?(@.businessId == '%s')].engagementId".formatted(biz)).replaceAll("[\\[\\]\"]", "");
        api.post(pro, "/api/v1/me/engagements/{id}/accept", "", eng).andExpect(status().isNoContent());
        api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, branch).andExpect(status().isNoContent());
        String svc = Api.id(api.post(owner, "/api/v1/businesses/{id}/services",
                "{\"name\":\"Corte\",\"durationMinutes\":30,\"basePrice\":25000}", biz).andExpect(status().isCreated()));
        api.put(owner, "/api/v1/branches/{b}/services/{s}", "{}", branch, svc).andExpect(status().isOk());
        api.put(owner, "/api/v1/business-professionals/{id}/services/{s}", "{}", eng, svc).andExpect(status().isNoContent());
        return svc;
    }

    private ResultActions recurring(String token, String base, String kind, String proId, int weekday, String start,
            String end, Object... vars) throws Exception {
        String prof = proId == null ? "" : "\"professionalUserId\":\"%s\",".formatted(proId);
        return api.post(token, base + "/" + kind, "{%s\"weekday\":%d,\"startTime\":\"%s\",\"endTime\":\"%s\"}"
                .formatted(prof, weekday, start, end), vars);
    }

    private ResultActions interval(String token, String base, String kind, String proId, LocalDate day, String start,
            String end, Object... vars) throws Exception {
        String prof = proId == null ? "" : "\"professionalUserId\":\"%s\",".formatted(proId);
        return api.post(token, base + "/" + kind, "{%s\"startsAt\":\"%sT%s\",\"endsAt\":\"%sT%s\",\"reason\":\"prueba\"}"
                .formatted(prof, day, start, day, end), vars);
    }

    private static final String BRANCH = "/api/v1/branches/{b}";
    private static final String MINE = "/api/v1/me/independent-workspace";

    private List<LocalTime> branchSlots(String branch, String service) throws Exception {
        String body = mvc.perform(get("/api/v1/public/branches/{b}/availability", branch)
                        .param("serviceId", service).param("date", monday.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> slots = JsonPath.read(body, "$.professionals[0].slots");
        return slots.stream().map(s -> OffsetDateTime.parse(s).toLocalTime()).toList();
    }

    private List<LocalTime> independentSlots() throws Exception {
        String body = mvc.perform(get("/api/v1/public/professionals/{id}/independent-availability", world.proId())
                        .param("serviceId", world.independentService()).param("date", monday.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> slots = JsonPath.read(body, "$.professionals[0].slots");
        return slots.stream().map(s -> OffsetDateTime.parse(s).toLocalTime()).toList();
    }

    private static LocalTime t(String hhmm) {
        return LocalTime.parse(hhmm);
    }

    @Nested
    class CrossContextRules {

        @Test
        void overlappingShiftsInDifferentBusinessesAreValid() throws Exception {
            // Negocio A 07-11 y Negocio B 10-17 el mismo lunes: ambos validos (no hay exclusion global).
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "07:00", "11:00", world.branchA())
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.kind").value("WORK_SHIFT"));
            recurring(world.ownerB(), BRANCH, "work-shifts", world.proId(), 1, "10:00", "17:00", world.branchB())
                    .andExpect(status().isCreated());
            // Y su disponibilidad independiente tambien puede cruzarse con ambas.
            recurring(world.pro(), MINE, "availability-rules", null, 1, "09:00", "12:00").andExpect(status().isCreated());
        }

        @Test
        void overlapIsRejectedOnlyInsideTheSameContext() throws Exception {
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "07:00", "11:00", world.branchA())
                    .andExpect(status().isCreated());
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "10:00", "12:00", world.branchA())
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SCHEDULE_OVERLAP"));
            // Contiguo (11-13) u otro dia si es valido.
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "11:00", "13:00", world.branchA())
                    .andExpect(status().isCreated());
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 2, "10:00", "12:00", world.branchA())
                    .andExpect(status().isCreated());
        }

        @Test
        void blocksTimeOffAndClosuresOfOneBusinessNeverAffectOtherContexts() throws Exception {
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "07:00", "11:00", world.branchA());
            recurring(world.ownerA(), BRANCH, "availability-rules", world.proId(), 1, "07:00", "11:00", world.branchA())
                    .andExpect(status().isCreated());
            recurring(world.pro(), MINE, "availability-rules", null, 1, "07:00", "11:00").andExpect(status().isCreated());
            List<LocalTime> independentBefore = independentSlots();
            assertThat(independentBefore).hasSize(15).startsWith(t("07:00")).endsWith(t("10:30"));

            interval(world.ownerA(), BRANCH, "schedule-blocks", world.proId(), monday, "08:00", "09:00", world.branchA())
                    .andExpect(status().isCreated());
            assertThat(branchSlots(world.branchA(), world.serviceA())).doesNotContain(t("07:45"), t("08:00"), t("08:30"))
                    .contains(t("07:30"), t("09:00"));
            interval(world.ownerA(), BRANCH, "time-off", world.proId(), monday, "10:00", "11:00", world.branchA())
                    .andExpect(status().isCreated());
            assertThat(branchSlots(world.branchA(), world.serviceA())).doesNotContain(t("10:00"), t("10:30"));
            interval(world.ownerA(), BRANCH, "closures", null, monday, "00:00", "23:59", world.branchA())
                    .andExpect(status().isCreated());
            assertThat(branchSlots(world.branchA(), world.serviceA())).isEmpty();

            // El espacio independiente queda intacto: nada se sincroniza entre contextos.
            assertThat(independentSlots()).isEqualTo(independentBefore);
        }
    }

    @Nested
    class ShiftIsNotAvailability {

        @Test
        void aShiftAlonePublishesNothingAndAvailabilityOutsideTheShiftIsIgnored() throws Exception {
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "07:00", "11:00", world.branchA());
            assertThat(branchSlots(world.branchA(), world.serviceA())).isEmpty();

            recurring(world.ownerA(), BRANCH, "availability-rules", world.proId(), 1, "08:00", "10:00", world.branchA());
            recurring(world.ownerA(), BRANCH, "availability-rules", world.proId(), 1, "12:00", "14:00", world.branchA());
            assertThat(branchSlots(world.branchA(), world.serviceA()))
                    .containsExactly(t("08:00"), t("08:15"), t("08:30"), t("08:45"), t("09:00"), t("09:15"), t("09:30"));
        }

        @Test
        void workShiftsDoNotExistInTheIndependentWorkspace() throws Exception {
            recurring(world.pro(), MINE, "work-shifts", null, 1, "07:00", "11:00")
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("KIND_NOT_ALLOWED"));
            interval(world.pro(), MINE, "closures", null, monday, "07:00", "11:00")
                    .andExpect(status().isUnprocessableContent());
        }

        @Test
        void onlyActiveAssignedProfessionalsGetShifts() throws Exception {
            String stranger = Api.json(api.get(api.userToken("otro"), "/api/v1/me"), "$.id");
            recurring(world.ownerA(), BRANCH, "work-shifts", stranger, 1, "07:00", "11:00", world.branchA())
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROFESSIONAL_NOT_ASSIGNED"));
        }
    }

    @Nested
    class Privacy {

        @Test
        void eachBusinessScheduleContainsOnlyItsOwnContext() throws Exception {
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "07:00", "11:00", world.branchA());
            recurring(world.ownerB(), BRANCH, "work-shifts", world.proId(), 1, "10:00", "17:00", world.branchB());
            interval(world.ownerB(), BRANCH, "time-off", world.proId(), monday, "12:00", "13:00", world.branchB());
            recurring(world.pro(), MINE, "availability-rules", null, 1, "18:00", "20:00");

            String body = api.get(world.ownerA(), BRANCH + "/schedule?from={f}&to={t}", world.branchA(), monday, monday.plusDays(6))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(1)))
                    .andExpect(jsonPath("$.items[0].startTime", startsWith("07:00")))
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("10:00", "17:00", "18:00", "Negocio B", "Sede B", "domicilio");
        }

        @Test
        void otherBusinessesAndProfessionalsGet404OnABranchSchedule() throws Exception {
            String shift = Api.id(recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "07:00", "11:00",
                    world.branchA()));
            api.get(world.ownerB(), BRANCH + "/schedule?from={f}&to={t}", world.branchA(), monday, monday)
                    .andExpect(status().isNotFound());
            recurring(world.ownerB(), BRANCH, "work-shifts", world.proId(), 3, "07:00", "11:00", world.branchA())
                    .andExpect(status().isNotFound());
            api.delete(world.ownerB(), BRANCH + "/work-shifts/{id}", world.branchA(), shift).andExpect(status().isNotFound());
            // Ni siquiera el profesional opera la agenda de la sede: la administra el negocio.
            api.get(world.pro(), BRANCH + "/schedule?from={f}&to={t}", world.branchA(), monday, monday)
                    .andExpect(status().isNotFound());
            // Borrar desde la sede B un elemento de A tampoco funciona aunque B sea duenno de su sede.
            api.delete(world.ownerB(), BRANCH + "/work-shifts/{id}", world.branchB(), shift).andExpect(status().isNotFound());
            api.delete(world.ownerA(), BRANCH + "/work-shifts/{id}", world.branchA(), shift).andExpect(status().isNoContent());
        }

        @Test
        void consolidatedAgendaIsPrivateAndWarnsAboutCrossContextOverlaps() throws Exception {
            recurring(world.ownerA(), BRANCH, "work-shifts", world.proId(), 1, "07:00", "11:00", world.branchA());
            recurring(world.ownerB(), BRANCH, "work-shifts", world.proId(), 1, "10:00", "17:00", world.branchB());
            recurring(world.pro(), MINE, "availability-rules", null, 1, "18:00", "20:00");

            String body = api.get(world.pro(), "/api/v1/me/agenda?from={f}&to={t}", monday, monday)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.entries", hasSize(3)))
                    .andExpect(jsonPath("$.warnings", hasSize(1)))
                    .andReturn().getResponse().getContentAsString();
            assertThat(OffsetDateTime.parse(JsonPath.read(body, "$.warnings[0].startsAt")).toLocalTime()).isEqualTo(t("10:00"));
            assertThat(OffsetDateTime.parse(JsonPath.read(body, "$.warnings[0].endsAt")).toLocalTime()).isEqualTo(t("11:00"));

            // Un negocio que pide "mi agenda" solo obtiene la suya (vacia): no existe forma de leer la del profesional.
            api.get(world.ownerA(), "/api/v1/me/agenda?from={f}&to={t}", monday, monday)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.entries", hasSize(0)));
            api.get(world.ownerA(), MINE + "/schedule?from={f}&to={t}", monday, monday).andExpect(status().isConflict());
        }

        @Test
        void independentAvailabilityIsPublicOnlyWithAPublicProfile() throws Exception {
            recurring(world.pro(), MINE, "availability-rules", null, 1, "07:00", "08:00");
            assertThat(independentSlots()).containsExactly(t("07:00"), t("07:15"), t("07:30"));
            api.put(world.pro(), "/api/v1/me/professional-profile",
                    "{\"displayName\":\"Pro Compartido\",\"publicProfileEnabled\":false,\"specialties\":[\"BARBERIA\"]}");
            mvc.perform(get("/api/v1/public/professionals/{id}/independent-availability", world.proId())
                    .param("serviceId", world.independentService()).param("date", monday.toString()))
                    .andExpect(status().isNotFound());
        }
    }
}
