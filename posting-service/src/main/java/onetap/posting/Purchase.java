package onetap.posting;

/** A purchase message. If the sender repeats it, the id stays the same. */
public record Purchase(String id, String customer, String shop, long cents) {
}
