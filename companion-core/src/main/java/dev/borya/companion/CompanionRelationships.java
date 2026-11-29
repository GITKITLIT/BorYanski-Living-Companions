package dev.borya.companion;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record CompanionRelationships(Map<UUID, Bond> bonds, Optional<Offer> offer) {
    static final int TAMING_TRUST = 60;
    private static final int HISTORY_LIMIT = 16;
    private static final long REWARD_COOLDOWN = 200;
    private static final Bond STRANGER = new Bond(0, -1, List.of());

    public enum Interaction {
        PET(5), FEED(8), GIFT(12), HELP(15), INSULT(-10), HURT(-20);

        private final int trustChange;

        Interaction(int trustChange) {
            this.trustChange = trustChange;
        }
    }

    public enum Status { STRANGER, ACQUAINTANCE, FRIEND, OWNER, ENEMY }

    public record Event(Interaction interaction, long worldTick) {
        public Event {
            Objects.requireNonNull(interaction, "interaction");
            if (worldTick < 0) {
                throw new IllegalArgumentException("Invalid interaction tick");
            }
        }
    }

    public record Bond(int trust, long lastRewardTick, List<Event> history) {
        public Bond {
            history = List.copyOf(history);
            if (trust < -100 || trust > 100 || lastRewardTick < -1 || history.size() > HISTORY_LIMIT) {
                throw new IllegalArgumentException("Invalid relationship history");
            }
        }

        public Status status(boolean isOwner) {
            if (isOwner) {
                return Status.OWNER;
            }
            if (trust >= 40) {
                return Status.FRIEND;
            }
            if (trust <= -40) {
                return Status.ENEMY;
            }
            return history.isEmpty() ? Status.STRANGER : Status.ACQUAINTANCE;
        }

        Optional<Bond> afterInteraction(Event event) {
            if (!history.isEmpty() && (event.worldTick() < history.getLast().worldTick()
                    || history.contains(event))) {
                return Optional.empty();
            }
            boolean reward = event.interaction().trustChange > 0;
            if (reward && lastRewardTick >= 0 && event.worldTick() - lastRewardTick < REWARD_COOLDOWN) {
                return Optional.empty();
            }
            var events = new ArrayList<>(history);
            if (events.size() == HISTORY_LIMIT) {
                events.removeFirst();
            }
            events.add(event);
            int updatedTrust = Math.clamp(trust + event.interaction().trustChange, -100, 100);
            return Optional.of(new Bond(updatedTrust, reward ? event.worldTick() : lastRewardTick, events));
        }
    }

    public record Offer(UUID candidateId, Optional<UUID> approvedOwner, long offeredAt, long expiresAt, UUID id) {
        public Offer(UUID candidateId, Optional<UUID> approvedOwner, long offeredAt, long expiresAt) {
            this(candidateId, approvedOwner, offeredAt, expiresAt, UUID.randomUUID());
        }

        public Offer {
            Objects.requireNonNull(candidateId, "candidateId");
            Objects.requireNonNull(approvedOwner, "approvedOwner");
            if (offeredAt < 0 || expiresAt <= offeredAt || approvedOwner.equals(Optional.of(candidateId))) {
                throw new IllegalArgumentException("Invalid ownership offer");
            }
            if (id == null) {
                // Older world snapshots omitted the offer ID. Give them a stable ID across reloads.
                String key = candidateId + ":" + approvedOwner.map(UUID::toString).orElse("") + ":" + offeredAt + ":" + expiresAt;
                id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
            }
        }

        boolean isActive(long worldTick) {
            return worldTick >= offeredAt && worldTick < expiresAt;
        }
    }

    public CompanionRelationships {
        bonds = Map.copyOf(bonds);
        Objects.requireNonNull(offer, "offer");
    }

    public static CompanionRelationships empty() {
        return new CompanionRelationships(Map.of(), Optional.empty());
    }

    public Bond bond(UUID playerId) {
        return bonds.getOrDefault(playerId, STRANGER);
    }

    Optional<CompanionRelationships> afterInteraction(UUID playerId, Event event) {
        return bond(playerId).afterInteraction(event).map(updated -> {
            var players = new HashMap<>(bonds);
            players.put(playerId, updated);
            return new CompanionRelationships(players, offer);
        });
    }

    CompanionRelationships withOffer(Optional<Offer> updated) {
        return new CompanionRelationships(bonds, updated);
    }
}
