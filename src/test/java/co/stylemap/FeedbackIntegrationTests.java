package co.stylemap;

import co.stylemap.support.Api;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Prueba piloto: comentarios y reportes de fallas desde la web o la app, revisados por la plataforma. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class FeedbackIntegrationTests {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    @Test
    void anyAccountReportsAndPlatformReviewsAndMarksFixed() throws Exception {
        String user = api.userToken("reporta");
        api.post(user, "/api/v1/me/feedback", "{\"kind\":\"NOPE\",\"message\":\"algo fallo aqui\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("INVALID_FEEDBACK_KIND"));
        api.post(user, "/api/v1/me/feedback", "{\"kind\":\"BUG\",\"message\":\"x\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("FEEDBACK_MESSAGE_REQUIRED"));
        String id = Api.id(api.post(user, "/api/v1/me/feedback",
                        "{\"kind\":\"BUG\",\"message\":\"El boton de reservar no responde\",\"page\":\"/reservar/abc\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.channel").value("WEB")));
        api.get(user, "/api/v1/me/feedback").andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].id").value(id));

        // Otra cuenta no ve los reportes ajenos ni la bandeja de la plataforma (404, como el resto de accesos denegados).
        String other = api.userToken("otro");
        api.get(other, "/api/v1/me/feedback").andExpect(jsonPath("$", hasSize(0)));
        api.get(other, "/api/v1/platform/feedback").andExpect(status().isNotFound());
        api.put(other, "/api/v1/platform/feedback/{id}", "{\"status\":\"FIXED\"}", id).andExpect(status().isNotFound());

        String admin = platformAdmin();
        api.get(admin, "/api/v1/platform/feedback").andExpect(jsonPath("$[*].id", hasItem(id)));
        api.put(admin, "/api/v1/platform/feedback/{id}", "{\"status\":\"WHATEVER\"}", id)
                .andExpect(status().isUnprocessableContent());
        api.put(admin, "/api/v1/platform/feedback/{id}", "{\"status\":\"FIXED\",\"note\":\"Corregido en la version de hoy\"}", id)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FIXED"))
                .andExpect(jsonPath("$.resolvedAt").isNotEmpty());
        api.get(admin, "/api/v1/platform/feedback?status=OPEN").andExpect(jsonPath("$[*].id", not(hasItem(id))));
        // La persona ve el estado y la nota.
        api.get(user, "/api/v1/me/feedback").andExpect(jsonPath("$[0].status").value("FIXED"))
                .andExpect(jsonPath("$[0].platformNote").value("Corregido en la version de hoy"));
        api.put(admin, "/api/v1/platform/feedback/{id}", "{\"status\":\"FIXED\"}", UUID.randomUUID())
                .andExpect(status().isNotFound());
    }

    private String platformAdmin() throws Exception {
        String email = api.newUser("plataforma");
        String token = api.login(email);
        UUID id = UUID.fromString(Api.json(api.get(token, "/api/v1/me"), "$.id"));
        jdbc.sql("insert into user_role_assignment (id, user_id, role_code, scope_type) values (:id, :u, 'PLATFORM_ADMIN', 'PLATFORM')")
                .param("id", UUID.randomUUID()).param("u", id).update();
        return token;
    }
}
