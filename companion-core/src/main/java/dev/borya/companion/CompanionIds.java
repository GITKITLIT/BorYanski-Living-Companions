package dev.borya.companion;

import java.text.Normalizer;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Permanent, user-facing companion identifiers: the full original name followed by a world-wide creation number
 * ({@code Botya1}, {@code Мурка2}, {@code Борянский хан3}).
 *
 * <p>The internal UUID never leaves server/wire internals. Everything a player reads, types, searches, or tab-completes
 * uses the mod ID; {@link #resolve(String)} is the only bridge back to the internal UUID.
 */
public final class CompanionIds {
    /** Names are at most 64 characters (see {@link Companion#normalizeName}); a positive long has at most 19 digits. */
    public static final int MAX_ID_LENGTH = 64 + 19;

    private record Issued(String id, String key) {}

    private long lastIssued;
    private final Map<UUID, Issued> byUuid = new HashMap<>();
    private final Map<String, UUID> byKey = new HashMap<>();
    private final Map<String, String> retired = new HashMap<>(); // normalized key -> display form

    public CompanionIds() {}

    /** Persistable form: monotonic counter, live IDs, and retired (never-reused) IDs. */
    public record State(long lastIssued, Map<UUID, String> ids, List<String> retired) {
        public State {
            if (lastIssued < 0) {
                throw new IllegalArgumentException("Invalid ID counter");
            }
            ids = Map.copyOf(ids);
            retired = List.copyOf(retired);
        }

        public static State empty() {
            return new State(0, Map.of(), List.of());
        }
    }

    /** Assigns the next free permanent ID to a companion that does not have one yet. */
    public synchronized String issue(UUID companionId, String originalName) {
        Objects.requireNonNull(companionId, "companionId");
        if (byUuid.containsKey(companionId)) {
            throw new IllegalStateException("Companion already has a mod ID");
        }
        String base = base(originalName);
        while (true) {
            if (lastIssued == Long.MAX_VALUE) {
                throw new IllegalStateException("Companion ID counter is exhausted");
            }
            String id = base + ++lastIssued; // number is burned even when concatenation collides
            String key = id.toLowerCase(Locale.ROOT);
            if (!byKey.containsKey(key) && !retired.containsKey(key)) {
                byUuid.put(companionId, new Issued(id, key));
                byKey.put(key, companionId);
                return id;
            }
        }
    }

    public synchronized Optional<String> idOf(UUID companionId) {
        var entry = byUuid.get(companionId);
        return entry == null ? Optional.empty() : Optional.of(entry.id());
    }

    synchronized Optional<String> keyOf(UUID companionId) {
        var entry = byUuid.get(companionId);
        return entry == null ? Optional.empty() : Optional.of(entry.key());
    }

    /**
     * Trusted server-side bridge from player input to internal UUID. Matching ignores case, repeated whitespace,
     * and Unicode composition; raw UUIDs are never parsed or resolved here.
     */
    public synchronized Optional<UUID> resolve(String input) {
        if (input == null || input.length() > MAX_ID_LENGTH * 2) {
            return Optional.empty();
        }
        String text = collapse(input);
        return text.isEmpty() ? Optional.empty() : Optional.ofNullable(byKey.get(text.toLowerCase(Locale.ROOT)));
    }

    /** Live IDs among {@code candidates} matching {@code prefix}, sorted deterministically for tab completion. */
    public synchronized List<String> suggest(Collection<UUID> candidates, String prefix, int limit) {
        if (limit <= 0 || candidates.isEmpty()) {
            return List.of();
        }
        String needle = prefix == null || prefix.isEmpty() ? "" : key(prefix);
        var matches = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER.thenComparing(String::compareTo));
        for (UUID candidate : candidates) {
            var entry = byUuid.get(candidate);
            if (entry != null && (needle.isEmpty() || entry.key().startsWith(needle))) {
                matches.add(entry.id());
            }
        }
        return matches.stream().limit(limit).toList();
    }

    /** Reserves the ID of a removed companion forever so it can never be reissued. */
    public synchronized void retire(UUID companionId) {
        var entry = byUuid.remove(companionId);
        if (entry != null) {
            byKey.remove(entry.key());
            retired.put(entry.key(), entry.id());
        }
    }

    public synchronized State state() {
        var ids = new TreeMap<UUID, String>();
        byUuid.forEach((uuid, entry) -> ids.put(uuid, entry.id()));
        return new State(lastIssued, ids, retired.values().stream().sorted().toList());
    }

    /** Rebuilds the ledger and rejects corrupt saves that could duplicate or back-step IDs. */
    public static CompanionIds restore(State state) {
        var restored = new CompanionIds();
        restored.lastIssued = state.lastIssued();
        for (var entry : state.ids().entrySet()) {
            String id = validated(entry.getValue(), state.lastIssued());
            String key = id.toLowerCase(Locale.ROOT);
            if (restored.byKey.putIfAbsent(key, entry.getKey()) != null || restored.retired.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate companion mod ID");
            }
            restored.byUuid.put(entry.getKey(), new Issued(id, key));
        }
        for (String raw : state.retired()) {
            String id = validated(raw, state.lastIssued());
            String key = id.toLowerCase(Locale.ROOT);
            if (restored.byKey.containsKey(key) || restored.retired.put(key, id) != null) {
                throw new IllegalArgumentException("Duplicate retired companion mod ID");
            }
        }
        return restored;
    }

    /** Assigns IDs deterministically to companions saved before mod IDs existed. */
    public synchronized Map<UUID, String> migrate(List<Map.Entry<UUID, String>> legacy) {
        var assigned = new LinkedHashMap<UUID, String>();
        for (var companion : legacy) {
            if (!byUuid.containsKey(companion.getKey())) {
                assigned.put(companion.getKey(), issue(companion.getKey(), companion.getValue()));
            }
        }
        return assigned;
    }

    public synchronized boolean hasId(UUID companionId) {
        return byUuid.containsKey(companionId);
    }

    public synchronized int size() {
        return byUuid.size();
    }

    /** Whether a mod ID is reserved (currently live or retired). */
    public synchronized boolean isReserved(String id) {
        if (id == null || id.length() > MAX_ID_LENGTH * 2) {
            return false;
        }
        String collapsed = collapse(id);
        if (collapsed.isEmpty()) {
            return false;
        }
        String key = collapsed.toLowerCase(Locale.ROOT);
        return byKey.containsKey(key) || retired.containsKey(key);
    }

    static String base(String originalName) {
        String base = collapse(Companion.normalizeName(originalName));
        if (base.isEmpty()) {
            throw new IllegalArgumentException("Name is empty");
        }
        return base;
    }

    /** NFC, trimmed, collapsing any run of Unicode whitespace into a single ASCII space. */
    public static String collapse(String text) {
        var out = new StringBuilder();
        boolean pendingSpace = false;
        String normalized = Normalizer.isNormalized(text, Normalizer.Form.NFC)
                ? text : Normalizer.normalize(text, Normalizer.Form.NFC);
        for (int index = 0; index < normalized.length(); ) {
            int cp = normalized.codePointAt(index);
            index += Character.charCount(cp);
            if (isInvisibleFormat(cp)) {
                continue;
            }
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                pendingSpace = out.length() > 0;
            } else {
                if (pendingSpace) {
                    out.append(' ');
                    pendingSpace = false;
                }
                out.appendCodePoint(cp);
            }
        }
        return out.toString();
    }

    static boolean isInvisibleFormat(int cp) {
        return cp == 0x00AD || cp == 0x034F || cp == 0x061C || cp == 0x180E
                || cp == 0x200B || cp == 0x200C || (cp >= 0x200E && cp <= 0x200F)
                || (cp >= 0x202A && cp <= 0x202E) || (cp >= 0x2060 && cp <= 0x206F)
                || cp == 0xFEFF;
    }

    public static String key(String id) {
        return collapse(id).toLowerCase(Locale.ROOT);
    }

    /** Ensures the ID matches a non-empty trimmed base up to 64 chars plus a creation number up to {@code lastIssued}. */
    private static String validated(String id, long lastIssued) {
        if (id == null || id.length() > MAX_ID_LENGTH || !id.equals(collapse(id))
                || id.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid companion mod ID");
        }
        int digitsStart = id.length();
        while (digitsStart > 0 && id.charAt(digitsStart - 1) >= '0' && id.charAt(digitsStart - 1) <= '9') {
            digitsStart--;
        }
        for (int split = Math.max(digitsStart, 1); split < id.length(); split++) {
            if (split > 64 || Character.isWhitespace(id.charAt(split - 1)) || id.charAt(split) == '0') {
                continue;
            }
            try {
                long number = Long.parseLong(id.substring(split));
                if (number >= 1 && number <= lastIssued) {
                    return id;
                }
            } catch (NumberFormatException tooLarge) {
                // try the next split
            }
        }
        throw new IllegalArgumentException("Companion mod ID is inconsistent with the counter");
    }
}
