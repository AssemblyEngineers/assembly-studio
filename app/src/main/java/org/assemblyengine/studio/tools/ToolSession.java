package org.assemblyengine.studio.tools;

import java.io.Serial;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.ToolClient.HandlePoint;
import org.assemblyengine.studio.serve.ToolClient.HandleSpec;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.LevelValidation;

/// One workspace's worker interaction. All public calls and host calls belong on the EDT. The host
/// routes the one returned commit edit through the workspace's shared undo owner.
public final class ToolSession implements AutoCloseable {
  /// How far a newly drawn box reaches below and above the ground under its two corners. Enough to
  /// cut a few blocks down and to clear grass and low growth; the third step adjusts it.
  private static final long BOX_BELOW_GROUND = 4;

  private static final long BOX_ABOVE_GROUND = 8;

  private static final long LEVEL_CHECK_NANOS = 2_000_000_000L;

  public record Notice(String text, String details, String actionId) {}

  public interface Host {
    /// Resolves the original drawing's element in the current binding, or returns null while it has
    /// no safe address to reopen.
    default Target currentTarget(Target original) {
      return Target.of(original.path(), original.start());
    }

    String text(String path);

    /// Points-only tools may receive canonical replacement text even for an empty worker proposal.
    default boolean editsDesign() {
      return true;
    }

    /// Calls done with null on success, or the reason the edit was refused.
    void apply(WorkspaceEdit edit, Consumer<String> done);
  }

  private enum Phase {
    IDLE,
    STARTING,
    ACTIVE,
    CHANGING,
    COMMITTING,
    CANCELLING,
    APPLYING
  }

  private enum JobPhase {
    IDLE,
    STARTING,
    RUNNING,
    CANCELLING
  }

  private record Key(String handle, long index) {}

  private static final Set<String> STOP_REASONS =
      Set.of("overflow", "exited", "unresponsive", "cancel_timeout", "tool_failure");
  private static final String EDIT_NOT_APPLIED =
      "The design changed. The tool edit was not applied.";

  /// What a tool session or job says when the connection it was opened on is replaced.
  public static final String CONNECTION_CHANGED =
      "The engine connection changed. The tool session ended.";

  private static final String DRAFT_KEPT =
      "The engine connection changed. Your draft hasn’t been saved.";

  private final Host host;
  private final ServeChannel channel;
  // Each tool and job keeps to the connection it was opened on: ids are per connection, and a
  // replacement can hand out the same ones again.
  private ToolClient tools;
  private JobClient jobs;
  private long toolGeneration;
  private long jobGeneration;
  // The connection the host last reported, and whether the channel has ever reported a change.
  private long seenGeneration;
  private boolean generationsReported;
  private final List<Runnable> subscriptions;
  private final Timer moves;
  private final Timer levelCheck;
  private long levelCheckDeadline;
  private boolean levelCheckExpired;
  private Point pendingLevelPick;
  private final Map<Key, Point> queued = new LinkedHashMap<>();
  // A preview carries no sequence. Keep the latest local intent until its exact acknowledgement.
  private final Map<Key, Point> desired = new LinkedHashMap<>();
  private Phase phase = Phase.IDLE;
  private JobPhase jobPhase = JobPhase.IDLE;
  private ToolClient.ToolInfo tool;
  private String session;
  private List<HandlePoint> handles = List.of();
  private List<ToolClient.OverlayMark> overlay = List.of();
  private List<ToolClient.PickState> picks = List.of();
  private List<ToolClient.RangeState> ranges = List.of();
  private final List<Point> drawing = new ArrayList<>();
  private final List<Point> drawingView = java.util.Collections.unmodifiableList(drawing);
  private Span bounds;
  private Point groundCorner;
  private HostDraft hostDraft;
  private CompletedRedraw completedRedraw;
  private List<Point> originalHeight;
  private boolean heightFixed;
  private boolean refusedHeight;
  private MemberValue pickedLevel;
  private Point levelPick;
  private MemberValue footprintGround;
  private java.util.function.BiFunction<Point, Point, Point> footprintGroundAt = (a, b) -> null;
  private String drawingError;
  private LongFunction<CompletableFuture<ToolClient.Session>> reopen;
  private Runnable retryStart;
  private String fileToOpen;
  private Notice notice;
  private java.util.function.BiConsumer<List<Point>, Boolean> finished = (points, edited) -> {};

  public void onFinished(java.util.function.BiConsumer<List<Point>, Boolean> listener) {
    finished = Objects.requireNonNull(listener);
  }

  public boolean heightFixed() {
    return heightFixed;
  }

  @FunctionalInterface
  public interface HeightPrint {
    void print(List<Point> footprint, List<Point> replacement, Consumer<String> done);
  }

  /// What the extension found for a level setting, asked for the corners of the footprint the level
  /// belongs to when that shape is not written yet. Empty means it has not checked, and any level
  /// in the site may be picked.
  @FunctionalInterface
  public interface LevelReach {
    Optional<Contributions.ReachableLevels> of(Optional<Contributions.Footprint> footprint);
  }

  public record FootprintLevel(
      String name, MemberType type, MemberValue initial, LevelReach reach) {
    public FootprintLevel(String name, MemberType type, MemberValue initial) {
      this(name, type, initial, null);
    }

    MemberValue at(long y) {
      return type == MemberType.INTEGER
          ? new MemberValue.IntegerValue(y)
          : new MemberValue.NumberValue(Long.toString(y));
    }
  }

  /// The Y extent a footprint box is written with.
  public record Heights(long floor, long ceiling) {}

  /// @param heights the extent the design's other boxes of this kind have, or null for the whole
  ///   height of the site
  public record Footprint(FootprintLevel level, Long redrawY, Heights heights) {
    public Footprint(FootprintLevel level, Long redrawY) {
      this(level, redrawY, null);
    }
  }

  @FunctionalInterface
  public interface DraftPrint {
    void write(List<Point> points, MemberValue level, Consumer<String> done);
  }

  private record CompletedRedraw(HostDraft draft, List<Point> footprint) {}

  public record HostDraft(
      String title,
      String instructions,
      boolean pickLevel,
      ToolClient.Placement placement,
      List<Point> ghost,
      DraftPrint print,
      HeightPrint heightPrint,
      String finishLabel,
      Footprint footprint,
      LevelReach reach) {
    public HostDraft {
      ghost = List.copyOf(ghost);
    }

    public HostDraft(
        String title,
        String instructions,
        boolean pickLevel,
        ToolClient.Placement placement,
        List<Point> ghost,
        DraftPrint print,
        HeightPrint heightPrint,
        String finishLabel,
        Footprint footprint) {
      this(
          title,
          instructions,
          pickLevel,
          placement,
          ghost,
          print,
          heightPrint,
          finishLabel,
          footprint,
          null);
    }

    public HostDraft(
        String title,
        String instructions,
        boolean pickLevel,
        ToolClient.Placement placement,
        List<Point> ghost,
        java.util.function.BiConsumer<List<Point>, Consumer<String>> print,
        HeightPrint heightPrint,
        String finishLabel) {
      this(
          title,
          instructions,
          pickLevel,
          placement,
          ghost,
          (points, level, done) -> print.accept(points, done),
          heightPrint,
          finishLabel,
          null);
    }

    public HostDraft(
        String title,
        String instructions,
        boolean pickLevel,
        ToolClient.Placement placement,
        List<Point> ghost,
        java.util.function.BiConsumer<List<Point>, Consumer<String>> print,
        HeightPrint heightPrint) {
      this(title, instructions, pickLevel, placement, ghost, print, heightPrint, title);
    }

    public HostDraft(
        String title,
        String instructions,
        boolean pickLevel,
        ToolClient.Placement placement,
        List<Point> ghost,
        java.util.function.BiConsumer<List<Point>, Consumer<String>> print) {
      this(title, instructions, pickLevel, placement, ghost, print, null);
    }

    public HostDraft(
        String title,
        ToolClient.Placement placement,
        List<Point> ghost,
        java.util.function.BiConsumer<List<Point>, Consumer<String>> print) {
      this(title, "", false, placement, ghost, print);
    }
  }

