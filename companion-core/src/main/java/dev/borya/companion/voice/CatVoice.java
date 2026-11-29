package dev.borya.companion.voice;

/** Bounded mono speech for the game connection, with a light rising and falling inflection. */
public final class CatVoice {
    public static final int SAMPLE_RATE = 16_000;
    public static final int MAX_BYTES = SAMPLE_RATE * Short.BYTES * 8;

    private CatVoice() {}

    public static PcmAudio shape(PcmAudio original) {
        byte[] input = original.samples();
        int inputSamples = input.length / Short.BYTES;
        byte[] output = new byte[MAX_BYTES];
        int count = 0;
        double position = 0;
        double baseStep = original.sampleRate() / (double) SAMPLE_RATE;
        while (count < output.length / Short.BYTES && position < inputSamples) {
            double progress = position / inputSamples;
            double pitch = 1.06 + 0.065 * Math.sin((progress * 1.35 + 0.08) * Math.PI);
            double step = baseStep * pitch;
            double sum = 0;
            int taps = Math.max(1, (int) Math.ceil(step));
            for (int tap = 0; tap < taps; tap++) {
                double at = Math.min(inputSamples - 1, position + tap * step / taps);
                int left = (int) at;
                int right = Math.min(left + 1, inputSamples - 1);
                sum += sample(input, left) + (sample(input, right) - sample(input, left)) * (at - left);
            }
            int value = (int) Math.round(sum / taps);
            output[count * 2] = (byte) value;
            output[count * 2 + 1] = (byte) (value >> 8);
            position += step;
            count++;
        }
        int fade = Math.min(160, count / 2);
        for (int i = 0; i < fade; i++) {
            scaleSample(output, i, i, fade);
            scaleSample(output, count - 1 - i, i, fade);
        }
        return new PcmAudio(SAMPLE_RATE, java.util.Arrays.copyOf(output, count * Short.BYTES));
    }

    private static short sample(byte[] pcm, int index) {
        return (short) ((pcm[index * 2] & 0xFF) | (pcm[index * 2 + 1] << 8));
    }

    private static void scaleSample(byte[] pcm, int index, int step, int total) {
        int value = sample(pcm, index) * step / total;
        pcm[index * 2] = (byte) value;
        pcm[index * 2 + 1] = (byte) (value >> 8);
    }
}
