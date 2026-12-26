package onetap.posting;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** The same purchase id was used again with different details. The sender gets a 409. */
@ResponseStatus(HttpStatus.CONFLICT)
public class PurchaseConflictException extends RuntimeException {

    public PurchaseConflictException(String purchaseId) {
        super("Purchase " + purchaseId + " was already accepted with different details");
    }
}
