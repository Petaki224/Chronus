package chronus.auth;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/**
 * Authenticates players against Mojang's session service. Legacy clients announce their join
 * with joinserver.jsp; the check is hasJoined, which sees those joins too and answers with the
 * player's profile, and so their UUID (the old checkserver.jsp only says yes or no). It still
 * accepts players who start their legacy client from the current launcher with a Microsoft
 * account.
 */
final class MojangAuthenticator implements Authenticator {

    /** The check. */
    private static final String HAS_JOINED_URL = "https://sessionserver.mojang.com/session/minecraft/hasJoined";

    /** hasJoined answers with the player's profile (name, id, skin): a few kB at most. */
    private static final int MAX_PROFILE_BYTES = 16 * 1024;

    /** The profile's id: 32 hex digits, a UUID without dashes. */
    private static final Pattern PROFILE_ID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-fA-F]{32})\"");

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    private final SecureRandom random = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    private final Duration timeout;
    private final String hasJoinedUrl;

    /** @param timeout how long the whole check may take, the answer's body included */
    MojangAuthenticator(Duration timeout) {
        this(timeout, HAS_JOINED_URL);
    }

    /** For tests: the same check against another address. */
    MojangAuthenticator(Duration timeout, String hasJoinedUrl) {
        this.timeout = timeout;
        this.hasJoinedUrl = hasJoinedUrl;
    }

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

    /**
     * Runs the HTTP request in the background, so the network threads never wait on it. The
     * request's own timeout only covers the wait for the headers, so the whole check gets one
     * as well: a body that stalls halfway must not keep the login open.
     *
     * <p>hasJoined: Mojang answers 200 with the profile when the player announced the join, and
     * 204 (no body) otherwise.
     */
    @Override
    public CompletableFuture<UUID> verify(String username, String serverId) {
        URI uri = URI.create(hasJoinedUrl
                + "?username=" + encode(username)
                + "&serverId=" + encode(serverId));
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();

        return http.sendAsync(request, info -> new ShortBody(MAX_PROFILE_BYTES))
                .thenApply(response -> response.statusCode() == 200 ? profileId(response.body()) : null)
                .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** The UUID in a hasJoined profile, or null if the answer has none (not verified). */
    static UUID profileId(String profile) {
        Matcher id = PROFILE_ID.matcher(profile);
        if (!id.find()) {
            return null;
        }
        String hex = id.group(1);
        return new UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16), Long.parseUnsignedLong(hex.substring(16), 16));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Override
    public boolean asksMojang() {
        return true;
    }

    /**
     * Reads at most {@code max} bytes of the body as text; a longer body gives "" (not an
     * answer) and the rest is not read.
     */
    private static final class ShortBody implements HttpResponse.BodySubscriber<String> {

        private final CompletableFuture<String> result = new CompletableFuture<>();
        private final byte[] bytes;
        private int length;
        private Flow.Subscription subscription;

        ShortBody(int max) {
            bytes = new byte[max];
        }

        @Override
        public CompletionStage<String> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            for (ByteBuffer item : items) {
                if (item.remaining() > bytes.length - length) {
                    subscription.cancel();
                    result.complete("");
                    return;
                }
                int n = item.remaining();
                item.get(bytes, length, n);
                length += n;
            }
        }

        @Override
        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            result.complete(new String(bytes, 0, length, StandardCharsets.UTF_8));
        }
    }
}
