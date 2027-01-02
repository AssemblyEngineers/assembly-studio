# Design system

Studio's look comes from three places: values in
[`tokens.json`](../app/src/main/resources/org/assemblyengine/studio/theme/tokens.json), the FlatLaf
defaults that `StudioTheme` builds from them, and the components in `studio/ui` and `studio/ui/kit`.
Each token carries a usage note. This page covers the decisions that a single note cannot.

## Principles

1. The design leads. The 3D view and the source get the space, and everything else makes room.
2. Source and space are two views of one thing. Selecting an element marks it in both.
3. One mark has one meaning. If two states look alike, one of them is wrong.
4. Each pane has one header row. Commands for a pane sit in its header, and its state sits on the
   canvas or in its footer.
5. Regions are cards on the base, and panes inside a region meet at a hairline. Tools and notes
   over the canvas float without a shadow. Only popups cast one.
6. A command that cannot run says why. A command with no use in this site is left out.

## Color

| Meaning | Token | Where |
|---|---|---|
| Selected element | `cad-selection` | Site tree icon, bar beside the source lines, 3D outline and the dot on its size label, Inspector swatch |
| Element under the pointer | `cad-hover` | 3D outline and the dot on its size label |
| Several shapes in one element | `cad-role-1` to `cad-role-6` | Outline and matching Inspector swatch, only when there are two or more |
| Open tab in a pane, chosen view | `accent` | 2 px underline (`stroke-selection`) |
| Open file | `surface-selected`, `surface-hover` under the pointer | Capsule behind the file tab, no underline |
| Caret's line | `editor-current-line`, with the caret's line number in `text-primary` | Editor. Other line numbers are `editor-line-number` |
| Open pane in the rail, toggled button on the base | `surface-selected-base` with an `accent-text` icon | Rail and top bar |
| Toggled button in a pane | `surface-selected` with an `accent-text` icon | Pane headers |
| Selected row | `surface-selected`, or `surface-selected-focus` when the list has focus | Trees, lists |
| Hovered, pressed | `surface-hover`, `surface-pressed` | Rows and quiet buttons |
| Keyboard focus | `focus-ring` | 2 px ring, never a fill |
| Next step | `accent-fill` | At most one filled button in a pane |
| Severity | `danger-*`, `warning-*`, `success-*` | Always with an icon or a word |

Magenta belongs to the selected element and blue to the interface. Do not use either for the other.
`ShapeStroke.ink` chooses between the selection color and the shape colors, so ask it rather than
naming a role.

A kit is made and given its sections and roles from Studio. Each of those commands asks in a
`compact` dialog and makes one step of the kit's text, which Undo takes back. A dialog about a
section or a role names its kit in the heading. New section and Add role also sit at the end of the
grid's Sections and Paints headings as quiet buttons with a plus. Those buttons, like the ones on a
kit's empty page, act on the kit of their own pane wherever the keys are, and a blocked one gives
that kit's reason. The section list's menu, F2 and Delete reach Duplicate, Rename and Delete.
Duplicate section asks for the copy's name, width and height, and says in `warning-text` how many
painted cells a smaller size leaves out before the copy is made. A kit with no section shows the
empty state in place of the grid, with New section and Add role. Its actions are secondary buttons,
since the toolbar offers no next step for a kit, and Save kit joins the header while there is
something to save. Delete section is the one destructive dialog, so Cancel is its default. Both it
and Rename section list the elements whose design files name the section before their button works,
and say that Studio doesn't look in locked libraries and what it can't see from the text.

A kit of a locked library opens read-only, and a line under its file says why. Copy kit ends that
line as a link of the line's height, so it takes no row from the grid and no width from the header,
and it opens New kit with this kit chosen to copy. A locked kit with no section says why in the
empty state and has Copy kit among its secondary actions. Either gives New kit's reason when that
can't run.

The grid of a `.aekit` kit paints with `kit-paint-1` to `kit-paint-26`, one for each letter a legend
can give. A paint takes the color of its place in the file, roles first and then braces, so a file
looks the same in every session with nothing stored, and a role added in the middle moves the colors
after it. The first six are the shape colors, so a small kit looks as shapes do. The other twenty
were placed by a search that moves them apart from each other, from those six, from the empty cell
and from the pane, and `KitColorsTest` states how far apart they are. A paint color is a key to a
cell and nothing else, which is why some are close to magenta or blue.

Color never stands alone there. Each cell and each palette swatch shows the paint's legend letter,
in `kit-paint-letter-dark` or `kit-paint-letter-light`, whichever contrasts more. A role's swatch is
a square and a brace's a disc. A paint with no letter says in words which one a save adds, or that
there is none left for it. The corner of the cell on the path is filled, and the column beside the
grid gives its column and row and the length of the bay.

