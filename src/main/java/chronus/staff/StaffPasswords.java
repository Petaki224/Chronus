package chronus.staff;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * The staff passwords, by UUID. Only a salted, slow hash is kept (PBKDF2 with HMAC-SHA256), never
 * the password itself, so the file does not give the passwords away.
 *
 * <p>Kept in {@link #FILE}, one line per staff member: UUID, iterations, salt and hash (Base64),
 * separated by tabs. Hashing takes a moment on purpose: call {@link #set} and {@link #matches}
 * off the network threads.
 */
public final class StaffPasswords {

    private static final Logger LOG = Logger.getLogger(StaffPasswords.class.getName());

    /** The file, relative to the working directory (next to chronus.toml). */
    public static final Path FILE = Path.of("staff.tsv");

    /** PBKDF2 rounds for a new password: a guess costs this many HMACs. */
    static final int ITERATIONS = 210_000;

    private static final int SALT_BYTES = 16;
    private static final int HASH_BITS = 256;
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final String HEADER = "# Chronus: staff password hashes (see the README). Do not edit while Chronus runs; remove a line to reset that password.";

    private record Hash(int iterations, byte[] salt, byte[] hash) {
    }

    private final Path file;
    private final Map<UUID, Hash> hashes = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    private StaffPasswords(Path file) {
        this.file = file;
    }

    /**
     * Reads the file; a missing file means no passwords yet.
     *
     * @throws IllegalArgumentException when a line cannot be read
     */
    public static StaffPasswords load(Path file) {
        StaffPasswords passwords = new StaffPasswords(file);
        if (Files.notExists(file)) {
            return passwords;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file.toAbsolutePath(), e);
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            try {
                if (parts.length != 4) {
                    throw new IllegalArgumentException();
                }
                int iterations = Integer.parseInt(parts[1]);
                byte[] salt = Base64.getDecoder().decode(parts[2]);
                byte[] hash = Base64.getDecoder().decode(parts[3]);
                if (iterations < 1 || salt.length == 0 || hash.length == 0) {
                    throw new IllegalArgumentException();
                }
                passwords.hashes.put(UUID.fromString(parts[0]), new Hash(iterations, salt, hash));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(file + " line " + (i + 1)
                        + " cannot be read (expected: uuid, iterations, salt, hash; separated by tabs)");
            }
        }
        return passwords;
    }

    /** An empty set that is never saved, for tests. */
    public static StaffPasswords inMemory() {
        return new StaffPasswords(null);
    }

    public synchronized boolean has(UUID uuid) {
        return hashes.containsKey(uuid);
    }

    /** Sets the password (slow: off the network threads). The caller clears {@code password} afterwards. */
    public void set(UUID uuid, char[] password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        Hash hash = new Hash(ITERATIONS, salt, pbkdf2(password, salt, ITERATIONS));
        synchronized (this) {
            hashes.put(uuid, hash);
            save();
        }
    }

    /** Whether the password is right (slow: off the network threads); false if there is none. */
    public boolean matches(UUID uuid, char[] password) {
        Hash hash;
        synchronized (this) {
            hash = hashes.get(uuid);
        }
        if (hash == null) {
            return false;
        }
        // Constant time: how much of the hash matches cannot be measured.
        return MessageDigest.isEqual(hash.hash(), pbkdf2(password, hash.salt(), hash.iterations()));
    }

    /** Removes the password; false if there was none. */
    public synchronized boolean remove(UUID uuid) {
        if (hashes.remove(uuid) == null) {
            return false;
        }
        save();
        return true;
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, HASH_BITS);
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(ALGORITHM + " is not available", e);
        } finally {
            spec.clearPassword();
        }
    }

    /** Writes the file through a temporary one, so a crash never leaves half a file. */
    private void save() {
        if (file == null) {
            return;
        }
        List<String> lines = new ArrayList<>(hashes.size() + 1);
        lines.add(HEADER);
        Base64.Encoder base64 = Base64.getEncoder();
        hashes.forEach((uuid, hash) -> lines.add(uuid + "\t" + hash.iterations() + "\t"
                + base64.encodeToString(hash.salt()) + "\t" + base64.encodeToString(hash.hash())));
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.write(temporary, lines, StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.severe("Could not save " + file.toAbsolutePath() + " (" + e.getMessage() + "): the staff password"
                    + " change is lost at the next restart. Make the folder writable.");
        }
    }
}
