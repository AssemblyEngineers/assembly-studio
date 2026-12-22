# UX review by persona

This review asks whether Studio's information architecture and task flows make sense from the
user's side. It follows four people through their main tasks and ranks what got in their way.

## How the review was done

Each persona's task was driven in the running app. `./gradlew walkthrough -Pwalk=mina,tomas,priya,sam`
(not part of `check`) starts the real `StudioDesk` shell in a visible 1440×900 window with the real
action registry, and drives it the way a user would: commands by their keystroke where they have
one (through the action id where they do not), clicks, right-clicks and hovers as mouse events,
and typing as key events. After every step it saves
`build/visual-review/walkthrough/<persona>/<nn>-<step>.png` and a line in `steps.txt` naming the
keys used and any refusal. Every image was then opened and read as that persona.

The run never touches real state. It sets `user.home` and `java.io.tmpdir` to a folder under
`build/tmp/walkthrough-home`, refuses to start unless `user.home` is under `build/tmp`, gives each
window its own preferences file there, and works on copies of the bundled demo sites (and of the
generated Earthworks fixture for Priya). Saves land in those copies. No command reaches a server.
Keys and clicks are posted as Swing events through a focus manager the walk owns, so the user's
own mouse and keyboard stay free, at the cost of two limits noted below.

