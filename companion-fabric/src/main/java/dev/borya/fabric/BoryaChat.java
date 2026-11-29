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
import dev.borya.companion.ai.OpenAiCompatibleProvider;
import dev.borya.companion.ai.OpenAiCompatibleProvider.TokenLimit;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.fabric.network.CompanionPttPackets.Finish;
import dev.borya.fabric.network.CompanionPttPackets.Start;
import dev.borya.fabric.network.CompanionPttPackets.State;
import java.net.URI;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaChat implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaChat.class);
    private static final Map<MinecraftServer, BoryaChat> SERVERS = new HashMap<>();
    private static final int RANGE = 32;
    private static final int MAX_ANSWERS = 3;
    private static final int MAX_MESSAGE = 512;
    private static final long COOLDOWN = Duration.ofSeconds(2).toNanos();

    private final ProviderHttp http = new ProviderHttp();
    private final AiRouter router = new AiRouter(4, 24, profiles(http));
    private final CompanionDialogue dialogue;
    private final BoryaVoice voice;
    private final BoryaPtt ptt = new BoryaPtt();
    private final Set<UUID> voiceCloudConsent = new HashSet<>();
    private final Set<UUID> cloudConsent = new HashSet<>();
    private final Map<UUID, Long> lastRequest = new HashMap<>();

    private BoryaChat(BoryaWorldState state) {
        voice = new BoryaVoice(state, http);
        dialogue = new CompanionDialogue(state::registry, router, Map.of());
    }

    static void register() {
        BoryaVoice.register();
        PayloadTypeRegistry.playC2S().register(Start.ID, Start.CODEC);
        PayloadTypeRegistry.playS2C().register(State.ID, State.CODEC);
        PayloadTypeRegistry.playC2S().register(Finish.ID, Finish.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Start.ID, (packet, context) -> {
            var service = SERVERS.get(context.server());
            if (service != null) {
                service.ptt.start(context.player(), packet.attempt());
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(Finish.ID, (packet, context) -> {
            var service = SERVERS.get(context.server());
            var player = context.player();
            if (service != null) {
                service.ptt.finish(player, packet).ifPresent(target -> service.talkTo(player, target, packet.text(), false));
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
                .ifPresent(state -> SERVERS.put(server, new BoryaChat(state))));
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
                service.cloudConsent.remove(id);
                service.voiceCloudConsent.remove(id);
                service.voice.cancel(id, false);
                service.dialogue.cancel(id);
                service.lastRequest.remove(id);
                service.ptt.cancel(handler.player, false);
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

    private static List<AiRouter.Profile> profiles(ProviderHttp http) {
        String endpoint = System.getenv("BORYA_AI_ENDPOINT");
        String model = System.getenv("BORYA_AI_MODEL");
        if (endpoint == null && model == null) {
            return List.of();
        }
        try {
            if (endpoint == null || model == null) {
                throw new IllegalArgumentException("Incomplete provider settings");
            }
            URI address = ProviderHttp.validateEndpoint(URI.create(endpoint));
            if (!ProviderHttp.isLoopback(address) && !Boolean.parseBoolean(System.getenv("BORYA_AI_ALLOW_CLOUD"))) {
                LOGGER.warn("Borya dialogue cloud provider is disabled by server settings");
                return List.of();
            }
            String tokenField = System.getenv("BORYA_AI_TOKEN_FIELD");
            var tokenLimit = "max_completion_tokens".equals(tokenField)
                    ? TokenLimit.COMPLETION_TOKENS : TokenLimit.LEGACY_TOKENS;
            var provider = new OpenAiCompatibleProvider(http, "server-chat", address, model,
                    () -> Optional.ofNullable(System.getenv("BORYA_AI_API_KEY")).filter(key -> !key.isBlank()),
                    Duration.ofSeconds(12), tokenLimit);
            return List.of(new AiRouter.Profile(provider, 4, 30));
        } catch (IllegalArgumentException error) {
            LOGGER.warn("Invalid Borya dialogue provider configuration. Offline replies will be used.");
            return List.of();
        }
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
                .map(companion -> new Candidate(companion, ChatAddress.score(words, companion.name())))
                .filter(candidate -> candidate.score() >= 0)
                .sorted(Comparator.comparingInt(Candidate::score).thenComparing(candidate -> candidate.companion().id()))
                .toList();
        if (matches.isEmpty()) {
            return;
        }
        boolean exact = matches.getFirst().score() == 0;
        var targets = matches.stream().filter(candidate -> !exact || candidate.score() == 0)
                .limit(MAX_ANSWERS).map(Candidate::companion).toList();
        start(player, targets, line, true, true);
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
                dialogue.finish(playerId, turn.id(), (conversation, intent) -> false).ifPresentOrElse(
                        reply -> voice.reply(server, turn.id(), language, line, reply.replyLine(),
                                allowCloud && voiceCloudConsent.contains(playerId)), () -> voice.cancelTurn(turn.id()));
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
        var byModId = state == null ? Optional.<Companion>empty()
                : BoryaCompanionIds.resolve(state.registry(), request.name())
                        .flatMap(id -> ownedTarget(player, id));
        Companion target = byModId.orElse(null);
        if (target == null) {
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
        voice.close();
        router.close();
        http.close();
    }

    private record Candidate(Companion companion, int score) {}
    private record AddressedLine(String name, String line) {}
}
