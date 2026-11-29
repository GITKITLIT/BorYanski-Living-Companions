package dev.borya.companion.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.voice.DialogueTiming.Outcome;
import dev.borya.companion.voice.DialogueTiming.PlaybackGate;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

final class DialogueTimingTest {
    @Test
    void pauseCountsFromAcceptanceAndSlowTextAddsNoDelay() {
        long accepted = 1_000_000;
        assertEquals(800, DialogueTiming.remainingPauseMillis(accepted, accepted));
        assertEquals(550, DialogueTiming.remainingPauseMillis(accepted, accepted + TimeUnit.MILLISECONDS.toNanos(250)));
        assertEquals(0, DialogueTiming.remainingPauseMillis(accepted, accepted + TimeUnit.MILLISECONDS.toNanos(800)));
        assertEquals(0, DialogueTiming.remainingPauseMillis(accepted, accepted + TimeUnit.SECONDS.toNanos(2)));
    }

    @Test
    void timeoutStartsAtTextReadinessAndRejectsLateAudio() {
        long ready = TimeUnit.SECONDS.toNanos(4);
        var turn = new PlaybackGate(ready);
        long deadline = ready + DialogueTiming.VOICE_TIMEOUT_NS;
        assertFalse(turn.expire(deadline - 1));
        assertFalse(turn.start(deadline));
        assertTrue(turn.expire(deadline));
        assertFalse(turn.start(deadline + 1));
        assertFalse(turn.fallback());
        assertEquals(Outcome.TEXT_ONLY, turn.outcome());
    }

    @Test
    void deviceStartFailureAndCancellationResolveIndependently() {
        long ready = TimeUnit.SECONDS.toNanos(2);
        var first = new PlaybackGate(ready);
        var second = new PlaybackGate(ready);
        var cancelled = new PlaybackGate(ready);
        assertTrue(first.start(ready + DialogueTiming.VOICE_TIMEOUT_NS - 1));
        assertFalse(first.expire(ready + DialogueTiming.VOICE_TIMEOUT_NS));
        assertFalse(first.fallback());
        assertTrue(second.fallback());
        assertFalse(second.start(ready));
        cancelled.cancel();
        assertFalse(cancelled.start(ready));
        assertFalse(cancelled.fallback());
        assertEquals(Outcome.STARTED, first.outcome());
        assertEquals(Outcome.TEXT_ONLY, second.outcome());
        assertEquals(Outcome.CANCELLED, cancelled.outcome());
    }
}
