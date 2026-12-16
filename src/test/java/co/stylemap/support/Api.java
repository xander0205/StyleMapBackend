package co.stylemap.support;

import com.jayway.jsonpath.JsonPath;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Helper de pruebas: usuarios reales via /auth y llamadas autenticadas con Bearer. */
public record Api(MockMvc mvc) {

    public static final String PASSWORD = "Clave-Segura-123";

    public String newUser(String prefix) throws Exception {
        String email = prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.local";
        mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"%s\",\"acceptPrivacyPolicy\":true,\"acceptPilotTerms\":true}".formatted(email, PASSWORD, prefix)))
                .andExpect(status().isAccepted());
        return email;
    }

    public String login(String email) throws Exception {
        String body = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    /** Crea usuario, inicia sesion y devuelve su token. */
    public String userToken(String prefix) throws Exception {
        return login(newUser(prefix));
    }

    public ResultActions get(String token, String url, Object... vars) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url, vars)
                .header("Authorization", "Bearer " + token));
    }

    public ResultActions post(String token, String url, String json, Object... vars) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url, vars)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    /** POST con Idempotency-Key (null = sin cabecera). */
    public ResultActions postIdem(String token, String key, String url, String json, Object... vars) throws Exception {
        var req = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url, vars)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(json);
        if (key != null) {
            req.header("Idempotency-Key", key);
        }
        return mvc.perform(req);
    }

    public ResultActions put(String token, String url, String json, Object... vars) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(url, vars)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    public ResultActions patch(String token, String url, String ifMatch, String json, Object... vars) throws Exception {
        var req = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(url, vars)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(json);
        if (ifMatch != null) {
            req.header("If-Match", ifMatch);
        }
        return mvc.perform(req);
    }

    public ResultActions delete(String token, String url, Object... vars) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url, vars)
                .header("Authorization", "Bearer " + token));
    }

    public String createBusiness(String token, String name) throws Exception {
        return id(post(token, "/api/v1/businesses", "{\"name\":\"%s\"}".formatted(name)).andExpect(status().isCreated()));
    }

    public String createBranch(String token, String businessId, String name) throws Exception {
        return id(post(token, "/api/v1/businesses/{id}/branches",
                "{\"name\":\"%s\",\"addressLine\":\"Cl 1 # 2-3\",\"city\":\"Bogota\",\"queueEnabled\":true}".formatted(name),
                businessId).andExpect(status().isCreated()));
    }

    public static String id(ResultActions r) throws Exception {
        return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id");
    }

    public static String json(ResultActions r, String path) throws Exception {
        Object v = JsonPath.read(r.andReturn().getResponse().getContentAsString(), path);
        return v == null ? null : v.toString();
    }

}
