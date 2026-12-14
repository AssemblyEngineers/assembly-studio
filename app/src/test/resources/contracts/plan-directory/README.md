# Plan directory fixtures

These cases are from Assembly Engine revision `80ea93ed8bc15bf6f783afafb0ff82bde9e14c98`. Each case is a site with a plan stored under `.ae/plans/`. Its manifest fingerprints the plain JSON plan files.

- `one-box` has 256 cells.
- `adopt-all-in-place` has confirmations and zero writes.
- `staged` has three stages containing 100, 100 and 56 units.
- `views` has ordered view metadata.

Preserve the exact fixture bytes. Tests make temporary variants to exercise malformed plans.
