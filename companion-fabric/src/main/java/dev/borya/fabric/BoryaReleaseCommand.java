package dev.borya.fabric;

import static dev.borya.fabric.BoryaCommands.commandLink;
import static dev.borya.fabric.BoryaCommands.fail;
import static dev.borya.fabric.BoryaCommands.message;
import static dev.borya.fabric.BoryaCommands.resolveOwned;
import static dev.borya.fabric.BoryaCommands.state;
import static dev.borya.fabric.BoryaCommands.tell;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.borya.companion.CompanionSkillState;
import dev.borya.fabric.BoryaCommandConfirmation.Operation;
import net.minecraft.server.command.ServerCommandSource;

final class BoryaReleaseCommand {
    private final BoryaCommandConfirmation confirmations;

    BoryaReleaseCommand(BoryaCommandConfirmation confirmations) {
        this.confirmations = confirmations;
    }

    LiteralArgumentBuilder<ServerCommandSource> command() {
        var confirm = literal("confirm")
                .then(argument("confirmation", StringArgumentType.word()).executes(this::confirm));
        return literal("release")
                .then(argument("companion", StringArgumentType.string()).suggests(BoryaCompanionIds::suggestOwned)
                        .executes(this::preview).then(confirm));
    }

    private int preview(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        var companion = resolveOwned(state, player.getUuid(), StringArgumentType.getString(context, "companion"));
        String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
        long tick = source.getServer().getOverworld().getTime();
        String token = confirmations.issue(player, Operation.RELEASE, companion.id(), companion.skills(), tick,
                BoryaCommandConfirmation.DEFAULT_VALID_TICKS);
        String command = "/boryan release " + BoryaCompanionIds.formatForCommand(modId) + " confirm " + token;
        var link = commandLink(message("release_confirm_action", "Prepare confirmation"), command);
        return tell(source, "release_preview",
                "Release %1$s · %2$s? You will give up ownership and Borya will keep their progress. %3$s",
                companion.name(), modId, link);
    }

    private int confirm(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        var companion = resolveOwned(state, player.getUuid(), StringArgumentType.getString(context, "companion"));
        String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
        String token = StringArgumentType.getString(context, "confirmation");
        long tick = source.getServer().getOverworld().getTime();
        var confirmed = confirmations.consume(player, Operation.RELEASE, companion.id(), token, tick,
                CompanionSkillState.class);
        if (confirmed.isEmpty() || !state.registry().releaseOwnership(player.getUuid(), companion.id(), confirmed.orElseThrow())) {
            return fail(source, "release_stale", "This confirmation is no longer valid. Preview the release again.");
        }
        state.markDirty();
        var released = state.registry().find(companion.id()).orElseThrow();
        return tell(source, "released", "%1$s · %2$s now has no owner.", released.name(), modId);
    }
}
