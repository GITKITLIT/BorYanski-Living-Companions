package dev.borya.fabric;

import dev.borya.companion.ai.AiProvider;
import dev.borya.companion.ai.AiRouter;
import dev.borya.companion.ai.OpenAiCompatibleProvider;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.companion.voice.CharacterBudget;
import dev.borya.companion.voice.GroqSttProvider;
import dev.borya.companion.voice.SttProvider;
import dev.borya.companion.voice.VoskSttProvider;
import dev.borya.fabric.BoryaCloudConfig.Profile;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import dev.borya.fabric.BoryaCloudConfig.StageSettings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

final class BoryaApiProviders {
    private BoryaApiProviders() {}

    static List<AiRouter.Profile> dialogue(ProviderHttp http, StageSettings settings, BoryaProviderMetrics metrics) {
        var providers = new ArrayList<AiRouter.Profile>();
        for (var profile : settings.ordered()) {
            boolean cloud = profile == settings.cloud();
            if (!available(profile, cloud)) {
                continue;
            }
            var adapter = new OpenAiCompatibleProvider(http, cloud ? "cloud-chat" : "local-chat",
                    profile.uri(), profile.model(), () -> key(profile, cloud), profile.timeout(), profile.completionTokens()
                            ? OpenAiCompatibleProvider.TokenLimit.COMPLETION_TOKENS
                            : OpenAiCompatibleProvider.TokenLimit.LEGACY_TOKENS);
            var budget = new CharacterBudget(BoryaCloudConfig.ledger(Stage.LLM, !cloud), profile.monthlyLimit());
            providers.add(new AiRouter.Profile(new AiProvider() {
                @Override public String id() { return adapter.id(); }
                @Override public Scope scope() { return cloud ? Scope.CLOUD : Scope.LOCAL; }
                @Override public Reply complete(Request request) throws Failure, InterruptedException {
                    try {
                        if (!budget.reserve(1)) {
                            metrics.limit(Stage.LLM, !cloud);
                            throw new Failure(Issue.RATE_LIMITED);
                        }
                    } catch (IOException failure) {
                        throw new Failure(Issue.UNAVAILABLE);
                    }
                    return metrics.dialogue(!cloud, () -> adapter.complete(request));
                }
            }, 4, profile.ratePerMinute()));
        }
        return List.copyOf(providers);
    }

    static List<Recognizer> recognition(ProviderHttp http, StageSettings settings, BoryaProviderMetrics metrics) {
        var providers = new ArrayList<Recognizer>();
        for (var profile : settings.ordered()) {
            boolean cloud = profile == settings.cloud();
            if (!available(profile, cloud)) {
                continue;
            }
            SttProvider provider = cloud
                    ? new GroqSttProvider(http, profile.uri(), key(profile, cloud).orElseThrow(), profile.model(),
                        profile.language(), profile.timeout())
                    : new VoskSttProvider(http, profile.uri(), profile.timeout());
            providers.add(new Recognizer(provider, cloud, new CallLimit(profile.ratePerMinute()),
                    new CharacterBudget(BoryaCloudConfig.ledger(Stage.STT, !cloud), profile.monthlyLimit()), metrics));
        }
        return List.copyOf(providers);
    }

    static Optional<String> key(Profile profile, boolean cloud) {
        if (!profile.secret().isBlank()) {
            return Optional.of(profile.secret());
        }
        if (!cloud) {
            return Optional.empty();
        }
        String name = switch (profile.provider()) {
            case GROQ, GROQ_WHISPER -> "GROQ_API_KEY";
            case OPENAI_COMPATIBLE -> "BORYA_AI_API_KEY";
            case ELEVENLABS -> "BORYA_TTS_ELEVEN_API_KEY";
            default -> "";
        };
        return name.isEmpty() ? Optional.empty() : Optional.ofNullable(System.getenv(name)).filter(key -> !key.isBlank());
    }

    static boolean available(Profile profile, boolean cloud) {
        return profile.enabled() && (!cloud || key(profile, true).isPresent());
    }

    record Recognizer(SttProvider provider, boolean cloud, CallLimit rate, CharacterBudget budget,
                      BoryaProviderMetrics metrics) {
        String transcribe(byte[] samples) throws IOException, InterruptedException {
            int seconds = Math.ceilDiv(samples.length, SttProvider.SAMPLE_RATE * 2);
            if (!rate.accept() || !budget.reserve(seconds)) {
                metrics.limit(Stage.STT, !cloud);
                throw new CharacterBudget.LimitException();
            }
            return metrics.observe(Stage.STT, !cloud, () -> provider.transcribe(samples));
        }
    }

    static final class CallLimit {
        private final int ceiling;
        private long window = System.nanoTime();
        private int used;

        CallLimit(int ceiling) { this.ceiling = ceiling; }

        synchronized boolean accept() {
            long now = System.nanoTime();
            if (now - window >= java.time.Duration.ofMinutes(1).toNanos()) {
                window = now;
                used = 0;
            }
            if (used >= ceiling) {
                return false;
            }
            used++;
            return true;
        }
    }
}
