package co.stylemap.notifications.infrastructure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Expo Push Service (https://exp.host/--/api/v2/push/send). Envia en lotes de hasta 100 mensajes. Si Expo responde
 * DeviceNotRegistered el token se marca para borrarse. EXPO_ACCESS_TOKEN es opcional (solo si se activa la seguridad
 * reforzada de push en la cuenta de Expo).
 */
@Component
@ConditionalOnProperty(name = "stylemap.push.provider", havingValue = "expo")
public class ExpoPushSender implements PushSender {

    private static final Logger log = LoggerFactory.getLogger(ExpoPushSender.class);
    static final int BATCH = 100;

    private final RestClient http;
    private final JsonMapper json;
    private final String accessToken;

    public ExpoPushSender(JsonMapper json,
            @Value("${stylemap.push.expo.url:https://exp.host/--/api/v2/push/send}") String url,
            @Value("${stylemap.push.expo.access-token:}") String accessToken) {
        this.json = json;
        this.accessToken = accessToken.trim();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    @Override
    public String provider() {
        return "expo";
    }

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public List<PushResult> send(List<PushMessage> messages) {
        List<PushResult> out = new ArrayList<>();
        for (int i = 0; i < messages.size(); i += BATCH) {
            out.addAll(sendBatch(messages.subList(i, Math.min(messages.size(), i + BATCH))));
        }
        return out;
    }

    private List<PushResult> sendBatch(List<PushMessage> batch) {
        List<Map<String, Object>> body = new ArrayList<>();
        for (PushMessage m : batch) {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("to", m.to());
            msg.put("title", m.title());
            msg.put("body", m.body());
            msg.put("sound", "default");
            msg.put("priority", "high");
            msg.put("channelId", "default");
            if (m.data() != null && !m.data().isEmpty()) {
                msg.put("data", m.data());
            }
            body.add(msg);
        }
        RestClient.RequestBodySpec req = http.post().contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON);
        if (!accessToken.isEmpty()) {
            req.header("Authorization", "Bearer " + accessToken);
        }
        String raw = req.body(json.writeValueAsString(body)).retrieve().body(String.class);
        JsonNode data = json.readTree(raw == null ? "{}" : raw).path("data");
        List<PushResult> results = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            JsonNode t = data.path(i);
            String to = batch.get(i).to();
            if ("ok".equals(t.path("status").asString(""))) {
                results.add(new PushResult(to, true, false, null));
            } else {
                String error = t.path("details").path("error").asString(t.path("message").asString("UNKNOWN"));
                boolean gone = "DeviceNotRegistered".equals(error);
                if (!gone) {
                    log.warn("Expo no acepto un push: {}", error);
                }
                results.add(new PushResult(to, false, gone, error));
            }
        }
        return results;
    }
}
