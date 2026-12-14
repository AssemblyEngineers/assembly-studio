# Receipt store fixtures

These cases are from Assembly Engine revision `f1e890e0a9240cbc5777486511db87539c461bdf`. Preserve the exact bytes of receipts and their companion files.

- `prepared`, `applied` and `rolled-back` cover the apply and rollback lifecycle.
- `applied-index-only` covers an apply that updates local ownership without sending a transaction.
- `result-of-another-request` picks up the wrong request fingerprint.
- `review-by-another-name` contains an unlisted review file.