Beside the grid, one bay of the section is drawn in 3D with the kit's blocks, on the canvas color.
A drag orbits it, and so do the `kit.orbit-` actions, whose keys (Shift with I, J, K and L) work
only while the preview has focus, ringed in `focus-ring`. The actions are off while no preview is on
screen. It stands as a path running east would
have it, the section across and the bay running away, with the renderer's ground grid and fog. The
textures are the 3D view's, so a site with no world snapshot shows its cells as cubes in their paint
colors. A block with no model is such a cube too. A computer that can't draw 3D keeps a flat drawing
in the fill colors, seen from above and to one side, with the grid's cursor outlined on it.

The note under the preview, in `ui-small` and `text-muted`, says only what differs from the blocks as
the engine would place them: no textures, a block with no model, a block the block list doesn't have,
why the engine hasn't connected them, or how much of a long bay is drawn. The engine may be unable to
say, not ready, still checking, or without a world snapshot, block list or checked design. The note
says whether the blocks on screen are as written or as last connected.

A block the block list doesn't have is drawn as written. That is no error of the kit, since the list
may be older than it. When every one of those blocks also has no model, one line names them and says
they show their paint colors. A line that names blocks names at most three, or two and how many more.

The engine connects blocks with the list of its last checked compile, which a finding keeps in place
after another list is chosen, so the note judges by the answer. A block the answer left without a
property the chosen list gives it was unknown to that compile, and a line of its own says the site
was last checked with another block list. A block the chosen list lacks but the answer gave more
properties than the kit writes is not named.

The note takes at most half of the preview's height. A longer one is cut after a whole word, and its
last line in view ends in an ellipsis, also where a sentence ends there. Its tooltip and accessible
name keep all of it.

A palette row there is one line: the name, then the block in `code-small` and `text-muted`, cut off
with an ellipsis, then the digit. The row leaves out the `minecraft:` namespace, and its tooltip and
accessible description keep the whole id. Only a paint with something to say of its letter takes a
second line, and the swatch is `icon-md`, so that five paints stay in view in a low dock.

## Type

The interface uses the system face, and `ui-body` is the default. Titles use a real medium face where
the system has one (`UiFaces`), because a synthesized bold is too heavy at 13 px. Use JetBrains Mono
for source, element and file names, coordinates, hashes and commands. Do not use it for sentences.

Hierarchy comes from weight and from `text-primary`, `text-secondary` and `text-muted`, before size.
`ui-display` is for Welcome only.

## Spacing and size

Spacing steps are 2, 4, 6, 8, 12, 16, 24 and 32 px. A pane insets its content by `space-12`, and its
title, text and commands share that left edge.

- `pane-gap` (6 px) is the strip of `surface-base` between regions and at the window's right
  edge. `pane-line` (1 px) is the hairline between panes of one region. `pane-grab` (8 px) is the
  area that takes the drag, centred on the divider. `Splitter` lays it over the panes' edges, so
  layout counts only the gap or the hairline. A plain `JSplitPane` has no such overlay, so its
  divider is `pane-grab` wide.
- `radius-pane` (10 px) rounds the pane cards and the canvas's tool palette. `radius-group` (8 px)
  rounds an Inspector group and the state fills of its rows.
- `toolbar-height` is 40 px and `header-height` is 32 px. Neighboring headers line up.
- Read sizes with `StudioTheme.px`. FlatLaf applies the display scale.

## Components

