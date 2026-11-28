package dev.borya.companion;

import java.util.Objects;

public record CompanionProfile(Appearance appearance, Personality personality) {
    public enum Sex { UNSPECIFIED, FEMALE, MALE }

    public record Appearance(int furRgb, int leftEyeRgb, int rightEyeRgb, int collarRgb, String symbol, Sex sex) {
        public Appearance {
            validateRgb(furRgb);
            validateRgb(leftEyeRgb);
            validateRgb(rightEyeRgb);
            validateRgb(collarRgb);
            Objects.requireNonNull(sex, "sex");+            symbol = symbol.strip();
            if (symbol.codePointCount(0, symbol.length()) > 8 || symbol.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Symbol must contain at most eight code points without controls");
            }
        }

        private static void validateRgb(int rgb) {
            if (rgb < 0 || rgb > 0xFFFFFF) {
                throw new IllegalArgumentException("Expected a 24-bit RGB color");
            }
        }
    }

    public enum Preset {
        KIND(85, 55, 60), CHEERFUL(75, 60, 70), LAZY(55, 40, 30), EXPLORER(65, 75, 90),
        PROTECTOR(80, 90, 55), TIMID(70, 20, 50), SARCASTIC(40, 65, 70), PROUD(45, 85, 60),
        MINER(55, 65, 75), DREAMER(70, 45, 85), INTROVERT(60, 50, 55), ADVENTURER(55, 90, 95);

        private final int kindness;
        private final int courage;
        private final int curiosity;

        Preset(int kindness, int courage, int curiosity) {
            this.kindness = kindness;
            this.courage = courage;
            this.curiosity = curiosity;
        }

        public Personality personality() {
            return new Personality(kindness, courage, curiosity, "");
        }
    }

    public record Personality(int kindness, int courage, int curiosity, String prompt) {
        public Personality {
            validateTrait(kindness);
            validateTrait(courage);
            validateTrait(curiosity);
            prompt = prompt.strip();
            if (prompt.length() > 2_000) {
                throw new IllegalArgumentException("Personality prompt is too long");
            }
        }

        private static void validateTrait(int value) {
            if (value < 0 || value > 100) {
                throw new IllegalArgumentException("Trait must be between 0 and 100");
            }
        }
    }

    public CompanionProfile {
        Objects.requireNonNull(appearance, "appearance");
        Objects.requireNonNull(personality, "personality");
    }

    public static CompanionProfile defaults() {
        return new CompanionProfile(new Appearance(0x9E7053, 0x508281, 0x508281, 0x6C575F, "", Sex.UNSPECIFIED),
                Preset.KIND.personality());
    }
}
