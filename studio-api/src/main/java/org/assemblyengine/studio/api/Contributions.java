package org.assemblyengine.studio.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import javax.swing.JComponent;

/// Declarations for extending Studio's UI through [StudioContext]. Register and close contributions
/// on the Swing event dispatch thread (EDT). Studio calls component factories and callbacks there,
/// so return promptly and use [Background] for work that would block.
///
/// Studio qualifies contribution IDs with the module name. Use IDs unique within the module,
/// starting with a lowercase letter and continuing with lowercase letters, digits and hyphens. Dots
/// can separate nonempty parts. Close the returned [Registration] to remove a contribution early.
/// Closing the context removes its contributions and listeners. If a component needs a separate
/// context listener, close that listener as well when removing the component early.
public interface Contributions {
  /// A dockable pane registered through [StudioContext#pane(Pane)]. Studio adds a command for
  /// focusing it from the View menu and command palette.
  ///
  /// @param id module-local contribution ID
  /// @param title visible pane title in sentence case
  /// @param region default dock region, one of `left`, `center`, `bottom` or `right`
  /// @param content factory for an unparented Swing component, called when Studio mounts the pane
  record Pane(String id, String title, String region, Supplier<JComponent> content) {}

  /// An extension's toolbar group, placed after Studio's fixed commands. Register at most one group
  /// per module through [StudioContext#toolbar(ToolbarGroup)].
  ///
  /// @param id module-local contribution ID
  /// @param title label for the extension's group
  /// @param actionIds module-local action IDs in display order. Studio omits commands while their
  ///   actions are absent. The list is copied
  record ToolbarGroup(String id, String title, List<String> actionIds) {
    /// Creates a group with an immutable snapshot of the action IDs.
    ///
    /// @param id module-local contribution ID
    /// @param title label for the extension's group
    /// @param actionIds module-local action IDs in display order
    /// @throws NullPointerException if the list or any action ID is null
    public ToolbarGroup {
      actionIds = List.copyOf(actionIds);
    }
  }

  /// Content for the Inspector, registered through [StudioContext#inspector(InspectorSection)]. The
  /// factory creates the component when Studio mounts it. Use a context-owned selection listener to
  /// update the mounted component when it depends on the selection.
  ///
  /// @param id module-local contribution ID
  /// @param title visible heading for a form section and accessible name for any placement
  /// @param content factory for an unparented Swing component
  /// @param stateLine whether to show a compact status above the form
  /// @param message whether to show a repair below the selection strip, outside the scrolling form.
  ///   Use at most one placement flag. With both false, Studio adds an ordinary form section
  record InspectorSection(
      String id, String title, Supplier<JComponent> content, boolean stateLine, boolean message) {
    /// Creates a section with one Inspector placement.
    ///
    /// @param id module-local contribution ID
    /// @param title form section heading or accessible name for either compact placement
    /// @param content factory supplying an unparented Swing component
    /// @param stateLine whether to use the status area above the form
    /// @param message whether to use the repair area below the selection strip
    /// @throws IllegalArgumentException if both placement flags are true
    public InspectorSection {
      if (stateLine && message)
        throw new IllegalArgumentException("Choose one Inspector placement");
    }

    /// Creates an ordinary section in the scrolling form.
    ///
    /// @param id module-local contribution ID
    /// @param title visible heading in sentence case
    /// @param content factory for the section's unparented Swing component
    public InspectorSection(String id, String title, Supplier<JComponent> content) {
      this(id, title, content, false);
    }

    /// Creates an ordinary form section or a compact status above the form.
    ///
    /// @param id module-local contribution ID
    /// @param title heading for an ordinary section or accessible name for a compact status
    /// @param content factory for the section's unparented Swing component
    /// @param stateLine whether to use the compact status placement
    public InspectorSection(
        String id, String title, Supplier<JComponent> content, boolean stateLine) {
      this(id, title, content, stateLine, false);
    }
  }

