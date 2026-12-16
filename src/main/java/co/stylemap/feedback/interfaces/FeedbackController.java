package co.stylemap.feedback.interfaces;

import co.stylemap.feedback.application.FeedbackService;
import co.stylemap.feedback.application.FeedbackService.CreateCommand;
import co.stylemap.feedback.application.FeedbackService.FeedbackView;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Comentarios y reportes de fallas de la prueba piloto. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Comentarios y fallas")
public class FeedbackController {

    public record CreateRequest(@NotBlank String kind, @NotBlank @Size(max = 2000) String message,
            @Size(max = 300) String page, @Size(max = 40) String appVersion) {
    }

    public record ReviewRequest(@NotBlank String status, @Size(max = 1000) String note) {
    }

    private final FeedbackService feedback;

    public FeedbackController(FeedbackService feedback) {
        this.feedback = feedback;
    }

    @PostMapping("/me/feedback")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Enviar un comentario, experiencia o reporte de falla", operationId = "sendFeedback")
    public FeedbackView send(@Valid @RequestBody CreateRequest req,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType) {
        return feedback.create(CurrentUser.id(),
                new CreateCommand(req.kind(), req.message(), req.page(), req.appVersion()), clientType);
    }

    @GetMapping("/me/feedback")
    @Operation(summary = "Mis comentarios y reportes con su estado", operationId = "myFeedback")
    public List<FeedbackView> mine() {
        return feedback.mine(CurrentUser.id());
    }

    @GetMapping("/platform/feedback")
    @Operation(summary = "Comentarios y reportes recibidos (plataforma)", operationId = "listFeedback")
    public List<FeedbackView> list(@RequestParam(defaultValue = "OPEN") String status) {
        return feedback.platformList(CurrentUser.id(), status);
    }

    @PutMapping("/platform/feedback/{id}")
    @Operation(summary = "Marcar un reporte: en revision, corregido o descartado, con nota", operationId = "reviewFeedback")
    public FeedbackView review(@PathVariable UUID id, @Valid @RequestBody ReviewRequest req) {
        return feedback.review(CurrentUser.id(), id, req.status(), req.note());
    }
}
