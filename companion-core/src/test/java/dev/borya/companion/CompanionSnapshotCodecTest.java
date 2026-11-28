package dev.borya.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CompanionSnapshotCodecTest {
    private static final Map<String, Integer> COSTS = Map.of("combat", 1);
    private static final CompanionLives.Policy LIVES = CompanionLives.Policy.nineLives(200);

    @Test
    void restoresBoundAndUnownedCompanionsWithIndependentSkills() {
        var registry = new CompanionRegistry(COSTS, LIVES, 16);
        UUID owner = UUID.randomUUID();
        var origin = new Companion.Entity(UUID.randomUUID(), "minecraft:the_nether");
        var first = registry.createBound(UUID.randomUUID(), owner, Optional.of(owner), "Боря", origin);
        var second = registry.create(UUID.randomUUID(), owner, Optional.empty(), "Боря");
        assertTrue(registry.importLegacySkills(first.id(), 4, Set.of("old_skill")));
        assertEquals(CompanionSkillRegistry.PurchaseResult.PURCHASED, registry.purchase(owner, first.id(), "combat"));
        assertTrue(registry.select(owner, first.id()));
        assertTrue(registry.setEmergencyStop(owner, first.id(), true));

        var snapshot = CompanionSnapshotCodec.decode(CompanionSnapshotCodec.encode(registry.snapshot()));
        var restored = CompanionRegistry.restore(COSTS, LIVES, 16, snapshot);

        assertEquals(registry.snapshot(), restored.snapshot());
        assertEquals(first.id(), restored.findByEntity(origin.entityId()).orElseThrow().id());
        assertEquals(first.id(), restored.selected(owner).orElseThrow().companionId());
        assertEquals(3, restored.find(first.id()).orElseThrow().skills().availablePoints());
        assertTrue(restored.find(second.id()).orElseThrow().skills().ownerId().isEmpty());
        assertFalse(restored.importLegacySkills(second.id(), 4, Set.of("old_skill")));
    }

    @Test
    void rejectsIncompleteDuplicateAndTrailingData() {
        assertInvalid("""
                {"version":1,"companions":[],"selections":{}}
                """);
        assertInvalid("""
                {"version":1,"version":1,"companions":[],"selections":{},"legacySkillsImported":false}
                """);
        assertInvalid("""
                {"version":1,"companions":[],"selections":{},"legacySkillsImported":false} {}
                """);
    }

    private static void assertInvalid(String json) {
        assertThrows(IllegalArgumentException.class,
                () -> CompanionSnapshotCodec.decode(json.getBytes(StandardCharsets.UTF_8)));
    }
}
