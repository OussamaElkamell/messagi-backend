package com.universal.messenger.push.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** The browser's side of Web Push: has an address and keys, and decrypts what arrives. */
public final class FakeDevice {

    public final String endpoint = "https://fcm.googleapis.com/fcm/send/" + UUID.randomUUID();
    private final KeyPair keys;
    private final byte[] secret = UUID.randomUUID().toString().substring(0, 16).getBytes(StandardCharsets.US_ASCII);

    public FakeDevice() throws Exception {
        keys = P256.generate();
    }

    public String p256dh() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(P256.raw((ECPublicKey) keys.getPublic()));
    }

    public String auth() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    public String decrypt(byte[] body) throws Exception {
        ByteBuffer in = ByteBuffer.wrap(body);
        byte[] salt = new byte[16];
        in.get(salt).getInt();
        byte[] serverKey = new byte[in.get()];
        in.get(serverKey);
        byte[] encrypted = new byte[in.remaining()];
        in.get(encrypted);
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(keys.getPrivate());
        agreement.doPhase(P256.publicKey(serverKey), true);
        byte[] input = hmac(hmac(secret, agreement.generateSecret()), "WebPush: info\0".getBytes(StandardCharsets.US_ASCII),
                P256.raw((ECPublicKey) keys.getPublic()), serverKey, new byte[] {1});
        byte[] key = hmac(salt, input);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,
                new SecretKeySpec(Arrays.copyOf(hmac(key, "Content-Encoding: aes128gcm\0\1".getBytes(StandardCharsets.US_ASCII)), 16), "AES"),
                new GCMParameterSpec(128, Arrays.copyOf(hmac(key, "Content-Encoding: nonce\0\1".getBytes(StandardCharsets.US_ASCII)), 12)));
        byte[] plain = cipher.doFinal(encrypted);
        return new String(plain, 0, plain.length - 1, StandardCharsets.UTF_8);
    }

    private static byte[] hmac(byte[] key, byte[]... parts) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] part : parts) {
            mac.update(part);
        }
        return mac.doFinal();
    }
}
