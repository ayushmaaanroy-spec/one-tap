package onetap.posting;

/** One movement of money, seen from one account. Minus cents means the money left it. */
public record Movement(long id, String kind, String purchaseId, String otherAccount, long cents) {
}
