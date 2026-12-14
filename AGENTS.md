# Instructions for agents

Run Studio, reproduce the problem, make the smallest change that fixes it, and show the
checked result. Use the normal app workflow when checking a change.

## Rules

1. Studio never writes to a world. Server access and world changes run through `ae` after the
   interface shows the effective command and you confirm it. Other Engine work goes through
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
   the command has been shown and confirmed.

## Working

- Run everything from the repository root. Use the Gradle daemon; never add `clean`.
- `./gradlew spotlessApply` before committing, then the tests the change touches.
- Look at the screenshots in `app/build/screenshots/` after a visual change, in all three
  themes.
- Commit messages are plain and imperative. No tool attribution trailers.

## Writing

Use sentence case for app headings, labels, buttons and menus. Use plain second person
or neutral statements. State what happened and offer the next action where the user
needs it. Keep exact Engine commands and output unchanged. Use site, design file,
element, cells, plan, receipt and finding for Engine concepts. Call the registry a
block list and fetched blocks a world snapshot in interface text.

Keep uncertainty explicit when a command may still be running or the world state is
unknown. A local receipt or process report records an outcome. Use the date label
that matches what Studio knows, such as File modified or Seen by Studio.

Comments explain the reason for a decision. Use commas, periods or parentheses in
place of em and en dashes.

## Java checks

Use explicit imports, named domain types and operations with one clear responsibility. Keep parsing,
validation and state changes distinct. Document the invariant, failure mode or ordering that a reader
cannot infer from the code. Give changes a focused regression test.

Run `./gradlew spotlessApply`, review the diff and run `./gradlew check -PqualityBase=HEAD`
from the Gradle build root after staging new files. Spotless uses Google Java Format.
Checkstyle rejects wildcard imports, missing spaces after commas and deep nesting.
On changed Java files, split methods over 80 nonblank lines or cyclomatic complexity 15
at a meaningful domain boundary. The full report is in `build/reports/checkstyle/javaQuality.html`.

Explain decisions in the source tree. Keep internal notes, local paths and external task numbers
out of comments, examples and user messages. Do not commit credentials or personal data.
