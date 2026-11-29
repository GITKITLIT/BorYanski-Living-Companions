package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives.Status;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.ChatAddress;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.companion.voice.CharacterBudget;
import dev.borya.companion.voice.ElevenLabsTtsProvider;
import dev.borya.companion.voice.PiperTtsProvider;
import dev.borya.companion.voice.SpeechService;
import dev.borya.companion.voice.TtsProvider;
import dev.borya.companion.voice.TtsProvider.Voice;
import dev.borya.fabric.network.CompanionVoicePackets;
import dev.borya.fabric.network.CompanionVoicePackets.Audio;
import dev.borya.fabric.network.CompanionVoicePackets.Session;
import dev.borya.fabric.network.CompanionVoicePackets.Source;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaVoice implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaVoice.class);
    private static final long MEOW_PAUSE = Duration.ofSeconds(15).toNanos();
    private static final long JOB_LIFETIME = Duration.ofSeconds(11).toNanos();
    private static final long PLAYBACK_LIFETIME = Duration.ofSeconds(9).toNanos();
    private static final Set<String> GREETINGS = Set.of("привет", "здравствуй", "здравствуйте", "hello", "hi", "hey");
    private final BoryaWorldState state;
    private final SpeechService speech;
    private final List<Voice> voices;
    private final boolean cloudEnabled;
    private final boolean enabled = !"false".equalsIgnoreCase(System.getenv("BORYA_VOICE_ENABLED"));
    private final Map<UUID, Active> playing = new HashMap<>();
    private final Map<UUID, Long> lastMeow = new HashMap<>();

    private static final class Active {
        final ServerPlayerEntity player;
        final ServerWorld world;
        final Companion speaker;
        final UUID selection;
        final UUID generation = UUID.randomUUID();
        CompletableFuture<SpeechService.Utterance> pending;
        long expiresAt;

        Active(ServerPlayerEntity player, Companion speaker, UUID selection, long expiresAt) {
            this.player = player;
            world = player.getServerWorld();
            this.speaker = speaker;
            this.selection = selection;
            this.expiresAt = expiresAt;
        }
    }

    BoryaVoice(BoryaWorldState state, ProviderHttp http) {
        this.state = state;
        var providers = new ArrayList<TtsProvider>();
        var preferred = new ArrayList<Voice>();
        String cloudKey = System.getenv("BORYA_TTS_ELEVEN_API_KEY");
        if (enabled && Boolean.parseBoolean(System.getenv("BORYA_TTS_ELEVEN_ENABLED"))
                && cloudKey != null && !cloudKey.isBlank()) {
            try {
                var budget = new CharacterBudget(FabricLoader.getInstance().getConfigDir().resolve("borya-tts-budget"),
                        Integer.parseInt(System.getenv().getOrDefault("BORYA_TTS_ELEVEN_CHAR_LIMIT", "0")));
                var provider = new ElevenLabsTtsProvider(http, cloudKey, budget);
                String voice = System.getenv().getOrDefault("BORYA_TTS_ELEVEN_VOICE", "");
                preferred.add(new Voice(provider.id(), voice, Language.RU, OptionalInt.empty(), 1));
                preferred.add(new Voice(provider.id(), voice, Language.EN, OptionalInt.empty(), 1));
                providers.add(provider);
            } catch (IllegalArgumentException invalidConfig) {
                preferred.clear();
                LOGGER.warn("ElevenLabs is disabled because Borya voice configuration is incomplete");
            }
        }
        cloudEnabled = !providers.isEmpty();
        if (enabled) {
            try {
                var piper = new PiperTtsProvider(http, "piper", URI.create(System.getenv().getOrDefault(
                        "BORYA_TTS_PIPER_ENDPOINT", "http://127.0.0.1:5000/synthesize")));
                var ru = new Voice(piper.id(), System.getenv().getOrDefault("BORYA_TTS_PIPER_RU", "ru_RU-dmitri-medium"),
                        Language.RU, OptionalInt.empty(), 1.07);
                var en = new Voice(piper.id(), System.getenv().getOrDefault("BORYA_TTS_PIPER_EN", "en_US-joe-medium"),
                        Language.EN, OptionalInt.empty(), 1.07);
                preferred.add(ru);
                preferred.add(en);
                providers.add(piper);
            } catch (IllegalArgumentException invalidConfig) {
                LOGGER.warn("Piper is disabled because Borya voice configuration is invalid");
            }
        }
        voices = List.copyOf(preferred);
        speech = new SpeechService(1, 3, providers);
    }

    static void register() {
        PayloadTypeRegistry.playS2C().register(Session.ID, Session.CODEC);
        PayloadTypeRegistry.playS2C().register(Audio.ID, Audio.CODEC);
    }

    boolean cloudEnabled() {
        return cloudEnabled;
    }

    void speak(ServerPlayerEntity player, Companion companion, UUID turn, Language language, String addressed,
            String reply, boolean cloudAllowed) {
        UUID listener = player.getUuid();
        if (!enabled || playing.containsKey(listener) || !ServerPlayNetworking.canSend(player, Audio.ID)
                || !ServerPlayNetworking.canSend(player, Session.ID)) {
            return;
        }
        var prefs = state.voice(companion.id());
        long now = System.nanoTime();
        boolean meow = prefs.meow() && prefs.volume() > 0 && eligibleMeow(companion.id(), addressed, now);
        String spoken = normalize(reply);
        boolean synthesize = prefs.speech() && prefs.volume() > 0 && !voices.isEmpty() && !spoken.isBlank();
        if (!meow && !synthesize) {
            return;
        }
        MinecraftServer server = player.getServer();
        var active = new Active(player, companion, selection(listener),
                now + (synthesize ? JOB_LIFETIME : PLAYBACK_LIFETIME));
        playing.put(listener, active);
        ServerPlayNetworking.send(player, new Session(active.generation));
        if (meow) {
            lastMeow.put(companion.id(), now);
            int variant = player.getRandom().nextInt(CompanionVoicePackets.MEOW_VARIANTS);
            ServerPlayNetworking.send(player, new Audio(active.generation, turn, companion.id(), prefs.volume(),
                    variant, soundSource(server, player, companion), new byte[0]));
        }
        if (synthesize) {
            var settings = new SpeechService.Settings(voices, prefs.volume() / 100d, 32);
            var future = speech.render(companion.id(), Optional.of(listener), language, spoken, settings, false, cloudAllowed);
            active.pending = future;
            future.whenComplete((utterance, failure) -> server.execute(() -> {
                if (playing.get(listener) != active || !valid(server, listener, active)) {
                    return;
                }
                active.pending = null;
                active.expiresAt = System.nanoTime() + PLAYBACK_LIFETIME;
                if (failure == null && utterance.privateListener().equals(Optional.of(listener))
                        && utterance.companionId().equals(companion.id())) {
                    utterance.audio().ifPresent(audio -> ServerPlayNetworking.send(player,
                            new Audio(active.generation, turn, companion.id(), prefs.volume(),
                                    CompanionVoicePackets.SPEECH, soundSource(server, player, companion), audio.samples())));
                }
            }));
        }
    }

    private static String normalize(String caption) {
        String text = caption.replaceAll("[\\p{Cc}]+", " ").strip();
        int limit = SpeechService.MAX_CAPTION;
        if (text.length() <= limit) {
            return text;
        }
        return text.substring(0, Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit);
    }

    private static Optional<Source> soundSource(MinecraftServer server, ServerPlayerEntity player, Companion companion) {
        return companion.entity().map(binding -> BoryaFabric.loadedBorya(server, binding))
                .filter(body -> body.getWorld() == player.getWorld() && body.squaredDistanceTo(player) <= 24 * 24)
                .map(body -> new Source(body.getX(), body.getEyeY(), body.getZ()));
    }

    private boolean eligibleMeow(UUID companion, String line, long now) {
        Long previous = lastMeow.get(companion);
        if (previous != null && now - previous < MEOW_PAUSE) {
            return false;
        }
        for (String word : ChatAddress.words(line)) {
            if (GREETINGS.contains(word)) {
                return java.util.concurrent.ThreadLocalRandom.current().nextInt(5) == 0;
            }
        }
        return false;
    }

    void tick(MinecraftServer server) {
        var iterator = playing.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var active = entry.getValue();
            if (!valid(server, entry.getKey(), active) || System.nanoTime() - active.expiresAt >= 0) {
                iterator.remove();
                cancel(active, true);
            }
        }
        if (lastMeow.size() > BoryaWorldState.MAX_REGISTERED) {
            long now = System.nanoTime();
            lastMeow.values().removeIf(played -> now - played >= MEOW_PAUSE);
        }
    }

    private boolean valid(MinecraftServer server, UUID listener, Active active) {
        return server.getPlayerManager().getPlayer(listener) == active.player && active.player.getServerWorld() == active.world
                && java.util.Objects.equals(active.selection, selection(listener))
                && state.registry().find(active.speaker.id()).filter(current -> current.lives().status() == Status.ALIVE
                        && current.skills().ownerId().equals(active.speaker.skills().ownerId())
                        && current.entity().equals(active.speaker.entity())).isPresent();
    }

    private UUID selection(UUID listener) {
        return state.registry().selected(listener).map(card -> card.companionId()).orElse(null);
    }

    void cancel(UUID listener, boolean connected) {
        var active = playing.remove(listener);
        if (active != null) {
            cancel(active, connected);
        }
    }

    void changed(UUID companion) {
        var iterator = playing.values().iterator();
        while (iterator.hasNext()) {
            var active = iterator.next();
            if (active.speaker.id().equals(companion)) {
                iterator.remove();
                cancel(active, true);
            }
        }
    }

    private static void cancel(Active active, boolean connected) {
        if (active.pending != null) {
            active.pending.cancel(true);
        }
        if (connected && ServerPlayNetworking.canSend(active.player, Session.ID)) {
            ServerPlayNetworking.send(active.player, new Session(UUID.randomUUID()));
        }
    }

    @Override
    public void close() {
        playing.values().forEach(active -> cancel(active, false));
        playing.clear();
        speech.close();
    }
}