| Need | Use |
|---|---|
| Icon command in the rail or toolbar | `Buttons` workspace button, with an accessible name |
| A region of the workspace | `PaneCard`, or `Splitter.card()` for a split that is a whole region |
| Resizable panes | `Splitter` between regions, `Splitter.region` between panes of one region |
| A piece of site state beside the site's name | `TitleCapsule` |
| Wrapped text | `Prose` |
| 3D, Top, Side and Render | `ModeBar`, which also holds the view's commands |
| Extension tools for the canvas | The tool palette, which floats over the canvas's leading edge. It is filled from the extension's toolbar group, names each tool when the canvas is wide enough and hides when Select is the only tool, and over the profile chart, which has nothing to draw on |
| A group of Inspector settings | `InspectorGroup`, with `QuietFields` on its value fields |
| Right-click menu of a row | `ContextMenus.build`, with `ContextMenus.installKeys` for Shift+F10 and the Context Menu key. Show it with `RowMenuPlacement.show`, which keeps the pointer's x and opens the menu under the row or tab (above it when there is no room below), so the row stays readable |
| A tooltip that must not cover its own control | `AnchorPlacement.tipOn(component, BELOW or BESIDE)`. Inspector field help opens below its field and the site button's name opens beside it, each flipped when there is no room |
| Entries that cannot run yet, in a list of tools | One fold at the end of the list, closed by default, labelled by the shared reason and a count (`ExploreFold`). Ready entries come first, each entry keeps its own reason when the fold is open, and a search ignores the fold |
| A key that belongs to a button, in a guide strip | A caption label right after the button (Esc after Cancel, Enter after the confirming button), not a column of key names on its own |
| What a solve will run, before it runs | The solve preview: an in-window surface over the workspace, `surface-raised` with a `border-subtle` edge, holding the elements in the engine's order, an unfolded `CommandBlock`, Cancel and Solve. What the engine would refuse shows under the elements it is about or in their place, and blocks Solve. A design the engine could not bind shows its errors in their place and blocks Solve too, and so does a world snapshot or block list the engine says it cannot use. A design check that was stopped is said in their place and blocks nothing. A line too long for the card shortens an element's name, or the folders of a finding's file, and keeps the whole in a tooltip. It is not a dialog, since a solve changes nothing in the site until it is accepted |
| A question a module asks the builder | `StudioContext.ask`: the `compact` dialog with the module's fields, one button with its word and Cancel, on a card of its own that leaves the rest of Studio usable. Enter confirms and Escape cancels, from a field too. While a field shows an invalid message or the module refuses, the button is blocked and that message or sentence shows under the row. The labels of its form rows share a width |
| A one-line name or other text | `TextField` from the kit, which commits on Enter and on leaving it |
| A place a survey stopped | `StopRows`, in the survey's notice and over its report in Runs: Show for each place, with why beside it. The 3D view frames the place and outlines its cells in `cad-conflict` until another stop is shown, a survey starts, Escape is pressed in the view or the survey's notice is closed. An outline shown from Runs also goes when its run is no longer selected or Runs is closed |
| Where the preview came from | `ProvenanceNote` |
| A local path the reader checks but does not edit | `PathText` with `DisplayPath.of`: one line from `~` under the home folder, elided in the middle when long, with the full path in the tooltip and on copy |
| Vertical groups that hide parts | `Ui.stack`, which leaves no gap for a hidden child |
| Empty or blocked pane | `EmptyState`: title, one sentence and the next action |

Every control needs resting, hovered, pressed, focused and disabled states, and a selected one where
it applies. Icons are 16 px SVGs in `icons/` with one stroke weight, tinted from tokens. Give an icon
button a tooltip with its shortcut. Do not put a card inside a card, or an accent bar on a rounded box.
An Inspector group is a fill inside its pane card, with no visible edge outside high contrast.

## Workspace shell

The window is `surface-base` with three regions on it, each a rounded card on `surface-panel`: the
task pane on the left, the work card in the middle and the pinned pane on the right. The rail and
the top bar sit on the base. `pane-gap` separates the regions. Inside the work card, source,
preview and drawer meet at `pane-line` hairlines, since panes of one region belong together.

`PaneCard` keeps its children square and paints the base over its own corners after them, so the
curve stays smooth. `pane-outline` is clear in Dark and Light, where the card already differs from
the base, and draws the edge in high contrast, where both are black. A divider shows no line at
rest between regions, and a hairline inside one is `border-subtle`. Under the pointer any divider
draws a `border-control` line, and `accent` while it is dragged. A double click restores its default
place.

The top bar reads as the window's title. The site's name is a quiet button in `ui-title` and
`text-primary`, and `TitleCapsule` holds the state beside it: the world snapshot chip, a Sample
capsule when the site is the recorded demo, then Back and Forward, then the Solve capsule. A capsule
is fully rounded, filled with `surface-panel` and edged with `border-subtle` (`border-control` in
high contrast). The next steps sit at the right end, followed by the command palette and Settings.

While nothing is selected, Solve offers the one element that needs a solve, or Solve everything out
of date for several, and otherwise the last solve. A disabled Solve writes why beside its capsule in
`text-secondary`, no wider than `toolbar-reason-max-width`. On a narrow window those words are what
gives way.

## Editor and preview

The open file is a filled capsule `control-height-compact` tall with `radius-md` corners, and the
other tabs stay on the bare row. High contrast adds a `border-strong` outline. A tab's close mark
keeps its room on every tab and shows only on the open file and the tab under the pointer. The
breadcrumb above the source draws the part the caret is in, the element or else the file's name, in
`text-primary` and the rest in `text-muted`. The scroll bars are `editor-scrollbar-width` wide, a
pill thumb on a track the color of the source.

The source and the preview share the work card. A fresh split gives the source
`layout-editor-preferred-width`, enough for a box line, or 40% of the pair when that is more. When
the pair is too narrow for that and `dock-preview-min-width`, the preview drops to
`layout-preview-compact-min-width` and the source keeps its width. The Site pane is
`layout-site-width` at every window width, so the tree's size notes do not come and go as the
window grows. A size note keeps `space-8` clear of the element's name or is left out.

