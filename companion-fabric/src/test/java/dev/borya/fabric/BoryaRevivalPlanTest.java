package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

final class BoryaRevivalPlanTest {
    @Test
    void aRestartKeepsTheExactTargetAndReplacementUuid() {
        var dimension = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));
        var lastDeath = new BoryaRevival.Site(dimension, new BlockPos(-32, 67, -1));
        var destination = new BoryaRevival.Site(dimension, new BlockPos(-34, 70, -3));
        UUID companion = UUID.randomUUID();
        UUID previous = UUID.randomUUID();
        var plan = new BoryaRevival.Plan(previous, Optional.of(lastDeath), Optional.empty()).at(destination);

        var restored = BoryaRevival.Plan.read(plan.write());
        assertEquals(plan, restored);
        assertEquals(plan.replacement(companion), restored.replacement(companion));
        assertNotEquals(previous, restored.replacement(companion));
        assertNotEquals(companion, restored.replacement(companion));
        var laterDeath = new BoryaRevival.Plan(restored.replacement(companion), Optional.of(lastDeath), Optional.empty());
        assertNotEquals(plan.replacement(companion), laterDeath.replacement(companion));
    }

    @Test
    void refusesIncompleteRecoveryData() {
        assertThrows(IllegalArgumentException.class, () -> BoryaRevival.Plan.read(new NbtCompound()));
        var invalid = new NbtCompound();
        invalid.putString("dimension", "minecraft:overworld");
        assertThrows(IllegalArgumentException.class, () -> BoryaRevival.Site.read(invalid));
    }
}
