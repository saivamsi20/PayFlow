package com.payflow.outbox;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM encryption for webhook secrets at rest (FR-5.1). The key
 * comes from PAYFLOW_ENCRYPTION_KEY (Base64 32 bytes); a deterministic
 * fallback is allowed only in explicitly active dev/test profiles.
 */
@Component
public class SecretCrypto {

    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;

    public SecretCrypto(@Value("${payflow.crypto.encryption-key:}") String configured,
                        org.springframework.core.env.Environment env) {
        byte[] raw;
        if (configured != null && !configured.isBlank()) {
            raw = Base64.getDecoder().decode(configured);
            if (raw.length != 32) {
                throw new IllegalStateException("PAYFLOW_ENCRYPTION_KEY must decode to 32 bytes");
            }
        } else {
            boolean localProfile = java.util.Arrays.stream(env.getActiveProfiles())
                    .anyMatch(profile -> profile.equals("dev") || profile.equals("test"));
            if (!localProfile) {
                throw new IllegalStateException(
                        "PAYFLOW_ENCRYPTION_KEY is required outside dev/test profiles");
            }
            raw = devKey("payflow-dev-key");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    public byte[] encrypt(String plaintext) {
        byte[] iv = new byte[IV_LEN];
        RANDOM.nextBytes(iv);
        Cipher cipher = cipher(Cipher.ENCRYPT_MODE, iv);
        try {
            byte[] cipherText = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[IV_LEN + cipherText.length];
            System.arraycopy(iv, 0, out, 0, IV_LEN);
            System.arraycopy(cipherText, 0, out, IV_LEN, cipherText.length);
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("AES-GCM encrypt failed", e);
        }
    }

    public String decrypt(byte[] blob) {
        Cipher cipher = cipher(Cipher.DECRYPT_MODE, java.util.Arrays.copyOfRange(blob, 0, IV_LEN));
        try {
            byte[] plain = cipher.doFinal(java.util.Arrays.copyOfRange(blob, IV_LEN, blob.length));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("AES-GCM decrypt failed", e);
        }
    }

    private Cipher cipher(int mode, byte[] iv) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
            return cipher;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 32-byte deterministic dev key. */
    static byte[] devKey(String seed) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String newSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
