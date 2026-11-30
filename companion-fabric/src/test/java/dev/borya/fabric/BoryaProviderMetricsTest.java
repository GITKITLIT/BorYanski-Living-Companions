package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.ai.AiProvider;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class BoryaProviderMetricsTest {
    @Test
    void observesRealProviderErrorsAndReportedTokensOnSeparateRoutes() throws Exception {
        var metrics = new BoryaProviderMetrics();
        assertNull(metrics.last(Stage.TTS, false));
        assertThrows(ProviderHttp.StatusException.class, () -> metrics.observe(Stage.TTS, false, () -> {
            throw new ProviderHttp.StatusException(429);
        }));
        var failure = metrics.last(Stage.TTS, false);
        assertEquals(BoryaProviderMetrics.Outcome.HTTP, failure.outcome());
        assertEquals(429, failure.status());
        assertTrue(failure.milliseconds() >= 0);
        assertNull(failure.tokens());
        assertNull(metrics.last(Stage.TTS, true));
        var tokens = new AiProvider.Usage(27, 13);
        metrics.dialogue(true, () -> new AiProvider.Reply("Test response", Optional.of(tokens)));
        assertEquals(tokens, metrics.last(Stage.LLM, true).tokens());
        metrics.limit(Stage.STT, false);
        assertEquals(-1, metrics.last(Stage.STT, false).milliseconds());
    }
}