  /// Solve state for an element, with a short label for display.
  enum SolveStanding {
    /// The element's solve result is current.
    SOLVED("Solved"),
    /// The element requires a solve to obtain a current result.
    NEEDS_SOLVE("Needs solve"),
    /// A solve is in progress.
    SOLVING("Solving"),
    /// The solve was stopped before it completed.
    STOPPED("Solve stopped"),
    /// The solve ended in failure.
    FAILED("Solve failed"),
    /// A solve cannot currently be offered.
    UNAVAILABLE("Solve unavailable");

    private final String label;

    SolveStanding(String label) {
      this.label = label;
    }

    /// {@return the short, sentence-case status text for display}
    public String label() {
      return label;
    }
  }

  /// Status for the selected element, published through [StudioContext#publishSolveStatus]. Studio
  /// can refine the standing with current Engine information. Publish the status before
  /// [StudioContext#refreshActionAvailability()] so the toolbar can read the new state. Use
  /// module-local IDs for registered actions and empty optionals for actions you omit.
  ///
  /// @param element selected element name
  /// @param state the module's current solve standing for that element
  /// @param solveAction action that requests a solve
  /// @param detailAction action that opens details about the solve
  /// @param undoAction action that undoes the solve result
  record SolveStatus(
      String element,
      SolveStanding state,
      Optional<String> solveAction,
      Optional<String> detailAction,
      Optional<String> undoAction) {}

  /// The outcome of a reachability check. Use [LevelRange] to constrain the level, [NoLevel] to
  /// rule out every level, or [UncheckedLevel] to explain why a check is unavailable.
  sealed interface ReachableLevels permits LevelRange, NoLevel, UncheckedLevel {}

  /// Inclusive heights a level setting can reach. A single height is a valid range.
  ///
  /// @param lowest lowest reachable height in blocks
  /// @param highest highest reachable height in blocks
  record LevelRange(long lowest, long highest) implements ReachableLevels {
    /// Creates an inclusive, nonempty range.
    ///
    /// @param lowest first reachable height in blocks
    /// @param highest last reachable height in blocks, which may equal the first
    /// @throws IllegalArgumentException if the lowest height exceeds the highest
    public LevelRange {
      if (lowest > highest) throw new IllegalArgumentException("A level range cannot be empty.");
    }
  }

  /// A completed check found no reachable level. Studio refuses level picks for this answer.
  ///
  /// @param reason one sentence naming the setting and explaining what prevents it from reaching
  ///   any level, such as “Pad 2's slopes can't reach Area 2's edge.”
  record NoLevel(String reason) implements ReachableLevels {
    /// Creates a refusal that applies to every level.
    ///
    /// @param reason user-facing explanation of what makes the levels unreachable
    /// @throws IllegalArgumentException if the reason is blank
    public NoLevel {
      if (reason.isBlank()) throw new IllegalArgumentException("Say why no level is reachable.");
    }
  }

  /// The extension cannot check reachability. Studio can show the reason while allowing level edits
  /// subject to other constraints.
  ///
  /// @param reason one sentence naming the setting and explaining what prevents the check
  record UncheckedLevel(String reason) implements ReachableLevels {
    /// Creates an explanation for leaving reachability unchecked.
    ///
    /// @param reason user-facing explanation of why reachability could not be checked
    /// @throws IllegalArgumentException if the reason is blank
    public UncheckedLevel {
      if (reason.isBlank()) throw new IllegalArgumentException("Say why the level wasn't checked.");
    }
  }

  /// Ordered horizontal bounds of a new footprint, in whole-block coordinates.
  ///
  /// @param minX smaller X coordinate of the footprint corners
  /// @param minZ smaller Z coordinate of the footprint corners
  /// @param maxX larger X coordinate of the footprint corners
  /// @param maxZ larger Z coordinate of the footprint corners
  record Footprint(long minX, long minZ, long maxX, long maxZ) {}

