package dev.borya.companion.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Transport for administrator-configured service endpoints. Do not accept addresses from players or models. */
public final class ProviderHttp implements AutoCloseable {
    private final HttpClient client;

    public static final class StatusException extends IOException {
        private final int status;

        public StatusException(int status) {
            super("Provider HTTP " + status);
            this.status = status;
        }

        public int status() { return status; }
    }

    public ProviderHttp() {
        this(null);
    }

    public ProviderHttp(ProxySelector proxy) {
        var builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER);
        if (proxy != null) {
            builder.proxy(proxy);
        }
        client = builder.build();
    }

    public static URI validateEndpoint(URI endpoint) {
        if (endpoint.getHost() == null || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null || endpoint.getPort() == 0 || endpoint.getPort() > 65_535
                || !("https".equalsIgnoreCase(endpoint.getScheme())
                    || ("http".equalsIgnoreCase(endpoint.getScheme()) && isLoopback(endpoint)))) {
            throw new IllegalArgumentException("Provider endpoint requires HTTPS or a numeric loopback address");
        }
        return endpoint;
    }

    public static boolean isLoopback(URI endpoint) {
        return "127.0.0.1".equals(endpoint.getHost()) || "[::1]".equals(endpoint.getHost());
    }

    public static boolean isElevenLabsHost(String host) {
        return host != null && switch (host) {
            case "api.elevenlabs.io", "api.us.elevenlabs.io", "api.eu.residency.elevenlabs.io",
                    "api.in.residency.elevenlabs.io", "api.sg.residency.elevenlabs.io" -> true;
            default -> false;
        };
    }

    public HttpResponse<byte[]> post(URI endpoint, Optional<String> bearer, byte[] body, Duration timeout,
            int maxResponseBytes) throws IOException, InterruptedException {
        bearer.ifPresent(ProviderHttp::validateCredential);
        var request = jsonPost(validateEndpoint(endpoint), body, timeout);
        bearer.ifPresent(secret -> request.header("Authorization", "Bearer " + secret));
        return send(request.build(), timeout, maxResponseBytes);
    }

    public HttpResponse<byte[]> postElevenLabs(URI endpoint, String apiKey, byte[] body, Duration timeout,
            int maxResponseBytes) throws IOException, InterruptedException {
        validateEndpoint(endpoint);
        validateCredential(apiKey);
        if ((!isLoopback(endpoint) && !isElevenLabsHost(endpoint.getHost()))
                || !endpoint.getRawPath().matches("/v1/text-to-speech/[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Invalid ElevenLabs endpoint");
        }
        var target = URI.create(endpoint.toASCIIString() + "?output_format=pcm_16000");
        return send(jsonPost(target, body, timeout).header("xi-api-key", apiKey).build(), timeout, maxResponseBytes);
    }

    public HttpResponse<byte[]> postLocalPcm(URI endpoint, byte[] body, Duration timeout, int maxResponseBytes)
            throws IOException, InterruptedException {
        if (!isLoopback(validateEndpoint(endpoint)) || !"http".equals(endpoint.getScheme())) {
            throw new IllegalArgumentException("Local PCM requires an HTTP loopback endpoint");
        }
        var request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return send(request, timeout, maxResponseBytes);
    }

    public HttpResponse<byte[]> postMultipart(URI endpoint, String bearer, String boundary, byte[] body,
            Duration timeout, int maxResponseBytes) throws IOException, InterruptedException {
        validateCredential(bearer);
        var request = HttpRequest.newBuilder(validateEndpoint(endpoint)).timeout(timeout)
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return send(request, timeout, maxResponseBytes);
    }

    public HttpResponse<byte[]> get(URI endpoint, Optional<String> key, boolean elevenLabs,
            Duration timeout, int maxResponseBytes) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(validateEndpoint(endpoint)).timeout(timeout).GET();
        key.ifPresent(secret -> {
            validateCredential(secret);
            request.header(elevenLabs ? "xi-api-key" : "Authorization", elevenLabs ? secret : "Bearer " + secret);
        });
        return send(request.build(), timeout, maxResponseBytes);
    }

    private static void validateCredential(String secret) {
        if (secret.isEmpty() || secret.length() > 2_048 || !secret.chars().allMatch(c -> c >= 33 && c <= 126)) {
            throw new IllegalArgumentException("Invalid provider credential format");
        }
    }

    private static HttpRequest.Builder jsonPost(URI endpoint, byte[] body, Duration timeout) {
        return HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    }

    private HttpResponse<byte[]> send(HttpRequest request, Duration timeout, int maxResponseBytes)
            throws IOException, InterruptedException {
        var pending = client.sendAsync(request, response ->
                response.statusCode() >= 200 && response.statusCode() < 300
                        ? new LimitedBody(maxResponseBytes) : HttpResponse.BodySubscribers.replacing(new byte[0]));
        try {
            return pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException error) {
            throw new HttpTimeoutException("Provider request timed out");
        } catch (ExecutionException error) {
            if (error.getCause() instanceof IOException failure) {
                throw failure;
            }
            throw new IOException("Provider request failed");
        } finally {
            if (!pending.isDone()) {
                pending.cancel(true);
            }
        }
    }

    @Override
    public void close() {
        client.shutdownNow();
    }

    public static final class ResponseTooLarge extends IOException {
        private ResponseTooLarge() {
            super("Provider response exceeds its byte limit");
        }
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private Flow.Subscription subscription;

        private LimitedBody(int limit) {
            this.limit = limit;
        }

        @Override
        public CompletableFuture<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > limit - bytes.size()) {
                    subscription.cancel();
                    body.completeExceptionally(new ResponseTooLarge());
                    return;
                }
                var chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable error) {
            body.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            body.complete(bytes.toByteArray());
        }
    }
}
