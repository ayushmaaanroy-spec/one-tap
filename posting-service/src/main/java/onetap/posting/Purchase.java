package onetap.posting;

/** A purchase message. If the sender repeats it, the id stays the same. */
public record Purchase(String id, String customer, String shop, long cents) {

    private static final int LONGEST_NAME = 100;

    public Purchase {
        if (id == null || id.isBlank() || customer == null || shop == null) {
            throw new IllegalArgumentException("A purchase needs an id, a customer and a shop");
        }
        if (id.length() > LONGEST_NAME || customer.length() > LONGEST_NAME || shop.length() > LONGEST_NAME) {
            throw new IllegalArgumentException("An id or a name can be at most " + LONGEST_NAME + " characters");
        }
    }
}
