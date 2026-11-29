package dev.borya.companion.voice;

import dev.borya.companion.net.ProviderHttp;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class VoskSttProvider implements SttProvider {
    public static final int DEFAULT_PORT = 5001;
    public static final Duration TIMEOUT = Duration.ofSeconds(6);
    private static final int MAX_RESPONSE_BYTES = MAX_TEXT_LENGTH * 4;

    private final ProviderHttp http;
    private final URI endpoint;
    private final Duration timeout;
    private final boolean closeHttp;

    public VoskSttProvider(int port) {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Invalid local recognizer port");
        }
        endpoint = URI.create("http://127.0.0.1:" + port + "/transcribe");
        http = new ProviderHttp(ProxySelector.of(null));
        timeout = TIMEOUT;
        closeHttp = true;
    }

    public VoskSttProvider(ProviderHttp http, URI endpoint, Duration timeout) {
        this.http = http;
        this.endpoint = ProviderHttp.validateEndpoint(endpoint);
        if (!ProviderHttp.isLoopback(endpoint) || !"http".equals(endpoint.getScheme())) {
            throw new IllegalArgumentException("Vosk requires HTTP loopback");
        }
        this.timeout = timeout;
        closeHttp = false;
    }

    @Override
    public String transcribe(byte[] pcm) throws IOException, InterruptedException {
        if (pcm.length == 0 || pcm.length > MAX_CLIP_BYTES || pcm.length % 2 != 0) {
            throw new IllegalArgumentException("Invalid PCM16 clip length");
        }
        var response = http.postLocalPcm(endpoint, pcm, timeout, MAX_RESPONSE_BYTES);
        if (response.statusCode() != 200) {
            throw new IOException("Local recognizer returned HTTP " + response.statusCode());
        }
        String text = new String(response.body(), StandardCharsets.UTF_8).strip();
        if (text.length() > MAX_TEXT_LENGTH || text.codePoints().anyMatch(Character::isISOControl)) {
            throw new IOException("Invalid transcription");
        }
        return text;
    }

    @Override
    public void close() {
        if (closeHttp) {
            http.close();
        }
    }
}
