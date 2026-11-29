package dev.borya.companion.voice;

import com.google.gson.JsonObject;
import dev.borya.companion.ai.AiProvider.Scope;
import dev.borya.companion.net.ProviderHttp;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;

/** Optional server-side cloud provider. The game adapter supplies player consent separately. */
public final class ElevenLabsTtsProvider implements TtsProvider {
    private static final URI API = URI.create("https://api.elevenlabs.io");
    private final ProviderHttp http;
    private final URI origin;
    private final String key;
    private final CharacterBudget budget;
    private final String model;
    private final String language;
    private final Duration timeout;

    public ElevenLabsTtsProvider(ProviderHttp http, String key, CharacterBudget budget) {
        this(http, API, key, budget);
    }

    ElevenLabsTtsProvider(ProviderHttp http, URI origin, String key, CharacterBudget budget) {
        this(http, origin, key, budget, "eleven_multilingual_v2", Duration.ofSeconds(3));
    }

    public ElevenLabsTtsProvider(ProviderHttp http, URI origin, String key, CharacterBudget budget,
            String model, Duration timeout) {
        this(http, origin, key, budget, model, "", timeout);
    }

    public ElevenLabsTtsProvider(ProviderHttp http, URI origin, String key, CharacterBudget budget,
            String model, String language, Duration timeout) {
        this.http = Objects.requireNonNull(http);
        this.origin = ProviderHttp.validateEndpoint(origin);
        this.key = Objects.requireNonNull(key);
        this.budget = Objects.requireNonNull(budget);
        this.model = Objects.requireNonNull(model);
        this.language = Objects.requireNonNull(language);
        this.timeout = Objects.requireNonNull(timeout);
        if (!ProviderHttp.isElevenLabsHost(origin.getHost()) && !ProviderHttp.isLoopback(origin)) {
            throw new IllegalArgumentException("Unexpected ElevenLabs server");
        }
    }

    @Override
    public String id() {
        return "elevenlabs";
    }

    @Override
    public Scope scope() {
        return Scope.CLOUD;
    }

    @Override
    public PcmAudio synthesize(Voice voice, String text) throws IOException, InterruptedException {
        if (!voice.providerId().equals(id()) || text.isBlank() || text.length() > SpeechService.MAX_CAPTION) {
            throw new IllegalArgumentException("Invalid ElevenLabs request");
        }
        if (!budget.reserve(text.codePointCount(0, text.length()))) {
            throw new IOException("Cloud speech budget exhausted");
        }
        var envelope = new JsonObject();
        envelope.addProperty("text", text);
        envelope.addProperty("model_id", model);
        if (!language.isEmpty()) {
            envelope.addProperty("language_code", language);
        }
        var endpoint = origin.resolve("/v1/text-to-speech/" + voice.model());
        var response = http.postElevenLabs(endpoint, key, envelope.toString().getBytes(StandardCharsets.UTF_8),
                timeout, CatVoice.SAMPLE_RATE * Short.BYTES * 12);
        if (response.statusCode() != 200) {
            throw new IOException("ElevenLabs did not return audio");
        }
        return new PcmAudio(CatVoice.SAMPLE_RATE, response.body());
    }
}
