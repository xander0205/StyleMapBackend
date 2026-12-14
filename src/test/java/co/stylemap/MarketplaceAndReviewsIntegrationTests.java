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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fase 7: busqueda publica, fichas, resenas verificadas (globales y contextuales), respuestas, moderacion y
 * favoritos. Reloj controlado: el "ahora" es el proximo lunes 09:00 de Bogota.
 */
@Import({TestcontainersConfiguration.class, MarketplaceAndReviewsIntegrationTests.ClockConfig.class})
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class MarketplaceAndReviewsIntegrationTests {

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

    record World(String tag, String ownerA, String ownerB, String ana, String anaId, String branchA, String branchB,
            String corteA, String corteB, String customer, String customerId, String other) {
    }

    World w;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(NINE);
        api = new Api(mvc);
        limiter.reset();
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String ownerA = api.userToken("ownerA");
        String ownerB = api.userToken("ownerB");
        String anaEmail = api.newUser("ana");
        String ana = api.login(anaEmail);
        api.put(ana, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Ana %s\",\"headline\":\"Colorista\",\"publicProfileEnabled\":true,\"specialties\":[\"COLORIMETRIA\"]}"
                        .formatted(tag)).andExpect(status().isOk());
        String anaId = Api.json(api.get(ana, "/api/v1/me"), "$.id");

        String bizA = api.createBusiness(ownerA, "Barberia " + tag);
        String branchA = api.createBranch(ownerA, bizA, "Centro " + tag);
        String corteA = service(ownerA, bizA, branchA, "Corte " + tag, 30, 25000);
        enable(ownerA, engage(ownerA, bizA, branchA, anaEmail, ana), corteA);
        schedule(ownerA, branchA, anaId);

        String bizB = api.createBusiness(ownerB, "Salon " + tag);
        String branchB = api.createBranch(ownerB, bizB, "Norte " + tag);
        String corteB = service(ownerB, bizB, branchB, "Tinte " + tag, 30, 90000);
        enable(ownerB, engage(ownerB, bizB, branchB, anaEmail, ana), corteB);
        schedule(ownerB, branchB, anaId);

        // Ubicaciones y ciudad unicas para poder filtrar sin interferencia de otras pruebas.
        jdbc.sql("update branch set latitude = 4.6097, longitude = -74.0817, city = :city where id = cast(:b as uuid)")
                .param("city", "Ciudad" + tag).param("b", branchA).update();
        jdbc.sql("update branch set latitude = 4.7110, longitude = -74.0721, city = :city where id = cast(:b as uuid)")
                .param("city", "Ciudad" + tag).param("b", branchB).update();
        for (String[] b : new String[][] {{ownerA, branchA}, {ownerB, branchB}}) {
            api.put(b[0], "/api/v1/branches/{b}/booking-policy",
                    "{\"minNoticeMinutes\":0,\"cancellationCutoffMinutes\":0,\"holdMinutes\":10}", b[1]).andExpect(status().isOk());
        }
        String customerEmail = api.newUser("camila");
        String customer = api.login(customerEmail);
        String customerId = Api.json(api.get(customer, "/api/v1/me"), "$.id");
        jdbc.sql("update user_profile set full_name = 'Camila Rojas Perez' where user_id = cast(:u as uuid)")
                .param("u", customerId).update();
        w = new World(tag, ownerA, ownerB, ana, anaId, branchA, branchB, corteA, corteB, customer, customerId,
                api.userToken("otro"));
    }

    // ---------------- helpers ----------------

    private String service(String owner, String biz, String branch, String name, int minutes, int price) throws Exception {
        String svc = Api.id(api.post(owner, "/api/v1/businesses/{id}/services",
                "{\"name\":\"%s\",\"durationMinutes\":%d,\"basePrice\":%d}".formatted(name, minutes, price), biz)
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

    private String at(String hhmm) {
        return MONDAY.atTime(LocalTime.parse(hhmm)).atZone(BOGOTA).toOffsetDateTime().toString();
    }

    /** Reserva y la lleva a COMPLETED como lo haria el personal. */
    private String completed(String owner, String branch, String service, String hhmm) throws Exception {
        String id = booked(branch, service, hhmm);
        for (String s : List.of("CHECKED_IN", "IN_PROGRESS", "COMPLETED")) {
            api.post(owner, "/api/v1/appointments/{id}/status", "{\"status\":\"%s\"}".formatted(s), id)
                    .andExpect(status().isOk());
        }
        return id;
    }

    private String booked(String branch, String service, String hhmm) throws Exception {
        return Api.id(api.postIdem(w.customer(), UUID.randomUUID().toString(), "/api/v1/appointments",
                "{\"branchId\":\"%s\",\"serviceIds\":[\"%s\"],\"professionalUserId\":\"%s\",\"startsAt\":\"%s\"}"
                        .formatted(branch, service, w.anaId(), at(hhmm))).andExpect(status().isCreated()));
    }

    private String review(String apptId, String target, String pro, int rating, String comment) throws Exception {
        String p = pro == null ? "" : ",\"professionalUserId\":\"%s\"".formatted(pro);
        return Api.id(api.post(w.customer(), "/api/v1/reviews",
                "{\"sourceType\":\"APPOINTMENT\",\"sourceId\":\"%s\",\"targetType\":\"%s\",\"rating\":%d,\"comment\":\"%s\"%s}"
                        .formatted(apptId, target, rating, comment, p)).andExpect(status().isCreated()));
    }

    private String platformAdmin() throws Exception {
        String email = api.newUser("moderador");
        String token = api.login(email);
        UUID id = UUID.fromString(Api.json(api.get(token, "/api/v1/me"), "$.id"));
        jdbc.sql("insert into user_role_assignment (id, user_id, role_code, scope_type) values (:id, :u, 'PLATFORM_ADMIN', 'PLATFORM')")
                .param("id", UUID.randomUUID()).param("u", id).update();
        return token;
    }

    // ---------------- pruebas ----------------

    @Nested
    class VerifiedReviews {

        @Test
        void onlyCompletedAttentionsOfTheCustomerCanBeReviewedOncePerTarget() throws Exception {
            String pending = booked(w.branchA(), w.corteA(), "11:00");
            api.post(w.customer(), "/api/v1/reviews",
                    "{\"sourceType\":\"APPOINTMENT\",\"sourceId\":\"%s\",\"targetType\":\"BRANCH\",\"rating\":5}".formatted(pending))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ATTENTION_NOT_COMPLETED"));

            String done = completed(w.ownerA(), w.branchA(), w.corteA(), "09:30");
            // Otra persona no puede calificar una atencion ajena: ni siquiera sabe que existe.
            api.post(w.other(), "/api/v1/reviews",
                    "{\"sourceType\":\"APPOINTMENT\",\"sourceId\":\"%s\",\"targetType\":\"BRANCH\",\"rating\":1}".formatted(done))
                    .andExpect(status().isNotFound());
            // Solo a quien atendio.
            api.post(w.customer(), "/api/v1/reviews",
                    "{\"sourceType\":\"APPOINTMENT\",\"sourceId\":\"%s\",\"targetType\":\"PROFESSIONAL\",\"professionalUserId\":\"%s\",\"rating\":5}"
                            .formatted(done, w.customerId()))
                    .andExpect(status().isUnprocessableContent());

            api.get(w.customer(), "/api/v1/me/reviewable").andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].targets", hasSize(2)))
                    .andExpect(jsonPath("$[0].targets[0].reviewId").doesNotExist());

            review(done, "BRANCH", null, 4, "Muy buen lugar");
            review(done, "PROFESSIONAL", w.anaId(), 5, "Excelente");
            api.post(w.customer(), "/api/v1/reviews",
                    "{\"sourceType\":\"APPOINTMENT\",\"sourceId\":\"%s\",\"targetType\":\"BRANCH\",\"rating\":2}".formatted(done))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_REVIEWED"));
            api.get(w.customer(), "/api/v1/me/reviewable").andExpect(jsonPath("$[0].targets[0].rating").value(4));

            // Lo publico no expone correo ni apellido completo.
            api.get(w.other(), "/api/v1/public/branches/{b}/reviews", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].authorName").value("Camila R."))
                    .andExpect(jsonPath("$.items[0].status").doesNotExist())
                    .andExpect(content().string(not(containsString("@test.local"))));
        }

        @Test
        void reviewWindowCloses() throws Exception {
            String done = completed(w.ownerA(), w.branchA(), w.corteA(), "09:30");
            clock.set(NINE.plus(Duration.ofDays(91)));
            api.post(w.customer(), "/api/v1/reviews",
                    "{\"sourceType\":\"APPOINTMENT\",\"sourceId\":\"%s\",\"targetType\":\"BRANCH\",\"rating\":5}".formatted(done))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REVIEW_WINDOW_CLOSED"));
        }

        @Test
        void professionalHasGlobalAndContextualReputationAndEachSideOnlyAnswersItsOwn() throws Exception {
            String inA = completed(w.ownerA(), w.branchA(), w.corteA(), "09:30");
            String inB = completed(w.ownerB(), w.branchB(), w.corteB(), "10:00");
            String rA = review(inA, "PROFESSIONAL", w.anaId(), 5, "Genial en A");
            review(inB, "PROFESSIONAL", w.anaId(), 3, "Regular en B");
            String branchReview = review(inA, "BRANCH", null, 4, "Lugar comodo");

            api.get(w.other(), "/api/v1/public/professionals/{p}/overview", w.anaId()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.reputation.global.average").value(4.0))
                    .andExpect(jsonPath("$.reputation.global.count").value(2))
                    .andExpect(jsonPath("$.reputation.byContext", hasSize(2)))
                    .andExpect(jsonPath("$.places", hasSize(2)));
            // Contextual: en la ficha de la sede A, Ana solo cuenta lo de A.
            api.get(w.other(), "/api/v1/public/branches/{b}", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.team[0].contextRating.average").value(5.0))
                    .andExpect(jsonPath("$.rating.average").value(4.0));
            api.get(w.other(), "/api/v1/public/professionals/{p}/reviews?branchId={b}", w.anaId(), w.branchA())
                    .andExpect(jsonPath("$.total").value(1));

            // El negocio B no puede responder (ni ver) resenas de A; A responde la de su sede.
            api.put(w.ownerB(), "/api/v1/reviews/{id}/response", "{\"body\":\"Gracias\"}", branchReview)
                    .andExpect(status().isNotFound());
            api.get(w.ownerB(), "/api/v1/branches/{b}/reviews", w.branchA()).andExpect(status().isNotFound());
            api.put(w.ownerA(), "/api/v1/reviews/{id}/response", "{\"body\":\"Gracias por venir\"}", branchReview)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.response.role").value("BUSINESS"));
            // La resena del profesional la responde el profesional, no el negocio.
            api.put(w.ownerA(), "/api/v1/reviews/{id}/response", "{\"body\":\"x\"}", rA).andExpect(status().isNotFound());
            api.put(w.ana(), "/api/v1/reviews/{id}/response", "{\"body\":\"Gracias!\"}", rA).andExpect(status().isOk());
            api.get(w.ana(), "/api/v1/me/professional-reviews").andExpect(jsonPath("$.total").value(2));
            api.get(w.ownerA(), "/api/v1/branches/{b}/reviews", w.branchA()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(2));
        }

        @Test
        void reportedReviewHiddenByModerationStopsCountingButIsKept() throws Exception {
            String done = completed(w.ownerA(), w.branchA(), w.corteA(), "09:30");
            String id = review(done, "BRANCH", null, 1, "Comentario ofensivo");
            api.post(w.ownerA(), "/api/v1/reviews/{id}/reports", "{\"reason\":\"OFFENSIVE\"}", id).andExpect(status().isNoContent());
            api.post(w.ownerA(), "/api/v1/reviews/{id}/reports", "{\"reason\":\"OFFENSIVE\"}", id)
                    .andExpect(status().isConflict());
            // Solo la plataforma modera.
            api.get(w.ownerA(), "/api/v1/platform/review-reports").andExpect(status().isNotFound());
            api.post(w.ownerA(), "/api/v1/platform/reviews/{id}/moderation", "{\"decision\":\"HIDE\"}", id)
                    .andExpect(status().isNotFound());

            String admin = platformAdmin();
            String reports = api.get(admin, "/api/v1/platform/review-reports").andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(JsonPath.<List<String>>read(reports, "$[*].reviewId")).contains(id);
            api.post(admin, "/api/v1/platform/reviews/{id}/moderation", "{\"decision\":\"HIDE\",\"note\":\"Lenguaje ofensivo\"}", id)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("HIDDEN"));

            api.get(w.other(), "/api/v1/public/branches/{b}/reviews", w.branchA()).andExpect(jsonPath("$.total").value(0));
            api.get(w.other(), "/api/v1/public/branches/{b}/rating", w.branchA()).andExpect(jsonPath("$.count").value(0));
            // Se conserva para el equipo (marcada) y en la base: nada se borra.
            api.get(w.ownerA(), "/api/v1/branches/{b}/reviews", w.branchA())
                    .andExpect(jsonPath("$.items[0].status").value("HIDDEN"));
            assertThat(jdbc.sql("select count(*) from review where id = cast(:id as uuid)").param("id", id)
                    .query(Integer.class).single()).isEqualTo(1);
            api.post(w.other(), "/api/v1/reviews/{id}/reports", "{\"reason\":\"SPAM\"}", id).andExpect(status().isNotFound());
        }
    }

    @Nested
    class SearchAndFavorites {

        @Test
        void searchByServiceCityDistanceAndRating() throws Exception {
            String done = completed(w.ownerA(), w.branchA(), w.corteA(), "09:30");
            review(done, "BRANCH", null, 5, "Top");

            // Por servicio: "tinte" solo esta en la sede B.
            api.get(w.other(), "/api/v1/public/search/branches?q=Tinte {t}", w.tag()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].id").value(w.branchB()))
                    .andExpect(jsonPath("$.items[0].priceFrom").value(90000.0))
                    .andExpect(jsonPath("$.items[0].matchedServices[0]").value("Tinte " + w.tag()));
            // Por ciudad y orden por calificacion: A (5) antes que B (sin resenas).
            api.get(w.other(), "/api/v1/public/search/branches?city=Ciudad{t}&sort=rating", w.tag())
                    .andExpect(jsonPath("$.total").value(2))
                    .andExpect(jsonPath("$.items[0].id").value(w.branchA()))
                    .andExpect(jsonPath("$.items[0].rating").value(5.0));
            // Por distancia desde el norte de Bogota: B queda mas cerca; con radio de 3 km solo B.
            api.get(w.other(), "/api/v1/public/search/branches?city=Ciudad{t}&lat=4.72&lng=-74.07&sort=distance", w.tag())
                    .andExpect(jsonPath("$.items[0].id").value(w.branchB()));
            api.get(w.other(), "/api/v1/public/search/branches?city=Ciudad{t}&lat=4.72&lng=-74.07&radiusKm=3", w.tag())
                    .andExpect(jsonPath("$.total").value(1));
            api.get(w.other(), "/api/v1/public/search/branches?city=Ciudad{t}&minRating=4", w.tag())
                    .andExpect(jsonPath("$.total").value(1));
            // Ordenamiento solo de la lista permitida.
            api.get(w.other(), "/api/v1/public/search/branches?sort=hackeo").andExpect(status().isUnprocessableContent());
            api.get(w.other(), "/api/v1/public/search/branches?sort=distance").andExpect(status().isUnprocessableContent());
            // Anonimo tambien puede buscar.
            mvc.perform(MockMvcRequestBuilders.get("/api/v1/public/search/branches?q={q}", "Centro " + w.tag()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        }

        @Test
        void professionalSearchOnlyShowsPublicProfiles() throws Exception {
            api.get(w.other(), "/api/v1/public/search/professionals?q=Ana {t}&specialty=COLORIMETRIA", w.tag())
                    .andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].places", hasSize(2)));
            api.put(w.ana(), "/api/v1/me/professional-profile",
                    "{\"displayName\":\"Ana %s\",\"publicProfileEnabled\":false,\"specialties\":[]}".formatted(w.tag()))
                    .andExpect(status().isOk());
            api.get(w.other(), "/api/v1/public/search/professionals?q=Ana {t}", w.tag()).andExpect(jsonPath("$.total").value(0));
            api.get(w.other(), "/api/v1/public/professionals/{p}/overview", w.anaId()).andExpect(status().isNotFound());
            api.put(w.customer(), "/api/v1/me/follows/professionals/{p}", "", w.anaId()).andExpect(status().isNotFound());
        }

        @Test
        void favoritesAndFollowsArePrivateAndIdempotent() throws Exception {
            api.put(w.customer(), "/api/v1/me/favorites/branches/{b}", "", w.branchA()).andExpect(status().isNoContent());
            api.put(w.customer(), "/api/v1/me/favorites/branches/{b}", "", w.branchA()).andExpect(status().isNoContent());
            api.put(w.customer(), "/api/v1/me/follows/professionals/{p}", "", w.anaId()).andExpect(status().isNoContent());
            api.get(w.customer(), "/api/v1/me/favorites").andExpect(jsonPath("$.branches", hasSize(1)))
                    .andExpect(jsonPath("$.professionals", hasSize(1)));
            api.get(w.other(), "/api/v1/me/favorites").andExpect(jsonPath("$.branches", hasSize(0)));
            api.delete(w.customer(), "/api/v1/me/favorites/branches/{b}", w.branchA()).andExpect(status().isNoContent());
            api.get(w.customer(), "/api/v1/me/favorites").andExpect(jsonPath("$.branches", hasSize(0)));
            api.put(w.customer(), "/api/v1/me/favorites/branches/{b}", "", UUID.randomUUID()).andExpect(status().isNotFound());
        }
    }
}
