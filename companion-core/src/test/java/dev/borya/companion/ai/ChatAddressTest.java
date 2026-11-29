package dev.borya.companion.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChatAddressTest {
    @Test
    void recognizesMixedCaseAndCommonRussianMisspellings() {
        assertEquals(0, score("МИСТИфан, ПОМОГИ!", "Мистифан"));
        assertEquals(1, score("Местифан, ты здесь?", "Мистифан"));
        assertEquals(3, score("Эй, Местефон!", "Мистифан"));
        assertEquals(1, score("Митсифан!", "Мистифан"));
    }

    @Test
    void retainsWordBoundariesAndCanMatchAmbiguity() {
        assertEquals(-1, score("Добрый день всем", "Мистифан"));
        assertEquals(-1, score("поборя", "Боря"));
        assertEquals(0, score("Белая река, привет", "Белая Река"));
        assertTrue(score("Местифан!", "Мистифан") > 0);
        assertTrue(score("Местифан!", "Мистиван") > 0);
    }

    private static int score(String message, String name) {
        return ChatAddress.score(ChatAddress.words(message), name);
    }
}
