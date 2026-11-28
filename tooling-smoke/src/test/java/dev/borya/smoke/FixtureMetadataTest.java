package dev.borya.smoke;

import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

final class FixtureMetadataTest {
    @Test
    void fixtureDeclaresTheExactTargetAndGameTestEntrypoint() throws Exception {
        try (var resource = getClass().getResourceAsStream("/fabric.mod.json")) {
            assertNotNull(resource);
            var metadata = JsonParser.parseReader(new InputStreamReader(resource, StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("1.21.1", metadata.getAsJsonObject("depends").get("minecraft").getAsString());
            assertEquals(BoryaGameTests.class.getName(), metadata.getAsJsonObject("entrypoints")
                    .getAsJsonArray("fabric-gametest").get(0).getAsString());
        }
    }
}
