package dev.borya.companion;

import static dev.borya.companion.CompanionRoutine.Action.BUILD;
import static dev.borya.companion.CompanionRoutine.Action.EAT;
import static dev.borya.companion.CompanionRoutine.Action.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CompanionWorldRulesTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final CompanionLives.Policy LIVES = CompanionLives.Policy.nineLives(10);

    @Test
    void survivalAndEmergencyStopOverrideRoutineAcrossSnapshotRestore() {
        var registry = new CompanionRegistry(Map.of(), LIVES, 5);
        UUID owner = UUID.randomUUID();
        UUID id = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Borya").id();
        assertTrue(registry.bindEntity(id, new Companion.Entity(UUID.randomUUID(), OVERWORLD)));
        var hungry = new CompanionRoutine.Observation(true, false, false, true, true, false,
                new CompanionRoutine.Needs(90, 20, 0, 0), Set.of(EAT, BUILD), Optional.of(BUILD), Optional.empty());
        assertEquals(EAT, registry.decideRoutine(id, hungry).orElseThrow().action());
        assertFalse(registry.setEmergencyStop(UUID.randomUUID(), id, true));
        assertTrue(registry.setEmergencyStop(owner, id, true));

        var restored = CompanionRegistry.restore(Map.of(), LIVES, 5, registry.snapshot());
        assertEquals(new CompanionRoutine.Decision(WAIT, CompanionRoutine.Reason.STOPPED),
                restored.decideRoutine(id, hungry).orElseThrow());
        assertTrue(restored.setEmergencyStop(owner, id, false));
        var unloaded = new CompanionRoutine.Observation(false, false, false, true, true, false,
                hungry.needs(), hungry.worldAllowed(), hungry.assignedTask(), Optional.empty());
        assertEquals(CompanionRoutine.Reason.CHUNK_UNLOADED, restored.decideRoutine(id, unloaded).orElseThrow().reason());
    }

    @Test
    void emergencyStopFollowsTheCompanionToItsNextPhysicalEntity() {
        var registry = new CompanionRegistry(Map.of(), LIVES, 5);
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var original = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        var bystander = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        UUID id = registry.createBound(UUID.randomUUID(), owner, Optional.of(owner), "Borya", original).id();
        registry.createBound(UUID.randomUUID(), other, Optional.of(other), "Borya", bystander);
        assertTrue(registry.setEmergencyStop(owner, id, true));
        assertTrue(registry.isEmergencyStopped(original.entityId()));
        assertFalse(registry.isEmergencyStopped(bystander.entityId()));
        assertTrue(registry.recordDeath(id, new CompanionLives.Death(original.entityId(), "test:fall", 100)));
        assertFalse(registry.isEmergencyStopped(original.entityId()));

        var saved = CompanionSnapshotCodec.decode(CompanionSnapshotCodec.encode(registry.snapshot()));
        var restored = CompanionRegistry.restore(Map.of(), LIVES, 5, saved);
        var replacement = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(restored.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, 110));
        assertTrue(restored.isEmergencyStopped(replacement.entityId()));
        assertFalse(restored.setEmergencyStop(other, id, false));
        assertTrue(restored.isEmergencyStopped(replacement.entityId()));
        assertTrue(restored.setEmergencyStop(owner, id, false));
        assertFalse(restored.isEmergencyStopped(replacement.entityId()));
    }

    @Test
    void normalModeHonorsNeedsBeforeRequestButObedientModeCanTakeRequest() {
        var observation = new CompanionRoutine.Observation(true, true, false, true, true, false,
                new CompanionRoutine.Needs(70, 0, 0, 0), Set.of(EAT, BUILD), Optional.empty(), Optional.of(BUILD));
        var personality = CompanionProfile.Preset.EXPLORER.personality();
        var obedient = new CompanionRoutine(new CompanionRoutine.Settings(CompanionRoutine.Mode.OBEDIENT,
                CompanionRoutine.Absence.NORMAL_LIFE, EnumSet.allOf(CompanionRoutine.Action.class)), false);
        assertEquals(EAT, CompanionRoutine.defaults().decide(observation, personality).action());
        assertEquals(BUILD, obedient.decide(observation, personality).action());
    }

    @Test
    void territoryDenialsAndClaimProtectionOverrideWoolAndContainerPermissions() {
        UUID id = UUID.randomUUID();
        UUID family = UUID.randomUUID();
        var actor = new CompanionTerritory.Actor(id, Set.of(family));
        var target = new CompanionTerritory.Position(OVERWORLD, 0, 64, 0);
        var first = new CompanionTerritory.Position(OVERWORLD, 5, 67, 5);
        var second = new CompanionTerritory.Position(OVERWORLD, -5, 62, -5);
        var link = new CompanionTerritory.WoolLink(id, Optional.empty()).withFirstCorner(first);
        var selection = link.finish(second).orElseThrow();
        assertEquals(id, selection.companionId());
        assertTrue(selection.region().contains(target));
        assertFalse(selection.region().contains(new CompanionTerritory.Position("minecraft:the_nether", 0, 64, 0)));

        var own = new CompanionTerritory.Scope(CompanionTerritory.ScopeKind.COMPANION, Optional.of(id));
        var familyScope = new CompanionTerritory.Scope(CompanionTerritory.ScopeKind.FAMILY, Optional.of(family));
        var allowBuild = new CompanionTerritory.Rule(own, Set.of(CompanionTerritory.Operation.BUILD),
                CompanionTerritory.Access.ALLOW);
        var denyBuild = new CompanionTerritory.Rule(familyScope, Set.of(CompanionTerritory.Operation.BUILD),
                CompanionTerritory.Access.DENY);
        var allowView = new CompanionTerritory.Rule(own, Set.of(CompanionTerritory.Operation.CONTAINER_VIEW),
                CompanionTerritory.Access.ALLOW);
        var policy = new CompanionTerritory.Policy(Set.of(), List.of(
                new CompanionTerritory.Zone(selection.region(), allowBuild),
                new CompanionTerritory.Zone(selection.region(), denyBuild)),
                Map.of(target, new CompanionTerritory.ContainerRules(List.of(allowView))));
        CompanionTerritory.WorldPermission permitted = (companion, operation, position) -> true;
        assertFalse(policy.permits(actor, CompanionTerritory.Operation.BUILD, target, permitted));
        assertTrue(policy.permits(actor, CompanionTerritory.Operation.CONTAINER_VIEW, target, permitted));
        assertFalse(policy.permits(actor, CompanionTerritory.Operation.CONTAINER_TAKE, target, permitted));
        assertFalse(policy.permits(actor, CompanionTerritory.Operation.CONTAINER_VIEW, target,
                (companion, operation, position) -> false));
    }

    @Test
    void buildPreflightUsesServerCatalogAndCumulativeInventory() {
        var actor = new CompanionTerritory.Actor(UUID.randomUUID(), Set.of());
        var policy = new CompanionTerritory.Policy(Set.of(), List.of(), Map.of());
        var first = new CompanionTerritory.Position(OVERWORLD, 0, 64, 0);
        var second = new CompanionTerritory.Position(OVERWORLD, 1, 64, 0);
        var plan = new CompanionTerritory.BuildPlan(List.of(new CompanionTerritory.Placement(first, "minecraft:stone"),
                new CompanionTerritory.Placement(second, "minecraft:stone")));
        CompanionTerritory.MaterialCatalog catalog = block -> Optional.of(new CompanionTerritory.Material(block, 1));
        CompanionTerritory.WorldPermission permitted = (companion, operation, position) -> true;
        assertFalse(plan.canBuild(actor, policy, catalog, Map.of("minecraft:stone", 1), permitted));
        assertTrue(plan.canBuild(actor, policy, catalog, Map.of("minecraft:stone", 2), permitted));
        assertFalse(plan.canBuild(actor, policy, catalog, Map.of("minecraft:stone", 2),
                (companion, operation, position) -> !position.equals(second)));
    }

    @Test
    void familyLinksAndUnownedChildSurviveSnapshotAndMaturation() {
        var registry = new CompanionRegistry(Map.of(), LIVES, 5);
        UUID owner = UUID.randomUUID();
        var first = parent(registry, owner, CompanionProfile.Sex.FEMALE);
        var second = parent(registry, owner, CompanionProfile.Sex.MALE);
        var pair = new CompanionFamily.Pair(second.id(), first.id());
        var settings = new CompanionFamily.Settings(true, 3, 1, 1_000, 10, 20, 30);
        var family = new CompanionFamily(registry, settings, new CompanionFamily.Snapshot(Map.of(), Map.of(), Map.of()));
        UUID familyId = UUID.randomUUID();

        assertFalse(family.form(familyId, pair, 0));
        assertTrue(family.encounter(pair, CompanionFamily.Encounter.HELP, 0));
        assertFalse(family.encounter(pair, CompanionFamily.Encounter.HELP, 1));
        assertTrue(family.encounter(pair, CompanionFamily.Encounter.HELP, 200));
        assertTrue(family.encounter(pair, CompanionFamily.Encounter.HELP, 400));
        assertTrue(family.form(familyId, pair, 400));
        UUID childId = UUID.randomUUID();
        var child = family.birth(familyId, childId, owner, "Child", CompanionProfile.Sex.FEMALE, 401, 17).orElseThrow();
        assertTrue(child.skills().ownerId().isEmpty());
        assertEquals(9, child.lives().remaining());
        assertEquals(CompanionFamily.Age.NEWBORN, family.age(childId, 401));
        assertEquals(CompanionFamily.Age.CHILD, family.age(childId, 411));
        assertEquals(CompanionFamily.Age.TEENAGER, family.age(childId, 421));

        var restoredRoster = CompanionRegistry.restore(Map.of(), LIVES, 5, registry.snapshot());
        var restored = new CompanionFamily(restoredRoster, settings, family.snapshot());
        assertEquals(CompanionFamily.Age.ADULT, restored.age(childId, 431));
        assertEquals(Set.of(familyId), restored.familyIds(childId));
        assertEquals(Set.of(familyId), restored.familyIds(first.id()));
        assertEquals(childId, restoredRoster.find(childId).orElseThrow().id());
        assertTrue(restored.birth(familyId, UUID.randomUUID(), owner, "Other child", CompanionProfile.Sex.MALE,
                1_500, 18).isEmpty());
    }

    @Test
    void conflictStopsOnInterventionAndCannotCrossTheHealthFloor() {
        var pair = new CompanionFamily.Pair(UUID.randomUUID(), UUID.randomUUID());
        var limits = new CompanionConflict.Limits(true, 40, 100, 2, 2);
        assertTrue(CompanionConflict.start(pair, limits, -20, 100, OptionalLong.empty()).isEmpty());
        assertTrue(CompanionConflict.start(pair, limits, -60, 150, OptionalLong.of(100)).isEmpty());
        var conflict = CompanionConflict.start(pair, limits, -60, 100, OptionalLong.empty()).orElseThrow();
        var vulnerable = new CompanionConflict.Status(false, false, 6, 3);
        assertEquals(1.0, conflict.approvedHit(limits, 120, vulnerable, 10));
        assertEquals(0.0, conflict.approvedHit(limits, 140, vulnerable, 10));
        assertEquals(0.0, conflict.approvedHit(limits, 120, new CompanionConflict.Status(false, true, 6, 3), 10));
    }

    private static Companion parent(CompanionRegistry registry, UUID owner, CompanionProfile.Sex sex) {
        var parent = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Parent");
        var profile = new CompanionProfile(new CompanionProfile.Appearance(0x666060, 0x0000ff, 0x00ff00, 0, "", sex),
                CompanionProfile.Preset.KIND.personality());
        assertTrue(registry.updateProfile(owner, parent.id(), profile));
        assertTrue(registry.bindEntity(parent.id(), new Companion.Entity(UUID.randomUUID(), OVERWORLD)));
        return parent;
    }
}
