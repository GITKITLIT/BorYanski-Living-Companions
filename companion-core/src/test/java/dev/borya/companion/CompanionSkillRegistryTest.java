package dev.borya.companion;

import static dev.borya.companion.CompanionSkillRegistry.PurchaseResult.ALREADY_UNLOCKED;
import static dev.borya.companion.CompanionSkillRegistry.PurchaseResult.FORBIDDEN;
import static dev.borya.companion.CompanionSkillRegistry.PurchaseResult.INSUFFICIENT_POINTS;
import static dev.borya.companion.CompanionSkillRegistry.PurchaseResult.PURCHASED;
import static dev.borya.companion.CompanionSkillRegistry.PurchaseResult.UNKNOWN_COMPANION;
import static dev.borya.companion.CompanionSkillRegistry.PurchaseResult.UNKNOWN_SKILL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.borya.companion.CompanionSkillRegistry.PurchaseResult;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

final class CompanionSkillRegistryTest {
    private static final String COMBAT = "test:combat";
    private static final String MINING = "test:mining";

    private final CompanionSkillRegistry registry = new CompanionSkillRegistry(Map.of(COMBAT, 2, MINING, 4));

    @Test
    void purchasingAffectsOnlyTheCompanionIdentifiedByUuid() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        var target = register(alice, 3);
        var alicesOtherCompanion = register(alice, 3);
        var bobsCompanion = register(bob, 3);

        assertEquals(PURCHASED, registry.purchase(alice, target.companionId(), COMBAT));

        var purchased = registry.find(target.companionId()).orElseThrow();
        assertEquals(1, purchased.availablePoints());
        assertEquals(Set.of(COMBAT), purchased.unlockedSkills());
        assertEquals(alicesOtherCompanion, registry.find(alicesOtherCompanion.companionId()).orElseThrow());
        assertEquals(bobsCompanion, registry.find(bobsCompanion.companionId()).orElseThrow());
        assertEquals(PURCHASED, registry.purchase(bob, bobsCompanion.companionId(), COMBAT));
    }

    @Test
    void rejectsPurchasesForSomeoneElsesOrUnownedCompanions() {
        UUID owner = UUID.randomUUID();
        UUID guest = UUID.randomUUID();
        var owned = register(owner, 3);
        var unowned = register(null, 3);

        assertEquals(FORBIDDEN, registry.purchase(guest, owned.companionId(), COMBAT));
        assertEquals(FORBIDDEN, registry.purchase(guest, owned.companionId(), "test:missing"));
        assertEquals(FORBIDDEN, registry.purchase(guest, unowned.companionId(), COMBAT));
        assertEquals(owned, registry.find(owned.companionId()).orElseThrow());
        assertEquals(unowned, registry.find(unowned.companionId()).orElseThrow());
    }

    @Test
    void rejectsMissingSkillsAndInsufficientBalanceUntilServerGrantsPoints() {
        UUID owner = UUID.randomUUID();
        var companion = register(owner, 3);
        UUID companionId = companion.companionId();

        assertEquals(UNKNOWN_COMPANION, registry.purchase(owner, UUID.randomUUID(), COMBAT));
        assertEquals(UNKNOWN_SKILL, registry.purchase(owner, companionId, "test:missing"));
        assertEquals(INSUFFICIENT_POINTS, registry.purchase(owner, companionId, MINING));
        assertEquals(companion, registry.find(companionId).orElseThrow());

        registry.grantPoints(companionId, 1);
        assertEquals(PURCHASED, registry.purchase(owner, companionId, MINING));
        assertEquals(0, registry.find(companionId).orElseThrow().availablePoints());
    }

    @Test
    void concurrentRepeatUnlocksOnceAndChargesOnce() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID companionId = register(owner, 5).companionId();

        var results = purchaseTogether(owner, companionId, COMBAT, COMBAT);

        assertEquals(Set.of(PURCHASED, ALREADY_UNLOCKED), Set.copyOf(results));
        var state = registry.find(companionId).orElseThrow();
        assertEquals(Set.of(COMBAT), state.unlockedSkills());
        assertEquals(3, state.availablePoints());
    }

    @Test
    void concurrentPurchasesOfDifferentSkillsUseTheSameBalance() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID companionId = register(owner, 5).companionId();

        var results = purchaseTogether(owner, companionId, COMBAT, MINING);

        assertEquals(Set.of(PURCHASED, INSUFFICIENT_POINTS), Set.copyOf(results));
        var state = registry.find(companionId).orElseThrow();
        if (results.getFirst() == PURCHASED) {
            assertEquals(Set.of(COMBAT), state.unlockedSkills());
            assertEquals(3, state.availablePoints());
        } else {
            assertEquals(Set.of(MINING), state.unlockedSkills());
            assertEquals(1, state.availablePoints());
        }
    }

    @Test
    void duplicateIdentityAndOverflowLeaveTheOriginalStateIntact() {
        UUID owner = UUID.randomUUID();
        var existing = register(owner, Integer.MAX_VALUE);
        UUID companionId = existing.companionId();
        var duplicate = new CompanionSkillState(companionId, Optional.empty(), 0, Set.of());

        assertThrows(IllegalArgumentException.class, () -> registry.register(duplicate));
        assertThrows(ArithmeticException.class, () -> registry.grantPoints(companionId, 1));
        assertEquals(existing, registry.find(companionId).orElseThrow());
    }

    private CompanionSkillState register(UUID ownerId, int points) {
        var companion = new CompanionSkillState(UUID.randomUUID(), Optional.ofNullable(ownerId), points, Set.of());
        registry.register(companion);
        return companion;
    }

    private List<PurchaseResult> purchaseTogether(UUID owner, UUID companionId, String firstSkill, String secondSkill)
            throws Exception {
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return registry.purchase(owner, companionId, firstSkill);
            });
            var second = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return registry.purchase(owner, companionId, secondSkill);
            });
            return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
    }
}
