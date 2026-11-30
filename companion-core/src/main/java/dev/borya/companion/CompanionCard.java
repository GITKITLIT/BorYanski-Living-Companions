package dev.borya.companion;

import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Predicate;

/** Public directory information suitable for an independent client view. {@code modId} is player-facing; {@code companionId} is internal. */
public record CompanionCard(UUID companionId, String modId, String name, String symbol, Optional<UUID> ownerId,
        Optional<String> dimension, CompanionLives.Status status, OptionalInt remainingLives, boolean selected) {
    public CompanionCard {
        Objects.requireNonNull(companionId, "companionId");
        Objects.requireNonNull(modId, "modId");
    }
    public enum Filter { ALL, MINE, UNOWNED, REVIVING, ARCHIVED }

    public record Query(Filter filter, LifeFilter lifeFilter, String text, NameOrder order, boolean favoritesOnly,
            Optional<DimensionFilter> dimension, Predicate<Companion.Entity> lowHealth) {
        public Query {
            Objects.requireNonNull(filter, "filter");
            Objects.requireNonNull(lifeFilter, "lifeFilter");
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(order, "order");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(lowHealth, "lowHealth");
        }

        public Query(Filter filter, LifeFilter lifeFilter, String text, NameOrder order, boolean favoritesOnly,
                Optional<DimensionFilter> dimension) {
            this(filter, lifeFilter, text, order, favoritesOnly, dimension, binding -> false);
        }
    }

    public record DimensionFilter(String viewerDimension, boolean sameDimension) {
        public DimensionFilter {
            Objects.requireNonNull(viewerDimension, "viewerDimension");
        }

        boolean matches(Optional<String> dimension) {
            return dimension.filter(id -> id.equals(viewerDimension) == sameDimension).isPresent();
        }
    }

    public enum NameOrder {
        ASCENDING(String.CASE_INSENSITIVE_ORDER),
        DESCENDING(String.CASE_INSENSITIVE_ORDER.reversed());

        private final Comparator<CompanionCard> comparator;

        NameOrder(Comparator<String> names) {
            comparator = Comparator.comparing(CompanionCard::name, names).thenComparing(CompanionCard::companionId);
        }

        Comparator<CompanionCard> comparator() {
            return comparator;
        }
    }

    public enum LifeFilter {
        ALL, ALIVE, REVIVING, ARCHIVED, NEEDS_HELP;

        boolean matches(CompanionLives.Status status) {
            return switch (this) {
                case ALL -> true;
                case ALIVE -> status == CompanionLives.Status.ALIVE;
                case REVIVING -> switch (status) {
                    case REVIVING, WAITING_FOR_ITEM, WAITING_FOR_ADMIN -> true;
                    default -> false;
                };
                case ARCHIVED -> status == CompanionLives.Status.ARCHIVED;
                case NEEDS_HELP -> status == CompanionLives.Status.WAITING_FOR_ITEM
                        || status == CompanionLives.Status.WAITING_FOR_ADMIN;
            };
        }
    }
}
