package dev.borya.companion;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Individual skill progress keyed by the companion's permanent identity. */
public record CompanionSkillState(
        UUID companionId, Optional<UUID> ownerId, int availablePoints, Set<String> unlockedSkills) {

    public CompanionSkillState {
        Objects.requireNonNull(companionId, "companionId");
        Objects.requireNonNull(ownerId, "ownerId");
        if (availablePoints < 0) {
            throw new IllegalArgumentException("Available skill points must be non-negative");
        }
        unlockedSkills = Set.copyOf(unlockedSkills);
    }
}
