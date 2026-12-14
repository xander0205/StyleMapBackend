package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.shared.config.ProductionGuard;
import co.stylemap.support.Api;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Fase 10: metricas cerradas en el puerto publico, cabeceras de seguridad y guardia de configuracion de produccion. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SecurityHardeningIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    @Autowired MeterRegistry registry;

    @Test
    void metricsAreNeverServedOnThePublicPortEvenWithASession() throws Exception {
        mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
        limiter.reset();
        Api api = new Api(mvc);
        String token = api.userToken("curioso");
        api.get(token, "/actuator/metrics").andExpect(status().isForbidden());
        api.get(token, "/actuator/env").andExpect(status().isForbidden());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void responsesCarrySecurityHeaders() throws Exception {
        mvc.perform(get("/api/v1/system/info")).andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
                .andExpect(header().exists("Permissions-Policy"))
                .andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("frame-ancestors 'none'")));
    }

    @Test
    void operationalMetricsAreRegisteredWithoutPersonalData() {
        assertThat(registry.find("stylemap.outbox.events").gauges()).hasSize(3);
        assertThat(registry.find("stylemap.outbox.oldest.pending.seconds").gauge()).isNotNull();
        assertThat(registry.find("stylemap.appointments.next24h").gauge().value()).isGreaterThanOrEqualTo(0);
        assertThat(registry.find("stylemap.queue.tickets.active").gauge()).isNotNull();
    }

    @Test
    void aRealEnvironmentRefusesDemoDataAndInsecureCookies() {
        MockEnvironment demo = new MockEnvironment().withProperty("stylemap.demo.seed", "true");
        assertThatThrownBy(() -> new ProductionGuard(demo)).hasMessageContaining("DEMO_SEED");
        MockEnvironment cookie = new MockEnvironment().withProperty("stylemap.security.cookie-secure", "false");
        assertThatThrownBy(() -> new ProductionGuard(cookie)).hasMessageContaining("COOKIE_SECURE");
        new ProductionGuard(new MockEnvironment().withProperty("springdoc.api-docs.enabled", "false"));
        MockEnvironment local = new MockEnvironment().withProperty("stylemap.demo.seed", "true");
        local.setActiveProfiles("local");
        new ProductionGuard(local);
    }
}
