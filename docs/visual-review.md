# Visual review

Two Gradle tasks draw the shipped workspace, with its real 3D view, in known states and write a PNG
of each. Use them before and after any change a person could see.

```sh
./gradlew baselineScreenshots   # before the change, to build/screenshots-baseline
./gradlew screenshots           # after it, to build/screenshots
```

Images go to `<folder>/<theme>/<scenario>-<width>x<height>.png`. Git ignores both folders.

For a full review, capture all three themes:

```sh
./gradlew screenshots -Ptheme=dark,light,hc
```

## Comparison folders

| Folder | What it holds |
|---|---|
| `build/screenshots` | The latest `screenshots` run |
| `build/screenshots-baseline` | The latest `baselineScreenshots` run |
| `build/screenshots-flat` | The look before the pass that drew regions as cards, kept from an earlier run in the same layout. No task writes it |
| `build/visual-review/` | Sheets put together by hand for a review, such as `before-after.png` and `directions.png`. No task writes it |

All four are under `build/`, which Git ignores. Do not run `clean` while you still need one of them.

## Narrow a run

| Option | Effect |
|---|---|
| `-PlistScenarios=true` | Prints every scenario and what it shows, then stops |
| `-Pscenario=selected,findings` | Captures only these scenarios |
| `-Psize=1280x800,1440x900` | Replaces each scenario's own sizes |
| `-Ptheme=dark,light,hc` | Chooses themes. The default is dark and light |
| `-Pscale=2` | Draws at a display scale and adds `@2.0x` to the file name |

A full run in all three themes takes under a minute. It needs a desktop session, because popups and
dialogs are windows. To keep them off your screen, run the same task in the hidden test machine, such
as `tools/window-tests/run.py screenshots -Pscenario=selected -Psize=1440x900`. The machine has no
graphics hardware, so an image with the 3D view takes about 12 seconds there and a full run most of an
hour, and one can time out: name the scenarios you need, and use your own screen for a full set. The
images are then in `build/window-tests/build/`, so compare them only with a baseline captured there
too.

## What a run does

- Each capture opens a new window with its own preferences in a temporary home folder. It never
  reads your sites, layouts or settings. Local sites are written to that folder.
- It waits for the site, the 3D frame, the terrain images of a Top or Side view and the state
  the scenario asks for. It does not sleep for a guessed time. A 3D frame that still has water
  waiting for its first sort counts as out of date, so a capture never shows a bare seabed where
  the next frame draws water.
- A capture fails when its state never arrives, when the 3D view is blank or its frame is out of
  date, or when any thread throws. The old image is deleted first, so it cannot pass for a new one.
- The 3D view is drawn at the scale of the main display, so a set captured on a display of
  scale 1 and one captured at scale 2 differ along every block edge and grid line. Compare sets
  pixel for pixel only when both came from the same display, and by eye otherwise.
- The run finishes the other captures, names each failure and exits with 1.

## Review a change

1. Run `baselineScreenshots` on the code as it was. If you have already changed it, use a second
   checkout of the earlier commit.
2. Make the change, then run `screenshots` with the scenarios it touches.
3. Open the images at full size. A contact sheet is good for finding an odd one, but hides clipped
   text, uneven edges and weak contrast.
4. Compare each image with its baseline and with the last attempt.
5. Correct what is wrong and capture again.
6. Finish with every scenario in all three themes, and look at 1280x800 and 1920x1080 as well as
   the size you worked at.

Look for clipped or shortened labels, edges that nearly line up, two marks that mean the same
thing, one mark that means two things, a control row that could join another, and space the 3D view
could use. Say which images you opened. A run that exits with 0 shows that the images exist, not
that they look right.

## What the images should show

`docs/design-system.md` defines the look. In a review, hold each image against these points, and
against `build/screenshots-flat` to see what the card layout changed.

- Three regions as rounded cards on the base: the task pane, the work card, the pinned pane. One
  `pane-gap` between them and between a card and the window's edge. No other gap, and no band of
  base color that a region could use.
- The top bar's left end holds the site's name, its state capsules, then Back and Forward. The
  right end holds the next steps, the command palette and Settings.
- Inside the work card, source, preview and drawer meet at hairlines, not gaps.
- The editor shows a whole box line at every size, with or without a task pane. At 1280 wide with
  the Inspector or the Agent open, line 3 of `east.ae` ends at `}` and has no horizontal scrollbar.
  The preview gives up width before the editor does.
- In the site tree an element's size note stands clear of its name or is left out. It never touches
  the name. The Site pane is the same width at 1440, 1728 and 1920.
- The 3D view has smooth edges, a ground grid that fades with distance, a backdrop that is lighter
  toward the horizon, one quiet size label, and its tools floating over the canvas. Water covers
  the terrain under it in every tile.
- A menu has a title when it belongs to a thing (an element, a tab, a run), and its commands are in
  groups with separators.
