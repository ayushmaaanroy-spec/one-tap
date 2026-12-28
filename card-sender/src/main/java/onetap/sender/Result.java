package onetap.sender;

/** If confirmed is false, no reply got back, so the customer may or may not have been charged. */
public record Result(String purchaseId, int messagesSent, boolean confirmed) {
}
