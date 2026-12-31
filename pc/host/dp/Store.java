package dp;

import static dp.Json.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** All data of the host, kept in memory and written to data/db.json. Guarded by "this". */
final class Store {
    static final long EPOCH = 1420070400000L;
    final Path dir;
    private final Map<String, Object> db;
    private final SecureRandom random = new SecureRandom();
    private long lastId;
    private boolean dirty;

    Store(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir.resolve("files"));
        Files.createDirectories(dir.resolve("avatars"));
        Path file = dir.resolve("db.json");
        db = Files.exists(file)
            ? map(parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8)))
            : new LinkedHashMap<>();
        for (String key : new String[]{"users", "sessions", "guilds", "channels", "messages"}) {
            db.putIfAbsent(key, new LinkedHashMap<String, Object>());
        }
        lastId = db.get("lastId") instanceof Long ? (Long) db.get("lastId") : 0;
    }

    Map<String, Object> table(String name) { return map(db.get(name)); }

    void changed() { dirty = true; }

    synchronized void save() throws IOException {
        if (!dirty) return;
        Path tmp = dir.resolve("db.json.tmp");
        Files.write(tmp, write(db).getBytes(StandardCharsets.UTF_8));
        Files.move(tmp, dir.resolve("db.json"), StandardCopyOption.REPLACE_EXISTING);
        dirty = false;
    }

    /** Discord style ID: the upper bits are the time, the apps rely on that. */
    String newId() {
        lastId = Math.max(lastId + 1, (System.currentTimeMillis() - EPOCH) << 22);
        db.put("lastId", lastId);
        changed();
        return Long.toString(lastId);
    }

    String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    static String hash(String password, String salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(),
                salt.getBytes(StandardCharsets.UTF_8), 120000, 256);
            return Base64.getEncoder().encodeToString(
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        }
        catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Token in the shape the apps expect: base64(user ID).secret */
    String newSession(String userId) {
        String token = Base64.getEncoder().withoutPadding()
            .encodeToString(userId.getBytes(StandardCharsets.US_ASCII)) + "." + randomHex(24);
        table("sessions").put(token, userId);
        changed();
        return token;
    }

    String userOfToken(String token) {
        return token == null ? null : str(table("sessions").get(token), null);
    }
}
