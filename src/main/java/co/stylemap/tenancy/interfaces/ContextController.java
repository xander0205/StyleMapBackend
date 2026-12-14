package co.stylemap.tenancy.interfaces;

import co.stylemap.shared.security.CurrentUser;
import co.stylemap.tenancy.application.ContextService;
import co.stylemap.tenancy.application.ContextService.ContextView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@Tag(name = "Contexts")
public class ContextController {

    private final ContextService contexts;

    public ContextController(ContextService contexts) {
        this.contexts = contexts;
    }

    public record NewWorkspace(@NotBlank @Size(max = 150) String displayName, @Size(max = 64) String timezone) {
    }

    @PostMapping("/api/v1/me/independent-workspace")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear mi espacio independiente de profesional", operationId = "createIndependentWorkspace")
    public ContextView createWorkspace(@Valid @RequestBody NewWorkspace req) {
        return contexts.createIndependentWorkspace(CurrentUser.id(), req.displayName(), req.timezone());
    }

    public record PlaceRequest(@Size(max = 250) String placeAddress, @Size(max = 250) String placeReference,
            @Size(max = 250) String homeServiceArea) {
    }

    @GetMapping("/api/v1/me/independent-workspace/place")
    @Operation(summary = "Mi lugar de atencion y zona de domicilios", operationId = "getIndependentPlace")
    public ContextService.Place place() {
        return contexts.place(CurrentUser.id());
    }

    @org.springframework.web.bind.annotation.PutMapping("/api/v1/me/independent-workspace/place")
    @Operation(summary = "Guardar mi lugar de atencion y zona de domicilios", operationId = "saveIndependentPlace")
    public ContextService.Place savePlace(@Valid @RequestBody PlaceRequest req) {
        return contexts.savePlace(CurrentUser.id(), req.placeAddress(), req.placeReference(), req.homeServiceArea());
    }

    @GetMapping("/api/v1/me/contexts")
    @Operation(summary = "Contextos que puedo operar", operationId = "listMyContexts")
    public List<ContextView> mine() {
        return contexts.listMine(CurrentUser.id());
    }

    @GetMapping("/api/v1/contexts/{id}")
    @Operation(summary = "Detalle de un contexto operativo", operationId = "getContext")
    public ContextView get(@PathVariable UUID id) {
        return contexts.get(CurrentUser.id(), id);
    }
}
