# Plan directory fixtures

These cases are from Assembly Engine revision `80ea93ed8bc15bf6f783afafb0ff82bde9e14c98`. Each case is a site with a plan stored under `.ae/plans/`. Its manifest fingerprints the plain JSON plan files.

- `one-box` has 256 cells.
- `adopt-all-in-place` has confirmations and zero writes.
- `staged` has three stages containing 100, 100 and 56 units.
- `views` has ordered view metadata.
- `door-in-air` leaves a door floating, so it has `floating.json`. It is from revision
  `14c2d38f7c8449fdd4dab61b26a4cf1dfe5d0cd6`, the first one here that writes the file.
- `co-owner-only-release` only releases ownership, so it writes and clears nothing and has no
  `cells` folder. It is from revision `1b225d8047dc5c65b13a851f097a88a23624b4f0`.

Preserve the exact fixture bytes. Tests make temporary variants to exercise malformed plans.