A mode with nothing to show offers only what can act. Render hides its View and Image pickers and
the Actual size button until the plan has a render.

Everything that floats over the canvas is one family: `surface-raised` with a `border-subtle` edge.

- The tool palette sits at the leading edge with `radius-pane` corners. Notices and hints keep clear
  of it, and the scene keeps the whole canvas under it.
- An element's size label is a neutral pill: its name in `text-primary`, its measurement in
  `text-secondary`, led by a dot of `cad-selection` or `cad-hover` when it is selected or under the
  pointer.
- A selected element whose declared box has no drawn cells is filled faintly in `cad-selection`,
  top 0.22 and sides 0.16, under its outline, so it reads as an object and not a wire. Only the
  faces turned to the camera are drawn. An element with drawn cells gets no fill.
- The grip hint and the camera hint are pills at the bottom of the canvas. At most one shows. A hint
  stays on one line, centred in the room beside the palette: `CanvasHints` holds shorter forms of
  each hint and the layout picks the longest that fits, or none. The accessible description keeps
  the full text.
- A palette taller than the canvas scrolls. `PaletteEdge` ends it on a whole row and fades the
  bottom into `surface-raised` over `space-24` while more tools lie below.
- The legend in Top and Side is a rounded card like the hint.

With more than one extension, what they add stands in the order of their modules: a required module
before the one that requires it, then by component id. Tools in the palette, Inspector sections,
overlay layers and panes keep that order, whenever each extension loaded or added them. Studio's own
overlays stay over every extension's layers. A setting's pictures come from the extension that
declares the element's kind, and failing that from the first in that order.

An open form follows the pictures as an extension publishes them. Tiles are drawn again where they
are. A setting that turns from a list into tiles, or back, has only its own rows replaced: focus on
it moves to the new control, and the view holds still around what is focused below it. In a setting
with no value, focus goes to the picker itself, ringed around its tiles, where Return and Space
pick nothing and Tab or an arrow key goes on to the first tile. The replacement waits while the
list's search is open, while a pick from the view is under way and while a save is on its way, so
that none of them is cut off.

What an extension draws over the view is painted over the blocks in 3D, and in Top and Side where
it crosses the layer or section shown. A slice covers one block, from its number up to the next,
and shows the part of a line, shape or box outline inside it, seen along the slice's axis. What has
some thickness along the axis includes its lower bound and not its upper one, so a box from Y 5 to
6 shows and can be picked on layer 5 only. A flat box, shape or line, and a label, at exactly 6
belong to layer 6. A shape seen edge on is a line, and a line seen end on is a dot. Shaded columns
keep the rule the cells have and show when they cover the middle of the block. A solve preview
counts a layer as changed when what it shows there differs, labels and tints aside.

- A dashed line has dashes of `space-6` and gaps of `space-4` at every zoom, in the line's own color
  and width. Dashes set a measure apart from a solid edge in every theme, including high contrast,
  where two neutral tokens can look alike.
- A label is a pill like the size label, centred on its point: its text in `text-primary` on
  `surface-raised` with a `border-subtle` edge, led by a dot in the label's color. The text is one
  line in the type size the extension names. Labels go over every overlay's lines and over the
  design's outlines, and under its grips.
- Over an item that can be picked the pointer is a hand and the tooltip is the item's description.
  A click calls the extension and selects nothing behind it. A right click still selects and opens
  the menu. `view.pick-overlay-item` lists the items the view draws, for the keyboard.
- Each overlay is a layer with a check box on its row in the legend, named from the overlay's id.
  `view.overlay-layers` opens the same switches as a menu. A layer switched off draws nothing,
  keeps its row and stays off for the site, in Studio's own state and never in the site folder. A
  layer's caption is in `text-secondary`, so it reads as a note under the name.

A tool that asks for one element and stations along it is pointed at in 3D, Top and Side. The
walk the Engine sends for the range is a hairline in `cad-snap` over an `overlay-halo`, and the pointer takes the station
whose cell is nearest on screen, within `cad-handle-hit`, the lower one on a tie. The span being
dragged out is `cad-selection`: a thick line through its cells, and a square on each cell that is
at least 8 px wide, so a long walk seen from far off stays quick to paint. The ends are grips with
readouts that say "From 103", "To 108" or "Station 108", and the prompt says the same in words.
The walk and the span are drawn over terrain, as other tool marks are. A station chosen with the
arrows stays until the mouse points at another station or the step changes; leaving the line clears
only a station the mouse chose.

