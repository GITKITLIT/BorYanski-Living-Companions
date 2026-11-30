package dev.borya.fabric;

import static dev.borya.fabric.BoryaCommands.commandLink;
import static dev.borya.fabric.BoryaCommands.fail;
import static dev.borya.fabric.BoryaCommands.message;
import static dev.borya.fabric.BoryaCommands.owned;
import static dev.borya.fabric.BoryaCommands.state;
import static dev.borya.fabric.BoryaCommands.tell;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import dev.borya.companion.Companion;
import dev.borya.companion.CompanionSkillState;
import dev.borya.fabric.BoryaCommandConfirmation.Operation;
import java.util.UUID;
import net.minecraft.server.command.ServerCommandSource;

final class BoryaRemoveCommand {
    private static final SimpleCommandExceptionType UNKNOWN = new SimpleCommandExceptionType(
            message("unknown", "No companion with that ID was found."));
    private final BoryaCommandConfirmation confirmations;

    BoryaRemoveCommand(BoryaCommandConfirmation confirmations) {
        this.confirmations = confirmations;
    }

    LiteralArgumentBuilder<ServerCommandSource> command() {
        var confirm = literal("confirm")
                .then(argument("confirmation", StringArgumentType.word()).executes(this::confirm));
        return literal("remove")
                .then(argument("companion", StringArgumentType.string()).suggests(BoryaCompanionIds::suggestVisible)
                        .executes(this::preview).then(confirm));
    }

    private int preview(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        var companion = target(source, state, player.getUuid(), StringArgumentType.getString(context, "companion"));
        String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
        String token = confirmations.issue(player, Operation.REMOVE, companion.id(), companion.skills(),
                source.getServer().getOverworld().getTime(), BoryaCommandConfirmation.DEFAULT_VALID_TICKS);
        var link = commandLink(message("release_confirm_action", "Prepare confirmation"),
                "/boryan remove " + BoryaCompanionIds.formatForCommand(modId) + " confirm " + token);
        return tell(source, "remove_preview", "Permanently remove %1$s · %2$s, including progress and items? %3$s",
                companion.name(), modId, link);
    }

    private int confirm(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        var companion = target(source, state, player.getUuid(), StringArgumentType.getString(context, "companion"));
        String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
        String token = StringArgumentType.getString(context, "confirmation");
        var server = source.getServer();
        var confirmed = confirmations.consume(player, Operation.REMOVE, companion.id(), token,
                server.getOverworld().getTime(), CompanionSkillState.class);
        if (confirmed.isEmpty() || companion.skills() != confirmed.orElseThrow()) {
            return fail(source, "remove_stale", "This confirmation is no longer valid. Preview the removal again.");
        }
        var removed = state.removeCompanion(server, companion);
        if (removed.isEmpty()) {
            return fail(source, "remove_save_failed", "The server could not save the removal. Borya was kept.");
        }
        BoryaFabric.discardRemoved(server, removed.orElseThrow());
        return tell(source, "removed", "Removed %1$s · %2$s.", companion.name(), modId);
    }

    private static Companion target(ServerCommandSource source, BoryaWorldState state, UUID player, String rawId)
            throws CommandSyntaxException {
        if (source.hasPermissionLevel(2)) {
            return BoryaCompanionIds.resolve(state.registry(), rawId)
                    .flatMap(id -> state.registry().find(id))
                    .orElseThrow(UNKNOWN::create);
        }
        return BoryaCompanionIds.resolve(state.registry(), rawId)
                .flatMap(id -> BoryaSkillMenu.owned(state.registry(), player, id))
                .orElseThrow(BoryaCommands.NO_ACCESS::create);
    }
}