  /// Effective scalar settings for the selected element and its component, and protections for the
  /// site, from a shared Engine revision. Explicit member values take precedence over inherited
  /// values, which take precedence over defaults. Missing and structured settings are omitted.
  /// Integers use decimal notation, exact numbers keep their spelling, and text values have no
  /// surrounding quotes.
  ///
  /// @param members effective values keyed by element member name
  /// @param groups effective site values keyed by group name, then setting name
  /// @param protections the site's inclusive cell boxes in code point order of their names. An
  ///   empty optional means protections are unknown for this revision. A present empty list means
  ///   the site has no protections
  record LevelSettings(
      Map<String, String> members,
      Map<String, Map<String, String>> groups,
      Optional<List<Jobs.Box>> protections) {
    /// Takes immutable snapshots of the settings and any supplied site protections.
    ///
    /// @param members effective scalar values keyed by element member name
    /// @param groups effective site values keyed by group name, then setting name
    /// @param protections site protections, with an empty optional for unknown and a present empty
    ///   list for known absence
    /// @throws NullPointerException if any map, key, value, optional or list entry is null
    public LevelSettings {
      members = Map.copyOf(members);
      var copy = new HashMap<String, Map<String, String>>();
      groups.forEach((name, settings) -> copy.put(name, Map.copyOf(settings)));
      groups = Map.copyOf(copy);
      protections = protections.map(List::copyOf);
    }

    /// Takes immutable snapshots of the settings with unknown site protections.
    ///
    /// @param members effective scalar values keyed by element member name
    /// @param groups effective site values keyed by group name, then setting name
    /// @throws NullPointerException if any map, key or value is null
    public LevelSettings(Map<String, String> members, Map<String, Map<String, String>> groups) {
      this(members, groups, Optional.empty());
    }
  }

  /// Supplies reachability for level settings through [StudioContext#levelRanges(LevelRanges)].
  /// Studio can ask repeatedly on the EDT during a pick. Answer from prepared data and use
  /// [Background] for expensive checks. A level pick can wait briefly for a pending answer. Keep
  /// outstanding work scoped to the request and release it on cancellation or teardown. Each
  /// registration replaces the previous one, even when it supplies the same provider instance.
  /// Queries and cancellations from an existing pick belong to its original registration.
  @FunctionalInterface
  interface LevelRanges {
    /// Answers a reachability query when Studio has no settings snapshot to pass.
    ///
    /// @param address element, member and, where applicable, row and field of the level setting. A
    ///   new shape uses the row it will occupy
    /// @param footprint new footprint's horizontal bounds, or empty when querying an existing level
    /// @return the check result, or empty while loading or when the address does not apply
    Optional<ReachableLevels> levelRange(Jobs.Subject address, Optional<Footprint> footprint);

    /// Answers a reachability query with effective settings from a shared revision. The default
    /// delegates to [#levelRange(Jobs.Subject, Optional)]. A provider that needs the snapshot can
    /// return [UncheckedLevel] from the two-argument method when the check cannot proceed.
    ///
    /// @param address element and level setting being checked, including row and field when present
    /// @param footprint new footprint's horizontal bounds, or empty when querying an existing level
    /// @param settings effective scalar values and any known site protections
    /// @return the check result, or empty while loading or when the address does not apply
    default Optional<ReachableLevels> levelRange(
        Jobs.Subject address, Optional<Footprint> footprint, LevelSettings settings) {
      return levelRange(address, footprint);
    }

    /// Releases work for a query the picker no longer needs. The default takes no action. A later
    /// request may use the same address and bounds. Release any remaining work when the provider is
    /// removed as well.
    ///
    /// @param address level setting from the query being dropped
    /// @param footprint bounds from the query, or empty if it had no new footprint
    default void cancelLevelRange(Jobs.Subject address, Optional<Footprint> footprint) {}
  }

