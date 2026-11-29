package dev.borya.companion.voice;

import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.AiProvider.Scope;
import dev.borya.companion.net.ProviderJobs;
import dev.borya.companion.voice.TtsProvider.Voice;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Schedules synthesized audio. The game adapter handles recipients and playback. */
public final class SpeechService implements AutoCloseable {
    public static final int MAX_CAPTION = 512;
    private static final Duration TIME_LIMIT = Duration.ofSeconds(10);
    private static final int CACHE_LIMIT = 4 * 1024 * 1024;
    private static final int CACHE_ENTRIES = 32;

    public record Settings(List<Voice> preference, double volume, int range) {
        public Settings {
            preference = List.copyOf(preference);
            if (preference.size() > 4 || !Double.isFinite(volume) || volume < 0 || volume > 1
                    || range < 1 || range > 64) {
                throw new IllegalArgumentException("Invalid speech preferences");
            }
        }
    }

    /** The adapter retains target identity through async completion and verifies the audience again at delivery time. */
    public record Utterance(UUID companionId, Optional<UUID> privateListener, String caption, double volume,
            int range, Optional<PcmAudio> audio) {}

    private record CacheKey(Voice voice, String caption) {}

    private final ProviderJobs jobs;
    private final Map<String, TtsProvider> providers;
    private final LinkedHashMap<CacheKey, PcmAudio> cache = new LinkedHashMap<>(16, 0.75f, true);
    private int cachedBytes;
    private volatile boolean closed;

    public SpeechService(int workers, int queueLength, List<TtsProvider> providers) {
        var lookup = new HashMap<String, TtsProvider>();
        for (var provider : providers) {
            Objects.requireNonNull(provider.scope(), "provider scope");
            if (!provider.id().matches("[a-z0-9_-]{1,48}") || lookup.putIfAbsent(provider.id(), provider) != null) {
                throw new IllegalArgumentException("Invalid or duplicate speech provider ID");
            }
        }
        this.providers = Map.copyOf(lookup);
        jobs = new ProviderJobs("borya-tts-", workers, queueLength);
    }

    public CompletableFuture<Utterance> render(UUID companionId, Optional<UUID> privateListener, Language language,
            String caption, Settings settings, boolean muted, boolean cloudAllowed) {
        Objects.requireNonNull(companionId, "companionId");
        Objects.requireNonNull(privateListener, "privateListener");
        Objects.requireNonNull(language, "language");
        String line = caption.strip();
        if (line.isEmpty() || line.length() > MAX_CAPTION || line.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid subtitle text");
        }
        var textOnly = new Utterance(companionId, privateListener, line, settings.volume(), settings.range(), Optional.empty());
        if (closed || muted || settings.volume() == 0 || settings.preference().isEmpty()) {
            return CompletableFuture.completedFuture(textOnly);
        }
        return jobs.submit(() -> new Utterance(companionId, privateListener, line, settings.volume(), settings.range(),
                synthesize(line, language, settings.preference(), privateListener.isEmpty(), cloudAllowed)),
                textOnly, textOnly, TIME_LIMIT);
    }

    private Optional<PcmAudio> synthesize(String text, Language language, List<Voice> preferences, boolean cacheable,
            boolean cloudAllowed) throws InterruptedException {
        String spoken = shorten(text);
        for (var voice : preferences) {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            var provider = providers.get(voice.providerId());
            if (provider == null || voice.language() != language || (!cloudAllowed && provider.scope() == Scope.CLOUD)) {
                continue;
            }
            var key = new CacheKey(voice, spoken);
            PcmAudio audio = cacheable ? cached(key) : null;
            if (audio != null) {
                return Optional.of(audio);
            }
            try {
                audio = CatVoice.shape(Objects.requireNonNull(provider.synthesize(voice, spoken)));
            } catch (IOException | RuntimeException error) {
                continue;
            }
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            if (cacheable) {
                store(key, audio);
            }
            return Optional.of(audio);
        }
        return Optional.empty();
    }

    private static String shorten(String text) {
        if (text.length() <= 200) {
            return text;
        }
        int end = text.lastIndexOf(' ', 200);
        if (end < 120) {
            end = Character.isHighSurrogate(text.charAt(199)) ? 199 : 200;
        }
        return text.substring(0, end).stripTrailing() + "…";
    }

    private synchronized PcmAudio cached(CacheKey key) {
        return cache.get(key);
    }

    private synchronized void store(CacheKey key, PcmAudio audio) {
        if (closed) {
            return;
        }
        var previous = cache.put(key, audio);
        cachedBytes += audio.byteSize() - (previous == null ? 0 : previous.byteSize());
        while (cache.size() > CACHE_ENTRIES || cachedBytes > CACHE_LIMIT) {
            cachedBytes -= cache.pollFirstEntry().getValue().byteSize();
        }
    }

    @Override
    public void close() {
        closed = true;
        jobs.close();
        synchronized (this) {
            cache.clear();
            cachedBytes = 0;
        }
    }
}
