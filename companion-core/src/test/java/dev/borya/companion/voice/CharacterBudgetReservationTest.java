package dev.borya.companion.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import dev.borya.companion.voice.CharacterBudget.Spending;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CharacterBudgetReservationTest {
    @TempDir Path directory;

    @Test
    void reportsCurrentUtcReservationsAndSkipsPreviousMonths() throws Exception {
        Path path = directory.resolve("stt");
        var november = Clock.fixed(Instant.parse("2026-11-30T23:59:00Z"), ZoneOffset.UTC);
        var budget = new CharacterBudget(path, 9, november);
        assertEquals(new CharacterBudget.Reservation("2026-11", 0, 9), budget.reservation());
        assertTrue(budget.reserve(7));
        assertFalse(budget.reserve(3));
        assertEquals(new CharacterBudget.Reservation("2026-11", 7, 9), budget.reservation());
        assertEquals(new CharacterBudget.Reservation("2026-11", 7, 6),
                new CharacterBudget(path, 6, november).reservation());
        var december = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        assertEquals(new CharacterBudget.Reservation("2026-12", 0, 9),
                new CharacterBudget(path, 9, december).reservation());
    }

    @Test
    void sharedInstancesReserveUnitsAndMoneyTogetherAndKeepTheLedgerAfterReload() throws Exception {
        var path = directory.resolve("voice-shared");
        Files.writeString(path, "2026-11 7\n");
        var clock = Clock.fixed(Instant.parse("2026-11-30T23:59:00Z"), ZoneOffset.UTC);
        var cap = new Spending(30, 10);
        var game = new CharacterBudget(path, 500, cap, clock);
        var preview = new CharacterBudget(path, 500, cap, clock);
        try (var executor = Executors.newFixedThreadPool(8)) {
            var tasks = java.util.stream.IntStream.range(0, 20)
                    .mapToObj(index -> (Callable<Boolean>) () -> (index % 2 == 0 ? game : preview).reserve(2))
                    .toList();
            int accepted = 0;
            for (var result : executor.invokeAll(tasks)) {
                if (result.get()) {
                    accepted++;
                }
            }
            assertEquals(3, accepted);
        }
        var reloaded = new CharacterBudget(path, 500, cap, clock);
        assertEquals(new CharacterBudget.Reservation("2026-11", 13, 500, 30, 30), reloaded.reservation());
        assertFalse(reloaded.reserve(1));
        assertFalse(new CharacterBudget(path, 13, new Spending(40, 10), clock).reserve(1));
        var uncapped = new CharacterBudget(path, 500, clock);
        assertTrue(uncapped.reserve(1));
        assertEquals(30, reloaded.reservation().reservedMicros());
        var nextMonth = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        assertTrue(new CharacterBudget(path, 500, cap, nextMonth).reserve(2));
    }
}