  /// A command registered through [StudioContext#action(Action)]. Studio provides a keyboard path
  /// through the command palette even if the command has no shortcut. Keep availability checks fast
  /// and call [StudioContext#refreshActionAvailability()] when their inputs change.
  ///
  /// @param id module-local command ID, also used when adding the action to a toolbar group
  /// @param title visible command name in sentence case
  /// @param description short explanation of the command's effect
  /// @param icon bundled Studio icon name, or empty for the default presentation
  /// @param shortcut optional [Swing keystroke][javax.swing.KeyStroke#getKeyStroke(String)].
  ///   `primary` means Meta on macOS and Ctrl elsewhere
  /// @param unavailableReason supplier of a plain explanation when unavailable, or an empty
  ///   optional when enabled
  /// @param run callback for local document or UI work through Studio's services
  record Action(
      String id,
      String title,
      String description,
      Optional<String> icon,
      Optional<String> shortcut,
      Supplier<Optional<String>> unavailableReason,
      Runnable run) {}

  /// A command for Studio's member drawing tools, registered through [StudioContext#shapeTool].
  /// Studio handles the drawing interaction. The command is available when one matching element is
  /// selected and can be resolved.
  ///
  /// @param id module-local action ID
  /// @param title visible command name in sentence case
  /// @param description short explanation of what the command draws
  /// @param icon bundled Studio icon name
  /// @param elementKinds nonempty set of accepted Engine element kinds, copied on construction
  /// @param member Engine member name for the shape to draw
  record ShapeTool(
      String id,
      String title,
      String description,
      String icon,
      java.util.Set<String> elementKinds,
      String member) {
    /// Creates a drawing command for a nonempty set of element kinds.
    ///
    /// @param id module-local action ID
    /// @param title visible command name
    /// @param description short explanation of what the command draws
    /// @param icon bundled Studio icon name
    /// @param elementKinds Engine kinds eligible for the command
    /// @param member Engine member name for the shape to draw
    /// @throws IllegalArgumentException if the set of element kinds is empty
    /// @throws NullPointerException if any argument or element kind is null
    public ShapeTool {
      java.util.Objects.requireNonNull(id);
      java.util.Objects.requireNonNull(title);
      java.util.Objects.requireNonNull(description);
      java.util.Objects.requireNonNull(icon);
      java.util.Objects.requireNonNull(member);
      elementKinds = java.util.Set.copyOf(elementKinds);
      if (elementKinds.isEmpty()) throw new IllegalArgumentException("A shape tool needs a kind");
    }
  }

  /// A drawing for an element choice. Use a canvas with origin at the bottom left, increasing X to
  /// the right and increasing Y upward. Studio scales the canvas to fit a tile while preserving its
  /// proportions. Keep points within the canvas to fit the artwork in the tile.
  ///
  /// @param width finite positive horizontal extent of the canvas
  /// @param height finite positive vertical extent of the canvas
  /// @param strokes nonempty list of paths in paint order, copied on construction
  record Picture(double width, double height, List<Stroke> strokes) {
    /// Creates a picture with a fixed canvas and an immutable list of strokes.
    ///
    /// @param width horizontal extent in picture units
    /// @param height vertical extent in picture units
    /// @param strokes paths traversed in paint order
    /// @throws IllegalArgumentException if either dimension is nonpositive or nonfinite, or if
    ///   there are no strokes
    /// @throws NullPointerException if the list or any stroke is null
    public Picture {
      if (!Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0)
        throw new IllegalArgumentException("A picture needs a positive width and height.");
      strokes = List.copyOf(strokes);
      if (strokes.isEmpty()) throw new IllegalArgumentException("A picture needs a stroke.");
    }

