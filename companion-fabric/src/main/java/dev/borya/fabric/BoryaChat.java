package dev.borya.fabric;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.borya.companion.Companion;
import dev.borya.companion.CompanionCard;
import dev.borya.companion.CompanionIds;
import dev.borya.companion.CompanionLives.Status;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.AiRouter;
import dev.borya.companion.ai.ChatAddress;
import dev.borya.companion.ai.CompanionDialogue;
import dev.borya.companion.ai.CompanionDialogue.Conversation;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.fabric.network.CompanionCloudConsent;
import dev.borya.fabric.network.CompanionVoiceSettingsPackets;
import dev.borya.fabric.network.CompanionPttPackets.AudioInput;
import dev.borya.fabric.network.CompanionPttPackets.Transcript;
import dev.borya.fabric.network.CompanionPttPackets.Finish;
import dev.borya.fabric.network.CompanionPttPackets.Start;
import dev.borya.fabric.network.CompanionPttPackets.State;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

final class BoryaChat implements AutoCloseable {
    private static final Map<MinecraftServer, BoryaChat> SERVERS = new HashMap<>();
    private static final int RANGE = 32;
    private static final int MAX_ANSWERS = 3;
    private static final int MAX_MESSAGE = 512;
    private static final long COOLDOWN = Duration.ofSeconds(2).toNanos();

    private final ProviderHttp http = new ProviderHttp();
    private final AiRouter router = new AiRouter(4, 24, List.of());
    private final CompanionDialogue dialogue;
    private final BoryaVoice voice;
    private final BoryaPtt ptt = new BoryaPtt();
    private final Set<UUID> voiceCloudConsent = new HashSet<>();
    private final Set<UUID> sttCloudConsent = new HashSet<>();
    private final Set<UUID> cloudConsent = new HashSet<>();
    private final Map<UUID, Long> lastRequest = new HashMap<>();

    private final BoryaCloudConfig config = new BoryaCloudConfig();
    private BoryaCloudConfig.Settings settings;
    private BoryaProviderMetrics metrics;
    private long configurationRevision = java.util.concurrent.ThreadLocalRandom.current().nextLong();

    long configurationRevision() { return configurationRevision; }

    private final BoryaCloudAdminSocket administration;

    private BoryaChat(MinecraftServer server, BoryaWorldState state) {
        voice = new BoryaVoice(state, http);
        dialogue = new CompanionDialogue(state::registry, router, Map.of());
        apply(config.load());
        administration = server.isDedicated() ? BoryaCloudAdminSocket.start(System.getenv("BORYA_CLOUD_ADMIN_SOCKET"),
                request -> BoryaCloudAdministration.dispatch(server, this, request)) : null;
    }

    private void apply(BoryaCloudConfig.Settings updated) {
        settings = updated;
        metrics = new BoryaProviderMetrics();
        router.configure(BoryaApiProviders.dialogue(http, updated.stages().get(BoryaCloudConfig.Stage.LLM), metrics));
        ptt.configure(BoryaApiProviders.recognition(http, updated.stages().get(BoryaCloudConfig.Stage.STT), metrics));
        voice.configure(updated.stages().get(BoryaCloudConfig.Stage.TTS), metrics);
    }