Escape takes back To, then From, then the element. Only the first click of a double click counts
while the steps run, and a To at From's station is not sent: the prompt says that a span needs a
second station and that Edit range takes a span of one. Return takes a station while one is pointed
at and does nothing at the element step. Finish stays beside the steps, since a tool need not be
given every station. The tool finishes by itself only when every range was given since the last
pick. While a solve waits or runs, choosing and finishing give the same refusal as their commands,
and the pick editor, while open, owns the clicks and keys. After an answer too large to send, the
step says which stations to type, and then that only Finish is left.

A tool that takes a drawing and also asks for elements has two forms. It needs no drawing once a
pick holds an element, or on an existing element, unless the answer to a pick was too large to send:
Finish is offered, the prompt drops the drawing steps and station pointing runs. Points can still be
placed, and a drawing that was started has to be finished or removed first. While no element is
picked and `tools.pick` would start picking, the prompt offers it as a secondary button with its
key, so placed points take the button away too. The pick editor and the station steps take the
clicks and typed points while they last. A drawing and a held pick are not finished together: Finish
names the pick, and the way on is to remove the points or to clear it. When the tool's engine
session ends with the drawing kept, the message says the pick went with it, and removing the last
point opens the tool again.

A recorded sample has no outlines to fit, so its home is the recorded camera. When the palette
covers that framing, or the pane is too narrow to hold the recorded subject,
`SceneProjection.frameRecorded` fits the subject into the clear part of the canvas, and the
recorded camera returns when there is room again. A subject with a known box is fitted by its
corners, so the camera backs away only as far as the box needs, and one without a box is fitted as
a sphere (`SphereFit`). The home follows the pane until the builder moves the camera.

A fitted site frame that still fits the pane never backs away. It comes nearer when the pane has
grown, but only when the new fit is nearer by more than two percent (`SceneFraming.NEARER_FIT`),
so a pane that was narrow for a moment while it opened does not leave the site small.

The 3D frame is drawn with 4x multisampling where the driver offers it. Far cells fade toward the
canvas color, at most halfway, and a marked cell keeps its color at any distance. The ground grid
lies under the scene's lowest cells, in `cad-ground-grid` every block and `cad-ground-grid-chunk`
every chunk, and fades with distance from the point the camera orbits. A line is one framebuffer
pixel wide, so on a display of scale 1 it is drawn with half the ink (`GroundGrid.weight`) and
reads as quietly there as the half-pixel line does at scale 2. Over captured terrain
deeper than 16 blocks (`GroundGrid.SHALLOW`) the grid sits at the top of the lowest world tile and
is drawn behind the scene, so it fills the empty canvas around the terrain and never crosses
ground or water.

Behind a scene the canvas is not flat. `Backdrop` lifts it toward `cad-canvas-glow` a little below
the middle of the view and lets it fall back to `surface-canvas` at the corners, dithered so the few
levels between them show no rings. In high contrast the two tokens are equal and the canvas stays
flat. A site with nothing to draw keeps the flat canvas.

The design's blocks are drawn as the blocks they are, with no color over them, so the preview shows
what will be built. Only cells that will not be a block keep a mark: held out, cleared and in
conflict. An element whose blocks are drawn has no outline in the 3D view until it is selected or
under the pointer. One with no blocks yet keeps its outline, since nothing else shows where it is.
Top and Side color the cells by what the design does to them and outline every element.

The cells a comparison changes (`ComparedCells`) are drawn as blocks with the site's textures, and
marked over them: a faint tint in the kind of change's color and an outline around each group. The
marks blend over the blocks and never replace them. Removed and cleared cells are hatched as well,
so they differ without color. A site with no textures gets plain cubes in place of its blocks.
`ChangeColors` names the color of each kind of change: `cad-plan-write` for added, `warning-text`
for replaced and `danger-text` for removed. Top, Side and the Plan pane's counts take the same ones.

An open plan is drawn in the 3D view itself (`PlanLayer`, `SceneComparison`). The world leaves out
the cells the plan changes and the view draws what the plan puts there, in the same textures and
with the same marks. A removed block leaves a hatched ghost. Before is the world as it stands. When
the plan was made from another world snapshot, Before draws the blocks the plan recorded, and the
readout says so. A face that only a removal uncovers is drawn plain in `text-muted`, since the
world's tiles do not say which block it belongs to.

While a plan is open, `PlanChangesBar` floats at the top of the 3D view: Before, After and Split, the
way through the plan's groups of changes with a count, and Highlight changes. The bar is a
`surface-raised` card like the drawing tools, and the chosen side takes `text-primary` where the
other takes `text-muted`. Changing sides never moves the camera. Flip between before and after
changes sides when its key is tapped, and shows the other side only while the key is down when it is
held. A faded cell loses half its color and a fifth of its contrast against `surface-canvas`, and a
changed cell never fades. Turning Highlight changes off takes away the marks and the fade together,
so Before and After each look as the world would. A narrow view drops that switch and then the count,
which stay in the Preview menu. Pointing at a changed cell names both blocks in the readout.

