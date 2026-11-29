package dev.borya.fabric.client;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaCenterSettings {
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaCenterSettings.class);
    private final Path path = FabricLoader.getInstance().getConfigDir().resolve("boryansk-center-mode.txt");
    private boolean advanced = load();

    boolean advanced() {
        return advanced;
    }

    private boolean load() {
        if (Files.notExists(path)) {
            return false;
        }
        try {
            return Files.readString(path).strip().equals("advanced");
        } catch (IOException error) {
            LOGGER.warn("Could not read the companion control center mode", error);
            return false;
        }
    }

    boolean save(boolean value) {
        if (value == advanced) {
            return true;
        }
        try {
            Files.createDirectories(path.getParent());
            Path temporary = Files.createTempFile(path.getParent(), "boryansk-center-", ".tmp");
            try {
                Files.writeString(temporary, value ? "advanced\n" : "simple\n");
                try {
                    Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            advanced = value;
            return true;
        } catch (IOException error) {
            LOGGER.warn("Could not save the companion control center mode", error);
            return false;
        }
    }
}
