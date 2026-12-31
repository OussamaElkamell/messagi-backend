package com.universal.messenger.push.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PushEncryptionTest {

    private static final String DEVICE_KEY = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    private static final String DEVICE_SECRET = "BTBZMqHH6r4Tts7J_aSIgg";

    /** The worked example of RFC 8291, appendix A. */
    @Test
    void matchesTheStandardsExample() throws Exception {
        KeyPair ours = new KeyPair(
                P256.publicKey(b64("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8")),
                P256.privateKey(b64("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")));
        byte[] body = PushEncryption.encrypt("When I grow up, I want to be a watermelon".getBytes(StandardCharsets.UTF_8),
                b64(DEVICE_KEY), b64(DEVICE_SECRET), ours, b64("DGv6ra1nlYgDCS1FRnbzlw"));
        assertThat(Base64.getUrlEncoder().withoutPadding().encodeToString(body)).isEqualTo(
                "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://fcm.googleapis.com/fcm/send/abc", "https://updates.push.services.mozilla.com/wpush/v2/abc",
            "https://web.push.apple.com/abc", "https://wns2-par02p.notify.windows.com/w/?token=abc"})
    void acceptsTheBrowsersPushServices(String endpoint) {
        assertThat(PushEndpoints.isValid(endpoint, DEVICE_KEY, DEVICE_SECRET)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://fcm.googleapis.com/x", "https://localhost/x", "https://169.254.169.254/latest", "not a url",
            "https://fcm.googleapis.com.evil.test/x", "https://evilpush.apple.com/x", "https://fcm.googleapis.com:8443/x",
            "https://fcm.googleapis.com@10.0.0.1/x", "file:///etc/passwd"})
    void refusesAnyOtherAddress(String endpoint) {
        assertThat(PushEndpoints.isValid(endpoint, DEVICE_KEY, DEVICE_SECRET)).isFalse();
    }

    @Test
    void refusesBrokenKeys() {
        String endpoint = "https://fcm.googleapis.com/fcm/send/abc";
        byte[] offCurve = b64(DEVICE_KEY);
        offCurve[64] ^= 1;
        assertThat(PushEndpoints.isValid(endpoint, Base64.getUrlEncoder().encodeToString(offCurve), DEVICE_SECRET)).isFalse();
        assertThat(PushEndpoints.isValid(endpoint, "AAAA", DEVICE_SECRET)).isFalse();
        assertThat(PushEndpoints.isValid(endpoint, DEVICE_KEY, "AAAA")).isFalse();
    }

    private static byte[] b64(String value) {
        return Base64.getUrlDecoder().decode(value);
    }
}
