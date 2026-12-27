package chronus.protocol.v1_2_5;

/**
 * The item ids Minecraft 1.2.5 knows. Newer clients know more (emeralds, ender chests, ...),
 * and a 1.2.5 server reading an item id it does not know fails: it looks the id up in its
 * item list and gets null. Chronus therefore lets only these ids through to the server.
 *
 * <p>Taken from the registries of the official 1.2.5 server jar (the item list, which also
 * holds an entry for every block):
 * <pre>
 *   1 - 124       blocks (stone ... redstone lamp)
 *   256 - 385     items (iron shovel ... fire charge)
 *   2256 - 2266   music discs
 * </pre>
 */
public final class KnownItems {

    private static final int LAST_BLOCK = 124;
    private static final int FIRST_ITEM = 256;
    private static final int LAST_ITEM = 385;
    private static final int FIRST_DISC = 2256;
    private static final int LAST_DISC = 2266;

    private KnownItems() {
    }

    /** Whether 1.2.5 knows this item id. Negative ids mean "no item" and are always fine. */
    public static boolean isKnown(int itemId) {
        return itemId < 0
                || itemId <= LAST_BLOCK && itemId != 0
                || itemId >= FIRST_ITEM && itemId <= LAST_ITEM
                || itemId >= FIRST_DISC && itemId <= LAST_DISC;
    }
}
