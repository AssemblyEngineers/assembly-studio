# UX review by persona

This review asks whether Studio's information architecture and task flows make sense from the
user's side. It follows four people through their main tasks and ranks what got in their way.

## How the review was done

The walkthroughs used the capture harness (`./gradlew screenshots`), which opens the real
workspace on the bundled demo sites with isolated state, and the Earthworks display run for the
terrain flows. Each step was read off a rendered screen where a capture scenario reaches it.
Steps that no scenario reaches were read from the source and are marked "read in code". Nobody
drove a live window with a mouse for this review, because a live session writes to the real
preferences folder. A hands-on pass with real users is still owed.

Screens used: `welcome`, `empty-site`, `trust`, `selected`, `inspector`, `findings`, `run`,
`plans`, `plan-history`, `review`, `agent`, `agent-asking`, `agent-working`, `notes`, `explore`,
`extension-tools`, `settings`, `palette`, `site-menu`, `element-menu`, `tab-menu`, `layout-menu`,
`view-top`, `view-side`, `view-render`.

## The four people

Mina is building for the first time. She opens the sample, wants to see something in 3D, change
a number and understand what a plan is before she trusts Studio with her own world.

Tomas writes design files every day. He lives in the editor with the preview beside it, jumps
between elements and findings, and wants every frequent command on a key.

Priya shapes terrain with the Earthworks extension. She draws areas and pads on the canvas, sets
levels in the Inspector and solves.

Sam reviews and applies. He reads an agent's or a colleague's changes, checks plans against the
world, applies them and keeps receipts.

## Walkthroughs

### Mina: first run on the sample

1. Welcome offers three routes with one line each, and the sample has a picture. This works. The
   engine note says what is missing and what still works.
2. The sample opens on `plots/east.ae` with the element selected and outlined in 3D. The canvas
   hint tells her how to pan, orbit and zoom. The top bar now carries a "Sample" capsule, so the
   two errors in the status bar read as part of the recording and not as something she broke.
3. She clicks the element and opens the Inspector. Fields are read-only in the sample and one
   notice says so. Before this pass four sentences said it.
4. She opens Plan. The pane says "Open a saved plan or receipt from this recorded site" and
   offers history. Nothing on screen says what a plan is. The only definition of a plan in the
   product is a code comment.
5. She opens Explore, which is the nearest thing to a guided list of what Studio can do. Half of
   its rows are disabled in the sample with a reason under each. That is honest but reads as a
   wall of things she cannot do.

Verdict: the first five minutes are clear until the vocabulary starts. Site, design file,
element, plan, receipt, world snapshot and block list are used everywhere and defined almost
nowhere.

### Tomas: edit, check, navigate

1. Go to element (⌘T), go to file (⌘P), back and forward all exist. Back and Forward now also sit
   in the top bar beside the site name.
2. Right-click on an element in the site tree used to offer only file commands. It now offers
   Open in editor, Select in preview, Frame, Inspector, Rename and the element's finding.
3. Rename element was in the Edit menu only. It is now in the editor and site tree menus.
4. Editor tabs had no menu. They now have Close, Close others, Close to the right, Move, Copy
   path, Show in site tree and Reload.
5. F8 steps through findings. The findings list now has a menu with Open, Show in view, Review
   fixes and Copy.
6. The View menu was one list of about sixty items. It is now panes, then Preview, Layout, Run
   and Theme submenus.
7. Pane keys are ⌘1 to ⌘9 in View, but the Go menu's "Go to pane" keys count the same panes in a
   different order. Tomas has to learn two numberings.

Verdict: the editing loop is coherent. What slowed him down was reach (commands that lived in
one menu only) and that is mostly fixed. The two pane numberings remain.

### Priya: Earthworks terrain

1. The Earthworks tools now float over the canvas as a palette with Select first and Solve last,
   so the canvas keeps its width and the editor keeps its own.
2. Area walks her through "First corner", "Opposite corner", "Set level" with a prompt on the
   canvas. This is the best guided flow in the product.
3. Levels and limits are in the Inspector, now grouped as cards (Where, Shape limits, Slopes and
   benches, Planting). Field help moved from under each row to the footer strip and tooltips.
4. Solve is in the palette and also a capsule in the top bar with a state dot. The result opens
   in Review with Before and Proposed toggles.
5. Landform line and Water body channel are in the command palette only. Nothing in the floating
   palette hints that they exist.
6. A right-click on the 3D canvas now opens a menu, but it is the same menu whatever is under the
   pointer. It does not yet offer the tool that would edit the clicked shape.

Verdict: drawing is well guided. Discovery of the tools that are not in the palette is poor, and
the canvas menu is not yet aware of what was clicked.

### Sam: review, plan, apply, receipt

1. Review shows what changed with Accept, Send back and Reject. "Reject" on an agent review opens
   a dialog titled "Undo changes", so the button and the dialog use different verbs for one act.
2. The top bar shows one next step at a time: Fetch world, Create plan, Render, Apply. This
   teaches the order without a tutorial, and is the right amount to expose.