  public HostDraft hostDraft() {
    return hostDraft;
  }

  /// What the extension found for the level being picked now, if it says.
  public Optional<Contributions.ReachableLevels> levelRange() {
    if (hostDraft == null) return Optional.empty();
    if (hostDraft.pickLevel() && hostDraft.reach() != null)
      return hostDraft.reach().of(Optional.empty());
    var level = footprintLevel();
    if (level == null || level.reach() == null || drawing.size() < 2) return Optional.empty();
    var first = drawing.getFirst();
    var last = drawing.getLast();
    return level
        .reach()
        .of(
            Optional.of(
                new Contributions.Footprint(
                    Math.min(first.x(), last.x()),
                    Math.min(first.z(), last.z()),
                    Math.max(first.x(), last.x()),
                    Math.max(first.z(), last.z()))));
  }

  boolean checkingLevelRange() {
    return levelCheck.isRunning();
  }

  /// Whether this pick is saving without an answer from its registered range provider.
  public boolean levelPickCheckTimedOut() {
    return levelCheckExpired;
  }

  private void startLevelCheck() {
    levelCheckDeadline = System.nanoTime() + LEVEL_CHECK_NANOS;
    levelCheck.start();
  }

  private void checkLevelRange() {
    if (!checkingLevelRange()) return;
    var range = levelRange().orElse(null);
    if (range == null && System.nanoTime() - levelCheckDeadline < 0) return;
    levelCheck.stop();
    levelCheckExpired = range == null;
    var point = pendingLevelPick;
    pendingLevelPick = null;
    if (point == null) changed();
    else submitLevelPick(point, range);
  }

  /// "Reachable levels: -61 to -59" or "No level is reachable here: …", or null when the extension
  /// has not checked.
  public String levelRangeText() {
    return levelRange().map(LevelValidation::text).orElse(null);
  }

  /// Why a level cannot be picked, naming what can be, or null when it can.
  public String levelError(long y) {
    return LevelValidation.refusal(y, levelRange().orElse(null));
  }

  public boolean redrawingBox() {
    return hostDraft != null
        && hostDraft.placement() instanceof ToolClient.Box
        && !hostDraft.ghost().isEmpty();
  }

  public boolean drawingFootprint() {
    return hostDraft != null && hostDraft.footprint() != null;
  }

  public FootprintLevel footprintLevel() {
    return drawingFootprint() ? hostDraft.footprint().level() : null;
  }

  public boolean footprintLevelStep() {
    return footprintLevel() != null && drawing.size() == 2;
  }

  public void footprintGroundAt(java.util.function.BiFunction<Point, Point, Point> sample) {
    footprintGroundAt = sample;
  }

  public void refreshFootprintGround() {
    if (!footprintLevelStep() || footprintLevel().initial() != null || pickedLevel != null) return;
    var ground = sampleFootprintGround();
    if (Objects.equals(footprintGround, ground)) return;
    footprintGround = ground;
    changed();
  }

  private MemberValue sampleFootprintGround() {
    var ground = footprintGroundAt.apply(drawing.getFirst(), drawing.getLast());
    return ground == null ? null : footprintLevel().at(ground.y());
  }

  private MemberValue levelValue() {
    if (pickedLevel != null) return pickedLevel;
    var level = footprintLevel();
    if (level.initial() != null) return level.initial();
    return footprintGround;
  }

  public Point levelPick() {
    return levelPick;
  }

  boolean needsFootprintLevelPick() {
    return pickedLevel == null;
  }

  boolean usesGroundFootprintLevel() {
    return pickedLevel == null && footprintLevel().initial() == null && footprintGround != null;
  }

  public String footprintLevelText() {
    return levelText(levelValue());
  }

  boolean usesDefaultFootprintLevel() {
    return pickedLevel == null && footprintLevel().initial() != null;
  }

  public static String levelText(MemberValue level) {
    return switch (level) {
      case MemberValue.IntegerValue integer -> Long.toString(integer.value());
      case MemberValue.NumberValue number -> number.spelling();
      case null, default -> null;
    };
  }

  /// The Y extent of the box a footprint writes: the one the design's boxes of this kind already
  /// have, else the whole height of the site; null when neither is known.
  private Heights footprintHeights() {
    var heights = hostDraft.footprint().heights();
    if (heights != null) return heights;
    return bounds == null ? null : new Heights(bounds.min().y(), bounds.max().y());
  }

  public long footprintY() {
    var redrawY = hostDraft.footprint().redrawY();
    if (redrawY != null) return redrawY;
    if (footprintLevel() != null) {
      var value = levelValue();
      if (value instanceof MemberValue.IntegerValue integer) return integer.value();
      if (value != null) return Math.round(ElementShapes.Level.height(value));
    }
    return groundCorner == null ? 0 : groundCorner.y();
  }

  public boolean heightStep() {
    return placement() instanceof ToolClient.Box
        && drawing.size() == 2
        && !redrawingBox()
        && !drawingFootprint();
  }

  public boolean adjustableHeight() {
    return heightStep() && !heightFixed && !busy();
  }

  public boolean heightOnly() {
    return originalHeight != null;
  }

  public String backReason() {
    if (drawing.isEmpty() || heightOnly() && completedRedraw == null)
      return "There is no earlier drawing step.";
    return unavailableReason("place");
  }

  public boolean writesDesign() {
    return hostDraft != null || host.editsDesign();
  }

  public boolean hasRedrawHeightOffer() {
    return phase == Phase.IDLE && completedRedraw != null;
  }

  public String redrawHeightFacts() {
    var points = completedRedraw.footprint();
    return "Box bottom Y " + points.getFirst().y() + " · Box top Y " + points.getLast().y();
  }

  public void changeHeight() {
    if (!hasRedrawHeightOffer() || !available("begin")) return;
    var redraw = completedRedraw;
    startHeight(
        new HostDraft(
            "Change height (" + redraw.draft().finishLabel().replaceFirst("^Update ", "") + ")",
            "",
            false,
            redraw.draft().placement(),
            List.of(),
            (points, done) -> redraw.draft().heightPrint().print(redraw.footprint(), points, done),
            null,
            redraw.draft().finishLabel()),
        redraw.footprint());
  }

  public void beginHeight(HostDraft draft, List<Point> box) {
    if (!available("begin")) return;
    completedRedraw = null;
    startHeight(draft, box);
  }

  private void startHeight(HostDraft draft, List<Point> box) {
    ownership++;
    hostDraft = draft;
    originalHeight = List.copyOf(box);
    phase = Phase.ACTIVE;
    drawingError = null;
    drawing.addAll(box);
    changed();
  }

  private void returnToRedrawnFootprint() {
    var redraw = completedRedraw;
    endTool();
    completedRedraw = redraw;
    say("Height change cancelled. The redrawn footprint is kept.");
  }

  public void beginDrawing(HostDraft draft) {
    if (!available("begin")) return;
    ownership++;
    completedRedraw = null;
    hostDraft = draft;
    phase = Phase.ACTIVE;
    drawingError = null;
    notice = null;
    if (draft.pickLevel() && draft.reach() != null && levelRange().isEmpty()) startLevelCheck();
    changed();
  }

  public Point groundCorner() {
    return groundCorner;
  }

  public void siteBounds(Span value) {
    if (Objects.equals(bounds, value)) return;
    bounds = value;
    if (placement() instanceof ToolClient.Box && drawing.size() == 2) {
      drawingError = draftBoxError();
      changed();
    }
  }

  private String heightError(long y) {
    if (bounds == null || (y >= bounds.min().y() && y <= bounds.max().y())) return null;
    return "Choose a height from Y " + bounds.min().y() + " to " + bounds.max().y() + ".";
  }

