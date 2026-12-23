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
| What a solve will run, before it runs | The solve preview: an in-window surface over the workspace, `surface-raised` with a `border-subtle` edge, holding the elements, an unfolded `CommandBlock`, Cancel and Solve. It is not a dialog, since a solve changes nothing in the site until it is accepted |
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

Review's Before and after panes draw the blocks each side sets (`ComparedCells`), with the site's
textures, and mark the cells that changed over them: a faint tint in the kind of change's color and
an outline around each group. The marks blend over the blocks and never replace them. Removed and
cleared cells are hatched as well, so they differ without color. A site with no textures gets plain
cubes in place of its blocks.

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
counts as `PlanFigures`: writes, clears, confirmations and conflicts, each number in the mono face
at the `ui-heading` size with its label in `ui-small` and `text-secondary` beneath. They share one
row when each fits and take two rows of two in a narrow pane. Conflicts take `warning-text` only
when there are some. The figures are one label to a screen reader, which reads the summary's
sentence of counts. Anything else the summary says, such as stages, sits under them in the same
card. Show in preview and the next step the plan offers are quiet buttons in a card of their own,
and Details is a disclosure in a third. In History the list of plans and receipts fills a card
under its heading, and a receipt puts its facts and its recorded changes in cards with the
receipt's wording unchanged. Material puts the cell counts in one card and the block table in
another, with the table's column names as the card's header and the caveat as quiet text under
both. Apply and Render stay in the pane's header. When the next step is
Roll back it is as quiet as Show in preview and only opens its review.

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
shadow. Settings is the same card, centred
over its window, but a window of its own that blocks nothing (`DialogScaffold.showCard`). It has no
title bar, so its heading says Settings, with a quiet line under it, and dragging the heading moves
it. Where the screen cannot show a see-through window it opens as an ordinary titled window instead.
Inside, it sits on `surface-base`: the page
list is a `PaneCard` in the sidebar's style, and the page is a `PaneCard` of `InspectorGroup` cards
(`SettingsGroup`), each with its help as quiet text under its controls.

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
