package org.assemblyengine.studio.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import javax.swing.JComponent;

/// Declarative UI contributions. Component factories and callbacks run on the EDT.
public interface Contributions {
  /// A pane in a named dock region: `left`, `center`, `bottom` or `right`.
  record Pane(String id, String title, String region, Supplier<JComponent> content) {}

  /// A group of registered action IDs. Studio retains the position of its own fixed commands.
  record ToolbarGroup(String id, String title, List<String> actionIds) {
    public ToolbarGroup {
      actionIds = List.copyOf(actionIds);
    }
  }

  /// A section refreshed by its own context-owned selection listener when necessary. `stateLine`
  /// places a compact status above the form; `message` places a repair below the selection strip,
  /// outside the scrolling form. A section cannot serve both roles.
  record InspectorSection(
      String id, String title, Supplier<JComponent> content, boolean stateLine, boolean message) {
    public InspectorSection {
      if (stateLine && message)
        throw new IllegalArgumentException("Choose one Inspector placement");
    }

    public InspectorSection(String id, String title, Supplier<JComponent> content) {
      this(id, title, content, false);
    }

    public InspectorSection(
        String id, String title, Supplier<JComponent> content, boolean stateLine) {
      this(id, title, content, stateLine, false);
    }
  }

  enum SolveStanding {
    SOLVED("Solved"),
    NEEDS_SOLVE("Needs solve"),
    SOLVING("Solving"),
    STOPPED("Solve stopped"),
    FAILED("Solve failed"),
    UNAVAILABLE("Solve unavailable");

    private final String label;

