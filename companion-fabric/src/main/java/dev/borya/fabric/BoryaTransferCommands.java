package dev.borya.fabric;

import static dev.borya.fabric.BoryaCommands.commandLink;
import static dev.borya.fabric.BoryaCommands.fail;
import static dev.borya.fabric.BoryaCommands.message;
import static dev.borya.fabric.BoryaCommands.resolveOwned;
import static dev.borya.fabric.BoryaCommands.state;
import static dev.borya.fabric.BoryaCommands.tell;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.CompanionRegistry.TransferInvitation;
import dev.borya.fabric.BoryaCommandConfirmation.Operation;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

final class BoryaTransferCommands {
    private static final int PAGE_SIZE = 4;
    private static final int MAX_PAGES = (BoryaWorldState.MAX_REGISTERED + PAGE_SIZE - 1) / PAGE_SIZE;

    private BoryaTransferCommands() {}

    static LiteralArgumentBuilder<ServerCommandSource> command(BoryaCommandConfirmation confirmations) {
        return literal("transfer")
                .then(argument("companion", StringArgumentType.string()).suggests(BoryaCompanionIds::suggestOwned)
                        .then(argument("recipient", EntityArgumentType.player())
                                .executes(context -> sendOffer(confirmations, context))))
                .then(literal("inbox").executes(context -> inbox(confirmations, context, 1))
                        .then(argument("page", IntegerArgumentType.integer(1, MAX_PAGES))
                                .executes(context -> inbox(confirmations, context,
                                        IntegerArgumentType.getInteger(context, "page")))))
                .then(answerCommand(confirmations, "accept", true))
                .then(answerCommand(confirmations, "decline", false))
                .then(literal("cancel").then(argument("companion", StringArgumentType.greedyString())
                        .suggests(BoryaCompanionIds::suggestOwned).executes(BoryaTransferCommands::cancel)));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> answerCommand(BoryaCommandConfirmation confirmations,
            String action, boolean accept) {
        return literal(action)
                .then(argument("companion", StringArgumentType.string()).suggests(BoryaTransferCommands::suggestIncoming)
                        .then(argument("token", StringArgumentType.word())
                                .executes(context -> answer(confirmations, context, accept))));
    }

    private static CompletableFuture<Suggestions> suggestIncoming(CommandContext<ServerCommandSource> context,
            SuggestionsBuilder builder) {
        var source = context.getSource();
        var player = source.getPlayer();
        if (player == null) {
            return builder.buildFuture();
        }
        var state = BoryaWorldState.get(source.getServer());
        if (state.isEmpty()) {
            return builder.buildFuture();
        }
        long tick = source.getServer().getOverworld().getTime();
        var registry = state.orElseThrow().registry();
        var candidates = registry.incomingTransfers(player.getUuid(), tick, 0, 100).stream()
                .map(TransferInvitation::companionId).toList();
        return BoryaCompanionIds.suggestCandidates(registry, candidates, builder);
    }

    private static int sendOffer(BoryaCommandConfirmation confirmations, CommandContext<ServerCommandSource> context)
            throws CommandSyntaxException {
        var source = context.getSource();
        UUID actor = source.getPlayerOrThrow().getUuid();
        var state = state(source);
        var companion = resolveOwned(state, actor, StringArgumentType.getString(context, "companion"));
        String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
        var recipient = EntityArgumentType.getPlayer(context, "recipient");
        var recipientId = recipient.getUuid();
        long tick = source.getServer().getOverworld().getTime();
        var registry = state.registry();
        if (!registry.offerTransfer(actor, companion.id(), recipientId, tick)) {
            return fail(source, "transfer_unavailable",
                    "This transfer could not be offered. Check the recipient and companion status.");
        }
        state.markDirty();
        var offer = registry.pendingOffer(recipientId, companion.id(), tick).orElseThrow();
        if (state.allowTransferNotice(recipient, tick)) {
            notifyRecipient(confirmations, recipient, registry,
                    new TransferInvitation(companion.id(), companion.name(), actor, offer.id(), offer.expiresAt()), tick);
        }
        return tell(source, "transfer_sent", "Offered %1$s · %2$s to %3$s.",
                companion.name(), modId, recipient.getGameProfile().getName());
    }

    private static int inbox(BoryaCommandConfirmation confirmations, CommandContext<ServerCommandSource> context,
            int page) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        long tick = source.getServer().getOverworld().getTime();
        var registry = state.registry();
        var invitations = registry.incomingTransfers(player.getUuid(), tick, (page - 1) * PAGE_SIZE, PAGE_SIZE + 1);
        if (invitations.isEmpty()) {
            return tell(source, "transfer_empty", "There are no transfer offers on this page.");
        }
        invitations.stream().limit(PAGE_SIZE)
                .forEach(invitation -> notifyRecipient(confirmations, player, registry, invitation, tick));
        if (invitations.size() > PAGE_SIZE) {
            player.sendMessage(commandLink(message("transfer_next", "Next page"),
                    "/boryan transfer inbox " + (page + 1)), false);
        }
        return Math.min(invitations.size(), PAGE_SIZE);
    }

