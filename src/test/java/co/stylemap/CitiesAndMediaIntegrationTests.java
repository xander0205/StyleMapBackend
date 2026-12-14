package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.support.Api;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ajuste 2026-12-13: autocompletar de ciudades, sedes enlazadas al catalogo, logos de negocio y fotos de profesional. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class CitiesAndMediaIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    Api api;
    String tag;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        limiter.reset();
        tag = UUID.randomUUID().toString().substring(0, 6);
    }

    // ---------------- Ciudades ----------------

    @Test
    void autocompletaCiudadesConDepartamentoSinTildes() throws Exception {
        anon("/api/v1/public/cities?q=cart").andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Cartagena"))
                .andExpect(jsonPath("$[0].department").value("Bolívar"))
                .andExpect(jsonPath("$[0].label").value("Cartagena, Bolívar"))
                .andExpect(jsonPath("$[0].id").value("cartagena-bolivar"));
        anon("/api/v1/public/cities?q=medellin").andExpect(jsonPath("$[0].name").value("Medellín"));
        anon("/api/v1/public/cities?q=BOGOT").andExpect(jsonPath("$[0].label").value("Bogotá, D.C."));
        // Por departamento tambien: "bolivar" trae ciudades de Bolivar.
        anon("/api/v1/public/cities?q=bolivar&limit=20").andExpect(jsonPath("$[*].name", hasItem("Cartagena")));
        anon("/api/v1/public/cities?q=a&limit=3").andExpect(jsonPath("$.length()", lessThanOrEqualTo(3)));
        anon("/api/v1/public/cities?q=" + "x".repeat(70)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("QUERY_TOO_LONG"));
    }

    @Test
    void sedeEnlazadaAlCatalogoSeFiltraPorCiudad() throws Exception {
        String owner = api.userToken("dueno");
        String biz = api.createBusiness(owner, "Spa " + tag);
        String branch = Api.id(api.post(owner, "/api/v1/businesses/{id}/branches",
                "{\"name\":\"Bocagrande %s\",\"addressLine\":\"Av 1\",\"cityId\":\"cartagena-bolivar\"}".formatted(tag), biz)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.city").value("Cartagena"))
                .andExpect(jsonPath("$.cityId").value("cartagena-bolivar"))
                .andExpect(jsonPath("$.department").value("Bolívar")));
        // Texto libre reconocido: "bogota" (sin tilde) queda enlazado a Bogota.
        api.post(owner, "/api/v1/businesses/{id}/branches",
                "{\"name\":\"Centro %s\",\"addressLine\":\"Av 2\",\"city\":\"bogota\"}".formatted(tag), biz)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.cityId").value("bogota-bogota-d-c"));
        api.post(owner, "/api/v1/businesses/{id}/branches", "{\"name\":\"X\",\"addressLine\":\"Av 3\",\"cityId\":\"nada\"}", biz)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("UNKNOWN_CITY"));
        api.post(owner, "/api/v1/businesses/{id}/branches", "{\"name\":\"X\",\"addressLine\":\"Av 3\"}", biz)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("CITY_REQUIRED"));

        anon("/api/v1/public/search/branches?cityId=cartagena-bolivar&q=" + tag).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(branch))
                .andExpect(jsonPath("$.items[0].department").value("Bolívar"));
        // Busqueda por texto sin tildes y por departamento.
        anon("/api/v1/public/search/branches?cityId=cartagena-bolivar&q={q}", "bolívar")
                .andExpect(jsonPath("$.items[*].id", hasItem(branch)));
        anon("/api/v1/public/search/branches?city=CARTAGENA&q=" + tag).andExpect(jsonPath("$.total").value(1));
        anon("/api/v1/public/cities?q=cartagena").andExpect(jsonPath("$[0].branchCount", org.hamcrest.Matchers.greaterThan(0)));
    }

    // ---------------- Logos ----------------

    @Test
    void logoDelNegocioSeRecodificaYApareceEnLaBusqueda() throws Exception {
        String owner = api.userToken("dueno");
        String biz = api.createBusiness(owner, "Barberia " + tag);
        String branch = api.createBranch(owner, biz, "Centro " + tag);

        String url = Api.json(upload(owner, "/api/v1/businesses/{id}/logo", png(1200, 600, true), "logo.png", biz)
                .andExpect(status().isOk()).andExpect(jsonPath("$.logoUrl", startsWith("/api/v1/public/media/"))), "$.logoUrl");
        byte[] stored = mvc.perform(MockMvcRequestBuilders.get(url)).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Cache-Control", containsString("immutable")))
                .andReturn().getResponse().getContentAsByteArray();
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(stored));
        assertThat(img.getWidth()).isEqualTo(512);
        assertThat(img.getHeight()).isEqualTo(256);

        anon("/api/v1/public/search/branches?q=" + tag).andExpect(jsonPath("$.items[0].logoUrl").value(url));
        anon("/api/v1/public/branches/{id}", branch).andExpect(jsonPath("$.logoUrl").value(url));

        // Reemplazar elimina la imagen anterior.
        String url2 = Api.json(upload(owner, "/api/v1/businesses/{id}/logo", png(300, 300, false), "logo.png", biz)
                .andExpect(status().isOk()), "$.logoUrl");
        assertThat(url2).isNotEqualTo(url);
        mvc.perform(MockMvcRequestBuilders.get(url)).andExpect(status().isNotFound());
        mvc.perform(MockMvcRequestBuilders.get(url2)).andExpect(header().string("Content-Type", "image/jpeg"));

        api.delete(owner, "/api/v1/businesses/{id}/logo", biz).andExpect(status().isNoContent());
        api.get(owner, "/api/v1/businesses/{id}", biz).andExpect(jsonPath("$.logoUrl").value(nullValue()));
        mvc.perform(MockMvcRequestBuilders.get(url2)).andExpect(status().isNotFound());
    }

    @Test
    void soloElNegocioCambiaSuLogoYSoloAceptaImagenesReales() throws Exception {
        String owner = api.userToken("dueno");
        String biz = api.createBusiness(owner, "Salon " + tag);
        String other = api.userToken("otro");
        // Otro usuario no ve el negocio: 404, igual que en el resto de la API (no revela que existe).
        upload(other, "/api/v1/businesses/{id}/logo", png(200, 200, false), "logo.png", biz).andExpect(status().isNotFound());
        mvc.perform(MockMvcRequestBuilders.multipart(HttpMethod.PUT, "/api/v1/businesses/{id}/logo", biz)
                .file(new MockMultipartFile("file", "logo.png", "image/png", png(200, 200, false))))
                .andExpect(status().isUnauthorized());
        // SVG (puede llevar scripts) y archivos disfrazados se rechazan.
        upload(owner, "/api/v1/businesses/{id}/logo",
                "<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8),
                "logo.png", biz).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_IMAGE"));
        byte[] fakePng = new byte[64];
        System.arraycopy(new byte[] {(byte) 0x89, 'P', 'N', 'G'}, 0, fakePng, 0, 4);
        upload(owner, "/api/v1/businesses/{id}/logo", fakePng, "logo.png", biz).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_IMAGE"));
        upload(owner, "/api/v1/businesses/{id}/logo", png(8, 8, false), "logo.png", biz)
                .andExpect(jsonPath("$.code").value("IMAGE_TOO_SMALL"));
        anon("/api/v1/public/media/{id}", UUID.randomUUID()).andExpect(status().isNotFound());
    }

    // ---------------- Fotos de profesionales ----------------

    @Test
    void fotoDelProfesionalSeRecortaCuadradaYEsPublica() throws Exception {
        String pro = api.userToken("pro");
        upload(pro, "/api/v1/me/professional-profile/photo", jpeg(1200, 800), "yo.jpg")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROFESSIONAL_PROFILE_REQUIRED"));
        api.put(pro, "/api/v1/me/professional-profile",
                "{\"displayName\":\"Vale %s\",\"headline\":\"Estilista\",\"publicProfileEnabled\":true,\"specialties\":[]}"
                        .formatted(tag)).andExpect(status().isOk());
        String url = Api.json(upload(pro, "/api/v1/me/professional-profile/photo", jpeg(1200, 800), "yo.jpg")
                .andExpect(status().isOk()), "$.photoUrl");
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(mvc.perform(MockMvcRequestBuilders.get(url))
                .andExpect(header().string("Content-Type", "image/jpeg")).andReturn().getResponse().getContentAsByteArray()));
        assertThat(img.getWidth()).isEqualTo(640);
        assertThat(img.getHeight()).isEqualTo(640);

        String id = Api.json(api.get(pro, "/api/v1/me"), "$.id");
        anon("/api/v1/public/professionals/{id}", id).andExpect(jsonPath("$.photoUrl").value(url));
        anon("/api/v1/public/search/professionals?q={q}", "vale " + tag).andExpect(jsonPath("$.items[0].photoUrl").value(url));
        anon("/api/v1/public/professionals/{id}/overview", id).andExpect(jsonPath("$.photoUrl").value(url));

        api.delete(pro, "/api/v1/me/professional-profile/photo").andExpect(status().isNoContent());
        anon("/api/v1/public/professionals/{id}", id).andExpect(jsonPath("$.photoUrl").value(nullValue()));
    }

    // ---------------- helpers ----------------

    private ResultActions anon(String url, Object... vars) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get(url, vars));
    }

    private ResultActions upload(String token, String url, byte[] bytes, String name, Object... vars) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.multipart(HttpMethod.PUT, url, vars)
                .file(new MockMultipartFile("file", name, "application/octet-stream", bytes))
                .header("Authorization", "Bearer " + token));
    }

    private static byte[] png(int w, int h, boolean alpha) throws Exception {
        BufferedImage img = new BufferedImage(w, h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(31, 111, 120, alpha ? 200 : 255));
        g.fillOval(w / 4, h / 4, w / 2, h / 2);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static byte[] jpeg(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(220, 240, 241));
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpeg", out);
        return out.toByteArray();
    }
}
