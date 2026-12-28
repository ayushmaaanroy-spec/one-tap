package onetap.sender;

/** The message for the posting service. */
public record Purchase(String id, String customer, String shop, long cents) {
}
