package dev.borya.fabric;

import static dev.borya.fabric.BoryaCommands.commandLink;
import static dev.borya.fabric.BoryaCommands.fail;
import static dev.borya.fabric.BoryaCommands.message;
import static dev.borya.fabric.BoryaCommands.owned;
import static dev.borya.fabric.BoryaCommands.state;
import static dev.borya.fabric.BoryaCommands.tell;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.borya.companion.CompanionRegistry.TransferInvitation;
import java.util.UUID;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.command.argument.UuidArgumentType;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

final class BoryaTransferCommands {
    private static final int PAGE_SIZE = 4;
    private static final int MAX_PAGES = (BoryaWorldState.MAX_REGISTERED + PAGE_SIZE - 1) / PAGE_SIZE;

    private BoryaTransferCommands() {}

    static LiteralArgumentBuilder<ServerCommandSource> command() {
        return literal("transfer")
                .then(argument("companion", UuidArgumentType.uuid()).suggests(BoryaCommands::suggestOwned)
                        .then(argument("recipient", EntityArgumentType.player()).executes(BoryaTransferCommands::sendOffer)))
                .then(literal("inbox").executes(context -> inbox(context, 1))
                        .then(argument("page", IntegerArgumentType.integer(1, MAX_PAGES))
                                .executes(context -> inbox(context, IntegerArgumentType.getInteger(context, "page")))))
                .then(answerCommand("accept", true)).then(answerCommand("decline", false))
                .then(literal("cancel").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(BoryaTransferCommands::cancel)));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> answerCommand(String action, boolean accept) {
        return literal(action).then(argument("companion", UuidArgumentType.uuid())
                .then(argument("offer", UuidArgumentType.uuid()).executes(context -> answer(context, accept))));
    }

    private static int sendOffer(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        UUID actor = source.getPlayerOrThrow().getUuid();
        var state = state(source);
        var companion = owned(state, actor, UuidArgumentType.getUuid(context, "companion"));
        var recipient = EntityArgumentType.getPlayer(context, "recipient");
        var recipientId = recipient.getUuid();
        long tick = source.getServer().getOverworld().getTime();
        var registry = state.registry();
        if (!registry.offerTransfer(actor, companion.id(), recipientId, tick)) {
            return fail(source, "transfer_unavailable", "This transfer could not be offered. Check the recipient and companion status.");
        }
        state.markDirty();
        var offer = registry.pendingOffer(recipientId, companion.id(), tick).orElseThrow();
        if (state.allowTransferNotice(recipient, tick)) {
            notifyRecipient(recipient, new TransferInvitation(companion.id(), companion.name(), actor,
                    offer.id(), offer.expiresAt()), tick);
        }
        return tell(source, "transfer_sent", "Offered %1$s · %2$s to %3$s.",
                companion.name(), companion.id().toString(), recipient.getGameProfile().getName());
    }

    private static int inbox(CommandContext<ServerCommandSource> context, int page) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        long tick = source.getServer().getOverworld().getTime();
        var invitations = state.registry().incomingTransfers(player.getUuid(), tick, (page - 1) * PAGE_SIZE, PAGE_SIZE + 1);
        if (invitations.isEmpty()) {
            return tell(source, "transfer_empty", "There are no transfer offers on this page.");
        }
        invitations.stream().limit(PAGE_SIZE).forEach(invitation -> notifyRecipient(player, invitation, tick));
        if (invitations.size() > PAGE_SIZE) {
            player.sendMessage(commandLink(message("transfer_next", "Next page"), "/boryan transfer inbox " + (page + 1)), false);
        }
        return Math.min(invitations.size(), PAGE_SIZE);
    }

    private static int answer(CommandContext<ServerCommandSource> context, boolean accept) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        var registry = state.registry();
        UUID companionId = UuidArgumentType.getUuid(context, "companion");
        UUID offerId = UuidArgumentType.getUuid(context, "offer");
        long tick = source.getServer().getOverworld().getTime();
        var invitation = registry.pendingOffer(player.getUuid(), companionId, tick).orElse(null);
        boolean changed = invitation != null && (accept ? registry.acceptTransfer(player.getUuid(), companionId, offerId, tick)
                : registry.declineTransfer(player.getUuid(), companionId, offerId, tick));
        if (!changed) {
            return fail(source, "transfer_inactive", "This transfer cannot be completed. Check your transfer inbox.");
        }
        state.markDirty();
        var name = registry.find(companionId).orElseThrow().name();
        var oldOwner = source.getServer().getPlayerManager().getPlayer(invitation.approvedOwner().orElseThrow());
        if (oldOwner != null) {
            var response = accept
                    ? message("transfer_accepted_owner", "%1$s accepted %2$s · %3$s.", player.getGameProfile().getName(), name, companionId.toString())
                    : message("transfer_declined_owner", "%1$s declined %2$s · %3$s.", player.getGameProfile().getName(), name, companionId.toString());
            oldOwner.sendMessage(response, false);
        }
        return accept ? tell(source, "transfer_accepted", "You now own %1$s · %2$s.", name, companionId.toString())
                : tell(source, "transfer_declined", "Declined the transfer of %1$s · %2$s.", name, companionId.toString());
    }

    private static int cancel(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        UUID actor = source.getPlayerOrThrow().getUuid();
        var state = state(source);
        var companion = owned(state, actor, UuidArgumentType.getUuid(context, "companion"));
        if (!state.registry().cancelTransfer(actor, companion.id(), source.getServer().getOverworld().getTime())) {
            return fail(source, "transfer_cancel_unavailable", "There is no active transfer you can cancel for this companion.");
        }
        state.markDirty();
        return tell(source, "transfer_cancelled", "Cancelled the transfer of %1$s · %2$s.",
                companion.name(), companion.id().toString());
    }

    private static void notifyRecipient(ServerPlayerEntity player, TransferInvitation invitation, long tick) {
        var owner = player.getServerWorld().getServer().getPlayerManager().getPlayer(invitation.ownerId());
        String sender = owner == null ? invitation.ownerId().toString() : owner.getGameProfile().getName();
        String reference = " " + invitation.companionId() + " " + invitation.offerId();
        var accept = commandLink(message("transfer_accept_action", "Accept"), "/boryan transfer accept" + reference);
        var decline = commandLink(message("transfer_decline_action", "Decline"), "/boryan transfer decline" + reference);
        player.sendMessage(message("transfer_offer", "%1$s offers %2$s · %3$s. Ticks left: %4$s. %5$s / %6$s",
                sender, invitation.name(), invitation.companionId().toString(), invitation.expiresAt() - tick, accept, decline), false);
    }
}
