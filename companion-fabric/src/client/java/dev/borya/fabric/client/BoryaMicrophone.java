package dev.borya.fabric.client;

import dev.borya.companion.voice.SttProvider;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;

final class BoryaMicrophone {
    private static final AudioFormat FORMAT = new AudioFormat(SttProvider.SAMPLE_RATE, 16, 1, true, false);
    private static final long MAX_NANOS = Duration.ofSeconds(SttProvider.MAX_SECONDS).toNanos();
    static final long POLL_NANOS = Duration.ofMillis(8).toNanos();

    private BoryaMicrophone() {}

    static int capture(byte[] pcm, BooleanSupplier held, Runnable started) throws LineUnavailableException {
        if (!held.getAsBoolean()) {
            return 0;
        }
        try (var line = AudioSystem.getTargetDataLine(FORMAT)) {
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
                if (readable > 0) {
                    offset += line.read(pcm, offset, readable);
                } else {
                    LockSupport.parkNanos(POLL_NANOS);
                }
            }
            return offset;
        }
    }
}
