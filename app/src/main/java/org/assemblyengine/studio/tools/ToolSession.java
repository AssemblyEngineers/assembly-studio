package org.assemblyengine.studio.tools;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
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
    APPLYING,
    FINISHING
  }

  private record LocalApply(List<Point> points, long connectionLifetime) {}

  private static final Set<String> STOP_REASONS =
      Set.of("overflow", "exited", "unresponsive", "cancel_timeout", "tool_failure");
  private static final String EDIT_NOT_APPLIED =
      "The design changed. The tool edit was not applied.";

  /// What a tool session or job says when the connection it was opened on is replaced.
  public static final String CONNECTION_CHANGED =
      "The engine connection changed. The tool session ended.";

  private static final String HOST_DRAWING_KEPT =
      "The engine connection changed. Your drawing is kept.";

  private static final String HOST_SAVE_UNCONFIRMED =
      "The engine connection changed while saving. Wait for the result, or cancel to stop"
          + " waiting.";

  private static final String STOPPED_WAITING =
      "Studio stopped waiting for the save. Check the design file to see whether the edit was"
          + " saved.";

  private static final String DRAFT_KEPT =
      "The engine connection changed. Your draft hasn’t been saved.";

  private final Host host;
  private final ServeChannel channel;
  private final SolverJob solverJob;
  // The drawing or pending start can still belong to a connection with no live worker id.
  private final WorkerLink link;
  private final List<Runnable> subscriptions;
  private final LevelRangeCheck levelCheck = new LevelRangeCheck(this::levelChecked);
  private Point pendingLevelPick;
  private Phase phase = Phase.IDLE;
  private ToolClient.ToolInfo tool;
  private final List<Point> drawing = new ArrayList<>();
  private final List<Point> drawingView = java.util.Collections.unmodifiableList(drawing);
  private SiteLimits limits = SiteLimits.UNKNOWN;
  private Point groundCorner;
  // A drawing the host writes, or null for a worker tool or none.
  private HostDrawing hostDrawing;
  private boolean heightFixed;
  private boolean refusedHeight;
  private MemberValue pickedLevel;
  private Point levelPick;
  private MemberValue footprintGround;
  private java.util.function.BiFunction<Point, Point, Point> footprintGroundAt = (a, b) -> null;
  private String drawingError;
  private Reopen reopen;
  private Runnable retryStart;
  private String fileToOpen;
  private Notice notice;
  private java.util.function.BiConsumer<List<Point>, Boolean> finished = (points, edited) -> {};

  @FunctionalInterface
  private interface Reopen {
    CompletableFuture<ToolClient.Session> open(long owner, ToolClient client);
  }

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

    default void cancel(Optional<Contributions.Footprint> footprint) {}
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

  /// A horizontal sequence carries an empty footprint. The optional values below belong to boxes
  /// alone, and never take part in constructing a sequence's authored coordinates.
  ///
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
      if (placement instanceof ToolClient.Sequence
          && footprint != null
          && (footprint.level() != null
              || footprint.redrawY() != null
              || footprint.heights() != null))
        throw new IllegalArgumentException("A horizontal sequence has no box levels");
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
    var open = openHostDrawing();
    return open == null ? null : open.draft();
  }

  /// What the extension found for the level being picked now, if it says.
  public Optional<Contributions.ReachableLevels> levelRange() {
    return levelCheck.range();
  }

  /// Rechecks this pick when its bound element or site settings change.
  public void refreshLevelRange() {
    levelCheck.refresh();
  }

  private void checkFootprintLevel() {
    if (!footprintLevelStep()) return;
    var first = drawing.getFirst();
    var last = drawing.getLast();
    var corners =
        new Contributions.Footprint(
            Math.min(first.x(), last.x()), Math.min(first.z(), last.z()),
            Math.max(first.x(), last.x()), Math.max(first.z(), last.z()));
    levelCheck.begin(footprintLevel().reach(), Optional.of(corners));
  }

  boolean checkingLevelRange() {
    return levelCheck.checking();
  }

  /// Whether this pick is saving without an answer from its registered range provider.
  public boolean levelPickCheckTimedOut() {
    return levelCheck.timedOut();
  }

  private void levelChecked(Optional<Contributions.ReachableLevels> answer) {
    var point = pendingLevelPick;
    pendingLevelPick = null;
    if (point == null) changed();
    else submitLevelPick(point, answer.orElse(null));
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
    return hostDraft() != null
        && hostDraft().placement() instanceof ToolClient.Box
        && !hostDraft().ghost().isEmpty();
  }

  public boolean drawingFootprint() {
    return hostDraft() != null
        && hostDraft().placement() instanceof ToolClient.Box
        && hostDraft().footprint() != null;
  }

  public FootprintLevel footprintLevel() {
    return drawingFootprint() ? hostDraft().footprint().level() : null;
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
    var heights = hostDraft().footprint().heights();
    if (heights != null) return heights;
    return limits.wholeHeight();
  }

  public long footprintY() {
    var redrawY = hostDraft().footprint().redrawY();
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
    var open = openHostDrawing();
    return open != null && open.heightOnly();
  }

  private HostDrawing.Open openHostDrawing() {
    return hostDrawing == null ? null : hostDrawing.open();
  }

  public String backReason() {
    if (drawing.isEmpty() || heightOnly() && openHostDrawing().returnTo() == null)
      return "There is no earlier drawing step.";
    return unavailableReason("place");
  }

  public boolean writesDesign() {
    return hostDraft() != null || host.editsDesign();
  }

  public boolean hasRedrawHeightOffer() {
    return phase == Phase.IDLE && hostDrawing instanceof HostDrawing.HeightOffer;
  }

  public String redrawHeightFacts() {
    var points = ((HostDrawing.HeightOffer) hostDrawing).footprint();
    return "Box bottom Y " + points.getFirst().y() + " · Box top Y " + points.getLast().y();
  }

  public void changeHeight() {
    if (!hasRedrawHeightOffer() || !available("begin")) return;
    var redraw = (HostDrawing.HeightOffer) hostDrawing;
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
        redraw.footprint(),
        redraw);
  }

  public void beginHeight(HostDraft draft, List<Point> box) {
    if (!available("begin")) return;
    startHeight(draft, box, null);
  }

  private void startHeight(HostDraft draft, List<Point> box, HostDrawing.HeightOffer returnTo) {
    ownership++;
    hostDrawing = new HostDrawing.Open(draft, box, returnTo);
    phase = Phase.ACTIVE;
    drawingError = null;
    drawing.addAll(box);
    changed();
  }

  private void returnToRedrawnFootprint() {
    var redraw = openHostDrawing().returnTo();
    endTool();
    hostDrawing = redraw;
    say("Height change cancelled. The redrawn footprint is kept.");
  }

  public void beginDrawing(HostDraft draft) {
    if (!available("begin")) return;
    ownership++;
    hostDrawing = HostDrawing.Open.of(draft);
    phase = Phase.ACTIVE;
    drawingError = null;
    notice = null;
    if (draft.pickLevel()) levelCheck.begin(draft.reach(), Optional.empty());
    changed();
  }

  public Point groundCorner() {
    return groundCorner;
  }

  public void siteBounds(Span value) {
    var next = new SiteLimits(value);
    if (limits.equals(next)) return;
    limits = next;
    if (placement() instanceof ToolClient.Box && drawing.size() == 2) {
      drawingError = draftBoxError();
      changed();
    }
  }

  private String draftBoxError() {
    var first = drawing.getFirst();
    var last = drawing.getLast();
    if (redrawingBox() || drawingFootprint()) return limits.footprintError(first, last);
    if (heightOnly() && first.y() == last.y()) return limits.heightError(first.y());
    return limits.boxError(first, last);
  }

  public String typedPointError(Point point) {
    return limits.typedPointError(point, hostDraft() == null || hostDraft().footprint() == null);
  }

  public String typedHeightError(long y) {
    String reason = limits.typedHeightError(y);
    boolean level = footprintLevelStep() || hostDraft() != null && hostDraft().pickLevel();
    return reason == null && level ? levelError(y) : reason;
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
    return phase == Phase.IDLE && !solverJob.pending() && (drawingError != null || notice != null);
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
    if (hostDraft() != null) return hostDraft().placement();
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
    if (hostDraft() != null && hostDraft().pickLevel()) {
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
      String reason = drawingFootprint() ? null : limits.heightError(point.y());
      if (reason == null && !drawing.isEmpty())
        reason = limits.footprintError(drawing.getFirst(), point);
      if (reason != null) {
        drawingError(reason);
        return;
      }
      if (drawing.isEmpty()) groundCorner = point;
    } else if (hostDraft() != null && hostDraft().footprint() != null) {
      String reason = typedPointError(point);
      if (reason != null) {
        drawingError(reason);
        return;
      }
    }
    drawingError = null;
    drawing.add(point);
    say(
        placement() instanceof ToolClient.Box && drawing.size() == 1
            ? "Place the opposite corner."
            : drawing.size() + (drawing.size() == 1 ? " point placed." : " points placed."));
  }

  private void pickFootprintLevel(Point point) {
    var reason = limits.heightError(point.y());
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
    var range = levelRange();
    if (levelCheck.shouldWait(range)) {
      pendingLevelPick = point;
      drawingError = null;
      changed();
      return;
    }
    submitLevelPick(point, range.orElse(null));
  }

  public void setHeight(long y, boolean fixed) {
    if (!adjustableHeight() || !available("place")) return;
    var last = drawing.getLast();
    long base = drawing.getFirst().y();
    String reason = limits.heightError(y);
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
    String reason = limits.heightError(y);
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
    var old = hostDraft().ghost();
    if (drawing.isEmpty()) {
      groundCorner = point;
      drawingError = null;
      drawing.add(new Point(point.x(), old.getFirst().y(), point.z()));
      say("Place the opposite corner.");
    } else if (drawing.size() == 1) {
      String reason = limits.footprintError(drawing.getFirst(), point);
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
    String reason = limits.footprintError(first, point);
    if (reason == null && !drawingFootprint()) reason = limits.heightError(point.y());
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
    } else if (limits.wholeHeight() != null && !drawingFootprint()) {
      floor = Math.max(floor, limits.wholeHeight().floor());
      top = Math.min(top, limits.wholeHeight().ceiling());
    }
    if (floor != first.y()) drawing.set(0, new Point(first.x(), floor, first.z()));
    var last = new Point(point.x(), top, point.z());
    if (drawingFootprint()) {
      drawing.add(last);
      if (footprintLevelStep() && footprintLevel().initial() == null)
        footprintGround = sampleFootprintGround();
      checkFootprintLevel();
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
    if (reason == null) reason = limits.footprintError(first, next);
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
      checkFootprintLevel();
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
    levelCheck.clear();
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
    var worker = live();
    if (worker == null || !Objects.equals(baseline, host.text(path))) {
      rebase(true);
      return;
    }
    phase = Phase.CHANGING;
    drawingError = null;
    var points = gesturePoints();
    var shape = placement();
    changed();
    if (!ownsWorker(worker)) return;
    worker
        .place(shape, points)
        .whenCompleteAsync(
            (preview, failure) -> {
              if (!ownsWorker(worker)) return;
              if (failure != null) refusedDrawing(failure, retried);
              else commitWorker(worker, points, retried);
            },
            ToolSession::onEdt);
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
    long owner = ++ownership, connection = link.lifetime();
    var old = retireWorker();
    var client = new ToolClient(pinned(link.generation()));
    say("Updating drawing…");
    // A listener can already have reopened the draft. Only the retired session can cancel its id.
    var cancelled =
        old == null ? CompletableFuture.completedFuture(null) : old.cancel(link.lifetime());
    cancelled.whenCompleteAsync(
        (unused, cancellation) -> reopenDrawing(owner, connection, client, finish),
        ToolSession::onEdt);
  }

  private void reopenDrawing(long owner, long connection, ToolClient client, boolean finish) {
    if (!ownsWorker(owner)) return;
    var current = host.text(path);
    if (!ownsWorker(owner)) return;
    baseline = current;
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
        .open(owner, client)
        .whenCompleteAsync(
            (fresh, failure) -> {
              if (!ownsWorker(owner)) {
                cancelLateStart(connection, client, fresh);
                return;
              }
              if (failure != null) {
                phase = Phase.ACTIVE;
                reopenFailed(
                    "Studio couldn’t reopen the drawing. Your draft is still here.", failure);
                return;
              }
              link.adopt(new LiveToolSession(client, fresh, connection, this::flushMoves));
              if (finish) finishDrawing(true);
              else {
                phase = Phase.ACTIVE;
                say("");
              }
            },
            ToolSession::onEdt);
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
  private boolean closed;
  private long ownership;
  // The editor owns the result and the drawing stays reserved until the callback claims it.
  private LocalApply localApply;
  private final List<Runnable> listeners = new ArrayList<>();
  private volatile long notificationLifetime;

  public ToolSession(ServeChannel channel, Host host) {
    requireEdt();
    this.host = host;
    this.channel = channel;
    link = new WorkerLink(channel.generation());
    solverJob = new SolverJob(channel, this::solverJobUpdated);
    // Each notification comes with the connection it was read from. Ids are per connection, so
    // one from another connection than the tool's or job's is not about them.
    subscriptions =
        List.of(
            new ToolClient(channel)
                .subscribePreviewWithGeneration(
                    (preview, arrived) -> notification(() -> preview(preview, arrived)),
                    failure -> notification(() -> notificationFailure(failure))),
            new JobClient(channel)
                .subscribeProgressWithGeneration(
                    (progress, arrived) ->
                        notification(() -> solverJob.progress(progress, arrived)),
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
    boolean tool = toolActive() && link.generation() == generation;
    boolean job = solverJob.tracksRunOn(generation);
    if (tool || job)
      end(
          CONNECTION_CHANGED,
          link.generation() != now,
          solverJob.hasStateFromAnotherConnection(now));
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
    return live() == null ? null : live().id();
  }

  /// The local lifetime of the current tool, including the synchronous finish callback. A retry or
  /// replacement can reuse the worker's session id while changing this value.
  public long ownership() {
    requireEdt();
    return ownership;
  }

  public List<HandlePoint> handles() {
    requireEdt();
    return live() == null ? List.of() : live().handles();
  }

  public List<ToolClient.OverlayMark> overlay() {
    requireEdt();
    return live() == null ? List.of() : live().overlay();
  }

  public List<ToolClient.PickState> picks() {
    requireEdt();
    return live() == null ? List.of() : live().picks();
  }

  public List<ToolClient.RangeState> ranges() {
    requireEdt();
    return live() == null ? List.of() : live().ranges();
  }

  public String message() {
    requireEdt();
    return message;
  }

  public boolean busy() {
    requireEdt();
    return (phase != Phase.IDLE && phase != Phase.ACTIVE) || solverJob.pending();
  }

  public String job() {
    requireEdt();
    return solverJob.jobId();
  }

  public boolean jobPending() {
    requireEdt();
    return solverJob.pending();
  }

  public JobClient.Result jobResult() {
    requireEdt();
    return solverJob.result();
  }

  /// Null means available. A pending start also owns the single worker slot.
  public String unavailableReason(String operation) {
    requireEdt();
    if (closed) return "This tool is closed.";
    if (operation.equals("cancel-job")) return solverJob.cancelUnavailableReason();
    if (solverJob.pending()) return "Wait for the extension job to finish.";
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
            case APPLYING -> hostSaveOrphaned() ? null : "Saving the edit to the design file.";
            case FINISHING -> "Saving the edit to the design file.";
            default -> null;
          };
      case "commit" -> commitUnavailable();
      case "insert", "remove" -> workerPointUnavailable();
      case "move", "pick", "range", "place" ->
          phase == Phase.ACTIVE
              ? null
              : phase == Phase.IDLE
                  ? "No tool session is open."
                  : "Wait for the tool operation to finish.";
      default -> throw new IllegalArgumentException("Unknown tool operation: " + operation);
    };
  }

  private String workerPointUnavailable() {
    String reason = unavailableReason("move");
    if (reason != null) return reason;
    return live() == null ? "Select a point in an extension tool first." : null;
  }

  private String commitUnavailable() {
    if (footprintLevelStep() && checkingLevelRange()) return "Wait for the level check to finish.";
    if (placement() != null && drawing.size() < placement().min()) {
      int minimum = placement().min();
      return minimum == 1 ? "Place a point first." : "Place at least " + minimum + " points first.";
    }
    if (footprintLevelStep() && levelValue() == null) {
      return "No ground is loaded at the centre of this footprint.";
    }
    return unavailableReason("move");
  }

  /// Checks the applied drawing. The workspace checks any unsubmitted input first.
  public String finishRefusal() {
    String reason = unavailableReason("commit");
    return reason != null ? reason : drawingCommitError();
  }

  private String drawingCommitError() {
    if (placement() instanceof ToolClient.Box) {
      String reason = refusedHeight ? drawingError : draftBoxError();
      if (reason != null) return reason;
    }
    return footprintLevelStep()
        ? LevelValidation.refusal(levelValue(), levelRange().orElse(null))
        : null;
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
    if (!ownsWorker(owner)) return;
    var client = new ToolClient(pinned(link.generation()));
    Runnable restart = () -> begin(info, target, true);
    retryStart = restart;
    reopen = (attempt, pinnedClient) -> beginCurrent(attempt, pinnedClient, info, target);
    begun(
        owner,
        link.lifetime(),
        client,
        refresh ? reopen.open(owner, client) : client.begin(info.component(), info.name(), target),
        restart,
        false);
  }

  /// A bound draft can only reopen as a bound edit. Read its shape in the same snapshot as the new
  /// address, then check both the attempt and the binding again before sending begin.
  private CompletableFuture<ToolClient.Session> beginCurrent(
      long owner, ToolClient client, ToolClient.ToolInfo info, Target original) {
    var current = host.currentTarget(original);
    if (!ownsWorker(owner)) return CompletableFuture.failedFuture(new CancellationException());
    if (current == null)
      return CompletableFuture.failedFuture(
          new ReopenRefused("Studio couldn’t find the original element in the checked design."));
    if (!(info.gesture().orElse(null) instanceof ToolClient.Sequence)
        || current.snapshot().isEmpty()
        || current.equals(original)) return client.begin(info.component(), info.name(), current);
    String snapshot = current.snapshot().orElseThrow();
    return new WorkspaceClient(pinned(link.generation()))
        .members(current.path(), current.start(), snapshot)
        .thenComposeAsync(
            members -> {
              if (!ownsWorker(owner))
                return CompletableFuture.failedFuture(new CancellationException());
              var rebound = host.currentTarget(original);
              if (!ownsWorker(owner))
                return CompletableFuture.failedFuture(new CancellationException());
              if (!current.equals(rebound) || !snapshot.equals(members.retained().snapshot()))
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
    if (!ownsWorker(owner)) return;
    var client = new ToolClient(pinned(link.generation()));
    Runnable restart = () -> scratch(info, path, kind, name, null);
    retryStart = restart;
    reopen =
        (attempt, pinnedClient) ->
            pinnedClient.scratch(info.component(), info.name(), path, kind, name);
    begun(
        owner,
        link.lifetime(),
        client,
        client.scratch(info.component(), info.name(), path, kind, name, snapshot),
        restart,
        true);
  }

  private long start(ToolClient.ToolInfo info, String file, String text) {
    long owner = ++ownership;
    link.rebind(channel.generation());
    hostDrawing = null;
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
      ToolClient client,
      CompletableFuture<ToolClient.Session> request,
      Runnable restart,
      boolean scratch) {
    request.whenComplete((begun, failure) ->
        onEdt(() -> {
          if (!ownsWorker(owner)) {
            cancelLateStart(connection, client, begun);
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
          link.adopt(new LiveToolSession(client, begun, connection, this::flushMoves));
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

  private void cancelLateStart(long connection, ToolClient client, ToolClient.Session opened) {
    if (opened != null && connection == link.lifetime()) client.cancel(opened.session());
  }

  public String drawingProgress(String title) {
    return switch (phase) {
      case STARTING -> drawing.isEmpty() ? "Starting " + title + "…" : "Reopening the drawing…";
      case COMMITTING ->
          host.editsDesign() ? "Preparing the edit to " + path + "…" : "Finishing " + title + "…";
      case APPLYING, FINISHING ->
          path == null ? "Saving the drawing…" : "Saving the edit to " + path + "…";
      default -> null;
    };
  }

  public void move(String handle, long index, Point candidate) {
    if (!available("move")) return;
    var worker = live();
    var current = worker == null ? null : worker.point(handle, index);
    var spec = current == null ? null : spec(handle);
    if (current == null || spec == null) {
      problem("That point is no longer available. Select another point.", null, null);
      return;
    }
    if (!worker.queueMove(spec, current, candidate)) return;
    if (notice != null && "tools.coordinates".equals(notice.actionId())) {
      notice = null;
      message = "";
      drawingError = null;
    }
    changed();
  }

  private boolean flushMoves(LiveToolSession worker) {
    if (worker == null) return true;
    if (worker != live()) return false;
    if (worker.flushMoves()) return worker == live();
    // A move refused because its connection was replaced has already ended the tool.
    if (worker == live())
      problem("The point couldn’t be sent to the engine. Wait for it to reconnect.", null, null);
    return false;
  }

  public void insert(String handle, long index, Point position) {
    if (!available("insert")) return;
    var worker = live();
    if (!flushMoves(worker)) return;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.insert(handle, index, position),
        "The point wasn’t added. Check the coordinates and enter them again.",
        null);
  }

  public void remove(String handle, long index) {
    if (!available("remove")) return;
    var worker = live();
    if (!flushMoves(worker)) return;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.remove(handle, index),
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
    var worker = live();
    var spec = picks().stream().filter(pick -> pick.name().equals(name)).findFirst();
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
    if (!flushMoves(worker)) return;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.pick(name, elements),
        "The selection didn’t change. Check the selected elements and preview again.",
        accepted);
  }

  public void range(String name, String from, String to) {
    if (!available("range")) return;
    var worker = live();
    if (name == null || !name.matches("[a-z][a-z0-9_]*") || from == null || to == null) {
      problem("The tool couldn’t use that range. Enter both endpoints.", "Invalid params", null);
      return;
    }
    if (ranges().stream().noneMatch(range -> range.name().equals(name))) {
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
    if (!flushMoves(worker)) return;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.range(name, from, to),
        "The range didn’t change. Check both endpoints and preview again.",
        null);
  }

  private void handled(
      LiveToolSession worker,
      CompletableFuture<ToolClient.State> request,
      String refusal,
      Runnable accepted) {
    // A request refused because its connection was replaced has already ended the tool and said
    // why, which clearing the message here would hide.
    if (!ownsWorker(worker)) return;
    notice = null;
    message = "";
    changed();
    request.whenCompleteAsync(
        (state, failure) -> {
          if (!ownsWorker(worker)) return;
          phase = Phase.ACTIVE;
          if (failure != null) {
            fail(refusal, failure, null);
            return;
          }
          worker.accept(state);
          say("");
          if (accepted != null && ownsWorker(worker)) accepted.run();
        },
        ToolSession::onEdt);
  }

  private void preview(ToolClient.Preview preview, long arrived) {
    if (phase == Phase.ACTIVE
        && live() != null
        && arrived == link.generation()
        && live().preview(preview)) changed();
  }

  public void commit() {
    if (!available("commit")) return;
    String reason = drawingCommitError();
    if (reason != null) {
      drawingError(reason);
      return;
    }
    if (hostDraft() != null) {
      commitHostDraft();
      return;
    }
    if (placement() != null) {
      if (flushMoves(live())) finishDrawing(false);
      return;
    }
    if (!Objects.equals(baseline, host.text(path))) {
      cancelTool(EDIT_NOT_APPLIED);
      return;
    }
    var worker = live();
    if (!flushMoves(worker)) return;
    commitWorker(worker, List.of(), false);
  }

  private void commitHostDraft() {
    var level = footprintLevelStep() ? levelValue() : null;
    var points = gesturePoints();
    var open = (HostDrawing.Open) hostDrawing;
    if (open.heightOnly() && points.equals(open.heightOf())) {
      endTool();
      say("Drawing finished.");
      return;
    }
    phase = Phase.APPLYING;
    drawingError = null;
    long owner = ownership;
    var draft = open.draft();
    hostDrawing = new HostDrawing.Saving(open, link.lifetime());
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
                      hostDrawing = new HostDrawing.HeightOffer(draft, points);
                    say("");
                  } else {
                    phase = Phase.ACTIVE;
                    hostDrawing = open;
                    drawingError(reason);
                  }
                }));
  }

  private void commitWorker(LiveToolSession worker, List<Point> points, boolean retried) {
    phase = Phase.COMMITTING;
    say(drawingProgress("the tool"));
    if (!ownsWorker(worker)) return;
    worker
        .commit()
        .whenCompleteAsync(
            (edit, failure) -> {
              if (!ownsWorker(worker)) return;
              retireWorker();
              if (workerCommitReady(points, retried, worker, failure))
                applyWorkerEdit(edit, points);
            },
            ToolSession::onEdt);
  }

  private void applyWorkerEdit(WorkspaceEdit edit, List<Point> points) {
    phase = Phase.APPLYING;
    long owner = ownership;
    say(drawingProgress("the tool"));
    if (!owns(owner)) return;
    boolean writes = !edit.changes().isEmpty() && host.editsDesign();
    if (!ownsWorker(owner)) return;
    if (!writes) {
      publishWorkerFinish(points, false);
      return;
    }
    var apply = new LocalApply(points, link.lifetime());
    localApply = apply;
    try {
      host.apply(edit, refusal -> onEdt(() -> finishWorkerApply(apply, refusal)));
    } catch (RuntimeException failed) {
      if (localApply != apply) return;
      endTool();
      fail("Studio couldn’t save the edit to the design file.", failed, null);
    }
  }

  private void finishWorkerApply(LocalApply apply, String refusal) {
    if (localApply != apply) return;
    localApply = null;
    if (refusal != null) {
      refuseWorkerApply(apply, refusal);
      return;
    }
    publishWorkerFinish(apply.points(), true);
  }

  private void refuseWorkerApply(LocalApply apply, String refusal) {
    if (apply.points().isEmpty()) {
      endTool();
      problem(refusal, null, null);
      return;
    }
    long owner = ownership;
    String currentText = host.text(path);
    if (!owns(owner)) return;
    if (apply.connectionLifetime() != link.lifetime()
        || link.generation() != channel.generation()) {
      keepDisconnectedDraft(refusal);
    } else if (!Objects.equals(baseline, currentText)) {
      rebase(true);
    } else {
      phase = Phase.ACTIVE;
      drawingError(refusal);
    }
  }

  private void publishWorkerFinish(List<Point> points, boolean applied) {
    // A listener can replace the tool after completion without turning its drawing into a draft.
    phase = Phase.FINISHING;
    long owner = ownership;
    try {
      String appliedText = applied ? host.text(path) : null;
      if (!owns(owner)) return;
      boolean edited = appliedText != null && !Objects.equals(baseline, appliedText);
      // The listener runs inside the editor callback so it can join the open undo step.
      if (!applied || edited || !points.isEmpty()) finished.accept(points, edited);
    } finally {
      if (owns(owner)) {
        endTool();
        say("");
      }
    }
  }

  private boolean workerCommitReady(
      List<Point> points, boolean retried, LiveToolSession committing, Throwable failure) {
    if (failure != null) {
      if (!points.isEmpty()) {
        refusedDrawing(failure, retried);
        return false;
      }
      endTool();
      committing.cancel(link.lifetime());
      if (unwrap(failure) instanceof ServeError.ContentModified) say(EDIT_NOT_APPLIED);
      else fail("The edit wasn’t saved to the design file.", failure, null);
      return false;
    }
    if (!Objects.equals(baseline, host.text(path))) {
      if (!points.isEmpty()) {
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
    if (hostSaveOrphaned()) {
      // The host still owns the save, so its outcome is unknown here and a late answer is dropped.
      endTool();
      say(STOPPED_WAITING);
      return;
    }
    if (phase == Phase.IDLE && hasRedrawHeightOffer()) {
      hostDrawing = null;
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
    long beforeFlush = ownership;
    flushMoves(live());
    if (!owns(beforeFlush)) return;
    var cancelling = live();
    endTool();
    long owner = ownership;
    if (cancelling == null) {
      say(reason);
      if (activate != null && owns(owner)) activate.run();
      return;
    }
    phase = Phase.CANCELLING;
    say("Cancelling tool...");
    cancelling
        .cancel(link.lifetime())
        .whenComplete((nothing, failure) ->
            onEdt(() -> {
              if (!ownsWorker(owner)) return;
              endTool();
              if (failure != null)
                fail("Studio ended the edit but couldn’t confirm the tool stopped.", failure, null);
              else {
                long ended = ownership;
                say(reason);
                if (activate != null && owns(ended)) activate.run();
              }
            }));
  }

  private BiConsumer<JobClient.BoundStart, JobClient.Solver> jobStarted = (start, solver) -> {};

  /// Hands the bound start to the listener on the EDT before asking for the result. The listener
  /// can already act on the job id.
  public void onJobStarted(BiConsumer<JobClient.BoundStart, JobClient.Solver> listener) {
    jobStarted = listener;
  }

  public void runJob(JobClient.Solver solver, Target target) {
    if (!available("job")) return;
    hostDrawing = null;
    solverJob.start(solver, target);
  }

  public void cancelJob() {
    if (available("cancel-job")) solverJob.cancel();
  }

  private void solverJobUpdated(SolverJob.Update update) {
    switch (update) {
      case SolverJob.Update.Status status -> say(status.text());
      case SolverJob.Update.Failure failure ->
          fail(failure.text(), failure.cause(), failure.action());
      case SolverJob.Update.Started started -> jobStarted.accept(started.start(), started.solver());
      case SolverJob.Update.ConnectionLost lost -> connectionLost(lost.generation());
    }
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
    boolean jobStopped = solverJob.workerStopped(arrived, stoppedJobs);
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
    if (toolStopped) problem("The tool stopped. The edit wasn’t saved.", reason, null);
    else if (jobStopped) problem("The job stopped.", reason, null);
  }

  private boolean workerToolStopped(long arrived, List<?> sessions) {
    return arrived == link.generation()
        && ((phase == Phase.STARTING && hostDraft() == null)
            || phase == Phase.CANCELLING
            || (live() != null && sessions.contains(live().id())));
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

  private boolean ownsWorker(long owner) {
    return owns(owner) && onWorkerConnection();
  }

  private boolean ownsWorker(LiveToolSession worker) {
    return !closed && worker != null && worker == live() && onWorkerConnection();
  }

  private boolean onWorkerConnection() {
    // A reply can pass its transport pin before the EDT handles it.
    if (link.generation() == channel.generation()) return true;
    connectionLost(link.generation());
    return false;
  }

  private LiveToolSession live() {
    return link.live();
  }

  private LiveToolSession retireWorker() {
    return link.retire();
  }

  /// Whether a host save outlived the connection it began on. Its print may never answer, so the
  /// person can stop waiting for it.
  private boolean hostSaveOrphaned() {
    return hostDrawing instanceof HostDrawing.Saving saving
        && saving.connection() != link.lifetime();
  }

  private void endTool() {
    ownership++;
    localApply = null;
    retireWorker();
    levelCheck.clear();
    pendingLevelPick = null;
    phase = Phase.IDLE;
    drawing.clear();
    tool = null;
    heightFixed = false;
    hostDrawing = null;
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
    long lifetime = notificationLifetime;
    onEdt(() -> {
      if (!closed && lifetime == notificationLifetime) task.run();
    });
  }

  /// A replacement connection has its own session ids. Never cancel old ids through the new one.
  ///
  /// With a channel that reports its connection, this ends what was opened on an earlier one. A
  /// tool or job begun on the current connection stays, as one can be when the session found the
  /// change itself before the host told it. Without connection generations, all worker operations
  /// end. An edit handed to the editor keeps its tool context until the editor reports the outcome.
  public void connectionChanged(String reason) {
    requireEdt();
    if (closed) return;
    long now = channel.generation();
    boolean all = link.noteReport(now);
    end(
        reason,
        all || link.generation() != now,
        all || solverJob.hasStateFromAnotherConnection(now));
  }

  private void end(String reason, boolean endsTool, boolean endsJob) {
    if (!endsTool && !endsJob) return;
    boolean tool = endsTool && localApply == null && toolActive();
    boolean job = endsJob && solverJob.pending();
    boolean refresh = (endsTool && hasNotice()) || (endsJob && solverJob.result() != null);
    notificationLifetime++;
    if (endsJob) solverJob.disconnect();
    if (endsTool && disconnectTool()) return;
    if (tool || job) say(reason);
    else if (refresh) changed();
  }

  /// Returns whether draft recovery already published the disconnect.
  private boolean disconnectTool() {
    link.invalidate();
    if (localApply != null) return false;
    if (phase != Phase.FINISHING && toolActive() && hasWorkerDraft()) {
      keepDisconnectedDraft(null);
      return true;
    }
    if (hasHostDrawing()) {
      keepHostDrawing();
      return true;
    }
    endTool();
    return false;
  }

  /// A drawing written by the host, and the offer to change a redrawn height, hold no worker id.
  /// Only a level check in flight asked the old connection, so it asks again.
  private boolean hasHostDrawing() {
    return hostDrawing != null;
  }

  private void keepHostDrawing() {
    link.rebind(channel.generation());
    levelCheck.refresh();
    // A finished drawing with only its height offer left was saved already, so nothing changed.
    switch (hostDrawing) {
      case HostDrawing.Open open -> say(HOST_DRAWING_KEPT);
      case HostDrawing.Saving saving -> say(HOST_SAVE_UNCONFIRMED);
      case HostDrawing.HeightOffer offer -> {}
    }
  }

  private void keepDisconnectedDraft(String refusal) {
    // A retry reopens the drawing on the connection there is now.
    link.rebind(channel.generation());
    keepDraft(DRAFT_KEPT, refusal);
  }

  private boolean hasNotice() {
    return notice != null || drawingError != null;
  }

  private boolean hasWorkerDraft() {
    return hostDraft() == null && placement() != null && !drawing.isEmpty();
  }

  /// Ends the engine session of a drawing but keeps its points, and offers to reopen it.
  private void keepDraft(String text, String details) {
    ownership++;
    retireWorker();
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
    closed = true;
    var abandoned = retireWorker();
    subscriptions.forEach(Runnable::run);
    // Releasing a draft provider can call back while the session is closing.
    solverJob.close();
    endTool();
    if (abandoned != null) abandoned.cancel(link.lifetime());
    listeners.clear();
  }
}
