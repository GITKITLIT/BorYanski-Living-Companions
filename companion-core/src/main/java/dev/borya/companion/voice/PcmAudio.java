package dev.borya.companion.voice;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Bounded mono 16-bit little-endian samples for playback in the Minecraft client. */
public final class PcmAudio {
    public static final int MAX_WAVE_BYTES = 1_200_000;
    private static final int MAX_SECONDS = 12;
    private final int sampleRate;
    private final byte[] samples;

    public PcmAudio(int sampleRate, byte[] samples) {
        if (sampleRate < 8_000 || sampleRate > 48_000 || samples.length == 0 || (samples.length & 1) != 0
                || samples.length > sampleRate * Short.BYTES * MAX_SECONDS) {
            throw new IllegalArgumentException("Invalid PCM sample rate, alignment or duration");
        }
        this.sampleRate = sampleRate;
        this.samples = samples.clone();
    }

    public int sampleRate() {
        return sampleRate;
    }

    public int byteSize() {
        return samples.length;
    }

    public byte[] samples() {
        return samples.clone();
    }

    public static PcmAudio decodeWave(byte[] file) {
        if (file.length < 44 || file.length > MAX_WAVE_BYTES) {
            throw new IllegalArgumentException("Invalid WAV file size");
        }
        var wave = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        if (!fourCc(wave).equals("RIFF") || Integer.toUnsignedLong(wave.getInt()) + 8 != file.length
                || !fourCc(wave).equals("WAVE")) {
            throw new IllegalArgumentException("Expected a complete RIFF/WAVE file");
        }
        int sampleRate = 0;
        byte[] samples = null;
        while (wave.hasRemaining()) {
            if (wave.remaining() < 8) {
                throw new IllegalArgumentException("Truncated WAV chunk header");
            }
            String type = fourCc(wave);
            long length = Integer.toUnsignedLong(wave.getInt());
            long padded = length + (length & 1);
            if (padded > wave.remaining()) {
                throw new IllegalArgumentException("Truncated WAV chunk");
            }
            int end = wave.position() + (int) padded;
            if (type.equals("fmt ")) {
                if (sampleRate != 0 || length < 16 || wave.getShort() != 1 || wave.getShort() != 1) {
                    throw new IllegalArgumentException("Only mono PCM WAV is supported");
                }
                sampleRate = wave.getInt();
                int byteRate = wave.getInt();
                if (sampleRate < 8_000 || sampleRate > 48_000 || byteRate != sampleRate * Short.BYTES
                        || wave.getShort() != Short.BYTES || wave.getShort() != Short.SIZE) {
                    throw new IllegalArgumentException("WAV must use 16-bit PCM samples and a supported rate");
                }
            } else if (type.equals("data")) {
                if (samples != null) {
                    throw new IllegalArgumentException("WAV has multiple sample chunks");
                }
                samples = new byte[(int) length];
                wave.get(samples);
            }
            wave.position(end);
        }
        if (samples == null || sampleRate == 0) {
            throw new IllegalArgumentException("WAV format or samples missing");
        }
        return new PcmAudio(sampleRate, samples);
    }

    private static String fourCc(ByteBuffer wave) {
        var key = new byte[4];
        wave.get(key);
        return new String(key, StandardCharsets.US_ASCII);
    }
}