  private String footprintError(Point a, Point b) {
    if (bounds != null
        && (Math.max(a.x(), b.x()) < bounds.min().x()
            || Math.min(a.x(), b.x()) > bounds.max().x()
            || Math.max(a.z(), b.z()) < bounds.min().z()
            || Math.min(a.z(), b.z()) > bounds.max().z()))
      return "The box is outside the site. Pick a corner inside the site.";
    return null;
  }

  private String boxError(Point a, Point b) {
    String reason = footprintError(a, b);
    if (reason == null) reason = heightError(a.y());
    if (reason == null) reason = heightError(b.y());
    return reason != null ? reason : a.y() == b.y() ? "Choose a top above the bottom." : null;
  }

  private String draftBoxError() {
    var first = drawing.getFirst();
    var last = drawing.getLast();
    if (redrawingBox() || drawingFootprint()) return footprintError(first, last);
    if (heightOnly() && first.y() == last.y()) return heightError(first.y());
    return boxError(first, last);
  }

  public String typedPointError(Point point) {
    if (bounds == null) return null;
    var min = bounds.min();
    var max = bounds.max();
    String reason = outside("X", point.x(), min.x(), max.x());
    if (reason == null && !drawingFootprint()) reason = outside("Y", point.y(), min.y(), max.y());
    if (reason == null) reason = outside("Z", point.z(), min.z(), max.z());
    return reason;
  }

  public String typedHeightError(long y) {
    String reason = bounds == null ? null : outside("Y", y, bounds.min().y(), bounds.max().y());
    boolean level = footprintLevelStep() || hostDraft != null && hostDraft.pickLevel();
    return reason == null && level ? levelError(y) : reason;
  }

  private static String outside(String axis, long value, long min, long max) {
    return value >= min && value <= max
        ? null
        : axis + " " + value + " is outside the site, " + min + " to " + max + ".";
  }

  public String drawingError() {
    return drawingError;
  }

  public void drawingError(String reason) {
    drawingError = reason;
    if (notice != null && notice.text().equals(reason)) changed();
    else say(reason);
  }

  public void drawingError(String reason, String actionId) {
    problem(reason, null, actionId);
  }

  public void dismissError() {
    if (!canDismissError()) return;
    drawingError = null;
    retryStart = null;
    fileToOpen = null;
    say("");
  }

  public boolean canDismissError() {
    return phase == Phase.IDLE
        && jobPhase == JobPhase.IDLE
        && (drawingError != null || notice != null);
  }

  public Notice notice() {
    return notice;
  }

  public String fileToOpen() {
    return notice != null && "tools.open-design-file".equals(notice.actionId()) ? fileToOpen : null;
  }

  public void designFileOpened() {
    if (fileToOpen() == null || host.text(fileToOpen) == null) return;
    fileToOpen = null;
    drawingError = null;
    say("");
  }

  public boolean canRetry() {
    if (notice == null || !"tools.retry-drawing".equals(notice.actionId())) return false;
    return retryStart != null
        ? unavailableReason("begin") == null
        : reopen != null && unavailableReason("place") == null;
  }

  public void retry() {
    if (!canRetry()) return;
    if (retryStart != null) retryStart.run();
    else rebase(false);
  }

  public List<Point> drawing() {
    return drawingView;
  }

  public ToolClient.Placement placement() {
    if (hostDraft != null) return hostDraft.placement();
    return tool == null ? null : tool.gesture().orElse(null);
  }

  private void submitLevelPick(Point point, Contributions.ReachableLevels range) {
    var reason = LevelValidation.refusal(point.y(), range);
    if (reason != null) {
      drawingError(reason);
      return;
    }
    drawing.clear();
    drawing.add(point);
    commit();
  }

  public void addCell(Point point) {
    if (!available("place") || placement() == null) return;
    if (hostDraft != null && hostDraft.pickLevel()) {
      pickDraftLevel(point);
      return;
    }
    if (footprintLevelStep()) {
      pickFootprintLevel(point);
      return;
    }
    if (redrawingBox()) {
      redrawCorner(point);
      return;
    }
    if (drawingFootprint() && drawing.size() == 1) {
      oppositeCorner(point);
      return;
    }
    if (heightStep() && !heightFixed) {
      setHeight(point.y(), true);
      return;
    }
    appendCell(point);
  }

  private void appendCell(Point point) {
    if (drawing.size() >= placement().max()) {
      say("Remove a point before adding another.");
      return;
    }
    if (placement() instanceof ToolClient.Box) {
      String reason = drawingFootprint() ? null : heightError(point.y());
      if (reason == null && !drawing.isEmpty()) reason = footprintError(drawing.getFirst(), point);
      if (reason != null) {
        drawingError(reason);
        return;
      }
      if (drawing.isEmpty()) groundCorner = point;
    }
    drawingError = null;
    drawing.add(point);
    say(
        placement() instanceof ToolClient.Box && drawing.size() == 1
            ? "Place the opposite corner."
            : drawing.size() + (drawing.size() == 1 ? " point placed." : " points placed."));
  }

  private void pickFootprintLevel(Point point) {
    var reason = heightError(point.y());
    if (reason == null) reason = levelError(point.y());
    if (reason != null) {
      drawingError(reason);
      return;
    }
    pickedLevel = footprintLevel().at(point.y());
    levelPick = point;
    drawingError = null;
    changed();
  }

  private void pickDraftLevel(Point point) {
    if (pendingLevelPick != null) return;
    var range = levelRange().orElse(null);
    if (range == null && hostDraft.reach() != null && !levelCheckExpired) {
      pendingLevelPick = point;
      drawingError = null;
      if (!checkingLevelRange()) startLevelCheck();
      changed();
      return;
    }
    levelCheck.stop();
    if (range != null) levelCheckExpired = false;
    submitLevelPick(point, range);
  }

  public void setHeight(long y, boolean fixed) {
    if (!adjustableHeight() || !available("place")) return;
    var last = drawing.getLast();
    long base = drawing.getFirst().y();
    String reason = heightError(y);
    if (reason == null && (heightOnly() ? y < base : y <= base))
      reason = "Choose a top above the bottom.";
    refusedHeight = reason != null;
    if (reason != null) {
      if (!reason.equals(drawingError)) drawingError(reason);
      return;
    }
    if (y == last.y() && drawingError == null && !fixed) return;
    if (y != last.y()) drawing.set(1, new Point(last.x(), y, last.z()));
    drawingError = null;
    heightFixed = fixed;
    changed();
  }

  public void adjustBoxEdge(boolean bottom, long y) {
    if (!adjustableHeight()) return;
    var first = drawing.getFirst();
    var last = drawing.getLast();
    int index = (first.y() <= last.y()) == bottom ? 0 : 1;
    var current = drawing.get(index);
    long other = drawing.get(1 - index).y();
    String reason = heightError(y);
    if (reason == null && ((bottom ? y > other : y < other) || y == other && !heightOnly()))
      reason = bottom ? "Choose a bottom below the top." : "Choose a top above the bottom.";
    refusedHeight = reason != null;
    if (reason != null) {
      if (!reason.equals(drawingError)) drawingError(reason);
      return;
    }
    if (current.y() == y && drawingError == null) return;
    drawing.set(index, new Point(current.x(), y, current.z()));
    drawingError = null;
    changed();
  }

  public void nudgeBoxEdge(boolean bottom, int delta) {
    if (!adjustableHeight()) return;
    long a = drawing.getFirst().y(), b = drawing.getLast().y();
    long y = bottom ? Math.min(a, b) : Math.max(a, b);
    if (delta > 0 ? y < Long.MAX_VALUE : y > Long.MIN_VALUE) adjustBoxEdge(bottom, y + delta);
  }

  private void redrawCorner(Point point) {
    var old = hostDraft.ghost();
    if (drawing.isEmpty()) {
      groundCorner = point;
      drawingError = null;
      drawing.add(new Point(point.x(), old.getFirst().y(), point.z()));
      say("Place the opposite corner.");
    } else if (drawing.size() == 1) {
      String reason = footprintError(drawing.getFirst(), point);
      if (reason != null) {
        drawingError(reason);
        return;
      }
      drawing.add(new Point(point.x(), old.getLast().y(), point.z()));
      drawingError = null;
      changed();
    }
  }

