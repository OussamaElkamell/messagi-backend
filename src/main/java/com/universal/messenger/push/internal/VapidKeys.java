package com.universal.messenger.push.internal;

import com.universal.messenger.shared.AppProperties;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The key pair that identifies this server to push services (VAPID, RFC 8292). Created once and kept in the database. */
@Component
public class VapidKeys {

    private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();

    private record Stored(String publicKey, String privateKey) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    /** Push services want a way to reach the sender: an https or mailto address. */
    private final String contact;
    private volatile Stored keys;

    VapidKeys(JdbcClient jdbc, JsonMapper json, AppProperties props) {
        this.jdbc = jdbc;
        this.json = json;
        String site = props.web().baseUrl();
        this.contact = site.startsWith("https://") ? site : "mailto:push@example.com";
    }

    public String publicKey() {
        return keys().publicKey();
    }

    /** {@code Authorization} header for a request to this push service. */
    String authorization(URI endpoint) throws GeneralSecurityException {
        String claims = json.writeValueAsString(new Claims(endpoint.getScheme() + "://" + endpoint.getAuthority(),
                Instant.now().plus(Duration.ofHours(12)).getEpochSecond(), contact));
        String unsigned = encode("{\"typ\":\"JWT\",\"alg\":\"ES256\"}") + "." + encode(claims);
        Signature signature = Signature.getInstance("SHA256withECDSAinP1363Format");
        signature.initSign(P256.privateKey(Base64.getUrlDecoder().decode(keys().privateKey())));
        signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        return "vapid t=" + unsigned + "." + URL.encodeToString(signature.sign()) + ", k=" + publicKey();
    }

    private Stored keys() {
        Stored current = keys;
        if (current == null) {
            current = load();
            keys = current;
        }
        return current;
    }

    /** "Do nothing" on conflict: instances starting together all end up with the first one's keys. */
    private Stored load() {
        var select = jdbc.sql("select public_key, private_key from push_keys where id = 1").query(Stored.class);
        return select.optional().orElseGet(() -> {
            try {
                KeyPair pair = P256.generate();
                jdbc.sql("""
                        insert into push_keys (id, public_key, private_key, created_at)
                        values (1, :public, :private, now()) on conflict (id) do nothing""")
                        .param("public", URL.encodeToString(P256.raw((ECPublicKey) pair.getPublic())))
                        .param("private", URL.encodeToString(P256.raw((ECPrivateKey) pair.getPrivate()))).update();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Could not create push keys", e);
            }
            return jdbc.sql("select public_key, private_key from push_keys where id = 1").query(Stored.class).single();
        });
    }

    private static String encode(String value) {
        return URL.encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private record Claims(String aud, long exp, String sub) {
    }
}
