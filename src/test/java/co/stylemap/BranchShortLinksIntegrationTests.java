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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Fase 11: enlace corto de cada sede (/s/<slug>) para los QR de reservas y fila. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "stylemap.public-android-app-url=https://expo.dev/artifacts/eas/prueba.apk")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class BranchShortLinksIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        limiter.reset();
    }

    @Test
    void eachBranchGetsAUniqueReadableLinkThatResolvesPublicly() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String owner = api.userToken("dueno");
        String biz = api.createBusiness(owner, "Barbería Ñandú " + tag);
        String first = api.createBranch(owner, biz, "Centro");
        // Otro negocio con el mismo nombre y la misma sede (el plan gratis permite una sede por negocio).
        String owner2 = api.userToken("otro");
        String twin = api.createBusiness(owner2, "Barbería Ñandú " + tag);
        String second = api.createBranch(owner2, twin, "Centro");

        String slug1 = Api.json(api.get(owner, "/api/v1/branches/{id}", first), "$.slug");
        String slug2 = Api.json(api.get(owner2, "/api/v1/branches/{id}", second), "$.slug");
        assertThat(slug1).isEqualTo("barberia-nandu-" + tag + "-centro");
        assertThat(slug2).isEqualTo(slug1 + "-2");

        // Si la sede se llama igual que el negocio, no se repite.
        String same = api.createBranch(owner2, api.createBusiness(owner2, "Studio " + tag), "Studio " + tag);
        assertThat(Api.json(api.get(owner2, "/api/v1/branches/{id}", same), "$.slug")).isEqualTo("studio-" + tag);

        // Sin sesion: el QR lleva a la sede.
        mvc.perform(get("/api/v1/public/branch-links/{s}", slug1.toUpperCase())).andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").value(first)).andExpect(jsonPath("$.slug").value(slug1));
        mvc.perform(get("/api/v1/public/branch-links/{s}", "no-existe-" + tag)).andExpect(status().isNotFound());
    }

    @Test
    void theBusinessCanChangeItsLinkWithValidation() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String owner = api.userToken("dueno");
        String biz = api.createBusiness(owner, "Spa " + tag);
        String branch = api.createBranch(owner, biz, "Norte");
        String owner2 = api.userToken("vecino");
        String other = api.createBranch(owner2, api.createBusiness(owner2, "Spa Vecino " + tag), "Sur");
        String otherSlug = Api.json(api.get(owner2, "/api/v1/branches/{id}", other), "$.slug");

        String wanted = "spa-norte-" + tag;
        api.patch(owner, "/api/v1/branches/{id}", "0", "{\"slug\":\"%s\"}".formatted(wanted), branch)
                .andExpect(status().isOk()).andExpect(jsonPath("$.slug").value(wanted));
        mvc.perform(get("/api/v1/public/branch-links/{s}", wanted)).andExpect(jsonPath("$.branchId").value(branch));

        api.patch(owner, "/api/v1/branches/{id}", "1", "{\"slug\":\"Con Tildes ñ\"}", branch)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("BRANCH_SLUG_INVALID"));
        api.patch(owner, "/api/v1/branches/{id}", "1", "{\"slug\":\"admin\"}", branch)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("BRANCH_SLUG_RESERVED"));
        api.patch(owner, "/api/v1/branches/{id}", "1", "{\"slug\":\"%s\"}".formatted(otherSlug), branch)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BRANCH_SLUG_TAKEN"));

        // Otro negocio no puede tocar el enlace de esta sede.
        String intruder = api.userToken("intruso");
        api.patch(intruder, "/api/v1/branches/{id}", "1", "{\"slug\":\"robado-%s\"}".formatted(tag), branch)
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/branch-links/{s}", wanted)).andExpect(jsonPath("$.branchId").value(branch));
    }

    @Test
    void theAndroidDownloadLinkIsPublic() throws Exception {
        mvc.perform(get("/api/v1/public/app-links")).andExpect(status().isOk())
                .andExpect(jsonPath("$.androidAppUrl").value("https://expo.dev/artifacts/eas/prueba.apk"));
    }
}
