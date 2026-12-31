package com.universal.messenger.push.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Encrypts a notification for one device (RFC 8291, "aes128gcm"), so the push service can't read it. */
final class PushEncryption {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int RECORD_SIZE = 4096;

    private PushEncryption() {
    }

    static byte[] encrypt(byte[] payload, byte[] deviceKey, byte[] deviceSecret) throws GeneralSecurityException {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return encrypt(payload, deviceKey, deviceSecret, P256.generate(), salt);
    }

    static byte[] encrypt(byte[] payload, byte[] deviceKey, byte[] deviceSecret, KeyPair ours, byte[] salt)
            throws GeneralSecurityException {
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(ours.getPrivate());
        agreement.doPhase(P256.publicKey(deviceKey), true);
        byte[] ourKey = P256.raw((ECPublicKey) ours.getPublic());

        byte[] secret = hmac(deviceSecret, agreement.generateSecret());
        byte[] input = hmac(secret, ascii("WebPush: info\0"), deviceKey, ourKey, new byte[] {1});
        byte[] key = hmac(salt, input);
        byte[] contentKey = Arrays.copyOf(hmac(key, ascii("Content-Encoding: aes128gcm\0\1")), 16);
        byte[] nonce = Arrays.copyOf(hmac(key, ascii("Content-Encoding: nonce\0\1")), 12);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(contentKey, "AES"), new GCMParameterSpec(128, nonce));
        byte[] record = Arrays.copyOf(payload, payload.length + 1);
        record[payload.length] = 2; // marks the last record
        byte[] encrypted = cipher.doFinal(record);
        return ByteBuffer.allocate(16 + 4 + 1 + ourKey.length + encrypted.length)
                .put(salt).putInt(RECORD_SIZE).put((byte) ourKey.length).put(ourKey).put(encrypted).array();
    }

    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] part : parts) {
            mac.update(part);
        }
        return mac.doFinal();
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }
}
