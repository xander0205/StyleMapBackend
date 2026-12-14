package co.stylemap.shared.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import tools.jackson.databind.cfg.DateTimeFeature;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties({StyleMapProperties.class, SecurityProperties.class})
@EnableScheduling
public class CoreConfig {

    /** Reloj inyectable: todo calculo de agenda/ETA debe usarlo para poder probarse de forma determinista. */
    /**
     * Las fechas con offset se serializan con el offset de la zona del contexto (p. ej. -05:00 en Bogota), sin
     * convertirlas a UTC: el instante es el mismo y la hora local queda legible para clientes y pruebas.
     */
    @Bean
    JsonMapperBuilderCustomizer keepOffsets() {
        return builder -> builder.disable(DateTimeFeature.WRITE_DATES_WITH_CONTEXT_TIME_ZONE);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    OpenAPI styleMapOpenApi() {
        return new OpenAPI()
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"))
                .info(new Info()
                .title("StyleMap API")
                .version("v1")
                .description("API REST de StyleMap. Contrato fuente para web Angular y movil Expo."));
    }
}