    /// A vertex of a stroke in the picture's own coordinate system.
    ///
    /// @param x finite horizontal offset from the left edge
    /// @param y finite vertical offset from the bottom edge
    public record Point(double x, double y) {
      /// Creates a vertex at finite coordinates.
      ///
      /// @param x horizontal offset in picture units
      /// @param y vertical offset in picture units
      /// @throws IllegalArgumentException if either coordinate is nonfinite
      public Point {
        if (!Double.isFinite(x) || !Double.isFinite(y))
          throw new IllegalArgumentException("A picture point needs finite coordinates.");
      }
    }

    /// An open line or closed, filled path through an ordered list of vertices.
    ///
    /// @param points at least two vertices in drawing order, copied on construction
    /// @param filled whether to close the path and fill its interior
    /// @param colorToken Studio theme color token, or the empty string for the host's drawing color
    public record Stroke(List<Point> points, boolean filled, String colorToken) {
      /// Creates a path with an immutable list of vertices.
      ///
      /// @param points vertices in drawing order
      /// @param filled whether to close and fill the path
      /// @param colorToken Studio theme color token, or empty for the host's drawing color
      /// @throws IllegalArgumentException if there are fewer than two vertices
      /// @throws NullPointerException if the list, any vertex or the color token is null
      public Stroke {
        points = List.copyOf(points);
        java.util.Objects.requireNonNull(colorToken);
        if (points.size() < 2) throw new IllegalArgumentException("A stroke needs two points.");
      }

      /// Creates an open line in the host's drawing color.
      ///
      /// @param points at least two vertices in drawing order, copied on construction
      /// @throws IllegalArgumentException if there are fewer than two vertices
      /// @throws NullPointerException if the list or any vertex is null
      public Stroke(List<Point> points) {
        this(points, false, "");
      }
    }
  }

  /// Pictures for element choices, registered through [StudioContext#pictures(ElementPictures)].
  /// Studio queries this provider on the EDT while preparing a form and its picker. Return prepared
  /// answers promptly. Each registration replaces the previous one, even when it supplies the same
  /// provider instance. Closing an older handle leaves the current registration in place. Lookups
  /// prepared for a retired registration stop using it.
  interface ElementPictures {
    /// Chooses how Studio presents the choices for a setting.
    ///
    /// @param kind Engine kind of the element that owns the setting
    /// @param member Engine member name of the setting
    /// @return true for picture tiles or false for the usual list
    boolean pictures(String kind, String member);

    /// Looks up the picture for one option. Every option remains selectable.
    ///
    /// @param element name of the candidate element
    /// @return its picture, or empty to show the name alone
    Optional<Picture> picture(String element);
  }

  /// One kind of fill that can be painted into a kit section's cells.
  ///
  /// @param id nonempty ID written in the kit file. The empty string represents an empty cell
  /// @param label nonblank palette label in sentence case
  /// @param colorToken Studio theme color token used to paint the cells
  record Fill(String id, String label, String colorToken) {
    /// Creates a named palette entry for a cell fill.
    ///
    /// @param id value written into a filled cell in the kit file
    /// @param label display name in the palette
    /// @param colorToken Studio theme color token used to paint the cells
    /// @throws IllegalArgumentException if the ID is empty or the label is null or blank
    /// @throws NullPointerException if the ID or color token is null
    public Fill {
      java.util.Objects.requireNonNull(id);
      java.util.Objects.requireNonNull(colorToken);
      if (id.isEmpty()) throw new IllegalArgumentException("The empty fill is Studio's.");
      if (label == null || label.isBlank())
        throw new IllegalArgumentException("A fill needs a label.");
    }
  }