    SolveStanding(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  /// Read-only solve standing for the selected element. Action IDs are local to the module when
  /// contributed and qualified when Studio renders the status.
  record SolveStatus(
      String element,
      SolveStanding state,
      Optional<String> solveAction,
      Optional<String> detailAction,
      Optional<String> undoAction) {}

  /// A checked range, a checked impossibility, or a reason the extension cannot check the level.
  sealed interface ReachableLevels permits LevelRange, NoLevel, UncheckedLevel {}

  /// The two ends, inclusive, of the heights a level setting can take.
  record LevelRange(long lowest, long highest) implements ReachableLevels {
    public LevelRange {
      if (lowest > highest) throw new IllegalArgumentException("A level range cannot be empty.");
    }
  }

  /// The extension checked the setting and no level can be reached. `reason` is one sentence in the
  /// builder's words naming the setting and what holds it, such as "Pad 2's slopes can't reach Area
  /// 2's edge."
  record NoLevel(String reason) implements ReachableLevels {
    public NoLevel {
      if (reason.isBlank()) throw new IllegalArgumentException("Say why no level is reachable.");
    }
  }

  /// The level can be edited, but the extension cannot confirm its reach before Solve. `reason`
  /// tells the builder why, naming the setting and what prevents the check.
  record UncheckedLevel(String reason) implements ReachableLevels {
    public UncheckedLevel {
      if (reason.isBlank()) throw new IllegalArgumentException("Say why the level wasn't checked.");
    }
  }

  /// The corners of a footprint not yet written to the design, at their lowest and highest X and Z.
  record Footprint(long minX, long minZ, long maxX, long maxZ) {}

  /// Scalar values for one selected element and its component's site settings, from one Engine
  /// revision. Members include explicit values, inherited values and defaults in that order of
  /// precedence. Site groups are keyed first by group name, then by setting name. Integers use
  /// decimal digits, numbers retain their exact spelling, and text values have no quotes. Missing
  /// values and structured fields are omitted.
  record LevelSettings(Map<String, String> members, Map<String, Map<String, String>> groups) {
    public LevelSettings {
      members = Map.copyOf(members);
      var copy = new HashMap<String, Map<String, String>>();
      groups.forEach((name, settings) -> copy.put(name, Map.copyOf(settings)));
      groups = Map.copyOf(copy);
    }
  }

  /// Lets an extension say which levels a level setting can reach, so Studio refuses a pick outside
  /// them where it is made and says what is allowed. Studio asks on the EDT, so answer from what is
  /// already read and never wait. An ordinary level pick can briefly wait for a missing answer.
  @FunctionalInterface
  interface LevelRanges {
    /// What `address` can reach, or empty while the answer is loading or the address does not
    /// apply. Answer [NoLevel] only when no level works; answer [UncheckedLevel] with a reason when
    /// the check cannot be made. `address` is the level's own member and field; for a shape not yet
    /// written, its row is the one the shape will take and `footprint` holds its corners.
    Optional<ReachableLevels> levelRange(Jobs.Subject address, Optional<Footprint> footprint);

    /// Answers with the effective settings for this selection. Studio calls the two-argument method
    /// when it cannot establish a shared revision. A provider that requires settings can return
    /// [UncheckedLevel] there. Schedule expensive work through [Background].
    default Optional<ReachableLevels> levelRange(
        Jobs.Subject address, Optional<Footprint> footprint, LevelSettings settings) {
      return levelRange(address, footprint);
    }

    /// The picker stopped asking about this address and footprint. Drop any outstanding answer for
    /// that request. A later pick can use the same coordinates.
    default void cancelLevelRange(Jobs.Subject address, Optional<Footprint> footprint) {}
  }

  /// A palette action, optionally with a shortcut in Studio's portable key syntax. The unavailable
  /// reason is empty when enabled. Studio validates shortcuts and supplies a palette keyboard path
  /// even when no direct shortcut is requested. The callback may only request local design/UI work.
  /// Keys use JDK KeyStroke syntax; the `primary` modifier means Meta on macOS and Ctrl elsewhere.
  record Action(
      String id,
      String title,
      String description,
      Optional<String> icon,
      Optional<String> shortcut,
      Supplier<Optional<String>> unavailableReason,
      Runnable run) {}

  /// A rail and palette command that starts Studio's drawing flow for a member on a selected
  /// element of one of the declared kinds.
  record ShapeTool(
      String id,
      String title,
      String description,
      String icon,
      java.util.Set<String> elementKinds,
      String member) {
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

  /// A small line drawing of one choice, such as a structure seen side on. Coordinates are in the
  /// picture's own units, from 0 to `width` across and 0 to `height` up, so x grows to the right
  /// and y grows upward. Studio scales the drawing to fit a tile, keeping its proportions, and
  /// paints each stroke in the named color token so the picture follows the theme.
  record Picture(double width, double height, List<Stroke> strokes) {
    public Picture {
      if (!Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0)
        throw new IllegalArgumentException("A picture needs a positive width and height.");
      strokes = List.copyOf(strokes);
      if (strokes.isEmpty()) throw new IllegalArgumentException("A picture needs a stroke.");
    }

    /// A point of a stroke, in the picture's units.
    public record Point(double x, double y) {
      public Point {
        if (!Double.isFinite(x) || !Double.isFinite(y))
          throw new IllegalArgumentException("A picture point needs finite coordinates.");
      }
    }

    /// An open line through two or more points, or a filled shape when `filled` is true. An empty
    /// color token uses the host's ordinary drawing color.
    public record Stroke(List<Point> points, boolean filled, String colorToken) {
      public Stroke {
        points = List.copyOf(points);
        java.util.Objects.requireNonNull(colorToken);
        if (points.size() < 2) throw new IllegalArgumentException("A stroke needs two points.");
      }

      public Stroke(List<Point> points) {
        this(points, false, "");
      }
    }
  }

  /// Pictures for the element settings a module chooses, such as a setting that names one of the
  /// types it ships. Studio asks on the EDT while it builds a form, so answer from what is already
  /// read and never wait.
  interface ElementPictures {
    /// Whether this module pictures the element setting `member` of an element of kind `kind`. Only
    /// a setting answered true is picked from pictures; every other keeps its list.
    boolean pictures(String kind, String member);

    /// The picture for the element named `element`, or empty when this module has none. A pictured
    /// setting still offers every element it would list, with only the name for one without.
    Optional<Picture> picture(String element);
  }

  /// One paint a kit section's cells can take, such as a block role. `id` is the word the kit file
  /// writes; `label` is shown in the palette in sentence case; the cells are painted in the color
  /// token. The empty id is reserved for an empty cell.
  record Fill(String id, String label, String colorToken) {
    public Fill {
      java.util.Objects.requireNonNull(id);
      java.util.Objects.requireNonNull(colorToken);
      if (id.isEmpty()) throw new IllegalArgumentException("The empty fill is Studio's.");
      if (label == null || label.isBlank())
        throw new IllegalArgumentException("A fill needs a label.");
    }
  }

  /// A slice of a structure drawn as a grid, `width` cells across and `height` cells up. `cells`
  /// lists each row from the top row down, left to right, holding a fill id or the empty string for
  /// an empty cell. `bay` is how many cells along the line one repeat of the section takes, used
  /// for the 3D preview.
  record Section(String name, int width, int height, int bay, List<String> cells) {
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

    /// The fill id at a column and row, counted from the top left; the empty string when empty.
    public String cell(int column, int row) {
      return cells.get(row * width + column);
    }
  }

  /// What Studio's grid editor shows of a kit file: the fills it can paint and the sections.
  record Kit(List<Fill> fills, List<Section> sections) {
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

  /// A kit file format, which only the extension knows. Studio reads a kit file's text, shows its
  /// sections on a grid and, when the builder saves, writes the text back as a local document.
  /// Studio never changes a world through it. Calls run on the EDT and must not read files.
  interface KitFormat {
    /// The file name ending without the dot, such as `aekit`. Studio offers files with it.
    String extension();

    /// Reads a kit file. Throws [IllegalArgumentException] with one sentence in the builder's words
    /// when the text is no kit.
    Kit read(String text);

    /// Writes `kit` into the `original` text and returns the new text, keeping everything the grid
    /// editor does not show. Reading the result gives back `kit`.
    String write(String original, Kit kit);
  }
}
