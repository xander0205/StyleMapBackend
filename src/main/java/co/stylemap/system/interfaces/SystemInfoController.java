package co.stylemap.system.interfaces;

import co.stylemap.shared.config.StyleMapProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;

/** Endpoint publico minimo para comprobar conectividad web/movil -> API. No expone datos sensibles. */
@RestController
@RequestMapping("/api/v1/system")
@Tag(name = "System")
public class SystemInfoController {

    private final StyleMapProperties props;
    private final Clock clock;
    private final String version;

    public SystemInfoController(StyleMapProperties props, Clock clock,
            @Value("${stylemap.version:0.0.1-SNAPSHOT}") String version) {
        this.props = props;
        this.clock = clock;
        this.version = version;
    }

    @GetMapping("/info")
    @Operation(summary = "Informacion publica del servicio", operationId = "getSystemInfo")
    public SystemInfoResponse info() {
        return new SystemInfoResponse("StyleMap API", version, Instant.now(clock),
                props.defaultTimezone(), props.defaultCurrency(), props.defaultLocale());
    }

    public record SystemInfoResponse(String name, String version, Instant serverTimeUtc,
            String defaultTimezone, String defaultCurrency, String defaultLocale) {
    }
}
