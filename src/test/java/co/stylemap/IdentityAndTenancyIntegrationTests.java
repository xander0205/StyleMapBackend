package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.support.Api;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fase 2: identidad, tenancy y contextos. Incluye las pruebas negativas obligatorias del doc 08
 * (casos 2, 3, 4, 8 y 15) para la parte de organizacion/sede/contexto.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class IdentityAndTenancyIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoginRateLimiter limiter;
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        limiter.reset();
    }

    @Nested
    class Authentication {

        @Test
        void registerLoginAndMe() throws Exception {
            String email = api.newUser("ana");
            String token = api.login(email);
            api.get(token, "/api/v1/me").andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value(email))
                    .andExpect(jsonPath("$.fullName").value("ana"))
                    .andExpect(jsonPath("$.roles", hasSize(0)));
        }

        @Test
        void registrationDoesNotRevealExistingEmails() throws Exception {
            String email = api.newUser("dup");
            String again = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"%s\",\"password\":\"Otra-Clave-9999\",\"fullName\":\"x\",\"acceptPrivacyPolicy\":true,\"acceptPilotTerms\":true}".formatted(email.toUpperCase())))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            assertThat(again).contains("Si el correo es valido");
            // La contrasena original sigue siendo la valida: el segundo registro no altero la cuenta.
            api.login(email);
            assertThat(jdbc.queryForObject("select count(*) from outbox_event where event_type = 'REGISTRATION_ATTEMPT_EXISTING_EMAIL' and aggregate_id = ?",
                    Integer.class, email)).isEqualTo(1);
        }

        @Test
        void wrongPasswordAndUnknownEmailGetTheSameAnswer() throws Exception {
            String email = api.newUser("bad");
            for (String e : new String[] {email, "nadie-" + email}) {
                mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"%s\",\"password\":\"incorrecta-123\"}".formatted(e)))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
            }
        }

        @Test
        void weakPasswordIsRejected() throws Exception {
            mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"weak@test.local\",\"password\":\"corta\",\"fullName\":\"x\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }

        @Test
        void loginIsRateLimited() throws Exception {
            String email = api.newUser("rl");
            int last = 0;
            for (int i = 0; i < 11; i++) {
                last = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"%s\",\"password\":\"incorrecta-123\"}".formatted(email)))
                        .andReturn().getResponse().getStatus();
            }
            assertThat(last).isEqualTo(429);
        }

        @Test
        void refreshTokenRotatesAndReuseRevokesTheWholeFamily() throws Exception {
            String email = api.newUser("rot");
            String first = mobileLogin(email);
            String second = mobileRefresh(first, 200);
            assertThat(second).isNotEqualTo(first);
            // Reutilizar el token ya rotado = posible robo: 401 y se revoca la familia completa.
            mobileRefresh(first, 401);
            mobileRefresh(second, 401);
        }

        @Test
        void webRefreshUsesHttpOnlyCookieAndRequiresCsrfHeader() throws Exception {
            String email = api.newUser("web");
            MockHttpServletResponse login = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, Api.PASSWORD)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.refreshToken").doesNotExist())
                    .andReturn().getResponse();
            String setCookie = login.getHeader("Set-Cookie");
            assertThat(setCookie).contains("HttpOnly", "SameSite=Strict", "Path=/api/v1/auth");
            Cookie cookie = login.getCookie("sm_rt");

            mvc.perform(post("/api/v1/auth/refresh").cookie(cookie)).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/auth/refresh").cookie(cookie).header("X-Requested-With", "XMLHttpRequest"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").exists());
        }

        @Test
        void logoutRevokesRefreshToken() throws Exception {
            String rt = mobileLogin(api.newUser("out"));
            mvc.perform(post("/api/v1/auth/logout").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"refreshToken\":\"%s\"}".formatted(rt))).andExpect(status().isNoContent());
            mobileRefresh(rt, 401);
        }

        @Test
        void protectedEndpointsRejectMissingOrTamperedTokens() throws Exception {
            mvc.perform(get("/api/v1/me")).andExpect(status().isUnauthorized());
            String token = api.userToken("tamper");
            String tampered = token.substring(0, token.length() - 4) + "AAAA";
            api.get(tampered, "/api/v1/me").andExpect(status().isUnauthorized());
        }

        private String mobileLogin(String email) throws Exception {
            String body = mvc.perform(post("/api/v1/auth/login").header("X-Client-Type", "mobile")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, Api.PASSWORD)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            return JsonPath.read(body, "$.refreshToken");
        }

        private String mobileRefresh(String rt, int expectedStatus) throws Exception {
            MockHttpServletResponse r = mvc.perform(post("/api/v1/auth/refresh").header("X-Client-Type", "mobile")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"%s\"}".formatted(rt)))
                    .andReturn().getResponse();
            assertThat(r.getStatus()).isEqualTo(expectedStatus);
            return expectedStatus == 200 ? JsonPath.read(r.getContentAsString(), "$.refreshToken") : null;
        }
    }

    @Nested
    class TenantIsolation {

        @Test
        void businessCreatesTenantOwnerRoleAndBranchContext() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Barberia Uno");
            String branch = api.createBranch(owner, biz, "Centro");

            api.get(owner, "/api/v1/me").andExpect(jsonPath("$.roles[0].role").value("BUSINESS_OWNER"));
            String contextId = Api.json(api.get(owner, "/api/v1/branches/{id}", branch).andExpect(status().isOk()),
                    "$.operatingContextId");
            api.get(owner, "/api/v1/contexts/{id}", contextId).andExpect(status().isOk())
                    .andExpect(jsonPath("$.type").value("BUSINESS_BRANCH"))
                    .andExpect(jsonPath("$.branchId").value(branch));
            api.get(owner, "/api/v1/businesses").andExpect(jsonPath("$[*].id", hasItem(biz)));
        }

        /** Doc 08 casos 2 y 15: B no puede ver ni tocar nada de A alterando IDs; siempre 404, nunca 403. */
        @Test
        void businessBCannotReachAnythingOfBusinessA() throws Exception {
            String ownerA = api.userToken("ownerA");
            String ownerB = api.userToken("ownerB");
            String bizA = api.createBusiness(ownerA, "Negocio A");
            String branchA = api.createBranch(ownerA, bizA, "A Centro");
            String contextA = Api.json(api.get(ownerA, "/api/v1/branches/{id}", branchA), "$.operatingContextId");
            api.createBusiness(ownerB, "Negocio B");

            api.get(ownerB, "/api/v1/businesses/{id}", bizA).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
            api.get(ownerB, "/api/v1/businesses/{id}/branches", bizA).andExpect(status().isNotFound());
            api.get(ownerB, "/api/v1/branches/{id}", branchA).andExpect(status().isNotFound());
            api.get(ownerB, "/api/v1/contexts/{id}", contextA).andExpect(status().isNotFound());
            api.post(ownerB, "/api/v1/businesses/{id}/branches",
                    "{\"name\":\"Intrusa\",\"addressLine\":\"x\",\"city\":\"y\"}", bizA).andExpect(status().isNotFound());
            api.patch(ownerB, "/api/v1/branches/{id}", "0", "{\"queueEnabled\":false}", branchA).andExpect(status().isNotFound());
            api.post(ownerB, "/api/v1/branches/{id}/staff", "{\"email\":\"x@test.local\",\"role\":\"BRANCH_ADMIN\"}", branchA)
                    .andExpect(status().isNotFound());
            api.get(ownerB, "/api/v1/businesses").andExpect(jsonPath("$[*].id", not(hasItem(bizA))));
            api.get(ownerB, "/api/v1/me/contexts").andExpect(jsonPath("$[*].id", not(hasItem(contextA))));

            // Nada cambio en A y los intentos quedaron auditados como DENIED.
            api.get(ownerA, "/api/v1/businesses/{id}/branches", bizA).andExpect(jsonPath("$", hasSize(1)));
            assertThat(jdbc.queryForObject("select count(*) from audit_log where outcome = 'DENIED' and entity_id in (?, ?, ?)",
                    Integer.class, bizA, branchA, contextA)).isGreaterThanOrEqualTo(6);
        }

        /** Doc 08 caso 8: un administrador solo modifica las sedes autorizadas. */
        @Test
        void branchAdminOnlyManagesItsOwnBranch() throws Exception {
            String owner = api.userToken("owner");
            String adminEmail = api.newUser("sedeadmin");
            String biz = api.createBusiness(owner, "Salon Dos Sedes");
            String b1 = api.createBranch(owner, biz, "Sede 1");
            String b2 = api.createBranch(owner, biz, "Sede 2");
            api.post(owner, "/api/v1/branches/{id}/staff", "{\"email\":\"%s\",\"role\":\"BRANCH_ADMIN\"}".formatted(adminEmail), b1)
                    .andExpect(status().isNoContent());
            String admin = api.login(adminEmail);

            api.get(admin, "/api/v1/businesses/{id}/branches", biz).andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].id").value(b1));
            String etag = api.get(admin, "/api/v1/branches/{id}", b1).andExpect(status().isOk())
                    .andReturn().getResponse().getHeader("ETag");
            api.patch(admin, "/api/v1/branches/{id}", etag, "{\"onlineBookingEnabled\":false}", b1)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.onlineBookingEnabled").value(false));

            api.get(admin, "/api/v1/branches/{id}", b2).andExpect(status().isNotFound());
            api.patch(admin, "/api/v1/branches/{id}", "0", "{\"queueEnabled\":false}", b2).andExpect(status().isNotFound());
            api.post(admin, "/api/v1/businesses/{id}/branches", "{\"name\":\"X\",\"addressLine\":\"x\",\"city\":\"y\"}", biz)
                    .andExpect(status().isNotFound());
            // Un admin de sede no puede crear otros admins, pero si recepcion en su sede.
            String other = api.newUser("otro");
            api.post(admin, "/api/v1/branches/{id}/staff", "{\"email\":\"%s\",\"role\":\"BRANCH_ADMIN\"}".formatted(other), b1)
                    .andExpect(status().isNotFound());
            api.post(admin, "/api/v1/branches/{id}/staff", "{\"email\":\"%s\",\"role\":\"BRANCH_RECEPTION\"}".formatted(other), b1)
                    .andExpect(status().isNoContent());
        }

        @Test
        void staleVersionIsRejectedWithPreconditionFailed() throws Exception {
            String owner = api.userToken("owner");
            String branch = api.createBranch(owner, api.createBusiness(owner, "Versionado"), "Unica");
            api.patch(owner, "/api/v1/branches/{id}", "\"0\"", "{\"name\":\"Nuevo nombre\"}", branch).andExpect(status().isOk());
            api.patch(owner, "/api/v1/branches/{id}", "\"0\"", "{\"name\":\"Otro\"}", branch)
                    .andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
            api.patch(owner, "/api/v1/branches/{id}", null, "{\"name\":\"Otro\"}", branch)
                    .andExpect(status().isPreconditionRequired());
        }

        @Test
        void branchMustEnableAtLeastOneMode() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Modos");
            api.post(owner, "/api/v1/businesses/{id}/branches",
                            "{\"name\":\"S\",\"addressLine\":\"x\",\"city\":\"y\",\"appointmentsEnabled\":false,\"queueEnabled\":false}", biz)
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("BRANCH_MODE_REQUIRED"));
            api.post(owner, "/api/v1/businesses/{id}/branches",
                            "{\"name\":\"S\",\"addressLine\":\"x\",\"city\":\"y\",\"timezone\":\"Marte/Olympus\"}", biz)
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("INVALID_TIMEZONE"));
        }

        @Test
        void organizationAdminCoversBrandsAndBusinessesButOthersCannotUseTheBrand() throws Exception {
            String orgAdmin = api.userToken("org");
            String outsider = api.userToken("outsider");
            String org = Api.id(api.post(orgAdmin, "/api/v1/organizations", "{\"name\":\"Grupo Belleza\"}").andExpect(status().isCreated()));
            String brand = Api.id(api.post(orgAdmin, "/api/v1/organizations/{id}/brands", "{\"name\":\"Marca Uno\"}", org)
                    .andExpect(status().isCreated()));
            String biz = Api.id(api.post(orgAdmin, "/api/v1/businesses", "{\"name\":\"Marca Uno Sur\",\"brandId\":\"%s\"}".formatted(brand))
                    .andExpect(status().isCreated()));
            api.createBranch(orgAdmin, biz, "Sur 1");
            api.get(orgAdmin, "/api/v1/businesses/{id}/branches", biz).andExpect(jsonPath("$", hasSize(1)));

            api.post(outsider, "/api/v1/businesses", "{\"name\":\"Colado\",\"brandId\":\"%s\"}".formatted(brand))
                    .andExpect(status().isNotFound());
            api.get(outsider, "/api/v1/organizations/{id}", org).andExpect(status().isNotFound());
            api.get(outsider, "/api/v1/organizations/{id}/brands", org).andExpect(status().isNotFound());
        }
    }

    @Nested
    class IndependentWorkspace {

        /** Doc 08 casos 3 y 4: el profesional ve su espacio independiente; ningun negocio puede verlo. */
        @Test
        void onlyTheProfessionalSeesTheirIndependentWorkspace() throws Exception {
            String pro = api.userToken("pro");
            String owner = api.userToken("owner");
            api.createBranch(owner, api.createBusiness(owner, "Negocio del pro"), "Sede");

            String ctx = Api.id(api.post(pro, "/api/v1/me/independent-workspace", "{\"displayName\":\"Pro a domicilio\"}")
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.type").value("INDEPENDENT")));
            api.post(pro, "/api/v1/me/independent-workspace", "{\"displayName\":\"Otro\"}")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INDEPENDENT_WORKSPACE_EXISTS"));

            api.get(pro, "/api/v1/contexts/{id}", ctx).andExpect(status().isOk());
            api.get(pro, "/api/v1/me/contexts").andExpect(jsonPath("$[*].id", hasItem(ctx)));

            api.get(owner, "/api/v1/contexts/{id}", ctx).andExpect(status().isNotFound());
            api.get(owner, "/api/v1/me/contexts").andExpect(jsonPath("$[*].id", not(hasItem(ctx))));
        }

        /** Identidad global: la misma persona es admin de sede en un negocio y tiene su espacio independiente. */
        @Test
        void sameIdentityWorksInBusinessAndIndependentContextsSeparately() throws Exception {
            String owner = api.userToken("owner");
            String proEmail = api.newUser("pro");
            String biz = api.createBusiness(owner, "Negocio con pro");
            String branch = api.createBranch(owner, biz, "Sede pro");
            api.post(owner, "/api/v1/branches/{id}/staff", "{\"email\":\"%s\",\"role\":\"BRANCH_RECEPTION\"}".formatted(proEmail), branch)
                    .andExpect(status().isNoContent());
            String pro = api.login(proEmail);
            api.post(pro, "/api/v1/me/independent-workspace", "{\"displayName\":\"Pro independiente\"}").andExpect(status().isCreated());

            api.get(pro, "/api/v1/me/contexts").andExpect(jsonPath("$", hasSize(2)))
                    .andExpect(jsonPath("$[*].type", hasItem("INDEPENDENT")))
                    .andExpect(jsonPath("$[*].type", hasItem("BUSINESS_BRANCH")));
            // El negocio solo ve su propia sede: el contexto independiente no aparece en nada que el negocio consulte.
            api.get(owner, "/api/v1/me/contexts").andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].type").value("BUSINESS_BRANCH"));
            assertThat(jdbc.queryForObject("select count(*) from user_account where email = ?", Integer.class, proEmail)).isEqualTo(1);
        }
    }
}
