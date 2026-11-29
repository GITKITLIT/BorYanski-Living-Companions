package dev.borya.fabric.client;

import dev.borya.companion.voice.CatVoice;
import dev.borya.companion.voice.PcmAudio;
import dev.borya.fabric.network.CompanionVoicePackets;
import dev.borya.fabric.network.CompanionVoicePackets.Audio;
import dev.borya.fabric.network.CompanionVoicePackets.Session;
import dev.borya.fabric.network.CompanionVoicePackets.Source;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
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
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.sound.SoundCategory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaVoicePlayback {
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaVoicePlayback.class);
    private static final int BUFFER_BYTES = 2_560;
    private static final int BLOCK_BYTES = 640;
    private static final AudioFormat MONO = new AudioFormat(CatVoice.SAMPLE_RATE, 16, 1, true, false);
    private static final AudioFormat STEREO = new AudioFormat(CatVoice.SAMPLE_RATE, 16, 2, true, false);
    private static final boolean METRICS = Boolean.getBoolean("borya.voice.metrics");
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), Thread.ofPlatform().daemon().name("borya-audio").factory(),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final byte[][] meows = new byte[CompanionVoicePackets.MEOW_VARIANTS][];
    private volatile UUID generation;
    private volatile float gameVolume;
    private volatile Listener listener;
    private ClientWorld world;
    private UUID speechTurn;
    private UUID meowTurn;
    private long receivedAt;

    private record Listener(double x, double y, double z, double yaw) {}

    static void register() {
        var audio = new BoryaVoicePlayback();
        ClientPlayNetworking.registerGlobalReceiver(Session.ID, (packet, context) ->
                audio.begin(context.client(), packet.generation()));
        ClientPlayNetworking.registerGlobalReceiver(Audio.ID, (packet, context) ->
                audio.enqueue(context.client(), packet));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> audio.reset());
        ClientTickEvents.END_CLIENT_TICK.register(audio::tick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            audio.reset();
            audio.worker.shutdownNow();
        });
    }

    private void begin(MinecraftClient client, UUID next) {
        reset();
        world = client.world;
        gameVolume = volume(client);
        receivedAt = System.nanoTime();
        generation = next;
    }

    private void tick(MinecraftClient client) {
        if (world != client.world) {
            reset();
        }
        gameVolume = volume(client);
        var player = client.player;
        listener = player == null ? null : new Listener(player.getX(), player.getEyeY(), player.getZ(),
                Math.toRadians(player.getYaw()));
    }

    private static float volume(MinecraftClient client) {
        return client.options.getSoundVolume(SoundCategory.MASTER)
                * client.options.getSoundVolume(SoundCategory.NEUTRAL);
    }

    private void reset() {
        generation = null;
        world = null;
        speechTurn = null;
        meowTurn = null;
        worker.getQueue().clear();
    }

    private void enqueue(MinecraftClient client, Audio packet) {
        if (client.world == null || world != client.world || !packet.generation().equals(generation)
                || gameVolume <= 0) {
            return;
        }
        if (packet.meow() == CompanionVoicePackets.SPEECH) {
            if (packet.turn().equals(speechTurn)) {
                return;
            }
            speechTurn = packet.turn();
        } else {
            if (packet.turn().equals(meowTurn)) {
                return;
            }
            meowTurn = packet.turn();
        }
        long captionTime = receivedAt;
        worker.execute(() -> play(packet, captionTime));
    }

    private void play(Audio packet, long captionTime) {
        UUID expected = packet.generation();
        if (!expected.equals(generation) || gameVolume <= 0) {
            return;
        }
        try {
            byte[] input = packet.meow() == CompanionVoicePackets.SPEECH ? packet.pcm() : meow(packet.meow());
            var source = packet.source().orElse(null);
            int channels = source == null ? 1 : 2;
            var format = channels == 1 ? MONO : STEREO;
            try (var line = AudioSystem.getSourceDataLine(format)) {
                line.open(format, BUFFER_BYTES * channels);
                if (!expected.equals(generation)) {
                    return;
                }
                line.start();
                var block = new byte[BLOCK_BYTES * channels];
                boolean reported = false;
                int position = 0;
                while (position < input.length && expected.equals(generation) && gameVolume > 0) {
                    int size = Math.min(BLOCK_BYTES, input.length - position);
                    float gain = gameVolume * packet.volume() / 100f;
                    mix(input, position, size, block, channels, source, listener, gain);
                    int written = line.write(block, 0, size * channels);
                    if (written <= 0) {
                        break;
                    }
                    position += written / channels;
                    if (METRICS && !reported && line.isActive()) {
                        reported = true;
                        LOGGER.info("Borya voice active turn={} companion={} meow={} sinceCaptionMs={}",
                                packet.turn(), packet.companion(), packet.meow(),
                                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - captionTime));
                    }
                }
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250);
                while (expected.equals(generation) && gameVolume > 0
                        && line.getLongFramePosition() < position / 2 && System.nanoTime() - deadline < 0) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
                }
                line.flush();
            }
        } catch (IOException | LineUnavailableException | IllegalArgumentException error) {
            LOGGER.debug("Borya voice playback unavailable. Chat captions remain visible.");
        }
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
