package dev.borya.companion;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

public record CompanionLives(Policy policy, int remaining, Status status, List<Death> deaths) {
    private static final int HISTORY_LIMIT = 32;

    public enum Mode { LIMITED, UNLIMITED, FINAL, ITEM, ADMIN }
    public enum Status { ALIVE, REVIVING, WAITING_FOR_ITEM, WAITING_FOR_ADMIN, ARCHIVED }
    public enum Trigger { AUTOMATIC, ITEM, ADMIN }

    public record Policy(Mode mode, int maxLives, long delayTicks) {
        public Policy {
            Objects.requireNonNull(mode, "mode");
            int minimum = mode == Mode.UNLIMITED ? 0 : 1;
            if (maxLives < minimum || (mode != Mode.LIMITED && maxLives != minimum) || delayTicks < 0) {
                throw new IllegalArgumentException("Invalid life policy");
            }
        }

        public static Policy nineLives(long delayTicks) {
            return new Policy(Mode.LIMITED, 9, delayTicks);
        }
    }

    public record Death(UUID entityId, String cause, long worldTick) {
        public Death {
            Objects.requireNonNull(entityId, "entityId");
            if (worldTick < 0 || cause.isBlank() || cause.length() > 128) {
                throw new IllegalArgumentException("Invalid death event");
            }
        }
    }

    public CompanionLives {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(status, "status");
        deaths = List.copyOf(deaths);
        if (remaining < 0 || remaining > policy.maxLives() || deaths.size() > HISTORY_LIMIT) {
            throw new IllegalArgumentException("Invalid life count or history");
        }
        if (status != Status.ALIVE && (deaths.isEmpty() || status != afterDeathStatus(policy.mode(), remaining)
                || (policy.mode() != Mode.UNLIMITED && remaining == policy.maxLives()))) {
            throw new IllegalArgumentException("Life status disagrees with the policy or death history");
        }
        if (status == Status.ALIVE && remaining == 0 && policy.mode() != Mode.UNLIMITED) {
            throw new IllegalArgumentException("A living companion must have a life left");
        }
    }

    public static CompanionLives initial(Policy policy) {
        return new CompanionLives(policy, policy.maxLives(), Status.ALIVE, List.of());
    }

    public OptionalInt displayedLives() {
        return policy.mode() == Mode.UNLIMITED ? OptionalInt.empty() : OptionalInt.of(remaining);
    }

    CompanionLives afterDeath(Death death) {
        if (status != Status.ALIVE || (!deaths.isEmpty() && death.worldTick() < deaths.getLast().worldTick())) {
            throw new IllegalArgumentException("Death must belong to the active life and server timeline");
        }
        var history = new ArrayList<>(deaths);
        if (history.size() == HISTORY_LIMIT) {
            history.removeFirst();
        }
        history.add(death);
        int left = Math.max(remaining - 1, 0);
        return new CompanionLives(policy, left, afterDeathStatus(policy.mode(), left), history);
    }

    public boolean readyToRevive(Trigger trigger, long worldTick) {
        boolean triggerMatches = switch (status) {
            case REVIVING -> trigger == Trigger.AUTOMATIC;
            case WAITING_FOR_ITEM -> trigger == Trigger.ITEM;
            case WAITING_FOR_ADMIN -> trigger == Trigger.ADMIN;
            default -> false;
        };
        if (!triggerMatches) {
            return false;
        }
        long deathTick = deaths.getLast().worldTick();
        return worldTick >= deathTick && worldTick - deathTick >= policy.delayTicks();
    }

    Optional<CompanionLives> afterRevival(Trigger trigger, long worldTick, UUID replacementId) {
        if (!readyToRevive(trigger, worldTick)
                || deaths.stream().anyMatch(death -> death.entityId().equals(replacementId))) {
            return Optional.empty();
        }
        int lives = trigger == Trigger.AUTOMATIC ? remaining : policy.maxLives();
        return Optional.of(new CompanionLives(policy, lives, Status.ALIVE, deaths));
    }

    private static Status afterDeathStatus(Mode mode, int remaining) {
        return switch (mode) {
            case LIMITED -> remaining > 0 ? Status.REVIVING : Status.ARCHIVED;
            case UNLIMITED -> Status.REVIVING;
            case FINAL -> Status.ARCHIVED;
            case ITEM -> Status.WAITING_FOR_ITEM;
            case ADMIN -> Status.WAITING_FOR_ADMIN;
        };
    }
}
