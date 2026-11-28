package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class CommandTranslationsTest {
    private static final Pattern ARGUMENT = Pattern.compile("%(?:[1-9][0-9]*\\$)?s");

    @Test
    void commandKeysKeepMatchingPlaceholdersInEnglishAndRussian() throws Exception {
        var english = language("en_us");
        var russian = language("ru_ru");
        assertEquals(english.keySet(), russian.keySet());
        for (String key : english.keySet()) {
            var sourceArguments = ARGUMENT.matcher(english.get(key).getAsString()).results()
                    .map(match -> match.group()).sorted().toList();
            var translatedArguments = ARGUMENT.matcher(russian.get(key).getAsString()).results()
                    .map(match -> match.group()).sorted().toList();
            assertEquals(sourceArguments, translatedArguments, key);
        }
    }

    private static JsonObject language(String locale) throws Exception {
        try (var resource = CommandTranslationsTest.class.getResourceAsStream("/assets/boryansk/lang/" + locale + ".json")) {
            assertNotNull(resource);
            return JsonParser.parseReader(new InputStreamReader(resource, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
