package onetap.sender;

/**
 * What the shop asks for. If the id is missing, the sender makes one.
 * The last two are for the demo: loseReplies throws away that many replies, and withBug
 * sends the purchase to the side that charges every message.
 */
public record Order(String id, String customer, String shop, long cents, int loseReplies, boolean withBug) {
}
