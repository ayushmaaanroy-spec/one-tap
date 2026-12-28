package onetap.posting;

/**
 * One movement of money, seen from one account. Minus cents means the money left it.
 * BecauseOf is the movement that led to this one: the purchase behind a fee, or the
 * charge behind a reversal. Undone means a later movement already put the money back.
 */
public record Movement(long id, String kind, String purchaseId, Long becauseOf, String otherAccount, long cents,
        boolean undone) {
}
