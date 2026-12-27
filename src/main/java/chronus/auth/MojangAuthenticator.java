package chronus.auth;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * Authenticates players against Mojang's legacy session service, the same service
 * that 1.2.5 - 1.5.2 servers used in online mode. It still accepts players who start
 * their legacy client from the current launcher with a Microsoft account.
 */
final class MojangAuthenticator implements Authenticator {

    private static final String CHECK_URL = "https://session.minecraft.net/game/checkserver.jsp";

    /** Mojang's answer for a verified player; anything else ("NO") means not verified. */
    private static final String VERIFIED = "YES";

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final SecureRandom random = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .build();

    /**
     * A random signed hex number, exactly the format vanilla servers use (e.g. {@code -3f2a9c...}).
     *
     * <p>Must be <em>signed</em>: the 1.2.5 client parses the id as a Java {@code long} and
     * refuses anything that does not fit ("The server responded with an invalid server key").
     * {@link Long#toHexString} would produce unsigned values above {@code Long.MAX_VALUE}.
     */
    @Override
    public String newServerId() {
        return Long.toString(random.nextLong(), 16);
    }

    /** Runs the HTTP request in the background, so the network threads never wait on it. */
    @Override
    public CompletableFuture<Boolean> verify(String username, String serverId) {
        URI uri = URI.create(CHECK_URL
                + "?user=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                + "&serverId=" + URLEncoder.encode(serverId, StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build();

        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> response.statusCode() == 200 && VERIFIED.equals(response.body().trim()));
    }
}
