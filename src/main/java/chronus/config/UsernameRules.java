package chronus.config;

/**
 * Which player names Chronus refuses (see {@code [usernames]} in chronus_advanced.toml).
 * Every rule can be turned off on its own.
 *
 * @param maxLength              longest name
 * @param blockControlCharacters refuse names with control characters (line breaks, tabs, ...)
 * @param blacklistEnabled       refuse names with a character from {@code blacklist}
 * @param blacklist              characters a name may not contain
 * @param whitelistEnabled       refuse names with a character that is not in {@code whitelist}
 * @param whitelist              the only characters a name may contain
 * @param blockDotNames          refuse names made only of dots, such as ".."
 */
public record UsernameRules(int maxLength, boolean blockControlCharacters, boolean blacklistEnabled, String blacklist,
                            boolean whitelistEnabled, String whitelist, boolean blockDotNames) {

    /**
     * Why the name is refused, for the log; null if it is allowed. An empty name is always
     * refused: no server takes one.
     */
    public String problem(String name) {
        if (name.isEmpty()) {
            return "empty name";
        }
        if (name.length() > maxLength) {
            return "longer than " + maxLength + " characters";
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (blockControlCharacters && Character.isISOControl(c)) {
                return "control character";
            }
            if (blacklistEnabled && blacklist.indexOf(c) >= 0) {
                return "character '" + c + "' is not allowed";
            }
            if (whitelistEnabled && whitelist.indexOf(c) < 0) {
                return "character '" + c + "' is not allowed";
            }
        }
        if (blockDotNames && name.chars().allMatch(c -> c == '.')) {
            return "name made only of dots";
        }
        return null;
    }
}
