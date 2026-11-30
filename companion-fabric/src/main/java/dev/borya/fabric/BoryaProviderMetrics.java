package dev.borya.fabric;

import dev.borya.companion.ai.AiProvider;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.companion.voice.CharacterBudget;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

final class BoryaProviderMetrics {
    enum Outcome { OK, HTTP, TIMEOUT, PROVIDER_ERROR, IO_OR_RESPONSE, INVALID_RESPONSE, CANCELLED, LIMIT }

    record Observation(Outcome outcome, long milliseconds, int status, AiProvider.Issue issue,
                       AiProvider.Usage tokens) {}

    private record Slot(Stage stage, boolean local) {}

    private final ConcurrentHashMap<Slot, Observation> latest = new ConcurrentHashMap<>();

    Observation last(Stage stage, boolean local) {
        return latest.get(new Slot(stage, local));
    }

    <T> T observe(Stage stage, boolean local, Call<T> call) throws IOException, InterruptedException {
        long start = System.nanoTime();
        try {
            var value = call.perform();
            record(stage, local, Outcome.OK, start, 0, null, null);
            return value;
        } catch (ProviderHttp.StatusException denied) {
            record(stage, local, Outcome.HTTP, start, denied.status(), null, null);
            throw denied;
        } catch (HttpTimeoutException timeout) {
            record(stage, local, Outcome.TIMEOUT, start, 0, null, null);
            throw timeout;
        } catch (CharacterBudget.LimitException denied) {
            limit(stage, local);
            throw denied;
        } catch (IOException failure) {
            record(stage, local, Outcome.IO_OR_RESPONSE, start, 0, null, null);
            throw failure;
        } catch (RuntimeException invalid) {
            record(stage, local, Outcome.INVALID_RESPONSE, start, 0, null, null);
            throw invalid;
        } catch (InterruptedException cancelled) {
            record(stage, local, Outcome.CANCELLED, start, 0, null, null);
            throw cancelled;
        }
    }

    AiProvider.Reply dialogue(boolean local, Completion call) throws AiProvider.Failure, InterruptedException {
        long start = System.nanoTime();
        try {
            var reply = call.perform();
            record(Stage.LLM, local, Outcome.OK, start, 0, null, reply.usage().orElse(null));
            return reply;
        } catch (AiProvider.Failure failure) {
            record(Stage.LLM, local, Outcome.PROVIDER_ERROR, start, 0, failure.issue(), null);
            throw failure;
        } catch (InterruptedException cancelled) {
            record(Stage.LLM, local, Outcome.CANCELLED, start, 0, null, null);
            throw cancelled;
        }
    }

    void limit(Stage stage, boolean local) {
        latest.put(new Slot(stage, local), new Observation(Outcome.LIMIT, -1, 0, null, null));
    }

    private void record(Stage stage, boolean local, Outcome result, long start, int status, AiProvider.Issue issue,
            AiProvider.Usage tokens) {
        latest.put(new Slot(stage, local), new Observation(result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                status, issue, tokens));
    }

    @FunctionalInterface interface Call<T> { T perform() throws IOException, InterruptedException; }
    @FunctionalInterface interface Completion { AiProvider.Reply perform() throws AiProvider.Failure, InterruptedException; }
}