    static void register() {
        BoryaVoice.register();
        PayloadTypeRegistry.playC2S().register(CompanionVoiceSettingsPackets.Request.ID,
                CompanionVoiceSettingsPackets.Request.CODEC);
        PayloadTypeRegistry.playS2C().register(CompanionVoiceSettingsPackets.Reply.ID,
                CompanionVoiceSettingsPackets.Reply.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(CompanionVoiceSettingsPackets.Request.ID,
                (packet, context) -> voiceSettings(context.player(), packet));
        PayloadTypeRegistry.playC2S().register(CompanionCloudConsent.ID, CompanionCloudConsent.CODEC);
        PayloadTypeRegistry.playS2C().register(CompanionCloudConsent.ID, CompanionCloudConsent.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(CompanionCloudConsent.ID, (packet, context) -> {
            var service = SERVERS.get(context.server());
            if (service != null) {
                service.updateConsent(context.player(), packet.mask());
            }
        });
        PayloadTypeRegistry.playC2S().register(Start.ID, Start.CODEC);
        PayloadTypeRegistry.playS2C().register(State.ID, State.CODEC);
        PayloadTypeRegistry.playC2S().register(Finish.ID, Finish.CODEC);
        PayloadTypeRegistry.playC2S().register(AudioInput.ID, AudioInput.CODEC);
        PayloadTypeRegistry.playS2C().register(Transcript.ID, Transcript.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(AudioInput.ID, (packet, context) -> {
            var service = SERVERS.get(context.server());
            if (service != null) {
                service.ptt.audio(context.player(), packet);
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(Start.ID, (packet, context) -> {
            var service = SERVERS.get(context.server());
            if (service != null) {
                service.ptt.start(context.player(), packet.attempt(),
                        service.sttCloudConsent.contains(context.player().getUuid()));
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(Finish.ID, (packet, context) -> {
            var service = SERVERS.get(context.server());
            var player = context.player();
            if (service != null) {
                service.ptt.finish(player, packet).ifPresent(target -> service.talkTo(player, target, packet.text(), true));
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            var service = SERVERS.get(server);
            if (service != null) {
                service.voice.tick(server);
                service.ptt.tick(server);
            }
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server -> BoryaWorldState.get(server)
                .ifPresent(state -> SERVERS.put(server, new BoryaChat(server, state))));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            var service = SERVERS.remove(server);
            if (service != null) {
                service.close();
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            var service = SERVERS.get(server);
            if (service != null) {
                var id = handler.player.getUuid();
                service.sttCloudConsent.remove(id);
                service.cloudConsent.remove(id);
                service.voiceCloudConsent.remove(id);
                service.voice.cancel(id, false);
                service.dialogue.cancel(id);
                service.lastRequest.remove(id);
                service.ptt.disconnect(handler.player);
            }
        });
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> {
            var service = SERVERS.get(player.getServer());
            if (service != null) {
                service.voice.cancel(player.getUuid(), true);
                service.dialogue.cancel(player.getUuid());
                service.ptt.cancel(player, true);
            }
        });
        ServerMessageEvents.CHAT_MESSAGE.register((message, player, params) -> {
            var service = SERVERS.get(player.getServer());
            if (service != null) {
                service.onChat(player, message.getSignedContent());
            }
        });
    }

    private static void voiceSettings(ServerPlayerEntity player, CompanionVoiceSettingsPackets.Request packet) {
        if (!ServerPlayNetworking.canSend(player, CompanionVoiceSettingsPackets.Reply.ID)) {
            return;
        }
        var server = player.getServer();
        var actor = player.getUuid();
        var state = BoryaWorldState.get(server).orElse(null);
        var target = state == null ? null : state.registry().selection(actor)
                .flatMap(selection -> ownedTarget(player, selection.companionId())).orElse(null);
        if (target == null) {
            ServerPlayNetworking.send(player, new CompanionVoiceSettingsPackets.Reply(Optional.empty(), "", "", false));
            return;
        }
        var change = packet.update().orElse(null);
        var id = target.id();
        boolean saved = false;
        if (change != null && id.equals(change.companion())) {
            var settings = new BoryaVoiceSettings(change.speech(), change.meow(), change.volume());
            saved = state.setVoice(actor, id, settings);
            if (saved) {
                voiceChanged(server, id);
            }
        }
        var actual = state.voice(id);
        var values = new CompanionVoiceSettingsPackets.Values(id, actual.speech(), actual.meow(), actual.volume());
        ServerPlayNetworking.send(player, new CompanionVoiceSettingsPackets.Reply(Optional.of(values), target.name(),
                BoryaCompanionIds.requireModId(state.registry(), id), saved));
    }

    private void updateConsent(ServerPlayerEntity player, int mask) {
        if (mask < CompanionCloudConsent.READ || mask > 7) {
            return;
        }
        var id = player.getUuid();
        if (mask != CompanionCloudConsent.READ) {
            if ((mask & CompanionCloudConsent.STT) != 0) {
                sttCloudConsent.add(id);
            } else if (sttCloudConsent.remove(id)) {
                ptt.cancel(player, true);
            }
            if ((mask & CompanionCloudConsent.LLM) != 0) {
                cloudConsent.add(id);
            } else if (cloudConsent.remove(id)) {
                dialogue.cancel(id);
                voice.cancel(id, true);
            }
            if ((mask & CompanionCloudConsent.TTS) != 0) {
                voiceCloudConsent.add(id);
            } else if (voiceCloudConsent.remove(id)) {
                voice.cancelAudio(id);
            }
        }
        if (ServerPlayNetworking.canSend(player, CompanionCloudConsent.ID)) {
            int actual = (sttCloudConsent.contains(id) ? CompanionCloudConsent.STT : 0)
                    | (cloudConsent.contains(id) ? CompanionCloudConsent.LLM : 0)
                    | (voiceCloudConsent.contains(id) ? CompanionCloudConsent.TTS : 0);
            ServerPlayNetworking.send(player, new CompanionCloudConsent(actual));
        }
    }

    static BoryaChat integratedHost(MinecraftServer server, UUID actor) {
        if (!server.isOnThread() || server.isDedicated()) {
            return null;
        }
        var player = server.getPlayerManager().getPlayer(actor);
        return player != null && server.isHost(player.getGameProfile()) ? SERVERS.get(server) : null;
    }

    BoryaCloudConfig.Settings publicSettings() {
        return settings.publicView();
    }

    BoryaProviderMetrics.Observation lastProviderCall(BoryaCloudConfig.Stage stage, boolean local) {
        return metrics.last(stage, local);
    }

    BoryaCloudConfig.Profile savedProfile(BoryaCloudConfig.Stage stage, boolean local) {
        var current = settings.stages().get(stage);
        return local ? current.local() : current.cloud();
    }

    void saveSettings(BoryaCloudConfig.Settings expected, BoryaCloudConfig.Settings draft,
            BoryaCloudConfig.Stage editedStage, boolean local, boolean clearKey, String newKey) throws java.io.IOException {
        if (!publicSettings().equals(expected)) {
            throw new IllegalStateException("Stale API settings");
        }
        var merged = new java.util.EnumMap<BoryaCloudConfig.Stage, BoryaCloudConfig.StageSettings>(
                BoryaCloudConfig.Stage.class);
        draft.stages().forEach((stage, entry) -> merged.put(stage, new BoryaCloudConfig.StageSettings(entry.mode(),
                preserveKey(stage, false, entry.cloud(), editedStage, local, clearKey, newKey),
                preserveKey(stage, true, entry.local(), editedStage, local, clearKey, newKey))));
        var next = new BoryaCloudConfig.Settings(merged);
        config.save(next);
        apply(next);
        configurationRevision++;
    }

    private BoryaCloudConfig.Profile preserveKey(BoryaCloudConfig.Stage stage, boolean local,
            BoryaCloudConfig.Profile profile, BoryaCloudConfig.Stage editedStage, boolean editedLocal,
            boolean clearKey, String newKey) {
        if (stage == editedStage && local == editedLocal && (clearKey || !newKey.isEmpty())) {
            return profile.withSecret(clearKey ? "" : newKey);
        }
        var old = savedProfile(stage, local);
        return old.provider() == profile.provider() && old.endpoint().equals(profile.endpoint())
                ? profile.withSecret(old.secret()) : profile;
    }

    private final dev.borya.companion.net.ProviderJobs adminJobs =
            new dev.borya.companion.net.ProviderJobs("borya-api-admin", 1, 2);
    private final BoryaApiProviders.CallLimit adminRate = new BoryaApiProviders.CallLimit(12);

    <T> CompletableFuture<T> adminJob(BoryaCloudConfig.Profile profile, BoryaCloudAdministration.NetworkCall<T> call) {
        if (!adminRate.accept()) {
            return CompletableFuture.failedFuture(new IllegalStateException("API diagnostics rate limit"));
        }
        return adminJobs.submit(() -> call.execute(http), null, null, profile.timeout().plusSeconds(1))
                .thenApply(java.util.Objects::requireNonNull);
    }

    private void onChat(ServerPlayerEntity player, String line) {
        if (!valid(line)) {
            return;
        }
        var state = BoryaWorldState.get(player.getServer()).orElse(null);
        if (state == null) {
            return;
        }
        String[] words = ChatAddress.words(line);
        if (words.length == 0) {
            return;
        }
        var matches = player.getServerWorld().getOtherEntities(player, player.getBoundingBox().expand(RANGE),
                        entity -> BoryaFabric.isBorya(entity) && entity.isAlive()
                                && entity.squaredDistanceTo(player) <= RANGE * RANGE)
                .stream().flatMap(body -> state.registry().findByEntity(body.getUuid()).stream())
                .filter(companion -> companion.lives().status() == Status.ALIVE)
                .map(companion -> new Candidate(companion, mentionScore(words, companion,
                        BoryaCompanionIds.requireModId(state.registry(), companion.id()))))
                .filter(candidate -> candidate.score() >= 0)
                .sorted(Comparator.comparingInt(Candidate::score).thenComparing(candidate -> candidate.companion().id()))
                .toList();
        if (matches.isEmpty()) {
            return;
        }
        int best = matches.getFirst().score();
        var targets = matches.stream().filter(candidate -> best > 1 || candidate.score() == best)
                .limit(MAX_ANSWERS).map(Candidate::companion).toList();
        start(player, targets, line, true, true);
    }

    private static int mentionScore(String[] words, Companion companion, String modId) {
        if (ChatAddress.score(words, modId) == 0) {
            return 0;
        }
        int score = ChatAddress.score(words, companion.name());
        return score < 0 ? -1 : score + 1;
    }

    private boolean start(ServerPlayerEntity player, List<Companion> targets, String line, boolean nearby,
            boolean allowCloud) {
        UUID playerId = player.getUuid();
        long now = System.nanoTime();
        Long previous = lastRequest.get(playerId);
        if (previous != null && now - previous < COOLDOWN) {
            if (!nearby) {
                tell(player, "cooldown");
            }
            return false;
        }
        lastRequest.put(playerId, now);
        voice.cancel(playerId, true);
        dialogue.cancel(playerId);
        var server = player.getServer();
        var world = player.getServerWorld();
        var language = line.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.CYRILLIC)
                ? Language.RU : Language.EN;
        boolean started = false;
        for (var companion : targets) {
            var handle = dialogue.beginChat(new Conversation(playerId, companion.id()), language, line,
                    allowCloud && cloudConsent.contains(playerId));
            if (handle.isEmpty()) {
                continue;
            }
            started = true;
            var turn = handle.orElseThrow();
            voice.accept(player, companion, turn.id(), now, () -> dialogue.discard(playerId, turn.id()));
            turn.ready().whenComplete((ignored, error) -> server.execute(() -> {
                var current = server.getPlayerManager().getPlayer(playerId);
                boolean stillNearby = !nearby || companion.entity().map(binding -> BoryaFabric.loadedBorya(server, binding))
                        .filter(body -> body.getWorld() == world && body.squaredDistanceTo(player) <= RANGE * RANGE)
                        .isPresent();
                if (current != player || player.getServerWorld() != world || !stillNearby
                        || !voice.current(server, turn.id())) {
                    voice.cancelTurn(turn.id());
                    return;
                }
                dialogue.finishModelReply(playerId, turn.id()).ifPresentOrElse(
                        reply -> voice.reply(server, turn.id(), language, line, reply.replyLine(),
                                allowCloud && voiceCloudConsent.contains(playerId)), () -> voice.offline(server, turn.id()));
            }));
        }
        if (!started) {
            tell(player, "busy");
        }
        return started;
    }

    static LiteralArgumentBuilder<ServerCommandSource> talkCommand() {
        return literal("talk").then(argument("target_and_message", StringArgumentType.greedyString())
                .suggests(BoryaChat::suggest).executes(BoryaChat::talk));
    }

    static LiteralArgumentBuilder<ServerCommandSource> cloudCommand() {
        return literal("chat-cloud")
                .then(literal("on").executes(context -> consent(context, true)))
                .then(literal("off").executes(context -> consent(context, false)));
    }

    static LiteralArgumentBuilder<ServerCommandSource> voiceConsentCommand() {
        return literal("voice-cloud")
                .executes(context -> {
                    context.getSource().getPlayerOrThrow().sendMessage(
                            Text.translatable("voice.boryansk.cloud_info"), false);
                    return 1;
                })
                .then(literal("on").executes(context -> voiceConsent(context, true)))
                .then(literal("off").executes(context -> voiceConsent(context, false)));
    }

    private static int voiceConsent(CommandContext<ServerCommandSource> context, boolean allowed) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrThrow();
        var service = SERVERS.get(context.getSource().getServer());
        if (service == null || allowed && !service.voice.cloudEnabled()) {
            player.sendMessage(Text.translatable("voice.boryansk.cloud_unavailable"), false);
            return 0;
        }
        if (allowed) {
            service.voiceCloudConsent.add(player.getUuid());
        } else {
            service.voiceCloudConsent.remove(player.getUuid());
            service.voice.cancelAudio(player.getUuid());
        }
        player.sendMessage(Text.translatable("voice.boryansk." + (allowed ? "cloud_on" : "cloud_off")), false);
        return 1;
    }

    static void voiceChanged(MinecraftServer server, UUID companion) {
        var service = SERVERS.get(server);
        if (service != null) {
            service.voice.changed(companion);
        }
    }

    private static int consent(CommandContext<ServerCommandSource> context, boolean allowed) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrThrow();
        var service = SERVERS.get(context.getSource().getServer());
        if (service == null) {
            return 0;
        }
        if (allowed) {
            service.cloudConsent.add(player.getUuid());
        } else {
            service.cloudConsent.remove(player.getUuid());
            service.dialogue.cancel(player.getUuid());
        }
        tell(player, allowed ? "cloud_on" : "cloud_off");
        return 1;
    }

    private static CompletableFuture<Suggestions> suggest(CommandContext<ServerCommandSource> context,
            SuggestionsBuilder builder) {
        var player = context.getSource().getPlayer();
        String partial = builder.getRemaining();
        if (player == null || readTarget(new StringReader(partial)).filter(request -> !request.line().isBlank()).isPresent()
                || (!partial.startsWith("\"") && partial.endsWith(" "))) {
            return builder.buildFuture();
        }
        String prefix = ChatAddress.normalize(partial.startsWith("\"") ? partial.substring(1) : partial);
        String idPrefix = CompanionIds.key(BoryaCompanionIds.suggestionPrefix(partial));
        var cards = ownedCards(player);
        for (var card : cards) {
            String name = ChatAddress.normalize(card.name());
            if (name.startsWith(prefix)) {
                builder.suggest(BoryaCompanionIds.formatForCommand(card.name()));
            }
            if (CompanionIds.key(card.modId()).startsWith(idPrefix)) {
                builder.suggest(BoryaCompanionIds.formatForCommand(card.modId()), Text.literal(card.name()));
            }
        }
        return builder.buildFuture();
    }

    private static int talk(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrThrow();
        var service = SERVERS.get(context.getSource().getServer());
        var request = readTarget(new StringReader(StringArgumentType.getString(context, "target_and_message"))).orElse(null);
        if (request == null || !valid(request.line())) {
            return tell(player, "usage");
        }
        if (service == null) {
            return tell(player, "busy");
        }
        var state = BoryaWorldState.get(player.getServer()).orElse(null);
        var byModId = state == null ? Optional.<UUID>empty()
                : BoryaCompanionIds.resolve(state.registry(), request.name());
        Companion target = byModId.flatMap(id -> ownedTarget(player, id)).orElse(null);
        if (byModId.isEmpty()) {
            var cards = ownedCards(player);
            String normalized = ChatAddress.normalize(request.name());
            var matches = cards.stream().filter(card -> ChatAddress.normalize(card.name()).equals(normalized)).toList();
            if (matches.size() > 1) {
                return tell(player, "duplicate");
            }
            if (matches.size() == 1) {
                target = ownedTarget(player, matches.getFirst().companionId()).orElse(null);
            }
        }
        if (target == null) {
            return tell(player, "no_target");
        }
        return service.talkTo(player, target, request.line(), true);
    }

    private int talkTo(ServerPlayerEntity player, Companion target, String line, boolean allowCloud) {
        if (!valid(line)) {
            return tell(player, "usage");
        }
        return start(player, List.of(target), line, false, allowCloud) ? 1 : 0;
    }

    static Optional<Companion> ownedTarget(ServerPlayerEntity player, UUID target) {
        return BoryaWorldState.get(player.getServer())
                .flatMap(state -> BoryaSkillMenu.owned(state.registry(), player.getUuid(), target))
                .filter(companion -> companion.lives().status() == Status.ALIVE);
    }

    private static List<CompanionCard> ownedCards(ServerPlayerEntity player) {
        return BoryaWorldState.get(player.getServer()).map(state -> state.registry()
                .list(player.getUuid(), CompanionCard.Filter.MINE, "", 0, 100)).orElse(List.of());
    }

    private static Optional<AddressedLine> readTarget(StringReader reader) {
        if (!reader.canRead()) {
            return Optional.empty();
        }
        String name;
        if (reader.peek() == '"') {
            try {
                name = reader.readString();
            } catch (CommandSyntaxException error) {
                return Optional.empty();
            }
            if (reader.canRead() && !Character.isWhitespace(reader.peek())) {
                return Optional.empty();
            }
        } else {
            while (reader.canRead() && !Character.isWhitespace(reader.peek())) {
                reader.skip();
            }
            name = reader.getRead();
        }
        reader.skipWhitespace();
        return Optional.of(new AddressedLine(name, reader.getRemaining()));
    }

    private static boolean valid(String line) {
        return !line.isBlank() && line.length() <= MAX_MESSAGE && line.codePoints().noneMatch(Character::isISOControl);
    }

    private static int tell(ServerPlayerEntity player, String key) {
        player.sendMessage(Text.translatable("chat.boryansk." + key), false);
        return 0;
    }

    @Override
    public void close() {
        if (administration != null) {
            administration.close();
        }
        adminJobs.close();
        ptt.close();
        voice.close();
        router.close();
        http.close();
    }

    private record Candidate(Companion companion, int score) {}
    private record AddressedLine(String name, String line) {}
}
