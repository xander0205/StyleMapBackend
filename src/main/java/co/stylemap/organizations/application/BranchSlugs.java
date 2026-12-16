package co.stylemap.organizations.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Enlace corto de cada sede ({@code https://<dominio>/s/<slug>}), el que va en los QR de reservas y de fila. Unico en
 * toda la plataforma: minusculas sin tildes, numeros y guiones, de 3 a 50 caracteres.
 */
final class BranchSlugs {

    static final int MAX = 50;
    private static final Pattern VALID = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{1,48})[a-z0-9]$");
    /** Palabras que se confunden con rutas o con la propia plataforma. */
    private static final Set<String> RESERVED = Set.of("api", "admin", "s", "sede", "sedes", "app", "www", "stylemap",
            "plataforma", "negocio", "profesional", "cliente", "explorar", "ingresar", "registro", "activar", "empezar",
            "pagos", "pagar-plan", "privacidad", "terminos", "notificaciones", "reservar", "fila", "soporte", "ayuda");

    private BranchSlugs() {
    }

    /** Convierte un texto libre en un slug ("Barbería El Centro" a "barberia-el-centro"). Puede quedar vacio. */
    static String slugify(String text) {
        String s = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > MAX - 6) {
            s = s.substring(0, MAX - 6).replaceAll("-+$", "");
        }
        return s;
    }

    /** Primer slug libre a partir del nombre del negocio y de la sede (agrega -2, -3... si ya existe). */
    static String unique(JdbcClient jdbc, String businessName, String branchName) {
        String biz = slugify(businessName);
        String sede = slugify(branchName);
        // "BarberShop" + "BarberShop" o "Spa Rosa" + "Rosa": no repetir palabras.
        String base = sede.isEmpty() || biz.contains(sede) ? biz
                : biz.isEmpty() || sede.contains(biz) ? sede
                : slugify(biz + " " + sede);
        if (base.length() < 3 || RESERVED.contains(base)) {
            base = "sede-" + UUID.randomUUID().toString().substring(0, 8);
        }
        String candidate = base;
        for (int n = 2; taken(jdbc, candidate, null); n++) {
            candidate = base + "-" + n;
        }
        return candidate;
    }

    /** Valida el slug que escribe el negocio y que no lo use otra sede. Devuelve el slug normalizado. */
    static String validate(JdbcClient jdbc, String requested, UUID branchId) {
        String s = requested == null ? "" : requested.trim().toLowerCase(Locale.ROOT);
        if (!VALID.matcher(s).matches() || s.contains("--")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "BRANCH_SLUG_INVALID",
                    "El enlace debe tener de 3 a 50 caracteres: letras minúsculas sin tildes, números y guiones.");
        }
        if (RESERVED.contains(s)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "BRANCH_SLUG_RESERVED",
                    "Ese enlace está reservado. Elige otro.");
        }
        if (taken(jdbc, s, branchId)) {
            throw new ApiException(HttpStatus.CONFLICT, "BRANCH_SLUG_TAKEN", "Ese enlace ya lo usa otra sede. Elige otro.");
        }
        return s;
    }

    private static boolean taken(JdbcClient jdbc, String slug, UUID except) {
        return jdbc.sql("select count(*) from branch where slug = :s and (cast(:id as uuid) is null or id <> :id)")
                .param("s", slug).param("id", except).query(Integer.class).single() > 0;
    }
}
