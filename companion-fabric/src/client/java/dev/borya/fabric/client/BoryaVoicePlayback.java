package dev.borya.fabric.client;

import dev.borya.companion.voice.CatVoice;
import dev.borya.companion.voice.DialogueTiming;
import dev.borya.companion.voice.DialogueTiming.Outcome;
import dev.borya.companion.voice.DialogueTiming.PlaybackGate;
import dev.borya.companion.voice.PcmAudio;
import dev.borya.fabric.network.CompanionDialoguePackets;
import dev.borya.fabric.network.CompanionDialoguePackets.Caption;
import dev.borya.fabric.network.CompanionDialoguePackets.Resolution;
import dev.borya.fabric.network.CompanionDialoguePackets.Thinking;
import dev.borya.fabric.network.CompanionVoicePackets;
import dev.borya.fabric.network.CompanionVoicePackets.Audio;
import dev.borya.fabric.network.CompanionVoicePackets.Source;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaVoicePlayback {
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaVoicePlayback.class);
    private static final int MAX_TURNS = 3;
    private static final int BUFFER_BYTES = 2_560;
    private static final int BLOCK_BYTES = 640;
    private static final AudioFormat MONO = new AudioFormat(CatVoice.SAMPLE_RATE, 16, 1, true, false);
    private static final AudioFormat STEREO = new AudioFormat(CatVoice.SAMPLE_RATE, 16, 2, true, false);
    private static final boolean METRICS = Boolean.getBoolean("borya.voice.metrics");

    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(MAX_TURNS * 2 - 1), Thread.ofPlatform().daemon().name("borya-audio").factory());
    private final Map<UUID, Turn> turns = new LinkedHashMap<>();
    private final byte[][] meows = new byte[CompanionVoicePackets.MEOW_VARIANTS][];
    private volatile float gameVolume;
    private volatile Listener listener;
    private volatile Connection connection;
    private ClientWorld world;

    private record Listener(double x, double y, double z, double yaw) {}

    private static final class Connection {
        final ClientPlayNetworkHandler handler;
        volatile boolean closed;

        Connection(ClientPlayNetworkHandler handler) {
            this.handler = handler;
        }
    }

    private static final class Turn {
        final Thinking request;
        final Text thinking;
        final Connection connection;
        final long receivedAt = System.nanoTime();
        volatile boolean live = true;
        volatile boolean stopAudio;
        Caption caption;
        PlaybackGate gate;
        long readyAt;
        long playAt;
        long audioAt;
        boolean shown;
        boolean meowReceived;
        boolean speechReceived;
        Audio prepared;

        Turn(Thinking request, Connection connection) {
            this.request = request;
            this.connection = connection;
            thinking = Text.translatable("chat.boryansk.thinking",
                    CompanionDialoguePackets.speakerLabel(request.name(), request.modId()));
        }

        void cancel() {
            live = false;
            if (gate != null) {
                gate.cancel();
            }
        }
    }

    static void register() {
        var audio = new BoryaVoicePlayback();
        ClientPlayNetworking.registerGlobalReceiver(Thinking.ID, (packet, context) -> audio.begin(context.client(), packet));
        ClientPlayNetworking.registerGlobalReceiver(Caption.ID, (packet, context) -> audio.caption(context.client(), packet));
        ClientPlayNetworking.registerGlobalReceiver(Resolution.ID, (packet, context) -> audio.resolve(context.client(), packet));
        ClientPlayNetworking.registerGlobalReceiver(Audio.ID, (packet, context) -> audio.enqueue(context.client(), packet));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> audio.disconnect(handler, client));
        ClientTickEvents.END_CLIENT_TICK.register(audio::tick);
        HudRenderCallback.EVENT.register((context, tickCounter) -> audio.render(MinecraftClient.getInstance(), context));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            audio.reset();
            audio.worker.shutdownNow();
        });
    }

    private void begin(MinecraftClient client, Thinking packet) {
        if (client.world == null) {
            return;
        }
        if (world != client.world) {
            reset();
            world = client.world;
            connection = new Connection(client.getNetworkHandler());
        }
        var current = connection;
        if (current != null && !current.closed && turns.size() < MAX_TURNS) {
            if (turns.putIfAbsent(packet.turn(), new Turn(packet, current)) == null && METRICS) {
                LOGGER.info("Borya dialogue thinking turn={} modId={}", packet.turn(), packet.modId());
            }
        }
    }

    private void disconnect(ClientPlayNetworkHandler handler, MinecraftClient client) {
        var closing = connection;
        if (closing == null || closing.handler != handler) {
            return;
        }
        closing.closed = true;
        client.execute(() -> {
            if (connection == closing) {
                reset();
            }
        });
    }

    private void caption(MinecraftClient client, Caption packet) {
        var turn = find(client, packet.turn(), packet.companion());
        if (turn == null || turn.caption != null) {
            return;
        }
        turn.caption = packet;
        turn.readyAt = System.nanoTime();
        turn.playAt = turn.readyAt + TimeUnit.MILLISECONDS.toNanos(packet.pauseMillis());
        turn.gate = new PlaybackGate(turn.readyAt);
        gameVolume = volume(client);
        if (!packet.awaitSpeech() || gameVolume <= 0) {
            fallback(client, turn, packet.awaitSpeech() ? "muted" : "text");
        }
    }

    private void resolve(MinecraftClient client, Resolution packet) {
        var turn = find(client, packet.turn(), packet.companion());
        if (turn == null) {
            return;
        }
        if (packet.fallback()) {
            turn.stopAudio = true;
            fallback(client, turn, "provider");
        } else {
            turns.remove(packet.turn());
            turn.cancel();
            if (METRICS && !turn.shown) {
                LOGGER.info("Borya dialogue cancelled turn={} modId={}", packet.turn(), turn.request.modId());
            }
        }
    }

    private Turn find(MinecraftClient client, UUID id, UUID companion) {
        var turn = turns.get(id);
        return turn != null && !turn.connection.closed && world == client.world && turn.request.companion().equals(companion)
                ? turn : null;
    }

    private void tick(MinecraftClient client) {
        if (world != client.world) {
            reset();
        }
        gameVolume = volume(client);
        var player = client.player;
        listener = player == null ? null : new Listener(player.getX(), player.getEyeY(), player.getZ(),
                Math.toRadians(player.getYaw()));
        advance(client);
    }

    private void render(MinecraftClient client, DrawContext context) {
        if (turns.isEmpty() || world != client.world) {
            return;
        }
        advance(client);
        if (client.options.hudHidden) {
            return;
        }
        int y = context.getScaledWindowHeight() / 2 + 15;
        int center = context.getScaledWindowWidth() / 2;
        for (var turn : turns.values()) {
            if (!turn.shown) {
                int half = client.textRenderer.getWidth(turn.thinking) / 2;
                context.fill(center - half - 3, y - 2, center + half + 4, y + 10, 0x80000000);
                context.drawCenteredTextWithShadow(client.textRenderer, turn.thinking, center, y, 0xFFE0E0E0);
                y += 14;
            }
        }
    }

    private void advance(MinecraftClient client) {
        long now = System.nanoTime();
        for (var turn : turns.values()) {
            if (turn.gate == null || turn.shown) {
                continue;
            }
            if (turn.gate.expire(now)) {
                show(client, turn, "timeout", 0);
            } else if (turn.gate.outcome() == Outcome.WAITING && gameVolume <= 0) {
                fallback(client, turn, "muted");
            } else if (turn.prepared != null && now - turn.playAt >= 0 && turn.gate.outcome() == Outcome.WAITING) {
                Audio packet = turn.prepared;
                turn.prepared = null;
                submit(client, turn, packet);
            }
        }
    }

    private static float volume(MinecraftClient client) {
        return client.options.getSoundVolume(SoundCategory.MASTER)
                * client.options.getSoundVolume(SoundCategory.NEUTRAL);
    }

    private void reset() {
        if (METRICS) {
            for (var turn : turns.values()) {
                if (!turn.shown) {
                    LOGGER.info("Borya dialogue cancelled turn={} companion={}", turn.request.turn(),
                            turn.request.companion());
                }
            }
        }
        turns.values().forEach(Turn::cancel);
        turns.clear();
        world = null;
        if (connection != null) {
            connection.closed = true;
            connection = null;
        }
        worker.getQueue().clear();
    }

    private void enqueue(MinecraftClient client, Audio packet) {
        var turn = find(client, packet.turn(), packet.companion());
        if (turn == null || turn.gate == null || gameVolume <= 0) {
            return;
        }
        if (packet.meow() == CompanionVoicePackets.SPEECH) {
            if (turn.stopAudio || turn.speechReceived || turn.gate.outcome() != Outcome.WAITING) {
                return;
            }
            turn.speechReceived = true;
            turn.audioAt = System.nanoTime();
            turn.prepared = packet;
            advance(client);
        } else if (!turn.meowReceived) {
            turn.meowReceived = true;
            submit(client, turn, packet);
        }
    }

    private void submit(MinecraftClient client, Turn turn, Audio packet) {
        try {
            worker.execute(() -> play(client, turn, packet));
        } catch (RejectedExecutionException error) {
            if (packet.meow() == CompanionVoicePackets.SPEECH) {
                fallback(client, turn, "queue");
            }
        }
    }

    private void fallback(MinecraftClient client, Turn turn, String reason) {
        if (turn.gate != null && turn.gate.fallback()) {
            turn.prepared = null;
            show(client, turn, reason, 0);
        }
    }

    private void show(MinecraftClient client, Turn turn, String reason, long startedAt) {
        if (world != client.world || turn.connection.closed || !turn.live || turn.shown || turn.caption == null) {
            return;
        }
        turn.shown = true;
        turn.prepared = null;
        if (!turn.caption.reply().isBlank()) {
            client.inGameHud.getChatHud().addMessage(CompanionDialoguePackets.caption(
                    turn.request.name(), turn.request.modId(), turn.caption.reply()));
        }
        if (METRICS) {
            long now = System.nanoTime();
            LOGGER.info("Borya dialogue caption turn={} modId={} reason={} sinceReadyMs={} captionLagMs={}",
                    turn.request.turn(), turn.request.modId(), reason, millis(now - turn.readyAt),
                    startedAt == 0 ? 0 : millis(now - startedAt));
        }
    }

    private boolean canPlay(Turn turn, boolean speech) {
        if (turn.connection.closed || !turn.live || speech && turn.stopAudio || gameVolume <= 0) {
            return false;
        }
        if (speech) {
            Outcome outcome = turn.gate.outcome();
            return outcome == Outcome.STARTED
                    || outcome == Outcome.WAITING && turn.gate.withinDeadline(System.nanoTime());
        }
        return true;
    }

    private void play(MinecraftClient client, Turn turn, Audio packet) {
        boolean speech = packet.meow() == CompanionVoicePackets.SPEECH;
        if (!canPlay(turn, speech)) {
            return;
        }
        long workerStarted = System.nanoTime();
        boolean reported = false;
        try {
            byte[] input = speech ? packet.pcm() : meow(packet.meow());
            var source = packet.source().orElse(null);
            int channels = source == null ? 1 : 2;
            var format = channels == 1 ? MONO : STEREO;
            try (var line = AudioSystem.getSourceDataLine(format)) {
                line.open(format, BUFFER_BYTES * channels);
                if (!canPlay(turn, speech)) {
                    return;
                }
                line.start();
                var block = new byte[BLOCK_BYTES * channels];
                int first = speech ? firstSpeechSample(input) : 0;
                int position = first;
                long drainUntil = 0;
                while (canPlay(turn, speech)) {
                    long now = System.nanoTime();
                    long playedFrames = line.getLongFramePosition();
                    if (!reported && playedFrames > 0) {
                        if (speech && !turn.gate.start(now)) {
                            break;
                        }
                        reported = true;
                        if (METRICS) {
                            LOGGER.info("Borya voice started turn={} modId={} meow={} sinceReadyMs={} sinceThinkingMs={} holdMs={} deviceMs={}",
                                    packet.turn(), turn.request.modId(), packet.meow(), millis(now - turn.readyAt),
                                    millis(now - turn.receivedAt), speech ? millis(Math.max(0, turn.playAt - turn.audioAt)) : 0,
                                    millis(now - workerStarted));
                        }
                        if (speech) {
                            client.execute(() -> show(client, turn, "speech", now));
                        }
                    }
                    if (position == input.length) {
                        if (playedFrames >= (position - first) / 2 || now - drainUntil >= 0) {
                            break;
                        }
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
                        continue;
                    }
                    int size = Math.min(BLOCK_BYTES, input.length - position);
                    if (line.available() < size * channels) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
                        continue;
                    }
                    float gain = gameVolume * packet.volume() / 100f;
                    mix(input, position, size, block, channels, source, listener, gain);
                    int written = line.write(block, 0, size * channels);
                    if (written <= 0) {
                        break;
                    }
                    position += written / channels;
                    drainUntil = now + TimeUnit.MILLISECONDS.toNanos(250);
                }
                line.stop();
                line.flush();
            }
        } catch (IOException | LineUnavailableException | IllegalArgumentException | SecurityException error) {
            LOGGER.debug("Borya voice playback unavailable.", error);
        } finally {
            if (speech && !reported) {
                String reason = turn.gate.withinDeadline(System.nanoTime()) ? "output" : "timeout";
                client.execute(() -> fallback(client, turn, reason));
            }
        }
    }

    private static int firstSpeechSample(byte[] pcm) {
        // Suppress a short lead-in so a running device clock corresponds to the beginning of speech.
        int limit = Math.min(pcm.length, CatVoice.SAMPLE_RATE * 2 / 5);
        for (int i = 0; i < limit; i += 2) {
            short sample = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            if (Math.abs(sample) >= 128) {
                return i;
            }
        }
        return 0;
    }

    private static long millis(long nanoseconds) {
        return TimeUnit.NANOSECONDS.toMillis(nanoseconds);
    }

    private static void mix(byte[] input, int position, int size, byte[] output, int channels,
            Source source, Listener listener, float gain) {
        double pan = 0;
        if (source != null && listener != null) {
            double dx = source.x() - listener.x();
            double dy = source.y() - listener.y();
            double dz = source.z() - listener.z();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            gain *= (float) Math.clamp(1 - (distance - 2) / 30, 0, 1);
            double horizontal = Math.hypot(dx, dz);
            if (horizontal > 0.01) {
                pan = Math.clamp((-dx * Math.cos(listener.yaw()) - dz * Math.sin(listener.yaw())) / horizontal, -1, 1);
            }
        }
        float left = (float) (gain * (1 - Math.max(0, pan) * 0.65));
        float right = (float) (gain * (1 + Math.min(0, pan) * 0.65));
        for (int i = 0; i < size; i += 2) {
            int index = position + i;
            int sample = (short) ((input[index] & 0xFF) | (input[index + 1] << 8));
            writeSample(output, i * channels, Math.round(sample * left));
            if (channels == 2) {
                writeSample(output, i * channels + 2, Math.round(sample * right));
            }
        }
    }

    private static void writeSample(byte[] output, int index, int sample) {
        output[index] = (byte) sample;
        output[index + 1] = (byte) (sample >> 8);
    }

    private byte[] meow(int variant) throws IOException {
        if (meows[variant] == null) {
            String resource = "/assets/boryansk/voice/meow" + variant + ".wav";
            try (var stream = BoryaVoicePlayback.class.getResourceAsStream(resource)) {
                if (stream == null) {
                    throw new IOException("Missing companion sound");
                }
                var clip = PcmAudio.decodeWave(stream.readNBytes(32_768));
                if (clip.sampleRate() != CatVoice.SAMPLE_RATE) {
                    throw new IOException("Unexpected companion sound format");
                }
                meows[variant] = clip.samples();
            }
        }
        return meows[variant];
    }
}
