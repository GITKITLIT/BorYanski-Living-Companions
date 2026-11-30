package dev.borya.fabric.client;

import dev.borya.companion.voice.SttProvider;
import java.time.Duration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.TargetDataLine;
import javax.sound.sampled.Mixer;
import net.fabricmc.loader.api.FabricLoader;

final class BoryaMicrophone {
    private static final AudioFormat FORMAT = new AudioFormat(SttProvider.SAMPLE_RATE, 16, 1, true, false);
    private static final long MAX_NANOS = Duration.ofSeconds(SttProvider.MAX_SECONDS).toNanos();
    static final long POLL_NANOS = Duration.ofMillis(8).toNanos();

    private static final DataLine.Info INPUT = new DataLine.Info(TargetDataLine.class, FORMAT);
    private static final Path DEVICE = FabricLoader.getInstance().getConfigDir().resolve("borya-microphone.txt");
    private static volatile String selection = loadSelection();

    private BoryaMicrophone() {}

    static List<Mixer.Info> devices() {
        return Arrays.stream(AudioSystem.getMixerInfo()).filter(info -> AudioSystem.getMixer(info).isLineSupported(INPUT))
                .toList();
    }

    static String selection() { return selection; }

    static String deviceId(Mixer.Info info) { return info.getName() + " · " + info.getVendor(); }

    static void select(String id) throws IOException {
        Files.createDirectories(DEVICE.getParent());
        Files.writeString(DEVICE, id);
        selection = id;
    }

    private static String loadSelection() {
        try {
            return Files.exists(DEVICE) && Files.size(DEVICE) < 1024 ? Files.readString(DEVICE).strip() : "";
        } catch (IOException failure) {
            return "";
        }
    }

    private static TargetDataLine line() throws LineUnavailableException {
        String requested = selection;
        if (requested.isEmpty()) {
            return AudioSystem.getTargetDataLine(FORMAT);
        }
        var device = devices().stream().filter(info -> deviceId(info).equals(requested)).findFirst()
                .orElseThrow(() -> new LineUnavailableException("Selected microphone is unavailable"));
        return AudioSystem.getTargetDataLine(FORMAT, device);
    }

    static int capture(byte[] pcm, BooleanSupplier held, Runnable started) throws LineUnavailableException {
        if (!held.getAsBoolean()) {
            return 0;
        }
        try (var line = line()) {
            line.open(FORMAT, 6400);
            if (!held.getAsBoolean()) {
                return 0;
            }
            line.start();
            long opened = System.nanoTime();
            started.run();
            int offset = 0;
            while (held.getAsBoolean() && System.nanoTime() - opened < MAX_NANOS && offset < pcm.length) {
                int readable = Math.min(pcm.length - offset, line.available()) & ~1;
                int read = readable > 0 ? line.read(pcm, offset, readable) : 0;
                if (read > 0) {
                    offset += read;
                } else {
                    LockSupport.parkNanos(POLL_NANOS);
                }
            }
            return offset;
        }
    }
}
