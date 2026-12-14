package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.support.Api;
import co.stylemap.support.MutableClock;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fase 6: fila virtual, no-show con liberacion parcial y lista de espera. El reloj es controlado: el "ahora" es el
 * proximo lunes a las 09:00 de Bogota, para que posiciones, ETA y tolerancias sean deterministas.
 */
@Import({TestcontainersConfiguration.class, QueueIntegrationTests.ClockConfig.class})
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class QueueIntegrationTests {

    static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    static final LocalDate MONDAY = LocalDate.now(BOGOTA).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    static final Instant NINE = MONDAY.atTime(9, 0).atZone(BOGOTA).toInstant();

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NINE);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired JdbcClient jdbc;
    @Autowired MutableClock clock;
    Api api;

    record World(String ownerA, String ownerB, String ana, String anaId, String beto, String betoId, String branchA,
            String branchB, String corte, String barba, String c1, String c2, String c3) {
    }

    World w;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(NINE);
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

        String bizA = api.createBusiness(ownerA, "Negocio A");
        String branchA = api.createBranch(ownerA, bizA, "Sede A");
        String corte = service(ownerA, bizA, branchA, "Corte", 30);
        String barba = service(ownerA, bizA, branchA, "Barba", 20);
        String anaEng = engage(ownerA, bizA, branchA, anaEmail, ana);
        enable(ownerA, anaEng, corte);
        enable(ownerA, anaEng, barba);
        enable(ownerA, engage(ownerA, bizA, branchA, betoEmail, beto), corte);
        schedule(ownerA, branchA, anaId);
        schedule(ownerA, branchA, betoId);

        String bizB = api.createBusiness(ownerB, "Negocio B");
        String branchB = api.createBranch(ownerB, bizB, "Sede B");
        enable(ownerB, engage(ownerB, bizB, branchB, anaEmail, ana), service(ownerB, bizB, branchB, "Corte B", 30));
        schedule(ownerB, branchB, anaId);

        jdbc.sql("update branch set queue_enabled = true where id in (cast(:a as uuid), cast(:b as uuid))")
                .param("a", branchA).param("b", branchB).update();
        api.put(ownerA, "/api/v1/branches/{b}/booking-policy",
                "{\"minNoticeMinutes\":0,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}", branchA)
                .andExpect(status().isOk());
        w = new World(ownerA, ownerB, ana, anaId, beto, betoId, branchA, branchB, corte, barba, api.userToken("c1"),
                api.userToken("c2"), api.userToken("c3"));
    }

    // ---------------- helpers ----------------

    private String profile(String token, String name) throws Exception {
        api.put(token, "/api/v1/me/professional-profile",
                "{\"displayName\":\"%s\",\"publicProfileEnabled\":true,\"specialties\":[\"BARBERIA\"]}".formatted(name))
                .andExpect(status().isOk());
        return Api.json(api.get(token, "/api/v1/me"), "$.id");
    }

    private String service(String owner, String biz, String branch, String name, int minutes) throws Exception {
        String svc = Api.id(api.post(owner, "/api/v1/businesses/{id}/services",
                "{\"name\":\"%s\",\"durationMinutes\":%d,\"basePrice\":20000}".formatted(name, minutes), biz)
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
        for (String kind : List.of("work-shifts", "availability-rules")) {
            api.post(owner, "/api/v1/branches/" + branch + "/" + kind,
                    "{\"professionalUserId\":\"%s\",\"weekday\":1,\"startTime\":\"08:00\",\"endTime\":\"12:00\"}"
                            .formatted(proId)).andExpect(status().isCreated());
        }
    }

    private ResultActions join(String token, String branch, String pro, String... services) throws Exception {
        String p = pro == null ? "" : ",\"preferredProfessionalUserId\":\"%s\"".formatted(pro);
        return api.postIdem(token, UUID.randomUUID().toString(), "/api/v1/queue-tickets",
                "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"]%s}".formatted(branch, String.join("\",\"", services), p));
    }

    private String joinOk(String token, String pro, String... services) throws Exception {
        return Api.id(join(token, w.branchA(), pro, services).andExpect(status().isCreated()));
    }

    private ResultActions callNext(String token, String pro) throws Exception {
        return api.post(token, "/api/v1/branches/{b}/queue/call-next", "{\"professionalUserId\":\"%s\"}".formatted(pro),
                w.branchA());
    }

    private void settings(String json) throws Exception {
        api.put(w.ownerA(), "/api/v1/branches/{b}/queue", json, w.branchA()).andExpect(status().isOk());
    }

    private LocalTime eta(String token, String ticket) throws Exception {
        String res = api.get(token, "/api/v1/queue-tickets/{id}", ticket).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return OffsetDateTime.parse(JsonPath.read(res, "$.etaFrom")).toLocalTime();
    }

    private void advance(int minutes) {
        clock.set(clock.instant().plus(Duration.ofMinutes(minutes)));
    }

    private String at(String hhmm) {
        return MONDAY.atTime(LocalTime.parse(hhmm)).atZone(BOGOTA).toOffsetDateTime().toString();
    }

    private String book(String token, String hhmm) throws Exception {
        return Api.id(api.postIdem(token, UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"],\"professionalUserId\":\"%s\",\"startsAt\":\"%s\"}"
                        .formatted(w.branchA(), w.corte(), w.anaId(), at(hhmm)))
                .andExpect(status().isCreated()));
    }

    private int count(String sql, String id) {
        return jdbc.sql(sql).param("id", id).query(Integer.class).single();
    }

    private static LocalTime t(String s) {
        return LocalTime.parse(s);
    }

    // ---------------- pruebas ----------------

    @Test
    void elNegocioAgrupaServiciosEnFilasYCadaClienteEntraALaDeSuServicio() throws Exception {
        String lines = "{\"lines\":[{\"name\":\"Corte\",\"serviceIds\":[\"%s\"]},{\"name\":\"Barba\",\"serviceIds\":[\"%s\"]}]}"
                .formatted(w.corte(), w.barba());
        api.put(w.ownerA(), "/api/v1/branches/{b}/queue/lines", lines, w.branchA()).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(2))
                .andExpect(jsonPath("$.lines[0].name").value("Corte"));
        // Un servicio no puede estar en dos filas; otra persona sin permiso no puede definirlas.
        api.put(w.ownerA(), "/api/v1/branches/{b}/queue/lines",
                "{\"lines\":[{\"name\":\"A\",\"serviceIds\":[\"%s\"]},{\"name\":\"B\",\"serviceIds\":[\"%s\"]}]}"
                        .formatted(w.corte(), w.corte()), w.branchA())
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("SERVICE_IN_TWO_LINES"));
        api.put(w.ownerB(), "/api/v1/branches/{b}/queue/lines", lines, w.branchA()).andExpect(status().isNotFound());

        join(w.c1(), w.branchA(), null, w.corte()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.lineName").value("Corte")).andExpect(jsonPath("$.position").value(1));
        join(w.c2(), w.branchA(), null, w.barba()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.lineName").value("Barba")).andExpect(jsonPath("$.position").value(1));
        join(w.c3(), w.branchA(), null, w.corte()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.position").value(2));

        // El panel muestra cada fila con su semaforo, cuantos esperan, sus nombres y la espera promedio.
        api.get(w.ownerA(), "/api/v1/branches/{b}/queue", w.branchA()).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].waiting").value(2))
                .andExpect(jsonPath("$.lines[0].waitingNames.length()").value(2))
                .andExpect(jsonPath("$.lines[0].load").exists())
                .andExpect(jsonPath("$.lines[0].avgWaitMinutes").isNumber())
                .andExpect(jsonPath("$.lines[1].waiting").value(1));
        // El cliente ve las filas pero no los nombres de quienes esperan.
        api.get(w.c1(), "/api/v1/public/branches/{b}/queue", w.branchA()).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(2))
                .andExpect(jsonPath("$.lines[0].waitingNames").doesNotExist());
    }

    @Test
    void elCalendarioSoloOfreceHorasQueCumplenLaAntelacionMinima() throws Exception {
        // 09:00 del lunes; Ana atiende de 08:00 a 12:00. Sin antelacion, la primera hora libre es 09:00.
        assertThat(firstSlot()).isEqualTo("09:00");
        api.put(w.ownerA(), "/api/v1/branches/{b}/booking-policy",
                "{\"minNoticeMinutes\":15,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}", w.branchA())
                .andExpect(status().isOk());
        assertThat(firstSlot()).isEqualTo("09:15");
        api.put(w.ownerA(), "/api/v1/branches/{b}/booking-policy",
                "{\"minNoticeMinutes\":60,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}", w.branchA())
                .andExpect(status().isOk());
        assertThat(firstSlot()).isEqualTo("10:00");
        // Una sola opcion entre 15, 30, 45 y 60.
        api.put(w.ownerA(), "/api/v1/branches/{b}/booking-policy",
                "{\"minNoticeMinutes\":20,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}", w.branchA())
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("INVALID_MIN_NOTICE"));
    }

    private String firstSlot() throws Exception {
        String res = api.get(w.ownerB(), "/api/v1/public/branches/{b}/availability?serviceId={s}&date={d}&professionalUserId={p}",
                w.branchA(), w.corte(), MONDAY.toString(), w.anaId()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> slots = JsonPath.read(res, "$.professionals[0].slots");
        return java.time.OffsetDateTime.parse(slots.getFirst()).atZoneSameInstant(BOGOTA).toLocalTime().toString();
    }

    @Test
    void unaCuentaDeNegocioNoReservaNiTomaTurno() throws Exception {
        // La duena del negocio B (sin perfil profesional) no es clienta: ni fila ni cita en otro negocio.
        join(w.ownerB(), w.branchA(), null, w.corte()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BUSINESS_ACCOUNT_CANNOT_BOOK"));
        api.postIdem(w.ownerB(), UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"],\"professionalUserId\":\"%s\",\"startsAt\":\"%s\"}"
                        .formatted(w.branchA(), w.corte(), w.anaId(), at("10:00")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("BUSINESS_ACCOUNT_CANNOT_BOOK"));
        // Un profesional si puede ser cliente de otro negocio.
        join(w.ana(), w.branchB(), null, jdbc.sql("select service_id from branch_service where branch_id = cast(:b as uuid)")
                .param("b", w.branchB()).query(String.class).single()).andExpect(status().isCreated());
    }

    @Test
    void elSemaforoDeLaFilaSigueLaCapacidadYLaFilaLlenaNoRecibeMasTurnos() throws Exception {
        // 11:00: a Ana y a Beto les queda una hora a cada uno (120 min). Corte 30 min (ambos), Barba 20 min (solo Ana).
        clock.set(MONDAY.atTime(11, 0).atZone(BOGOTA).toInstant());
        api.get(w.ownerB(), "/api/v1/public/branches/{b}/queue", w.branchA()).andExpect(status().isOk())
                .andExpect(jsonPath("$.load").value("LOW"))
                .andExpect(jsonPath("$.services[?(@.name == 'Barba')].available").value(org.hamcrest.Matchers.contains(true)));
        joinOk(w.c1(), null, w.corte());
        joinOk(w.c2(), null, w.corte());
        // 60 de 120 minutos ocupados: media.
        api.get(w.ownerB(), "/api/v1/public/queues/load?branchId={b}", w.branchA()).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].branchId").value(w.branchA()))
                .andExpect(jsonPath("$[0].load").value("MEDIUM"))
                .andExpect(jsonPath("$[0].waiting").value(2));
        joinOk(w.c3(), null, w.corte());
        String c4 = api.userToken("c4");
        joinOk(c4, null, w.corte());
        // Los cuatro cortes cubren la hora que queda: roja, ningun servicio disponible.
        api.get(w.ownerB(), "/api/v1/public/branches/{b}/queue", w.branchA()).andExpect(status().isOk())
                .andExpect(jsonPath("$.load").value("FULL"))
                .andExpect(jsonPath("$.loadMessage", containsString("llena")))
                .andExpect(jsonPath("$.services[*].available").value(org.hamcrest.Matchers.everyItem(
                        org.hamcrest.Matchers.is(false))));
        join(api.userToken("c5"), w.branchA(), null, w.corte()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("QUEUE_FULL"));
        // Si alguien cancela, vuelve a haber cupo.
        String mine = Api.json(api.get(c4, "/api/v1/me/queue-tickets"), "$[0].id").replaceAll("[\\[\\]\"]", "");
        api.postIdem(c4, UUID.randomUUID().toString(), "/api/v1/queue-tickets/{id}/cancel", "{}", mine)
                .andExpect(status().isOk());
        api.get(w.ownerB(), "/api/v1/public/branches/{b}/queue", w.branchA()).andExpect(jsonPath("$.load").value("MEDIUM"));
    }

    @Test
    void despuesDelHorarioYSinNadieEsperandoLaFilaSaleCerradaPorHoyNoLlena() throws Exception {
        clock.set(MONDAY.atTime(23, 0).atZone(BOGOTA).toInstant());
        api.get(w.ownerB(), "/api/v1/public/branches/{b}/queue", w.branchA()).andExpect(status().isOk())
                .andExpect(jsonPath("$.load").value("CLOSED"))
                .andExpect(jsonPath("$.loadMessage", containsString("Cerrado por hoy")));
    }

    @Nested
    class SharedQueue {

        @Test
        void positionsAndEtaFollowTheQueueAndTheFreeProfessionals() throws Exception {
            String t1 = Api.id(join(w.c1(), w.branchA(), null, w.corte()).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.number").value(1))
                    .andExpect(jsonPath("$.status").value("WAITING"))
                    .andExpect(jsonPath("$.strategy").value("SHARED"))
                    .andExpect(jsonPath("$.position").value(1))
                    .andExpect(jsonPath("$.notice", containsString("estimado")))
                    .andExpect(jsonPath("$.customerName").doesNotExist()));
            String t2 = joinOk(w.c2(), null, w.corte());
            String t3 = joinOk(w.c3(), null, w.corte());
            // Dos profesionales libres: los dos primeros a las 09:00, el tercero cuando alguno termine.
            assertThat(eta(w.c1(), t1)).isEqualTo(t("09:00"));
            assertThat(eta(w.c2(), t2)).isEqualTo(t("09:00"));
            assertThat(eta(w.c3(), t3)).isEqualTo(t("09:30"));
            api.get(w.c3(), "/api/v1/queue-tickets/{id}", t3).andExpect(jsonPath("$.position").value(3));

            // Beto llama: le toca el primero de la fila (compartida) y queda asignado al llamarlo.
            callNext(w.beto(), w.betoId()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.number").value(1))
                    .andExpect(jsonPath("$.status").value("CALLED"))
                    .andExpect(jsonPath("$.professionalName").value("Beto Barbero"))
                    .andExpect(jsonPath("$.assignmentReason", containsString("compartida")));
            api.get(w.c2(), "/api/v1/queue-tickets/{id}", t2).andExpect(jsonPath("$.position").value(1));
            assertThat(count("select count(*) from outbox_event where aggregate_id = :id and event_type = 'QUEUE_TICKET_CALLED'",
                    t1)).isEqualTo(1);
        }

        @Test
        void sharedQueueOnlyAssignsProfessionalsEnabledForTheService() throws Exception {
            joinOk(w.c1(), null, w.barba());
            callNext(w.ownerA(), w.betoId()).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("QUEUE_EMPTY"));
            callNext(w.ownerA(), w.anaId()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.professionalName").value("Ana Estilista"));
        }

        @Test
        void sameKeyDoesNotDuplicateTheTicketAndACustomerHasOneActiveTicket() throws Exception {
            String key = UUID.randomUUID().toString();
            String body = "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"]}".formatted(w.branchA(), w.corte());
            String a = Api.id(api.postIdem(w.c1(), key, "/api/v1/queue-tickets", body).andExpect(status().isCreated()));
            String b = Api.id(api.postIdem(w.c1(), key, "/api/v1/queue-tickets", body).andExpect(status().isCreated()));
            assertThat(b).isEqualTo(a);
            join(w.c1(), w.branchA(), null, w.corte()).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("ALREADY_IN_QUEUE"));
            api.get(w.c1(), "/api/v1/me/queue-tickets").andExpect(jsonPath("$", hasSize(1)));
        }

        @Test
        void pausedOrDisabledQueuesDoNotAcceptTickets() throws Exception {
            settings("{\"strategy\":\"SHARED\",\"status\":\"PAUSED\"}");
            join(w.c1(), w.branchA(), null, w.corte()).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("QUEUE_NOT_ACCEPTING"));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/v1/public/branches/{b}/queue", w.branchA()))
                    .andExpect(jsonPath("$.accepting").value(false));
            settings("{\"strategy\":\"SHARED\",\"status\":\"OPEN\"}");
            jdbc.sql("update branch set queue_enabled = false where id = cast(:b as uuid)").param("b", w.branchA()).update();
            join(w.c1(), w.branchA(), null, w.corte()).andExpect(status().isNotFound());
        }
    }

    @Nested
    class PerProfessional {

        @Test
        void eachProfessionalKeepsItsOwnOrder() throws Exception {
            settings("{\"strategy\":\"PER_PROFESSIONAL\",\"status\":\"OPEN\",\"allowProfessionalChoice\":true}");
            String a1 = Api.id(join(w.c1(), w.branchA(), w.anaId(), w.corte()).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.professionalName").value("Ana Estilista"))
                    .andExpect(jsonPath("$.position").value(1)));
            String a2 = Api.id(join(w.c2(), w.branchA(), w.anaId(), w.corte()).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.position").value(2)));
            String b1 = Api.id(join(w.c3(), w.branchA(), w.betoId(), w.corte()).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.position").value(1)));
            assertThat(eta(w.c2(), a2)).isEqualTo(t("09:30"));
            assertThat(eta(w.c3(), b1)).isEqualTo(t("09:00"));
            // Beto no puede llevarse los turnos de la fila de Ana.
            callNext(w.ownerA(), w.betoId()).andExpect(jsonPath("$.id").value(b1));
            callNext(w.ownerA(), w.betoId()).andExpect(status().isConflict());
            callNext(w.ownerA(), w.anaId()).andExpect(jsonPath("$.id").value(a1));
        }

        @Test
        void withoutChoiceTheSystemPinsTheShortestLaneAndRejectsChoices() throws Exception {
            settings("{\"strategy\":\"PER_PROFESSIONAL\",\"status\":\"OPEN\",\"allowProfessionalChoice\":false}");
            join(w.c1(), w.branchA(), w.anaId(), w.corte()).andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value("PROFESSIONAL_CHOICE_NOT_ALLOWED"));
            String first = Api.json(join(w.c1(), w.branchA(), null, w.corte()).andExpect(status().isCreated()),
                    "$.professionalName");
            String second = Api.json(join(w.c2(), w.branchA(), null, w.corte()).andExpect(status().isCreated()),
                    "$.professionalName");
            assertThat(Set.of(first, second)).containsExactlyInAnyOrder("Ana Estilista", "Beto Barbero");
        }

        @Test
        void aServiceCanOverrideTheBranchStrategy() throws Exception {
            settings("{\"strategy\":\"SHARED\",\"status\":\"OPEN\",\"serviceStrategies\":[{\"serviceId\":\"%s\",\"strategy\":\"PER_PROFESSIONAL\"}]}"
                    .formatted(w.barba()));
            join(w.c1(), w.branchA(), null, w.barba()).andExpect(jsonPath("$.strategy").value("PER_PROFESSIONAL"))
                    .andExpect(jsonPath("$.professionalName").value("Ana Estilista"));
            join(w.c2(), w.branchA(), null, w.corte()).andExpect(jsonPath("$.strategy").value("SHARED"))
                    .andExpect(jsonPath("$.professionalName").doesNotExist());
        }
    }

    @Nested
    class Attendance {

        private String code(String token, String path, String id) throws Exception {
            return com.jayway.jsonpath.JsonPath.read(api.get(token, path, id).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(), "$.checkInCode");
        }

        @Test
        void elClienteRecibeUnCodigoYElProfesionalAceptaElServicioConEl() throws Exception {
            // Turno de fila: el cliente ve su codigo; quien atiende no lo ve (lo recibe del cliente al llegar).
            String t1 = joinOk(w.c1(), null, w.barba());
            String ticketCode = code(w.c1(), "/api/v1/queue-tickets/{id}", t1);
            assertThat(ticketCode).matches("[A-Z0-9]{6}");
            api.get(w.ownerA(), "/api/v1/branches/{b}/queue", w.branchA())
                    .andExpect(jsonPath("$.tickets[0].checkInCode").doesNotExist());

            // Sin llamar el turno, el codigo no salta la fila.
            api.post(w.ownerA(), "/api/v1/check-ins", "{\"code\":\"%s\"}".formatted(ticketCode))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TICKET_NOT_CALLED"));
            callNext(w.ana(), w.anaId()).andExpect(jsonPath("$.id").value(t1));
            // Otro negocio no encuentra el codigo; un codigo mal escrito tampoco.
            api.post(w.ownerB(), "/api/v1/check-ins", "{\"code\":\"%s\"}".formatted(ticketCode))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CHECK_IN_CODE_NOT_FOUND"));
            api.post(w.ana(), "/api/v1/check-ins", "{\"code\":\"12\"}")
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("INVALID_CHECK_IN_CODE"));
            api.post(w.ana(), "/api/v1/check-ins", "{\"code\":\"%s\"}".formatted(ticketCode.toLowerCase()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("QUEUE_TICKET"))
                    .andExpect(jsonPath("$.ticket.status").value("IN_SERVICE"))
                    .andExpect(jsonPath("$.ticket.checkInMethod").value("CODE"));
            advance(25);
            api.post(w.ana(), "/api/v1/queue-tickets/{id}/finish", "", t1).andExpect(jsonPath("$.status").value("COMPLETED"));

            // Cita: tambien trae codigo y se acepta igual.
            String appt = book(w.c2(), "11:00");
            String apptCode = code(w.c2(), "/api/v1/appointments/{id}", appt);
            clock.set(MONDAY.atTime(11, 5).atZone(BOGOTA).toInstant());
            api.post(w.ana(), "/api/v1/check-ins", "{\"code\":\"%s\"}".formatted(apptCode))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("APPOINTMENT"))
                    .andExpect(jsonPath("$.appointment.status").value("IN_PROGRESS"));
            advance(30);
            api.post(w.ana(), "/api/v1/appointments/{id}/status", "{\"status\":\"COMPLETED\"}", appt)
                    .andExpect(status().isOk());

            // Metricas: la sede ve dos atendidos, ambos con codigo, el retraso de la cita y la duracion real.
            api.get(w.ownerA(), "/api/v1/branches/{b}/service-metrics", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.summary.attended").value(2))
                    .andExpect(jsonPath("$.summary.withCodePercent").value(100))
                    .andExpect(jsonPath("$.summary.avgAppointmentDelayMinutes").value(5))
                    .andExpect(jsonPath("$.summary.avgServiceMinutes").value(28))
                    .andExpect(jsonPath("$.byProfessional[0].name").value("Ana Estilista"));
            api.get(w.ana(), "/api/v1/me/service-metrics").andExpect(status().isOk())
                    .andExpect(jsonPath("$.summary.attended").value(2));
            api.get(w.ownerB(), "/api/v1/branches/{b}/service-metrics", w.branchA()).andExpect(status().isNotFound());
        }

        @Test
        void etaMovesWithDelaysFinishesAndCancellations() throws Exception {
            String t1 = joinOk(w.c1(), null, w.barba());
            String t2 = joinOk(w.c2(), null, w.barba());
            String t3 = joinOk(w.c3(), null, w.barba());
            callNext(w.ana(), w.anaId()).andExpect(jsonPath("$.id").value(t1));
            api.post(w.ana(), "/api/v1/queue-tickets/{id}/start", "", t1).andExpect(jsonPath("$.status").value("IN_SERVICE"));
            assertThat(eta(w.c2(), t2)).isEqualTo(t("09:20"));
            assertThat(eta(w.c3(), t3)).isEqualTo(t("09:40"));

            api.post(w.ana(), "/api/v1/queue-tickets/{id}/delay", "{\"minutes\":15}", t1).andExpect(status().isOk());
            assertThat(eta(w.c2(), t2)).isEqualTo(t("09:35"));

            advance(5);
            api.post(w.ana(), "/api/v1/queue-tickets/{id}/finish", "", t1).andExpect(jsonPath("$.status").value("COMPLETED"));
            assertThat(eta(w.c2(), t2)).isEqualTo(t("09:05"));

            api.postIdem(w.c2(), UUID.randomUUID().toString(), "/api/v1/queue-tickets/{id}/cancel", "{}", t2)
                    .andExpect(jsonPath("$.status").value("CANCELLED_BY_CUSTOMER"));
            assertThat(eta(w.c3(), t3)).isEqualTo(t("09:05"));
            assertThat(count("select count(*) from queue_event where ticket_id = cast(:id as uuid)", t1)).isGreaterThanOrEqualTo(5);
        }

        @Test
        void noShowOnlyAfterToleranceAndOnlyByAuthorizedPeople() throws Exception {
            String t1 = joinOk(w.c1(), null, w.barba());
            callNext(w.ownerA(), w.anaId()).andExpect(status().isOk());
            api.post(w.ownerA(), "/api/v1/queue-tickets/{id}/no-show", "", t1).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("NO_SHOW_TOO_EARLY"));
            advance(11);
            api.post(w.ana(), "/api/v1/queue-tickets/{id}/no-show", "", t1).andExpect(status().isNotFound());
            settings("{\"strategy\":\"SHARED\",\"status\":\"OPEN\",\"professionalCanMarkNoShow\":true}");
            api.post(w.ana(), "/api/v1/queue-tickets/{id}/no-show", "", t1).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("NO_SHOW"));
            api.get(w.c1(), "/api/v1/queue-tickets/{id}", t1).andExpect(jsonPath("$.status").value("NO_SHOW"));
            assertThatThrownByUpdate(t1);
        }

        private void assertThatThrownByUpdate(String ticket) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    jdbc.sql("delete from queue_event where ticket_id = cast(:id as uuid)").param("id", ticket).update())
                    .hasMessageContaining("append-only");
        }

        @Test
        void aLaterTicketIsCalledFirstOnlyIfItFitsBeforeTheNextAppointment() throws Exception {
            book(api.userToken("conCita"), "09:20");
            String corte = joinOk(w.c1(), null, w.corte());
            String barba = joinOk(w.c2(), null, w.barba());
            // Ana tiene libre 09:00-09:20: el corte (30) no cabe; la barba (20) si.
            callNext(w.ana(), w.anaId()).andExpect(jsonPath("$.id").value(barba))
                    .andExpect(jsonPath("$.assignmentReason", startsWith("Adelantado")));
            api.get(w.c1(), "/api/v1/queue-tickets/{id}", corte).andExpect(jsonPath("$.status").value("WAITING"));
            // Mientras Ana atiende el turno, ese tiempo tampoco se ofrece para citas.
            String slots = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/v1/public/branches/{b}/availability", w.branchA()).param("serviceId", w.barba())
                            .param("date", MONDAY.toString()).param("professionalUserId", w.anaId()))
                    .andReturn().getResponse().getContentAsString();
            assertThat(slots).doesNotContain("T09:00:00");
        }

        @Test
        void legitimatePriorityRequiresStaffAndAReason() throws Exception {
            joinOk(w.c1(), null, w.barba());
            String t2 = joinOk(w.c2(), null, w.barba());
            api.post(w.c2(), "/api/v1/queue-tickets/{id}/priority", "{\"priority\":5,\"reason\":\"Adulto mayor\"}", t2)
                    .andExpect(status().isNotFound());
            api.post(w.ownerA(), "/api/v1/queue-tickets/{id}/priority", "{\"priority\":5,\"reason\":\"Adulto mayor\"}", t2)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.position").value(1));
        }
    }

    @Nested
    class Concurrency {

        @Test
        void concurrentJoinsGetUniqueNumbersAndOnlyOneCallWinsTheLastTicket() throws Exception {
            List<String> tokens = new ArrayList<>(List.of(w.c1(), w.c2(), w.c3()));
            for (int i = 0; i < 3; i++) {
                tokens.add(api.userToken("extra" + i));
            }
            ExecutorService pool = Executors.newFixedThreadPool(tokens.size());
            CountDownLatch go = new CountDownLatch(1);
            List<Future<String>> res = new ArrayList<>();
            for (String token : tokens) {
                res.add(pool.submit(() -> {
                    go.await();
                    return join(token, w.branchA(), null, w.corte()).andReturn().getResponse().getContentAsString();
                }));
            }
            go.countDown();
            Set<Integer> numbers = new HashSet<>();
            for (Future<String> f : res) {
                numbers.add(JsonPath.read(f.get(), "$.number"));
            }
            assertThat(numbers).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6);

            // Dos llamados simultaneos para el mismo profesional: uno gana, el otro choca.
            CountDownLatch go2 = new CountDownLatch(1);
            List<Future<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                calls.add(pool.submit(() -> {
                    go2.await();
                    return callNext(w.ownerA(), w.anaId()).andReturn().getResponse().getStatus();
                }));
            }
            go2.countDown();
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : calls) {
                codes.add(f.get());
            }
            pool.shutdown();
            assertThat(codes).containsExactlyInAnyOrder(200, 409);
        }

        @Test
        void approachingNoticeIsSentOnceEvenAfterManyRecalculations() throws Exception {
            String t1 = joinOk(w.c1(), null, w.corte());
            for (int i = 0; i < 3; i++) {
                api.post(w.ownerA(), "/api/v1/queue-tickets/{id}/priority", "{\"priority\":%d,\"reason\":\"prueba\"}".formatted(i),
                        t1).andExpect(status().isOk());
            }
            assertThat(count("""
                    select count(*) from outbox_event where aggregate_id = :id and event_type = 'QUEUE_TICKET_APPROACHING'
                    """, t1)).isEqualTo(1);
        }
    }

    @Nested
    class Privacy {

        @Test
        void otherBusinessesAndCustomersCannotSeeTheQueueOrTickets() throws Exception {
            String t1 = joinOk(w.c1(), null, w.corte());
            api.get(w.ownerB(), "/api/v1/branches/{b}/queue", w.branchA()).andExpect(status().isNotFound());
            api.get(w.ownerB(), "/api/v1/queue-tickets/{id}", t1).andExpect(status().isNotFound());
            api.get(w.c2(), "/api/v1/queue-tickets/{id}", t1).andExpect(status().isNotFound());
            callNext(w.ownerB(), w.anaId()).andExpect(status().isNotFound());
            api.get(w.ownerA(), "/api/v1/branches/{b}/queue", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.tickets[0].customerName").exists())
                    .andExpect(jsonPath("$.professionals", hasSize(2)));
            // Ana ve el turno compartido que puede atender en A, pero nada de A desde B.
            api.get(w.ana(), "/api/v1/me/queue-work?branchId={b}", w.branchA()).andExpect(jsonPath("$", hasSize(1)));
            api.get(w.beto(), "/api/v1/me/queue-work?branchId={b}", w.branchB()).andExpect(status().isNotFound());
            String b = api.get(w.ownerB(), "/api/v1/branches/{b}/queue", w.branchB()).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(b).doesNotContain(t1, "Sede A");
        }
    }

    @Nested
    class NoShowAndWaitlist {

        @Test
        void appointmentNoShowKeepsHistoryAndReleasesOnlyTheRemainingTime() throws Exception {
            String appt = book(w.c1(), "09:00");
            api.post(w.ownerA(), "/api/v1/appointments/{id}/status", "{\"status\":\"NO_SHOW\"}", appt)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_SHOW_TOO_EARLY"));
            String wl = Api.id(api.postIdem(w.c2(), UUID.randomUUID().toString(), "/api/v1/waitlist",
                    "{\"branchId\":\"%s\",\"serviceId\":\"%s\",\"date\":\"%s\",\"fromTime\":\"09:00\",\"toTime\":\"10:00\"}"
                            .formatted(w.branchA(), w.corte(), MONDAY)).andExpect(status().isCreated()));
            advance(12);
            api.post(w.ownerA(), "/api/v1/appointments/{id}/status", "{\"status\":\"NO_SHOW\"}", appt)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NO_SHOW"));
            // Lo transcurrido (09:00-09:15) sigue ocupado; desde 09:15 queda libre para otros.
            String period = jdbc.sql("select upper(period)::text from appointment_item where appointment_id = cast(:id as uuid)")
                    .param("id", appt).query(String.class).single();
            assertThat(OffsetDateTime.parse(period.replace(" ", "T") + ":00").atZoneSameInstant(BOGOTA).toLocalTime())
                    .isEqualTo(t("09:15"));
            api.get(w.c1(), "/api/v1/appointments/{id}", appt).andExpect(jsonPath("$.status").value("NO_SHOW"));
            // La primera persona en espera a la que le sirve el hueco recibe el aviso (una sola vez).
            api.get(w.c2(), "/api/v1/me/waitlist").andExpect(jsonPath("$[0].id").value(wl))
                    .andExpect(jsonPath("$[0].status").value("NOTIFIED"))
                    .andExpect(jsonPath("$[0].offeredStart", containsString("T09:15")));
            assertThat(count("select count(*) from outbox_event where aggregate_id = :id and event_type = 'WAITLIST_SLOT_AVAILABLE'",
                    wl)).isEqualTo(1);
        }

        @Test
        void theNextAppointmentIsOfferedToMoveForwardWhenItFits() throws Exception {
            String first = book(w.c1(), "09:00");
            String second = book(w.c2(), "09:30");
            advance(12);
            api.post(w.ownerA(), "/api/v1/appointments/{id}/status", "{\"status\":\"NO_SHOW\"}", first)
                    .andExpect(status().isOk());
            String payload = jdbc.sql("""
                    select payload::text from outbox_event where aggregate_id = :id and event_type = 'APPOINTMENT_ADVANCE_OFFERED'
                    """).param("id", second).query(String.class).single();
            assertThat(payload).contains("09:15");
        }

        @Test
        void waitlistIsPrivateAndCannotBeDuplicated() throws Exception {
            String body = "{\"branchId\":\"%s\",\"serviceId\":\"%s\",\"date\":\"%s\",\"fromTime\":\"10:00\",\"toTime\":\"11:00\"}"
                    .formatted(w.branchA(), w.corte(), MONDAY);
            api.postIdem(w.c1(), UUID.randomUUID().toString(), "/api/v1/waitlist", body).andExpect(status().isCreated());
            api.postIdem(w.c1(), UUID.randomUUID().toString(), "/api/v1/waitlist", body).andExpect(status().isConflict());
            api.get(w.ownerA(), "/api/v1/branches/{b}/waitlist?date={d}", w.branchA(), MONDAY)
                    .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].customerName").exists());
            api.get(w.ownerB(), "/api/v1/branches/{b}/waitlist?date={d}", w.branchA(), MONDAY)
                    .andExpect(status().isNotFound());
            api.get(w.c2(), "/api/v1/me/waitlist").andExpect(jsonPath("$", hasSize(0)));
        }
    }

    @Nested
    class CustomerCalendarAndProfessionalViews {

        @Test
        void calendarShowsWhichDaysHaveSlotsAndHoursShowPublishedSchedule() throws Exception {
            String res = api.get(w.c1(), "/api/v1/public/branches/{b}/calendar?serviceId={s}&from={f}&to={t}", w.branchA(),
                    w.corte(), MONDAY.toString(), MONDAY.plusDays(6).toString()).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(JsonPath.<List<Object>>read(res, "$")).hasSize(7);
            assertThat(JsonPath.<Integer>read(res, "$[0].slotCount")).isPositive();
            assertThat(JsonPath.<String>read(res, "$[0].firstSlot")).contains("T09:00");
            assertThat(JsonPath.<Integer>read(res, "$[1].slotCount")).isZero(); // martes: sin horario

            api.get(w.c1(), "/api/v1/public/branches/{b}/hours", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.branch[0].weekday").value(1))
                    .andExpect(jsonPath("$.branch[0].ranges[0].from").value("08:00"))
                    .andExpect(jsonPath("$.branch[0].ranges[0].to").value("12:00"))
                    .andExpect(jsonPath("$.professionals", hasSize(2)));
        }

        @Test
        void professionalSeesTheirRelationshipWithEachBusinessAndNothingElse() throws Exception {
            book(w.c1(), "10:00");
            String engs = api.get(w.ana(), "/api/v1/me/engagements").andReturn().getResponse().getContentAsString();
            String engA = JsonPath.<List<String>>read(engs, "$[?(@.businessName == 'Negocio A')].engagementId").getFirst();
            api.get(w.ana(), "/api/v1/me/engagements/{id}/relationship", engA).andExpect(status().isOk())
                    .andExpect(jsonPath("$.businessName").value("Negocio A"))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.branches[0]").value("Sede A"))
                    .andExpect(jsonPath("$.services", hasSize(2)))
                    .andExpect(jsonPath("$.shifts[0].from").value("08:00"))
                    .andExpect(jsonPath("$.stats.upcoming").value(1))
                    .andExpect(jsonPath("$.recent[0].services").value("Corte"));
            // Ni otro profesional ni el duenio del negocio pueden usar la vista privada de Ana.
            api.get(w.beto(), "/api/v1/me/engagements/{id}/relationship", engA).andExpect(status().isNotFound());
            api.get(w.ownerA(), "/api/v1/me/engagements/{id}/relationship", engA).andExpect(status().isNotFound());

            api.get(w.ana(), "/api/v1/me").andExpect(jsonPath("$.professional").value(true));
            api.get(w.c1(), "/api/v1/me").andExpect(jsonPath("$.professional").value(false))
                    .andExpect(jsonPath("$.independent").value(false));
            api.get(w.ana(), "/api/v1/me/professional-history?independentOnly=true").andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(0)));
        }
    }
}
