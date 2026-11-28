package dev.borya.companion;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.Objects;

/** Limits fictional sparring from server-observed conditions before applying game damage. */
public record CompanionConflict(CompanionFamily.Pair participants, long startedAt) {
    public CompanionConflict {
        Objects.requireNonNull(participants, "participants");
        if (startedAt < 0) {
            throw new IllegalArgumentException("Invalid conflict timeline");
        }
    }

    public record Limits(boolean enabled, long duration, long cooldown, double maximumHit, double healthFloor) {
        public Limits {
            if (duration < 1 || cooldown < duration || !Double.isFinite(maximumHit) || maximumHit <= 0
                    || !Double.isFinite(healthFloor) || healthFloor < 1) {
                throw new IllegalArgumentException("Invalid sparring limits");
            }
        }
    }

    public record Status(boolean interrupted, boolean childAtRisk, double attackerHealth, double defenderHealth) {}

    public static Optional<CompanionConflict> start(CompanionFamily.Pair participants, Limits limits, int affinity,
            long worldTick, OptionalLong previousStart) {
        if (!limits.enabled() || affinity > -40 || worldTick < 0 || (previousStart.isPresent()
                && (previousStart.getAsLong() < 0 || worldTick - previousStart.getAsLong() < limits.cooldown()))) {
            return Optional.empty();
        }
        return Optional.of(new CompanionConflict(participants, worldTick));
    }

    /** Returns zero when the adapter should end the current session. */
    public double approvedHit(Limits limits, long worldTick, Status current, double requested) {
        if (!limits.enabled() || worldTick < startedAt || worldTick - startedAt >= limits.duration()
                || current.interrupted() || current.childAtRisk() || !Double.isFinite(requested) || requested <= 0
                || !Double.isFinite(current.attackerHealth()) || !Double.isFinite(current.defenderHealth())
                || current.attackerHealth() <= limits.healthFloor() || current.defenderHealth() <= limits.healthFloor()) {
            return 0;
        }
        return Math.min(Math.min(requested, limits.maximumHit()), current.defenderHealth() - limits.healthFloor());
    }
}
