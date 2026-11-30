package dev.borya.fabric;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.companion.voice.CharacterBudget;
import dev.borya.companion.voice.CharacterBudget.Spending;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;

public final class BoryaCloudConfig {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long MAX_CONFIG_BYTES = 64 * 1024;

    public enum Stage { STT, LLM, TTS }
    public enum Mode { CLOUD, LOCAL, FALLBACK }
    public enum Provider {
        GROQ_WHISPER, VOSK, GROQ, OPENAI_COMPATIBLE, OLLAMA, ELEVENLABS, PIPER;

        public boolean usable(Stage stage, boolean local) {
            return switch (stage) {
                case STT -> this == (local ? VOSK : GROQ_WHISPER);
                case LLM -> local ? this == OLLAMA || this == OPENAI_COMPATIBLE
                        : this == GROQ || this == OPENAI_COMPATIBLE;
                case TTS -> this == (local ? PIPER : ELEVENLABS);
            };
        }
    }

    public record Profile(Provider provider, String endpoint, String model, String voice, String language,
            int timeoutSeconds, int ratePerMinute, int monthlyLimit, boolean completionTokens, String secret,
            boolean enabled, Spending spending) {
        public Profile(Provider provider, String endpoint, String model, String voice, String language,
                int timeoutSeconds, int ratePerMinute, int monthlyLimit, boolean completionTokens, String secret,
                boolean enabled) {
            this(provider, endpoint, model, voice, language, timeoutSeconds, ratePerMinute, monthlyLimit, completionTokens,
                    secret, enabled, Spending.NONE);
        }

        public Profile {
            java.util.Objects.requireNonNull(provider);
            spending = spending == null ? Spending.NONE : spending;
            if (endpoint.length() > 512 || !model.matches("[A-Za-z0-9_.:/-]{1,128}")
                    || !voice.matches("[A-Za-z0-9_-]{0,64}") || !language.matches("[a-z]{2}|")
                    || timeoutSeconds < 1 || timeoutSeconds > 30 || ratePerMinute < 1 || ratePerMinute > 600
                    || monthlyLimit < 1 || monthlyLimit > 10_000_000 || secret.length() > 2048
                    || !secret.chars().allMatch(c -> c >= 33 && c <= 126)) {
                throw new IllegalArgumentException("Invalid API profile");
            }
            ProviderHttp.validateEndpoint(URI.create(endpoint));
        }

        public URI uri() { return URI.create(endpoint); }
        public Duration timeout() { return Duration.ofSeconds(timeoutSeconds); }
        public Profile withoutSecret() { return withSecret(""); }
        public Profile withSecret(String value) {
            return new Profile(provider, endpoint, model, voice, language, timeoutSeconds, ratePerMinute, monthlyLimit,
                    completionTokens, value, enabled, spending);
        }

        @Override
        public String toString() { return "Profile[" + provider + ", enabled=" + enabled + "]"; }
    }

    public record StageSettings(Mode mode, Profile cloud, Profile local) {
        public StageSettings {
            java.util.Objects.requireNonNull(mode);
        }

        List<Profile> ordered() {
            return switch (mode) {
                case CLOUD -> List.of(cloud);
                case LOCAL -> List.of(local);
                case FALLBACK -> List.of(cloud, local);
            };
        }
    }

    public record Settings(Map<Stage, StageSettings> stages) {
        public Settings {
            stages = Map.copyOf(stages);
            if (stages.size() != Stage.values().length) {
                throw new IllegalArgumentException("Every stage requires a configuration");
            }
            for (var entry : stages.entrySet()) {
                var stage = entry.getKey();
                var config = entry.getValue();
                if (!config.cloud().provider().usable(stage, false) || !config.local().provider().usable(stage, true)
                        || !ProviderHttp.isLoopback(config.local().uri()) || config.local().spending().limited()
                        || config.local().provider() != Provider.OPENAI_COMPATIBLE
                            && !config.local().secret().isEmpty()) {
                    throw new IllegalArgumentException("Invalid API provider for this stage");
                }
                if (stage == Stage.TTS && (!"/synthesize".equals(config.local().uri().getRawPath())
                        || !config.local().model().matches("[A-Za-z0-9_-]{1,64}")
                        || config.cloud().uri().getRawPath() != null
                            && !config.cloud().uri().getRawPath().matches("/?"))) {
                    throw new IllegalArgumentException("Invalid TTS origin or local voice");
                }
                if (stage == Stage.STT && !"http".equals(config.local().uri().getScheme())) {
                    throw new IllegalArgumentException("Vosk requires loopback HTTP");
                }
                if (config.cloud().provider() != Provider.OPENAI_COMPATIBLE && !ProviderHttp.isLoopback(config.cloud().uri())) {
                    String host = config.cloud().uri().getHost();
                    if (!(config.cloud().provider() == Provider.ELEVENLABS ? ProviderHttp.isElevenLabsHost(host)
                            : "api.groq.com".equals(host))) {
                        throw new IllegalArgumentException("Provider endpoint has an unexpected host");
                    }
                }
            }
        }

