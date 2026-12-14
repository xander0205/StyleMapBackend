package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Datos de contacto propios: telefono, direccion y correo alterno. El correo de la cuenta no cambia. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ContactDetailsIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired JdbcClient jdbc;
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        limiter.reset();
    }

    @Test
    void eachUserKeepsTheirOwnContactAndTheLoginEmailNeverChanges() throws Exception {
        String email = api.newUser("contacto");
        String token = api.login(email);
        api.get(token, "/api/v1/me/contact").andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.phone").doesNotExist());

        api.put(token, "/api/v1/me/contact", """
                {"phone":"+57 300 123 4567","address":"Calle 45 # 12-30, Bogotá","altEmail":"Otro@Correo.test","email":"cambio@x.test"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value("+57 300 123 4567"))
                .andExpect(jsonPath("$.address").value("Calle 45 # 12-30, Bogotá"))
                .andExpect(jsonPath("$.altEmail").value("otro@correo.test"))
                // El correo de la cuenta no se toca aunque venga en el cuerpo.
                .andExpect(jsonPath("$.email").value(email));
        api.get(token, "/api/v1/me").andExpect(jsonPath("$.email").value(email));

        // Validaciones con codigo estable.
        api.put(token, "/api/v1/me/contact", "{\"phone\":\"abc\"}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INVALID_PHONE"));
        api.put(token, "/api/v1/me/contact", "{\"altEmail\":\"no-es-correo\"}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INVALID_EMAIL"));
        api.put(token, "/api/v1/me/contact", "{\"altEmail\":\"%s\"}".formatted(email.toUpperCase()))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("ALT_EMAIL_SAME_AS_LOGIN"));

        // Otro usuario ve solo lo suyo.
        String other = api.userToken("otro");
        api.get(other, "/api/v1/me/contact").andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.address").doesNotExist());

        // Vaciar un campo lo borra; la auditoria no guarda los valores.
        api.put(token, "/api/v1/me/contact", "{\"phone\":\"\",\"address\":\"Calle 45 # 12-30, Bogotá\",\"altEmail\":null}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.phone").doesNotExist()).andExpect(jsonPath("$.altEmail").doesNotExist());
        String audited = jdbc.sql("select new_state::text from audit_log where action = 'CONTACT_DETAILS_UPDATED' order by occurred_at desc limit 1")
                .query(String.class).single();
        assertThat(audited).doesNotContain("Calle 45").doesNotContain("300");
    }
}
