package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BoryaRemovalTest {
    @TempDir
    Path world;

    @Test
    void commitsRemovalAndSpawnDenialsTogetherEvenWithAnUnfinishedRevival() throws IOException {
        SharedConstants.createGameVersion();
        var registry = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        UUID owner = UUID.randomUUID();
        var body = new Companion.Entity(UUID.randomUUID(), "minecraft:overworld");
        var companion = registry.createBound(UUID.randomUUID(), owner, Optional.of(owner), "Боря", body);
        var other = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Боря");
        assertTrue(registry.select(owner, companion.id()));
        var state = new BoryaWorldState(registry);
        var site = new BoryaRevival.Site(RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld")),
                new BlockPos(0, 70, 0));
        state.setHome(companion.id(), site);
        assertTrue(registry.recordDeath(companion.id(), new CompanionLives.Death(body.entityId(), "test:fall", 100)));
        var plan = new BoryaRevival.Plan(body.entityId(), Optional.of(site), Optional.of(site));
        state.setRevivalPlan(companion.id(), plan);
        var expected = registry.find(companion.id()).orElseThrow();
        var before = registry.snapshot();
        var invalid = Files.createFile(world.resolve("file-instead-of-directory")).resolve("companions.dat");
        assertTrue(state.removeCompanion(invalid, expected).isEmpty());
        assertEquals(before, state.registry().snapshot());
        assertEquals(Optional.of(plan), state.revivalPlan(companion.id()));
        assertFalse(state.isRemovedEntity(body.entityId()));

        var save = world.resolve("data/boryansk_companions.dat");
        UUID replacement = plan.replacement(companion.id());
        assertEquals(Set.of(body.entityId(), replacement), state.removeCompanion(save, expected).orElseThrow());
        assertTrue(state.removeCompanion(save, expected).isEmpty());
        var payload = NbtIo.readCompressed(save, NbtSizeTracker.of(8 * 1024 * 1024)).getCompound("data");
        var reloaded = BoryaWorldState.read(payload, null);
        assertEquals(state.registry().snapshot(), reloaded.registry().snapshot());
        assertTrue(reloaded.registry().find(companion.id()).isEmpty());
        assertTrue(reloaded.registry().selected(owner).isEmpty());
        assertEquals(other, reloaded.registry().find(other.id()).orElseThrow());
        assertEquals(Set.of(body.entityId(), replacement), reloaded.removedEntities());
        assertTrue(reloaded.home(companion.id()).isEmpty());
        assertTrue(reloaded.revivalPlan(companion.id()).isEmpty());
    }

    @Test
    void removingALiveCompanionKeepsAHistoricalUuidBoundToAnotherCompanion() {
        SharedConstants.createGameVersion();
        var registry = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        UUID owner = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var historical = new Companion.Entity(UUID.randomUUID(), "minecraft:overworld");
        registry.createBound(id, owner, Optional.of(owner), "Боря", historical);
        assertTrue(registry.recordDeath(id, new CompanionLives.Death(historical.entityId(), "test:fall", 100)));
        var plan = new BoryaRevival.Plan(historical.entityId(), Optional.empty(), Optional.empty());
        var current = new Companion.Entity(plan.replacement(id), "minecraft:overworld");
        assertTrue(registry.recordRevival(id, current, CompanionLives.Trigger.AUTOMATIC, 300));
        var other = registry.createBound(UUID.randomUUID(), owner, Optional.of(owner), "Боря", historical);
        var state = new BoryaWorldState(registry);

        var expected = registry.find(id).orElseThrow();
        assertEquals(Set.of(current.entityId()), state.removeCompanion(world.resolve("companions.dat"), expected).orElseThrow());
        assertFalse(state.isRemovedEntity(historical.entityId()));
        assertEquals(Optional.of(other), state.registry().findByEntity(historical.entityId()));
        assertTrue(state.registry().findByEntity(current.entityId()).isEmpty());
    }
}
