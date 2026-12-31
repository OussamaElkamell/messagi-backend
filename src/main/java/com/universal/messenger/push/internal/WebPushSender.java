package com.universal.messenger.push.internal;

import com.universal.messenger.push.PushMessage;
import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Encrypts, signs and sends one notification, and forgets devices that no longer exist. */
@Component
public class WebPushSender {

    private static final Logger log = LoggerFactory.getLogger(WebPushSender.class);

    private final VapidKeys keys;
    private final PushTransport transport;
    private final PushSubscriptionStore subscriptions;
    private final JsonMapper json;

    WebPushSender(VapidKeys keys, PushTransport transport, PushSubscriptionStore subscriptions, JsonMapper json) {
        this.keys = keys;
        this.transport = transport;
        this.subscriptions = subscriptions;
        this.json = json;
    }

    public void send(PushSubscription device, PushMessage message) {
        URI endpoint = URI.create(device.endpoint());
        try {
            byte[] payload = json.writeValueAsBytes(new Payload(message.type(), message.title(), message.body(),
                    message.url(), message.tag()));
            Base64.Decoder url = Base64.getUrlDecoder();
            byte[] body = PushEncryption.encrypt(payload, url.decode(device.p256dh()), url.decode(device.auth()));
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Authorization", keys.authorization(endpoint));
            headers.put("Content-Type", "application/octet-stream");
            headers.put("Content-Encoding", "aes128gcm");
            headers.put("TTL", Long.toString(message.ttl().toSeconds()));
            headers.put("Urgency", message.urgent() ? "high" : "normal");
            if (message.topic() != null) {
                headers.put("Topic", message.topic());
            }
            int status = transport.post(endpoint, headers, body);
            if (status == 404 || status == 410) {
                subscriptions.delete(List.of(device.id())); // uninstalled, or notifications turned off
            } else if (status >= 300) {
                log.warn("Push service {} answered {}", endpoint.getHost(), status);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            log.warn("Push to {} failed: {}", endpoint.getHost(), e.toString());
        }
    }

    private record Payload(String type, String title, String body, String url, String tag) {
    }
}
