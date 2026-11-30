package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionRegistry.Selection;
import dev.borya.companion.net.ProviderJobs;
import dev.borya.companion.voice.SttProvider;
import dev.borya.fabric.network.CompanionPttPackets.AudioInput;
import dev.borya.fabric.network.CompanionPttPackets.Finish;
import dev.borya.fabric.network.CompanionPttPackets.State;
import dev.borya.fabric.network.CompanionPttPackets.Target;
import dev.borya.fabric.network.CompanionPttPackets.Transcript;
import dev.borya.fabric.network.CompanionPttPackets.TranscriptStatus;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;

final class BoryaPtt implements AutoCloseable {
    private static final long ATTEMPT_NANOS = Duration.ofSeconds(90).toNanos();
    private static final long COOLDOWN_NANOS = Duration.ofSeconds(2).toNanos();
    private static final int MAX_ATTEMPTS = 32;
    private final Map<UUID, Attempt> attempts = new HashMap<>();
    private final Map<UUID, Long> lastStart = new HashMap<>();
    private final ProviderJobs jobs = new ProviderJobs("borya-stt-", 2, 6);
    private List<BoryaApiProviders.Recognizer> providers = List.of();

    void configure(List<BoryaApiProviders.Recognizer> updated) {
        attempts.values().forEach(attempt -> {
            denied(attempt.player, attempt.request);
            attempt.close();
        });
        attempts.clear();
        providers = updated;
    }

    void start(ServerPlayerEntity player, UUID request, boolean consent) {
        if (!ServerPlayNetworking.canSend(player, State.ID) || !ServerPlayNetworking.canSend(player, Transcript.ID)) {
            return;
        }
        UUID actor = player.getUuid();
        long now = System.nanoTime();
        Long previous = lastStart.get(actor);
        if (previous != null && now - previous < COOLDOWN_NANOS || attempts.size() >= MAX_ATTEMPTS) {
            denied(player, request);
            return;
        }
        lastStart.put(actor, now);
        cancel(player, false);
        var permitted = providers.stream().filter(provider -> consent || !provider.cloud()).toList();
        if (permitted.isEmpty()) {
            ServerPlayNetworking.send(player, new Transcript(request,
                    providers.isEmpty() ? TranscriptStatus.UNAVAILABLE : TranscriptStatus.CONSENT_REQUIRED, ""));
            return;
        }
        var selection = selection(player).orElse(null);
        var companion = selection == null ? null : BoryaChat.ownedTarget(player, selection.companionId()).orElse(null);
        if (companion == null) {
            denied(player, request);
            return;
        }
        attempts.put(actor, new Attempt(player, request, selection, player.getServerWorld(), now, permitted));
        String modId = BoryaWorldState.get(player.getServer())
                .map(state -> BoryaCompanionIds.requireModId(state.registry(), companion.id()))
                .orElse("");
        ServerPlayNetworking.send(player,
                new State(request, Optional.of(new Target(companion.id(), modId, companion.name()))));
    }

    void audio(ServerPlayerEntity player, AudioInput packet) {
        var attempt = attempts.get(player.getUuid());
        if (attempt == null || !attempt.request.equals(packet.attempt()) || attempt.sealed) {
            return;
        }
        byte[] chunk = packet.samples();
        if (current(player, attempt).isEmpty() || attempt.size + chunk.length > SttProvider.MAX_CLIP_BYTES) {
            cancel(player, true);
            return;
        }
        System.arraycopy(chunk, 0, attempt.audio, attempt.size, chunk.length);
        attempt.size += chunk.length;
        if (packet.last()) {
            transcribe(player, attempt);
        }
    }

