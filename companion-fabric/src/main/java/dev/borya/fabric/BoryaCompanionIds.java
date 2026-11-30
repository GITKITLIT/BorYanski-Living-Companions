package dev.borya.fabric;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.borya.companion.CompanionCard;
import dev.borya.companion.CompanionIds;
import dev.borya.companion.CompanionRegistry;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;

/**
 * Unified server-side helper for permanent user-facing companion mod IDs ({@code Botya1}, {@code Мурка2},
 * {@code Борянский хан3}). Internal UUIDs must never be formatted for player UI, chat, errors, or completions.
 */
public final class BoryaCompanionIds {
    private static final UUID SYSTEM_VIEWER = new UUID(0, 0);

    private BoryaCompanionIds() {}

    /** Returns the companion's mod ID, or an empty string if missing (never falls back to a raw UUID). */
    public static String displayId(CompanionRegistry registry, UUID companionId) {
        if (registry == null || companionId == null) {
            return "";
        }
        return registry.modId(companionId).orElse("");
    }

    public static String requireModId(CompanionRegistry registry, UUID companionId) {
        return registry.modId(companionId)
                .orElseThrow(() -> new IllegalStateException("Missing mod ID for registered companion"));
    }

    /** Resolves user-typed mod ID (quoted or unquoted, case/space/NFC-insensitive) to internal UUID. */
    public static Optional<UUID> resolve(CompanionRegistry registry, String rawInput) {
        if (registry == null || rawInput == null) {
            return Optional.empty();
        }
        return registry.resolve(unwrapInput(rawInput));
    }

    /** Strips one balanced pair of Brigadier quotes if present; otherwise returns the input intact. */
    public static String unwrapInput(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.strip();
        if (trimmed.length() >= 2 && (trimmed.charAt(0) == '"' || trimmed.charAt(0) == '\'')) {
            var reader = new StringReader(trimmed);
            try {
                String unquoted = reader.readString();
                reader.skipWhitespace();
                if (!reader.canRead()) {
                    return unquoted;
                }
            } catch (CommandSyntaxException ignored) {
                return trimmed;
            }
        }
        return trimmed;
    }

    /** Formats a mod ID as a Brigadier argument, quoting whenever non-ASCII, spaces, or special chars appear. */
    public static String formatForCommand(String modId) {
        if (modId == null || modId.isEmpty()) {
            return "\"\"";
        }
        return isSimpleUnquoted(modId)
                ? modId
                : '"' + modId.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    static boolean isSimpleUnquoted(String value) {
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            boolean allowed = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || c == '_' || c == '-' || c == '.' || c == '+';
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    static CompletableFuture<Suggestions> suggestOwned(CommandContext<ServerCommandSource> context,
            SuggestionsBuilder builder) {
        return suggestFiltered(context, builder, CompanionCard.Filter.MINE);
    }

    static CompletableFuture<Suggestions> suggestVisible(CommandContext<ServerCommandSource> context,
            SuggestionsBuilder builder) {
        var filter = context.getSource().hasPermissionLevel(2) ? CompanionCard.Filter.ALL : CompanionCard.Filter.MINE;
        return suggestFiltered(context, builder, filter);
    }

    static CompletableFuture<Suggestions> suggestAll(CommandContext<ServerCommandSource> context,
            SuggestionsBuilder builder) {
        return suggestFiltered(context, builder, CompanionCard.Filter.ALL);
    }

    static CompletableFuture<Suggestions> suggestCandidates(CompanionRegistry registry, Collection<UUID> candidates,
            SuggestionsBuilder builder) {
        String prefix = suggestionPrefix(builder.getRemaining());
        List<String> matches = registry.suggestModIds(candidates, prefix, 100);
        return suggestFormatted(matches, builder);
    }

    private static CompletableFuture<Suggestions> suggestFiltered(CommandContext<ServerCommandSource> context,
            SuggestionsBuilder builder, CompanionCard.Filter filter) {
        var source = context.getSource();
        var player = source.getPlayer();
        if (filter == CompanionCard.Filter.MINE && player == null) {
            return builder.buildFuture();
        }
        var state = BoryaWorldState.get(source.getServer());
        if (state.isEmpty()) {
            return builder.buildFuture();
        }
        UUID viewer = player != null ? player.getUuid() : SYSTEM_VIEWER;
        String prefix = suggestionPrefix(builder.getRemaining());
        List<String> matches = state.orElseThrow().registry().suggestModIds(viewer, filter, prefix, 100);
        return suggestFormatted(matches, builder);
    }

    static String suggestionPrefix(String remaining) {
        if (remaining == null || remaining.isEmpty()) {
            return "";
        }
        char first = remaining.charAt(0);
        if (first == '"' || first == '\'') {
            var unescaped = new StringBuilder(remaining.length());
            boolean escaped = false;
            for (int index = 1; index < remaining.length(); index++) {
                char c = remaining.charAt(index);
                if (escaped) {
                    unescaped.append(c);
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == first) {
                    break;
                } else {
                    unescaped.append(c);
                }
            }
            return unescaped.toString();
        }
        return remaining;
    }

    static CompletableFuture<Suggestions> suggestFormatted(List<String> modIds, SuggestionsBuilder builder) {
        for (String modId : modIds) {
            builder.suggest(formatForCommand(modId));
        }
        return builder.buildFuture();
    }

    /** Resolves a player's display name without ever exposing a raw player UUID. */
    static String playerName(MinecraftServer server, UUID playerId) {
        if (server == null || playerId == null) {
            return "unknown";
        }
        var online = server.getPlayerManager().getPlayer(playerId);
        if (online != null) {
            return online.getGameProfile().getName();
        }
        var cache = server.getUserCache();
        if (cache != null) {
            var profile = cache.getByUuid(playerId);
            if (profile.isPresent()) {
                return profile.get().getName();
            }
        }
        return "offline";
    }
}
