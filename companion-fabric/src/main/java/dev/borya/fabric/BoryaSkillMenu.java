package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionCard;
import dev.borya.companion.CompanionRegistry;
import dev.borya.fabric.network.CompanionMenuPackets;
import dev.borya.fabric.network.CompanionMenuPackets.Action;
import dev.borya.fabric.network.CompanionMenuPackets.Card;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Details;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import dev.borya.fabric.network.CompanionMenuPackets.Result;
import dev.borya.fabric.network.CompanionMenuPackets.Skill;
import dev.borya.fabric.network.CompanionMenuPackets.View;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayNetworkHandler;

final class BoryaSkillMenu {
    private static final int REQUEST_INTERVAL_TICKS = 4;

    private BoryaSkillMenu() {}

    static void register() {
        PayloadTypeRegistry.playC2S().register(Request.ID, Request.CODEC);
        PayloadTypeRegistry.playC2S().register(CatalogRequest.ID, CatalogRequest.CODEC);
        PayloadTypeRegistry.playS2C().register(Reply.ID, Reply.CODEC);

        var lastRequest = new HashMap<ServerPlayNetworkHandler, Integer>();
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> lastRequest.remove(handler));
        ServerPlayNetworking.registerGlobalReceiver(Request.ID,
                (request, context) -> receive(request, "", context, lastRequest));
        ServerPlayNetworking.registerGlobalReceiver(CatalogRequest.ID,
                (catalog, context) -> receive(catalog.request(), catalog.query(), context, lastRequest));
    }

    private static void receive(Request request, String query, ServerPlayNetworking.Context context,
            Map<ServerPlayNetworkHandler, Integer> lastRequest) {
        var player = context.player();
        if (!ServerPlayNetworking.canSend(player, Reply.ID)) {
            return;
        }
        int tick = context.server().getTicks();
        Integer previous = lastRequest.get(player.networkHandler);
        if (previous != null && Integer.compareUnsigned(tick - previous, REQUEST_INTERVAL_TICKS) < 0) {
            ServerPlayNetworking.send(player, new Reply(request.ticket(), Result.THROTTLED, Optional.empty()));
            return;
        }
        lastRequest.put(player.networkHandler, tick);
        var state = BoryaWorldState.get(context.server()).orElse(null);
        if (state == null) {
            ServerPlayNetworking.send(player, new Reply(request.ticket(), Result.WORLD_UNAVAILABLE, Optional.empty()));
            return;
        }
        var reply = apply(state.registry(), BoryaWorldState.SKILL_COSTS, player.getUuid(), request, query);
        if (reply.result() == Result.PURCHASED || reply.result() == Result.SELECTED) {
            state.markDirty();
        }
        ServerPlayNetworking.send(player, reply);
    }

    static Reply apply(CompanionRegistry registry, Map<String, Integer> costs, UUID actor, Request request, String query) {
        Result result = perform(registry, actor, request);
        int page = request.page();
        int pageSize = CompanionMenuPackets.PAGE_SIZE;
        var candidates = registry.list(actor, CompanionCard.Filter.MINE, query, page * pageSize, pageSize + 1);
        var visible = candidates.stream().limit(pageSize).map(BoryaSkillMenu::card).toList();
        var selected = registry.selected(actor)
                .flatMap(value -> owned(registry, actor, value.companionId()))
                .map(companion -> details(companion, costs));
        boolean hasNext = page < CompanionMenuPackets.MAX_PAGE && candidates.size() > pageSize;
        return new Reply(request.ticket(), result, Optional.of(new View(page, hasNext, visible, selected)));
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
        return new Card(card.companionId(), card.name(), card.symbol());
    }

    private static Details details(Companion companion, Map<String, Integer> costs) {
        var card = new Card(companion.id(), companion.name(), companion.profile().appearance().symbol());
        var ledger = companion.skills();
        var skills = costs.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> new Skill(entry.getKey(), entry.getValue(), ledger.unlockedSkills().contains(entry.getKey())))
                .toList();
        var lives = companion.lives();
        return new Details(card, lives.status(), lives.displayedLives().orElse(-1), ledger.availablePoints(), skills);
    }
}
