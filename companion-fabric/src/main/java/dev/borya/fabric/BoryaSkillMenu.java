package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionCard;
import dev.borya.companion.CompanionCard.DimensionFilter;
import dev.borya.companion.CompanionCard.LifeFilter;
import dev.borya.companion.CompanionCard.NameOrder;
import dev.borya.companion.CompanionLives.Status;
import dev.borya.companion.CompanionRegistry;
import dev.borya.fabric.network.CompanionMenuPackets;
import dev.borya.fabric.network.CompanionMenuPackets.Action;
import dev.borya.fabric.network.CompanionMenuPackets.Card;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Details;
import dev.borya.fabric.network.CompanionMenuPackets.DimensionScope;
import dev.borya.fabric.network.CompanionMenuPackets.FavoriteRequest;
import dev.borya.fabric.network.CompanionMenuPackets.FilteredCatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.PublicCatalogReply;
import dev.borya.fabric.network.CompanionMenuPackets.PublicCatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.QuickActionRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import dev.borya.fabric.network.CompanionMenuPackets.Result;
import dev.borya.fabric.network.CompanionMenuPackets.Skill;
import dev.borya.fabric.network.CompanionMenuPackets.View;
import dev.borya.fabric.network.CompanionWheelPackets.EntityReference;
import dev.borya.fabric.network.CompanionWheelPackets.Open;
import dev.borya.fabric.network.CompanionWheelPackets.Snapshot;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.LivingEntity;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;

final class BoryaSkillMenu {
    private static final int REQUEST_INTERVAL_TICKS = 4;
    private static final double PORTRAIT_DISTANCE_SQUARED = 32 * 32;
    private static final int PAGE_SIZE = CompanionMenuPackets.PAGE_SIZE;
    private static final Predicate<Companion.Entity> NO_HEALTH_READING = binding -> false;

    private BoryaSkillMenu() {}

