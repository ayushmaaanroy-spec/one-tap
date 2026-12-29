# one-tap

You tap your card once, but the payment message can arrive twice. This project shows how that
charges a customer twice, how to stop it, and how to put the money back if it already happened.
It also shows what happens to payments when the bank's own service goes down, and how to lose none.

![The same coffee bought through the bug and through the fix](docs/page.png)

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

The Outage link opens the second page. Stop the posting service there, buy a few coffees, and watch
which side still has them when the service is back.

![Three coffees, two of them bought during an outage](docs/outage.png)

## How it works

There are two Spring Boot services and a PostgreSQL database.

- **card-sender** sends a purchase and waits two seconds for a reply. If none comes, it sends the
  same message again, and waits longer each time. `POST /send` stops after five messages. `POST /pay`
  never gives up, see [Outage](#outage). A purchase that was refused is not sent again.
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

## Outage

The posting service can pretend to have an outage. It gets slow, then it is down, and then it
recovers for 5 seconds. While it recovers it is weak. It counts its messages in blocks of one second,
and more than 40 in one block crash it for another 3 seconds. This is a simulation inside the posting
service, and it only exists with the `demo` profile.

The outage test buys 300 coffees, ten a second, through one outage: 4 seconds slow, 8 seconds down.
Then it reads the shop's account to see which purchases are missing or were charged twice. It does
this again after adding each protection, one at a time.

These are the lowest and highest results of five rounds. The five ran side by side on one laptop, each
with its own services and database.

|                        | Lost     | Charged twice | Recovered in   | Crashes | Turned away    | Balances answered |
|------------------------|---------:|--------------:|---------------:|--------:|---------------:|------------------:|
| No protection          | 48 to 50 |      18 to 20 |   4.9 to 5.0 s |       0 |     503 to 510 |    35 to 36 of 60 |
| Charge once            | 49 to 50 |             0 |          5.0 s |       0 |     506 to 507 |    35 to 36 of 60 |
| + saved queue          |        0 |             0 | 25.4 to 25.8 s |       6 |     542 to 544 |    10 to 11 of 60 |
| + backoff with jitter  |        0 |             0 | 13.9 to 21.1 s |  1 to 2 |     119 to 174 |    24 to 30 of 60 |
| + circuit breaker      |        0 |             0 | 25.4 to 27.1 s |       6 |     129 to 144 |     7 to 10 of 60 |
| + rate limit           |        0 |             0 |   6.4 to 7.2 s |       0 |              6 |    34 to 35 of 60 |
| + last saved balance   |        0 |             0 |   6.8 to 7.8 s |       0 |              6 |          60 of 60 |

No single part was enough. The saved queue lost nothing, but its retries crashed the service six more
times while it was recovering. Backoff helped, but the service still crashed once or twice in every
round. The circuit breaker alone did not help the recovery, because everything it had held back went out
at once when it opened the way again. With the rate limit nothing was lost and the service recovered
without a crash, in all five rounds.

What each part does:

- **Saved queue.** `POST /pay` saves the purchase in the database before anything is sent, and
  answers "saved", not "charged". Then the purchase is sent until there is an answer, even if the
  sender is restarted in between. This is only safe because the posting service charges each id once.
- **Backoff with jitter.** The wait doubles after every failed try, from 1 to 8 seconds, and a random
  part of it is left out, so purchases that failed together do not come back together.
- **Circuit breaker.** After five failures in a row it stops sending, except for one test message a
  second. The first answer lets everything through again.
- **Rate limit.** The queue is checked up to ten times a second and sends at most three purchases each
  time. They are always from different customers, so the purchases of one customer arrive in the order
  they were bought.
- **Last saved balance.** If the posting service does not answer, the sender shows the last balance it
  saw and the time it is from. The oldest one in the test was 15.6 seconds old. A balance it never saw
  cannot be shown, so in the test every customer looks at theirs once before the outage.

How to read the table:

- "Recovered in" counts from the moment the service came back until it works normally and no payment
  has been waiting for more than a second. The simulated recovery alone takes 5 seconds. The test
  looks ten times a second, so a result can be a tenth too low.
- The first two rows look quick because a payment that was given up is not waiting any more.
- The test stops buying 15 seconds after the service came back. A row that took longer only recovered
  because no new purchases came.
- "Turned away" is how many messages were sent while the service was down.

With `docker compose up` running, one round takes about four minutes:

```
./mvnw -pl load-test spring-boot:run "-Dspring-boot.run.profiles=outage"
```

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
- Only one card sender can run at a time. Two would send the same purchases. Nobody would be charged
  twice, but the rate limit would no longer hold.
- The rate limit is always on. If more than about 25 payments a second keep coming in, the queue grows
  and they arrive later and later. One customer alone gets about 9 a second, because their purchases go
  one after the other. Questions about a balance are not limited.
- Both services use the same PostgreSQL, so an outage of the database itself stops everything.
- Purchase ids are kept forever. A real system would remove old ones.
- The repair reads a customer's whole history each time, which would be slow for a very long one.
