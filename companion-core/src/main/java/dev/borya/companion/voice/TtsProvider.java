package dev.borya.companion.voice;

import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.AiProvider.Scope;
import java.io.IOException;
import java.util.Objects;
import java.util.OptionalInt;

public interface TtsProvider {
    String id();

    Scope scope();

    PcmAudio synthesize(Voice voice, String text) throws IOException, InterruptedException;

    /** A choice from the server's permitted voice catalog. */
    record Voice(String providerId, String model, Language language, OptionalInt speaker, double speed) {
        public Voice {
            Objects.requireNonNull(language, "language");
            Objects.requireNonNull(speaker, "speaker");
            if (!providerId.matches("[a-z0-9_-]{1,48}") || !model.matches("[A-Za-z0-9_-]{1,64}")
                    || (speaker.isPresent() && speaker.getAsInt() < 0) || !Double.isFinite(speed)
                    || speed < 0.5 || speed > 2.0) {
                throw new IllegalArgumentException("Invalid voice model, speaker or speed");
            }
        }
    }
}
