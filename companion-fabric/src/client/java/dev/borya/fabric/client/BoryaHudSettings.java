package dev.borya.fabric.client;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class BoryaHudSettings {
    enum Mode { COMPACT, DETAILED }

    enum Visibility { MANUAL, AUTOMATIC, INTERACTION, OFF }

    enum Position { LEFT, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    enum Scale {
        SMALL(75), NORMAL(100), LARGE(125), EXTRA_LARGE(150);

        final int percent;

        Scale(int percent) {
            this.percent = percent;
        }
    }

    enum Background {
        DARK(0xDF1C1918), LIGHT(0x801C1918), TRANSPARENT(0);

        final int color;

        Background(int color) {
            this.color = color;
        }
    }

    enum Animation {
        FULL(240), REDUCED(120), OFF(0);

        final int durationMs;

        Animation(int durationMs) {
            this.durationMs = durationMs;
        }
    }

    enum NotificationFrequency {
        OFF(0), FREQUENT(15_000), SPARSE(60_000);

        final int intervalMs;

        NotificationFrequency(int intervalMs) {
            this.intervalMs = intervalMs;
        }
    }

    record Layout(Mode mode, Visibility visibility, Position position, Scale scale, Background background,
            Animation animation, NotificationFrequency notifications, BoryaDisplayId displayId) {}

    static final Layout DEFAULT = new Layout(Mode.COMPACT, Visibility.MANUAL, Position.LEFT, Scale.NORMAL,
            Background.DARK, Animation.FULL, NotificationFrequency.OFF, BoryaDisplayId.MOD_ID);
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaHudSettings.class);
    private final Path path = FabricLoader.getInstance().getConfigDir().resolve("boryansk-hud.properties");
    private Layout current = load();

    Layout current() {
        return current;
    }

    private Layout load() {
        if (Files.notExists(path)) {
            return DEFAULT;
        }
        var values = new Properties();
        try (var input = Files.newInputStream(path)) {
            values.load(input);
            return new Layout(read(values, "mode", DEFAULT.mode()), read(values, "visibility", DEFAULT.visibility()),
                    read(values, "position", DEFAULT.position()),
                    read(values, "scale", DEFAULT.scale()), read(values, "background", DEFAULT.background()),
                    read(values, "animation", DEFAULT.animation()), read(values, "notifications", DEFAULT.notifications()),
                    read(values, "displayId", DEFAULT.displayId()));
        } catch (IOException | IllegalArgumentException error) {
            LOGGER.warn("Could not read the companion HUD settings", error);
            return DEFAULT;
        }
    }

    private static <E extends Enum<E>> E read(Properties values, String key, E fallback) {
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), values.getProperty(key, fallback.name()));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    boolean save(Layout layout) {
        if (layout.equals(current)) {
            return true;
        }
        var values = new Properties();
        values.setProperty("mode", layout.mode().name());
        values.setProperty("visibility", layout.visibility().name());
        values.setProperty("position", layout.position().name());
        values.setProperty("scale", layout.scale().name());
        values.setProperty("background", layout.background().name());
        values.setProperty("animation", layout.animation().name());
        values.setProperty("notifications", layout.notifications().name());
        values.setProperty("displayId", layout.displayId().name());
        try {
            Files.createDirectories(path.getParent());
            Path temporary = Files.createTempFile(path.getParent(), "boryansk-hud-", ".tmp");
            try {
                try (var output = Files.newOutputStream(temporary)) {
                    values.store(output, "Boryanski companion HUD");
                }
                try {
                    Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            current = layout;
            return true;
        } catch (IOException error) {
            LOGGER.warn("Could not save the companion HUD settings", error);
            return false;
        }
    }
}
