package dev.borya.companion;

import dev.borya.companion.CompanionSkillRegistry.PurchaseResult;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** One authoritative registry per server world. The adapter owns game entities and durable saves. */
public final class CompanionRegistry {
    public static final int EXPERIENCE_PER_SKILL_POINT = 5;
    public static final int MAX_FAVORITES = 64;
    private static final int SNAPSHOT_VERSION = 2;
    /** Version 1 snapshots predate mod IDs and are migrated deterministically on restore. */
    private static final int LEGACY_SNAPSHOT_VERSION = 1;
    private static final long OWNERSHIP_OFFER_TICKS = 1_200;

    private final CompanionSkillRegistry skills;
    private final CompanionLives.Policy defaultLifePolicy;
    private final int ownerLimit;
    private final Map<UUID, Entry> companions = new HashMap<>();
    private final Map<UUID, UUID> entityOwners = new HashMap<>();
    private final Map<UUID, Selection> selections = new HashMap<>();
    private final Map<UUID, Set<UUID>> favorites = new HashMap<>();
    private boolean legacySkillsImported;
    private CompanionIds ids = new CompanionIds();
    private boolean idsMigrated;

    public CompanionRegistry(Map<String, Integer> skillCosts, CompanionLives.Policy defaultLifePolicy, int ownerLimit) {
        skills = new CompanionSkillRegistry(skillCosts);
        this.defaultLifePolicy = Objects.requireNonNull(defaultLifePolicy, "defaultLifePolicy");
        if (ownerLimit < 1) {
            throw new IllegalArgumentException("Owner limit must be positive");
        }
        this.ownerLimit = ownerLimit;
    }

    public synchronized Companion create(UUID companionId, UUID creatorId, Optional<UUID> ownerId, String name) {
        return create(companionId, creatorId, ownerId, name, Optional.empty(), CompanionProfile.defaults());
    }

    public synchronized Companion createBound(UUID companionId, UUID creatorId, Optional<UUID> ownerId, String name,
            Companion.Entity entity) {
        return createBound(companionId, creatorId, ownerId, name, entity, CompanionProfile.defaults());
    }

    public synchronized Companion createBound(UUID companionId, UUID creatorId, Optional<UUID> ownerId, String name,
            Companion.Entity entity, CompanionProfile profile) {
        return create(companionId, creatorId, ownerId, name, Optional.of(entity), profile);
    }

    private Companion create(UUID companionId, UUID creatorId, Optional<UUID> ownerId, String name,
            Optional<Companion.Entity> entity, CompanionProfile profile) {
        if (ownerId.isPresent() && !hasOwnerCapacity(ownerId.orElseThrow())) {
            throw new IllegalArgumentException("The player already owns the maximum number of companions");
        }
        return registerNew(companionId, creatorId, ownerId, name, entity, profile);
    }

    synchronized Companion createChild(UUID companionId, UUID creatorId, String name, CompanionProfile profile) {
        return registerNew(companionId, creatorId, Optional.empty(), name, Optional.empty(), profile);
    }

    private Companion registerNew(UUID companionId, UUID creatorId, Optional<UUID> ownerId, String name,
            Optional<Companion.Entity> entity, CompanionProfile profile) {
        var companion = new Companion(new CompanionSkillState(companionId, ownerId, 0, Set.of()), creatorId, name,
                entity, 0, CompanionLives.initial(defaultLifePolicy), profile, CompanionRelationships.empty());
        if (companions.containsKey(companionId) || (entity.isPresent() && !canBindEntity(companionId, entity.get()))) {
            throw new IllegalArgumentException("Duplicate companion or entity UUID: " + companionId);
        }
        ids.issue(companionId, companion.name());
        try {
            register(companion);
        } catch (RuntimeException failure) {
            ids.retire(companionId);
            throw failure;
        }
        return companion;
    }

    /** Trusted server lookup. Use public cards and player-specific projections for clients. */
    public synchronized Optional<Companion> find(UUID companionId) {
        return Optional.ofNullable(companions.get(companionId)).map(Entry::snapshot);
    }

    /** The permanent player-facing ID ({@code Botya1}, {@code Мурка2}, {@code Борянский хан3}). */
    public synchronized Optional<String> modId(UUID companionId) {
        return ids.idOf(companionId);
    }

    /** True when restoring a version 1 snapshot assigned permanent mod IDs that must now be persisted. */
    public synchronized boolean idsMigrated() {
        return idsMigrated;
    }

