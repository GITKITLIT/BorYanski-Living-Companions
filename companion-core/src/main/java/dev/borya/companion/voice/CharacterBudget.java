package dev.borya.companion.voice;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.YearMonth;

/** Persist reservations before outbound requests. Failed attempts conservatively count against the local cap. */
public final class CharacterBudget {
    private static final Object[] LOCKS = java.util.stream.IntStream.range(0, 32).mapToObj(index -> new Object()).toArray();
    private final Spending spending;
    private final Path ledger;
    private final int monthlyLimit;
    private final Clock clock;

    public CharacterBudget(Path ledger, int monthlyLimit) {
        this(ledger, monthlyLimit, Spending.NONE);
    }

    public CharacterBudget(Path ledger, int monthlyLimit, Spending spending) {
        this(ledger, monthlyLimit, spending, Clock.systemUTC());
    }

    CharacterBudget(Path ledger, int monthlyLimit, Clock clock) {
        this(ledger, monthlyLimit, Spending.NONE, clock);
    }

    CharacterBudget(Path ledger, int monthlyLimit, Spending spending, Clock clock) {
        this.ledger = ledger.toAbsolutePath().normalize();
        this.spending = java.util.Objects.requireNonNull(spending);
        this.monthlyLimit = monthlyLimit;
        this.clock = clock;
        if (monthlyLimit < 1) {
            throw new IllegalArgumentException("Cloud speech requires a positive character cap");
        }
    }

    /** Administrator-provided upper estimate, in millionths of one US dollar. */
    public record Spending(int monthlyMicros, int perCallMicros) {
        public static final Spending NONE = new Spending(0, 0);

        public Spending {
            if (monthlyMicros < 0 || perCallMicros < 0 || perCallMicros > monthlyMicros
                    || monthlyMicros > 0 && perCallMicros == 0) {
                throw new IllegalArgumentException("Invalid monetary reservation");
            }
        }

        public boolean limited() { return monthlyMicros > 0; }
    }

    public record Reservation(String month, int used, int limit, int reservedMicros, int limitMicros) {
        public Reservation(String month, int used, int limit) {
            this(month, used, limit, 0, 0);
        }
    }

    private record Usage(int units, int micros) {
        private static final Usage EMPTY = new Usage(0, 0);
    }

    public static final class LimitException extends IOException {
        public LimitException() { super("Local provider limit reached"); }
    }

    public Reservation reservation() throws IOException {
        YearMonth month = YearMonth.now(clock);
        Usage used = alreadyUsed(month);
        return new Reservation(month.toString(), used.units(), monthlyLimit, used.micros(), spending.monthlyMicros());
    }

    public boolean reserve(int units) throws IOException {
        if (units < 1 || units > monthlyLimit) {
            return false;
        }
        // File locks arbitrate between processes; shared monitors also serialize overlapping JVM instances.
        synchronized (LOCKS[Math.floorMod(ledger.hashCode(), LOCKS.length)]) {
            return reserveLocked(units);
        }
    }

    private boolean reserveLocked(int units) throws IOException {
        Path parent = ledger.getParent();
        Files.createDirectories(parent);
        Path lockPath = ledger.resolveSibling(ledger.getFileName() + ".lock");
        try (var lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = lockChannel.lock()) {
            YearMonth month = YearMonth.now(clock);
            Usage used = alreadyUsed(month);
            if (units > monthlyLimit - used.units()
                    || spending.limited() && spending.perCallMicros() > spending.monthlyMicros() - used.micros()) {
                return false;
            }
            Path next = Files.createTempFile(parent, "borya-voice-budget-", ".tmp");
            try {
                int micros = used.micros() + spending.perCallMicros();
                String state = month + " " + (used.units() + units) + (micros == 0 ? "" : " " + micros);
                Files.writeString(next, state + "\n");
                Files.move(next, ledger, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(next);
            }
            return true;
        }
    }

    private Usage alreadyUsed(YearMonth current) throws IOException {
        if (Files.notExists(ledger)) {
            return Usage.EMPTY;
        }
        try {
            String[] data = Files.readString(ledger).strip().split(" ", -1);
            if (data.length < 2 || data.length > 3 || data[1].length() > 10
                    || data.length == 3 && data[2].length() > 10) {
                throw new IllegalArgumentException("Invalid ledger");
            }
            YearMonth previous = YearMonth.parse(data[0]);
            int used = Integer.parseInt(data[1]);
            int micros = data.length == 3 ? Integer.parseInt(data[2]) : 0;
            if (used < 0 || micros < 0 || previous.isAfter(current)) {
                throw new IllegalArgumentException("Invalid ledger");
            }
            return current.equals(previous) ? new Usage(used, micros) : Usage.EMPTY;
        } catch (RuntimeException error) {
            throw new IOException("Cloud speech budget is unavailable", error);
        }
    }
}
