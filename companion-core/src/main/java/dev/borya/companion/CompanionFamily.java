package dev.borya.companion;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;

/** Family links use permanent UUIDs. Calls come from observed game events on the server thread. */
public final class CompanionFamily {
    private static final int LOVE_THRESHOLD = 75;
    private static final long ENCOUNTER_COOLDOWN = 200;

    public enum Age { NEWBORN, CHILD, TEENAGER, ADULT }
    public enum Encounter {
        TALK(5), PLAY(12), SHARE_FOOD(18), HELP(25), APOLOGIZE(10), QUARREL(-20);

        private final int affinityChange;

        Encounter(int affinityChange) {
            this.affinityChange = affinityChange;
        }
    }

    public record Settings(boolean birthsEnabled, int worldChildLimit, int familyChildLimit, long birthCooldown,
            long childAge, long teenagerAge, long adultAge) {
        public Settings {
            if (worldChildLimit < 1 || familyChildLimit < 1 || familyChildLimit > worldChildLimit
                    || birthCooldown < 0 || childAge < 1 || teenagerAge <= childAge || adultAge <= teenagerAge) {
                throw new IllegalArgumentException("Invalid family and age limits");
            }
        }
    }

    public record Pair(UUID first, UUID second) {
        public Pair {
            if (first.equals(second)) {
                throw new IllegalArgumentException("A companion cannot be paired with itself");
            }
            if (first.compareTo(second) > 0) {
                UUID smaller = second;
                second = first;
                first = smaller;
            }
        }

        public boolean contains(UUID id) {
            return first.equals(id) || second.equals(id);
        }
    }

    public record Bond(int affinity, long lastEncounter) {
        public Bond {
            if (affinity < -100 || affinity > 100 || lastEncounter < 0) {
                throw new IllegalArgumentException("Invalid family encounter history");
            }
        }
    }

    public record Family(UUID id, Pair parents, long formedAt, OptionalLong lastBirth) {
        public Family {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(parents, "parents");
            if (formedAt < 0 || (lastBirth.isPresent() && lastBirth.getAsLong() < formedAt)) {
                throw new IllegalArgumentException("Invalid family timeline");
            }
        }
    }

    public record Lineage(UUID familyId, long bornAt) {
        public Lineage {
            Objects.requireNonNull(familyId, "familyId");
            if (bornAt < 0) {
                throw new IllegalArgumentException("Invalid birth time");
            }
        }
    }

    public record Snapshot(Map<Pair, Bond> bonds, Map<UUID, Family> families, Map<UUID, Lineage> children) {
        public Snapshot {
            bonds = Map.copyOf(bonds);
            families = Map.copyOf(families);
            children = Map.copyOf(children);
        }
    }

    private final CompanionRegistry registry;
    private final Settings settings;
    private final Map<Pair, Bond> bonds = new HashMap<>();
    private final Map<UUID, Family> families = new HashMap<>();
    private final Map<UUID, Lineage> children = new HashMap<>();

