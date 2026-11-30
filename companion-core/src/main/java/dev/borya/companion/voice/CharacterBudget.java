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
    private final Path ledger;
    private final int monthlyLimit;
    private final Clock clock;

    public CharacterBudget(Path ledger, int monthlyLimit) {
        this(ledger, monthlyLimit, Clock.systemUTC());
    }

    CharacterBudget(Path ledger, int monthlyLimit, Clock clock) {
        this.ledger = ledger.toAbsolutePath();
        this.monthlyLimit = monthlyLimit;
        this.clock = clock;
        if (monthlyLimit < 1) {
            throw new IllegalArgumentException("Cloud speech requires a positive character cap");
        }
    }

    public record Reservation(String month, int used, int limit) {}

    public static final class LimitException extends IOException {
        public LimitException() { super("Local provider limit reached"); }
    }

    public Reservation reservation() throws IOException {
        YearMonth month = YearMonth.now(clock);
        return new Reservation(month.toString(), alreadyUsed(month), monthlyLimit);
    }

    public synchronized boolean reserve(int characters) throws IOException {
        if (characters < 1 || characters > monthlyLimit) {
            return false;
        }
        Path parent = ledger.getParent();
        Files.createDirectories(parent);
        Path lockPath = ledger.resolveSibling(ledger.getFileName() + ".lock");
        try (var lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = lockChannel.lock()) {
            YearMonth month = YearMonth.now(clock);
            int used = alreadyUsed(month);
            if (characters > monthlyLimit - used) {
                return false;
            }
            Path next = Files.createTempFile(parent, "borya-voice-budget-", ".tmp");
            try {
                Files.writeString(next, month + " " + (used + characters) + "\n");
                Files.move(next, ledger, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(next);
            }
            return true;
        }
    }

    private int alreadyUsed(YearMonth current) throws IOException {
        if (Files.notExists(ledger)) {
            return 0;
        }
        try {
            String[] data = Files.readString(ledger).strip().split(" ", -1);
            if (data.length != 2 || data[1].length() > 10) {
                throw new IllegalArgumentException("Invalid ledger");
            }
            YearMonth previous = YearMonth.parse(data[0]);
            int used = Integer.parseInt(data[1]);
            if (used < 0 || previous.isAfter(current)) {
                throw new IllegalArgumentException("Invalid ledger");
            }
            return current.equals(previous) ? used : 0;
        } catch (RuntimeException error) {
            throw new IOException("Cloud speech budget is unavailable", error);
        }
    }
}
