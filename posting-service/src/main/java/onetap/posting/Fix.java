package onetap.posting;

/** A movement that puts money back. The movementId is the one it undoes. */
public record Fix(String kind, long movementId, String purchaseId, String from, String to, long cents) {
}
