package dev.borya.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

final class CompanionRegistryTest {
    private static final String COMBAT = "test:combat";
    private static final String OVERWORLD = "minecraft:overworld";
    private static final Map<String, Integer> COSTS = Map.of(COMBAT, 2);
    private static final CompanionLives.Policy DEFAULT_POLICY = CompanionLives.Policy.nineLives(10);

    @Test
    void rosterPreservesDistinctIdentitiesAndImportsLegacySkillsOnlyOnce() {
        var registry = registry();
        UUID owner = UUID.randomUUID();
        var first = create(registry, owner);
        var second = create(registry, owner);
        assertThrows(IllegalArgumentException.class, () -> create(registry, owner));

        var entity = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertFalse(registry.bindEntity(first.id(), new Companion.Entity(first.id(), OVERWORLD)));
        assertTrue(registry.bindEntity(first.id(), entity));
        assertFalse(registry.bindEntity(second.id(), entity));
        var moved = new Companion.Entity(entity.entityId(), "minecraft:the_nether");
        assertTrue(registry.bindEntity(first.id(), moved));
        assertFalse(registry.bindEntity(first.id(), new Companion.Entity(UUID.randomUUID(), OVERWORLD)));
        registry.grantExperience(first.id(), 24);
        assertTrue(registry.importLegacySkills(first.id(), 5, Set.of(COMBAT)));

        var restored = restore(registry);
        assertEquals(registry.snapshot(), restored.snapshot());
        assertFalse(restored.importLegacySkills(second.id(), 5, Set.of(COMBAT)));
        var firstState = restored.find(first.id()).orElseThrow();
        assertEquals(moved, firstState.entity().orElseThrow());
        assertEquals(24L, firstState.experience());
        assertEquals(5, firstState.skills().availablePoints());
        assertEquals(Set.of(COMBAT), firstState.skills().unlockedSkills());
        assertEquals(second, restored.find(second.id()).orElseThrow());

        var duplicate = new CompanionRegistry.Snapshot(registry.snapshot().version(), List.of(first, first), Map.of(), false,
                Map.of(), registry.snapshot().ids());
        assertThrows(IllegalArgumentException.class, () -> CompanionRegistry.restore(COSTS, DEFAULT_POLICY, 2, duplicate));
    }

    @Test
    void awardsExperienceAndPointsOnlyToTheCurrentPhysicalCompanionAcrossRestarts() {
        var registry = registry();
        var owner = UUID.randomUUID();
        var first = create(registry, owner);
        var second = create(registry, UUID.randomUUID());
        var fighter = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        var other = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(registry.bindEntity(first.id(), fighter));
        assertTrue(registry.bindEntity(second.id(), other));
        assertFalse(registry.earnExperience(new Companion.Entity(UUID.randomUUID(), OVERWORLD)));

        for (int victory = 1; victory < CompanionRegistry.EXPERIENCE_PER_SKILL_POINT; victory++) {
            assertTrue(registry.earnExperience(fighter));
        }
        assertTrue(registry.earnExperience(other));
        assertEquals(0, registry.find(first.id()).orElseThrow().skills().availablePoints());
        var moved = new Companion.Entity(fighter.entityId(), "minecraft:the_nether");
        assertTrue(registry.bindEntity(first.id(), moved));

        var restarted = restore(registry);
        assertFalse(restarted.earnExperience(fighter));
        assertTrue(restarted.earnExperience(moved));
        assertTrue(restarted.earnExperience(moved));
        var atMilestone = restarted.find(first.id()).orElseThrow();
        assertEquals(CompanionRegistry.EXPERIENCE_PER_SKILL_POINT + 1L, atMilestone.experience());
        assertEquals(1, atMilestone.skills().availablePoints());
        var untouched = restarted.find(second.id()).orElseThrow();
        assertEquals(1L, untouched.experience());
        assertEquals(0, untouched.skills().availablePoints());

        assertTrue(restarted.recordDeath(first.id(), new CompanionLives.Death(moved.entityId(), "test:fall", 100)));
        assertFalse(restarted.earnExperience(moved));
        var replacement = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(restarted.recordRevival(first.id(), replacement, CompanionLives.Trigger.AUTOMATIC, 110));
        assertTrue(restarted.earnExperience(replacement));
        assertEquals(atMilestone.experience() + 1, restarted.find(first.id()).orElseThrow().experience());
    }

