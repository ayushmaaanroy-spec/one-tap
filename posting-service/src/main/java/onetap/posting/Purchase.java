package onetap.posting;

import java.nio.charset.StandardCharsets;

/** A purchase message. If the sender repeats it, the id stays the same. */
public record Purchase(String id, String customer, String shop, long cents) {

    private static final int LONGEST_NAME = 100;

    public Purchase {
        if (id == null || id.isBlank() || customer == null || shop == null) {
            throw new IllegalArgumentException("A purchase needs an id, a customer and a shop");
        }
        checkName(id);
        checkName(customer);
        checkName(shop);
    }

    /** The database would save half an emoji as a "?", and that can be somebody else's name. */
    static void checkName(String name) {
        if (name.length() > LONGEST_NAME) {
            throw new IllegalArgumentException("An id or a name can be at most " + LONGEST_NAME + " characters");
        }
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(name)) {
            throw new IllegalArgumentException("An id or a name cannot contain half an emoji");
        }
    }
}