    static void register() {
        PayloadTypeRegistry.playC2S().register(Request.ID, Request.CODEC);
        PayloadTypeRegistry.playC2S().register(Open.ID, Open.CODEC);
        PayloadTypeRegistry.playC2S().register(CatalogRequest.ID, CatalogRequest.CODEC);
        PayloadTypeRegistry.playC2S().register(FilteredCatalogRequest.ID, FilteredCatalogRequest.CODEC);
        PayloadTypeRegistry.playC2S().register(QuickActionRequest.ID, QuickActionRequest.CODEC);
        PayloadTypeRegistry.playC2S().register(PublicCatalogRequest.ID, PublicCatalogRequest.CODEC);
        PayloadTypeRegistry.playC2S().register(FavoriteRequest.ID, FavoriteRequest.CODEC);
        PayloadTypeRegistry.playS2C().register(Reply.ID, Reply.CODEC);
        PayloadTypeRegistry.playS2C().register(Snapshot.ID, Snapshot.CODEC);
        PayloadTypeRegistry.playS2C().register(PublicCatalogReply.ID, PublicCatalogReply.CODEC);

        var lastRequest = new HashMap<ServerPlayNetworkHandler, Integer>();
        BoryaProfileMenu.register(lastRequest);
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> lastRequest.remove(handler));
        ServerPlayNetworking.registerGlobalReceiver(Open.ID, (request, context) ->
                receiveWheel(request, context, lastRequest));
        ServerPlayNetworking.registerGlobalReceiver(Request.ID,
                (request, context) -> receive(request, "", LifeFilter.ALL, DimensionScope.ALL, context, lastRequest));
        ServerPlayNetworking.registerGlobalReceiver(CatalogRequest.ID,
                (catalog, context) -> receive(catalog.request(), catalog.query(), LifeFilter.ALL,
                        DimensionScope.ALL, context, lastRequest));
        ServerPlayNetworking.registerGlobalReceiver(FilteredCatalogRequest.ID, (request, context) -> {
            var catalog = request.catalog();
            receive(catalog.request(), catalog.query(), request.filter(), request.dimension(), context, lastRequest);
        });
        ServerPlayNetworking.registerGlobalReceiver(QuickActionRequest.ID,
                (quick, context) -> receive(quick.view().catalog().request().ticket(), context, lastRequest, false,
                        (state, actor) -> quickAction(state, context.player(), quick)));
        ServerPlayNetworking.registerGlobalReceiver(PublicCatalogRequest.ID,
                (request, context) -> receive(request.ticket(), context, lastRequest, true,
                        (state, actor) -> publicCatalog(state.registry(), actor, request, lowHealth(context.server()))));
        ServerPlayNetworking.registerGlobalReceiver(FavoriteRequest.ID,
                (request, context) -> receive(request.catalog().ticket(), context, lastRequest, true,
                        (state, actor) -> changeFavorite(state.registry(), actor, request, lowHealth(context.server()))));
    }

    private static void receive(Request request, String query, LifeFilter filter, DimensionScope scope,
            ServerPlayNetworking.Context context, Map<ServerPlayNetworkHandler, Integer> lastRequest) {
        receive(request.ticket(), context, lastRequest, false,
                (state, actor) -> apply(state.registry(), BoryaWorldState.SKILL_COSTS, actor, request, query, filter,
                        dimensionFilter(context.player(), scope), lowHealth(context.server())));
    }

    private static Optional<DimensionFilter> dimensionFilter(ServerPlayerEntity player, DimensionScope scope) {
        if (scope == DimensionScope.ALL) {
            return Optional.empty();
        }
        String world = player.getServerWorld().getRegistryKey().getValue().toString();
        return Optional.of(new DimensionFilter(world, scope == DimensionScope.CURRENT));
    }

    private static void receive(UUID ticket, ServerPlayNetworking.Context context,
            Map<ServerPlayNetworkHandler, Integer> lastRequest, boolean publicCatalog,
            BiFunction<BoryaWorldState, UUID, Reply> action) {
        var player = context.player();
        if (!ServerPlayNetworking.canSend(player, publicCatalog ? PublicCatalogReply.ID : Reply.ID)) {
            return;
        }
        if (!takeRequest(player, context.server().getTicks(), lastRequest)) {
            ServerPlayNetworking.send(player, errorReply(ticket, Result.THROTTLED, publicCatalog));
            return;
        }
        var state = BoryaWorldState.get(context.server()).orElse(null);
        if (state == null) {
            ServerPlayNetworking.send(player, errorReply(ticket, Result.WORLD_UNAVAILABLE, publicCatalog));
            return;
        }
        var registry = state.registry();
        var actor = player.getUuid();
        var reply = action.apply(state, actor);
        if (reply.result() == Result.PURCHASED || reply.result() == Result.SELECTED
                || reply.result() == Result.FAVORITE_UPDATED) {
            state.markDirty();
        }
        ServerPlayNetworking.send(player, publicCatalog ? catalogReply(registry, actor, reply) : reply);
    }

    static boolean takeRequest(ServerPlayerEntity player, int tick,
            Map<ServerPlayNetworkHandler, Integer> lastRequest) {
        Integer previous = lastRequest.get(player.networkHandler);
        if (previous != null && Integer.compareUnsigned(tick - previous, REQUEST_INTERVAL_TICKS) < 0) {
            return false;
        }
        lastRequest.put(player.networkHandler, tick);
        return true;
    }

    private static void receiveWheel(Open request, ServerPlayNetworking.Context context,
            Map<ServerPlayNetworkHandler, Integer> lastRequest) {
        var player = context.player();
        if (!ServerPlayNetworking.canSend(player, Snapshot.ID)) {
            return;
        }
        var server = context.server();
        if (!takeRequest(player, server.getTicks(), lastRequest)) {
            sendWheelError(player, request.ticket(), Result.THROTTLED);
            return;
        }
        var state = BoryaWorldState.get(server).orElse(null);
        if (state == null) {
            sendWheelError(player, request.ticket(), Result.WORLD_UNAVAILABLE);
            return;
        }
        var registry = state.registry();
        var actor = player.getUuid();
        var binding = request.aimedAt().flatMap(reference -> checkedBinding(player, reference));
        var reply = openWheel(registry, BoryaWorldState.SKILL_COSTS, actor, request, binding);
        if (reply.result() == Result.SELECTED) {
            state.markDirty();
        }
        var portrait = reply.view().flatMap(View::selected)
                .flatMap(details -> owned(registry, actor, details.card().id()))
                .flatMap(companion -> portraitReference(server, player, companion));
        ServerPlayNetworking.send(player, new Snapshot(reply, portrait));
    }

    static Optional<EntityReference> portraitReference(MinecraftServer server, ServerPlayerEntity player,
            Companion companion) {
        return companion.entity().map(entity -> BoryaFabric.loadedBorya(server, entity))
                .filter(entity -> entity.getWorld() == player.getWorld()
                        && player.squaredDistanceTo(entity) <= PORTRAIT_DISTANCE_SQUARED)
                .map(entity -> new EntityReference(entity.getId(), entity.getUuid()));
    }

    private static void sendWheelError(ServerPlayerEntity player, UUID ticket, Result result) {
        var reply = new Reply(ticket, result, Optional.empty());
        ServerPlayNetworking.send(player, new Snapshot(reply, Optional.empty()));
    }

    private static Optional<Companion.Entity> checkedBinding(ServerPlayerEntity player, EntityReference reference) {
        var world = player.getServerWorld();
        var entity = world.getEntityById(reference.networkId());
        if (entity == null || !reference.uuid().equals(entity.getUuid()) || !entity.isAlive()
                || !player.isAlive() || player.isSpectator() || !BoryaFabric.isBorya(entity)
                || !player.canInteractWithEntity(entity, 0) || !player.canSee(entity)) {
            return Optional.empty();
        }
        return Optional.of(BoryaFabric.binding(entity, world));
    }

    static Reply openWheel(CompanionRegistry registry, Map<String, Integer> costs, UUID actor, Open request,
            Optional<Companion.Entity> checkedBinding) {
        if (request.aimedAt().isEmpty()) {
            var view = new Request(request.ticket(), 0, Action.VIEW, Optional.empty(), Optional.empty());
            return apply(registry, costs, actor, view, "", LifeFilter.ALL);
        }
        var reference = request.aimedAt().orElseThrow();
        var target = checkedBinding.filter(binding -> reference.uuid().equals(binding.entityId()))
                .flatMap(binding -> registry.findByEntity(binding.entityId())
                        .filter(companion -> companion.entity().filter(binding::equals).isPresent()
                                && companion.lives().status() == Status.ALIVE))
                .flatMap(companion -> owned(registry, actor, companion.id()))
                .map(Companion::id);
        if (target.isEmpty()) {
            return new Reply(request.ticket(), Result.NO_ACCESS, Optional.empty());
        }
        var select = new Request(request.ticket(), 0, Action.SELECT, target, Optional.empty());
        return apply(registry, costs, actor, select, "", LifeFilter.ALL);
    }

    private static Reply quickAction(BoryaWorldState state, ServerPlayerEntity player, QuickActionRequest request) {
        var actor = player.getUuid();
        var companion = quickTarget(state.registry(), actor, request.target()).orElse(null);
        Result result = companion == null ? Result.QUICK_SELECTION_CHANGED : performQuickAction(state, player, request,
                companion);
        var view = request.view();
        var catalog = view.catalog();
        var updated = apply(state.registry(), BoryaWorldState.SKILL_COSTS, actor, catalog.request(), catalog.query(),
                view.filter(), dimensionFilter(player, view.dimension()), lowHealth(player.getServerWorld().getServer()));
        return new Reply(updated.ticket(), result, updated.view());
    }

    static Optional<Companion> quickTarget(CompanionRegistry registry, UUID actor, UUID target) {
        return registry.selected(actor).filter(card -> card.companionId().equals(target))
                .flatMap(card -> owned(registry, actor, target));
    }

    private static Result performQuickAction(BoryaWorldState state, ServerPlayerEntity player,
            QuickActionRequest request, Companion companion) {
        return switch (request.action()) {
            case RECALL -> switch (BoryaRecallCommand.recall(state, player, companion)) {
                case RECALLED -> Result.RECALLED;
                case PLAYER_UNAVAILABLE -> Result.RECALL_PLAYER_UNAVAILABLE;
                case UNAVAILABLE -> Result.RECALL_UNAVAILABLE;
                case ATTACHED -> Result.RECALL_ATTACHED;
                case THROTTLED -> Result.RECALL_THROTTLED;
                case NO_SITE -> Result.RECALL_NO_SITE;
                case FAILED -> Result.RECALL_FAILED;
            };
            case STOP, RESUME -> {
                boolean stopped = request.action() == CompanionMenuPackets.QuickAction.STOP;
                if (!BoryaEmergencyStop.setStopped(player.getServerWorld().getServer(), state, player.getUuid(),
                        companion, stopped)) {
                    yield Result.NO_ACCESS;
                }
                yield stopped ? Result.STOPPED : Result.STOP_CLEARED;
            }
        };
    }

    private static CustomPayload errorReply(UUID ticket, Result result, boolean publicCatalog) {
        var reply = new Reply(ticket, result, Optional.empty());
        return publicCatalog ? new PublicCatalogReply(reply, Set.of()) : reply;
    }

    static PublicCatalogReply catalogReply(CompanionRegistry registry, UUID actor, Reply reply) {
        var favorites = registry.favorites(actor);
        var visible = reply.view().stream().flatMap(view -> view.cards().stream())
                .map(Card::id).filter(favorites::contains).collect(Collectors.toUnmodifiableSet());
        return new PublicCatalogReply(reply, visible);
    }

    static Reply apply(CompanionRegistry registry, Map<String, Integer> costs, UUID actor, Request request, String query,
            LifeFilter filter) {
        return apply(registry, costs, actor, request, query, filter, Optional.empty());
    }

    static Reply apply(CompanionRegistry registry, Map<String, Integer> costs, UUID actor, Request request, String query,
            LifeFilter filter, Optional<DimensionFilter> dimension) {
        return apply(registry, costs, actor, request, query, filter, dimension, NO_HEALTH_READING);
    }

    static Reply apply(CompanionRegistry registry, Map<String, Integer> costs, UUID actor, Request request, String query,
            LifeFilter filter, Optional<DimensionFilter> dimension, Predicate<Companion.Entity> lowHealth) {
        Result result = perform(registry, actor, request);
        var selected = registry.selected(actor)
                .flatMap(value -> owned(registry, actor, value.companionId()))
                .map(companion -> details(registry, companion, costs));
        int page = request.page();
        var criteria = new CompanionCard.Query(CompanionCard.Filter.MINE, filter, query, NameOrder.ASCENDING,
                false, dimension, lowHealth);
        var candidates = registry.list(actor, criteria, page * PAGE_SIZE, PAGE_SIZE + 1);
        var view = page(page, CompanionMenuPackets.MAX_PAGE, candidates, selected);
        return new Reply(request.ticket(), result, Optional.of(view));
    }

    static Reply publicCatalog(CompanionRegistry registry, UUID actor, PublicCatalogRequest request) {
        return publicCatalog(registry, actor, request, NO_HEALTH_READING);
    }

    static Reply publicCatalog(CompanionRegistry registry, UUID actor, PublicCatalogRequest request,
            Predicate<Companion.Entity> lowHealth) {
        var scope = switch (request.scope()) {
            case ALL -> CompanionCard.Filter.ALL;
            case UNOWNED -> CompanionCard.Filter.UNOWNED;
        };
        int page = request.page();
        var criteria = new CompanionCard.Query(scope, request.filter(), request.query(), request.order(),
                request.favoritesOnly(), Optional.empty(), lowHealth);
        var candidates = registry.list(actor, criteria, page * PAGE_SIZE, PAGE_SIZE + 1);
        var view = page(page, CompanionMenuPackets.MAX_PUBLIC_PAGE, candidates, Optional.empty());
        return new Reply(request.ticket(), Result.VIEWED, Optional.of(view));
    }

    static Reply changeFavorite(CompanionRegistry registry, UUID actor, FavoriteRequest request) {
        return changeFavorite(registry, actor, request, NO_HEALTH_READING);
    }

    private static Reply changeFavorite(CompanionRegistry registry, UUID actor, FavoriteRequest request,
            Predicate<Companion.Entity> lowHealth) {
        var result = switch (registry.setFavorite(actor, request.target(), request.marked())) {
            case UPDATED -> Result.FAVORITE_UPDATED;
            case UNCHANGED -> Result.VIEWED;
            case MISSING -> Result.FAVORITE_MISSING;
            case LIMIT -> Result.FAVORITE_LIMIT;
        };
        var catalog = publicCatalog(registry, actor, request.catalog(), lowHealth);
        return new Reply(catalog.ticket(), result, catalog.view());
    }

    private static Predicate<Companion.Entity> lowHealth(MinecraftServer server) {
        return binding -> BoryaFabric.loadedBorya(server, binding) instanceof LivingEntity entity
                && hasLowHealth(entity.getHealth(), entity.getMaxHealth());
    }

    static boolean hasLowHealth(float health, float maxHealth) {
        return Float.isFinite(maxHealth) && health > 0 && health <= maxHealth * 0.25f;
    }

    private static View page(int page, int maxPage, List<CompanionCard> candidates, Optional<Details> selected) {
        var visible = candidates.stream().limit(PAGE_SIZE).map(BoryaSkillMenu::card).toList();
        return new View(page, page < maxPage && candidates.size() > PAGE_SIZE, visible, selected);
    }

    private static Result perform(CompanionRegistry registry, UUID actor, Request request) {
        if (request.action() == Action.VIEW) {
            return Result.VIEWED;
        }
        UUID target = request.target().orElseThrow();
        if (owned(registry, actor, target).isEmpty()) {
            return Result.NO_ACCESS;
        }
        if (request.action() == Action.SELECT) {
            return registry.select(actor, target) ? Result.SELECTED : Result.NO_ACCESS;
        }
        return switch (registry.purchase(actor, target, request.skill().orElseThrow())) {
            case PURCHASED -> Result.PURCHASED;
            case UNKNOWN_COMPANION -> Result.NO_ACCESS;
            case FORBIDDEN -> Result.INACTIVE;
            case UNKNOWN_SKILL -> Result.UNKNOWN_SKILL;
            case ALREADY_UNLOCKED -> Result.ALREADY_UNLOCKED;
            case INSUFFICIENT_POINTS -> Result.INSUFFICIENT_POINTS;
        };
    }

    static Optional<Companion> owned(CompanionRegistry registry, UUID actor, UUID id) {
        return registry.find(id).filter(companion -> companion.skills().ownerId().equals(Optional.of(actor)));
    }

    private static Card card(CompanionCard card) {
        return new Card(card.companionId(), card.modId(), card.name(), card.symbol());
    }

    private static Details details(CompanionRegistry registry, Companion companion, Map<String, Integer> costs) {
        var card = new Card(companion.id(), BoryaCompanionIds.requireModId(registry, companion.id()),
                companion.name(), companion.profile().appearance().symbol());
        var ledger = companion.skills();
        var skills = costs.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> new Skill(entry.getKey(), entry.getValue(), ledger.unlockedSkills().contains(entry.getKey())))
                .toList();
        var lives = companion.lives();
        return new Details(card, lives.status(), lives.displayedLives().orElse(-1), ledger.availablePoints(), skills);
    }
}
