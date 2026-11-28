package dev.borya.fabric;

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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.nbt.NbtIo;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;
import net.minecraft.world.PersistentState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaWorldState extends PersistentState {
    private static final Logger LOGGER = LoggerFactory.getLogger("boryansk");
    private static final String SAVE_ID = "boryansk_companions";
    private static final String PAYLOAD = "registry";
    private static final int MAX_PER_OWNER = 16;
    static final int MAX_REGISTERED = 1_024;
    static final Map<String, Integer> SKILL_COSTS = Map.of("combat", 1, "mining", 1);
    static final CompanionLives.Policy DEFAULT_LIVES = CompanionLives.Policy.nineLives(200);
    private static final Type<BoryaWorldState> TYPE = new Type<>(
            () -> new BoryaWorldState(new CompanionRegistry(SKILL_COSTS, DEFAULT_LIVES, MAX_PER_OWNER)),
            BoryaWorldState::read, null);

    private final CompanionRegistry registry;
    private final Map<UUID, BoryaRevival.Site> homes = new HashMap<>();
    private final Map<UUID, BoryaRevival.Plan> plans = new HashMap<>();
    private int revivalCursor;
    private boolean saveFailureReported;

    private BoryaWorldState(CompanionRegistry registry) {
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

    boolean checkpoint(MinecraftServer server) {
        save(savePath(server).toFile(), server.getRegistryManager());
        return !isDirty();
    }

    private static BoryaWorldState read(NbtCompound nbt, RegistryWrapper.WrapperLookup registries) {
        if (!nbt.contains(PAYLOAD, NbtElement.BYTE_ARRAY_TYPE)) {
            throw new IllegalArgumentException("Missing Boryanski registry payload");
        }
        var snapshot = CompanionSnapshotCodec.decode(nbt.getByteArray(PAYLOAD));
        var state = new BoryaWorldState(CompanionRegistry.restore(SKILL_COSTS, DEFAULT_LIVES, MAX_PER_OWNER, snapshot));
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
        nbt.putByteArray(PAYLOAD, CompanionSnapshotCodec.encode(registry.snapshot()));
        var savedHomes = new NbtCompound();
        homes.forEach((id, home) -> savedHomes.put(id.toString(), home.write()));
        nbt.put("homes", savedHomes);
        var savedPlans = new NbtCompound();
        plans.forEach((id, plan) -> savedPlans.put(id.toString(), plan.write()));
        nbt.put("revivals", savedPlans);
        return nbt;
    }

    @Override
    public void save(File file, RegistryWrapper.WrapperLookup registries) {
        if (!isDirty()) {
            return;
        }
        try {
            var root = NbtHelper.putDataVersion(new NbtCompound());
            root.put("data", writeNbt(new NbtCompound(), registries));
            replaceSave(file.toPath().toAbsolutePath(), root);
            setDirty(false);
            saveFailureReported = false;
        } catch (IOException | RuntimeException error) {
            if (!saveFailureReported) {
                LOGGER.error("Could not write the Boryanski world state. Revivals wait for a durable save.", error);
                saveFailureReported = true;
            }
        }
    }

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
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