  /// A box drawn with two clicks gets a band around the ground the clicks landed on, not the site's
  /// whole height: a full height box reaches bedrock and anything built far above.
  public void oppositeCorner(Point point) {
    if (!available("place") || drawing.size() != 1) return;
    if (redrawingBox()) {
      redrawCorner(point);
      return;
    }
    var first = drawing.getFirst();
    String reason = footprintError(first, point);
    if (reason == null && !drawingFootprint()) reason = heightError(point.y());
    if (reason != null) {
      drawingError(reason);
      return;
    }
    long groundMin = Math.min(first.y(), point.y());
    long groundMax = Math.max(first.y(), point.y());
    long floor = Math.max(Long.MIN_VALUE + BOX_BELOW_GROUND, groundMin) - BOX_BELOW_GROUND;
    long top = Math.min(Long.MAX_VALUE - BOX_ABOVE_GROUND, groundMax) + BOX_ABOVE_GROUND;
    var heights = drawingFootprint() ? footprintHeights() : null;
    if (heights != null) {
      floor = heights.floor();
      top = heights.ceiling();
    } else if (bounds != null && !drawingFootprint()) {
      floor = Math.max(floor, bounds.min().y());
      top = Math.min(top, bounds.max().y());
    }
    if (floor != first.y()) drawing.set(0, new Point(first.x(), floor, first.z()));
    var last = new Point(point.x(), top, point.z());
    if (drawingFootprint()) {
      drawing.add(last);
      if (footprintLevelStep() && footprintLevel().initial() == null)
        footprintGround = sampleFootprintGround();
      drawingError = null;
      changed();
    } else addCell(last);
  }

  public String boxDimensionsError(long width, long length) {
    if (width < 1) return "Width must be at least 1 block.";
    if (length < 1) return "Length must be at least 1 block.";
    if (!(placement() instanceof ToolClient.Box) || drawing.isEmpty())
      return "Choose a first corner before setting the box size.";
    Point first = drawing.getFirst();
    Point current = drawing.size() > 1 ? drawing.getLast() : first;
    Point next;
    try {
      next =
          new Point(
              Math.addExact(first.x(), width - 1),
              current.y(),
              Math.addExact(first.z(), length - 1));
    } catch (ArithmeticException overflow) {
      return "The box size is outside the coordinate range.";
    }
    String reason = typedPointError(next);
    if (reason == null) reason = footprintError(first, next);
    return reason;
  }

  public boolean setBoxDimensions(long width, long length) {
    if (!available("place")) return false;
    String reason = boxDimensionsError(width, length);
    if (reason != null) {
      drawingError(reason);
      return false;
    }
    var first = drawing.getFirst();
    var current = drawing.size() > 1 ? drawing.getLast() : first;
    var next = new Point(first.x() + width - 1, current.y(), first.z() + length - 1);
    if (drawing.size() == 1) {
      oppositeCorner(next);
      return drawing.size() > 1;
    }
    if (current.equals(next) && drawingError == null) return true;
    drawing.set(1, next);
    drawingError = null;
    refusedHeight = false;
    if (footprintLevelStep()) {
      pickedLevel = null;
      levelPick = null;
      if (footprintLevel().initial() == null) footprintGround = sampleFootprintGround();
    }
    changed();
    return true;
  }

  public void removeCell() {
    if (backReason() != null) return;
    if (heightOnly()) {
      returnToRedrawnFootprint();
      return;
    }
    drawingError = null;
    refusedHeight = false;
    if (drawing.size() == 2 && groundCorner != null && !redrawingBox())
      drawing.set(0, groundCorner);
    heightFixed = false;
    pickedLevel = null;
    levelPick = null;
    footprintGround = null;
    drawing.removeLast();
    say("Last point removed.");
  }

  private List<Point> gesturePoints() {
    if (!(placement() instanceof ToolClient.Box)) return List.copyOf(drawing);
    Point a = drawing.getFirst(), b = drawing.getLast();
    var heights = drawingFootprint() && !redrawingBox() ? footprintHeights() : null;
    long floor = heights != null ? heights.floor() : Math.min(a.y(), b.y());
    long ceiling = heights != null ? heights.ceiling() : Math.max(a.y(), b.y());
    return List.of(
        new Point(Math.min(a.x(), b.x()), floor, Math.min(a.z(), b.z())),
        new Point(Math.max(a.x(), b.x()), ceiling, Math.max(a.z(), b.z())));
  }

  private void finishDrawing(boolean retried) {
    if (session == null || !Objects.equals(baseline, host.text(path))) {
      rebase(true);
      return;
    }
    phase = Phase.CHANGING;
    drawingError = null;
    long owner = ownership;
    var points = gesturePoints();
    changed();
    tools
        .place(session, placement(), points)
        .whenComplete((preview, failure) ->
            onEdt(() -> {
              if (!owns(owner)) return;
              if (failure != null) {
                refusedDrawing(failure, retried);
                return;
              }
              commitWorker(points, retried);
            }));
  }

  private void refusedDrawing(Throwable failure, boolean retried) {
    if (!Objects.equals(baseline, host.text(path))
        || (!retried && unwrap(failure) instanceof ServeError.ContentModified)) {
      rebase(true);
    } else {
      phase = Phase.ACTIVE;
      fail("The drawing wasn’t saved. Check the draft before finishing again.", failure, null);
    }
  }

  // A gesture belongs to the text it started against. Never apply an edit with stale ranges.
  private void rebase(boolean finish) {
    phase = Phase.STARTING;
    drawingError = null;
    long owner = ++ownership, connection = connectionOwnership;
    var old = session;
    session = null;
    say("Updating drawing…");
    var client = tools;
    var cancelled = old == null ? CompletableFuture.completedFuture(null) : client.cancel(old);
    cancelled.whenComplete((unused, cancellation) ->
        onEdt(() -> {
          if (!owns(owner)) return;
          baseline = host.text(path);
          if (baseline == null) {
            phase = Phase.ACTIVE;
            fileToOpen = path;
            problem(
                "The drawing can’t be saved while " + path + " is closed.",
                null,
                "tools.open-design-file");
            return;
          }
          reopen
              .apply(owner)
              .whenComplete((fresh, failure) ->
                  onEdt(() -> {
                    if (!owns(owner)) {
                      if (fresh != null && connection == connectionOwnership)
                        client.cancel(fresh.session());
                      return;
                    }
                    if (failure != null) {
                      phase = Phase.ACTIVE;
                      reopenFailed(
                          "Studio couldn’t reopen the drawing. Your draft is still here.", failure);
                      return;
                    }
                    session = fresh.session();
                    handles = fresh.handles();
                    overlay = fresh.overlay();
                    picks = fresh.picks();
                    ranges = fresh.ranges();
                    if (finish) finishDrawing(true);
                    else {
                      phase = Phase.ACTIVE;
                      say("");
                    }
                  }));
        }));
  }

  private void reopenFailed(String fallback, Throwable failure) {
    if (unwrap(failure) instanceof ReopenRefused refusal) {
      problem(refusal.getMessage(), null, "tools.retry-drawing");
    } else {
      fail(fallback, failure, "tools.retry-drawing");
    }
  }

