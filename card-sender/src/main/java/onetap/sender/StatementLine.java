package onetap.sender;

import java.util.ArrayList;
import java.util.List;

/** One line of an account statement, ready for the page. */
public record StatementLine(String text, String purchase, String amount, String balance, boolean mistake) {

    /** What the posting service says about one movement. */
    public record Movement(String kind, String purchaseId, long cents) {
    }

    static List<StatementLine> from(List<Movement> movements) {
        List<StatementLine> lines = new ArrayList<>();
        List<String> alreadyCharged = new ArrayList<>();
        long balance = 0;
        for (Movement movement : movements) {
            balance += movement.cents();
            boolean chargedAgain = movement.kind().equals("PURCHASE") && alreadyCharged.contains(movement.purchaseId());
            if (movement.kind().equals("PURCHASE")) {
                alreadyCharged.add(movement.purchaseId());
            }
            String text = switch (movement.kind()) {
                case "DEPOSIT" -> "Opening deposit";
                case "PURCHASE" -> chargedAgain ? "Same coffee, charged again" : "Coffee";
                case "OVERDRAFT_FEE" -> "Overdraft fee";
                case "REVERSAL" -> "Extra coffee put back";
                case "FEE_REFUND" -> "Overdraft fee refunded";
                default -> movement.kind();
            };
            lines.add(new StatementLine(text, shortId(movement.purchaseId()), dollars(movement.cents()),
                    dollars(balance), chargedAgain));
        }
        return lines;
    }

    /** The first four characters are enough to see that two lines are the same purchase. */
    static String shortId(String purchaseId) {
        return purchaseId == null ? "" : purchaseId.substring(0, Math.min(4, purchaseId.length()));
    }

    static String dollars(long cents) {
        long positive = Math.abs(cents);
        return "%s$%d.%02d".formatted(cents < 0 ? "-" : "", positive / 100, positive % 100);
    }
}
