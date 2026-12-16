package co.stylemap.organizations.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;

/** Telefono o WhatsApp publico de la sede: digitos con + inicial opcional, de 7 a 15 digitos. "" lo borra. */
final class BranchPhone {

    private BranchPhone() {
    }

    static String normalize(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        String digits = s.replaceAll("[\\s().-]", "");
        if (!digits.matches("\\+?[0-9]{7,15}")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PHONE",
                    "El telefono debe tener de 7 a 15 digitos (puede empezar con +57).");
        }
        return digits;
    }
}
