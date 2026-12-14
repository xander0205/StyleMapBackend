package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.notifications.application.NotificationWorker;
import co.stylemap.notifications.infrastructure.InMemoryEmailSender;
import co.stylemap.support.Api;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Perfil gestionado por el negocio (correo corporativo): el negocio crea la cuenta y edita el perfil; la persona activa
 * su cuenta con un enlace de un solo uso, ocupa un cupo del negocio y no tiene plan ni espacio independiente propios.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ManagedProfessionalsIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired NotificationWorker worker;
    @Autowired InMemoryEmailSender mail;
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        limiter.reset();
    }

    @Test
    void businessCreatesManagesAndThePersonActivatesTheCorporateAccount() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String owner = api.userToken("owner");
        String biz = api.createBusiness(owner, "Salon Corporativo " + tag);
        String email = "estilista-" + tag + "@salon-corp.test";

        api.post(owner, "/api/v1/businesses/{id}/managed-professionals",
                "{\"email\":\"%s\",\"fullName\":\"Laura Gomez\",\"displayName\":\"Laura\",\"specialties\":[\"CORTE_CABELLO\"]}"
                        .formatted(email), biz).andExpect(status().isAccepted());
        String userId = Api.json(api.get(owner, "/api/v1/businesses/{id}/managed-professionals", biz)
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].activated").value(false))
                .andExpect(jsonPath("$[0].engagementStatus").value("ACTIVE")), "$[0].userId");
        // El vinculo aparece en el equipo del negocio (ocupa cupo) marcado como gestionado.
        api.get(owner, "/api/v1/businesses/{id}/professionals", biz)
                .andExpect(jsonPath("$[0].managedByThisBusiness").value(true));

        // Otro negocio no ve ni edita ese perfil.
        String other = api.userToken("otro");
        String otherBiz = api.createBusiness(other, "Otro " + tag);
        api.put(other, "/api/v1/businesses/{id}/managed-professionals/{u}",
                "{\"displayName\":\"X\",\"publicProfileEnabled\":true}", otherBiz, userId).andExpect(status().isNotFound());
        api.put(owner, "/api/v1/businesses/{id}/managed-professionals/{u}",
                "{\"displayName\":\"Laura G.\",\"headline\":\"Colorista\",\"publicProfileEnabled\":true,\"specialties\":[\"CORTE_CABELLO\"]}",
                biz, userId).andExpect(jsonPath("$.displayName").value("Laura G."));

        // Correo de activacion con enlace; solo sirve una vez.
        while (worker.processBatch(200) > 0) {
            // procesa el outbox
        }
        String body = mail.sent().stream().filter(m -> m.to().equals(email)).reduce((a, b) -> b).orElseThrow().body();
        Matcher m = Pattern.compile("/activar\\?token=([^ ]+) ").matcher(body);
        assertThat(m.find()).isTrue();
        String token = URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
        String activated = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"%s\",\"password\":\"Clave-Corporativa-1\"}".formatted(token)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String laura = JsonPath.read(activated, "$.accessToken");
        mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"%s\",\"password\":\"Otra-Clave-12345\"}".formatted(token)))
                .andExpect(status().isUnprocessableContent());
        api.post(owner, "/api/v1/businesses/{id}/managed-professionals/{u}/activation", "{}", biz, userId)
                .andExpect(status().isConflict());

        // La persona ve quien gestiona su perfil y no puede editarlo ni tener plan, espacio o historial propios.
        api.get(laura, "/api/v1/me/professional-profile").andExpect(jsonPath("$.managedBy.businessId").value(biz))
                .andExpect(jsonPath("$.headline").value("Colorista"));
        api.put(laura, "/api/v1/me/professional-profile", "{\"displayName\":\"Yo\",\"publicProfileEnabled\":true}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROFILE_MANAGED_BY_BUSINESS"));
        api.post(laura, "/api/v1/me/independent-workspace", "{\"displayName\":\"Laura\",\"timezone\":\"America/Bogota\"}")
                .andExpect(status().isConflict());
        api.post(laura, "/api/v1/me/work-history",
                        "{\"businessId\":\"%s\",\"roleTitle\":\"Colorista\",\"startedOn\":\"2024-01-01\"}".formatted(biz))
                .andExpect(status().isConflict());

        // Otro negocio no puede vincular esa cuenta corporativa (misma respuesta, sin efecto).
        api.post(other, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(email), otherBiz);
        api.get(other, "/api/v1/businesses/{id}/professionals", otherBiz).andExpect(jsonPath("$", hasSize(0)));

        // Un correo que ya tiene cuenta no crea perfil gestionado: recibe la invitacion normal.
        String personal = api.newUser("personal");
        api.post(owner, "/api/v1/businesses/{id}/managed-professionals",
                "{\"email\":\"%s\",\"fullName\":\"Persona\"}".formatted(personal), biz).andExpect(status().isAccepted());
        api.get(owner, "/api/v1/businesses/{id}/managed-professionals", biz).andExpect(jsonPath("$", hasSize(1)));
        api.get(owner, "/api/v1/businesses/{id}/professionals", biz).andExpect(jsonPath("$", hasSize(2)));
    }
}
