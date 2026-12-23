package net.nex.discordlink.utils;

/** Text from Discord that is shown in the game: one line, no colour codes, a limited length. */
public final class GameText {

    private GameText() {
    }

    public static String sanitize(String value, int maxLength) {
        String sanitized = value
                .replace("§", "")
                .replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "")
                .replace("\r", " ")
                .replace("\n", " ");
        return sanitized.length() > maxLength ? sanitized.substring(0, maxLength) : sanitized;
    }

    /** Puts the values in for {name}; a value that itself looks like a placeholder stays as it is. */
    public static String fill(String template, String... values) {
        StringBuilder result = new StringBuilder();
        int position = 0;
        while (position < template.length()) {
            String found = null;
            for (int i = 0; i + 1 < values.length; i += 2) {
                if (template.startsWith("{" + values[i] + "}", position)) {
                    found = values[i];
                    result.append(values[i + 1]);
                    break;
                }
            }
            if (found == null) result.append(template.charAt(position++));
            else position += found.length() + 2;
        }
        return result.toString();
    }

    /** "story/mine_stone" to "Mine stone", for servers that do not tell an advancement's title. */
    public static String advancementName(String key) {
        String last = key.substring(key.lastIndexOf('/') + 1).replace('_', ' ').trim();
        return last.isEmpty() ? key : Character.toUpperCase(last.charAt(0)) + last.substring(1);
    }
}
