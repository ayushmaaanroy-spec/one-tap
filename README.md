# one-tap

You tap your card once, but the payment message can arrive twice. This project shows how that
charges a customer twice, how to stop it, and how to put the money back if it already happened.

Alice has $6.00 and buys one $4.50 coffee. The reply gets lost, so the card sender sends the
message again.

|                 | Charged | Overdraft fee | Alice has |
|-----------------|---------|---------------|-----------|
| Without the fix | twice   | $5.00         | -$8.00    |
| With the fix    | once    | none          | $1.50     |

## Try it

You need Docker.

```
docker compose up --build
```

Open http://localhost:8080. Pick how many replies to lose, buy a coffee, and compare the two sides.
Then use the dry run to see what the repair job would do, and let it put the money back.

## How it works

There are two Spring Boot services and a PostgreSQL database.

- **card-sender** sends a purchase and waits two seconds for a reply. If none comes, it sends the
  same message again, and waits longer each time. After five messages it gives up. A purchase that was
  refused is not sent again.
- **posting-service** moves the money.

**Charge once.** The sender gives each purchase an id, and every repeat carries the same id. The
posting service first saves the id in a table where it can only exist once, and then moves the
money, in one database transaction. If ten copies arrive together, one of them saves the id. The
others wait for it, find the id taken, and change nothing. If the charge fails, the id is not saved
either, so the purchase can be tried again. The same id with different details is refused.
A second click on the Buy button is safe for the same reason, because the page carries the id.
See [ChargeOnce.java](posting-service/src/main/java/onetap/posting/ChargeOnce.java).

**Two entries.** Money never just appears or disappears. Every movement is saved as two entries, a
minus and a plus, that add up to zero. A balance is the sum of an account's entries. Amounts are
whole cents, so nothing gets rounded.

**Repair.** `GET /repair` is a dry run that lists the extra charges. `POST /repair` puts the money
back. It never deletes or edits anything. It adds a reversal, so the history still shows what
happened. Running it twice changes nothing.

**Overdraft fees.** A purchase that leaves the customer below zero costs $5.00. If that only
happened because of an extra charge, the repair refunds the fee too, even when the fee came with a
later purchase. To decide, it works out the balance the customer would have had if everything had
been charged once. A fee they would have paid anyway is kept.

The bug is still in the code on purpose, in
[DoubleChargeDemo.java](posting-service/src/main/java/onetap/posting/DoubleChargeDemo.java). It only
exists when the service runs with the `demo` profile, which `compose.yaml` turns on.

## Load test

`load-test` is a third, small Spring Boot program. It sends 10,000 purchases, each one twice, 32
messages at a time, and then checks how much the shop was paid. It tests each side three times.
These are the middle runs, on a laptop with an AMD Ryzen 7 5800H and 16 GB of memory. The services,
the database and the test all ran on that laptop.

|                 | Messages per second | 50% within | 95% within | 99% within | Purchases charged twice |
|-----------------|--------------------:|-----------:|-----------:|-----------:|------------------------:|
| Without the fix |               1,543 |    20.4 ms |    27.5 ms |    33.4 ms |                  10,000 |
| With the fix    |               1,851 |    17.1 ms |    24.0 ms |    30.2 ms |                       0 |

The last column was the same in all three runs. The side with the fix also has less to do, because it
moves no money for the second copy of a message.

With `docker compose up` still running:

```
./mvnw -pl load-test spring-boot:run
```

## Tests

You need Java 21, and Docker running. The tests start their own PostgreSQL.

```
./mvnw test
```

On Windows, use `.\mvnw.cmd test`. GitHub Actions runs the same tests on every push.

Three of the more interesting ones:

- Ten copies of a message at the same moment are charged once.
- A failed charge does not use up the purchase id.
- Two customers make the same random purchases, one through the bug and then the repair, the other
  through the fix. They must end with the same balance.

[BUGS.md](BUGS.md) lists the bugs that turned up while trying to break the project, and the test for
each one.

## What it does not do

- There is no login, so it should only run on your own computer.
- Only `POST /pay` saves the purchase first. `POST /send` is the older way, kept to show the
  difference. If the sender stops halfway through, it forgets what it was sending.
- Purchase ids are kept forever. A real system would remove old ones.
- The repair reads a customer's whole history each time, which would be slow for a very long one.