    @Test
    void capsExperienceAndPointsWithoutWrappingExistingBalances() {
        var registry = registry();
        var companion = create(registry, UUID.randomUUID());
        var fighter = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(registry.bindEntity(companion.id(), fighter));
        registry.grantExperience(companion.id(), CompanionRegistry.EXPERIENCE_PER_SKILL_POINT - 1);
        registry.grantPoints(companion.id(), Integer.MAX_VALUE);
        assertTrue(registry.earnExperience(fighter));
        assertEquals(Integer.MAX_VALUE, registry.find(companion.id()).orElseThrow().skills().availablePoints());

        registry.grantExperience(companion.id(), Long.MAX_VALUE - CompanionRegistry.EXPERIENCE_PER_SKILL_POINT);
        assertFalse(registry.earnExperience(fighter));
        assertEquals(Long.MAX_VALUE, registry.find(companion.id()).orElseThrow().experience());
    }

    @Test
    void eighthRevivalKeepsIdentityAndNinthDeathArchivesIt() {
        var registry = registry();
        UUID owner = UUID.randomUUID();
        UUID id = create(registry, owner).id();
        registry.grantPoints(id, 5);
        var entity = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(registry.bindEntity(id, entity));

        for (int deathNumber = 1; deathNumber <= 9; deathNumber++) {
            long deathTick = deathNumber * 20L;
            var death = new CompanionLives.Death(entity.entityId(), "test:fall", deathTick);
            assertTrue(registry.recordDeath(id, death));
            assertFalse(registry.recordDeath(id, death));
            var dead = registry.find(id).orElseThrow();
            assertTrue(dead.entity().isEmpty());
            assertEquals(9 - deathNumber, dead.lives().remaining());
            assertEquals(deathNumber, dead.lives().deaths().size());
            if (deathNumber == 1) {
                registry = restore(registry);
            }

            var replacement = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
            assertFalse(registry.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, deathTick + 9));
            assertFalse(registry.recordRevival(id, entity, CompanionLives.Trigger.AUTOMATIC, deathTick + 10));
            if (deathNumber < 9) {
                assertTrue(registry.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, deathTick + 10));
                assertFalse(registry.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, deathTick + 10));
                assertFalse(registry.recordDeath(id, death));
                entity = replacement;
            } else {
                assertEquals(CompanionLives.Status.ARCHIVED, dead.lives().status());
                assertFalse(registry.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, deathTick + 10));
                assertFalse(registry.recordRevival(id, replacement, CompanionLives.Trigger.ADMIN, deathTick + 10));
            }
        }
        var archived = registry.find(id).orElseThrow();
        assertEquals(id, archived.id());
        assertEquals(Optional.of(owner), archived.skills().ownerId());
        assertEquals(5, archived.skills().availablePoints());
    }

    @Test
    void itemRevivalRequiresTheMatchingServerTrigger() {
        var registry = new CompanionRegistry(COSTS, new CompanionLives.Policy(CompanionLives.Mode.ITEM, 1, 0), 2);
        UUID id = create(registry, UUID.randomUUID()).id();
        var entity = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(registry.bindEntity(id, entity));
        assertTrue(registry.recordDeath(id, new CompanionLives.Death(entity.entityId(), "test:fall", 100)));
        assertEquals(CompanionLives.Status.WAITING_FOR_ITEM, registry.find(id).orElseThrow().lives().status());
        var replacement = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertFalse(registry.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, 100));
        assertFalse(registry.recordRevival(id, replacement, CompanionLives.Trigger.ADMIN, 100));
        assertTrue(registry.recordRevival(id, replacement, CompanionLives.Trigger.ITEM, 100));
        assertEquals(1, registry.find(id).orElseThrow().lives().remaining());
    }

    @Test
    void administratorCanAdjustTheCountWithoutResettingARecordedDeath() {
        var registry = registry();
        UUID id = create(registry, UUID.randomUUID()).id();
        var shortPolicy = new CompanionLives.Policy(CompanionLives.Mode.LIMITED, 3, 10);
        assertTrue(registry.setInitialLifePolicy(id, shortPolicy));
        assertTrue(registry.adjustLivingCount(id, 2, false));
        assertFalse(registry.adjustLivingCount(id, 2, true));
        var body = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(registry.bindEntity(id, body));
        assertTrue(registry.recordDeath(id, new CompanionLives.Death(body.entityId(), "test:fall", 100)));
        assertFalse(registry.adjustLivingCount(id, 1, true));
        assertFalse(registry.setInitialLifePolicy(id, DEFAULT_POLICY));
        assertEquals(List.of(id), registry.awaitingAutomaticRevival());

        var restored = restore(registry);
        var lives = restored.find(id).orElseThrow().lives();
        assertFalse(lives.readyToRevive(CompanionLives.Trigger.AUTOMATIC, 109));
        assertTrue(lives.readyToRevive(CompanionLives.Trigger.AUTOMATIC, 110));
        var replacement = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(restored.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, 110));
        assertTrue(restored.adjustLivingCount(id, 1, true));
        var updated = restored.find(id).orElseThrow().lives();
        assertEquals(2, updated.remaining());
        assertEquals(1, updated.deaths().size());
        assertFalse(restored.setInitialLifePolicy(id, DEFAULT_POLICY));
    }

    @Test
    void directoryPagesAndRestoresSelectionOfSameNamedCompanionsByUuid() {
        var registry = registry();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        var first = create(registry, alice);
        var second = create(registry, bob);
        assertEquals(first.name(), second.name());
        assertTrue(registry.select(alice, second.id()));
        assertTrue(registry.select(bob, first.id()));
        assertFalse(registry.select(alice, UUID.randomUUID()));

        var restored = restore(registry);
        assertEquals(second.id(), restored.selected(alice).orElseThrow().companionId());
        assertEquals(first.id(), restored.selected(bob).orElseThrow().companionId());
        var mine = restored.list(alice, CompanionCard.Filter.MINE, " BORYA ", 0, 1);
        assertEquals(first.id(), mine.getFirst().companionId());
        assertFalse(mine.getFirst().selected());
        var ordered = Stream.of(first.id(), second.id()).sorted().toList();
        assertEquals(ordered.getLast(), restored.list(alice, CompanionCard.Filter.ALL, "", 1, 1)
                .getFirst().companionId());
    }

    @Test
    void profileUpdatesRequireOwnershipAndUseExplicitUuid() {
        var registry = registry();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        var first = create(registry, alice);
        var second = create(registry, alice);
        var appearance = new CompanionProfile.Appearance(0xFFEEDD, 0x11AAFF, 0x226611, 0xDD99EE, "A",
                CompanionProfile.Sex.FEMALE);
        var profile = new CompanionProfile(appearance, new CompanionProfile.Personality(40, 60, 75, "Prefers caves"));
        assertThrows(IllegalArgumentException.class, () -> new CompanionProfile.Personality(40, 101, 75, ""));
        assertThrows(IllegalArgumentException.class, () -> new CompanionProfile.Appearance(0, -1, 0, 0, "",
                CompanionProfile.Sex.UNSPECIFIED));
        assertTrue(registry.select(alice, second.id()));
        assertFalse(registry.updateProfile(bob, first.id(), profile));
        assertTrue(registry.updateProfile(alice, first.id(), profile));

        var restored = restore(registry);
        assertEquals(profile, restored.find(first.id()).orElseThrow().profile());
        assertEquals(second.profile(), restored.find(second.id()).orElseThrow().profile());
        assertEquals(List.of("A"), restored.list(bob, CompanionCard.Filter.ALL, restored.modId(first.id()).orElseThrow(), 0, 10)
                .stream().map(CompanionCard::symbol).toList());
        assertTrue(restored.list(bob, CompanionCard.Filter.ALL, first.id().toString(), 0, 10).isEmpty());
    }

    @Test
    void transferRequiresCurrentInvitationAndRevokesOnlyThePreviousOwnersSelection() {
        var registry = registry();
        UUID owner = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID id = create(registry, owner).id();
        var recipientCompanion = create(registry, recipient);
        assertTrue(registry.select(owner, id));
        assertTrue(registry.select(recipient, recipientCompanion.id()));
        registry.grantExperience(id, 4);
        registry.grantPoints(id, 5);
        assertTrue(registry.offerTransfer(owner, id, recipient, 100));
        UUID firstOffer = registry.pendingOffer(recipient, id, 100).orElseThrow().id();
        assertFalse(registry.cancelTransfer(stranger, id, 100));
        assertFalse(registry.declineTransfer(stranger, id, firstOffer, 100));
        assertTrue(registry.cancelTransfer(owner, id, 100));

        assertTrue(registry.offerTransfer(owner, id, recipient, 100));
        var saved = CompanionSnapshotCodec.decode(CompanionSnapshotCodec.encode(registry.snapshot()));
        var restarted = CompanionRegistry.restore(COSTS, DEFAULT_POLICY, 2, saved);
        var invitation = restarted.incomingTransfers(recipient, 101, 0, 4).getFirst();
        assertEquals(id, invitation.companionId());
        assertEquals(owner, invitation.ownerId());
        assertNotEquals(firstOffer, invitation.offerId());
        assertTrue(restarted.incomingTransfers(stranger, 101, 0, 4).isEmpty());
        assertFalse(restarted.acceptTransfer(recipient, id, firstOffer, 101));
        assertFalse(restarted.acceptTransfer(stranger, id, invitation.offerId(), 101));
        var expired = CompanionRegistry.restore(COSTS, DEFAULT_POLICY, 2, saved);
        assertFalse(expired.acceptTransfer(recipient, id, invitation.offerId(), 1300));

        assertTrue(restarted.acceptTransfer(recipient, id, invitation.offerId(), 1299));
        assertFalse(restarted.acceptTransfer(recipient, id, invitation.offerId(), 1299));
        assertTrue(restarted.selected(owner).isEmpty());
        assertEquals(recipientCompanion.id(), restarted.selected(recipient).orElseThrow().companionId());
        var transferred = restarted.find(id).orElseThrow();
        assertEquals(Optional.of(recipient), transferred.skills().ownerId());
        assertEquals(5, transferred.skills().availablePoints());
        assertEquals(4L, transferred.experience());
        assertEquals(CompanionSkillRegistry.PurchaseResult.FORBIDDEN, restarted.purchase(owner, id, COMBAT));
        assertEquals(CompanionSkillRegistry.PurchaseResult.PURCHASED, restarted.purchase(recipient, id, COMBAT));
    }

    @Test
    void transferChecksCapacityAgainAndRecipientCanDeclineAnOffer() {
        var registry = registry();
        UUID owner = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        var companion = create(registry, owner);
        assertTrue(registry.offerTransfer(owner, companion.id(), recipient, 1));
        var offer = registry.pendingOffer(recipient, companion.id(), 2).orElseThrow();

        create(registry, recipient);
        create(registry, recipient);
        assertFalse(registry.acceptTransfer(recipient, companion.id(), offer.id(), 2));
        assertEquals(Optional.of(owner), registry.find(companion.id()).orElseThrow().skills().ownerId());
        assertTrue(registry.declineTransfer(recipient, companion.id(), offer.id(), 2));
        assertTrue(registry.incomingTransfers(recipient, 2, 0, 4).isEmpty());
        assertFalse(registry.offerTransfer(owner, companion.id(), recipient, 3));
    }

    @Test
    void releaseRevokesOwnerAndTransferWhilePreservingTheCompanionAcrossReload() {
        var registry = registry();
        UUID owner = UUID.randomUUID();
        UUID candidate = UUID.randomUUID();
        var body = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        var companion = registry.createBound(UUID.randomUUID(), owner, Optional.of(owner), "Боря", body);
        UUID id = companion.id();
        registry.grantPoints(id, 3);
        assertEquals(CompanionSkillRegistry.PurchaseResult.PURCHASED, registry.purchase(owner, id, COMBAT));
        registry.grantExperience(id, 2);
        assertTrue(registry.select(owner, id));
        assertTrue(registry.offerTransfer(owner, id, candidate, 100));
        UUID offer = registry.pendingOffer(candidate, id, 101).orElseThrow().id();
        var preview = registry.find(id).orElseThrow();
        assertFalse(registry.releaseOwnership(candidate, id, preview.skills()));
        assertTrue(registry.releaseOwnership(owner, id, preview.skills()));
        assertFalse(registry.releaseOwnership(owner, id, preview.skills()));
        assertFalse(registry.acceptTransfer(candidate, id, offer, 102));

        var serialized = CompanionSnapshotCodec.encode(registry.snapshot());
        var restored = CompanionRegistry.restore(COSTS, DEFAULT_POLICY, 2, CompanionSnapshotCodec.decode(serialized));
        var released = restored.findByEntity(body.entityId()).orElseThrow();
        assertEquals(id, released.id());
        assertEquals(preview.lives(), released.lives());
        assertEquals(preview.profile(), released.profile());
        assertEquals(preview.experience(), released.experience());
        assertEquals(1, released.skills().availablePoints());
        assertEquals(Set.of(COMBAT), released.skills().unlockedSkills());
        assertTrue(released.skills().ownerId().isEmpty());
        assertTrue(restored.selected(owner).isEmpty());
        assertTrue(restored.incomingTransfers(candidate, 102, 0, 4).isEmpty());
        assertFalse(restored.rename(owner, id, "Old owner's name"));
        assertEquals(CompanionSkillRegistry.PurchaseResult.FORBIDDEN, restored.purchase(owner, id, COMBAT));
    }

    @Test
    void releaseRequiresFreshConsentAfterBalanceChangesOrTheSameOwnerReturns() {
        var registry = registry();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID id = create(registry, owner).id();
        var otherCompanion = create(registry, owner);
        assertTrue(registry.select(owner, otherCompanion.id()));
        var beforeGrant = registry.find(id).orElseThrow().skills();
        registry.grantPoints(id, 1);
        assertFalse(registry.releaseOwnership(owner, id, beforeGrant));

        var beforeTransfer = registry.find(id).orElseThrow().skills();
        assertTrue(registry.offerTransfer(owner, id, other, 100));
        assertTrue(registry.acceptOwnership(other, id, 101));
        assertTrue(registry.offerTransfer(other, id, owner, 102));
        assertTrue(registry.acceptOwnership(owner, id, 103));
        var current = registry.find(id).orElseThrow().skills();
        assertEquals(beforeTransfer, current);
        assertFalse(registry.releaseOwnership(owner, id, beforeTransfer));
        assertTrue(registry.releaseOwnership(owner, id, current));
        assertEquals(otherCompanion.id(), registry.selected(owner).orElseThrow().companionId());
    }

    @Test
    void adoptionRequiresTrustAndConsentAndTransferRevokesThePriorOwnersRights() {
        var registry = registry();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID id = registry.create(UUID.randomUUID(), alice, Optional.empty(), "Borya").id();
        assertFalse(registry.offerAdoption(id, alice, 0));
        for (int tick = 0; tick <= 600; tick += 200) {
            assertTrue(registry.recordInteraction(id, alice, new CompanionRelationships.Event(
                    CompanionRelationships.Interaction.HELP, tick)));
            assertFalse(registry.recordInteraction(id, alice, new CompanionRelationships.Event(
                    CompanionRelationships.Interaction.GIFT, tick + 1)));
        }
        assertEquals(60, registry.relationship(alice, id).orElseThrow().bond().trust());
        assertEquals(CompanionRelationships.Status.STRANGER, registry.relationship(bob, id).orElseThrow().status());
        assertTrue(registry.offerAdoption(id, alice, 600));
        assertFalse(registry.acceptOwnership(bob, id, 610));
        assertFalse(registry.acceptOwnership(alice, id, 1800));
        assertTrue(registry.offerAdoption(id, alice, 1800));

        var restored = restore(registry);
        assertTrue(restored.acceptOwnership(alice, id, 1801));
        restored.grantPoints(id, 3);
        assertFalse(restored.offerTransfer(bob, id, bob, 2000));
        assertTrue(restored.offerTransfer(alice, id, bob, 2000));
        assertFalse(restored.acceptOwnership(alice, id, 2001));
        assertTrue(restored.acceptOwnership(bob, id, 2001));
        assertFalse(restored.acceptOwnership(bob, id, 2002));
        assertFalse(restored.rename(alice, id, "Old name"));
        assertTrue(restored.rename(bob, id, "New name"));
        assertEquals(CompanionSkillRegistry.PurchaseResult.FORBIDDEN, restored.purchase(alice, id, COMBAT));
        assertEquals(CompanionSkillRegistry.PurchaseResult.PURCHASED, restored.purchase(bob, id, COMBAT));
        assertEquals(60, restored.relationship(alice, id).orElseThrow().bond().trust());
        assertEquals(CompanionRelationships.Status.OWNER, restored.relationship(bob, id).orElseThrow().status());
    }

    private static CompanionRegistry registry() {
        return new CompanionRegistry(COSTS, DEFAULT_POLICY, 2);
    }

    private static CompanionRegistry restore(CompanionRegistry registry) {
        return CompanionRegistry.restore(COSTS, DEFAULT_POLICY, 2, registry.snapshot());
    }

    private static Companion create(CompanionRegistry registry, UUID owner) {
        return registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Borya");
    }
}