Split shows Before to the left of a line and After to its right, in one view with one camera.
`SplitDivider` is that line: `text-primary` with an edge in `surface-canvas`, or `focus-ring` with
focus, a round grip halfway down and the name of each side near its top. It is dragged, or moved
with Left and Right.

Review draws the checkpoint and the proposed files in one view of its own (`ReviewCanvas`) under the
same bar, and opens on Split. The world keeps its blocks and the design is drawn over them, since
neither side says what the world holds. Where a changed shape was is a dashed outline in `accent` on
the Before side, and where it is a solid one on the After side. What there is to say about the cells
of a side, such as why they are missing, stands above the view (`ReviewSideNote`).

## Profile chart

The Profile view and the Profile panel below the preview draw one chart from the same sources, so
opening one does not close the other. From the back it draws the grid, the bands, the lines, the
selected distance, the markers and what is under the pointer.

- Bands stand for ground, cover and water. Each is filled at the alpha of `dock-overlay`, so a band
  under a band still shows, and its legend swatch is edged in the band's color. A line or band that
  names no color takes the next of the chart's drawing tokens.
- A marker is a stem from its low to its high height with a foot, a head and a label. Shape and line
  style tell the states apart, so they read in high contrast.

| State | Head | Stem | Token |
|---|---|---|---|
| Normal | Square | Solid | `cad-dimension` |
| Moved | Diamond | Solid | `cad-role-2` |
| Skipped | Cross | Dashed | `text-muted` |
| Warning | Triangle | Solid | `warning-text` |

- A label that would cover another label or a marker's head is left out, never the marker. Warnings
  are placed first, then moved, skipped and normal marks. The pointer and the picker still give the
  label. A label near the start of the section moves right, clear of the height numbers.
- The selected distance is a `cad-selection` line at `stroke-selection` across the plot. It breaks
  at a label it would cross.
- Under the pointer a hairline follows the distance, or a `cad-hover` ring goes round a marker, and
  a readout card (`surface-raised`, `border-subtle`) gives the station and height in the code face.
  A station is kilometers and meters, one block to a meter, such as `1+042.5`.
- A click picks the marker under the pointer, a head before a stem or a label, or else the distance.
  Past the end of the section, where the axis of a side on chart goes on, there is nothing to pick.
  `view.pick-profile-marker` lists the markers along the section, for the keyboard. Picking a marker
  that has cells frames them in 3D.
- A source that names an element shows while that element is selected, and stays while nothing else
  with a profile is.

## Inspector

Each group of settings, such as a shape, the block or an extension's section, is an `InspectorGroup`:
an `inspector-group` fill with `radius-group` corners and an `inspector-group-edge` that matches
the fill except in high contrast. The fill shows which rows belong together, so rows inside need no
dividers.

A value field rests as a recess, an `inspector-field` fill with an `inspector-field-edge`.
`border-strong` outlines it on hover and `focus-ring` on focus. A read-only value has no edge at
rest. A setting's description is not printed under its row. Hovering or focusing the row shows the
description and its default in the help line below the groups, and both stay in the control's
tooltip and accessible description.

A cells element's block properties are one menu each (`BlockPropertyRows`), with the values the
block list allows. The first choice leaves the property out of the design and names the value the
block starts with, as in Not set (North), in `text-secondary`. A property or value the block does
not have keeps its row with an error under it, since that row is where it is removed. Until a block
list that has the block is read, one text field across the group takes `name=value` entries.

## Plan pane

The Plan pane groups its rows in the same `InspectorGroup` cards. Summary leads with the plan's
counts as `PlanFigures`: added, replaced and removed, each number in the mono face at the
`ui-heading` size with its label in `ui-small` and `text-secondary` beneath. A square before each
label is the color the 3D view outlines those cells in (`ChangeColors`). Conflicts join them in
`warning-text` only when there are some. They share one row when each fits and otherwise stand two
to a row. The figures are one label to a screen reader, which reads the summary's sentence of
counts. Anything else the summary says, such as stages, sits under them in the same card. The next
card lists what changes by element, the most changed first (`PlanElementChanges`), and choosing a
row goes to that element's changes in the 3D view. It shows eight until the rest are asked for.
Show in preview and the next step the plan offers are quiet buttons in a card of their own,
and Details is a disclosure in the last, which also says how many cells were already in place. The pane always opens on the plan. History, in the pane's
title bar, turns it over to what was applied to the world or rolled back, newest first, with a way
back to the plan above the list. Each row is two lines: what happened and on which server, then the
date. A plan that was never applied is not listed, since it changed nothing. Comparing plans is in
the Plan menu and the command palette. An applied change puts its facts and its recorded changes in
cards with the record's wording unchanged. Material puts the cell counts in one card and the block table in
another, with the table's column names as the card's header and the caveat as quiet text under
both. Apply and Render stay in the pane's header. When the next step is
Roll back it is as quiet as Show in preview and only opens its review.

