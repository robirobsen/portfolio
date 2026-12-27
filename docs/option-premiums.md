# Option premium payments

These two cash account entries record the proceeds from writing an option and the cost of buying it back.
Use **Option premium (received)** for the credit and **Option premium (paid)** for the debit. Enter a
positive amount in the account currency. For a premium with withheld tax enter the net credit and the tax.
Book any commission separately as a fee. A note can link the related entries to the broker statement.

The payments view groups received and paid premiums separately from interest. Its net premium figure
excludes separately recorded commissions. Cash flow does not measure the profit of an open position.
This feature does not price an option or track exercise, assignment or expiry. Buying an option for a
long position is outside this cash-only workflow.

## Compatibility

The RM Edition writes experimental format 72 when internal reserves are present, format 71 for
premiums without reserves and format 70 when neither type is present. Older readers cannot open
files that require a newer format. Test on a separate copy. Older interest entries keep their original types. Reconcile them against the statement
before reclassifying anything. Never import both a trade and its premium as separate cash flows.
