package co.stylemap.media.interfaces;

import co.stylemap.media.application.ImageStore;
import co.stylemap.shared.web.NotFound;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/public/media")
@Tag(name = "Media")
public class MediaController {

    private final ImageStore images;

    public MediaController(ImageStore images) {
        this.images = images;
    }

    /** Logos y fotos publicas. Cada imagen nueva tiene un id nuevo, asi que se puede guardar en cache sin limite. */
    @GetMapping("/{id}")
    @Operation(summary = "Imagen publica (logo de negocio o foto de profesional)", operationId = "getMedia")
    public ResponseEntity<byte[]> get(@PathVariable UUID id) {
        ImageStore.Image img = images.load(id).orElseThrow(NotFound::resource);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(img.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .header("Cross-Origin-Resource-Policy", "cross-origin")
                .header("Content-Disposition", "inline")
                .body(img.data());
    }
}