    private void transcribe(ServerPlayerEntity player, Attempt attempt) {
        attempt.sealed = true;
        byte[] clip = Arrays.copyOf(attempt.audio, attempt.size);
        Arrays.fill(attempt.audio, (byte) 0);
        var failure = new Transcript(attempt.request, TranscriptStatus.UNAVAILABLE, "");
        var future = jobs.submit(() -> {
            try {
                for (var provider : attempt.providers) {
                    try {
                        String transcript = provider.transcribe(clip);
                        return transcript.isBlank() ? new Transcript(attempt.request, TranscriptStatus.NO_SPEECH, "")
                                : new Transcript(attempt.request, TranscriptStatus.OK, transcript);
                    } catch (IOException | IllegalArgumentException ignored) {
                        // Another recognizer is used only when the stage explicitly enables fallback.
                    }
                }
                return failure;
            } finally {
                Arrays.fill(clip, (byte) 0);
            }
        }, failure, failure, Duration.ofSeconds(30));
        attempt.pending = future;
        MinecraftServer server = player.getServer();
        future.whenComplete((result, error) -> server.execute(() -> {
            if (attempts.get(player.getUuid()) != attempt || current(player, attempt).isEmpty()) {
                return;
            }
            var answer = error == null ? result : failure;
            attempt.review = answer.status() == TranscriptStatus.OK;
            if (!attempt.review) {
                attempts.remove(player.getUuid());
            }
            if (ServerPlayNetworking.canSend(player, Transcript.ID)) {
                ServerPlayNetworking.send(player, answer);
            }
        }));
    }

    Optional<Companion> finish(ServerPlayerEntity player, Finish packet) {
        var attempt = attempts.get(player.getUuid());
        if (attempt == null || !attempt.request.equals(packet.attempt())) {
            return Optional.empty();
        }
        attempts.remove(player.getUuid());
        attempt.close();
        if (packet.text().isBlank() || !attempt.review) {
            return Optional.empty();
        }
        var target = current(player, attempt);
        if (target.isEmpty()) {
            player.sendMessage(Text.translatable("ptt.boryansk.cancelled"), true);
        }
        return target;
    }

    void tick(MinecraftServer server) {
        attempts.entrySet().removeIf(entry -> {
            var attempt = entry.getValue();
            var player = server.getPlayerManager().getPlayer(entry.getKey());
            if (player != null && current(player, attempt).isPresent()) {
                return false;
            }
            attempt.close();
            if (player != null) {
                denied(player, attempt.request);
            }
            return true;
        });
    }

    void disconnect(ServerPlayerEntity player) {
        cancel(player, false);
        lastStart.remove(player.getUuid());
    }

    void cancel(ServerPlayerEntity player, boolean notify) {
        var attempt = attempts.remove(player.getUuid());
        if (attempt != null) {
            attempt.close();
            if (notify) {
                denied(player, attempt.request);
            }
        }
    }

    private static Optional<Companion> current(ServerPlayerEntity player, Attempt attempt) {
        if (player != attempt.player || player.getServerWorld() != attempt.world
                || System.nanoTime() - attempt.startedAt >= ATTEMPT_NANOS
                || selection(player).filter(attempt.selection::equals).isEmpty()) {
            return Optional.empty();
        }
        return BoryaChat.ownedTarget(player, attempt.selection.companionId());
    }

    private static Optional<Selection> selection(ServerPlayerEntity player) {
        return BoryaWorldState.get(player.getServer()).flatMap(state -> state.registry().selection(player.getUuid()));
    }

    private static void denied(ServerPlayerEntity player, UUID request) {
        if (ServerPlayNetworking.canSend(player, State.ID)) {
            ServerPlayNetworking.send(player, new State(request, Optional.empty()));
        }
    }

    @Override
    public void close() {
        attempts.values().forEach(Attempt::close);
        attempts.clear();
        jobs.close();
    }

    private static final class Attempt {
        final ServerPlayerEntity player;
        final UUID request;
        final Selection selection;
        final ServerWorld world;
        final long startedAt;
        final List<BoryaApiProviders.Recognizer> providers;
        final byte[] audio = new byte[SttProvider.MAX_CLIP_BYTES];
        int size;
        boolean sealed;
        boolean review;
        CompletableFuture<Transcript> pending;

        Attempt(ServerPlayerEntity player, UUID request, Selection selection, ServerWorld world, long startedAt,
                List<BoryaApiProviders.Recognizer> providers) {
            this.player = player;
            this.request = request;
            this.selection = selection;
            this.world = world;
            this.startedAt = startedAt;
            this.providers = providers;
        }

        void close() {
            if (pending != null) {
                pending.cancel(true);
            }
            Arrays.fill(audio, (byte) 0);
        }
    }
}
