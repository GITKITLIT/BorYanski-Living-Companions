package dev.borya.companion.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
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
}
