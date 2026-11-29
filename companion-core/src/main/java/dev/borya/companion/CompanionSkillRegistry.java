package dev.borya.companion;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** In-memory skill progress for one server. Catalog and grants come from trusted server code. */
public final class CompanionSkillRegistry {
    public enum PurchaseResult {
        PURCHASED, UNKNOWN_COMPANION, FORBIDDEN, UNKNOWN_SKILL, ALREADY_UNLOCKED, INSUFFICIENT_POINTS
    }

    private final Map<String, Integer> skillCosts;
    private final Map<UUID, CompanionSkillState> companions = new HashMap<>();

    public CompanionSkillRegistry(Map<String, Integer> skillCosts) {
        this.skillCosts = Map.copyOf(skillCosts);
        this.skillCosts.forEach((skillId, cost) -> {
            if (skillId.isBlank() || cost <= 0) {
                throw new IllegalArgumentException("Skill IDs must be non-blank and costs must be positive");
            }
        });
    }

    public synchronized void register(CompanionSkillState state) {
        if (companions.putIfAbsent(state.companionId(), state) != null) {
            throw new IllegalArgumentException("Companion already registered: " + state.companionId());
        }
    }

    public synchronized Optional<CompanionSkillState> find(UUID companionId) {
        return Optional.ofNullable(companions.get(Objects.requireNonNull(companionId, "companionId")));
    }

    public synchronized void grantPoints(UUID companionId, int points) {
        if (points <= 0) {
            throw new IllegalArgumentException("Skill point grants must be positive");
        }
        var state = find(companionId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown companion: " + companionId));
        int balance = Math.addExact(state.availablePoints(), points);
        companions.put(companionId,
                new CompanionSkillState(companionId, state.ownerId(), balance, state.unlockedSkills()));
    }

    synchronized void changeOwner(UUID companionId, Optional<UUID> ownerId) {
        var state = find(companionId).orElseThrow();
        companions.put(companionId,
                new CompanionSkillState(companionId, ownerId, state.availablePoints(), state.unlockedSkills()));
    }

    synchronized void unregister(UUID companionId) {
        companions.remove(companionId);
    }

    synchronized boolean importLegacy(UUID companionId, int points, Set<String> unlocked) {
        var state = find(companionId).orElseThrow();
        if (state.availablePoints() != 0 || !state.unlockedSkills().isEmpty()) {
            return false;
        }
        companions.put(companionId, new CompanionSkillState(companionId, state.ownerId(), points, unlocked));
        return true;
    }

    /** The caller derives actorId from the authenticated server-side player. */
    public synchronized PurchaseResult purchase(UUID actorId, UUID companionId, String skillId) {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(companionId, "companionId");
        Objects.requireNonNull(skillId, "skillId");

        var state = companions.get(companionId);
        if (state == null) {
            return PurchaseResult.UNKNOWN_COMPANION;
        }
        if (!state.ownerId().equals(Optional.of(actorId))) {
            return PurchaseResult.FORBIDDEN;
        }
        if (state.unlockedSkills().contains(skillId)) {
            return PurchaseResult.ALREADY_UNLOCKED;
        }
        Integer cost = skillCosts.get(skillId);
        if (cost == null) {
            return PurchaseResult.UNKNOWN_SKILL;
        }
        if (state.availablePoints() < cost) {
            return PurchaseResult.INSUFFICIENT_POINTS;
        }

        var unlocked = new HashSet<>(state.unlockedSkills());
        unlocked.add(skillId);
        companions.put(companionId,
                new CompanionSkillState(companionId, state.ownerId(), state.availablePoints() - cost, unlocked));
        return PurchaseResult.PURCHASED;
    }
}
