# Receipt store fixtures

These cases are from Assembly Engine revision `f1e890e0a9240cbc5777486511db87539c461bdf`. Preserve the exact bytes of receipts and their companion files.

- `prepared`, `applied` and `rolled-back` cover the apply and rollback lifecycle.
- `applied-index-only` covers an apply that updates local ownership without sending a transaction.
- `result-of-another-request` picks up the wrong request fingerprint.
- `review-by-another-name` contains an unlisted review file.

`rolled-back-turned-soil` is the Engine fixture `receipt/rolled-back-turned-soil` from revision
`bea7cefe`: a rollback that found dirt where its apply wrote grass, and grass under snow where it
wrote grass in the open.

`failed-not-put-back` is the Engine fixture `receipt/failed-not-put-back` from revision `8f9cd020`: an
apply whose transaction failed and left two cells. The captures use it as the record of the change that a
later Apply settles.
