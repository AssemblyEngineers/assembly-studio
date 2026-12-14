The two refusal JSONL files are exact copies of `stdout.txt` from Engine revision
`a62c79b1d2c5e3c8c0aabbd34cc3180d5832badc`, under
`engine/conformance/fixtures/fmt/json-check-not-canonical/` and
`engine/conformance/fixtures/fmt/json-check-refused-syntax/`. Both fixture commands are
`ae --json fmt --check` and both expected exits are 1. The other test streams are synthetic
adverse or successful examples derived from `EventJson.java` and `FmtCommand.java` at that pin.

`runtime-success.jsonl` was captured from a locally built Engine at the same revision
running `ae --json fmt --check` on a disposable copy of `engine/conformance/fixtures/fmt/check-canonical/site/`. The command exited 0 and the
input remained unchanged. This is a runtime capture, not an Engine checked-in fixture.
