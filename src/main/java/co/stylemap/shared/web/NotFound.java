package co.stylemap.shared.web;

import org.springframework.http.HttpStatus;

/**
 * 404 uniforme. Se usa tanto si el recurso no existe como si existe fuera del alcance del usuario,
 * para no revelar datos de otros tenants o contextos (doc 05).
 */
public final class NotFound {
    private NotFound() {
    }

    public static ApiException resource() {
        return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "El recurso no existe o no tienes acceso.");
    }
}
