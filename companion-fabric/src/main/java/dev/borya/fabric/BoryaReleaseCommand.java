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
import java.util.UUID;
import net.minecraft.command.argument.UuidArgumentType;
import net.minecraft.server.command.ServerCommandSource;

final class BoryaReleaseCommand {
    private final BoryaCommandConfirmation confirmations = new BoryaCommandConfirmation();

    LiteralArgumentBuilder<ServerCommandSource> command() {
        var confirm = literal("confirm").then(argument("confirmation", UuidArgumentType.uuid()).executes(this::confirm));
        return literal("release").then(argument("companion", UuidArgumentType.uuid()).suggests(BoryaCommands::suggestOwned)
                .executes(this::preview).then(confirm));
    }

    private int preview(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        UUID target = UuidArgumentType.getUuid(context, "companion");
        var companion = owned(state(source), player.getUuid(), target);
        long tick = source.getServer().getOverworld().getTime();
        var confirmation = confirmations.issue(player.networkHandler, companion.skills(), tick);
        String command = "/boryan release " + target + " confirm " + confirmation;
        var link = commandLink(message("release_confirm_action", "Prepare confirmation"), command);
        return tell(source, "release_preview", "Release %1$s · %2$s? You will give up ownership and Borya will keep their progress. %3$s",
                companion.name(), target.toString(), link);
    }

    private int confirm(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        UUID target = UuidArgumentType.getUuid(context, "companion");
        UUID id = UuidArgumentType.getUuid(context, "confirmation");
        long tick = source.getServer().getOverworld().getTime();
        var confirmed = confirmations.consume(player.networkHandler, target, id, tick);
        if (confirmed.isEmpty()) {
            return fail(source, "release_stale", "This confirmation is no longer valid. Preview the release again.");
        }
        var state = state(source);
        if (!state.registry().releaseOwnership(player.getUuid(), target, confirmed.orElseThrow())) {
            return fail(source, "release_stale", "This confirmation is no longer valid. Preview the release again.");
        }
        state.markDirty();
        var released = state.registry().find(target).orElseThrow();
        return tell(source, "released", "%1$s · %2$s now has no owner.", released.name(), target.toString());
    }
}
