package dev.borya.fabric;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.companion.voice.CatVoice;
import dev.borya.companion.voice.CharacterBudget;
import dev.borya.companion.voice.ElevenLabsTtsProvider;
import dev.borya.companion.voice.PcmAudio;
import dev.borya.companion.voice.PiperTtsProvider;
import dev.borya.companion.voice.TtsProvider;
import dev.borya.fabric.BoryaCloudConfig.Profile;
import dev.borya.fabric.BoryaCloudConfig.Provider;
import dev.borya.fabric.BoryaCloudConfig.Settings;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import net.minecraft.server.MinecraftServer;

/** Same-process administration for the integrated host. There is no configuration packet or key readback. */
public final class BoryaCloudAdministration {
    public enum Catalog { MODELS, VOICES, QUOTA, USAGE }
    public record LastRequest(String outcome, long milliseconds, int httpStatus, String issue, long input, long output) {}

    public record Probe(int status, long milliseconds, List<String> ids, long used, long limit,
                        CharacterBudget.Reservation reserved, LastRequest last) {
        Probe(int status, long milliseconds, List<String> ids, long used, long limit) {
            this(status, milliseconds, ids, used, limit, null, null);
        }
    }

    private BoryaCloudAdministration() {}

    public static CompletableFuture<Settings> read(MinecraftServer server, UUID actor) {
        return onHost(server, actor, service -> CompletableFuture.completedFuture(service.publicSettings()));
    }

    public static CompletableFuture<Settings> save(MinecraftServer server, UUID actor, Settings expected,
            Settings draft, Stage stage, boolean local, boolean clearKey, String newKey) {
        return onHost(server, actor, service -> saveTo(service, expected, draft, stage, local, clearKey, newKey));
    }

    private static CompletableFuture<Settings> saveTo(BoryaChat service, Settings expected, Settings draft,
            Stage stage, boolean local, boolean clearKey, String newKey) {
        try {
            java.util.Objects.requireNonNull(stage);
            java.util.Objects.requireNonNull(newKey);
            service.saveSettings(expected, draft.publicView(), stage, local, clearKey, newKey);
            return CompletableFuture.completedFuture(service.publicSettings());
        } catch (IOException | RuntimeException failure) {
            return CompletableFuture.failedFuture(new IllegalStateException("API settings could not be saved"));
        }
    }

    public static CompletableFuture<Probe> probe(MinecraftServer server, UUID actor, Stage stage, boolean local, Catalog query) {
        return onHost(server, actor, service -> probeFrom(service, stage, local, query));
    }

    private static CompletableFuture<Probe> probeFrom(BoryaChat service, Stage stage, boolean local, Catalog query) {
        var profile = service.savedProfile(stage, local);
        if (query == Catalog.USAGE) {
            var metrics = service.lastProviderCall(stage, local);
            var budget = new CharacterBudget(BoryaCloudConfig.ledger(stage, local), profile.monthlyLimit());
            return service.adminJob(profile, ignored -> new Probe(0, 0, List.of(), -1, -1, budget.reservation(), last(metrics)));
        }
        return service.adminJob(profile, transport -> request(transport, profile, !local, query));
    }

    private static LastRequest last(BoryaProviderMetrics.Observation observation) {
        if (observation == null) {
            return null;
        }
        var tokens = observation.tokens();
        return new LastRequest(observation.outcome().name(), observation.milliseconds(), observation.status(),
                observation.issue() == null ? "" : observation.issue().name(),
                tokens == null ? -1 : tokens.inputTokens(), tokens == null ? -1 : tokens.outputTokens());
    }

    public static CompletableFuture<PcmAudio> preview(MinecraftServer server, UUID actor, boolean local, Language language) {
        return onHost(server, actor, service -> previewFrom(service, local, language));
    }

    private static CompletableFuture<PcmAudio> previewFrom(BoryaChat service, boolean local, Language language) {
        var profile = service.savedProfile(Stage.TTS, local);
        return service.adminJob(profile, transport -> synthesize(transport, profile, local, language));
    }

    static CompletableFuture<BoryaCloudAdminSocket.Result> dispatch(MinecraftServer server, BoryaChat service,
            BoryaCloudAdminSocket.Request request) {
        return server.submit(() -> switch (request.operation()) {
            case READ -> CompletableFuture.completedFuture(
                    BoryaCloudAdminSocket.Result.settings(service.publicSettings(), service.configurationRevision()));
            case SAVE -> {
                if (request.revision() != service.configurationRevision()) {
                    yield CompletableFuture.<BoryaCloudAdminSocket.Result>failedFuture(
                            new IllegalStateException("Stale cloud admin form"));
                }
                yield saveTo(service, request.expected(), request.draft(), request.stage(), request.local(),
                        request.clearKey(), request.newKey()).thenApply(
                                settings -> BoryaCloudAdminSocket.Result.settings(settings, service.configurationRevision()));
            }
            case PROBE -> probeFrom(service, request.stage(), request.local(), request.query())
                    .thenApply(BoryaCloudAdminSocket.Result::probe);
            case PREVIEW -> previewFrom(service, request.local(), java.util.Objects.requireNonNull(request.language()))
                    .thenApply(BoryaCloudAdminSocket.Result::preview);
        }).thenCompose(future -> future);
    }