The header offers the one next step as a button. While a change waits in Review the button opens it
and names what waits, such as Review the agent’s changes, and the sentence above says to decide it
first. Once nothing waits in Review, a solve the design needs comes next: Solve and the element's
name, or Solve everything out of date when there are several. Create plan follows. An agent turn
that is still running offers none of the first two. When the newest plan is applied and there is a
step to take, the header is titled Next plan, the step comes before Render, Apply and the server line
are left out, and one quiet line names the applied plan that Render and the summary below are about.
The summary does not offer Create plan a second time while the header does.
The step runs the same registry action as the menus, with that action's confirmations. A disabled
review or solve step says why in words. Nothing starts until it is pressed.

Once an Apply or Roll back of the plan on show ends, a banner above the counts says how it went, in
the words of the command's own window: Applied and checked, Applied, but 3 cells differ, or Studio
can’t tell if this finished. It carries one next step at most (`WorldChangeResult`), and another
plan does not show it.

## Apply and Roll back

The review opens with what will happen: the plan or applied change and the server in the heading,
then how many cells change, in which dimension, and the site folder that gets the record. The rows
under it are what to weigh first: whether the server is marked as a sandbox, how old the world
snapshot is, which stage comes next, and whether this can be rolled back. Full IDs, paths, the port
and each exact command are behind one Details toggle, with the commands already open inside it, so
none is more than a click away. A row with nothing to say, such as no earlier Apply, is left out.

On a sandbox the button under the review is the confirmation. Any other server also asks for a
checkbox that says Studio can’t roll the change back. The review starts on Cancel, and Return never
sends the command.

The result replaces the review in the same window. The banner uses the same words as the Plan pane,
one next step follows, and Details keeps the command, its output and the applied change.

## Welcome

Welcome follows the theme like the workspace. Its window is `surface-base`, and one column sits
centered on it, no wider than `layout-welcome-width`, a little above the middle while it is shorter
than the window. The brand leads: the mark beside the name in `ui-display` and one line in
`text-secondary`. Beside recent sites the line moves after the name, so a short window keeps its
rows.

The choices are `PaneCard`s on `surface-panel`. On a first visit one card holds Open a site, the
sample with its thumbnail and New site from a server, divided by `border-subtle` hairlines, and the
plan folder closes it as a quiet line. A returning builder sees recent sites in their own card, the
buttons on the base below it and the sample in a card of its own. While no engine is found, a slim
card under the choices says so. Its height is held while it is gone, and the column is placed
without the text that comes and goes with the engine, so no route moves when an engine is found or
lost.

The sample's thumbnail is drawn on the theme's `surface-canvas` (`SampleGround` removes the
recorded dark ground), so it belongs to the card in light as well.

## Menus

A row's right-click menu lists its commands in one group order: the row's primary command, other
places it can be seen, edits, copies, then creation and housekeeping. A line separates groups, and
an empty group leaves none. A command that never applies here is left out, and one that cannot run
now stays and says why. A context menu never offers a command that changes a world: Apply and Roll
back stay in the Plans pane. The 3D view has its own menu (show selection and reset zoom, add a
note, then the Inspector and the editor), which Shift+F10 and the Context Menu key also open.
Render's menu offers Render…, Reset camera and the other views, and Profile's the other views; both
open at the pointer. A transcript row's menu opens under the row: a message offers Copy message and
a shell call Copy agent command.

The View menu lists the panes, a Run submenu, the Inspector's options and an Inspector submenu for
the commands that act on what it shows, then a Preview submenu for everything that acts on the
preview, a Layout submenu (`MenuBars.LAYOUT_MENU`) and a Theme submenu. Layout holds only actions
that windows and extensions place there, so it hides while it is empty, and it is the one submenu an
action can name as its place.

