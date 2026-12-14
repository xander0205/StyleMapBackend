package co.stylemap.reviews.interfaces;

import co.stylemap.reviews.application.ReviewService;
import co.stylemap.reviews.application.ReviewService.CreateCommand;
import co.stylemap.reviews.application.ReviewService.Page;
import co.stylemap.reviews.application.ReviewService.ProfessionalReputation;
import co.stylemap.reviews.application.ReviewService.ReportView;
import co.stylemap.reviews.application.ReviewService.ReviewView;
import co.stylemap.reviews.application.ReviewService.Reviewable;
import co.stylemap.reviews.application.ReviewService.Source;
import co.stylemap.reviews.application.ReviewService.Summary;
import co.stylemap.reviews.application.ReviewService.Target;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Resenas")
public class ReviewController {

    private final ReviewService reviews;

    public ReviewController(ReviewService reviews) {
        this.reviews = reviews;
    }

    public record CreateReviewRequest(@NotNull Source sourceType, @NotNull UUID sourceId, @NotNull Target targetType,
            UUID professionalUserId, @NotNull @Min(1) @Max(5) Integer rating, @Size(max = 1000) String comment) {
    }

    public record RespondRequest(@NotBlank @Size(max = 1000) String body) {
    }

    public record ReportRequest(@NotBlank String reason, @Size(max = 500) String details) {
    }

    public record ModerationRequest(@NotBlank String decision, @Size(max = 500) String note) {
    }

    // ---- Cliente ----

    @GetMapping("/me/reviewable")
    @Operation(summary = "Atenciones completadas que puedo calificar (y lo ya calificado)", operationId = "listReviewable")
    public List<Reviewable> reviewable() {
        return reviews.reviewable(CurrentUser.id());
    }

    @PostMapping("/reviews")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Calificar una sede o un profesional de una atencion completada", operationId = "createReview")
    public ReviewView create(@Valid @RequestBody CreateReviewRequest req) {
        return reviews.create(CurrentUser.id(), new CreateCommand(req.sourceType(), req.sourceId(), req.targetType(),
                req.professionalUserId(), req.rating(), req.comment()));
    }

    @PostMapping("/reviews/{id}/reports")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Reportar una resena para moderacion", operationId = "reportReview")
    public void report(@PathVariable UUID id, @Valid @RequestBody ReportRequest req) {
        reviews.report(CurrentUser.id(), id, req.reason(), req.details());
    }

    // ---- Publico ----

    @GetMapping("/public/branches/{branchId}/reviews")
    @Operation(summary = "Resenas publicas de la sede", operationId = "listBranchReviews")
    public Page<ReviewView> branchReviews(@PathVariable UUID branchId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return reviews.branchReviews(branchId, page, size);
    }

    @GetMapping("/public/branches/{branchId}/rating")
    @Operation(summary = "Promedio y distribucion de la sede", operationId = "getBranchRating")
    public Summary branchRating(@PathVariable UUID branchId) {
        return reviews.branchSummary(branchId);
    }

    @GetMapping("/public/professionals/{userId}/reviews")
    @Operation(summary = "Resenas publicas del profesional (todas o de una sede)", operationId = "listProfessionalReviews")
    public Page<ReviewView> professionalReviews(@PathVariable UUID userId, @RequestParam(required = false) UUID branchId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) {
        return reviews.professionalReviews(userId, branchId, page, size);
    }

    // ---- Negocio y profesional ----

    @GetMapping("/branches/{branchId}/reviews")
    @Operation(summary = "Resenas de la sede y de sus profesionales en ella (equipo)", operationId = "listBranchReviewsForStaff")
    public Page<ReviewView> staffBranchReviews(@PathVariable UUID branchId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return reviews.branchReviewsForStaff(CurrentUser.id(), branchId, page, size);
    }

    @GetMapping("/me/professional-reviews")
    @Operation(summary = "Mis resenas como profesional (todos mis contextos)", operationId = "listMyProfessionalReviews")
    public Page<ReviewView> myProfessionalReviews(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return reviews.mineAsProfessional(CurrentUser.id(), page, size);
    }

    @GetMapping("/me/professional-reputation")
    @Operation(summary = "Mi promedio global y por contexto", operationId = "getMyReputation")
    public ProfessionalReputation myReputation() {
        return reviews.reputation(CurrentUser.id());
    }

    @PutMapping("/reviews/{id}/response")
    @Operation(summary = "Responder una resena (sede o el profesional calificado)", operationId = "respondReview")
    public ReviewView respond(@PathVariable UUID id, @Valid @RequestBody RespondRequest req) {
        return reviews.respond(CurrentUser.id(), id, req.body());
    }

    // ---- Moderacion de plataforma ----

    @GetMapping("/platform/review-reports")
    @Operation(summary = "Reportes de resenas (moderacion)", operationId = "listReviewReports")
    public List<ReportView> reports(@RequestParam(defaultValue = "OPEN") String status) {
        return reviews.reports(CurrentUser.id(), status);
    }

    @PostMapping("/platform/reviews/{id}/moderation")
    @Operation(summary = "Mantener, ocultar o restaurar una resena", operationId = "moderateReview")
    public ReviewView moderate(@PathVariable UUID id, @Valid @RequestBody ModerationRequest req) {
        return reviews.moderate(CurrentUser.id(), id, req.decision(), req.note());
    }
}
