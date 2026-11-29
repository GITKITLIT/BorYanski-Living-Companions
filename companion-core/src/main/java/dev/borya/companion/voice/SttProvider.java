package dev.borya.companion.voice;

import java.io.IOException;

/** Converts a finite, caller-owned clip of signed little-endian PCM16 into text. */
public interface SttProvider extends AutoCloseable {
    int SAMPLE_RATE = 16_000;
    int MAX_SECONDS = 8;
    int MAX_CLIP_BYTES = SAMPLE_RATE * 2 * MAX_SECONDS;
    int MAX_TEXT_LENGTH = 512;

    String transcribe(byte[] pcm) throws IOException, InterruptedException;

    @Override
    default void close() {}
}
