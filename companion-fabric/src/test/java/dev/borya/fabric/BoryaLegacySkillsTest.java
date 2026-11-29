package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.CompanionSnapshotCodec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtInt;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.nbt.NbtString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BoryaLegacySkillsTest {
    @TempDir
    Path world;

    @Test
    void readsOriginalKeysAndBindsTheConfirmationToItsSourceAndRecipient() throws IOException {
        var file = world.resolve(BoryaLegacySkills.INPUT_FILE);
        var data = new NbtCompound();
        data.putInt("очкиБориВзято", 7);
        var opened = new NbtList();
        opened.add(NbtString.of("borya.бой"));
        opened.add(NbtString.of("borya.шахта"));
        opened.add(NbtString.of("mining"));
        opened.add(NbtString.of("mining"));
        data.put("открытые", opened);
        writeSource(file, data);

        var legacy = BoryaLegacySkills.read(file);
        assertEquals(7, legacy.spentPoints());
        assertEquals(Set.of("combat", "mining", "legacy:mining"), legacy.unlocks());
        assertEquals(1, legacy.archivedUnlocks());
        UUID target = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        String checksum = legacy.confirmation(target, owner, 2);
        assertEquals(checksum, BoryaLegacySkills.read(file).confirmation(target, owner, 2));
        assertNotEquals(checksum, legacy.confirmation(target, owner, 3));
        assertNotEquals(checksum, legacy.confirmation(UUID.randomUUID(), owner, 2));
        assertNotEquals(checksum, legacy.confirmation(target, UUID.randomUUID(), 2));

        data.putLong("прожито", 9_432);
        writeSource(file, data);
        assertNotEquals(checksum, BoryaLegacySkills.read(file).confirmation(target, owner, 2));
        data.putInt("очкиБориВзято", -1);
        writeSource(file, data);
        assertThrows(IllegalArgumentException.class, () -> BoryaLegacySkills.read(file));

        data.putInt("очкиБориВзято", 0);
        var malformed = new NbtList();
        malformed.add(NbtInt.of(1));
        data.put("открытые", malformed);
        writeSource(file, data);
        assertThrows(IllegalArgumentException.class, () -> BoryaLegacySkills.read(file));
    }

    @Test
    void writesBalanceAndImportFlagTogetherAndLeavesTheLiveRegistryIntactOnFailure() throws IOException {
        SharedConstants.createGameVersion();
        var registry = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        var first = create(registry);
        var second = create(registry);
        var state = new BoryaWorldState(registry);
        state.markDirty();
        var nonDirectory = Files.createFile(world.resolve("file-instead-of-directory"));
        var unlocked = Set.of("combat", "legacy:unknown.skill");

        assertFalse(state.importLegacySkills(nonDirectory.resolve("companions.dat"), first, 2, unlocked));
        assertFalse(state.registry().hasImportedLegacySkills());
        assertEquals(0, state.registry().find(first).orElseThrow().skills().availablePoints());
        assertTrue(state.isDirty());

        var save = world.resolve("data/boryansk_companions.dat");
        assertTrue(state.importLegacySkills(save, first, 2, unlocked));
        assertFalse(state.isDirty());
        assertEquals(2, state.registry().find(first).orElseThrow().skills().availablePoints());
        assertFalse(state.importLegacySkills(save, second, 2, unlocked));

        var payload = NbtIo.readCompressed(save, NbtSizeTracker.of(8 * 1024 * 1024)).getCompound("data");
        var snapshot = CompanionSnapshotCodec.decode(payload.getByteArray("registry"));
        var restarted = CompanionRegistry.restore(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16, snapshot);
        assertTrue(restarted.hasImportedLegacySkills());
        assertEquals(unlocked, restarted.find(first).orElseThrow().skills().unlockedSkills());
        assertEquals(2, restarted.find(first).orElseThrow().skills().availablePoints());
        assertEquals(0, restarted.find(second).orElseThrow().skills().availablePoints());
        assertFalse(restarted.importLegacySkills(second, 2, unlocked));
    }

    private static UUID create(CompanionRegistry registry) {
        UUID owner = UUID.randomUUID();
        return registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Боря").id();
    }

    private static void writeSource(Path file, NbtCompound data) throws IOException {
        var root = new NbtCompound();
        root.putInt("DataVersion", 3955);
        root.put("data", data);
        NbtIo.writeCompressed(root, file);
    }
}
