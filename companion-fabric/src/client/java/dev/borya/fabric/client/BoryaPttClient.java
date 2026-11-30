package dev.borya.fabric.client;

import dev.borya.companion.voice.SttProvider;
import dev.borya.fabric.network.CompanionPttPackets;
import dev.borya.fabric.network.CompanionPttPackets.AudioInput;
import dev.borya.fabric.network.CompanionPttPackets.Transcript;
import dev.borya.fabric.network.CompanionPttPackets.Finish;
import dev.borya.fabric.network.CompanionPttPackets.Start;
import dev.borya.fabric.network.CompanionPttPackets.State;
import dev.borya.fabric.network.CompanionPttPackets.Target;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import javax.sound.sampled.LineUnavailableException;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;

final class BoryaPttClient {
    private static final long START_TIMEOUT = Duration.ofSeconds(3).toNanos();
    private static final long OPEN_TIMEOUT = Duration.ofSeconds(2).toNanos();
    private static final long TRANSCRIPT_TIMEOUT = Duration.ofSeconds(35).toNanos();

    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), job -> {
                var thread = new Thread(job, "borya-stt");
                thread.setDaemon(true);
                return thread;
            });
    private Attempt active;
    private boolean keyWasDown;

    void tick(MinecraftClient client, KeyBinding key) {
        while (key.wasPressed()) {
            // Holding is sampled separately from key presses and OS auto-repeat.
        }
        boolean down = key.isPressed();
        boolean pressed = down && !keyWasDown;
        keyWasDown = down;
        var attempt = active;
        if (attempt == null) {
            if (pressed && client.currentScreen == null && usable(client)) {
                start(client);
            }
            return;
        }
        if (!current(client, attempt)) {
            clear(client, true);
        } else if (attempt.phase == Phase.ADDRESSING && (!down || expired(attempt.created, START_TIMEOUT))) {
            fail(client, attempt, down ? "unavailable" : null);
        } else if (attempt.phase == Phase.OPENING && expired(attempt.openRequested, OPEN_TIMEOUT)) {
            fail(client, attempt, "microphone_unavailable");
        } else if (attempt.sentAt != 0 && attempt.review == null && expired(attempt.sentAt, TRANSCRIPT_TIMEOUT)) {
            fail(client, attempt, "recognizer_unavailable");
        } else if (!down && attempt.input == Input.HELD && attempt.phase != Phase.ADDRESSING) {
            attempt.input = Input.RELEASED;
            if (attempt.phase != Phase.OPENING) {
                attempt.phase = Phase.RECOGNIZING;
            }
        }
    }

    private void start(MinecraftClient client) {
        if (!ClientPlayNetworking.canSend(Start.ID) || !ClientPlayNetworking.canSend(Finish.ID)
                || !ClientPlayNetworking.canSend(AudioInput.ID)) {
            notify(client, "unavailable");
            return;
        }
        active = new Attempt(client.getNetworkHandler(), client.world);
        ClientPlayNetworking.send(new Start(active.id));
    }

    void accept(MinecraftClient client, State state) {
        var attempt = active;
        if (attempt == null || !attempt.id.equals(state.attempt())) {
            return;
        }
        if (!current(client, attempt)) {
            clear(client, true);
        } else if (state.target().isEmpty()) {
            fail(client, attempt, attempt.phase == Phase.ADDRESSING ? "no_target" : "cancelled");
        } else if (attempt.phase == Phase.ADDRESSING && keyWasDown) {
            attempt.target = state.target().orElseThrow();
            attempt.phase = Phase.OPENING;
            attempt.openRequested = System.nanoTime();
            try {
                attempt.task = worker.submit(() -> capture(client, attempt));
            } catch (RejectedExecutionException failure) {
                fail(client, attempt, "unavailable");
            }
        }
    }

    private void capture(MinecraftClient client, Attempt attempt) {
        byte[] buffer = new byte[SttProvider.MAX_CLIP_BYTES];
        try {
            int length;
            try {
                length = BoryaMicrophone.capture(buffer, () -> attempt.input == Input.HELD,
                        () -> client.execute(() -> phase(attempt, Phase.RECORDING)));
            } catch (LineUnavailableException | IllegalArgumentException | SecurityException failure) {
                client.execute(() -> fail(client, attempt, "microphone_unavailable"));
                return;
            }
            if (attempt.input == Input.HELD) {
                client.execute(() -> phase(attempt, Phase.LIMIT));
            }
            while (attempt.input == Input.HELD) {
                LockSupport.parkNanos(BoryaMicrophone.POLL_NANOS);
            }
            if (attempt.input != Input.RELEASED) {
                return;
            }
            if (length == 0) {
                client.execute(() -> fail(client, attempt, "no_speech"));
                return;
            }
            byte[] audio = Arrays.copyOf(buffer, length);
            client.execute(() -> sendAudio(client, attempt, audio));
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private void sendAudio(MinecraftClient client, Attempt attempt, byte[] audio) {
        try {
            if (active != attempt || !current(client, attempt) || !ClientPlayNetworking.canSend(AudioInput.ID)) {
                return;
            }
            for (int offset = 0; offset < audio.length; offset += CompanionPttPackets.CHUNK_BYTES) {
                int end = Math.min(audio.length, offset + CompanionPttPackets.CHUNK_BYTES);
                ClientPlayNetworking.send(new AudioInput(attempt.id, Arrays.copyOfRange(audio, offset, end),
                        end == audio.length));
            }
            attempt.sentAt = System.nanoTime();
        } finally {
            Arrays.fill(audio, (byte) 0);
        }
    }

    void accept(MinecraftClient client, Transcript transcript) {
        var attempt = active;
        if (attempt == null || !attempt.id.equals(transcript.attempt())) {
            return;
        }
        switch (transcript.status()) {
            case OK -> {
                if (attempt.sentAt != 0 && attempt.review == null) {
                    recognized(client, attempt, transcript.text());
                }
            }
            case NO_SPEECH -> fail(client, attempt, "no_speech");
            case UNAVAILABLE -> fail(client, attempt, "recognizer_unavailable");
            case CONSENT_REQUIRED -> fail(client, attempt, "consent_required");
        }
    }

    private void phase(Attempt attempt, Phase next) {
        if (active == attempt) {
            attempt.phase = attempt.input == Input.HELD ? next : Phase.RECOGNIZING;
        }
    }

    private void recognized(MinecraftClient client, Attempt attempt, String text) {
        if (active != attempt || !current(client, attempt)) {
            return;
        }
        if (text.isEmpty()) {
            fail(client, attempt, "no_speech");
            return;
        }
        attempt.review = new BoryaPttReview(attempt.target, text, line -> submit(client, attempt, line),
                () -> fail(client, attempt, null));
        client.setScreen(attempt.review);
    }

    private void submit(MinecraftClient client, Attempt attempt, String line) {
        if (active != attempt || !current(client, attempt) || !ClientPlayNetworking.canSend(Finish.ID)) {
            fail(client, attempt, "cancelled");
            return;
        }
        ClientPlayNetworking.send(new Finish(attempt.id, line));
        clear(client, false);
    }

    private void clear(MinecraftClient client, boolean sendCancel) {
        var attempt = active;
        if (attempt == null) {
            return;
        }
        active = null;
        attempt.input = Input.CANCELLED;
        if (attempt.task != null) {
            attempt.task.cancel(true);
            worker.purge();
        }
        if (sendCancel && client.getNetworkHandler() == attempt.connection && ClientPlayNetworking.canSend(Finish.ID)) {
            ClientPlayNetworking.send(new Finish(attempt.id, ""));
        }
        if (attempt.review != null && client.currentScreen == attempt.review) {
            client.setScreen(null);
        }
    }

    void close(MinecraftClient client) {
        clear(client, false);
        worker.shutdownNow();
    }

    void disconnected(MinecraftClient client, ClientPlayNetworkHandler handler) {
        if (active != null && active.connection == handler) {
            clear(client, false);
        }
    }

    void render(MinecraftClient client, DrawContext context) {
        var attempt = active;
        if (attempt == null || attempt.target == null || attempt.review != null || !current(client, attempt)) {
            return;
        }
        var line = text(attempt.phase.key, displayTargetId(attempt.target));
        var font = client.textRenderer;
        int x = (context.getScaledWindowWidth() - font.getWidth(line)) / 2;
        int y = context.getScaledWindowHeight() - 76;
        context.fill(x - 8, y - 4, context.getScaledWindowWidth() - x + 4, y + 13, 0xE0201917);
        context.fill(x - 8, y - 4, x - 5, y + 13, attempt.phase == Phase.RECORDING ? 0xFFD95950 : 0xFFD0A963);
        context.drawTextWithShadow(font, line, x, y, 0xFFFFFFFF);
    }

    static Text text(String key, Object... args) {
        return Text.translatable("ptt.boryansk." + key, args);
    }

    static String displayTargetId(Target target) {
        return !target.modId().isBlank() ? target.modId() : target.name();
    }

    private static boolean usable(MinecraftClient client) {
        return client.player != null && client.world != null && client.getNetworkHandler() != null
                && client.isWindowFocused() && !client.options.hudHidden;
    }

    private static boolean current(MinecraftClient client, Attempt attempt) {
        return usable(client) && client.world == attempt.world && client.getNetworkHandler() == attempt.connection
                && client.currentScreen == attempt.review;
    }

    private void fail(MinecraftClient client, Attempt attempt, String message) {
        if (active == attempt) {
            clear(client, true);
            if (message != null) {
                notify(client, message);
            }
        }
    }

    private static void notify(MinecraftClient client, String message) {
        if (client.player != null) {
            client.player.sendMessage(text(message), true);
        }
    }

    private static boolean expired(long since, long limit) {
        return System.nanoTime() - since >= limit;
    }

    private enum Input { HELD, RELEASED, CANCELLED }

    private enum Phase {
        ADDRESSING("opening"), OPENING("opening"), RECORDING("recording"), LIMIT("limit"), RECOGNIZING("recognizing");

        private final String key;

        Phase(String key) { this.key = key; }
    }

    private static final class Attempt {
        final UUID id = UUID.randomUUID();
        final ClientPlayNetworkHandler connection;
        final ClientWorld world;
        final long created = System.nanoTime();
        volatile Input input = Input.HELD;
        long sentAt;
        Phase phase = Phase.ADDRESSING;
        long openRequested;
        Target target;
        Future<?> task;
        BoryaPttReview review;

        Attempt(ClientPlayNetworkHandler connection, ClientWorld world) {
            this.connection = connection;
            this.world = world;
        }
    }
}
