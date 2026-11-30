package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.CompanionSnapshotCodec;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.nbt.NbtIo;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.WorldSavePath;
import net.minecraft.world.PersistentState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaWorldState extends PersistentState {
    private static final Logger LOGGER = LoggerFactory.getLogger("boryansk");
    private static final String SAVE_ID = "boryansk_companions";
    private static final String PAYLOAD = "registry";
    private static final String REMOVED_ENTITIES = "removed_entities";
    private static final int MAX_PER_OWNER = 16;
    static final int MAX_REGISTERED = 1_024;
    static final Map<String, Integer> SKILL_COSTS = Map.of("combat", 1, "mining", 1);
    static final CompanionLives.Policy DEFAULT_LIVES = CompanionLives.Policy.nineLives(200);
    private static final Type<BoryaWorldState> TYPE = new Type<>(
            () -> new BoryaWorldState(new CompanionRegistry(SKILL_COSTS, DEFAULT_LIVES, MAX_PER_OWNER)),
            BoryaWorldState::read, null);

    private CompanionRegistry registry;
    private final BoryaActivityExperience activityExperience = new BoryaActivityExperience();
    private final Map<UUID, BoryaVoiceSettings> voices = new HashMap<>();
    private final Map<UUID, BoryaRevival.Site> homes = new HashMap<>();
    private final Map<UUID, BoryaRevival.Plan> plans = new HashMap<>();
    private final Set<UUID> removedEntities = new HashSet<>();
    private final Map<ServerPlayerEntity, Long> transferNotices = new WeakHashMap<>();
    private int revivalCursor;
    private boolean saveFailureReported;

    BoryaWorldState(CompanionRegistry registry) {
        this.registry = registry;
    }

    static Optional<BoryaWorldState> get(MinecraftServer server) {
        var overworld = server.getOverworld();
        if (overworld == null) {
            return Optional.empty();
        }
        var states = overworld.getPersistentStateManager();
        var loaded = states.get(TYPE, SAVE_ID);
        if (loaded != null) {
            return Optional.of(loaded);
        }
        // A failed read is also returned as null. Keep an unreadable save intact instead of replacing it.
        var file = savePath(server);
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        return Optional.of(states.getOrCreate(TYPE, SAVE_ID));
    }

    CompanionRegistry registry() {
        return registry;
    }

    BoryaActivityExperience activityExperience() {
        return activityExperience;
    }

    boolean allowTransferNotice(ServerPlayerEntity recipient, long tick) {
        var previous = transferNotices.get(recipient);
        if (previous != null && tick >= previous && tick - previous < 20) {
            return false;
        }
        transferNotices.put(recipient, tick);
        return true;
    }

    BoryaVoiceSettings voice(UUID companionId) {
        return voices.getOrDefault(companionId, BoryaVoiceSettings.DEFAULT);
    }

    boolean setVoice(UUID owner, UUID companionId, BoryaVoiceSettings settings) {
        if (BoryaSkillMenu.owned(registry, owner, companionId).isEmpty()) {
            return false;
        }
        if (!settings.equals(voice(companionId))) {
            if (settings.equals(BoryaVoiceSettings.DEFAULT)) {
                voices.remove(companionId);
            } else {
                voices.put(companionId, settings);
            }
            markDirty();
        }
        return true;
    }

    Optional<BoryaRevival.Site> home(UUID companionId) {
        return Optional.ofNullable(homes.get(companionId));
    }

    void setHome(UUID companionId, BoryaRevival.Site home) {
        if (!home.equals(homes.put(companionId, home))) {
            markDirty();
        }
    }

    Optional<BoryaRevival.Plan> revivalPlan(UUID companionId) {
        return Optional.ofNullable(plans.get(companionId));
    }

    void setRevivalPlan(UUID companionId, BoryaRevival.Plan plan) {
        plans.put(companionId, plan);
        markDirty();
    }

    void clearRevivalPlan(UUID companionId) {
        if (plans.remove(companionId) != null) {
            markDirty();
        }
    }

    List<UUID> nextAutomaticRevivalBatch(int limit) {
        var waiting = registry.awaitingAutomaticRevival();
        if (waiting.isEmpty()) {
            revivalCursor = 0;
            return List.of();
        }
        var batch = new ArrayList<UUID>();
        int start = revivalCursor % waiting.size();
        for (int offset = 0; offset < Math.min(limit, waiting.size()); offset++) {
            batch.add(waiting.get((start + offset) % waiting.size()));
        }
        revivalCursor = (start + batch.size()) % waiting.size();
        return batch;
    }

    private static Path savePath(MinecraftServer server) {
        return server.getSavePath(WorldSavePath.ROOT).resolve("data").resolve(SAVE_ID + ".dat");
    }

    static Path legacySkillsPath(MinecraftServer server) {
        return savePath(server).resolveSibling(BoryaLegacySkills.INPUT_FILE);
    }

    boolean importLegacySkills(MinecraftServer server, UUID target, int points, Set<String> unlocked) {
        return importLegacySkills(savePath(server), target, points, unlocked);
    }

    boolean importLegacySkills(Path file, UUID target, int points, Set<String> unlocked) {
        // Publish the new ledger to the server only after the ledger and the one-time flag reach disk together.
        var candidate = CompanionRegistry.restore(SKILL_COSTS, DEFAULT_LIVES, MAX_PER_OWNER, registry.snapshot());
        if (!candidate.importLegacySkills(target, points, unlocked) || !persist(file, candidate)) {
            return false;
        }
        registry = candidate;
        setDirty(false);
        return true;
    }

    boolean checkpoint(MinecraftServer server) {
        save(savePath(server).toFile(), server.getRegistryManager());
        return !isDirty();
    }

    boolean isRemovedEntity(UUID id) {
        return removedEntities.contains(id);
    }

    Set<UUID> removedEntities() {
        return Set.copyOf(removedEntities);
    }

    Optional<Set<UUID>> removeCompanion(MinecraftServer server, Companion companion) {
        return removeCompanion(savePath(server), companion);
    }

    Optional<Set<UUID>> removeCompanion(Path file, Companion companion) {
        var live = registry.find(companion.id()).orElse(null);
        if (live == null || live.skills() != companion.skills()) {
            return Optional.empty();
        }
        var candidate = CompanionRegistry.restore(SKILL_COSTS, DEFAULT_LIVES, MAX_PER_OWNER, registry.snapshot());
        if (!candidate.removeCompanion(live.id(), live.skills())) {
            return Optional.empty();
        }
        var entities = new HashSet<UUID>();
        live.entity().ifPresent(binding -> entities.add(binding.entityId()));
        var deaths = live.lives().deaths();
        deaths.forEach(death -> entities.add(death.entityId()));
        if (!deaths.isEmpty()) {
            var plan = plans.getOrDefault(live.id(),
                    new BoryaRevival.Plan(deaths.getLast().entityId(), Optional.empty(), Optional.empty()));
            entities.add(plan.replacement(live.id()));
        }
        entities.removeIf(id -> candidate.findByEntity(id).isPresent());
        var removal = new Removal(live.id(), Set.copyOf(entities));
        if (!persist(file, candidate, removal)) {
            return Optional.empty();
        }
        registry = candidate;
        homes.remove(live.id());
        voices.remove(live.id());
        plans.remove(live.id());
        removedEntities.addAll(removal.entities());
        setDirty(false);
        return Optional.of(removal.entities());
    }

    static BoryaWorldState read(NbtCompound nbt, RegistryWrapper.WrapperLookup registries) {
        if (!nbt.contains(PAYLOAD, NbtElement.BYTE_ARRAY_TYPE)) {
            throw new IllegalArgumentException("Missing Boryanski registry payload");
        }
        var snapshot = CompanionSnapshotCodec.decode(nbt.getByteArray(PAYLOAD));
        var state = new BoryaWorldState(CompanionRegistry.restore(SKILL_COSTS, DEFAULT_LIVES, MAX_PER_OWNER, snapshot));
        if (state.registry.idsMigrated()) {
            // Companions saved before mod IDs received their permanent IDs on load; persist version 2 on next save.
            state.markDirty();
        }
        if (nbt.contains(REMOVED_ENTITIES)) {
            state.readRemovedEntities(nbt);
        }
        if (nbt.contains("voices")) {
            var savedVoices = compound(nbt, "voices");
            if (savedVoices.getSize() > MAX_REGISTERED) {
                throw new IllegalArgumentException("Too many companion voice settings");
            }
            for (String key : savedVoices.getKeys()) {
                UUID id = state.savedCompanion(key);
                state.voices.put(id, BoryaVoiceSettings.read(compound(savedVoices, key)));
            }
        }
        if (nbt.contains("homes")) {
            var savedHomes = compound(nbt, "homes");
            for (String key : savedHomes.getKeys()) {
                UUID id = state.savedCompanion(key);
                state.homes.put(id, BoryaRevival.Site.read(compound(savedHomes, key)));
            }
        }
        if (nbt.contains("revivals")) {
            var savedPlans = compound(nbt, "revivals");
            for (String key : savedPlans.getKeys()) {
                UUID id = state.savedCompanion(key);
                var companion = state.registry.find(id).orElseThrow();
                var plan = BoryaRevival.Plan.read(compound(savedPlans, key));
                var deaths = companion.lives().deaths();
                if (companion.entity().isPresent() || deaths.isEmpty()
                        || !deaths.getLast().entityId().equals(plan.previousEntity())) {
                    throw new IllegalArgumentException("Revival plan does not match the companion's latest death");
                }
                state.plans.put(id, plan);
            }
        }
        return state;
    }

    private void readRemovedEntities(NbtCompound nbt) {
        if (!nbt.contains(REMOVED_ENTITIES, NbtElement.LONG_ARRAY_TYPE)) {
            throw new IllegalArgumentException("Invalid removed entity list");
        }
        var values = nbt.getLongArray(REMOVED_ENTITIES);
        if (values.length % 2 != 0) {
            throw new IllegalArgumentException("Incomplete removed entity UUID");
        }
        for (int i = 0; i < values.length; i += 2) {
            var id = new UUID(values[i], values[i + 1]);
            if (registry.findByEntity(id).isPresent() || !removedEntities.add(id)) {
                throw new IllegalArgumentException("Conflicting removed entity UUID");
            }
        }
    }

    private UUID savedCompanion(String key) {
        UUID id = UUID.fromString(key);
        if (registry.find(id).isEmpty()) {
            throw new IllegalArgumentException("Unknown companion in the revival save");
        }
        return id;
    }

    static NbtCompound compound(NbtCompound source, String key) {
        if (!source.contains(key, NbtElement.COMPOUND_TYPE)) {
            throw new IllegalArgumentException("Missing compound in the companion save");
        }
        return source.getCompound(key);
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup registries) {
        return writeSnapshot(nbt, registry, null);
    }

    private NbtCompound writeSnapshot(NbtCompound nbt, CompanionRegistry source, Removal removal) {
        nbt.putByteArray(PAYLOAD, CompanionSnapshotCodec.encode(source.snapshot()));
        UUID removed = removal == null ? null : removal.companionId();
        if (!voices.isEmpty()) {
            var savedVoices = new NbtCompound();
            voices.forEach((id, settings) -> {
                if (!id.equals(removed)) {
                    savedVoices.put(id.toString(), settings.write());
                }
            });
            if (!savedVoices.isEmpty()) {
                nbt.put("voices", savedVoices);
            }
        }
        var savedHomes = new NbtCompound();
        homes.forEach((id, home) -> {
            if (!id.equals(removed)) {
                savedHomes.put(id.toString(), home.write());
            }
        });
        nbt.put("homes", savedHomes);
        var savedPlans = new NbtCompound();
        plans.forEach((id, plan) -> {
            if (!id.equals(removed)) {
                savedPlans.put(id.toString(), plan.write());
            }
        });
        nbt.put("revivals", savedPlans);
        Set<UUID> blocked = removedEntities;
        if (removal != null) {
            blocked = new HashSet<>(removedEntities);
            blocked.addAll(removal.entities());
        }
        if (!blocked.isEmpty()) {
            var values = new long[blocked.size() * 2];
            int index = 0;
            for (var id : blocked.stream().sorted().toList()) {
                values[index++] = id.getMostSignificantBits();
                values[index++] = id.getLeastSignificantBits();
            }
            nbt.putLongArray(REMOVED_ENTITIES, values);
        }
        return nbt;
    }

    @Override
    public void save(File file, RegistryWrapper.WrapperLookup registries) {
        if (isDirty() && persist(file.toPath(), registry)) {
            setDirty(false);
        }
    }

    private boolean persist(Path file, CompanionRegistry source) {
        return persist(file, source, null);
    }

    private boolean persist(Path file, CompanionRegistry source, Removal removal) {
        try {
            var root = NbtHelper.putDataVersion(new NbtCompound());
            root.put("data", writeSnapshot(new NbtCompound(), source, removal));
            replaceSave(file.toAbsolutePath(), root);
            saveFailureReported = false;
            return true;
        } catch (IOException | RuntimeException error) {
            if (!saveFailureReported) {
                LOGGER.error("Could not write the Boryanski world state.", error);
                saveFailureReported = true;
            }
            return false;
        }
    }

    private record Removal(UUID companionId, Set<UUID> entities) {}

    private static void replaceSave(Path file, NbtCompound root) throws IOException {
        var directory = file.getParent();
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, SAVE_ID + '-', ".tmp");
        try {
            NbtIo.writeCompressed(root, temporary);
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException | RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }
}
