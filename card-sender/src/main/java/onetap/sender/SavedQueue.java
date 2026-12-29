package onetap.sender;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Purchases that still have to reach the posting service. They are in the database, so a restart loses none. */
@Repository
public class SavedQueue {

    public enum State { WAITING, CHARGED, REFUSED }

    public record Queued(String id, String customer, String shop, long cents, State state, int tries) {

        Purchase purchase() {
            return new Purchase(id, customer, shop, cents);
        }
    }

    /** How many purchases are waiting, and how long the oldest of them has waited. */
    public record Status(int waiting, long oldestMillis) {
    }

    private final JdbcClient db;

    public SavedQueue(JdbcClient db) {
        this.db = db;
    }

    /** Returns false if that id was saved before. Then nothing changes. */
    public boolean save(Purchase purchase) {
        return db.sql("""
                INSERT INTO sender.queued_purchase (id, customer, shop, cents) VALUES (?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """)
                .param(purchase.id())
                .param(purchase.customer())
                .param(purchase.shop())
                .param(purchase.cents())
                .update() == 1;
    }

    public Optional<Queued> find(String id) {
        return db.sql("SELECT id, customer, shop, cents, state, tries FROM sender.queued_purchase WHERE id = ?")
                .param(id)
                .query(Queued.class)
                .optional();
    }

    public Status status() {
        return db.sql("""
                SELECT count(*) AS waiting,
                       COALESCE(EXTRACT(EPOCH FROM now() - min(saved_at)) * 1000, 0)::BIGINT AS oldest_millis
                FROM sender.queued_purchase WHERE state = 'WAITING'
                """)
                .query(Status.class)
                .single();
    }
}