- An empty state has only controls that can act. Render with no renders shows the plan's id and
  the Render button, and no pickers.
- Dark and Light separate regions by fill. High contrast draws each card's outline and a yellow
  focus ring.

## Scenarios

`CaptureScenarios` defines these, and `-PlistScenarios=true` prints them with what each shows.

| Scenario | Shows |
|---|---|
| `workspace` | The window as a site first opens |
| `selected` | One element selected in the source, the site tree and the 3D view |
| `source` | Source filling the work area |
| `no-sidebar` | The task sidebar closed, leaving source and preview |
| `extension-tools` | An extension's drawing tools beside the 3D view, with one in use |
| `extension-tools-short` | The same tools when Findings leaves the 3D view short |
| `palette-fit` | The site after Fit to site, framed in the room beside the drawing tools |
| `palette-frame` | The selected element after Frame selection, framed beside the drawing tools |
| `agent` | A finished agent conversation |
| `agent-working` | An agent partway through a step |
| `agent-asking` | An agent waiting for permission to run a command |
| `notes` | Notes placed in the world |
| `review` | Review with no proposal waiting |
| `review-proposed-protection` | A solve's proposed protection in Review, as text in the pane and as a box in 3D |
| `survey-draw` | A survey's box being drawn, with two of its sides set and the third being typed |
| `survey-running` | A survey that has started, on a stand-in for `ae` that never says it ended |
| `survey-stopped` | A survey that stopped, with a place from its notice outlined in 3D |
| `survey-stopped-runs` | The same survey's report in Runs, with a one-cell place outlined |
| `module-question` | An extension module's question while it can't be confirmed |
| `module-question-ready` | The same question once it can be |
| `survey-review` | What a survey proposes, in Review and as a box in 3D |
| `plans` | The plan and what it would change |
| `plan-changes` | The first change of the open plan, in the 3D view |
| `plan-history` | What was applied to the world |
| `explore` | Tools and extensions |
| `inspector` | The selected element's fields |
| `findings` | The findings drawer below the work |
| `run` | Recorded command output |
| `view-top` | The Top view at the platform's layer |
| `view-side` | The Side view through the platform |
| `view-profile` | Ground, road and tunnel heights |
| `view-render` | Rendered images of a plan |
| `view-expanded` | The 3D view filling the work area |
| `view-hover` | The pointer over the platform |
| `overlay-3d` | An extension's dashed line, label, box outline and marker in 3D, with its layers in the key |
| `overlay-top` | The same geometry where it crosses a layer in Top |
| `overlay-side` | The same geometry where it crosses a section in Side |
| `station-pick` | A tool that asks for a road and two stations, just started |
| `station-span` | From set and the span to the pointer marked on a curved walk, in 3D |
| `station-span-top` | The same span in Top |
| `station-range-dialog` | The range dialog of the same tool, the path that types the numbers |
| `overlay-layer-off` | One layer switched off, its row still in the key |
| `overlay-layers-menu` | The layer switches as `view.overlay-layers` opens them |
| `overlay-items` | The picker that reaches a pickable overlay item from the keyboard |
| `profile-panel` | An extension's profile docked below the 3D view |
| `profile-picked` | A support picked from the keyboard, framed in 3D and marked on the profile |
| `profile-hover` | The pointer over the profile, with its station and height |
| `profile-picker` | The picker that reaches a profile marker from the keyboard |
| `profile-mode` | The same profile as the preview's view |
| `kit-26-paints` | A kit with 26 roles, its grid holding one of each |
| `kit-preview` | A bay with block textures, its parapets joined along it |
| `kit-preview-written` | The same bay from an engine that can't say how blocks connect |
| `kit-preview-old-list` | The same bay with a block list that lacks the wall, which the note names |
| `kit-new-letter` | A role with no letter in use, with the letter a save adds |
| `kit-braces` | Braces below the roles, one of them in use |
| `kit-no-letter-left` | A paint the legend has no letter left for, and why |
| `kit-changed-on-disk` | Unsaved painting on a kit whose file another program has written since |
| `kit-unreadable` | Unsaved painting on a kit whose file can't be read, its grid kept |
| `kit-deleted` | A kit whose file has been deleted, its grid kept |
| `kit-save-all-refused` | Save all with two painted kits and no engine, both named in the status bar |
| `kit-new` | New kit, refusing a name a kit already has |
| `kit-empty` | A kit with no section yet, offering its first |
| `kit-empty-unsaved` | A kit with a role and no section, not yet saved |
| `kit-section-new` | New section on a kit's grid |
| `kit-section-duplicate` | Duplicate section, which asks for the copy's name and size |
| `kit-section-duplicate-smaller` | Duplicate section at a smaller size, saying how many painted cells it leaves out |
| `kit-section-rename` | Rename section, with the element that names it |
| `kit-section-delete` | Delete section, warning of the element that names it |
| `kit-section-menu` | The section list's menu |
| `kit-role-add` | Add role, with its block picked from a block list |
| `kit-setting-default` | An unset kit setting, with the default it will take |
| `kit-setting` | A kit setting that names a kit of the site |
| `kit-setting-finding` | A kit setting whose kit another program has left with a finding |
| `kit-setting-missing` | A kit setting whose file has been deleted |
| `kit-setting-typed-kind` | A kit setting with a typed file that is no kit, which is not written |
| `kit-setting-typed-missing` | A kit setting with a typed path where there is no file, which is not written |
| `kit-setting-list` | The list of kits a kit setting can name, the site's and a locked library's |
| `kit-library` | A locked library's kit, which opens read-only and says why |
| `kit-setting-used` | A kit opened from the setting that names it, its title saying how many elements use it |
| `palette` | The command palette |
| `settings` | Settings |
| `site-menu` | The context menu of a design file |
| `element-menu` | The context menu of an element |
| `tab-menu` | The context menu of an editor tab |
| `layout-menu` | The layout menu |
| `canvas-menu` | The 3D view's menu on an element, led by the element's name |
| `canvas-menu-empty` | The 3D view's menu on empty space, with the view's commands alone |
| `pavilion` | The sample as Welcome opens it |
| `pavilion-selected` | The sample's roof ridge selected |
| `solve-preview` | What a solve of everything out of date will run, before it runs |
| `solve-preview-no-solver` | The same with an element that no solver works on |
| `solve-preview-cycle` | The same with elements that wait for one another |
| `solve-preview-older-engine` | The same on an engine that cannot list the solve order |
| `solve-preview-one` | What the solve of one element will run, before it runs |
| `solve-preview-errors` | The same for a design with errors that keep the engine from binding it |
| `solve-preview-long-name` | The same with an element name too long for its line |
| `empty-site` | A new site with no design and no engine |
| `deep-site` | Long names and deep folders |
| `trust` | The question a new site asks before its engine runs |
| `welcome` | The window shown with no site open |

