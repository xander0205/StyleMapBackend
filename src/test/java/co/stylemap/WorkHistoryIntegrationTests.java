package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.support.Api;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Experiencia laboral verificada: el profesional la pide, el negocio la verifica y puede reseñarla, y el profesional
 * decide qué se muestra. Cada negocio solo ve lo suyo.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class WorkHistoryIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        limiter.reset();
    }

    @Test
    void professionalRequestsBusinessVerifiesAndReviewsAndProfessionalDecidesWhatIsPublic() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String owner = api.userToken("owner");
        String biz = api.createBusiness(owner, "Salon Historico " + tag);
        String other = api.userToken("otro");
        String otherBiz = api.createBusiness(other, "Otro Negocio " + tag);
        String pro = api.userToken("pro");
        api.put(pro, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Pro %s\",\"publicProfileEnabled\":true}".formatted(tag)).andExpect(status().isOk());
        String proId = Api.json(api.get(pro, "/api/v1/me"), "$.id");

        api.get(pro, "/api/v1/public/businesses?q=historico " + tag).andExpect(jsonPath("$[0].id").value(biz));
        api.post(pro, "/api/v1/me/work-history",
                        "{\"businessId\":\"%s\",\"roleTitle\":\"Colorista\",\"startedOn\":\"2099-01-01\"}".formatted(biz))
                .andExpect(status().isUnprocessableContent());
        String claim = Api.id(api.post(pro, "/api/v1/me/work-history",
                "{\"businessId\":\"%s\",\"roleTitle\":\"Colorista\",\"startedOn\":\"2022-03-01\",\"endedOn\":\"2024-06-30\"}"
                        .formatted(biz)).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING")));
        api.post(pro, "/api/v1/me/work-history",
                        "{\"businessId\":\"%s\",\"roleTitle\":\"Otra\",\"startedOn\":\"2022-03-01\"}".formatted(biz))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WORK_HISTORY_EXISTS"));

        // Otro negocio no ve ni responde solicitudes ajenas.
        api.get(other, "/api/v1/businesses/{id}/work-history-claims", otherBiz).andExpect(jsonPath("$", hasSize(0)));
        api.post(other, "/api/v1/businesses/{id}/work-history-claims/{c}/verify", "{}", otherBiz, claim)
                .andExpect(status().isNotFound());
        api.get(other, "/api/v1/businesses/{id}/work-history-claims", biz).andExpect(status().isNotFound());

        api.get(owner, "/api/v1/businesses/{id}/work-history-claims?status=PENDING", biz)
                .andExpect(jsonPath("$[0].professionalName").value("Pro " + tag));
        api.post(owner, "/api/v1/businesses/{id}/work-history-claims/{c}/verify",
                        "{\"endedOn\":\"2024-05-31\",\"rating\":5,\"comment\":\"Excelente colorista, puntual.\"}", biz, claim)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VERIFIED"))
                .andExpect(jsonPath("$.endedOn").value("2024-05-31"));

        // Por defecto se muestra el negocio pero no la resena: el profesional decide.
        api.get(owner, "/api/v1/public/professionals/{u}/experience", proId)
                .andExpect(jsonPath("$[0].businessName").value("Salon Historico " + tag))
                .andExpect(jsonPath("$[0].months").value(26))
                .andExpect(jsonPath("$[0].businessComment").doesNotExist());
        api.put(pro, "/api/v1/me/work-history/{id}/visibility", "{\"showBusiness\":true,\"showReview\":true}", claim)
                .andExpect(jsonPath("$.showReview").value(true));
        api.get(owner, "/api/v1/public/professionals/{u}/experience", proId)
                .andExpect(jsonPath("$[0].businessRating").value(5))
                .andExpect(jsonPath("$[0].businessComment").value("Excelente colorista, puntual."));
        api.put(pro, "/api/v1/me/work-history/{id}/visibility", "{\"showBusiness\":false,\"showReview\":true}", claim)
                .andExpect(jsonPath("$.showReview").value(false));
        api.get(owner, "/api/v1/public/professionals/{u}/experience", proId).andExpect(jsonPath("$", hasSize(0)));

        // Retirar no borra: deja de verse y el profesional puede volver a pedirla.
        api.delete(pro, "/api/v1/me/work-history/{id}", claim).andExpect(status().isNoContent());
        api.get(pro, "/api/v1/me/work-history").andExpect(jsonPath("$", hasSize(0)));
        api.post(pro, "/api/v1/me/work-history",
                        "{\"businessId\":\"%s\",\"roleTitle\":\"Colorista\",\"startedOn\":\"2022-03-01\"}".formatted(biz))
                .andExpect(status().isCreated());
    }
}
