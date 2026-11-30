package dev.borya.companion.voice;

import com.google.gson.JsonObject;
import dev.borya.companion.ai.AiProvider.Scope;
import dev.borya.companion.net.ProviderHttp;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** Invokes an administrator-managed Piper HTTP service with preinstalled voices. */
public final class PiperTtsProvider implements TtsProvider {
    private final ProviderHttp http;
    private final String id;
    private final URI endpoint;
    private final Duration timeout;

    public PiperTtsProvider(ProviderHttp http, String id, URI endpoint) {
        this(http, id, endpoint, Duration.ofSeconds(5));
    }

    public PiperTtsProvider(ProviderHttp http, String id, URI endpoint, Duration timeout) {
        this.http = Objects.requireNonNull(http, "http");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (!id.matches("[a-z0-9_-]{1,48}") || !ProviderHttp.isLoopback(ProviderHttp.validateEndpoint(endpoint))
                || !"/synthesize".equals(endpoint.getRawPath())) {
            throw new IllegalArgumentException("Piper requires an approved numeric loopback /synthesize endpoint");
        }
        this.id = id;
        this.endpoint = endpoint;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public Scope scope() {
        return Scope.LOCAL;
    }

    @Override
    public PcmAudio synthesize(Voice voice, String text) throws IOException, InterruptedException {
        if (!id.equals(voice.providerId()) || text.isBlank() || text.length() > SpeechService.MAX_CAPTION) {
            throw new IllegalArgumentException("Invalid Piper request");
        }
        var payload = new JsonObject();
        payload.addProperty("voice", voice.model());
        payload.addProperty("text", text);
        payload.addProperty("length_scale", 1.0 / voice.speed());
        voice.speaker().ifPresent(speaker -> payload.addProperty("speaker_id", speaker));
        var response = http.post(endpoint, Optional.empty(), payload.toString().getBytes(StandardCharsets.UTF_8),
                timeout, PcmAudio.MAX_WAVE_BYTES);
        if (response.statusCode() != 200) {
            throw new ProviderHttp.StatusException(response.statusCode());
        }
        return PcmAudio.decodeWave(response.body());
    }
}
