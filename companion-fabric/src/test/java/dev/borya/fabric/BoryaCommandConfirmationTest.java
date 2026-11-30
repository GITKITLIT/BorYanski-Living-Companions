package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.fabric.BoryaCommandConfirmation.Operation;
import java.util.HashSet;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class BoryaCommandConfirmationTest {
    private static final Pattern OPAQUE_BASE62 = Pattern.compile("^[0-9A-Za-z]{16}$");

    @Test
    void tokensAreOpaqueNonUuidSingleUseAndDistinct() {
        var confirmations = new BoryaCommandConfirmation();
        UUID actor = UUID.fromString("12345678-9abc-def0-1234-56789abcdef0");
        UUID companion = UUID.fromString("fedcba98-7654-3210-fedc-ba9876543210");
        Object session = new Object();

        var seen = new HashSet<String>();
        for (int i = 0; i < 64; i++) {
            String token = confirmations.issueForActor(actor, session, Operation.REMOVE, companion, "payload-" + i, 100 + i, 600);
            assertTrue(OPAQUE_BASE62.matcher(token).matches(), "Expected Base62 opaque token, got: " + token);
            assertThrows(IllegalArgumentException.class, () -> UUID.fromString(token));
            assertFalse(token.contains("-"));
            assertTrue(seen.add(token));
        }

        String valid = confirmations.issueForActor(actor, session, Operation.REMOVE, companion, "final", 500, 600);
        assertEquals(Optional.of("final"),
                confirmations.consumeForActor(actor, session, Operation.REMOVE, companion, valid, 550, String.class));
        assertTrue(confirmations.consumeForActor(actor, session, Operation.REMOVE, companion, valid, 550, String.class)
                .isEmpty());
    }

    @Test
    void enforcesActorSessionOperationAndCompanionBinding() {
        var confirmations = new BoryaCommandConfirmation();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID companionA = UUID.randomUUID();
        UUID companionB = UUID.randomUUID();
        Object sessionAlice1 = new Object();
        Object sessionAlice2 = new Object();
        Object sessionBob = new Object();

        String removeToken = confirmations.issueForActor(alice, sessionAlice1, Operation.REMOVE, companionA, "snapA", 10, 600);

        // Wrong player cannot consume
        assertTrue(confirmations.consumeForActor(bob, sessionBob, Operation.REMOVE, companionA, removeToken, 20, String.class)
                .isEmpty());
        // Wrong operation cannot consume
        assertTrue(confirmations.consumeForActor(alice, sessionAlice1, Operation.RELEASE, companionA, removeToken, 20, String.class)
                .isEmpty());
        // Wrong companion cannot consume (wrong guess leaves or rejects safely)
        assertTrue(confirmations.consumeForActor(alice, sessionAlice1, Operation.REMOVE, companionB, removeToken, 20, String.class)
                .isEmpty());
        // Wrong token fails, right token on original session still succeeds
        assertTrue(confirmations.consumeForActor(alice, sessionAlice1, Operation.REMOVE, companionA, "0000000000000000", 20, String.class)
                .isEmpty());
        assertEquals(Optional.of("snapA"),
                confirmations.consumeForActor(alice, sessionAlice1, Operation.REMOVE, companionA, removeToken, 21, String.class));

        // Reconnect (session change) invalidates active confirmation
        String releaseToken = confirmations.issueForActor(alice, sessionAlice1, Operation.RELEASE, companionA, "relA", 30, 600);
        assertTrue(confirmations.consumeForActor(alice, sessionAlice2, Operation.RELEASE, companionA, releaseToken, 35, String.class)
                .isEmpty());
        assertTrue(confirmations.consumeForActor(alice, sessionAlice1, Operation.RELEASE, companionA, releaseToken, 35, String.class)
                .isEmpty());
    }

    @Test
    void honorsTtlExpirationClockRollbackAndTransferPerCompanionIsolation() {
        var confirmations = new BoryaCommandConfirmation();
        UUID player = UUID.randomUUID();
        UUID c1 = UUID.randomUUID();
        UUID c2 = UUID.randomUUID();
        Object session = new Object();

        String expired = confirmations.issueForActor(player, session, Operation.LEGACY_IMPORT, c1, 42, 100, 10);
        // Clock rollback rejected and drops token
        assertTrue(confirmations.consumeForActor(player, session, Operation.LEGACY_IMPORT, c1, expired, 99, Integer.class)
                .isEmpty());

        String expiring = confirmations.issueForActor(player, session, Operation.LEGACY_IMPORT, c1, 42, 100, 10);
        // Exact expiration tick is invalid (>= expiresAt)
        assertTrue(confirmations.consumeForActor(player, session, Operation.LEGACY_IMPORT, c1, expiring, 110, Integer.class)
                .isEmpty());
        assertTrue(confirmations.consumeForActor(player, session, Operation.LEGACY_IMPORT, c1, expiring, 105, Integer.class)
                .isEmpty());

        // Transfer tokens are independent per companion and separate between ACCEPT and DECLINE
        UUID offer1 = UUID.randomUUID();
        UUID offer2 = UUID.randomUUID();
        String accept1 = confirmations.issueForActor(player, session, Operation.TRANSFER_ACCEPT, c1, offer1, 200, 600);
        String decline1 = confirmations.issueForActor(player, session, Operation.TRANSFER_DECLINE, c1, offer1, 200, 600);
        String accept2 = confirmations.issueForActor(player, session, Operation.TRANSFER_ACCEPT, c2, offer2, 200, 600);
        assertNotEquals(accept1, decline1);
        assertNotEquals(accept1, accept2);

        // Wrong offer operation rejected
        assertTrue(confirmations.consumeForActor(player, session, Operation.TRANSFER_DECLINE, c1, accept1, 210, UUID.class)
                .isEmpty());
        // Consuming accept1 works and does not clobber accept2 for c2
        assertEquals(Optional.of(offer1),
                confirmations.consumeForActor(player, session, Operation.TRANSFER_ACCEPT, c1, accept1, 210, UUID.class));
        assertEquals(Optional.of(offer2),
                confirmations.consumeForActor(player, session, Operation.TRANSFER_ACCEPT, c2, accept2, 211, UUID.class));
    }

    @Test
    void separatesConsoleSourceFromPlayers() {
        var confirmations = new BoryaCommandConfirmation();
        UUID companion = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        String consoleToken = confirmations.issueForSource(null, Operation.REMOVE, companion, "console-state", 10, 600);
        assertTrue(confirmations.consumeForActor(player, new Object(), Operation.REMOVE, companion, consoleToken, 11, String.class)
                .isEmpty());
        assertEquals(Optional.of("console-state"),
                confirmations.consumeForSource(null, Operation.REMOVE, companion, consoleToken, 12, String.class));
    }

    @Test
    void attackerFloodCannotEvictOtherPlayersActiveConfirmations() {
        var confirmations = new BoryaCommandConfirmation();
        UUID victim = UUID.randomUUID();
        UUID victimCompanion = UUID.randomUUID();
        Object victimSession = new Object();
        String victimToken = confirmations.issueForActor(victim, victimSession, Operation.RELEASE, victimCompanion,
                "victim-skills", 100, 600);

        UUID attacker = UUID.randomUUID();
        Object attackerSession = new Object();
        // Attacker issues > MAX_PENDING_PER_ACTOR transfer confirmations; only attacker's own quota evicts
        for (int i = 0; i < 120; i++) {
            confirmations.issueForActor(attacker, attackerSession, Operation.TRANSFER_ACCEPT, UUID.randomUUID(),
                    "spam-" + i, 100 + i, 600);
        }

        assertEquals(Optional.of("victim-skills"),
                confirmations.consumeForActor(victim, victimSession, Operation.RELEASE, victimCompanion, victimToken,
                        250, String.class));
    }
}
