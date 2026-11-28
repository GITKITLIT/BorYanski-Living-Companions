package dev.borya.companion;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Server-side spatial permissions and build preflight. World changes belong to the game adapter. */
public final class CompanionTerritory {
    private CompanionTerritory() {}

    public enum Operation { ENTER, MINE, BREAK, BUILD, CONTAINER_VIEW, CONTAINER_TAKE, CONTAINER_PUT }
    public enum ScopeKind { GLOBAL, FAMILY, COMPANION }
    public enum Access { ALLOW, DENY }

    public record Actor(UUID companionId, Set<UUID> familyIds) {
        public Actor {
            Objects.requireNonNull(companionId, "companionId");
            familyIds = Set.copyOf(familyIds);
        }
    }

    public record Scope(ScopeKind kind, Optional<UUID> target) {
        public Scope {
            Objects.requireNonNull(kind, "kind");
            if ((kind == ScopeKind.GLOBAL) != target.isEmpty()) {
                throw new IllegalArgumentException("Only a global scope has no target UUID");
            }
        }

        boolean matches(Actor actor) {
            return switch (kind) {
                case GLOBAL -> true;
                case FAMILY -> actor.familyIds().contains(target.orElseThrow());
                case COMPANION -> actor.companionId().equals(target.orElseThrow());
            };
        }
    }

    public record Position(String dimension, int x, int y, int z) {
        public Position {
            resourceId(dimension);
        }
    }

    public record Region(Position first, Position second) {
        public Region {
            if (!first.dimension().equals(second.dimension())) {
                throw new IllegalArgumentException("Both corners must be in the same dimension");
            }
        }

        public boolean contains(Position pos) {
            return first.dimension().equals(pos.dimension()) && between(pos.x(), first.x(), second.x())
                    && between(pos.y(), first.y(), second.y()) && between(pos.z(), first.z(), second.z());
        }

        private static boolean between(int value, int first, int second) {
            return value >= Math.min(first, second) && value <= Math.max(first, second);
        }
    }

    public record WoolLink(UUID companionId, Optional<Position> firstCorner) {
        public WoolLink {
            Objects.requireNonNull(companionId, "companionId");
            Objects.requireNonNull(firstCorner, "firstCorner");
        }

        public WoolLink withFirstCorner(Position corner) {
            return new WoolLink(companionId, Optional.of(corner));
        }

        public Optional<Selection> finish(Position secondCorner) {
            return firstCorner.map(first -> new Selection(companionId, new Region(first, secondCorner)));
        }
    }

    public record Selection(UUID companionId, Region region) {}

    public record Rule(Scope scope, Set<Operation> operations, Access access) {
        public Rule {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(access, "access");
            operations = Set.copyOf(operations);
            if (operations.isEmpty()) {
                throw new IllegalArgumentException("A rule must cover an operation");
            }
        }

        boolean matches(Actor actor, Operation operation) {
            return operations.contains(operation) && scope.matches(actor);
        }
    }

    public record Zone(Region region, Rule rule) {
        public Zone {
            Objects.requireNonNull(region, "region");
            Objects.requireNonNull(rule, "rule");
        }
    }

    public record ContainerRules(List<Rule> rules) {
        public ContainerRules {
            rules = List.copyOf(rules);
            if (rules.stream().anyMatch(rule -> rule.operations().stream().anyMatch(op -> !isContainerOperation(op)))) {
                throw new IllegalArgumentException("Container rules only cover container operations");
            }
        }
    }

    @FunctionalInterface
    public interface WorldPermission {
        /** Checks claims, server protection, loaded state and block-specific restrictions at the current tick. */
        boolean allows(Actor actor, Operation operation, Position position);
    }

    public record Policy(Set<Operation> requireZonedAccess, List<Zone> zones, Map<Position, ContainerRules> containers) {
        public Policy {
            requireZonedAccess = Set.copyOf(requireZonedAccess);
            zones = List.copyOf(zones);
            containers = Map.copyOf(containers);
        }

        public boolean permits(Actor actor, Operation operation, Position at, WorldPermission world) {
            if (!world.allows(actor, operation, at)) {
                return false;
            }
            boolean allowed = !requireZonedAccess.contains(operation);
            for (var zone : zones) {
                if (zone.region().contains(at) && zone.rule().matches(actor, operation)) {
                    if (zone.rule().access() == Access.DENY) {
                        return false;
                    }
                    allowed = true;
                }
            }
            return allowed && (!isContainerOperation(operation) || containerAllows(actor, operation, at));
        }

        private boolean containerAllows(Actor actor, Operation operation, Position position) {
            var rules = containers.get(position);
            if (rules == null) {
                return true;
            }
            boolean allowed = false;
            for (var rule : rules.rules()) {
                if (rule.matches(actor, operation)) {
                    if (rule.access() == Access.DENY) {
                        return false;
                    }
                    allowed = true;
                }
            }
            return allowed;
        }
    }

    public record Placement(Position position, String blockId) {
        public Placement {
            Objects.requireNonNull(position, "position");
            resourceId(blockId);
        }
    }

    public record Material(String itemId, int count) {
        public Material {
            resourceId(itemId);
            if (count < 1 || count > 64) {
                throw new IllegalArgumentException("Invalid placement cost");
            }
        }
    }

    @FunctionalInterface
    public interface MaterialCatalog {
        Optional<Material> forBlock(String blockId);
    }

    public record BuildPlan(List<Placement> placements) {
        public BuildPlan {
            placements = List.copyOf(placements);
            if (placements.isEmpty() || placements.size() > 512) {
                throw new IllegalArgumentException("A build plan has 1 to 512 placements");
            }
            String dimension = placements.getFirst().position().dimension();
            var occupied = new HashSet<Position>();
            for (var placement : placements) {
                if (!dimension.equals(placement.position().dimension()) || !occupied.add(placement.position())) {
                    throw new IllegalArgumentException("Placements must be unique and in one dimension");
                }
            }
        }

        /** Resolve costs from the server's catalog and inventory at the current tick. */
        public boolean canBuild(Actor actor, Policy policy, MaterialCatalog catalog, Map<String, Integer> stock,
                WorldPermission world) {
            var required = new HashMap<String, Integer>();
            for (var placement : placements) {
                if (!policy.permits(actor, Operation.BUILD, placement.position(), world)) {
                    return false;
                }
                var material = catalog.forBlock(placement.blockId());
                if (material.isEmpty()) {
                    return false;
                }
                var cost = material.orElseThrow();
                int count = required.merge(cost.itemId(), cost.count(), Integer::sum);
                if (count > stock.getOrDefault(cost.itemId(), 0)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static boolean isContainerOperation(Operation operation) {
        return operation == Operation.CONTAINER_VIEW || operation == Operation.CONTAINER_TAKE
                || operation == Operation.CONTAINER_PUT;
    }

    private static void resourceId(String value) {
        if (value.length() > 128 || !value.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
            throw new IllegalArgumentException("Invalid registry identifier");
        }
    }
}
