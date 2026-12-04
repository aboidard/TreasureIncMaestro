package org.bogomips.treasureInc.maestro.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * The stored form of a private key, as the engine writes and reads it (PrivateKeyHash of TreasureIncENGINE_rebirth):
 * {@code sha256$<salt>$<hash>}, a 16-byte random salt and SHA-256(salt || UTF-8 key), both in lowercase hex.
 * users.private_key never holds a key in clear (constraint users_private_key_hashed).
 */
public final class PrivateKeyHash {

    public static final String PREFIX = "sha256$";
    private static final int SALT_BYTES = 16;
    private static final HexFormat HEX = HexFormat.of();

    private PrivateKeyHash() {
    }

    /** A new stored form of {@code privateKey}, with a fresh random salt. */
    public static String hash(String privateKey) {
        byte[] salt = new byte[SALT_BYTES];
        // drawn at each call, not held in a static field: the native image would freeze a SecureRandom made at build time
        new SecureRandom().nextBytes(salt);
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(salt);
            return PREFIX + HEX.formatHex(salt) + "$"
                    + HEX.formatHex(sha.digest(privateKey.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
