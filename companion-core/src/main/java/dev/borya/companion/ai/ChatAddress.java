package dev.borya.companion.ai;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class ChatAddress {
    private static final Pattern RUSSIAN_VOWELS = Pattern.compile("[аеиоуыэюя]");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

    private ChatAddress() {}

    public static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    public static String[] words(String line) {
        return WORD.matcher(normalize(line)).results().map(java.util.regex.MatchResult::group).toArray(String[]::new);
    }

    /** Zero for an exact name, a positive edit count for a likely typo, and -1 for no mention. */
    public static int score(String[] message, String name) {
        String[] target = words(name);
        if (target.length == 0 || target.length > message.length) {
            return -1;
        }
        int best = Integer.MAX_VALUE;
        for (int start = 0; start <= message.length - target.length; start++) {
            int total = 0;
            for (int i = 0; i < target.length; i++) {
                String expected = target[i];
                String actual = message[start + i];
                if (expected.equals(actual)) {
                    continue;
                }
                int limit = expected.length() < 5 ? 0 : expected.length() < 7 ? 1 : 2;
                boolean sameSound = sameRussianSkeleton(expected, actual);
                if (sameSound) {
                    limit = 3;
                }
                if (limit == 0 || Math.abs(expected.length() - actual.length()) > limit) {
                    total = 4;
                    break;
                }
                int edits = distance(expected, actual);
                if (edits > limit) {
                    total = 4;
                    break;
                }
                total += edits;
                if (total > 3) {
                    break;
                }
            }
            if (total == 0) {
                return 0;
            }
            best = Math.min(best, total);
        }
        return best <= 3 ? best : -1;
    }

    private static boolean sameRussianSkeleton(String first, String second) {
        if (first.length() < 7 || first.length() != second.length()
                || first.charAt(0) != second.charAt(0)
                || first.chars().anyMatch(ch -> ch < 'а' || ch > 'я')
                || second.chars().anyMatch(ch -> ch < 'а' || ch > 'я')) {
            return false;
        }
        String skeleton = RUSSIAN_VOWELS.matcher(first).replaceAll("");
        return skeleton.length() >= 4 && skeleton.equals(RUSSIAN_VOWELS.matcher(second).replaceAll(""));
    }

    private static int distance(String first, String second) {
        int[][] edits = new int[first.length() + 1][second.length() + 1];
        for (int row = 0; row <= first.length(); row++) {
            edits[row][0] = row;
        }
        for (int col = 0; col <= second.length(); col++) {
            edits[0][col] = col;
        }
        for (int row = 1; row <= first.length(); row++) {
            for (int col = 1; col <= second.length(); col++) {
                int cost = first.charAt(row - 1) == second.charAt(col - 1) ? 0 : 1;
                edits[row][col] = Math.min(edits[row - 1][col - 1] + cost,
                        Math.min(edits[row - 1][col], edits[row][col - 1]) + 1);
                if (row > 1 && col > 1 && first.charAt(row - 1) == second.charAt(col - 2)
                        && first.charAt(row - 2) == second.charAt(col - 1)) {
                    edits[row][col] = Math.min(edits[row][col], edits[row - 2][col - 2] + 1);
                }
            }
        }
        return edits[first.length()][second.length()];
    }
}