What the walk could not do: a synthetic Escape does not close the command palette (the walk closes
its window instead), Apply and Roll back refuse on the recorded sample ("Reviewing a world change
requires a local site."), so their confirmation was not reached in this run, and Copy command was
not chosen so the clipboard stayed untouched. A hands-on pass with real users is still owed.

`./gradlew walkthrough -Pwalk=motion` drives the same window to capture motion. It triggers each
change and paints the window every 20 ms for about 330 ms into
`build/visual-review/motion/<name>/frame-NN.png`, with `strip.png` and the frame times beside them.
The drawer and preview bursts (`drawer-*`, `preview-*`) capture the whole window.
Painting to an image shows easing, jumps and layout shifts. It cannot show compositor flicker.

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

1. Welcome offers three routes and labels the sample button with its key (Open sample ⇧⌘E). The
   engine note says what is missing and what still works.
2. The sample opens with the site tree beside the source and the 3D view. A "Sample" capsule sits
   by the site name.
3. Selecting `ridge` in the tree scrolls the source to it and outlines it in 3D with a "Box 6 × 1 ×
   2 blocks" tag. The three views agree at a glance.
4. ⌘2 opens the Inspector in the same sidebar, so the site tree disappears. One notice says the
   sample is read-only.
5. Hovering the box's "6×1×2" size label showed a tooltip with the same numbers spaced out, laid
   over the Min row. The field help ("Inclusive corners of the volume to fill.") appears in the
   footer at the bottom of the sidebar, a long way from the pointer. Fixed: the size and start
   labels no longer carry a tooltip.
6. ⇧⌘A opens the palette. "frame" finds Frame selection, greyed out with the reason "The
   selection is already in view." It had no key. Fixed: ⇧⌘F (Ctrl+Alt+Shift+F elsewhere).
7. "keyboard shortcuts" finds Keyboard shortcuts…, which also had no key. Fixed: ⇧⌘K (Ctrl+Shift+K
   elsewhere). The shortcut list opens with a search field and points to Find action for commands
   without a key.

Verdict: the sample, tree, source and 3D view connect well. Field help is too far from the field,
and the vocabulary is still undefined (see the open list).

### Tomas: edit, check, navigate

1. ⌘P, "approach", Return opens `plots/approach.ae`.
2. ⌘F opens a find bar above the tabs. Typing does not move to a match; Return does. Escape closes
   the bar. Typing over the found `stone_bricks` makes `stnoe_bricks` and marks the tab and the tree
   row as modified.
3. The typo produced no finding. The sample's findings are recorded, so a live edit there gets no
   feedback at all, while the drawer's filter still reads "Live and saved".
4. ⌥2 opens the findings drawer (2 errors, 1 warning) with Go to source, Show in view and Details.
   F8 jumps to the next finding in `yard.ae` and shows it inline in the editor and under the 3D
   view.
5. ⌃⇥ moves to the next tab. Right-click on a tab gives Close tab ⌘W, Close other tabs, Close tabs
   to the right, Move tab left or right, Copy relative path, Show in site tree and Reload file. The
   source menu gives the edit commands, Go to definition F12, Find references ⇧F12, Show details at
   caret, Toggle comment ⌘/ and Format document.
6. Back (⌃-) and Forward (⌃⇧-) work. Clicking the `approach.ae` tab and pressing ⌘S clears its
   modified marker (in the walk's copy).
7. ⌥⌘7, ⌥⌘8 and ⌥⌘6 switch Top, Side and 3D. Top shows a layer slider and legend.
8. Selecting `platform_deck` in the tree and pressing the new ⇧⌘F frames it in 3D.
9. ⌘1 hides and shows the site pane. Maximize preview fills the work area and the top bar offers
   Restore pane, which brings the layout back.

Verdict: the editing loop is coherent and nearly all of it is on keys. The gaps were Frame
selection and the shortcut list, both fixed. Find needing Return, and no live findings in the
sample, are the two surprises left.

### Priya: Earthworks terrain

The walk opened a copy of the Earthworks fixture with the pinned runtime (the
`AE_EARTHWORKS_FIXTURE` and `AE_TEST_RUNTIME` variables from AGENTS.md; without them the Priya
walk records that it skipped) and allowed the extension in the walk's own preferences.

1. The floating palette over the 3D view lists Select, Area, Pad, Terrace, Landform, Water body,
   Smoothing area, Keep area, Solve and Section. Pad, Smoothing area, Keep area, Solve and Section
   start disabled. Create plan… and Solve grade also sit in the top bar.
2. Area shows a prompt under the 3D view: "Step 1 of 3. First corner. Click a corner or type X, Y,
   and Z." with Back, Cancel and Add area (disabled, "Place at least 2 points first.").
3. After a canvas click the prompt moves to "Step 2 of 3. Opposite corner." with a Width field and
   a coordinate entry field. The canvas shows the pointer's size and a width chip.
4. Escape cancels. Select returns, the area's grips appear, and a hint says "Drag a grip, or press
   Tab to edit with keys".
5. None of the drawing tools has a key, nor do the generic Draw and Select tool commands. Select's
   tooltip says Esc, which is the only keyboard path back to it.

Verdict: drawing is well guided and keyboard entry is offered at every step. During step 3 the
Fill legend chip in the 3D view jumped from the bottom-right corner to overlap Select at the top of
the floating palette (`view3d/View3dPane.java`, left open).

### Sam: review, plan, apply, receipt

1. ⌘4 opens Plan: "Open a saved plan or receipt from this recorded site" and View history.
2. History has Summary, Material and History tabs. Summary reads "397 writes, 140 clears, 72
   confirmations, 35 conflicts" with Show in preview and Show current findings.
3. The newest receipt shows Kind Apply and Plan `p-1c07e2d4`, then "Studio couldn't read this
   receipt." with Roll back… and Check… disabled. The receipt did read; what is missing is the
   request saved beside it. Fixed: the reason now says "The request saved with this receipt is
   missing, so its result can't be verified." The sample's receipt still has no request file.
4. ⌥1 opens Run with one finished run, "Fetch world snapshot, Finished · recorded", and its output
   with the executable, working folder and arguments. Its menu offers Copy command and Remove
   finished runs.
5. ⌘3 opens Review: "Nothing to review. Changes from the agent or a solve appear here."
6. Apply and Roll back have no key, as required. Their commands are shown in full
   (`ae --json apply {plan} --servers ~/.config/assembly/servers.json --server sandbox-1`). In the
   sample both refuse with "Reviewing a world change requires a local site.", so the confirmation
   was not reached. Searching "apply" in the palette lists "Review applying the destination plan…"
   (unavailable: "Open a comparison of two saved plans first."), so the palette's route to Apply is
   a review step, not the change itself.
7. A copy of the sample opened as a local site, with the pinned engine chosen, goes further but not
   to a confirmation. A banner reads "Studio couldn't load create.blocks." and "Studio couldn't
   load neotrains.roads.", the status bar shows 2 errors, and Plan says "Fix design errors before
   creating a plan." The palette still lists Apply plan… as available. Choosing it opens nothing;
   the status bar says "This plan records findings that prevent Apply." for a few seconds, with no
   plan named.
8. Roll back on the copy opens its form: "Choose the receipt and the server, then review the
   change.", "No servers file found." with Choose a servers file… and Add server…, an empty
   Receipt list and a disabled Review change. Under it: "Roll back is unavailable. Receipt request
   publication incomplete." Cancel closes it. No step showed the site, world, files or effective
   `ae` command, because both commands stop before the review.

Verdict: world changes are well guarded and stay a step away. The plan pane is still mostly empty
until history is opened, and the sample's receipt cannot show what a verified receipt looks like.
On a local copy the guard holds, but Apply refuses in a status message that disappears, and Roll
back's reason is in the engine's words rather than Sam's.

### Motion

Hover on the quiet Layout button eases in: the fill reaches about 45% at 34 ms, 80% at 49 ms and
full by about 90 ms, then fades out over a similar time on leave. The preview's mode underline
slides from 3D to Top over about 190 ms and widens to the new label as it goes, settling with no
overshoot. Collapsing or expanding the site pane, opening, expanding, restoring and closing the
drawer, and expanding and restoring the preview all glide their divider over about 180 ms and
settle within about 230 ms of the key press. The leaving pane slides out whole and the staying
pane reflows each frame, so the editor text and the drawer's log never snap. The preview is the
exception: while it grows or shrinks, the 3D view shows its last frame stretched to the new size
for a frame or two until the renderer catches up, visible in `preview-restore` at about 90 ms as
a horizontally squeezed scene. With Reduce motion on, the site pane, the mode underline and the
hover fill reach their end in the first frame. No flicker or layout shift
showed in any strip, except that the preview's layer icon is removed in the same frame the Top
view is chosen, before the underline starts to move.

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
13. Frame selection had no key. It is ⇧⌘F (Ctrl+Alt+Shift+F elsewhere).
14. Keyboard shortcuts… had no key. It is ⇧⌘K (Ctrl+Shift+K elsewhere).
15. The Inspector's size and start labels showed a tooltip that only repeated them and covered
    the Min fields.
16. A receipt without its saved request said "Studio couldn't read this receipt." under the kind
    and plan it had just read. It now names the missing request.
17. The Fill legend chip in the 3D view jumped onto the floating tool palette while an Earthworks
    area was being drawn. The key now lays out in the part of the canvas beside the palette.

Open, most valuable first:

1. No concept help. Add a short offline "How Studio works" page under Help that defines site,
   design file, element, plan, receipt, finding, world snapshot and block list in one screen
   each, and link the Plan and Review empty states to it. Size: medium.
2. The sample gives no feedback on edits. A typo in a block id produced no finding, while the
   findings filter reads "Live and saved". Either say in the drawer that the sample's findings
   are recorded, or check edits locally. Fixed for the notice: on the sample the findings drawer
   says "Findings in the sample are recorded. They do not change as you edit." Checking edits
   locally is still open. Size: medium.
3. One name per thing. Annotations or Notes, Plan or Plans, Editor or Source, Findings or All
   findings, Run or Runs, sample or demo. Recommended: Annotations, Plan, Editor, Findings, Run,
   sample. The rail's "Plans" became "Plan" in this pass. "Notes" stays on the rail for now
   because the longer word would widen it. The rest touches many strings and tests. Size: medium.
4. Give the desk's Plan pane the plan's facts (stages, cells, snapshot, age) so it is not an
   empty card with two sentences. Size: medium.
5. The sample's receipt has no request file, so the sample never shows a verifiable receipt or an
   enabled Roll back or Check. Add a request in the engine's shape to the demo. Not cheap: it
   needs the engine's request contract, and rule 2 forbids a fixture that guesses the shape.
6. Field help sits in the sidebar footer, far from the field under the pointer. Show it next to
   the hovered or focused field. Size: medium.
7. Fixed: Find searches as you type, from the caret. Return and Shift+Return still step.
8. Merge duplicates: the two plan history commands, the two layout save systems, and the two
   snapshot choosers. Each needs a decision on which survives, so none is cheap.
9. One numbering for panes across View and Go. Needs a decision: it changes shortcuts people
   already use.
10. Make the 3D canvas menu aware of the clicked element: Rename, Open in editor, the element's
    finding, and the extension tool that edits it. Size: medium.
11. Fixed: the receipt check is "Check receipt against world…" and the read after an operation
    is "Verify last operation". Action ids are unchanged.
12. Fixed: the two commands that open the "Undo changes" dialog are "Undo change…" and "Undo
    selected file…". They undo edits the agent already wrote. Still open: "Accept selected file"
    and "Accept change" beside the pane's "Keep file" are now "Keep selected file" and "Keep
    change", and typing "accept" in the palette still finds them.
13. The Inspector replaces the site tree in the sidebar, so a builder loses the tree while
    reading an element. Size: medium, a layout decision.
14. Fixed: the Inspector commands are under View, in an Inspector submenu.
15. Fixed: Explore lists what runs now first and folds the rest at the bottom, closed by
    default. On the sample the fold reads "Not available now (5)" because its entries give
    different reasons. Search still finds folded entries.
16. Surface the palette-only Earthworks tools (Landform line, Water body channel) as variants
    under their parent tool in the floating palette, and give the drawing tools keys. Size:
    medium, needs the extension API.
17. Fixed: Render, Profile and the agent transcript have right-click menus, and each opens from
    the keyboard with Shift+F10 or the Context Menu key.
18. An editable keymap. Size: large.
19. Reach Apply's confirmation in a walkthrough. A local copy of the sample stops earlier: its
    components do not load, so its plan has findings, and its receipt has no request. The walk
    needs a local fixture with a clean plan, a servers file in the walk home and a receipt with
    its request. Also a hands-on session with two or three real builders to test this review's
    guesses. Size: half a day each.
20. When Apply refuses a plan from the palette or a menu, the reason shows briefly in the status
    bar and names no plan. Show it where Apply was chosen, or keep it until dismissed, and say
    which plan. Closed, see the second pass.
21. Roll back's "Receipt request publication incomplete." is the engine's wording. Say what is
    missing and what to do, as the receipt pane now does. Closed, see the second pass.
22. Fit to site on the railway sample returns to the recorded camera, which is not fitted to the
    canvas or the tool palette, so at 1280x800 the platform runs off the right edge. Frame
    selection centers the same subject in the clear area. Fit to site should frame the site the
    same way when the sample has no fitted bounds. Closed, see the second pass.
23. The 3D canvas menu's header row, the element's name, is drawn in muted grey and reads as a
    disabled item. Closed, see the second pass.


## Second pass

Findings 19 to 23 are closed, along with the plural in "Width 1 blocks".

- 19: the walk repairs its own copy of the sample under the walk home (`LocalCopyRepair` writes the
  missing receipt request and a plan with no blocking findings) and reaches both confirmations. It
  captures them in the three themes and cancels. It never presses the confirming button.
- 20 and 21: a command hidden on the sample now gives its own reason when asked for, the Apply
  refusal names the plan it would use when none is open, and a receipt with no request file says so
  under the Receipt field with what to do next.
- 22: Fit to site fits a recorded sample's subject beside the tool palette.
- 23: a context menu's header is a title in primary text with a separator under it.

What the confirmations showed, ranked. None is fixed yet.

1. Apply's confirmation has three collapsed commands. Two are "Show command 1 of 2" and "2 of 2"
   and the third is a bare "Show command" (the read after Apply). Roll back has two bare "Show
   command" rows. Name each by what it runs, and consider opening the one that changes the world,
   since rule 1 wants the effective command one step away and it is, but only just. Fixed for
   the names: rows read "Show the dry run command", "Show the Apply command", "Show the Roll back
   command" and "Show the reads that follow". Which rows start open is unchanged and needs a
   decision.
2. The lead sentence uses the short id (plan p-400d5cd5, receipt r-1) and the row below uses the
   full one. Fixed: both use the full id the command takes.
3. Switching theme while the confirmation is open leaves the high contrast sheet wider and taller,
   with an empty band above the acknowledgement. A sheet opened in high contrast was not captured.
   Not a defect a user can reach: the sheet is modal, so the theme cannot change under it.
4. On the local copy, the two "Studio couldn't load" banners push the workspace down and the
   command palette opens over them. Only seen on the walkthrough's repaired copy of the sample.
   Not reproduced on a real site, so left as it is.
5. In Findings, the detail can keep describing one finding while the editor and preview show
   another after Next finding. Size: medium.
6. Fixed: after hiding and showing the site pane the editor is back at the width it had. It used
   to return 45 px narrower at 1440 wide (494 to 449 px), because the editor was fitted to the
   pair's width while the column was still gliding and was not fitted again when it landed. Still
   open: the Apply and Roll back sheets print the servers file and engine paths in full, wrapped
   over three lines. They are left exact because the sheet is where the command is checked, but a
   `~` form with the full path one step away would read better. Needs a decision: it trades
   exactness on the sheet where the command is checked.
7. Fixed: "Drawing tools will load after the design check finishes." stayed in the status bar
   after drawing had started.
8. Tooltips and menus that open over the thing they describe. Fixed: the Run row's menu opens
   under its row. Field help in the Inspector opens below its field and the site button's
   tooltip opens beside the button.

The step by step notes for every walkthrough image are in
`build/visual-review/walkthrough/notes.md` after a run.

What the last full capture showed, by eye, in the three themes. Items 2, 3 and 6 say what has
been fixed since. The rest is open.

1. Fixed: the site tree's file and element menus opened over the row they belong to, so the
   row's name was hidden while its menu was up. They open under the row.
2. Fixed: Settings opens as a rounded card with its own heading, and a capture attaches its
   temporary preferences, so Reduce motion is enabled there. Still open: on the dark theme the
   card's shadow was hard to see against the dark canvas. Fixed: the card has a `border-card`
   edge and a stronger shadow on Dark only.
3. Fixed: the neotrains sample draws the ground grid on the empty canvas around its terrain.
   Its home camera now aims between the design and the tower and stands far enough back to show
   the tower and the meadow it stands on whole. Still open: the scene is smaller for it, and in
   a pane narrower than about three quarters of its height the meadow's east edge can still be
   cut, because the fit that backs the camera away measures the design only. Size: medium.
4. With the tool palette open and a framed element, the road finding's bar runs under the palette.
   The bar is the finding's marker in the scene, not a label, so it cannot be laid out beside the
   palette. Keeping it clear means framing with the palette's width as an inset. Not cheap: it
   changes what Frame selection shows whenever the palette is open. Size: medium, needs a decision.
5. Fixed: in Top and Side the size label keeps clear of the selection frame, its handles and
   the name tag.
6. Fixed: the Trust sheet shows the site's path on one line, from `~` when it is under the home
   folder and elided in the middle when it is long, with the full path in the tooltip. The Run
   pane shortens the executable and working directory the same way and still copies the exact
   command. Still open: selecting text in the Run pane's command copies the shortened form. The
   capture's sample run still shows a full path, because the capture's home folder is a scratch
   folder that the sample site is not under. Fixed for the selection: copying selected text
   gives the exact command. The capture's full path is a property of the capture, not of Studio.
7. Fixed: the camera hint is not drawn while a canvas menu is open.
8. Fixed in the view, see the last section: the selected deck is filled faintly. Background: in
   the neotrains sample the selected deck was an outline with nothing inside. The sample
   records a world snapshot and a plan with no rendered cells (its Findings list says "No cells to
   render"), so there is no design mesh to draw. Drawing one means recording new sample data, not
   a change to the view. Size: medium.
9. Frame selection on the deck leaves the tower cut at the top of the pane. This is what framing
   a selection does, and Home brings the whole scene back. Not a defect, noted because it
   surprised in the walkthrough.
10. The Apply and Roll back sheets grew an empty band in high contrast only because the
    walkthrough switched theme under an open sheet. The sheet is modal, so a user cannot do that.
    The Trust sheet opened in high contrast (`hc/trust-1440x900.png`) has no band. An Apply or Roll
    back sheet opened in high contrast has not been captured.
11. Fixed: at 1280 wide with the Agent or the Inspector in the sidebar the editor was about 460 px
    and line 3 of `east.ae` ended at "-32" under a horizontal scrollbar. The pair was too narrow
    for the preferred editor and the roomy preview floor, and the preview won. Now the preview
    takes its compact floor there and the editor keeps 496 px.
12. Fixed: at 1728 and 1920 wide the Site pane narrowed to 240 px, so the tree's size notes ran
    into the names and some were dropped. The pane keeps 264 px at every width, and a size note
    needs clear space after the name or is left out.
13. Fixed: Render with no renders showed two empty pickers and a disabled Actual size. They are
    hidden until the plan has a render.
14. Fixed: a tile's water could be missing from the 3D view until the camera next moved. A draw
    sorts a few water tiles per frame and leaves the rest out, and nothing asked for the frame
    that would add them. An earlier capture of the railway sample at 1728 wide showed a pale slab
    in the sea that later captures did not, which fits this, though that capture was never
    reproduced. The view now asks for another frame until no water is waiting.
15. Fixed: the ground grid was twice as heavy on a display of scale 1, where its one-pixel line
    is a whole screen pixel. It is drawn with half the ink there.
16. Open: where the camera pulls back far enough to bring the south edge of the railway sample's
    captured terrain into view (`workspace-1728x1117.png`, `extension-tools-1280x800.png`), the
    cut face of the terrain shows as a flat gray wedge and the water changes tone along a straight
    line. Both are steady from run to run. Investigated, not confirmed: the wedge is most likely
    the south cut face of the captured volume seen from far off, and the line the edge between
    tiles drawn whole and tiles drawn as a skin (`TilePlan.wanted`, `MeshBuilder.skinQuads`).
    Changing either is a choice about how a snapshot's edge should look. Size: medium.

## What the last walkthrough added

The four walks and the motion strips were run again and every image was opened. Nothing fixed had
come back. These were seen and had not been listed. The first four are fixed, along with three
small items from the lists above.

1. Fixed: the Keyboard shortcuts dialog cut its table mid-row and showed a lighter band down its
   right edge. The find field, the gap and the header came out of a budget meant for rows. The
   table now shows a whole number of rows and its scroll bar sits on the table's surface.
2. Fixed: the editor tab menu, the site tree's file and element menus and the Run row's menu
   opened over the tab or row they belong to. They open under it, at the pointer's x, and above it
   when there is no room below.
3. Fixed: "Drawing tools will load after the design check finishes." stayed in the status bar
   after the tools loaded and a drawing started. It is cleared when the tools load and when a
   drawing starts, and only if the bar still shows it.
4. Fixed: the railway sample's selected deck was an empty outline. A selected element whose
   declared box has no drawn cells is now filled faintly. The sample still has no rendered cells
   for the deck, so this shows the declared box, not blocks.
5. Not a defect, recorded because it was first written up as one: Toggle comment is enabled in
   the sample's editor menu beside disabled entries. The sample's files are editable (edits are
   temporary), and the disabled entries are the ones that need an engine. What misleads is the
   Inspector's "Read-only demo settings" beside an editable editor. That belongs with the open
   item on one name per thing.
6. Not a defect: the tool palette is dimmed while an Earthworks site loads. Each dimmed tool
   already gives the reason in its tooltip and accessible description.

Open, most valuable first:

1. After Frame selection on a thin element (the yard fence), returning to 3D shows one bar on an
   empty canvas with nothing to orient by. Framing should keep some surroundings in view. It
   changes what every framed element looks like, so it is a design decision to take with the
   captures in hand, not a cheap fix. The code change itself is small.
2. Fixed: in the drawing guide Esc sits beside Cancel, Enter beside the confirming button, and
   "Place at least 2 points first." stays on one line at the preview's usual width.
3. Fixed: the Fill key stays in the lower right corner for the whole drawing session and rises
   with the guide strip.
4. Escape while drawing leaves the existing area selected with grips, which was not asked for.
   Whether Escape should also clear a selection that was there before the tool started is a
   behavior decision, not a cheap fix. The code change itself is small.
5. At 1280 wide two markers overlap the deck's outline in the railway sample. They are the
   sample's annotation pins, not part of the deck, and are drawn at a fixed screen size. Scaling
   pins touches the GL pass, the hit test, the highlight ring and the popover anchor, and needs
   a rule for which pins shrink. Not cheap. Size: medium, needs a decision.
6. Fixed: menus and the shortcuts dialog spell Page Up, Page Down, Home and End. The macOS
   screen menu bar draws its own glyphs and may still show them.
7. Fixed: the Mouse and trackpad controls dialog shows every row whole.

## Seen in the final capture review

Opening the last capture set and walkthrough turned up four things that are not fixed. Ranked by
how much they show.

1. In high contrast the Apply confirmation is taller than a 1440x900 window and leaves an empty band
   between "Read the world again" and the acknowledgement
   (`walkthrough/sam-local/05-world-apply-confirmation-hc.png`). Dark and light fit. The sheet
   should take its height from its content in every theme and scroll its facts when the window is
   short. Size: small.
2. The tooltip on an element's name in the Inspector opens over the Min row and has no edge on
   Dark, so it reads as broken layout (`walkthrough/mina/06-field-help.png`). It should open
   beside the pane or above the name, and tooltips need the card edge that sheets got. Size: small.
3. In Side view a one block high element has its name tag, its finding code and its outline drawn
   on top of each other (`view-side-1440x900.png`, all themes). The finding code should move
   outside the outline when the element is thinner than the label. Size: small.
4. In Top view the recorded terrain tile is drawn soft, scaled up from its samples, next to crisp
   cell hatching (`view-top-1440x900.png`). Nearest-neighbour scaling would match the blocks.
   Size: small.