    public CompanionFamily(CompanionRegistry registry, Settings settings, Snapshot saved) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.settings = Objects.requireNonNull(settings, "settings");
        saved.families().forEach((id, family) -> {
            if (!id.equals(family.id()) || !known(family.parents())) {
                throw new IllegalArgumentException("Family references missing records");
            }
        });
        saved.children().forEach((id, child) -> {
            var family = saved.families().get(child.familyId());
            if (family == null || registry.find(id).isEmpty() || family.parents().contains(id)
                    || family.lastBirth().isEmpty() || child.bornAt() < family.formedAt()
                    || child.bornAt() > family.lastBirth().getAsLong()
                    || !olderThan(family.parents().first(), child, saved.children())
                    || !olderThan(family.parents().second(), child, saved.children())) {
                throw new IllegalArgumentException("Invalid family lineage");
            }
        });
        if (saved.bonds().keySet().stream().anyMatch(pair -> !known(pair))) {
            throw new IllegalArgumentException("A bond references an unknown companion");
        }
        bonds.putAll(saved.bonds());
        families.putAll(saved.families());
        children.putAll(saved.children());
    }

    private static boolean olderThan(UUID parentId, Lineage child, Map<UUID, Lineage> children) {
        var parent = children.get(parentId);
        return parent == null || parent.bornAt() < child.bornAt();
    }

    public synchronized boolean encounter(Pair pair, Encounter event, long worldTick) {
        var previous = bonds.get(pair);
        if (worldTick < 0 || (previous != null && worldTick - previous.lastEncounter() < ENCOUNTER_COOLDOWN)
                || activeParents(pair).isEmpty()) {
            return false;
        }
        int affinity = previous == null ? 0 : previous.affinity();
        bonds.put(pair, new Bond(Math.clamp(affinity + event.affinityChange, -100, 100), worldTick));
        return true;
    }

    public synchronized boolean form(UUID familyId, Pair pair, long worldTick) {
        if (worldTick < 0 || families.containsKey(familyId) || families.values().stream().anyMatch(family ->
                family.parents().contains(pair.first()) || family.parents().contains(pair.second()))) {
            return false;
        }
        var bond = bonds.get(pair);
        var meeting = activeParents(pair);
        if (bond == null || bond.affinity() < LOVE_THRESHOLD || worldTick < bond.lastEncounter() || meeting.isEmpty()
                || !canParent(meeting.orElseThrow(), worldTick)) {
            return false;
        }
        families.put(familyId, new Family(familyId, pair, worldTick, OptionalLong.empty()));
        return true;
    }

    /** The game adapter verifies proximity, resources and space before requesting a birth. */
    public synchronized Optional<Companion> birth(UUID familyId, UUID childId, UUID creator, String name,
            CompanionProfile.Sex sex, long worldTick, long inheritanceSeed) {
        var family = families.get(familyId);
        if (!settings.birthsEnabled() || family == null || worldTick < family.formedAt()
                || (family.lastBirth().isPresent() && worldTick - family.lastBirth().getAsLong() < settings.birthCooldown())
                || registry.find(childId).isPresent() || countLiving(null) >= settings.worldChildLimit()
                || countLiving(familyId) >= settings.familyChildLimit()) {
            return Optional.empty();
        }
        var parents = activeParents(family.parents());
        if (parents.isEmpty() || !canParent(parents.orElseThrow(), worldTick)) {
            return Optional.empty();
        }
        var matched = parents.orElseThrow();
        var profile = inherit(matched.first().profile(), matched.second().profile(), sex, inheritanceSeed);
        var child = registry.createChild(childId, creator, name, profile);
        children.put(child.id(), new Lineage(familyId, worldTick));
        families.put(familyId, new Family(familyId, family.parents(), family.formedAt(), OptionalLong.of(worldTick)));
        return Optional.of(child);
    }

    public synchronized Age age(UUID id, long worldTick) {
        if (worldTick < 0 || registry.find(id).isEmpty()) {
            throw new IllegalArgumentException("Unknown companion or invalid world tick");
        }
        var lineage = children.get(id);
        if (lineage == null) {
            return Age.ADULT;
        }
        long elapsed = worldTick - lineage.bornAt();
        if (elapsed >= settings.adultAge()) return Age.ADULT;
        if (elapsed >= settings.teenagerAge()) return Age.TEENAGER;
        if (elapsed >= settings.childAge()) return Age.CHILD;
        return Age.NEWBORN;
    }

    public synchronized Set<UUID> familyIds(UUID member) {
        var ids = new HashSet<UUID>();
        families.values().stream().filter(family -> family.parents().contains(member)).map(Family::id).forEach(ids::add);
        var lineage = children.get(member);
        if (lineage != null) {
            ids.add(lineage.familyId());
        }
        return Set.copyOf(ids);
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(bonds, families, children);
    }

    private boolean known(Pair pair) {
        return registry.find(pair.first()).isPresent() && registry.find(pair.second()).isPresent();
    }

    private long countLiving(UUID familyId) {
        return children.entrySet().stream().filter(entry -> familyId == null || entry.getValue().familyId().equals(familyId))
                .filter(entry -> registry.find(entry.getKey()).orElseThrow().lives().status() != CompanionLives.Status.ARCHIVED)
                .count();
    }

    private record Parents(Companion first, Companion second) {}

    private boolean canParent(Parents parents, long worldTick) {
        var first = parents.first().profile().appearance().sex();
        var second = parents.second().profile().appearance().sex();
        return first != second && first != CompanionProfile.Sex.UNSPECIFIED && second != CompanionProfile.Sex.UNSPECIFIED
                && age(parents.first().id(), worldTick) == Age.ADULT && age(parents.second().id(), worldTick) == Age.ADULT;
    }

    private Optional<Parents> activeParents(Pair pair) {
        var first = registry.find(pair.first()).filter(companion -> companion.entity().isPresent());
        var second = registry.find(pair.second()).filter(companion -> companion.entity().isPresent());
        if (first.isEmpty() || second.isEmpty() || !first.orElseThrow().entity().orElseThrow().dimension()
                .equals(second.orElseThrow().entity().orElseThrow().dimension())) {
            return Optional.empty();
        }
        return Optional.of(new Parents(first.orElseThrow(), second.orElseThrow()));
    }

    private static CompanionProfile inherit(CompanionProfile first, CompanionProfile second,
            CompanionProfile.Sex sex, long seed) {
        var a = first.appearance();
        var b = second.appearance();
        var random = new SplittableRandom(seed);
        var look = new CompanionProfile.Appearance(random.nextBoolean() ? a.furRgb() : b.furRgb(),
                random.nextBoolean() ? a.leftEyeRgb() : b.leftEyeRgb(), random.nextBoolean() ? a.rightEyeRgb() : b.rightEyeRgb(),
                CompanionProfile.defaults().appearance().collarRgb(), "", sex);
        var left = first.personality();
        var right = second.personality();
        return new CompanionProfile(look, new CompanionProfile.Personality((left.kindness() + right.kindness()) / 2,
                (left.courage() + right.courage()) / 2, (left.curiosity() + right.curiosity()) / 2, ""));
    }
}
