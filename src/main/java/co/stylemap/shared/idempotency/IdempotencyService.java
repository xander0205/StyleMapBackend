package co.stylemap.shared.idempotency;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Idempotencia de operaciones criticas (ADR-0004). Se ejecuta DENTRO de la transaccion del caso de uso:
 * <ol>
 *   <li>Se inserta la clave; si otra peticion concurrente ya la inserto, la BD hace esperar a esta hasta que
 *       aquella termine.</li>
 *   <li>Misma clave + mismo cuerpo: se devuelve la respuesta guardada sin repetir efectos.</li>
 *   <li>Misma clave + otro cuerpo: 422 IDEMPOTENCY_KEY_REUSED.</li>
 * </ol>
 * Si el caso de uso falla, el rollback borra tambien la clave y se puede reintentar.
 */
@Service
public class IdempotencyService {

    private static final Duration TTL = Duration.ofHours(24);

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;

    public IdempotencyService(JdbcClient jdbc, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> T run(String scope, UUID principal, String key, Object request, Class<T> type, Supplier<T> action) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "IDEMPOTENCY_KEY_REQUIRED",
                    "Falta la cabecera Idempotency-Key (maximo 100 caracteres).");
        }
        String hash = sha256(json.writeValueAsString(request));
        int inserted = jdbc.sql("""
                insert into idempotency_record (scope, principal_id, idempotency_key, request_hash, expires_at)
                values (:scope, :p, :k, :h, :exp)
                on conflict (scope, principal_id, idempotency_key) do nothing
                """)
                .param("scope", scope).param("p", principal).param("k", key).param("h", hash)
                .param("exp", OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC).plus(TTL))
                .update();
        if (inserted == 0) {
            record Stored(String hash, String body) {
            }
            Stored stored = jdbc.sql("""
                    select request_hash, cast(response_body as text) from idempotency_record
                    where scope = :scope and principal_id = :p and idempotency_key = :k
                    """)
                    .param("scope", scope).param("p", principal).param("k", key)
                    .query((rs, i) -> new Stored(rs.getString(1), rs.getString(2))).single();
            if (!stored.hash().equals(hash)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED",
                        "Esa Idempotency-Key ya se uso con otra peticion.");
            }
            return Optional.ofNullable(stored.body()).map(b -> json.readValue(b, type))
                    .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS",
                            "La peticion original aun se esta procesando."));
        }
        T result = action.get();
        jdbc.sql("""
                update idempotency_record set response_status = 200, response_body = cast(:body as jsonb)
                where scope = :scope and principal_id = :p and idempotency_key = :k
                """)
                .param("body", json.writeValueAsString(result))
                .param("scope", scope).param("p", principal).param("k", key).update();
        return result;
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
