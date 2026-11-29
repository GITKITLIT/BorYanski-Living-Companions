package dev.borya.fabric;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.function.UnaryOperator;
import net.minecraft.command.argument.UuidArgumentType;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;

final class BoryaVoiceCommands {
    private BoryaVoiceCommands() {}

    static LiteralArgumentBuilder<ServerCommandSource> command() {
        return literal("voice").then(argument("companion", UuidArgumentType.uuid())
                .executes(context -> apply(context, UnaryOperator.identity()))
                .then(literal("speech")
                        .then(literal("on").executes(context -> apply(context,
                                old -> new BoryaVoiceSettings(true, old.meow(), old.volume()))))
                        .then(literal("off").executes(context -> apply(context,
                                old -> new BoryaVoiceSettings(false, old.meow(), old.volume())))))
                .then(literal("meow")
                        .then(literal("on").executes(context -> apply(context,
                                old -> new BoryaVoiceSettings(old.speech(), true, old.volume()))))
                        .then(literal("off").executes(context -> apply(context,
                                old -> new BoryaVoiceSettings(old.speech(), false, old.volume())))))
                .then(literal("volume").then(argument("percent", IntegerArgumentType.integer(0, 100))
                        .executes(context -> apply(context, old -> new BoryaVoiceSettings(old.speech(), old.meow(),
                                IntegerArgumentType.getInteger(context, "percent")))))));
    }

    private static int apply(CommandContext<ServerCommandSource> context, UnaryOperator<BoryaVoiceSettings> update)
            throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrThrow();
        var server = context.getSource().getServer();
        var state = BoryaWorldState.get(server).orElse(null);
        var id = UuidArgumentType.getUuid(context, "companion");
        var owned = state == null ? null : BoryaSkillMenu.owned(state.registry(), player.getUuid(), id).orElse(null);
        if (owned == null) {
            player.sendMessage(Text.translatable("voice.boryansk.not_owned"), false);
            return 0;
        }
        var previous = state.voice(id);
        var next = update.apply(previous);
        if (!next.equals(previous) && state.setVoice(player.getUuid(), id, next)) {
            BoryaChat.voiceChanged(server, id);
        }
        player.sendMessage(Text.translatable("voice.boryansk.settings", owned.name(),
                flag(next.speech()), flag(next.meow()), next.volume()), false);
        return 1;
    }

    private static Text flag(boolean enabled) {
        return Text.translatable("voice.boryansk." + (enabled ? "on" : "off"));
    }
}