The `overlay-`, `profile-`, `station-`, `kit-setting`, `survey-` and `review-proposed-` scenarios open a copy of the test extension's site on the pinned
Engine runtime, so they are listed only when `AE_TEST_RUNTIME` names that runtime's directory, as `AGENTS.md`
describes. Without it a run leaves them out and still exits with 0, so set it when a change touches
what extensions draw.

## Add a scenario

Add one to `CaptureScenarios` in `src/test/java/org/assemblyengine/studio/capture` when a surface
gains a state worth comparing. Give it a name, a sentence saying what the image shows, a kind of
site, its sizes and the steps that reach the state. Drive the app through action ids with
`stage.run`, and use `stage.await` for anything that finishes later.

## What it does not cover

- Dragging a shape. Recorded sites are read-only and a local site needs an Engine runtime, so no
  scenario drags a grip. `HandleLayerTest` covers how grips are drawn.
- The panel shown while a site opens. The app's `ScreenshotTest` covers it.
- The macOS title bar, which the capture removes so that sizes are exact.
- Motion. Captures never turn it on, so each image is the end state of a change.
- A change of display scale. The 3D view is drawn at the scale of the main display, so a set
  captured at 1x differs from one captured at 2x along every block edge and grid line. After the
  display changes, a pixel comparison with an older set says nothing. Open the whole set again.

## Walk a task and see motion

Captures show states. The walkthrough shows tasks: it drives the running workspace through each
persona's steps with action ids and synthetic keys, and writes one image per step.

```sh
./gradlew walkthrough -Pwalk=mina,tomas,priya,sam,motion
```

| Output | What it holds |
|---|---|
| `build/visual-review/walkthrough/<persona>/NN-step.png` | The window after each step, at 1440x900 |
| `build/visual-review/walkthrough/<persona>/steps.txt` | Each step with `ok` or what failed |
| `build/visual-review/motion/<change>/` | Frames of one animated change, such as `pane-collapse` or `mode-tab`. A `reduced-` folder holds the same change with Reduce motion on, which should show the end state in its first frame |

The walk uses its own home folder under `build/tmp/walkthrough-home`. The `sam` walk copies the
railway sample there. With `AE_TEST_RUNTIME` set, it runs the local Engine to convert and inspect
the copy and to serve Studio. It adds a current plan, opens the Apply and Roll back confirmations,
cancels each and checks that the world files are unchanged. It sends no command to a server.
Without the runtime the walk records how far the local site gets.

The walkthrough runs with motion on. Captures and tests run with it off, so a glide that changes
where things land shows up in the walkthrough and nowhere else. Open the step after a pane hides
or shows when you change a splitter.

The Earthworks walk (`priya`) needs `AE_EARTHWORKS_FIXTURE` and `AE_EARTHWORKS_RUNTIME`, as the
display run does.

## Related documents

- [Design system](design-system.md): the tokens, surfaces and components a capture shows.
- [UX review by persona](ux-review.md): a review of task flows that read its screens from these
  captures.
