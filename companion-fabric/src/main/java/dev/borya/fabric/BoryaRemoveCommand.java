package dev.borya.fabric;

import static dev.borya.fabric.BoryaCommands.commandLink;
import static dev.borya.fabric.BoryaCommands.fail;
import static dev.borya.fabric.BoryaCommands.message;
import static dev.borya.fabric.BoryaCommands.owned;
import static dev.borya.fabric.BoryaCommands.state;
import static dev.borya.fabric.BoryaCommands.tell;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import dev.borya.companion.Companion;
import java.util.UUID;
import net.minecraft.command.argument.UuidArgumentType;
import net.minecraft.server.command.ServerCommandSource;

final class BoryaRemoveCommand {
    private static final SimpleCommandExceptionType UNKNOWN = new SimpleCommandExceptionType(
            message("unknown", "The companion UUID was not found."));
    private final BoryaCommandConfirmation confirmations = new BoryaCommandConfirmation();

    LiteralArgumentBuilder<ServerCommandSource> command() {
        var confirm = literal("confirm").then(argument("confirmation", UuidArgumentType.uuid()).executes(this::confirm));
        return literal("remove").then(argument("companion", UuidArgumentType.uuid()).suggests(BoryaCommands::suggestOwned)
                .executes(this::preview).then(confirm));
    }

    private int preview(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        UUID target = UuidArgumentType.getUuid(context, "companion");
        var companion = target(source, state(source), player.getUuid(), target);
        var token = confirmations.issue(player.networkHandler, companion.skills(), source.getServer().getOverworld().getTime());
        var link = commandLink(message("release_confirm_action", "Prepare confirmation"),
                "/boryan remove " + target + " confirm " + token);
        return tell(source, "remove_preview", "Permanently remove %1$s · %2$s, including progress and items? %3$s",
                companion.name(), target.toString(), link);
    }

    private int confirm(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        UUID target = UuidArgumentType.getUuid(context, "companion");
        UUID token = UuidArgumentType.getUuid(context, "confirmation");
        var server = source.getServer();
        var confirmed = confirmations.consume(player.networkHandler, target, token, server.getOverworld().getTime());
        if (confirmed.isEmpty()) {
            return fail(source, "remove_stale", "This confirmation is no longer valid. Preview the removal again.");
        }
        var state = state(source);
        var companion = target(source, state, player.getUuid(), target);
        if (companion.skills() != confirmed.orElseThrow()) {
            return fail(source, "remove_stale", "This confirmation is no longer valid. Preview the removal again.");
        }
        var removed = state.removeCompanion(server, companion);
        if (removed.isEmpty()) {
            return fail(source, "remove_save_failed", "The server could not save the removal. Borya was kept.");
        }
        BoryaFabric.discardRemoved(server, removed.orElseThrow());
        return tell(source, "removed", "Removed %1$s · %2$s.", companion.name(), target.toString());
    }

    private static Companion target(ServerCommandSource source, BoryaWorldState state, UUID player, UUID target)
            throws CommandSyntaxException {
        return source.hasPermissionLevel(2) ? state.registry().find(target).orElseThrow(UNKNOWN::create)
                : owned(state, player, target);
    }
}
