package chronus.network;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.logging.Logger;

/**
 * Commands typed in Chronus's console (its standard input). In Docker, the container needs
 * {@code stdin_open: true} and {@code tty: true}; then {@code docker attach <container>} opens the
 * console (Ctrl-P Ctrl-Q leaves it without stopping Chronus).
 *
 * <pre>
 *   staff resetpass &lt;player&gt;   clears that player's staff password: they must /staff register again
 *   help                       lists the commands
 * </pre>
 *
 * Without a console (standard input closed, as in Docker without stdin_open) it simply ends.
 */
final class Console {

    private static final Logger LOG = Logger.getLogger(Console.class.getName());

    private Console() {
    }

    /** Reads commands from {@code in} on a thread of its own, until it closes. */
    static void start(InputStream in, Staff staff) {
        Thread thread = new Thread(() -> read(in, staff), "chronus-console");
        thread.setDaemon(true);
        thread.start();
    }

    private static void read(InputStream in, Staff staff) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String answer = run(line.trim(), staff);
                if (answer != null) {
                    LOG.info(answer);
                }
            }
        } catch (IOException e) {
            LOG.fine(() -> "The console closed: " + e.getMessage());
        }
    }

    /** Carries out one console line; returns what to show, or null for an empty line. */
    static String run(String line, Staff staff) {
        if (line.isEmpty()) {
            return null;
        }
        String[] words = line.split("\\s+");
        if (words.length == 3 && words[0].equalsIgnoreCase("staff") && words[1].equalsIgnoreCase("resetpass")) {
            return staff.resetPassword(words[2], "the console");
        }
        return "Console commands: staff resetpass <player> (clears that player's staff password), help";
    }
}
