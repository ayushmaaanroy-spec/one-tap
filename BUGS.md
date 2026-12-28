# Bugs

These turned up on December 26, 2026, while trying to break the project on purpose. Each one has a
test that failed before the fix.

## In the posting service

### 1. A repair for everyone made the customers wait

After 10,000 purchases had been charged twice, `POST /repair` took 9.4 seconds. The first customer
it repaired could not buy anything for almost all of that time.

**Not fixed yet.** The test is there, but switched off.

Test: `RepairTest.aRepairedCustomerDoesNotWaitForTheOthers`

### 2. The ledger could go shopping in its own name

A purchase with the customer `outside` was accepted. The shop got $1,000.00 that nobody had paid,
and the ledger charged itself a $5.00 overdraft fee.

**Not fixed yet.** The test is there, but switched off.

Test: `AccountsTest.theLedgersOwnAccountsCannotBuyOrSell`

### 3. Half an emoji charged somebody else

A name that is cut off after a fixed length can end in half an emoji. That half was saved as a
question mark, so a purchase by "bob" and half an emoji was charged to the customer "bob?".

**Not fixed yet.** The test is there, but switched off.

Test: `AccountsTest.halfAnEmojiDoesNotBecomeSomebodyElsesName`

### 4. The dry run did not notice a misspelled name

For a customer who does not exist, the dry run said that there was nothing to repair. The real run
said that the account does not exist.

**Not fixed yet.** The test is there, but switched off.

Test: `RepairTest.aCustomerWhoDoesNotExistIsRefusedByTheDryRunToo`

### 5. An account could be opened and never seen again

`a/b` could be opened with money in it. The web server refuses a slash in the address, so nobody
could ask for its balance.

**Not fixed yet.** The test is there, but switched off.

Test: `AccountsTest.anAccountThatCouldNotBeUsedLaterIsNotOpened`
