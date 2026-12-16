package cc.riskswap.lookmate.common.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class PersonCreationHash {
    private PersonCreationHash() {}

    public static byte[] of(String name, String relationship) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var bytes = name.getBytes(StandardCharsets.UTF_8);
            digest.update((byte) (bytes.length >>> 8));
            digest.update((byte) bytes.length);
            digest.update(bytes);
            if (relationship != null) digest.update(relationship.getBytes(StandardCharsets.UTF_8));
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