  /// A grid of fills for one cross-section of a kit.
  ///
  /// @param name nonblank section name shown in the editor
  /// @param width number of columns, at least one
  /// @param height number of rows, at least one
  /// @param bay number of cells along the line taken by one repeat in the 3D preview, at least one
  /// @param cells exactly `width * height` fill IDs in row order from top to bottom and left to
  ///   right, using the empty string for an empty cell. The list is copied
  record Section(String name, int width, int height, int bay, List<String> cells) {
    /// Creates a section with an immutable cell grid.
    ///
    /// @param name section name shown in the editor
    /// @param width number of cells in a row
    /// @param height number of rows
    /// @param bay repeat depth in cells for the 3D preview
    /// @param cells row-major fill IDs, using the empty string for an empty cell
    /// @throws IllegalArgumentException if the name is null or blank, a dimension is nonpositive,
    ///   or the cell count differs from the grid area
    /// @throws NullPointerException if the cell list or any entry is null
    public Section {
      if (name == null || name.isBlank())
        throw new IllegalArgumentException("A section needs a name.");
      if (width < 1 || height < 1 || bay < 1)
        throw new IllegalArgumentException("The section " + name + " needs a size of at least 1.");
      cells = List.copyOf(cells);
      if (cells.size() != width * height)
        throw new IllegalArgumentException(
            "The section " + name + " needs " + width * height + " cells.");
    }

    /// Looks up a cell by its position in the grid.
    ///
    /// @param column zero-based column from the left, less than [#width()]
    /// @param row zero-based row from the top, less than [#height()]
    /// @return the cell's fill ID, or the empty string for an empty cell
    public String cell(int column, int row) {
      return cells.get(row * width + column);
    }
  }

  /// The part of a kit file Studio displays and edits as grids.
  ///
  /// @param fills available fills in palette order, with unique IDs
  /// @param sections grids in editor order, using only declared fill IDs or empty cells
  record Kit(List<Fill> fills, List<Section> sections) {
    /// Creates a kit with immutable snapshots of the fills and sections.
    ///
    /// @param fills palette entries from which the sections can draw
    /// @param sections grids in editor order
    /// @throws IllegalArgumentException if fill IDs repeat or a cell names an undeclared fill
    /// @throws NullPointerException if either list or any list entry is null
    public Kit {
      fills = List.copyOf(fills);
      sections = List.copyOf(sections);
      var ids = new java.util.HashSet<String>();
      for (var fill : fills)
        if (!ids.add(fill.id())) throw new IllegalArgumentException("Two fills share " + fill.id());
      for (var section : sections)
        for (var cell : section.cells())
          if (!cell.isEmpty() && !ids.contains(cell))
            throw new IllegalArgumentException(
                "The section " + section.name() + " uses " + cell + ", which is no fill.");
    }
  }

  /// Translates between kit text and the grids in Studio's editor. Register a format through
  /// [StudioContext#kitFormat(KitFormat)]. Studio owns file access and saves the returned text to a
  /// local document. Implement these methods as in-memory operations on the EDT.
  ///
  /// Each registration replaces the previous one, even when it supplies the same format instance.
  /// Closing an older handle leaves the current registration in place. Pending opens belong to the
  /// registration that started them and are discarded when it is replaced or removed. Existing
  /// editors close with that registration. Studio may ask to save their unsaved edits during
  /// removal and serialize an explicitly accepted save on the EDT before finishing removal. A save
  /// that already has its serialized text can finish writing the local file afterward. Each local
  /// kit document has one editor in a workspace. Opening the document with another format leaves an
  /// existing editor with its original registration.
  interface KitFormat {
    /// Identifies files Studio offers to open in the grid editor.
    ///
    /// @return the case-sensitive filename suffix without the leading dot, such as `aekit`
    String extension();

    /// Parses the editable portion of a kit file.
    ///
    /// @param text complete contents of the local document
    /// @return the palette and grids to show in the editor
    /// @throws IllegalArgumentException if the text is invalid, with a plain explanation for the
    ///   builder
    Kit read(String text);

    /// Updates the editable grids and preserves the rest of the file. Studio verifies that reading
    /// the result produces a [Kit] equal to the edited kit before saving.
    ///
    /// @param original text on which to base the update, including content outside the grids
    /// @param kit fills and sections to write
    /// @return the complete updated file text
    String write(String original, Kit kit);
  }
}