    private static <T> CompletableFuture<T> onHost(MinecraftServer server, UUID actor,
            Function<BoryaChat, CompletableFuture<T>> action) {
        return server.submit(() -> {
            var service = BoryaChat.integratedHost(server, actor);
            if (service == null) {
                return CompletableFuture.<T>failedFuture(new IllegalStateException("API administration unavailable"));
            }
            return action.apply(service);
        }).thenCompose(future -> future);
    }

    private static Probe request(ProviderHttp transport, Profile profile, boolean cloud, Catalog query) throws IOException, InterruptedException {
        boolean eleven = profile.provider() == Provider.ELEVENLABS;
        var endpoint = switch (query) {
            case MODELS -> {
                if (eleven) {
                    yield profile.uri().resolve("/v1/models");
                }
                if (profile.provider() == Provider.PIPER || profile.provider() == Provider.VOSK) {
                    throw new IllegalArgumentException("No catalog for this provider");
                }
                String path = profile.uri().getRawPath();
                if (!path.endsWith("/chat/completions") && !path.endsWith("/audio/transcriptions")) {
                    throw new IllegalArgumentException("Enter a compatible inference URL before fetching its catalog");
                }
                yield profile.uri().resolve("../models");
            }
            case USAGE -> throw new IllegalArgumentException("Usage uses the server ledger");
            case VOICES, QUOTA -> {
                if (!eleven) {
                    throw new IllegalArgumentException("No catalog for this provider");
                }
                yield profile.uri().resolve(query == Catalog.VOICES ? "/v2/voices" : "/v1/user/subscription");
            }
        };
        long start = System.nanoTime();
        var response = transport.get(endpoint, BoryaApiProviders.key(profile, cloud), eleven, profile.timeout(), 262_144);
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        int status = response.statusCode();
        if (status != 200) {
            return new Probe(status, elapsed, List.of(), -1, -1);
        }
        var root = JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8));
        if (query == Catalog.QUOTA) {
            var object = root.getAsJsonObject();
            return new Probe(status, elapsed, List.of(), counter(object, "character_count"), counter(object, "character_limit"));
        }
        var items = query == Catalog.VOICES ? root.getAsJsonObject().getAsJsonArray("voices")
                : eleven ? root.getAsJsonArray() : root.getAsJsonObject().getAsJsonArray("data");
        String key = query == Catalog.VOICES ? "voice_id" : eleven ? "model_id" : "id";
        var ids = new ArrayList<String>();
        for (JsonElement item : items) {
            var id = item.getAsJsonObject().get(key);
            if (id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()
                    && id.getAsString().matches("[A-Za-z0-9_.:/-]{1,128}")) {
                ids.add(id.getAsString());
            }
            if (ids.size() == 100) {
                break;
            }
        }
        return new Probe(status, elapsed, List.copyOf(ids), -1, -1);
    }

    private static long counter(JsonObject root, String field) {
        var value = root.get(field);
        return value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() ? -1 : value.getAsLong();
    }

    private static PcmAudio synthesize(ProviderHttp transport, Profile profile, boolean local, Language language)
            throws IOException, InterruptedException {
        if (!BoryaApiProviders.available(profile, !local)) {
            throw new IOException("TTS profile is disabled or missing its key");
        }
        var text = language == Language.RU ? "Привет, я Боря!" : "Hi, I'm Borya!";
        var budget = new CharacterBudget(BoryaCloudConfig.ledger(Stage.TTS, local), profile.monthlyLimit());
        TtsProvider provider = local ? new PiperTtsProvider(transport, "piper", profile.uri(), profile.timeout())
                : new ElevenLabsTtsProvider(transport, profile.uri(), BoryaApiProviders.key(profile, true).orElseThrow(),
                        budget, profile.model(), profile.language(), profile.timeout());
        if (local && !budget.reserve(text.length())) {
            throw new IOException("TTS budget exhausted");
        }
        String voice = local && language == Language.RU ? profile.model() : profile.voice();
        return CatVoice.shape(provider.synthesize(new TtsProvider.Voice(provider.id(), voice, language,
                OptionalInt.empty(), local ? 1.07 : 1), text));
    }

    @FunctionalInterface
    interface NetworkCall<T> {
        T execute(ProviderHttp transport) throws IOException, InterruptedException;
    }
}