    /** Resolves user-entered mod ID (case/whitespace/NFC-insensitive) to internal UUID. Raw UUIDs never resolve. */
    public synchronized Optional<UUID> resolve(String modId) {
        return ids.resolve(modId);
    }

    public synchronized Optional<Companion> findByModId(String modId) {
        return ids.resolve(modId).flatMap(this::find);
    }

    /** Tab-completion candidates: mod IDs matching {@code prefix} among the viewer's visible companions. */
    public synchronized List<String> suggestModIds(UUID viewer, CompanionCard.Filter filter, String prefix, int limit) {
        Objects.requireNonNull(viewer, "viewer");
        var visible = companions.values().stream()
                .filter(entry -> matchesEntry(entry, filter, viewer))
                .map(entry -> entry.id).toList();
        return ids.suggest(visible, prefix, limit);
    }

    /** Tab-completion candidates: mod IDs matching {@code prefix} among an explicit candidate UUID collection. */
    public synchronized List<String> suggestModIds(Collection<UUID> candidates, String prefix, int limit) {
        return ids.suggest(candidates, prefix, limit);
    }

    /** Looks up a currently bound physical UUID without loading a chunk. */
    public synchronized Optional<Companion> findByEntity(UUID entityId) {
        return find(entityOwners.get(entityId));
    }

    public synchronized List<Companion.Entity> boundEntities() {
        return entityOwners.values().stream().map(companions::get).map(entry -> entry.entity).toList();
    }

    public synchronized int size() {
        return companions.size();
    }

    public synchronized List<UUID> awaitingAutomaticRevival() {
        return companions.values().stream().filter(entry -> entry.lives.status() == CompanionLives.Status.REVIVING)
                .map(entry -> entry.id).sorted().toList();
    }

