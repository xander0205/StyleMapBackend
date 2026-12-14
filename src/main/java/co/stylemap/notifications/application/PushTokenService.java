package co.stylemap.notifications.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Telefonos de la persona para recibir push (tokens de Expo). Un token es de un solo usuario a la vez. */
@Service
public class PushTokenService {

    private static final Pattern EXPO_TOKEN = Pattern.compile("^Expo(nent)?PushToken\\[[A-Za-z0-9_\\-]{10,200}]$");
    private static final Set<String> PLATFORMS = Set.of("ANDROID", "IOS", "WEB");

    private final JdbcClient jdbc;
    private final Clock clock;

    public PushTokenService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public void register(UUID user, String token, String platform) {
        String t = token == null ? "" : token.trim();
        String p = platform == null ? "" : platform.trim().toUpperCase(Locale.ROOT);
        if (!EXPO_TOKEN.matcher(t).matches()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PUSH_TOKEN_INVALID", "El token de notificaciones no es válido.");
        }
        if (!PLATFORMS.contains(p)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PUSH_PLATFORM_INVALID", "Plataforma no soportada.");
        }
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        jdbc.sql("""
                insert into device_push_token (id, user_id, token, platform, created_at, updated_at)
                values (:id, :u, :t, :p, :now, :now)
                on conflict (token) do update set user_id = excluded.user_id, platform = excluded.platform, updated_at = excluded.updated_at
                """).param("id", UUID.randomUUID()).param("u", user).param("t", t).param("p", p).param("now", now).update();
    }

    /** Borra el token solo si es de esta persona (cerrar sesion en ese telefono). */
    @Transactional
    public void remove(UUID user, String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        jdbc.sql("delete from device_push_token where user_id = :u and token = :t").param("u", user).param("t", token.trim()).update();
    }

    @Transactional(readOnly = true)
    public int count(UUID user) {
        return jdbc.sql("select count(*) from device_push_token where user_id = :u").param("u", user).query(Integer.class).single();
    }
}
