package dev.borya.companion;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/** Public directory information suitable for an independent client view. */
public record CompanionCard(UUID companionId, String name, String symbol, Optional<UUID> ownerId,
        Optional<String> dimension, CompanionLives.Status status, OptionalInt remainingLives, boolean selected) {
    public enum Filter { ALL, MINE, UNOWNED, REVIVING, ARCHIVED }
}
