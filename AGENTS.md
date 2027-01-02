# Instructions for agents

Run Studio, reproduce the problem, make the smallest change that fixes it, and show the
checked result. Use the normal app workflow when checking a change.

## Rules

1. Studio never writes to a world. Server access and world changes run through `ae` after the
   interface says what the command will do and to which site, world and files, keeps the
   effective command one step away, and you confirm it. Other Engine work goes through
   `ae serve`. Studio loads only the Studio module of an extension. An agent is a separate
   process that Studio supervises, with its own command permissions. Studio may save local
   documents and create a design file you name. It may also save its own preferences,
   `servers.json` entries you confirm, checkpoints you restore, the annotations file and the
   folder of a site it creates.
2. Data Studio reads has the shape the engine's contracts give it. Demo fixtures follow those
   shapes, so connecting the real engine changes where data comes from, not what it is.
3. Colors, type, spacing and sizes come from the design system's `tokens.json` in
   `app/src/main/resources`. No hex value or pixel size is written into a component that a
   token already names.
4. Every command has an action id in the action registry, which also takes actions from
   extensions. Menus, the command palette and the keymap all read it. A command with no
   keyboard path is unfinished.
5. A keyboard shortcut may open a command that changes a world. It never runs one before
   what it will do has been shown and confirmed.

## Working

- Run everything from the repository root. Use the Gradle daemon; never add `clean`.
- `./gradlew spotlessApply` before committing, then the tests the change touches.
- On a computer with 16 cores or more, run the full check as
  `./gradlew check -x :app:test :app:queuedTest -PtestForks=8`. It runs the same tests in less
  time. When it and `:app:test` disagree on a class, believe `:app:test`.
- `./gradlew check` leaves out the display tests, which open windows and take the keyboard focus.
  Run them with `tools/window-tests/run.py`, which uses a hidden virtual machine and writes to
  `build/window-tests/`. Give it other tasks that open windows as arguments, such as
  `screenshots -Pscenario=selected`. A 3D capture takes about 12 seconds there and can time
  out, so name the scenarios a change touches. Run them on the desktop only when the person agrees.
- The full display run needs a desktop session, a generated Earthworks fixture and the pinned
  Engine runtime. Run `./gradlew fixtureSite` in the sibling `assembly-earthworks` checkout, then
  set `AE_EARTHWORKS_FIXTURE` and `STUDIO_NEXT_EARTHWORKS` to its `build/fixture` directory, and
  `AE_TEST_RUNTIME` and `AE_EARTHWORKS_RUNTIME` to the runtime directory under
  `~/.config/assembly-studio/runtimes/` named in `tools/engine-runtime/runtime-revision`. Then
  run `./gradlew :test :app:shellScreenshots -PstudioDisplay --rerun-tasks`. Without those
  variables the gated tests in root `:test` skip, but `:app:shellScreenshots` counts a skipped
  test as a failure.
- Before a visual change, read `docs/design-system.md` and run `./gradlew baselineScreenshots`.
  Afterwards run `./gradlew screenshots -Ptheme=dark,light,hc`. Open the images at full size,
  compare them with the baseline, and fix what you see and capture again before you finish.
  `-Pscenario=` and `-Psize=` narrow a run. `docs/visual-review.md` has the details.
- Name the images you opened. Do not describe one you have not looked at.
- The full display run also writes to `app/build/screenshots/`. Look at those after changing a
  surface that the workspace scenarios do not reach.
- Commit messages are plain and imperative. No tool attribution trailers.

## Writing

Use sentence case for app headings, labels, buttons and menus. Use plain second person
or neutral statements. State what happened and offer the next action where the user
needs it. Keep exact Engine commands and output unchanged. Use site, design file,
element, cells, plan and finding for Engine concepts. Call a receipt an applied change, or a
rollback when it records one, and call its file a record. Call the registry a
block list and fetched blocks a world snapshot in interface text.

Keep uncertainty explicit when a command may still be running or the world state is
unknown. A local record or process report records an outcome. Use the date label
that matches what Studio knows, such as File modified or Seen by Studio.

Comments explain the reason for a decision. Use commas, periods or parentheses in
place of em and en dashes.

## Printing and logging

Studio's own code never uses `System.out`, `System.err`, `IO.println`, `printStackTrace()` or
`Thread.dumpStack()`. The `strayPrinting` check refuses them everywhere but in `StudioLog`. Tell the
person in the window what they can act on, and log the rest through SLF4J. Logging never changes
what Studio does.

| Level | What to log |
|---|---|
| `ERROR` | A fault in Studio itself, such as an exception nothing caught |
| `WARN` | A refusal, or a problem Studio worked around |
| `INFO` | The start, the end and the result of a command, a process or a job |
| `DEBUG` | Detail that helps only while looking for a cause |

Never log a password, key or token, the name of a user, the name or address of a server, the
contents of a design file, or a conversation with an agent. Never log a server profile, a request
header or a whole settings file either. Masking is a second line of defense, not a reason to pass
such a value. Messages of exceptions can quote these, so log an exception with `TraceOnly` when it
comes from a file, a request, an agent or an extension.

## Java checks

Use explicit imports, named domain types and operations with one clear responsibility. Keep parsing,
validation and state changes distinct. Document the invariant, failure mode or ordering that a reader
cannot infer from the code. Give changes a focused regression test.

Run `./gradlew spotlessApply` from the Gradle build root, inspect the diff and run the affected
tests. Run `./gradlew check` before publishing. Spotless uses Google Java Format. Checkstyle
checks imports, spacing, nesting, method length (80 nonblank lines) and cyclomatic complexity
(15) across the source tree. Split work at a boundary that has a clear name and invariant.
See `build/reports/checkstyle/javaQuality.html` for the full report.

Compiling main source also runs NullAway, and a null mistake fails the build. A value in Studio's own
packages is non-null unless marked `@Nullable`, and `@NotNull` isn't used. Tests and test fixtures
aren't checked.

Write comments, tests and examples that a reader can understand from this checkout alone.
Use portable paths and synthetic examples. Keep credentials and personal data out of commits.
