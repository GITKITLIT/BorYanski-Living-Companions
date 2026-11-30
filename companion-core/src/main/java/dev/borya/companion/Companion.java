package dev.borya.companion;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Authoritative server snapshot. Client views should expose only the fields a player may see. */
public record Companion(CompanionSkillState skills, UUID creatorId, String name, Optional<Entity> entity, long experience,
        CompanionLives lives, CompanionProfile profile, CompanionRelationships relationships, CompanionRoutine routine) {

    public Companion(CompanionSkillState skills, UUID creatorId, String name, Optional<Entity> entity, long experience,
            CompanionLives lives, CompanionProfile profile, CompanionRelationships relationships) {
        this(skills, creatorId, name, entity, experience, lives, profile, relationships, CompanionRoutine.defaults());
    }

    public Companion {
        Objects.requireNonNull(skills, "skills");
        Objects.requireNonNull(creatorId, "creatorId");
        name = normalizeName(name);
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(lives, "lives");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(relationships, "relationships");
        Objects.requireNonNull(routine, "routine");
        if (experience < 0) {
            throw new IllegalArgumentException("Experience must be non-negative");
        }
        entity.ifPresent(binding -> {
            if (skills.companionId().equals(binding.entityId()) || lives.status() != CompanionLives.Status.ALIVE
                    || lives.deaths().stream().anyMatch(death -> death.entityId().equals(binding.entityId()))) {
                throw new IllegalArgumentException("Invalid live entity binding");
            }
        });
    }

    public UUID id() {
        return skills.companionId();
    }

    public static String normalizeName(String name) {
        String normalized = name.strip();
        if (normalized.isEmpty() || normalized.length() > 64 || normalized.codePoints().anyMatch(Companion::forbiddenCodePoint)) {
            throw new IllegalArgumentException("Name must contain 1 to 64 characters without control characters");
        }
        return normalized;
    }

    private static boolean forbiddenCodePoint(int cp) {
        return Character.isISOControl(cp) || CompanionIds.isInvisibleFormat(cp);
    }

    public record Entity(UUID entityId, String dimension) {
        public Entity {
            Objects.requireNonNull(entityId, "entityId");
            if (dimension.isBlank() || dimension.length() > 128) {
                throw new IllegalArgumentException("Invalid dimension identifier");
            }
        }
    }
}