  private static final class ReopenRefused extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    ReopenRefused(String message) {
      super(message);
    }
  }

  private String path;
  private String baseline;
  private String message = "";
  private String job;
  private JobClient.Result jobResult;
  private boolean cancelJobRequested;
  private boolean closed;
  private long ownership;
  private long jobOwnership;
  private final List<Runnable> listeners = new ArrayList<>();
  private volatile long connectionOwnership;

  public ToolSession(ServeChannel channel, Host host) {
    requireEdt();
    this.host = host;
    this.channel = channel;
    toolGeneration = jobGeneration = seenGeneration = channel.generation();
    tools = new ToolClient(pinned(toolGeneration));
    jobs = new JobClient(pinned(jobGeneration));
    moves = new Timer(16, event -> flushMoves());
    moves.setRepeats(false);
    levelCheck = new Timer(80, event -> checkLevelRange());
    // Each notification comes with the connection it was read from. Ids are per connection, so
    // one from another connection than the tool's or job's is not about them.
    subscriptions =
        List.of(
            new ToolClient(channel)
                .subscribePreviewWithGeneration(
                    (preview, arrived) ->
                        notification(() -> {
                          if (arrived == toolGeneration) preview(preview);
                        }),
                    failure -> notification(() -> notificationFailure(failure))),
            new JobClient(channel)
                .subscribeProgressWithGeneration(
                    (progress, arrived) ->
                        notification(() -> {
                          if (arrived == jobGeneration) progress(progress);
                        }),
                    failure -> notification(() -> notificationFailure(failure))),
            channel.subscribeWithGeneration(
                "ae/worker/stopped",
                (stopped, arrived) -> notification(() -> workerStopped(stopped, arrived))));
  }

  private ServeChannel pinned(long generation) {
    return ServeChannel.pinned(channel, generation, () -> onEdt(() -> connectionLost(generation)));
  }

  /// Ends what was opened on `generation` once it is found replaced, as [#connectionChanged] does
  /// when the host notices. A message for it was just refused or dropped, and the host may not have
  /// looked yet.
  private void connectionLost(long generation) {
    if (closed) return;
    long now = channel.generation();
    if (now == generation) return;
    boolean tool = toolActive() && toolGeneration == generation;
    boolean job = jobPhase != JobPhase.IDLE && jobGeneration == generation;
    if (tool || job) end(CONNECTION_CHANGED, toolGeneration != now, jobGeneration != now);
  }

  private boolean toolActive() {
    return phase != Phase.IDLE || hasRedrawHeightOffer();
  }

  public void onChange(Runnable listener) {
    requireEdt();
    listeners.add(Objects.requireNonNull(listener));
  }

  public ToolClient.ToolInfo tool() {
    requireEdt();
    return tool;
  }

  public String session() {
    requireEdt();
    return session;
  }

  public List<HandlePoint> handles() {
    requireEdt();
    return handles;
  }

  public List<ToolClient.OverlayMark> overlay() {
    requireEdt();
    return overlay;
  }

  public List<ToolClient.PickState> picks() {
    requireEdt();
    return picks;
  }

  public List<ToolClient.RangeState> ranges() {
    requireEdt();
    return ranges;
  }

  public String message() {
    requireEdt();
    return message;
  }

  public boolean busy() {
    requireEdt();
    return (phase != Phase.IDLE && phase != Phase.ACTIVE) || jobPhase != JobPhase.IDLE;
  }

  public String job() {
    requireEdt();
    return job;
  }

  public boolean jobPending() {
    requireEdt();
    return jobPhase != JobPhase.IDLE;
  }

  public JobClient.Result jobResult() {
    requireEdt();
    return jobResult;
  }

  /// Null means available. A pending start also owns the single worker slot.
  public String unavailableReason(String operation) {
    requireEdt();
    if (closed) return "This tool is closed.";
    if (operation.equals("cancel-job")) {
      if (jobPhase == JobPhase.IDLE) return "No tool job is running.";
      return cancelJobRequested ? "Wait for the tool job to stop." : null;
    }
    if (jobPhase != JobPhase.IDLE) return "Wait for the extension job to finish.";
    return switch (operation) {
      case "begin", "scratch", "job" ->
          phase == Phase.IDLE ? null : "Finish or cancel the current edit first.";
      case "switch" ->
          phase == Phase.IDLE || phase == Phase.ACTIVE
              ? null
              : "Wait for the tool operation to finish.";
      case "cancel" ->
          switch (phase) {
            case IDLE -> hasRedrawHeightOffer() ? null : "No tool session is open.";
            case CANCELLING -> "Cancelling the edit.";
            case APPLYING -> "Saving the edit to the design file.";
            default -> null;
          };
      case "commit" ->
          placement() != null && drawing.size() < placement().min()
              ? "Place at least " + placement().min() + " points first."
              : footprintLevelStep() && levelValue() == null
                  ? "No ground is loaded at the centre of this footprint."
                  : unavailableReason("move");
      case "move", "insert", "remove", "pick", "range", "place" ->
          phase == Phase.ACTIVE
              ? null
              : phase == Phase.IDLE
                  ? "No tool session is open."
                  : "Wait for the tool operation to finish.";
      default -> throw new IllegalArgumentException("Unknown tool operation: " + operation);
    };
  }

  public void begin(ToolClient.ToolInfo info, Target target) {
    begin(info, target, false);
  }

  private void begin(ToolClient.ToolInfo info, Target target, boolean refresh) {
    if (!available("begin")) return;
    String text = host.text(target.path());
    if (text == null) {
      say("Open the design file before starting a tool.");
      return;
    }
    long owner = start(info, target.path(), text);
    if (!owns(owner)) return;
    Runnable restart = () -> begin(info, target, true);
    retryStart = restart;
    reopen = attempt -> beginCurrent(attempt, info, target);
    begun(
        owner,
        connectionOwnership,
        refresh ? reopen.apply(owner) : tools.begin(info.component(), info.name(), target),
        restart,
        false);
  }

  /// A bound draft can only reopen as a bound edit. Read its shape in the same snapshot as the new
  /// address, then check both the attempt and the binding again before sending begin.
  private CompletableFuture<ToolClient.Session> beginCurrent(
      long owner, ToolClient.ToolInfo info, Target original) {
    var current = host.currentTarget(original);
    if (current == null)
      return CompletableFuture.failedFuture(
          new ReopenRefused("Studio couldn’t find the original element in the checked design."));
    var client = tools;
    if (!(info.gesture().orElse(null) instanceof ToolClient.Sequence)
        || current.snapshot().isEmpty()
        || current.equals(original)) return client.begin(info.component(), info.name(), current);
    String snapshot = current.snapshot().orElseThrow();
    return new WorkspaceClient(pinned(toolGeneration))
        .members(current.path(), current.start(), snapshot)
        .thenComposeAsync(
            members -> {
              if (!owns(owner)) return CompletableFuture.failedFuture(new CancellationException());
              if (!current.equals(host.currentTarget(original))
                  || !snapshot.equals(members.retained().snapshot()))
                throw new ReopenRefused("The design changed again. Retry the drawing.");
              if (DrawingShape.read(members).filter(shape -> !shape.accepts(info)).isPresent())
                throw new ReopenRefused(
                    members.element().name()
                        + " changed shape. Choose a tool for its current shape.");
              return client.begin(info.component(), info.name(), current);
            },
            ToolSession::onEdt);
  }

  public void scratch(
      ToolClient.ToolInfo info, String path, String kind, String name, String snapshot) {
    if (!available("scratch")) return;
    if (!org.assemblyengine.studio.contracts.DesignFiles.acceptsElements(
        java.nio.file.Path.of(path))) {
      say("Open a design file other than site.ae before drawing.");
      return;
    }
    String text = host.text(path);
    if (text == null) {
      say("Open the design file before starting a tool.");
      return;
    }
    long owner = start(info, path, text);
    if (!owns(owner)) return;
    Runnable restart = () -> scratch(info, path, kind, name, null);
    retryStart = restart;
    reopen = attempt -> tools.scratch(info.component(), info.name(), path, kind, name, null);
    begun(
        owner,
        connectionOwnership,
        tools.scratch(info.component(), info.name(), path, kind, name, snapshot),
        restart,
        true);
  }

  private long start(ToolClient.ToolInfo info, String file, String text) {
    long owner = ++ownership;
    toolGeneration = channel.generation();
    tools = new ToolClient(pinned(toolGeneration));
    completedRedraw = null;
    tool = info;
    path = file;
    baseline = text;
    phase = Phase.STARTING;
    drawingError = null;
    notice = null;
    fileToOpen = null;
    message = "";
    changed();
    return owner;
  }

  private void begun(
      long owner,
      long connection,
      CompletableFuture<ToolClient.Session> request,
      Runnable restart,
      boolean scratch) {
    var client = tools;
    request.whenComplete((begun, failure) ->
        onEdt(() -> {
          if (!owns(owner)) {
            if (begun != null && connection == connectionOwnership) client.cancel(begun.session());
            return;
          }
          if (failure != null) {
            endTool();
            var cause = unwrap(failure);
            if (scratch
                && cause instanceof ServeError error
                && error.getMessage().equals("Invalid params")) {
              fail("The tool couldn’t start on a new element.", cause, "go.element");
            } else {
              retryStart = restart;
              reopenFailed("The tool couldn’t start.", cause);
            }
            return;
          }
          retryStart = null;
          session = begun.session();
          handles = begun.handles();
          overlay = begun.overlay();
          picks = begun.picks();
          ranges = begun.ranges();
          phase = Phase.ACTIVE;
          say(
              switch (placement()) {
                case ToolClient.Box box ->
                    "Place two opposite corners in 3D or Top, or enter coordinates.";
                case ToolClient.Sequence sequence ->
                    "Place points in 3D or Top, or enter coordinates.";
                case null -> "";
              });
        }));
  }

  public String drawingProgress(String title) {
    return switch (phase) {
      case STARTING -> drawing.isEmpty() ? "Starting " + title + "…" : "Reopening the drawing…";
      case COMMITTING ->
          host.editsDesign() ? "Preparing the edit to " + path + "…" : "Finishing " + title + "…";
      case APPLYING -> path == null ? "Saving the drawing…" : "Saving the edit to " + path + "…";
      default -> null;
    };
  }

  public void move(String handle, long index, Point candidate) {
    if (!available("move")) return;
    HandlePoint current = point(handle, index);
    HandleSpec spec = spec(handle);
    if (current == null || spec == null) {
      problem("That point is no longer available. Select another point.", null, null);
      return;
    }
    Point position = ToolConstraints.constrain(spec, current, candidate);
    if (position.equals(current.position())) return;
    var key = new Key(handle, index);
    desired.put(key, position);
    queued.put(key, position);
    var updated = new ArrayList<>(handles);
    updated.set(
        handles.indexOf(current), new HandlePoint(handle, index, position, current.range()));
    handles = List.copyOf(updated);
    if (notice != null && "tools.coordinates".equals(notice.actionId())) {
      notice = null;
      message = "";
      drawingError = null;
    }
    if (!moves.isRunning()) moves.start();
    changed();
  }

  private boolean flushMoves() {
    moves.stop();
    long owner = ownership;
    var iterator = queued.entrySet().iterator();
    while (iterator.hasNext()) {
      var entry = iterator.next();
      if (!tools.move(session, entry.getKey().handle(), entry.getKey().index(), entry.getValue())) {
        // A move refused because its connection was replaced has already ended the tool.
        if (!owns(owner)) return false;
        problem("The point couldn’t be sent to the engine. Wait for it to reconnect.", null, null);
        return false;
      }
      iterator.remove();
    }
    return true;
  }

  public void insert(String handle, long index, Point position) {
    if (!available("insert")) return;
    if (!flushMoves()) return;
    phase = Phase.CHANGING;
    long owner = ownership;
    handled(
        owner,
        tools.insert(session, handle, index, position),
        "The point wasn’t added. Check the coordinates and enter them again.",
        null);
  }

  public void remove(String handle, long index) {
    if (!available("remove")) return;
    if (!flushMoves()) return;
    phase = Phase.CHANGING;
    long owner = ownership;
    handled(
        owner,
        tools.remove(session, handle, index),
        "The point wasn’t removed. Select a point that is still in the preview.",
        null);
  }

  public void pick(String name, List<String> elements) {
    pick(name, elements, null);
  }

  public void pick(String name, List<String> elements, Runnable accepted) {
    if (!available("pick")) return;
    if (name == null
        || !name.matches("[a-z][a-z0-9_]*")
        || elements == null
        || elements.stream()
            .anyMatch(element -> element == null || !element.matches("[a-z][a-z0-9_]*"))) {
      problem(
          "The tool couldn’t use that selection. Select the elements again.",
          "Invalid params",
          null);
      return;
    }
    var spec = picks.stream().filter(pick -> pick.name().equals(name)).findFirst();
    if (spec.isEmpty()) {
      problem("The tool no longer offers " + name + ". Choose another selection.", null, null);
      return;
    }
    if (elements.size() < spec.get().min() || elements.size() > spec.get().max()) {
      problem(
          "Choose " + spec.get().min() + " to " + spec.get().max() + " elements for " + name + ".",
          null,
          null);
      return;
    }
    var seen = new java.util.HashSet<String>();
    for (String element : elements) {
      if (!seen.add(element)) {
        problem(element + " is already selected. Choose a different element.", null, null);
        return;
      }
    }
    if (!flushMoves()) return;
    phase = Phase.CHANGING;
    handled(
        ownership,
        tools.pick(session, name, elements),
        "The selection didn’t change. Check the selected elements and preview again.",
        accepted);
  }

  public void range(String name, String from, String to) {
    if (!available("range")) return;
    if (name == null || !name.matches("[a-z][a-z0-9_]*") || from == null || to == null) {
      problem("The tool couldn’t use that range. Enter both endpoints.", "Invalid params", null);
      return;
    }
    if (ranges.stream().noneMatch(range -> range.name().equals(name))) {
      problem("The tool no longer offers " + name + ". Choose another range.", null, null);
      return;
    }
    ExactNumber first;
    ExactNumber last;
    try {
      first = ExactNumber.parse(from);
    } catch (IllegalArgumentException invalid) {
      problem("Enter a number for From in " + name + ".", null, null);
      return;
    }
    try {
      last = ExactNumber.parse(to);
    } catch (IllegalArgumentException invalid) {
      problem("Enter a number for To in " + name + ".", null, null);
      return;
    }
    if (first.compareTo(last) > 0) {
      problem("In " + name + ", enter a To value at or above From.", null, null);
      return;
    }
    if (!flushMoves()) return;
    phase = Phase.CHANGING;
    handled(
        ownership,
        tools.range(session, name, from, to),
        "The range didn’t change. Check both endpoints and preview again.",
        null);
  }

  private void handled(
      long owner, CompletableFuture<ToolClient.State> request, String refusal, Runnable accepted) {
    // A request refused because its connection was replaced has already ended the tool and said
    // why, which clearing the message here would hide.
    if (!owns(owner)) return;
    notice = null;
    message = "";
    changed();
    request.whenComplete((state, failure) ->
        onEdt(() -> {
          if (!owns(owner)) return;
          phase = Phase.ACTIVE;
          if (failure == null) {
            // Every gesture is a move barrier, and its reply owns the resulting geometry.
            desired.clear();
            handles = state.handles();
            overlay = state.overlay();
            state.picks().ifPresent(value -> picks = value);
            state.ranges().ifPresent(value -> ranges = value);
          }
          if (failure == null) say("");
          else fail(refusal, failure, null);
          if (failure == null && accepted != null) accepted.run();
        }));
  }

  private void preview(ToolClient.Preview preview) {
    if (closed || phase != Phase.ACTIVE || !Objects.equals(session, preview.session())) return;
    var updated = new ArrayList<HandlePoint>(preview.handles().size());
    for (var point : preview.handles()) {
      var key = new Key(point.handle(), point.index());
      Point pending = desired.get(key);
      if (pending != null && !queued.containsKey(key) && pending.equals(point.position())) {
        desired.remove(key);
        pending = null;
      }
      updated.add(
          pending == null
              ? point
              : new HandlePoint(point.handle(), point.index(), pending, point.range()));
    }
    handles = List.copyOf(updated);
    // An old preview must not paint an overlay for a move superseded by local intent.
    if (desired.isEmpty()) overlay = preview.overlay();
    changed();
  }

  public void commit() {
    if (!available("commit")) return;
    if (placement() instanceof ToolClient.Box) {
      String reason = refusedHeight ? drawingError : draftBoxError();
      if (reason != null) {
        drawingError(reason);
        return;
      }
    }
    if (hostDraft != null) {
      commitHostDraft();
      return;
    }
    if (placement() != null) {
      if (flushMoves()) finishDrawing(false);
      return;
    }
    if (!Objects.equals(baseline, host.text(path))) {
      cancelTool(EDIT_NOT_APPLIED);
      return;
    }
    if (!flushMoves()) return;
    commitWorker(List.of(), false);
  }

  private void commitHostDraft() {
    var level = footprintLevelStep() ? levelValue() : null;
    if (level != null) {
      String reason = LevelValidation.refusal(level, levelRange().orElse(null));
      if (reason != null) {
        drawingError(reason);
        return;
      }
    }
    var points = gesturePoints();
    if (heightOnly() && points.equals(originalHeight)) {
      endTool();
      say("Drawing finished.");
      return;
    }
    phase = Phase.APPLYING;
    drawingError = null;
    long owner = ownership;
    var draft = hostDraft;
    changed();
    draft
        .print()
        .write(
            points,
            level,
            reason ->
                onEdt(() -> {
                  if (!owns(owner)) return;
                  if (reason == null) {
                    endTool();
                    if (draft.heightPrint() != null)
                      completedRedraw = new CompletedRedraw(draft, points);
                    say("");
                  } else {
                    phase = Phase.ACTIVE;
                    drawingError(reason);
                  }
                }));
  }

  private void commitWorker(List<Point> points, boolean retried) {
    phase = Phase.COMMITTING;
    long owner = ownership;
    String committing = session;
    say(drawingProgress("the tool"));
    if (!owns(owner)) return;
    tools
        .commit(committing)
        .whenComplete((edit, failure) ->
            onEdt(() -> {
              if (!owns(owner)) return;
              if (!workerCommitReady(points, retried, committing, failure)) return;
              phase = Phase.APPLYING;
              session = null;
              handles = List.of();
              overlay = List.of();
              picks = List.of();
              ranges = List.of();
              String originalText = baseline;
              desired.clear();
              say(drawingProgress("the tool"));
              try {
                if (edit.changes().isEmpty() || !host.editsDesign()) {
                  finished.accept(points, false);
                  endTool();
                  say("");
                  return;
                }
                host.apply(
                    edit,
                    refusal ->
                        onEdt(() -> finishWorkerApply(owner, points, originalText, refusal)));
              } catch (RuntimeException failed) {
                if (!owns(owner)) return;
                endTool();
                fail("Studio couldn’t save the edit to the design file.", failed, null);
              }
            }));
  }

  private void finishWorkerApply(
      long owner, List<Point> points, String originalText, String refusal) {
    if (!owns(owner)) return;
    if (refusal != null && !points.isEmpty()) {
      if (!Objects.equals(baseline, host.text(path))) rebase(true);
      else {
        phase = Phase.ACTIVE;
        drawingError(refusal);
      }
      return;
    }
    if (refusal == null && !points.isEmpty())
      finished.accept(points, !Objects.equals(originalText, host.text(path)));
    endTool();
    if (refusal == null) say("");
    else problem(refusal, null, null);
  }

  private boolean workerCommitReady(
      List<Point> points, boolean retried, String committing, Throwable failure) {
    if (failure != null) {
      if (!points.isEmpty()) {
        session = null;
        refusedDrawing(failure, retried);
        return false;
      }
      endTool();
      tools.cancel(committing);
      if (unwrap(failure) instanceof ServeError.ContentModified) say(EDIT_NOT_APPLIED);
      else fail("The edit wasn’t saved to the design file.", failure, null);
      return false;
    }
    if (!Objects.equals(baseline, host.text(path))) {
      if (!points.isEmpty()) {
        session = null;
        rebase(true);
        return false;
      }
      endTool();
      say(EDIT_NOT_APPLIED);
      return false;
    }
    return true;
  }

  public void cancel() {
    if (!available("cancel")) return;
    if (phase == Phase.IDLE && hasRedrawHeightOffer()) {
      completedRedraw = null;
      changed();
      return;
    }
    cancelTool("Tool cancelled.");
  }

  public void switchTool(Runnable activate) {
    if (!available("switch")) return;
    if (phase == Phase.IDLE) activate.run();
    else cancelTool("Tool cancelled.", activate);
  }

  private void cancelTool(String reason) {
    cancelTool(reason, null);
  }

  private void cancelTool(String reason, Runnable activate) {
    flushMoves();
    String cancelling = session;
    endTool();
    if (cancelling == null) {
      say(reason);
      if (activate != null) activate.run();
      return;
    }
    phase = Phase.CANCELLING;
    long owner = ownership;
    say("Cancelling tool...");
    tools
        .cancel(cancelling)
        .whenComplete((nothing, failure) ->
            onEdt(() -> {
              if (!owns(owner)) return;
              endTool();
              if (failure != null)
                fail("Studio ended the edit but couldn’t confirm the tool stopped.", failure, null);
              else {
                say(reason);
                if (activate != null) activate.run();
              }
            }));
  }

  private java.util.function.BiConsumer<JobClient.BoundStart, JobClient.Solver> jobStarted =
      (start, solver) -> {};

  public void onJobStarted(
      java.util.function.BiConsumer<JobClient.BoundStart, JobClient.Solver> listener) {
    jobStarted = listener;
  }

  public void runJob(JobClient.Solver solver, Target target) {
    if (!available("job")) return;
    completedRedraw = null;
    long owner = ++jobOwnership;
    jobPhase = JobPhase.STARTING;
    job = null;
    jobResult = null;
    cancelJobRequested = false;
    say("Starting job...");
    if (!ownsJob(owner)) return;
    long connection = connectionOwnership;
    jobGeneration = channel.generation();
    var client = jobs = new JobClient(pinned(jobGeneration));
    client
        .startForReview(solver.component(), solver.name(), target)
        .whenComplete((started, failure) ->
            onEdt(() -> {
              if (!ownsJob(owner)) {
                if (started != null && connection == connectionOwnership)
                  client.cancel(started.started().job());
                return;
              }
              if (failure != null) {
                endJob();
                fail("The job couldn’t start.", failure, null);
                return;
              }
              job = started.started().job();
              jobStarted.accept(started, solver);
              jobPhase = JobPhase.RUNNING;
              say(cancelJobRequested ? "Cancelling job..." : "Job running.");
              if (!ownsJob(owner)) return;
              if (cancelJobRequested && jobPhase != JobPhase.CANCELLING) sendJobCancel(owner);
              if (!ownsJob(owner)) return;
              client
                  .result(started.started().job())
                  .whenComplete((result, failed) ->
                      onEdt(() -> {
                        if (!ownsJob(owner)) return;
                        if (failed != null) {
                          fail(
                              "Studio couldn’t read the result. The job may still be running.",
                              failed,
                              "tools.cancel-job");
                          return;
                        }
                        jobResult = result;
                        endJob();
                        say(resultMessage(result));
                      }));
            }));
  }

  public void cancelJob() {
    if (!available("cancel-job")) return;
    cancelJobRequested = true;
    say("Cancelling job...");
    if (job != null) sendJobCancel(jobOwnership);
  }

  private void sendJobCancel(long owner) {
    jobPhase = JobPhase.CANCELLING;
    jobs.cancel(job)
        .whenComplete((nothing, failure) ->
            onEdt(() -> {
              if (!ownsJob(owner)) return;
              if (failure != null) {
                cancelJobRequested = false;
                jobPhase = JobPhase.RUNNING;
                fail("Studio couldn’t cancel the job.", failure, "tools.cancel-job");
              } else {
                // The result request still owns the report, but cancel has ended the work.
                jobPhase = JobPhase.IDLE;
                job = null;
                cancelJobRequested = false;
                say("Job cancelled.");
              }
            }));
  }

  private void progress(JobClient.Progress progress) {
    if (closed || jobPhase == JobPhase.IDLE || !Objects.equals(job, progress.job())) return;
    if (cancelJobRequested) return;
    say(
        "Job progress: "
            + progress.done()
            + (progress.total().isPresent() ? " / " + progress.total().getAsLong() : "")
            + ".");
  }

  private static String resultMessage(JobClient.Result result) {
    String summary = result.report().summary();
    String outcome =
        switch (result.outcome()) {
          case DONE -> "Job done.";
          case STOPPED -> "Job stopped.";
          case FAILED -> "Job failed.";
          case CANCELLED -> "Job cancelled.";
        };
    String refused =
        result.refused().map(reason -> " Edit unavailable: " + reason + ".").orElse("");
    return outcome + (summary.isEmpty() ? "" : " " + summary) + refused;
  }

  private void workerStopped(Map<String, Object> params, long arrived) {
    if (closed) return;
    if (!validWorkerStop(params)) {
      problem(
          "Studio couldn’t tell whether the tool or job stopped.",
          "ae/worker/stopped: " + Json.encode(params),
          null);
      return;
    }
    String reason = (String) params.get("reason");
    var sessions = (List<?>) params.get("sessions");
    var stoppedJobs = (List<?>) params.get("jobs");
    // Ids are per connection, so a stop read from another one says nothing about these.
    boolean toolStopped = workerToolStopped(arrived, sessions);
    boolean jobStopped =
        arrived == jobGeneration
            && (jobPhase == JobPhase.STARTING || (job != null && stoppedJobs.contains(job)));
    if (toolStopped) {
      if (placement() != null && !drawing.isEmpty()) {
        keepDraft("The drawing tool stopped. Your draft hasn’t been saved.", reason);
        return;
      }
      var restart = retryStart;
      endTool();
      if (restart != null) {
        retryStart = restart;
        problem("The tool couldn’t start.", reason, "tools.retry-drawing");
        return;
      }
    }
    if (jobStopped) endJob();
    if (toolStopped) problem("The tool stopped. The edit wasn’t saved.", reason, null);
    else if (jobStopped) problem("The job stopped.", reason, null);
  }

  private boolean workerToolStopped(long arrived, List<?> sessions) {
    return arrived == toolGeneration
        && ((phase == Phase.STARTING && hostDraft == null)
            || phase == Phase.CANCELLING
            || (session != null && sessions.contains(session)));
  }

  private static boolean validWorkerStop(Map<String, Object> params) {
    return params.get("reason") instanceof String reason
        && STOP_REASONS.contains(reason)
        && params.get("sessions") instanceof List<?> sessions
        && sessions.stream().allMatch(id -> id instanceof String)
        && params.get("jobs") instanceof List<?> jobs
        && jobs.stream().allMatch(id -> id instanceof String);
  }

  private void notificationFailure(Throwable failure) {
    if (!closed) fail("Studio couldn’t read an update from the engine.", failure, null);
  }

  private HandlePoint point(String handle, long index) {
    for (var point : handles)
      if (point.handle().equals(handle) && point.index() == index) return point;
    return null;
  }

  private HandleSpec spec(String handle) {
    for (var spec : tool.handles()) if (spec.name().equals(handle)) return spec;
    return null;
  }

  private boolean available(String operation) {
    String refusal = unavailableReason(operation);
    if (refusal == null) return true;
    if (!closed) say(refusal);
    return false;
  }

  private boolean owns(long owner) {
    return !closed && owner == ownership;
  }

  private boolean ownsJob(long owner) {
    return !closed && owner == jobOwnership;
  }

  private void endTool() {
    ownership++;
    moves.stop();
    levelCheck.stop();
    levelCheckExpired = false;
    pendingLevelPick = null;
    queued.clear();
    desired.clear();
    phase = Phase.IDLE;
    drawing.clear();
    tool = null;
    session = null;
    handles = List.of();
    overlay = List.of();
    picks = List.of();
    ranges = List.of();
    heightFixed = false;
    hostDraft = null;
    completedRedraw = null;
    originalHeight = null;
    refusedHeight = false;
    groundCorner = null;
    pickedLevel = null;
    levelPick = null;
    footprintGround = null;
    drawingError = null;
    reopen = null;
    retryStart = null;
    fileToOpen = null;
    notice = null;
    path = null;
    baseline = null;
  }

  private void endJob() {
    jobOwnership++;
    jobPhase = JobPhase.IDLE;
    job = null;
    cancelJobRequested = false;
  }

  private void say(String text) {
    notice = null;
    message = text;
    changed();
  }

  private void changed() {
    for (int i = 0; i < listeners.size(); i++) listeners.get(i).run();
  }

  private static Throwable unwrap(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null)
      failure = failure.getCause();
    return failure;
  }

  private void problem(String text, String details, String action) {
    notice = new Notice(text, details, action);
    message = text;
    if (placement() != null) drawingError = text;
    changed();
  }

  private void fail(String text, Throwable failure, String action) {
    var cause = unwrap(failure);
    var detail =
        cause instanceof ServeError error
            ? Json.encode(
                Map.of("code", error.code(), "message", error.getMessage(), "data", error.data()))
            : cause.toString();
    problem(text, detail, action);
  }

  private void notification(Runnable task) {
    long connection = connectionOwnership;
    onEdt(() -> {
      if (!closed && connection == connectionOwnership) task.run();
    });
  }

  /// A replacement connection has its own session ids. Never cancel old ids through the new one.
  ///
  /// With a channel that reports its connection, this ends what was opened on an earlier one. A
  /// tool or job begun on the current connection stays, as one can be when the session found the
  /// change itself before the host told it. A channel that never reports a change cannot tell the
  /// two apart, so everything ends.
  public void connectionChanged(String reason) {
    requireEdt();
    if (closed) return;
    long now = channel.generation();
    if (now != seenGeneration) {
      seenGeneration = now;
      generationsReported = true;
    }
    boolean all = !generationsReported;
    end(reason, all || toolGeneration != now, all || jobGeneration != now);
  }

  private void end(String reason, boolean endsTool, boolean endsJob) {
    if (!endsTool && !endsJob) return;
    boolean tool = endsTool && toolActive();
    boolean job = endsJob && jobPhase != JobPhase.IDLE;
    boolean hadNotice = endsTool && hasNotice();
    boolean hadResult = endsJob && jobResult != null;
    // The points are Studio's own, so they outlive the engine session, as when a worker stops.
    boolean draft = tool && hasWorkerDraft();
    connectionOwnership++;
    if (endsJob) {
      endJob();
      jobResult = null;
    }
    if (draft) {
      // A retry reopens the drawing on the connection there is now.
      toolGeneration = channel.generation();
      tools = new ToolClient(pinned(toolGeneration));
      keepDraft(DRAFT_KEPT, null);
    } else {
      if (endsTool) endTool();
      if (tool || job) say(reason);
      else if (hadResult || hadNotice) changed();
    }
  }

  private boolean hasNotice() {
    return notice != null || drawingError != null;
  }

  private boolean hasWorkerDraft() {
    return hostDraft == null && placement() != null && !drawing.isEmpty();
  }

  /// Ends the engine session of a drawing but keeps its points, and offers to reopen it.
  private void keepDraft(String text, String details) {
    ownership++;
    session = null;
    moves.stop();
    queued.clear();
    desired.clear();
    handles = List.of();
    overlay = List.of();
    phase = Phase.ACTIVE;
    problem(text, details, "tools.retry-drawing");
  }

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Tool sessions belong on the EDT");
  }

  private static void onEdt(Runnable task) {
    if (SwingUtilities.isEventDispatchThread()) task.run();
    else SwingUtilities.invokeLater(task);
  }

  @Override
  public void close() {
    requireEdt();
    if (closed) return;
    String abandonedSession = session;
    String abandonedJob = jobPhase == JobPhase.IDLE ? null : job;
    closed = true;
    endTool();
    endJob();
    subscriptions.forEach(Runnable::run);
    if (abandonedSession != null) tools.cancel(abandonedSession);
    if (abandonedJob != null) jobs.cancel(abandonedJob);
    listeners.clear();
  }
}
