package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionProfile;
import dev.borya.companion.CompanionRegistry;
import dev.borya.fabric.network.CompanionProfilePackets.ProfileView;
import dev.borya.fabric.network.CompanionProfilePackets.Reply;
import dev.borya.fabric.network.CompanionProfilePackets.Request;
import dev.borya.fabric.network.CompanionProfilePackets.Result;
import dev.borya.fabric.network.CompanionWheelPackets.EntityReference;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayNetworkHandler;

final class BoryaProfileMenu {
    private BoryaProfileMenu() {}

    static void register(Map<ServerPlayNetworkHandler, Integer> lastRequest) {
        PayloadTypeRegistry.playC2S().register(Request.ID, Request.CODEC);
        PayloadTypeRegistry.playS2C().register(Reply.ID, Reply.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Request.ID, (request, context) -> {
            var player = context.player();
            if (!ServerPlayNetworking.canSend(player, Reply.ID)) {
                return;
            }
            var server = context.server();
            if (!BoryaSkillMenu.takeRequest(player, server.getTicks(), lastRequest)) {
                ServerPlayNetworking.send(player, error(request, Result.THROTTLED));
                return;
            }
            var state = BoryaWorldState.get(server).orElse(null);
            if (state == null) {
                ServerPlayNetworking.send(player, error(request, Result.WORLD_UNAVAILABLE));
                return;
            }
            var reply = apply(state.registry(), player.getUuid(), request,
                    companion -> BoryaSkillMenu.portraitReference(server, player, companion));
            if (reply.result() == Result.SAVED) {
                state.markDirty();
            }
            ServerPlayNetworking.send(player, reply);
        });
    }

    static Reply apply(CompanionRegistry registry, UUID actor, Request request,
            Function<Companion, Optional<EntityReference>> portrait) {
        var companion = BoryaSkillMenu.quickTarget(registry, actor, request.target()).orElse(null);
        if (companion == null) {
            return error(request, Result.NO_ACCESS);
        }
        CompanionProfile profile = companion.profile();
        Result result = Result.VIEWED;
        if (request.change().isPresent()) {
            var change = request.change().orElseThrow();
            if (profile.equals(change.updated())) {
                result = Result.SAVED;
            } else if (!profile.equals(change.expected())) {
                result = Result.CONFLICT;
            } else if (registry.updateProfile(actor, companion.id(), change.updated())) {
                profile = change.updated();
                result = Result.SAVED;
            } else {
                return error(request, Result.NO_ACCESS);
            }
        }
        var view = new ProfileView(companion.id(), BoryaCompanionIds.requireModId(registry, companion.id()),
                companion.name(), profile, portrait.apply(companion));
        return new Reply(request.ticket(), result, Optional.of(view));
    }

    private static Reply error(Request request, Result result) {
        return new Reply(request.ticket(), result, Optional.empty());
    }
}