        public Settings publicView() {
            var result = new EnumMap<Stage, StageSettings>(Stage.class);
            stages.forEach((stage, profile) -> result.put(stage, new StageSettings(profile.mode(),
                    profile.cloud().withoutSecret(), profile.local().withoutSecret())));
            return new Settings(result);
        }
    }

    private final Path path = FabricLoader.getInstance().getConfigDir().resolve("borya-cloud").resolve("connections.json");

    Settings load() {
        if (Files.notExists(path)) {
            return defaults();
        }
        try {
            if (Files.size(path) > MAX_CONFIG_BYTES) {
                throw new IOException("API configuration too large");
            }
            var config = JSON.fromJson(Files.readString(path), Settings.class);
            return java.util.Objects.requireNonNull(config);
        } catch (IOException | RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(BoryaCloudConfig.class)
                    .warn("Borya API configuration unavailable. Using disconnected defaults.");
            return defaults();
        }
    }

    void save(Settings config) throws IOException {
        Files.createDirectories(path.getParent());
        boolean posix = Files.getFileStore(path.getParent()).supportsFileAttributeView("posix");
        if (posix) {
            Files.setPosixFilePermissions(path.getParent(), PosixFilePermissions.fromString("rwx------"));
        }
        Path next = posix ? Files.createTempFile(path.getParent(), ".connections-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                : Files.createTempFile(path.getParent(), ".connections-", ".tmp");
        try {
            Files.writeString(next, JSON.toJson(config), StandardCharsets.UTF_8);
            Files.move(next, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(next);
        }
    }

    static CharacterBudget budget(Stage stage, boolean local, Profile profile) {
        return new CharacterBudget(ledger(stage, local), profile.monthlyLimit(), profile.spending());
    }

    static Path ledger(Stage stage, boolean local) {
        return FabricLoader.getInstance().getConfigDir().resolve("borya-cloud")
                .resolve(stage.name().toLowerCase(java.util.Locale.ROOT) + (local ? "-local" : "-cloud") + ".budget");
    }

    public static Settings defaults() {
        var stt = new Profile(Provider.GROQ_WHISPER, "https://api.groq.com/openai/v1/audio/transcriptions",
                "whisper-large-v3-turbo", "", "", 12, 20, 1800, false, "", true);
        var llm = new Profile(Provider.GROQ, "https://api.groq.com/openai/v1/chat/completions",
                "llama-3.3-70b-versatile", "", "", 12, 30, 1000, true, "", true);
        var tts = new Profile(Provider.ELEVENLABS, "https://api.elevenlabs.io",
                "eleven_multilingual_v2", "", "", 3, 20, 5000, false, "", true);
        return new Settings(Map.of(
                Stage.STT, new StageSettings(Mode.CLOUD, stt, new Profile(Provider.VOSK,
                        "http://127.0.0.1:5001/transcribe", "vosk", "", "ru", 6, 20, 1800, false, "", false)),
                Stage.LLM, new StageSettings(Mode.CLOUD, llm, new Profile(Provider.OLLAMA,
                        "http://127.0.0.1:11434/v1/chat/completions", "qwen2.5:3b", "", "", 12, 30, 1000, false, "", false)),
                Stage.TTS, new StageSettings(Mode.CLOUD, tts, new Profile(Provider.PIPER,
                        "http://127.0.0.1:5000/synthesize", "ru_RU-dmitri-medium", "en_US-joe-medium", "", 3, 20, 5000, false, "", false))));
    }
}
