package dev.borya.companion.voice;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Speech timing shared by the server and the listener. Time arguments use the caller's monotonic clock. */
public final class DialogueTiming {
    public static final int THINKING_MS = 800;
    public static final int VOICE_TIMEOUT_MS = 3_000;
    public static final long VOICE_TIMEOUT_NS = TimeUnit.MILLISECONDS.toNanos(VOICE_TIMEOUT_MS);

    private DialogueTiming() {}

    public static int remainingPauseMillis(long acceptedAt, long now) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(Math.max(0, now - acceptedAt));
        return (int) Math.max(0, THINKING_MS - elapsed);
    }

    public enum Outcome { WAITING, STARTED, TEXT_ONLY, CANCELLED }

    /** The audio worker and the client can resolve each caption only once. */
    public static final class PlaybackGate {
        private final long deadline;
        private final AtomicReference<Outcome> outcome = new AtomicReference<>(Outcome.WAITING);

        public PlaybackGate(long readyAt) {
            deadline = readyAt + VOICE_TIMEOUT_NS;
        }

        public Outcome outcome() {
            return outcome.get();
        }

        public boolean withinDeadline(long now) {
            return now - deadline < 0;
        }

        public boolean start(long now) {
            return withinDeadline(now) && outcome.compareAndSet(Outcome.WAITING, Outcome.STARTED);
        }

        public boolean expire(long now) {
            return now - deadline >= 0 && fallback();
        }

        public boolean fallback() {
            return outcome.compareAndSet(Outcome.WAITING, Outcome.TEXT_ONLY);
        }

        public void cancel() {
            outcome.set(Outcome.CANCELLED);
        }
    }
}
