package co.stylemap.shared.security;

import jakarta.servlet.http.HttpServletRequest;

/** IP del cliente. Detras de un proxy confiable se configura server.forward-headers-strategy. */
public final class ClientIp {
    private ClientIp() {
    }

    public static String of(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
