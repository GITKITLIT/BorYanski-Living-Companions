package dev.borya.companion;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Chooses one action from server-observed conditions. The caller rechecks world permissions on execution. */
public record CompanionRoutine(Settings settings, boolean stopped) {
    public enum Mode { OBEDIENT, NORMAL, SEMI_AUTONOMOUS, AUTONOMOUS }
    public enum Absence { WAIT, HOME, SLEEP, NORMAL_LIFE, ASSIGNED_WORK, FAMILY }
    public enum Action {
        WAIT, FLEE, EAT, REST, GO_HOME, FOLLOW_OWNER, CARE_FOR_CHILD, SOCIALIZE, EXPLORE, MINE, BUILD, CONTAINER
    }
    public enum Reason { STOPPED, CHUNK_UNLOADED, DANGER, NEED, REQUEST, CHILD, OWNER_ABSENT, WORK, ROUTINE, IDLE }

    public record Settings(Mode mode, Absence absence, Set<Action> enabled) {
        public Settings {
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(absence, "absence");
            enabled = Set.copyOf(enabled);
        }
    }

    public record Needs(int hunger, int fatigue, int loneliness, int boredom) {
        public Needs {
            if (!valid(hunger) || !valid(fatigue) || !valid(loneliness) || !valid(boredom)) {
                throw new IllegalArgumentException("Needs must be between 0 and 100");
            }
        }

        private static boolean valid(int value) {
            return value >= 0 && value <= 100;
        }
    }

    public record Observation(boolean loaded, boolean ownerPresent, boolean danger, boolean foodAvailable,
            boolean homeKnown, boolean childNeedsCare, Needs needs, Set<Action> worldAllowed,
            Optional<Action> assignedTask, Optional<Action> ownerRequest) {
        public Observation {
            Objects.requireNonNull(needs, "needs");
            worldAllowed = Set.copyOf(worldAllowed);
            Objects.requireNonNull(assignedTask, "assignedTask");
            Objects.requireNonNull(ownerRequest, "ownerRequest");
        }
    }

    public record Decision(Action action, Reason reason) {}

    public CompanionRoutine {
        Objects.requireNonNull(settings, "settings");
    }

    public static CompanionRoutine defaults() {
        return new CompanionRoutine(new Settings(Mode.NORMAL, Absence.NORMAL_LIFE, EnumSet.allOf(Action.class)), false);
    }

    public Decision decide(Observation world, CompanionProfile.Personality personality) {
        if (stopped) {
            return new Decision(Action.WAIT, Reason.STOPPED);
        }
        if (!world.loaded()) {
            return new Decision(Action.WAIT, Reason.CHUNK_UNLOADED);
        }
        if (world.danger()) {
            return new Decision(canRun(Action.FLEE, world) ? Action.FLEE : Action.WAIT, Reason.DANGER);
        }
        var urgent = meetNeeds(world, 90);
        if (urgent.isPresent()) {
            return urgent.orElseThrow();
        }
        var request = world.ownerRequest().filter(action -> world.ownerPresent() && canRun(action, world));
        if (settings.mode() == Mode.OBEDIENT && request.isPresent()) {
            return new Decision(request.orElseThrow(), Reason.REQUEST);
        }
        if (world.childNeedsCare() && canRun(Action.CARE_FOR_CHILD, world)) {
            return new Decision(Action.CARE_FOR_CHILD, Reason.CHILD);
        }
        var need = meetNeeds(world, 65);
        if (need.isPresent()) {
            return need.orElseThrow();
        }
        var assigned = world.assignedTask().filter(action -> canRun(action, world));
        if (!world.ownerPresent() && settings.absence() != Absence.NORMAL_LIFE) {
            var action = switch (settings.absence()) {
                case HOME -> Action.GO_HOME;
                case SLEEP -> Action.REST;
                case ASSIGNED_WORK -> assigned.orElse(Action.WAIT);
                default -> Action.WAIT;
            };
            return new Decision(canRun(action, world) ? action : Action.WAIT, Reason.OWNER_ABSENT);
        }
        if (settings.mode() != Mode.AUTONOMOUS && request.isPresent()) {
            return new Decision(request.orElseThrow(), Reason.REQUEST);
        }
        if (assigned.isPresent()) {
            return new Decision(assigned.orElseThrow(), Reason.WORK);
        }
        if (world.needs().loneliness() >= 70 && canRun(Action.SOCIALIZE, world)) {
            return new Decision(Action.SOCIALIZE, Reason.NEED);
        }
        int boredomThreshold = 85 - personality.curiosity() / 2;
        if (world.needs().boredom() >= boredomThreshold && canRun(Action.EXPLORE, world)
                && (settings.mode() == Mode.SEMI_AUTONOMOUS || settings.mode() == Mode.AUTONOMOUS)) {
            return new Decision(Action.EXPLORE, Reason.ROUTINE);
        }
        return request.map(action -> new Decision(action, Reason.REQUEST))
                .orElseGet(() -> new Decision(Action.WAIT, Reason.IDLE));
    }

    private Optional<Decision> meetNeeds(Observation world, int threshold) {
        if (world.needs().hunger() >= threshold && canRun(Action.EAT, world)) {
            return Optional.of(new Decision(Action.EAT, Reason.NEED));
        }
        if (world.needs().fatigue() >= threshold && canRun(Action.REST, world)) {
            return Optional.of(new Decision(Action.REST, Reason.NEED));
        }
        return Optional.empty();
    }

    private boolean canRun(Action action, Observation world) {
        if (action == Action.WAIT) {
            return true;
        }
        if (!world.worldAllowed().contains(action) || (action != Action.FLEE && !settings.enabled().contains(action))) {
            return false;
        }
        return switch (action) {
            case EAT -> world.foodAvailable();
            case GO_HOME -> world.homeKnown();
            case FOLLOW_OWNER -> world.ownerPresent();
            case CARE_FOR_CHILD -> world.childNeedsCare();
            default -> true;
        };
    }
}
