# Bugs

These turned up on December 26, 2026, while trying to break the project on purpose. Each one has a
test that failed before the fix.

## In the posting service

### 1. A repair for everyone made the customers wait

After 10,000 purchases had been charged twice, `POST /repair` took 9.4 seconds. The first customer
it repaired could not buy anything for almost all of that time.

**Fixed.** The whole repair was one transaction, so every repaired customer stayed locked until the
last one was done. Now each customer is a transaction of their own. The repair is not faster, but
nobody who bought something while it ran waited more than 0.03 seconds.

Test: `RepairTest.aRepairedCustomerDoesNotWaitForTheOthers`

### 2. The ledger could go shopping in its own name

A purchase with the customer `outside` was accepted. The shop got $1,000.00 that nobody had paid,
and the ledger charged itself a $5.00 overdraft fee.

**Fixed.** `outside` and `fees` are accounts like all others in the table. Purchases now refuse
them.

Test: `AccountsTest.theLedgersOwnAccountsCannotBuyOrSell`

### 3. Half an emoji charged somebody else

A name that is cut off after a fixed length can end in half an emoji. That half was saved as a
question mark, so a purchase by "bob" and half an emoji was charged to the customer "bob?".

**Fixed.** The ids and names are checked before anything is saved.

Test: `AccountsTest.halfAnEmojiDoesNotBecomeSomebodyElsesName`

### 4. The dry run did not notice a misspelled name

For a customer who does not exist, the dry run said that there was nothing to repair. The real run
said that the account does not exist.

**Fixed.** Now both refuse it.

Test: `RepairTest.aCustomerWhoDoesNotExistIsRefusedByTheDryRunToo`

### 5. An account could be opened and never seen again

`a/b` could be opened with money in it. The web server refuses a slash in the address, so nobody
could ask for its balance.

**Fixed.** Such a name is refused when the account is opened.

Test: `AccountsTest.anAccountThatCouldNotBeUsedLaterIsNotOpened`

## In the card sender

### 6. The queue made customers pay extra overdraft fees

Ten customers with $10.00 each bought five things for $1.00 and then one for $50.00. In that order
it costs one fee each. Through the queue five of the ten paid more: nine extra fees, $45.00 in
total.

**Fixed.** The queue sent three purchases at the same moment, also three from the same customer, and
one that failed came back after newer ones. If the big one arrives first, every small one after it
costs a fee too. Now only the oldest waiting purchase of each customer is sent. One customer alone
is served more slowly, about 9 purchases a second instead of 27.

Test: `QueueSenderTest.oneCustomersPurchasesArriveInTheOrderTheyWereBought`

### 7. A redirect counted as charged

When something between the two services answered with a redirect, like a proxy or a sign-in page,
the payment was marked as charged and never sent again. Nobody had been charged.

**Fixed.** Only 4xx and 5xx answers were treated as a problem. Now everything that is not a 2xx is
tried again.

Test: `QueueSenderTest.aRedirectDoesNotMeanCharged`

### 8. A payment was refused, and charged anyway

`POST /pay` answered 409 for an id that ended in half an emoji, but the purchase was already in the
queue and was charged. A zero character in the id, or a very long id, gave a 500.

**Fixed.** The names are checked before the purchase is saved, with the same limits as in the
posting service.

Test: `PaymentsTest.aNameThatCannotBeSavedIsRefused`

### 9. Half an answer hid the saved balance

When the connection broke in the middle of an answer, or something else answered with a web page,
the customer got a 500 and not the last saved balance.

**Fixed.** Everything that is not a balance now counts as no answer.

Test: `PaymentsTest.anAnswerThatIsNotABalanceShowsTheLastSavedOne`
