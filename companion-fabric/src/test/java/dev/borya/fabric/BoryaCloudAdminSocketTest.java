package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.fabric.BoryaCloudAdminSocket.Operation;
import dev.borya.fabric.BoryaCloudAdminSocket.Request;
import dev.borya.fabric.BoryaCloudAdminSocket.Result;
import dev.borya.fabric.BoryaCloudConfig.Settings;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import dev.borya.fabric.BoryaCloudConfig.StageSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BoryaCloudAdminSocketTest {
    @TempDir Path directory;

    @Test
    void operatorGetsMaskedSettingsAndSocketDisappearsOnClose() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        var address = directory.resolve("s");
        var original = new EnumMap<Stage, StageSettings>(BoryaCloudConfig.defaults().stages());
        var llm = original.get(Stage.LLM);
        original.put(Stage.LLM, new StageSettings(llm.mode(), llm.cloud().withSecret("fixture-key"), llm.local()));
        var read = new Request(Operation.READ, null, null, null, false, false, null, null, null, 0);
        try (var server = new BoryaCloudAdminSocket(address,
                request -> CompletableFuture.completedFuture(Result.settings(new Settings(original), 17)))) {
            var response = BoryaCloudAdminSocket.request(address, read).get(5, TimeUnit.SECONDS);
            assertEquals("", response.settings().stages().get(Stage.LLM).cloud().secret());
            assertEquals(17, response.revision());
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(address));
        }
        assertFalse(Files.exists(address));
        assertThrows(ExecutionException.class, () -> BoryaCloudAdminSocket.request(address, read).get(5, TimeUnit.SECONDS));
    }

    @Test
    void sharedDirectoriesAreRejectedBeforeBinding() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-x---"));
        var address = directory.resolve("s");
        assertThrows(IOException.class, () -> new BoryaCloudAdminSocket(address, request -> {
            throw new AssertionError("Shared directory must never accept requests");
        }));
        assertTrue(Files.notExists(address));
    }
}