3. Apply shows the site, world, files and the exact `ae` command, and needs a checkbox before the
   button enables. No shortcut and no context menu runs it. This is as it should be.
4. After an apply a strip offers Check completed operation, Results, Run and Hide. Three
   different commands are called some form of "check": Check… on a receipt, Check a receipt…, and
   Check completed operation.
5. Plan history exists as two commands (Plan history, Show plan history) that open the same
   thing. Two layout-saving systems exist side by side as well.
6. The Plan pane in the desk is mostly empty when there is one current plan. The facts Sam wants
   (stages, cell counts, which snapshot) are a click away in history or the Inspector.

Verdict: the safety story is strong and visible. The naming around check, history and reject is
where Sam hesitates.

## Answers to the questions asked

Are editor actions coherent? Mostly. Undo, find, rename, format and comment behave as in any
editor, and the context menu now mirrors the Edit and Go menus. The Edit menu still carries five
Inspector commands (Add shape, the site setting commands) that only make sense with the Inspector
focused. They belong in an Inspector menu or section.

Is help text available and useful? Help explains controls well (shortcuts, mouse controls, the
palette's reasons for unavailable commands). It does not explain concepts. All documentation
opens a browser, and nothing works offline. Unavailable commands say why almost everywhere,
which is the product's best help feature.

Are context menus and the menu bar well organized? After this pass, yes for the site tree,
editor, tabs, findings, runs, plans and the Top and Side views, which all follow one order: the
main action, then navigation, edit, copy, housekeeping. The 3D canvas menu is generic. Render and
Profile have none. The agent transcript has none.

Are the right controls exposed? The top bar's single next step, the floating tools and the
preview's mode tabs are right. Overexposed: the Layout button, which most people use once.
Underexposed: annotation pins and the two Earthworks tools that live only in the palette.

Where should complexity grow for power users? A canvas menu that knows the clicked element and
offers its tools. Chorded or user-editable shortcuts (the keymap is read-only today). Multi
select in the site tree with batch commands. A filter in the site tree.

Where should complexity hide for new users? Explore should lead with what works now and fold
disabled rows away. The View > Layout submenu and pane docking commands should stay out of sight
until asked for. The Server menu's seven engine commands could sit behind one "Engine" submenu.

## Findings, ranked

Fixed in this pass:

1. Site tree menu was the same for every row and had nothing for elements.
2. No context menu on editor tabs, findings, runs, plans or the 3D canvas.
3. Rename element reachable from one menu only.
4. View menu was a flat list of about sixty items.
5. Agent menu held checkpoint, solve and job commands that are not about the agent.
6. Annotation commands were missing from the menu bar.
7. "Fit to site" and "Fit design" named one command, and a "Fit design" button ran Reset camera.
8. Explore had no shortcut. It is ⌘9 (Alt+9 elsewhere).
9. Top and Side menu offered both "Go to" and "Select" for one element.
10. The sample looked like a real site. The top bar now says "Sample".
11. The Inspector repeated the read-only reason four times and printed help under every row.
12. No way to turn motion off. Settings now has Reduce motion.

Open, most valuable first:

1. No concept help. Add a short offline "How Studio works" page under Help that defines site,
   design file, element, plan, receipt, finding, world snapshot and block list in one screen
   each, and link the Plan and Review empty states to it. Size: medium.
2. One name per thing. Annotations or Notes, Plan or Plans, Editor or Source, Findings or All
   findings, Run or Runs, sample or demo. Recommended: Annotations, Plan, Editor, Findings, Run,
   sample. The rail's "Plans" became "Plan" in this pass. "Notes" stays on the rail for now
   because the longer word would widen it. The rest touches many strings and tests. Size: medium.
3. Merge duplicates: the two plan history commands, the two layout save systems, and the two
   snapshot choosers. Size: small each, but each needs a decision on which survives.
4. One numbering for panes across View and Go. Size: small, breaks muscle memory once.
5. Make the 3D canvas menu aware of the clicked element: Rename, Open in editor, the element's
   finding, and the extension tool that edits it. Size: medium.
6. Give the desk's Plan pane the plan's facts (stages, cells, snapshot, age) so it is not an
   empty card with two sentences. Size: medium.
7. Rename the three "check" commands so each says what it checks. Suggested: Check receipt
   against world…, and Verify last operation. Size: small.
8. Make "Reject" and its "Undo changes" dialog use one verb. Size: small.
9. Move the Inspector commands out of Edit. Size: small.
10. Explore: show available entries first and collapse unavailable ones under "Needs a local
    site". Size: small.
11. Surface the palette-only Earthworks tools (Landform line, Water body channel) as variants
    under their parent tool in the floating palette. Size: medium, needs the extension API.
12. Context menus for Render, Profile and the agent transcript (Copy message, Copy command).
    Size: small.
13. An editable keymap. Size: large.
14. A hands-on session with two or three real builders to test this review's guesses. Size:
    half a day.
