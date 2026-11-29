package dev.borya.fabric;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.borya.companion.Companion;
import dev.borya.companion.CompanionCard;
import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionProfile;
import dev.borya.companion.CompanionRegistry;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.command.CommandSource;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.command.argument.UuidArgumentType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;

final class BoryaCommands {
    private static final UUID SERVER_CREATOR = new UUID(0, 0);
    private static final SimpleCommandExceptionType WORLD_UNAVAILABLE = new SimpleCommandExceptionType(
            message("world_unavailable", "The companion save is unavailable. See the server log."));
    private static final SimpleCommandExceptionType NO_ACCESS = new SimpleCommandExceptionType(
            message("no_access", "You do not own a companion with that UUID."));

    private BoryaCommands() {}

    static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(literal("boryan").then(BoryaChat.talkCommand()).then(BoryaChat.cloudCommand())
                .then(BoryaChat.voiceConsentCommand()).then(BoryaVoiceCommands.command()).then(registerEntity()).then(summonEntity()).then(grantPoints())
                .then(literal("summon-unowned").requires(source -> source.hasPermissionLevel(2)).then(summonProfile(false)))
                .then(lifeCommands()).then(legacySkillCommands()).then(BoryaTransferCommands.command())
                .then(new BoryaReleaseCommand().command())
                .then(new BoryaRemoveCommand().command())
                .then(BoryaRecallCommand.command())
                .then(literal("bag").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(BoryaCommands::openBag)))
                .then(literal("stop").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(context -> setStopped(context, true))
                        .then(literal("off").executes(context -> setStopped(context, false)))))
                .then(literal("sethome").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(BoryaCommands::setHome)))
                .then(literal("revive").requires(source -> source.hasPermissionLevel(2))
                        .then(argument("companion", UuidArgumentType.uuid()).executes(BoryaCommands::revive)))
                .then(literal("list").executes(BoryaCommands::list))
                .then(literal("info").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(BoryaCommands::info)))
                .then(literal("locate").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(BoryaCommands::locate)))
                .then(literal("rename").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).then(argument("name", StringArgumentType.string())
                                .executes(BoryaCommands::rename))))
                .then(literal("select").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(BoryaCommands::select)))
                .then(literal("buy").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).then(argument("skill", StringArgumentType.word())
                                .suggests((context, builder) -> CommandSource.suggestMatching(BoryaWorldState.SKILL_COSTS.keySet(), builder))
                                .executes(BoryaCommands::buy)))));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> lifeCommands() {
        return literal("lives").then(argument("companion", UuidArgumentType.uuid())
                        .suggests(BoryaCommands::suggestOwned).executes(BoryaCommands::showLives))
                .then(changeLives("set", false)).then(changeLives("add", true))
                .then(literal("policy").requires(source -> source.hasPermissionLevel(2))
                        .then(argument("companion", UuidArgumentType.uuid())
                                .then(literal("limited").then(argument("maximum", IntegerArgumentType.integer(1, 10_000))
                                        .executes(context -> setLifePolicy(context, CompanionLives.Mode.LIMITED,
                                                IntegerArgumentType.getInteger(context, "maximum")))))
                                .then(literal("unlimited").executes(context -> setLifePolicy(context, CompanionLives.Mode.UNLIMITED, 0)))
                                .then(literal("final").executes(context -> setLifePolicy(context, CompanionLives.Mode.FINAL, 1)))
                                .then(literal("admin").executes(context -> setLifePolicy(context, CompanionLives.Mode.ADMIN, 1)))));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> changeLives(String verb, boolean add) {
        return literal(verb).requires(source -> source.hasPermissionLevel(2))
                .then(argument("companion", UuidArgumentType.uuid())
                        .then(argument("count", IntegerArgumentType.integer(1, 10_000))
                                .executes(context -> adjustLives(context, add))));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> registerEntity() {
        return literal("register").requires(source -> source.hasPermissionLevel(2))
                .then(argument("entity", EntityArgumentType.entity()).then(argument("owner", EntityArgumentType.player())
                        .then(argument("name", StringArgumentType.greedyString()).executes(BoryaCommands::bind))));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> grantPoints() {
        return literal("grant").requires(source -> source.hasPermissionLevel(2))
                .then(argument("companion", UuidArgumentType.uuid())
                        .then(argument("points", IntegerArgumentType.integer(1, 4_096)).executes(BoryaCommands::grant)));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> legacySkillCommands() {
        var confirm = literal("confirm").then(argument("checksum", StringArgumentType.word())
                .executes(context -> importLegacySkills(context, StringArgumentType.getString(context, "checksum"))));
        var target = argument("companion", UuidArgumentType.uuid())
                .then(argument("available_points", IntegerArgumentType.integer(0))
                        .executes(context -> importLegacySkills(context, null)).then(confirm));
        return literal("legacy").requires(source -> source.hasPermissionLevel(2))
                .then(literal("import").then(target));
    }

    private static int importLegacySkills(CommandContext<ServerCommandSource> context, String confirmation)
            throws CommandSyntaxException {
        var source = context.getSource();
        var server = source.getServer();
        var state = state(source);
        if (state.registry().hasImportedLegacySkills()) {
            return fail(source, "legacy_already_imported", "This world has already imported its legacy skills.");
        }
        UUID target = id(context);
        var companion = state.registry().find(target).orElse(null);
        if (companion == null || companion.lives().status() != CompanionLives.Status.ALIVE
                || companion.skills().ownerId().isEmpty() || companion.skills().availablePoints() != 0
                || !companion.skills().unlockedSkills().isEmpty()) {
            return fail(source, "legacy_target", "Choose a living companion with an owner, no points, and no unlocked skills.");
        }
        BoryaLegacySkills legacy;
        try {
            legacy = BoryaLegacySkills.read(BoryaWorldState.legacySkillsPath(server));
        } catch (NoSuchFileException error) {
            return fail(source, "legacy_missing", "Put a saved copy of mcfriend_skills.dat at data/%s in this world.",
                    BoryaLegacySkills.INPUT_FILE);
        } catch (IOException | RuntimeException error) {
            return fail(source, "legacy_invalid", "Could not read the legacy skills copy. Use a valid WorldSkills save.");
        }
        int points = IntegerArgumentType.getInteger(context, "available_points");
        if (points == 0 && legacy.unlocks().isEmpty()) {
            return fail(source, "legacy_empty", "The copy has no unlocked skills and you entered zero available points.");
        }
        UUID owner = companion.skills().ownerId().orElseThrow();
        String checksum = legacy.confirmation(target, owner, points);
        if (confirmation == null) {
            tell(source, "legacy_preview", "%1$s · %2$s · available points to import: %3$s · legacy spent: %4$s",
                    companion.name(), target.toString(), points, legacy.spentPoints());
            tell(source, "legacy_owner", "Target owner: %s", owner.toString());
            tell(source, "legacy_keys", "Matched skills: %1$s. Legacy keys kept for later: %2$s.",
                    legacy.unlocks().size() - legacy.archivedUnlocks(), legacy.archivedUnlocks());
            String command = "/boryan legacy import " + target + " " + points + " confirm " + checksum;
            var suggestion = commandLink(Text.literal(command), command);
            return tell(source, "legacy_confirm", "Review the target and balance, then confirm once: %s", suggestion);
        }
        if (!checksum.equals(confirmation)) {
            return fail(source, "legacy_changed", "The copy, target owner, or balance changed. Preview the import again.");
        }
        if (!state.importLegacySkills(server, target, points, legacy.unlocks())) {
            return fail(source, "legacy_save_failed", "The import could not be saved. See the server log before retrying.");
        }
        return tell(source, "legacy_imported", "Saved legacy skills for %1$s · %2$s with %3$s available points.",
                companion.name(), target.toString(), points);
    }

    private static LiteralArgumentBuilder<ServerCommandSource> summonEntity() {
        return literal("summon").requires(source -> source.hasPermissionLevel(2))
                .then(argument("owner", EntityArgumentType.player()).then(summonProfile(true)));
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> summonProfile(boolean hasOwner) {
        return argument("name", StringArgumentType.string()).executes(context -> summon(context, hasOwner, ""))
                .then(argument("prompt", StringArgumentType.string())
                        .executes(context -> summon(context, hasOwner, StringArgumentType.getString(context, "prompt"))));
    }

    private static int bind(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var entity = EntityArgumentType.getEntity(context, "entity");
        var owner = EntityArgumentType.getPlayer(context, "owner").getUuid();
        if (!(entity.getWorld() instanceof ServerWorld world) || !BoryaFabric.isBorya(entity) || !entity.isAlive()) {
            return fail(source, "requires_living_borya", "Select a living Borya from the original mod.");
        }
        var state = state(source);
        if (state.registry().size() >= BoryaWorldState.MAX_REGISTERED) {
            return fail(source, "world_limit", "The world has reached the companion registration limit.");
        }
        if (state.isRemovedEntity(entity.getUuid())) {
            return fail(source, "removed_entity", "This entity belongs to a removed companion.");
        }
        if (state.registry().findByEntity(entity.getUuid()).isPresent()) {
            return fail(source, "already_registered", "This entity has already been registered.");
        }
        Companion companion;
        try {
            companion = addBound(state, source, Optional.of(owner), StringArgumentType.getString(context, "name"), entity, world,
                    CompanionProfile.defaults());
        } catch (IllegalArgumentException error) {
            return fail(source, "registration_failed", "Use a valid name and check the owner's companion limit.");
        }
        return tell(source, "registered", "Registered %1$s with UUID %2$s.", companion.name(), companion.id().toString());
    }

    private static int summon(CommandContext<ServerCommandSource> context, boolean hasOwner, String prompt)
            throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        var owner = hasOwner ? EntityArgumentType.getPlayer(context, "owner") : null;
        var type = BoryaFabric.originalType();
        if (type == null) {
            return fail(source, "original_required", "Summoning requires the original Borya mod.");
        }
        if (state.registry().size() >= BoryaWorldState.MAX_REGISTERED) {
            return fail(source, "world_limit", "The world has reached the companion registration limit.");
        }
        String name;
        CompanionProfile profile;
        try {
            name = Companion.normalizeName(StringArgumentType.getString(context, "name"));
            var defaults = CompanionProfile.defaults();
            var personality = defaults.personality();
            profile = new CompanionProfile(defaults.appearance(), new CompanionProfile.Personality(personality.kindness(),
                    personality.courage(), personality.curiosity(), prompt));
        } catch (IllegalArgumentException error) {
            return fail(source, "invalid_profile", "Check the companion name and personality text.");
        }
        var world = owner == null ? source.getWorld() : owner.getServerWorld();
        var pos = owner == null ? BlockPos.ofFloored(source.getPosition()) : owner.getBlockPos();
        if ((owner != null && !owner.isAlive()) || !world.isInBuildLimit(pos) || !world.getWorldBorder().contains(pos)) {
            return spawnFailed(source, hasOwner);
        }
        var entity = type.create(world, null, pos, SpawnReason.COMMAND, false, false);
        if (!(entity instanceof LivingEntity living) || !BoryaFabric.isBorya(entity) || !world.isSpaceEmpty(living)) {
            return spawnFailed(source, hasOwner);
        }
        living.setCustomName(Text.literal(name));
        if (living instanceof MobEntity mob) {
            mob.setPersistent();
        }
        if (!world.spawnEntity(living)) {
            return spawnFailed(source, hasOwner);
        }
        Companion companion;
        try {
            companion = addBound(state, source, Optional.ofNullable(owner).map(Entity::getUuid), name, living, world, profile);
        } catch (IllegalArgumentException error) {
            living.discard();
            return fail(source, "registration_failed", "Use a valid name and check the owner's companion limit.");
        }
        return hasOwner
                ? tell(source, "registered", "Registered %1$s with UUID %2$s.", companion.name(), companion.id().toString())
                : tell(source, "registered_unowned", "Registered %1$s without an owner · %2$s.",
                        companion.name(), companion.id().toString());
    }

    private static int spawnFailed(ServerCommandSource source, boolean hasOwner) {
        return hasOwner
                ? fail(source, "spawn_failed", "A companion could not appear at the owner's current position.")
                : fail(source, "spawn_unowned_failed", "A companion could not appear at the command's position.");
    }

    private static Companion addBound(BoryaWorldState state, ServerCommandSource source, Optional<UUID> owner, String name,
            Entity entity, ServerWorld world, CompanionProfile profile) {
        var operator = source.getPlayer();
        var companion = state.registry().createBound(UUID.randomUUID(), operator == null ? SERVER_CREATOR : operator.getUuid(),
                owner, name, BoryaFabric.binding(entity, world), profile);
        state.markDirty();
        BoryaFabric.syncName(entity, companion.name());
        return companion;
    }

    private static int grant(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        UUID id = id(context);
        int amount = IntegerArgumentType.getInteger(context, "points");
        if (state.registry().find(id).isEmpty()) {
            return fail(source, "unknown", "The companion UUID was not found.");
        }
        try {
            state.registry().grantPoints(id, amount);
        } catch (ArithmeticException error) {
            return fail(source, "point_limit", "This grant would exceed the point limit.");
        }
        state.markDirty();
        return tell(source, "granted", "Added %1$s points to %2$s.", amount, id.toString());
    }

    private static int list(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var cards = state(source).registry().list(source.getPlayerOrThrow().getUuid(), CompanionCard.Filter.MINE, "", 0, 100);
        if (cards.isEmpty()) {
            return tell(source, "empty", "You have no registered companions.");
        }
        for (var card : cards) {
            if (card.selected()) {
                tell(source, "listed_selected", "%1$s · %2$s (selected)", card.name(), card.companionId().toString());
            } else {
                tell(source, "listed", "%1$s · %2$s", card.name(), card.companionId().toString());
            }
        }
        return cards.size();
    }

    private static int info(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var companion = owned(state(source), source.getPlayerOrThrow().getUuid(), id(context));
        var skills = companion.skills().unlockedSkills().stream().sorted().map(BoryaCommands::skillName).toList();
        tell(source, "details", "%1$s · %2$s · skill points: %3$s", companion.name(), companion.id().toString(),
                companion.skills().availablePoints());
        long experience = companion.experience();
        long toNext = CompanionRegistry.EXPERIENCE_PER_SKILL_POINT - experience % CompanionRegistry.EXPERIENCE_PER_SKILL_POINT;
        tell(source, "experience", "Experience: %1$s · XP until next skill point: %2$s", experience, toNext);
        if (companion.routine().stopped()) {
            tell(source, "stop_status", "Emergency stop is active.");
        }
        if (!skills.isEmpty()) {
            var joined = Text.empty();
            for (var skill : skills) {
                if (!joined.getSiblings().isEmpty()) {
                    joined.append(", ");
                }
                joined.append(skill);
            }
            tell(source, "unlocked", "Unlocked skills: %s", joined);
        }
        return 1;
    }

    private static int select(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        UUID actor = source.getPlayerOrThrow().getUuid();
        var companion = owned(state, actor, id(context));
        state.registry().select(actor, companion.id());
        state.markDirty();
        return tell(source, "selected", "Selected %1$s · %2$s.", companion.name(), companion.id().toString());
    }

    private static int openBag(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var companion = owned(state(source), player.getUuid(), id(context));
        var body = companion.entity().map(binding -> BoryaFabric.loadedBorya(source.getServer(), binding)).orElse(null);
        if (body == null || !BoryaInventoryAccess.withinReach(player, body)) {
            return fail(source, "bag_out_of_reach", "Move closer to your living companion to open the bag.");
        }
        if (!BoryaInventoryAccess.open(player, body)) {
            return fail(source, "bag_unavailable", "The original companion bag could not be opened.");
        }
        return 1;
    }

    private static int setStopped(CommandContext<ServerCommandSource> context, boolean stopped) throws CommandSyntaxException {
        var source = context.getSource();
        var actor = source.getPlayerOrThrow().getUuid();
        var state = state(source);
        var companion = owned(state, actor, id(context));
        if (!BoryaEmergencyStop.setStopped(source.getServer(), state, actor, companion, stopped)) {
            throw NO_ACCESS.create();
        }
        return stopped
                ? tell(source, "stopped", "Emergency stop enabled for %1$s · %2$s.", companion.name(), companion.id().toString())
                : tell(source, "stop_cleared", "Emergency stop cleared for %1$s · %2$s.", companion.name(), companion.id().toString());
    }

    private static int rename(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        UUID actor = source.getPlayerOrThrow().getUuid();
        UUID target = id(context);
        try {
            if (!state.registry().rename(actor, target, StringArgumentType.getString(context, "name"))) {
                throw NO_ACCESS.create();
            }
        } catch (IllegalArgumentException error) {
            return fail(source, "invalid_name", "Use a name with 1 to 64 characters and no control characters.");
        }
        var renamed = state.registry().find(target).orElseThrow();
        state.markDirty();
        renamed.entity().ifPresent(binding -> {
            var loaded = BoryaFabric.loadedBorya(source.getServer(), binding);
            if (loaded != null) {
                BoryaFabric.syncName(loaded, renamed.name());
            }
        });
        return tell(source, "renamed", "Renamed %1$s · %2$s.", renamed.name(), target.toString());
    }

    private static int locate(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var companion = owned(state(source), source.getPlayerOrThrow().getUuid(), id(context));
        var binding = companion.entity().orElse(null);
        String name = companion.name();
        String target = companion.id().toString();
        if (binding == null) {
            return tell(source, "location_inactive", "%1$s · %2$s · %3$s. No active entity.",
                    name, target, lifeStatus(companion.lives().status()));
        }
        var loaded = BoryaFabric.loadedBorya(source.getServer(), binding);
        if (loaded == null) {
            return tell(source, "location_unloaded", "%1$s · %2$s · last known dimension: %3$s. Entity is not loaded.",
                    name, target, binding.dimension());
        }
        var pos = loaded.getBlockPos();
        return tell(source, "location_loaded", "%1$s · %2$s · %3$s · XYZ %4$s %5$s %6$s",
                name, target, binding.dimension(), pos.getX(), pos.getY(), pos.getZ());
    }

    private static int buy(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        var actor = source.getPlayerOrThrow().getUuid();
        UUID target = id(context);
        var initial = owned(state, actor, target);
        String skill = StringArgumentType.getString(context, "skill");
        return switch (state.registry().purchase(actor, target, skill)) {
            case PURCHASED -> {
                state.markDirty();
                int points = state.registry().find(target).orElseThrow().skills().availablePoints();
                yield tell(source, "bought", "%1$s unlocked %2$s. Points left: %3$s.", initial.name(), skillName(skill), points);
            }
            case UNKNOWN_COMPANION -> throw NO_ACCESS.create();
            case FORBIDDEN -> fail(source, "inactive", "This companion cannot learn a skill right now.");
            case UNKNOWN_SKILL -> fail(source, "unknown_skill", "That skill is unavailable.");
            case ALREADY_UNLOCKED -> fail(source, "already_unlocked", "That companion already knows the skill.");
            case INSUFFICIENT_POINTS -> fail(source, "insufficient_points", "That companion needs more skill points.");
        };
    }

    private static int showLives(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        var companion = owned(state, source.getPlayerOrThrow().getUuid(), id(context));
        var lives = companion.lives();
        var remaining = lives.displayedLives();
        Object count = remaining.isPresent() ? remaining.getAsInt() : message("lives_unlimited", "unlimited");
        tell(source, "lives_status", "%1$s · lives: %2$s · %3$s", companion.name(), count, lifeStatus(lives.status()));
        if (!lives.deaths().isEmpty()) {
            tell(source, "last_death", "Last death: %s", lives.deaths().getLast().cause());
        }
        return 1;
    }

    private static Text lifeStatus(CompanionLives.Status status) {
        return switch (status) {
            case ALIVE -> message("life_alive", "alive");
            case REVIVING -> message("life_pending", "waiting to revive");
            case WAITING_FOR_ITEM -> message("life_waiting_item", "waiting for a revival item");
            case WAITING_FOR_ADMIN -> message("life_waiting_admin", "waiting for an operator");
            case ARCHIVED -> message("life_archived", "archived");
        };
    }

    private static int setHome(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        var player = source.getPlayerOrThrow();
        var companion = owned(state, player.getUuid(), id(context));
        var world = player.getServerWorld();
        var pos = player.getBlockPos();
        if (!BoryaRevival.safeColumn(world, pos)) {
            return fail(source, "unsafe_home", "Choose a loaded, clear spot with a solid floor for the companion's home.");
        }
        state.setHome(companion.id(), BoryaRevival.Site.in(world, pos));
        return tell(source, "home_saved", "Saved a home for %s.", companion.name());
    }

    private static int adjustLives(CommandContext<ServerCommandSource> context, boolean add) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        UUID id = id(context);
        int count = IntegerArgumentType.getInteger(context, "count");
        if (!state.registry().adjustLivingCount(id, count, add)) {
            return fail(source, "lives_adjust_failed", "The companion must be alive in limited mode, and the result must fit its maximum.");
        }
        state.markDirty();
        int remaining = state.registry().find(id).orElseThrow().lives().remaining();
        return tell(source, "lives_updated", "Remaining lives: %s.", remaining);
    }

    private static int setLifePolicy(CommandContext<ServerCommandSource> context, CompanionLives.Mode mode, int maximum)
            throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        var policy = new CompanionLives.Policy(mode, maximum, BoryaWorldState.DEFAULT_LIVES.delayTicks());
        if (!state.registry().setInitialLifePolicy(id(context), policy)) {
            return fail(source, "life_policy_failed", "Set the life policy while the companion is alive, before its first death.");
        }
        state.markDirty();
        return tell(source, "life_policy_saved", "Saved the life policy.");
    }

    private static int revive(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var state = state(source);
        var companion = state.registry().find(id(context)).orElse(null);
        if (companion == null) {
            return fail(source, "unknown", "The companion UUID was not found.");
        }
        var trigger = companion.lives().status() == CompanionLives.Status.WAITING_FOR_ADMIN
                ? CompanionLives.Trigger.ADMIN : CompanionLives.Trigger.AUTOMATIC;
        if (!BoryaRevival.attempt(source.getServer(), state, companion, trigger)) {
            return fail(source, "revive_wait", "The companion cannot revive yet. Check its life policy, delay and home.");
        }
        return tell(source, "revived", "%s has revived.", companion.name());
    }

    static CompletableFuture<Suggestions> suggestOwned(CommandContext<ServerCommandSource> context,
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
        var cards = state.orElseThrow().registry().list(player.getUuid(), CompanionCard.Filter.MINE, "", 0, 100);
        return CommandSource.suggestMatching(cards.stream().map(card -> card.companionId().toString()), builder);
    }

    static Companion owned(BoryaWorldState state, UUID actor, UUID id) throws CommandSyntaxException {
        return BoryaSkillMenu.owned(state.registry(), actor, id).orElseThrow(NO_ACCESS::create);
    }

    static BoryaWorldState state(ServerCommandSource source) throws CommandSyntaxException {
        return BoryaWorldState.get(source.getServer()).orElseThrow(WORLD_UNAVAILABLE::create);
    }

    private static UUID id(CommandContext<ServerCommandSource> context) {
        return UuidArgumentType.getUuid(context, "companion");
    }

    private static Text skillName(String skill) {
        return switch (skill) {
            case "combat" -> Text.translatableWithFallback("skill.boryansk.combat", "Combat");
            case "mining" -> Text.translatableWithFallback("skill.boryansk.mining", "Mining");
            default -> Text.literal(skill);
        };
    }

    static int tell(ServerCommandSource source, String key, String fallback, Object... args) {
        source.sendFeedback(() -> message(key, fallback, args), false);
        return 1;
    }

    static int fail(ServerCommandSource source, String key, String fallback, Object... args) {
        source.sendError(message(key, fallback, args));
        return 0;
    }

    static Text message(String key, String fallback, Object... args) {
        return Text.translatableWithFallback("command.boryansk." + key, fallback, args);
    }

    static Text commandLink(Text label, String command) {
        return label.copy().formatted(Formatting.UNDERLINE)
                .styled(style -> style.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command)));
    }
}