    /** Trusted administrator operation. A policy change does not rewrite death history. */
    public synchronized boolean setInitialLifePolicy(UUID companionId, CompanionLives.Policy policy) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isAlive() || !entry.lives.deaths().isEmpty()) {
            return false;
        }
        entry.lives = CompanionLives.initial(policy);
        return true;
    }

    public synchronized boolean adjustLivingCount(UUID companionId, int value, boolean add) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isAlive() || entry.lives.policy().mode() != CompanionLives.Mode.LIMITED || value < 1) {
            return false;
        }
        var lives = entry.lives;
        long next = add ? (long) lives.remaining() + value : value;
        if (next > lives.policy().maxLives()) {
            return false;
        }
        entry.lives = new CompanionLives(lives.policy(), (int) next, lives.status(), lives.deaths());
        return true;
    }

    public synchronized boolean rename(UUID actor, UUID companionId, String name) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isOwnedBy(actor)) {
            return false;
        }
        entry.name = Companion.normalizeName(name);
        return true;
    }

    public synchronized PurchaseResult purchase(UUID actor, UUID companionId, String skillId) {
        var entry = companions.get(companionId);
        if (entry != null && entry.lives.status() != CompanionLives.Status.ALIVE) {
            return PurchaseResult.FORBIDDEN;
        }
        return skills.purchase(actor, companionId, skillId);
    }

    public synchronized void grantPoints(UUID companionId, int amount) {
        skills.grantPoints(companionId, amount);
    }

    public synchronized void grantExperience(UUID companionId, long amount) {
        var entry = companions.get(companionId);
        if (entry == null || amount <= 0) {
            throw new IllegalArgumentException("Grant positive experience to a registered companion");
        }
        entry.experience = Math.addExact(entry.experience, amount);
    }

    /** Awards one experience from a server-observed activity of the current physical companion. */
    public synchronized boolean earnExperience(Companion.Entity source) {
        var entry = companions.get(entityOwners.get(source.entityId()));
        if (entry == null || !entry.isAlive() || !source.equals(entry.entity) || entry.experience == Long.MAX_VALUE) {
            return false;
        }
        long experience = entry.experience + 1;
        if (experience % EXPERIENCE_PER_SKILL_POINT == 0 && entry.skillState().availablePoints() < Integer.MAX_VALUE) {
            skills.grantPoints(entry.id, 1);
        }
        entry.experience = experience;
        return true;
    }

    /** Imports server-normalized legacy skill data once for the whole world, into one empty record. */
    public synchronized boolean importLegacySkills(UUID targetId, int availablePoints, Set<String> unlocked) {
        if (legacySkillsImported || !companions.containsKey(targetId)
                || !skills.importLegacy(targetId, availablePoints, unlocked)) {
            return false;
        }
        legacySkillsImported = true;
        return true;
    }

    public synchronized boolean hasImportedLegacySkills() {
        return legacySkillsImported;
    }

    /** Binds the first physical entity or records the same entity's dimension change. */
    public synchronized boolean bindEntity(UUID companionId, Companion.Entity entity) {
        var entry = companions.get(companionId);
        if (entry == null || entry.lives.status() != CompanionLives.Status.ALIVE || !canBind(entry, entity)
                || entry.lives.deaths().stream().anyMatch(death -> death.entityId().equals(entity.entityId()))
                || (entry.entity != null && !entry.entity.entityId().equals(entity.entityId()))) {
            return false;
        }
        bind(entry, entity);
        return true;
    }

    public synchronized boolean recordDeath(UUID companionId, CompanionLives.Death death) {
        var entry = companions.get(companionId);
        if (entry == null || entry.entity == null || !entry.entity.entityId().equals(death.entityId())) {
            return false;
        }
        var after = entry.lives.afterDeath(death);
        entityOwners.remove(death.entityId());
        entry.entity = null;
        entry.lives = after;
        entry.relationships = entry.relationships.withOffer(Optional.empty());
        return true;
    }

    /** Accepts a replacement chosen by trusted server code after spawn eligibility and safety checks. */
    public synchronized boolean recordRevival(UUID companionId, Companion.Entity replacement,
            CompanionLives.Trigger trigger, long worldTick) {
        var entry = companions.get(companionId);
        if (entry == null || !canBind(entry, replacement)) {
            return false;
        }
        var revived = entry.lives.afterRevival(Objects.requireNonNull(trigger, "trigger"), worldTick,
                replacement.entityId());
        if (revived.isEmpty()) {
            return false;
        }
        entry.lives = revived.orElseThrow();
        bind(entry, replacement);
        return true;
    }

    public List<CompanionCard> list(UUID viewer, CompanionCard.Filter filter, String query,
            int offset, int limit) {
        return list(viewer, new CompanionCard.Query(filter, CompanionCard.LifeFilter.ALL, query,
                CompanionCard.NameOrder.ASCENDING, false, Optional.empty()), offset, limit);
    }

    public synchronized List<CompanionCard> list(UUID viewer, CompanionCard.Query query, int offset, int limit) {
        Objects.requireNonNull(viewer, "viewer");
        if (query.text().length() > 64 || offset < 0 || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid companion search or page bounds");
        }
        if (offset >= companions.size()) {
            return List.of();
        }
        String needle = query.text().strip().toLowerCase(Locale.ROOT);
        String needleKey = needle.isEmpty() ? "" : CompanionIds.key(needle);
        var entries = query.favoritesOnly() ? favorites.getOrDefault(viewer, Set.of()).stream().map(companions::get)
                : companions.values().stream();
        var dimension = query.dimension().orElse(null);
        return entries.filter(Objects::nonNull)
                .filter(entry -> matchesEntry(entry, query.filter(), viewer))
                .filter(entry -> dimension == null || dimension.matches(Optional.ofNullable(entry.entity).map(Companion.Entity::dimension)))
                .filter(entry -> needle.isEmpty()
                        || entry.name.toLowerCase(Locale.ROOT).contains(needle)
                        || ids.keyOf(entry.id).map(key -> key.contains(needleKey)).orElse(false))
                .filter(entry -> matchesLifeFilter(entry, query))
                .map(entry -> entry.card(viewer))
                .sorted(query.order().comparator()).skip(offset).limit(limit).toList();
    }

    private static boolean matchesLifeFilter(Entry entry, CompanionCard.Query query) {
        if (query.lifeFilter() == CompanionCard.LifeFilter.NEEDS_HELP && entry.lives.status() == CompanionLives.Status.ALIVE) {
            return entry.entity != null && query.lowHealth().test(entry.entity);
        }
        return query.lifeFilter().matches(entry.lives.status());
    }

    public synchronized boolean select(UUID viewer, UUID companionId) {
        Objects.requireNonNull(viewer, "viewer");
        if (!companions.containsKey(companionId)) {
            return false;
        }
        if (!isSelected(viewer, companionId)) {
            selections.put(viewer, new Selection(companionId, UUID.randomUUID()));
        }
        return true;
    }

    /** A session can distinguish A → B → A from an unchanged selection of A. */
    public record Selection(UUID companionId, UUID revision) {}

    public synchronized Optional<Selection> selection(UUID viewer) {
        return Optional.ofNullable(selections.get(viewer));
    }

    public synchronized Optional<CompanionCard> selected(UUID viewer) {
        return selection(viewer).map(value -> companions.get(value.companionId())).map(entry -> entry.card(viewer));
    }

    private boolean isSelected(UUID viewer, UUID companionId) {
        var selected = selections.get(viewer);
        return selected != null && companionId.equals(selected.companionId());
    }

    public enum FavoriteResult { UPDATED, UNCHANGED, MISSING, LIMIT }

    public synchronized Set<UUID> favorites(UUID viewer) {
        return Set.copyOf(favorites.getOrDefault(viewer, Set.of()));
    }

    public synchronized FavoriteResult setFavorite(UUID viewer, UUID target, boolean marked) {
        Objects.requireNonNull(viewer, "viewer");
        if (!companions.containsKey(target)) {
            return FavoriteResult.MISSING;
        }
        var current = favorites.get(viewer);
        if (marked == (current != null && current.contains(target))) {
            return FavoriteResult.UNCHANGED;
        }
        if (marked) {
            if (current != null && current.size() >= MAX_FAVORITES) {
                return FavoriteResult.LIMIT;
            }
            favorites.computeIfAbsent(viewer, ignored -> new HashSet<>()).add(target);
        } else {
            current.remove(target);
            if (current.isEmpty()) {
                favorites.remove(viewer);
            }
        }
        return FavoriteResult.UPDATED;
    }

    public synchronized boolean updateProfile(UUID actor, UUID companionId, CompanionProfile profile) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isOwnedBy(actor)) {
            return false;
        }
        entry.profile = Objects.requireNonNull(profile, "profile");
        return true;
    }

    public synchronized boolean configureRoutine(UUID actor, UUID companionId, CompanionRoutine.Settings settings) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isOwnedBy(actor)) {
            return false;
        }
        entry.routine = new CompanionRoutine(settings, entry.routine.stopped());
        return true;
    }

    public synchronized boolean setEmergencyStop(UUID actor, UUID companionId, boolean stopped) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isOwnedBy(actor)) {
            return false;
        }
        if (entry.routine.stopped() != stopped) {
            entry.routine = new CompanionRoutine(entry.routine.settings(), stopped);
        }
        return true;
    }

    public synchronized boolean isEmergencyStopped(UUID entityId) {
        var entry = companions.get(entityOwners.get(entityId));
        return entry != null && entry.routine.stopped();
    }

    public synchronized Optional<CompanionRoutine.Decision> decideRoutine(UUID companionId,
            CompanionRoutine.Observation world) {
        var entry = companions.get(companionId);
        return entry == null || !entry.isAlive() || entry.entity == null ? Optional.empty()
                : Optional.of(entry.routine.decide(world, entry.profile.personality()));
    }

    /** Called for an observed server-side action by the identified player. */
    public synchronized boolean recordInteraction(UUID companionId, UUID player, CompanionRelationships.Event event) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isAlive()) {
            return false;
        }
        var updated = entry.relationships.afterInteraction(player, event);
        if (updated.isEmpty()) {
            return false;
        }
        entry.relationships = updated.orElseThrow();
        return true;
    }

    public record RelationshipView(CompanionRelationships.Status status, CompanionRelationships.Bond bond) {}

    public synchronized Optional<RelationshipView> relationship(UUID viewer, UUID companionId) {
        return Optional.ofNullable(companions.get(companionId)).map(entry -> {
            var bond = entry.relationships.bond(viewer);
            return new RelationshipView(bond.status(entry.isOwnedBy(viewer)), bond);
        });
    }

    /** Called by the server when an unowned companion is ready to offer adoption. */
    public synchronized boolean offerAdoption(UUID companionId, UUID candidate, long worldTick) {
        var entry = companions.get(companionId);
        return entry != null && entry.isAlive() && entry.skillState().ownerId().isEmpty()
                && hasTamingTrust(entry, candidate) && hasOwnerCapacity(candidate)
                && makeOffer(entry, candidate, Optional.empty(), worldTick);
    }

    public synchronized boolean offerTransfer(UUID actor, UUID companionId, UUID candidate, long worldTick) {
        var entry = companions.get(companionId);
        return entry != null && entry.isAlive() && entry.isOwnedBy(actor) && !actor.equals(candidate)
                && hasOwnerCapacity(candidate) && makeOffer(entry, candidate, Optional.of(actor), worldTick);
    }

    public synchronized Optional<CompanionRelationships.Offer> pendingOffer(UUID viewer, UUID companionId,
            long worldTick) {
        var entry = companions.get(companionId);
        return entry == null ? Optional.empty() : entry.relationships.offer()
                .filter(offer -> offer.candidateId().equals(viewer) && offer.isActive(worldTick));
    }

    public record TransferInvitation(UUID companionId, String name, UUID ownerId, UUID offerId, long expiresAt) {}

    public synchronized List<TransferInvitation> incomingTransfers(UUID candidate, long worldTick, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid transfer inbox page");
        }
        return companions.values().stream().flatMap(entry -> entry.relationships.offer().stream()
                        .filter(offer -> offer.candidateId().equals(candidate) && isActiveTransfer(entry, offer, worldTick))
                        .map(offer -> new TransferInvitation(entry.id, entry.name, offer.approvedOwner().orElseThrow(),
                                offer.id(), offer.expiresAt())))
                .sorted(Comparator.comparingLong(TransferInvitation::expiresAt).thenComparing(TransferInvitation::companionId))
                .skip(offset).limit(limit).toList();
    }

    public synchronized boolean acceptTransfer(UUID actor, UUID companionId, UUID offerId, long worldTick) {
        return addressedTransfer(actor, companionId, offerId, worldTick).isPresent()
                && acceptOwnership(actor, companionId, worldTick);
    }

    public synchronized boolean declineTransfer(UUID actor, UUID companionId, UUID offerId, long worldTick) {
        var entry = addressedTransfer(actor, companionId, offerId, worldTick).orElse(null);
        if (entry == null) {
            return false;
        }
        entry.relationships = entry.relationships.withOffer(Optional.empty());
        return true;
    }

    public synchronized boolean cancelTransfer(UUID actor, UUID companionId, long worldTick) {
        var entry = companions.get(companionId);
        if (entry == null || !entry.isOwnedBy(actor)
                || entry.relationships.offer().filter(offer -> isActiveTransfer(entry, offer, worldTick)).isEmpty()) {
            return false;
        }
        entry.relationships = entry.relationships.withOffer(Optional.empty());
        return true;
    }

    private Optional<Entry> addressedTransfer(UUID actor, UUID companionId, UUID offerId, long worldTick) {
        var entry = companions.get(companionId);
        return entry == null ? Optional.empty() : entry.relationships.offer()
                .filter(offer -> offer.candidateId().equals(actor) && offer.id().equals(offerId)
                        && isActiveTransfer(entry, offer, worldTick))
                .map(offer -> entry);
    }

    private static boolean isActiveTransfer(Entry entry, CompanionRelationships.Offer offer, long worldTick) {
        return entry.isAlive() && offer.isActive(worldTick) && offer.approvedOwner().isPresent()
                && entry.skillState().ownerId().equals(offer.approvedOwner());
    }

    public synchronized boolean acceptOwnership(UUID actor, UUID companionId, long worldTick) {
        var entry = companions.get(companionId);
        var offer = pendingOffer(actor, companionId, worldTick);
        if (offer.isEmpty() || !entry.isAlive()) {
            return false;
        }
        var accepted = offer.orElseThrow();
        var owner = entry.skillState().ownerId();
        if (!owner.equals(accepted.approvedOwner()) || !hasOwnerCapacity(actor)
                || (owner.isEmpty() && !hasTamingTrust(entry, actor))) {
            return false;
        }
        changeOwner(entry, Optional.of(actor));
        return true;
    }

    /** Releases only the ownership and skill state observed when the server offered confirmation. */
    public synchronized boolean releaseOwnership(UUID actor, UUID companionId, CompanionSkillState expected) {
        var entry = companions.get(companionId);
        if (entry == null || entry.skillState() != expected || !entry.isOwnedBy(actor)) {
            return false;
        }
        changeOwner(entry, Optional.empty());
        return true;
    }

    /** The adapter checks the caller and publishes the resulting snapshot before removing world entities. */
    public synchronized boolean removeCompanion(UUID companionId, CompanionSkillState expected) {
        var entry = companions.get(companionId);
        if (entry == null || entry.skillState() != expected) {
            return false;
        }
        if (entry.entity != null) {
            entityOwners.remove(entry.entity.entityId(), companionId);
        }
        selections.values().removeIf(selection -> companionId.equals(selection.companionId()));
        favorites.values().removeIf(marked -> marked.remove(companionId) && marked.isEmpty());
        skills.unregister(companionId);
        companions.remove(companionId);
        ids.retire(companionId);
        return true;
    }

    private void changeOwner(Entry entry, Optional<UUID> newOwner) {
        var previousOwner = entry.skillState().ownerId();
        skills.changeOwner(entry.id, newOwner);
        previousOwner.filter(previous -> isSelected(previous, entry.id)).ifPresent(selections::remove);
        entry.relationships = entry.relationships.withOffer(Optional.empty());
    }

    /** {@code ids} is null only in a version 1 snapshot written before mod IDs existed. */
    public record Snapshot(int version, List<Companion> companions, Map<UUID, UUID> selections,
            boolean legacySkillsImported, Map<UUID, Set<UUID>> favorites, CompanionIds.State ids) {
        public Snapshot {
            companions = List.copyOf(companions);
            selections = Map.copyOf(selections);
            var immutableFavorites = new HashMap<UUID, Set<UUID>>();
            favorites.forEach((viewer, marked) -> immutableFavorites.put(viewer, Set.copyOf(marked)));
            favorites = Map.copyOf(immutableFavorites);
        }

        public Snapshot(int version, List<Companion> companions, Map<UUID, UUID> selections,
                boolean legacySkillsImported, Map<UUID, Set<UUID>> favorites) {
            this(version, companions, selections, legacySkillsImported, favorites, null);
        }

        public Snapshot(int version, List<Companion> companions, Map<UUID, UUID> selections,
                boolean legacySkillsImported) {
            this(version, companions, selections, legacySkillsImported, Map.of(), null);
        }
    }

    public synchronized Snapshot snapshot() {
        var records = companions.values().stream().map(Entry::snapshot).sorted(Comparator.comparing(Companion::id)).toList();
        var selectedIds = new HashMap<UUID, UUID>();
        selections.forEach((viewer, selection) -> selectedIds.put(viewer, selection.companionId()));
        return new Snapshot(SNAPSHOT_VERSION, records, selectedIds, legacySkillsImported, favorites, ids.state());
    }

    public static CompanionRegistry restore(Map<String, Integer> skillCosts, CompanionLives.Policy defaultLifePolicy,
            int ownerLimit, Snapshot snapshot) {
        if (snapshot.version() != SNAPSHOT_VERSION && snapshot.version() != LEGACY_SNAPSHOT_VERSION) {
            throw new IllegalArgumentException("Unsupported companion snapshot version: " + snapshot.version());
        }
        var registry = new CompanionRegistry(skillCosts, defaultLifePolicy, ownerLimit);
        snapshot.companions().forEach(registry::register);
        registry.restoreIds(snapshot);
        snapshot.selections().forEach((viewer, target) -> {
            if (!registry.select(viewer, target)) {
                throw new IllegalArgumentException("Selection references an unknown companion: " + target);
            }
        });
        snapshot.favorites().forEach((viewer, marked) -> {
            if (marked.size() > MAX_FAVORITES || !registry.companions.keySet().containsAll(marked)) {
                throw new IllegalArgumentException("Invalid companion favorites");
            }
            if (!marked.isEmpty()) {
                registry.favorites.put(viewer, new HashSet<>(marked));
            }
        });
        registry.legacySkillsImported = snapshot.legacySkillsImported();
        return registry;
    }

    /** Version 2 carries the ID ledger; version 1 assigns permanent IDs once in UUID order. */
    private void restoreIds(Snapshot snapshot) {
        if (snapshot.version() == LEGACY_SNAPSHOT_VERSION) {
            if (snapshot.ids() != null) {
                throw new IllegalArgumentException("Legacy snapshot cannot carry companion IDs");
            }
            var legacy = companions.values().stream().sorted(Comparator.comparing(entry -> entry.id))
                    .map(entry -> Map.entry(entry.id, entry.name)).toList();
            ids.migrate(legacy);
            idsMigrated = !legacy.isEmpty();
            return;
        }
        if (snapshot.ids() == null) {
            throw new IllegalArgumentException("Missing companion ID ledger");
        }
        ids = CompanionIds.restore(snapshot.ids());
        if (ids.size() != companions.size() || !companions.keySet().stream().allMatch(ids::hasId)) {
            throw new IllegalArgumentException("Companion IDs do not match the registered companions");
        }
    }

    private void register(Companion companion) {
        var entry = new Entry(companion);
        if (companions.containsKey(entry.id) || (entry.entity != null && !canBind(entry, entry.entity))) {
            throw new IllegalArgumentException("Duplicate companion or entity UUID: " + entry.id);
        }
        skills.register(companion.skills());
        companions.put(entry.id, entry);
        if (entry.entity != null) {
            bind(entry, entry.entity);
        }
    }

    private boolean hasOwnerCapacity(UUID owner) {
        return companions.values().stream().filter(entry -> entry.isOwnedBy(owner))
                .filter(entry -> entry.lives.status() != CompanionLives.Status.ARCHIVED).count() < ownerLimit;
    }

    private static boolean matchesEntry(Entry entry, CompanionCard.Filter filter, UUID viewer) {
        return switch (filter) {
            case ALL -> true;
            case MINE -> entry.isOwnedBy(viewer);
            case UNOWNED -> entry.skillState().ownerId().isEmpty();
            case REVIVING -> CompanionCard.LifeFilter.REVIVING.matches(entry.lives.status());
            case ARCHIVED -> CompanionCard.LifeFilter.ARCHIVED.matches(entry.lives.status());
        };
    }

    private static boolean hasTamingTrust(Entry entry, UUID candidate) {
        return entry.relationships.bond(candidate).trust() >= CompanionRelationships.TAMING_TRUST;
    }

    private static boolean makeOffer(Entry entry, UUID candidate, Optional<UUID> owner, long worldTick) {
        if (worldTick < 0 || worldTick > Long.MAX_VALUE - OWNERSHIP_OFFER_TICKS
                || entry.relationships.offer().filter(offer -> worldTick < offer.expiresAt()).isPresent()) {
            return false;
        }
        var offer = new CompanionRelationships.Offer(candidate, owner, worldTick,
                worldTick + OWNERSHIP_OFFER_TICKS);
        entry.relationships = entry.relationships.withOffer(Optional.of(offer));
        return true;
    }

    private boolean canBind(Entry entry, Companion.Entity entity) {
        return canBindEntity(entry.id, entity);
    }

    private boolean canBindEntity(UUID companionId, Companion.Entity entity) {
        UUID entityId = entity.entityId();
        UUID assigned = entityOwners.get(entityId);
        return !companionId.equals(entityId) && (assigned == null || assigned.equals(companionId));
    }

    private void bind(Entry entry, Companion.Entity entity) {
        entityOwners.put(entity.entityId(), entry.id);
        entry.entity = entity;
    }

    private final class Entry {
        private final UUID id;
        private final UUID creatorId;
        private String name;
        private Companion.Entity entity;
        private long experience;
        private CompanionLives lives;
        private CompanionProfile profile;
        private CompanionRelationships relationships;
        private CompanionRoutine routine;

        private Entry(Companion companion) {
            id = companion.id();
            creatorId = companion.creatorId();
            name = companion.name();
            entity = companion.entity().orElse(null);
            experience = companion.experience();
            lives = companion.lives();
            profile = companion.profile();
            relationships = companion.relationships();
            routine = companion.routine();
        }

        private CompanionSkillState skillState() {
            return skills.find(id).orElseThrow();
        }

        private boolean isOwnedBy(UUID player) {
            return skillState().ownerId().equals(Optional.of(player));
        }

        private boolean isAlive() {
            return lives.status() == CompanionLives.Status.ALIVE;
        }

        private CompanionCard card(UUID viewer) {
            return new CompanionCard(id, ids.idOf(id).orElseThrow(), name, profile.appearance().symbol(),
                    skillState().ownerId(), Optional.ofNullable(entity).map(Companion.Entity::dimension),
                    lives.status(), lives.displayedLives(), isSelected(viewer, id));
        }

        private Companion snapshot() {
            return new Companion(skillState(), creatorId, name, Optional.ofNullable(entity), experience, lives,
                    profile, relationships, routine);
        }
    }
}
