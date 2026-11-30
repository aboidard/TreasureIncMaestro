package org.bogomips.treasureInc.maestro.user;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class PrivateKeyHashTest {

    @Test
    void hashHasTheFormatOfTheEngine() throws Exception {
        String key = User.generatePrivateKey();
        String stored = PrivateKeyHash.hash(key);
        assertTrue(stored.matches("sha256[$][0-9a-f]{32}[$][0-9a-f]{64}"), stored);
        assertFalse(stored.contains(key));
        assertNotEquals(stored, PrivateKeyHash.hash(key));

        // the engine checks SHA-256(salt || key)
        String[] parts = stored.split("[$]");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update(HexFormat.of().parseHex(parts[1]));
        assertEquals(parts[2], HexFormat.of().formatHex(sha.digest(key.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void generatedKeysLookLikeTheOnesOfTheEngine() {
        assertTrue(User.generatePrivateKey().matches("[A-Za-z0-9]{30}"));
        assertNotEquals(User.generatePrivateKey(), User.generatePrivateKey());
    }
}