Every popup (menu bar dropdowns, context menus, the Layout menu and combo lists) is a `surface-raised`
card with `radius-lg` corners, a `border-subtle` hairline and `space-4` of room inside the edge. The
selected row is a `radius-md` rounded highlight that stops short of that edge, and separators use
`border-subtle`. A context menu is at least `menu-min-width` wide, so a two-item menu is the same
card as a long one. A menu's header is a title, not an item: the name in the code face, bold, in
`text-primary`, with a separator under it, lined up with the row labels. The keys and the pointer
pass over it. The top bar's Layout menu hangs from the right edge of its button and keeps `pane-gap`
from the window's edges. High contrast keeps its `shadow-popup` outline in place of the hairline.
`StudioTheme` sets the FlatLaf keys and `PopupSurface` paints the edge, so a new menu needs no
styling of its own. A sheet such as Trust site is a `radius-pane` card with a `border-card` edge
and the `shadow-dialog` shadow (the outline in high contrast). On Dark both are stronger than on
Light, since `border-subtle` nearly matches the card's fill there and a dark window hides a faint
shadow. A sheet opens centred over its window. Dragging its heading, or the bare card around its
sections, moves it, and it then stays where it was put. Settings is the same card, centred
over its window, but a window of its own that blocks nothing (`DialogScaffold.showCard`). It has no
title bar, so its heading says Settings, with a quiet line under it, and it moves as a sheet does. Where the
screen cannot show a see-through window it opens as an ordinary titled window instead.
Inside, it sits on `surface-base`: the page
list is a `PaneCard` in the sidebar's style, and the page is a `PaneCard` of `InspectorGroup` cards
(`SettingsGroup`), each with its help as quiet text under its controls.

The result of a command that changes a world is read from the top: the heading says how it ended,
with a severity icon, a quiet line says which command it was and when Studio saw the result, then
what that means, then the engine's own words as a paragraph of their own. The one next step is the
primary button at the end of the button row, never a button inside the body. While the command
runs, the heading says what it is doing and the progress rail sits right under it.

## Interaction

- Every command has an action id, a palette entry and a keyboard path.
- The preview header expands the preview, and the same command restores the layout. The toolbar
  offers the way back too.
- Dragging, double-clicking and the keyboard all resize panes. A layout never shrinks source or
  preview below its minimum. It moves to a switcher instead.
- A tree folder is named by its path from the nearest folder that holds files, so the part that
  tells two folders apart stays visible. Assistive technology still gets the full path.
- Motion shows that work continues, or that a control answered. Hover and press fills ease over
  `motion-fast`, a popup fades in over `motion-fast`, and a selection slides within its own control
  over `motion-standard`, all on `motion-ease-out` through `ui.Motion`. Showing or hiding a region
  (the site pane, the bottom drawer, an expanded preview) glides its divider over `motion-standard`
  on the same curve, with no overshoot. An arriving pane slides in at the size it settles at, a
  leaving pane slides out as a picture taken just before it was hidden, and the pane that stays
  lays out again on every step, so its content never jumps. A second toggle turns the glide from
  where it is, and the end state is the one an instant toggle gives. Nothing else that holds
  content moves, and nothing moves for decoration. Motion is off until `StudioMain` turns it on, so tests
  and captures paint the end state of every change. In a running Studio, Reduce motion in Settings,
  Appearance (`app.reduce-motion`) turns it off, and so does `-Dstudio.reducedMotion=true`.

## Why the workspace is arranged this way

An audit of the earlier captures found these problems, in order of cost:

1. The 3D canvas had about a quarter of a 1440x900 window. Five stacked rows and a tool strip
   holding one tool took the rest of its pane.
2. The selected element was magenta in the tree and on its size label, but orange in 3D, and had
   no mark in the source.
3. A filled blue block meant open pane, pressed toggle and keyboard focus alike.
4. Dark 6 px gutters were the strongest lines in the window.
5. Pane titles sat at different heights and repeated the rail's icons.
6. Deep folders repeated their whole path and lost the end of it.

Three arrangements were prototyped from rendered panes and judged against five kinds of user.

| | Bench | Stage | Deck |
|---|---|---|---|
| Arrangement | Flush panes, slim rail, preview leads | Full-window scene, floating panels | Source and views as tabs in one area |
| Newcomer | Sees source and result together | Sees the scene, but source looks optional | Has to find the view |
| Developer | Source stays full height | Source is a small floating box | Source gets full width |
| Spatial designer | Large canvas, expands with one command | Largest canvas, partly covered | Full canvas, no source |
| Agent-first user | Conversation beside the result | Conversation covers the scene | Conversation beside one half |
| Power user | Predictable, keyboard driven | Panels to manage | Fast switching |

Studio uses Bench. Stage covers the cells being worked on, and Deck hides one half of the link between
source and space. Bench borrows one header per view from Deck and canvas overlays from Stage.

A later pass kept Bench's arrangement and changed its surface. Its flush panes became the three
cards described under Workspace shell, with hairlines only inside the work card, and the canvas
tools moved from a strip beside the scene to a palette over it. `build/screenshots-flat` keeps the
look before that pass (see [Visual review](visual-review.md)).

## Related documents

- [Visual review](visual-review.md): capturing and comparing the workspace before and after a change.
- [UX review by persona](ux-review.md): task flows and information architecture, followed through
  four kinds of user.
