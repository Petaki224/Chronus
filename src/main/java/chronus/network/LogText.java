package chronus.network;

/**
 * Makes text from the network safe to log: a control character (a line break, for one) would
 * let a player or server write a line of their own into the log, such as a fake
 * "authenticated". Each one is written as {@code \\uXXXX} instead.
 */
final class LogText {

    private LogText() {
    }

    static String clean(String text) {
        if (text == null) {
            return "null";
        }
        StringBuilder out = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c)) {
                if (out == null) {
                    out = new StringBuilder(text.length() + 8).append(text, 0, i);
                }
                out.append(String.format("\\u%04x", (int) c));
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? text : out.toString();
    }
}