    private static int answer(BoryaCommandConfirmation confirmations, CommandContext<ServerCommandSource> context,
            boolean accept) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        var registry = state.registry();
        var companionId = BoryaCompanionIds.resolve(registry, StringArgumentType.getString(context, "companion"))
                .orElse(null);
        String token = StringArgumentType.getString(context, "token");
        long tick = source.getServer().getOverworld().getTime();
        var operation = accept ? Operation.TRANSFER_ACCEPT : Operation.TRANSFER_DECLINE;
        var sibling = accept ? Operation.TRANSFER_DECLINE : Operation.TRANSFER_ACCEPT;
        UUID offerId = companionId == null ? null
                : confirmations.consume(player, operation, companionId, token, tick, UUID.class).orElse(null);
        if (offerId != null) {
            confirmations.invalidateCompanion(player, sibling, companionId);
        }
        var invitation = offerId == null ? null : registry.pendingOffer(player.getUuid(), companionId, tick).orElse(null);
        boolean changed = invitation != null && (accept
                ? registry.acceptTransfer(player.getUuid(), companionId, offerId, tick)
                : registry.declineTransfer(player.getUuid(), companionId, offerId, tick));
        if (!changed) {
            return fail(source, "transfer_inactive", "This transfer cannot be completed. Check your transfer inbox.");
        }
        state.markDirty();
        String modId = BoryaCompanionIds.requireModId(registry, companionId);
        var name = registry.find(companionId).orElseThrow().name();
        var oldOwner = source.getServer().getPlayerManager().getPlayer(invitation.approvedOwner().orElseThrow());
        if (oldOwner != null) {
            var response = accept
                    ? message("transfer_accepted_owner", "%1$s accepted %2$s · %3$s.",
                            player.getGameProfile().getName(), name, modId)
                    : message("transfer_declined_owner", "%1$s declined %2$s · %3$s.",
                            player.getGameProfile().getName(), name, modId);
            oldOwner.sendMessage(response, false);
        }
        return accept
                ? tell(source, "transfer_accepted", "You now own %1$s · %2$s.", name, modId)
                : tell(source, "transfer_declined", "Declined the transfer of %1$s · %2$s.", name, modId);
    }

    private static int cancel(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        UUID actor = source.getPlayerOrThrow().getUuid();
        var state = state(source);
        var companion = resolveOwned(state, actor, StringArgumentType.getString(context, "companion"));
        String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
        if (!state.registry().cancelTransfer(actor, companion.id(), source.getServer().getOverworld().getTime())) {
            return fail(source, "transfer_cancel_unavailable",
                    "There is no active transfer you can cancel for this companion.");
        }
        state.markDirty();
        return tell(source, "transfer_cancelled", "Cancelled the transfer of %1$s · %2$s.", companion.name(), modId);
    }

    private static void notifyRecipient(BoryaCommandConfirmation confirmations, ServerPlayerEntity player,
            CompanionRegistry registry, TransferInvitation invitation, long tick) {
        String sender = BoryaCompanionIds.playerName(player.getServerWorld().getServer(), invitation.ownerId());
        String modId = BoryaCompanionIds.requireModId(registry, invitation.companionId());
        long ttl = Math.max(1L, invitation.expiresAt() - tick);
        String acceptToken = confirmations.issue(player, Operation.TRANSFER_ACCEPT, invitation.companionId(),
                invitation.offerId(), tick, ttl);
        String declineToken = confirmations.issue(player, Operation.TRANSFER_DECLINE, invitation.companionId(),
                invitation.offerId(), tick, ttl);
        String targetArg = BoryaCompanionIds.formatForCommand(modId);
        var accept = commandLink(message("transfer_accept_action", "Accept"),
                "/boryan transfer accept " + targetArg + " " + acceptToken);
        var decline = commandLink(message("transfer_decline_action", "Decline"),
                "/boryan transfer decline " + targetArg + " " + declineToken);
        player.sendMessage(message("transfer_offer", "%1$s offers %2$s · %3$s. Ticks left: %4$s. %5$s / %6$s",
                sender, invitation.name(), modId, invitation.expiresAt() - tick, accept, decline), false);
    }
}
