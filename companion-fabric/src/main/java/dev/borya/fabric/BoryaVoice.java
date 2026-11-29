package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives.Status;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.ChatAddress;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.companion.voice.CharacterBudget;
import dev.borya.companion.voice.DialogueTiming;
import dev.borya.companion.voice.ElevenLabsTtsProvider;
import dev.borya.companion.voice.PiperTtsProvider;
import dev.borya.companion.voice.SpeechService;
import dev.borya.companion.voice.TtsProvider;
import dev.borya.companion.voice.TtsProvider.Voice;
import dev.borya.fabric.network.CompanionVoicePackets;
import dev.borya.fabric.network.CompanionDialoguePackets;
import dev.borya.fabric.network.CompanionDialoguePackets.Caption;
import dev.borya.fabric.network.CompanionDialoguePackets.Resolution;
import dev.borya.fabric.network.CompanionDialoguePackets.Thinking;
import dev.borya.fabric.network.CompanionVoicePackets.Audio;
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
import java.util.concurrent.TimeUnit;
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
    private static final boolean METRICS = Boolean.getBoolean("borya.voice.metrics");
    private static final long MEOW_PAUSE = Duration.ofSeconds(15).toNanos();
    private static final long TEXT_LIFETIME = Duration.ofSeconds(32).toNanos();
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
        final UUID turn;
        final ServerPlayerEntity player;
        final ServerWorld world;
        final Companion speaker;
        final UUID selection;
        final long acceptedAt;
        final Runnable discardText;
        final boolean synchronizedClient;
        CompletableFuture<SpeechService.Utterance> pending;
        long expiresAt;
        long speechDeadline;
        boolean textReady;

        Active(UUID turn, ServerPlayerEntity player, Companion speaker, UUID selection, long acceptedAt,
                Runnable discardText, boolean synchronizedClient) {
            this.turn = turn;
            this.player = player;
            world = player.getServerWorld();
            this.speaker = speaker;
            this.selection = selection;
            this.acceptedAt = acceptedAt;
            this.discardText = discardText;
            this.synchronizedClient = synchronizedClient;
            expiresAt = acceptedAt + TEXT_LIFETIME;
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
        PayloadTypeRegistry.playS2C().register(Thinking.ID, Thinking.CODEC);
        PayloadTypeRegistry.playS2C().register(Caption.ID, Caption.CODEC);
        PayloadTypeRegistry.playS2C().register(Resolution.ID, Resolution.CODEC);
        PayloadTypeRegistry.playS2C().register(Audio.ID, Audio.CODEC);
    }

    boolean cloudEnabled() {
        return cloudEnabled;
    }

    void accept(ServerPlayerEntity player, Companion companion, UUID turn, long now, Runnable discardText) {
        boolean supported = ServerPlayNetworking.canSend(player, Thinking.ID)
                && ServerPlayNetworking.canSend(player, Caption.ID)
                && ServerPlayNetworking.canSend(player, Resolution.ID)
                && ServerPlayNetworking.canSend(player, Audio.ID);
        playing.put(turn, new Active(turn, player, companion, selection(player.getUuid()), now, discardText, supported));
        if (supported) {
            String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
            ServerPlayNetworking.send(player, new Thinking(turn, companion.id(), modId, companion.name()));
        }
    }

    boolean current(MinecraftServer server, UUID turn) {
        var active = playing.get(turn);
        return active != null && valid(server, active);
    }

    void reply(MinecraftServer server, UUID turn, Language language, String addressed, String reply, boolean cloudAllowed) {
        var active = playing.get(turn);
        if (active == null || !valid(server, active)) {
            return;
        }
        var player = active.player;
        var companion = active.speaker;
        if (!active.synchronizedClient) {
            playing.remove(turn);
            String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
            player.sendMessage(CompanionDialoguePackets.caption(companion.name(), modId, reply), false);
            return;
        }
        var prefs = state.voice(companion.id());
        long now = System.nanoTime();
        String spoken = normalize(reply);
        boolean synthesize = enabled && prefs.speech() && prefs.volume() > 0 && !voices.isEmpty() && !spoken.isBlank();
        active.textReady = true;
        active.speechDeadline = now + DialogueTiming.VOICE_TIMEOUT_NS;
        active.expiresAt = active.speechDeadline + PLAYBACK_LIFETIME;
        ServerPlayNetworking.send(player, new Caption(turn, companion.id(), reply,
                synthesize ? DialogueTiming.remainingPauseMillis(active.acceptedAt, now) : 0, synthesize));
        if (METRICS) {
            LOGGER.info("Borya dialogue ready turn={} companion={} sinceAcceptedMs={} expectSpeech={}",
                    turn, companion.id(), TimeUnit.NANOSECONDS.toMillis(now - active.acceptedAt),
                    synthesize);
        }
        if (enabled && prefs.meow() && prefs.volume() > 0 && eligibleMeow(companion.id(), addressed, now)) {
            lastMeow.put(companion.id(), now);
            int variant = player.getRandom().nextInt(CompanionVoicePackets.MEOW_VARIANTS);
            ServerPlayNetworking.send(player, new Audio(turn, companion.id(), prefs.volume(),
                    variant, soundSource(server, player, companion), new byte[0]));
        }
        if (!synthesize) {
            return;
        }
        UUID listener = player.getUuid();
        var settings = new SpeechService.Settings(voices, prefs.volume() / 100d, 32);
        var future = speech.render(companion.id(), Optional.of(listener), language, spoken, settings, false, cloudAllowed);
        active.pending = future;
        future.whenComplete((utterance, failure) -> server.execute(() -> {
            if (playing.get(turn) != active || active.pending != future || !valid(server, active)) {
                return;
            }
            active.pending = null;
            if (System.nanoTime() - active.speechDeadline < 0 && failure == null
                    && utterance.privateListener().equals(Optional.of(listener)) && utterance.companionId().equals(companion.id())
                    && utterance.audio().isPresent()) {
                ServerPlayNetworking.send(player, new Audio(turn, companion.id(), prefs.volume(),
                        CompanionVoicePackets.SPEECH, soundSource(server, player, companion),
                        utterance.audio().orElseThrow().samples()));
            } else {
                resolve(active, true);
            }
        }));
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
        long now = System.nanoTime();
        var iterator = playing.values().iterator();
        while (iterator.hasNext()) {
            var active = iterator.next();
            if (!valid(server, active) || now - active.expiresAt >= 0) {
                iterator.remove();
                cancel(active, true);
            } else if (active.pending != null && now - active.speechDeadline >= 0) {
                stopSpeech(active);
            }
        }
        if (lastMeow.size() > BoryaWorldState.MAX_REGISTERED) {
            lastMeow.values().removeIf(played -> now - played >= MEOW_PAUSE);
        }
    }

    private boolean valid(MinecraftServer server, Active active) {
        UUID listener = active.player.getUuid();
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
        var iterator = playing.values().iterator();
        while (iterator.hasNext()) {
            var active = iterator.next();
            if (active.player.getUuid().equals(listener)) {
                iterator.remove();
                cancel(active, connected);
            }
        }
    }

    void cancelTurn(UUID turn) {
        var active = playing.remove(turn);
        if (active != null) {
            cancel(active, true);
        }
    }

    void cancelAudio(UUID listener) {
        for (var active : playing.values()) {
            if (active.textReady && active.player.getUuid().equals(listener)) {
                stopSpeech(active);
            }
        }
    }

    void changed(UUID companion) {
        for (var active : playing.values()) {
            if (active.textReady && active.speaker.id().equals(companion)) {
                stopSpeech(active);
            }
        }
    }

    private static void stopSpeech(Active active) {
        cancelSynthesis(active);
        resolve(active, true);
    }

    private static void cancelSynthesis(Active active) {
        var future = active.pending;
        active.pending = null;
        if (future != null) {
            future.cancel(true);
        }
    }

    private static void resolve(Active active, boolean fallback) {
        if (active.synchronizedClient && ServerPlayNetworking.canSend(active.player, Resolution.ID)) {
            ServerPlayNetworking.send(active.player, new Resolution(active.turn, active.speaker.id(), fallback));
        }
    }

    private static void cancel(Active active, boolean connected) {
        if (connected) {
            resolve(active, false);
        }
        cancelSynthesis(active);
        if (!active.textReady) {
            active.discardText.run();
        }
    }

    @Override
    public void close() {
        var active = List.copyOf(playing.values());
        playing.clear();
        active.forEach(turn -> cancel(turn, false));
        speech.close();
    }
}
