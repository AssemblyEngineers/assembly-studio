package org.assemblyengine.studio.tools;

import java.io.Serial;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MalformedReply;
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
import org.assemblyengine.studio.shapes.LevelValidation;
import org.jspecify.annotations.Nullable;

/// One workspace's worker interaction. All public calls and host calls belong on the EDT. The host
/// routes the one returned commit edit through the workspace's shared undo owner.
public final class ToolSession implements AutoCloseable {
  /// `actionLabel` names the action where its registry name would describe a different job, as when
  /// Cancel tool job stops a module's solve. Null uses the strip's usual label.
  public record Notice(
      String text,
      @Nullable String details,
      @Nullable String actionId,
      @Nullable String actionLabel) {
    public Notice(String text, @Nullable String details, @Nullable String actionId) {
      this(text, details, actionId, null);
    }
  }

  public interface Host {
    /// Resolves the original drawing's element in the current binding, or returns null while it has
    /// no safe address to reopen.
    default @Nullable Target currentTarget(Target original) {
      return Target.of(original.path(), original.start());
    }

    @Nullable String text(String path);

    default boolean acceptsElements(Path path) {
      return DesignFiles.acceptsElements(path);
    }

    /// The inspected assembly of a world, or null for a legacy site.
    default @Nullable String assembly() {
      return null;
    }

    /// The elements in the open assembly at the start of the worker session. A host without a
    /// binding can still use an older tool whose picks are checked by the worker.
    default Optional<List<LanguageServer.Element>> pickElements() {
      return Optional.empty();
    }

    /// Points-only tools may receive canonical replacement text even for an empty worker proposal.
    default boolean editsDesign() {
      return true;
    }

    /// Calls done with null on success, or the reason the edit was refused.
    void apply(WorkspaceEdit edit, Consumer<@Nullable String> done);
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

  public static final String NO_PICK_CANDIDATES = "Nothing in this design fits.";

  private static final String EDIT_NOT_APPLIED =
      "The design changed. The tool edit was not applied.";

  /// What a tool session or job says when the connection it was opened on is replaced.
  public static final String CONNECTION_CHANGED =
      "The engine connection changed. The tool session ended.";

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
  private final WorkerNotifications notifications;
  private final LevelRangeCheck levelCheck = new LevelRangeCheck(this::levelChecked);
  private @Nullable Point pendingLevelPick;
  private Phase phase = Phase.IDLE;
  private ToolClient.@Nullable ToolInfo tool;
  // Whether the tool was opened on an existing element, which the design has a shape for already.
  private boolean bound;
  // Says that a pick ended with its engine session, until a new session is there to say it again.
  private @Nullable String lostPick;
  private final DrawingDraft drawingDraft = new DrawingDraft(this::draftKind);
  private final SequencePreviews previews =
      new SequencePreviews(this::ownsWorker, this::changed, this::previewFailed);
  private @Nullable Point tentativePoint;
  private boolean verifyDeclarationOnReopen;
  // A drawing the host writes, or null for a worker tool or none.
  private @Nullable HostDrawing hostDrawing;
  private @Nullable Reopen reopen;
  private @Nullable Runnable retryStart;
  private @Nullable EarlierStart earlierStart;
  private @Nullable String fileToOpen;
  private @Nullable Notice notice;
  private BiConsumer<List<Point>, Boolean> finished = (points, edited) -> {};

  /// The last start sent, settled once it was answered and, if cancelled by then, closed.
  private record EarlierStart(long connection, CompletableFuture<Void> settled) {}

  @FunctionalInterface
  private interface Reopen {
    CompletableFuture<ToolClient.Session> open(long owner, ToolClient client);
  }

  public void onFinished(BiConsumer<List<Point>, Boolean> listener) {
    finished = Objects.requireNonNull(listener);
  }

  public boolean heightFixed() {
    return drawingDraft.heightFixed();
  }

  @FunctionalInterface
  public interface HeightPrint {
    void print(List<Point> footprint, List<Point> replacement, Consumer<@Nullable String> done);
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
      String name, MemberType type, @Nullable MemberValue initial, @Nullable LevelReach reach) {
    public FootprintLevel(String name, MemberType type, @Nullable MemberValue initial) {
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
  public record Footprint(
      @Nullable FootprintLevel level, @Nullable Long redrawY, @Nullable Heights heights) {
    public Footprint(@Nullable FootprintLevel level, @Nullable Long redrawY) {
      this(level, redrawY, null);
    }
  }

  @FunctionalInterface
  public interface DraftPrint {
    void write(List<Point> points, @Nullable MemberValue level, Consumer<@Nullable String> done);
  }

  public record HostDraft(
      String title,
      String instructions,
      boolean pickLevel,
      ToolClient.Placement placement,
      List<Point> ghost,
      DraftPrint print,
      @Nullable HeightPrint heightPrint,
      String finishLabel,
      @Nullable Footprint footprint,
      @Nullable LevelReach reach) {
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
        @Nullable HeightPrint heightPrint,
        String finishLabel,
        @Nullable Footprint footprint) {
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
        BiConsumer<List<Point>, Consumer<@Nullable String>> print,
        @Nullable HeightPrint heightPrint,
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
        BiConsumer<List<Point>, Consumer<@Nullable String>> print,
        @Nullable HeightPrint heightPrint) {
      this(title, instructions, pickLevel, placement, ghost, print, heightPrint, title);
    }

    public HostDraft(
        String title,
        String instructions,
        boolean pickLevel,
        ToolClient.Placement placement,
        List<Point> ghost,
        BiConsumer<List<Point>, Consumer<@Nullable String>> print) {
      this(title, instructions, pickLevel, placement, ghost, print, null);
    }

    public HostDraft(
        String title,
        ToolClient.Placement placement,
        List<Point> ghost,
        BiConsumer<List<Point>, Consumer<@Nullable String>> print) {
      this(title, "", false, placement, ghost, print);
    }
  }

  public @Nullable HostDraft hostDraft() {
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
    var first = drawing().getFirst();
    var last = drawing().getLast();
    var corners =
        new Contributions.Footprint(
            Math.min(first.x(), last.x()), Math.min(first.z(), last.z()),
            Math.max(first.x(), last.x()), Math.max(first.z(), last.z()));
    // Only the level step asks, and a drawing at that step has a level setting.
    levelCheck.begin(Objects.requireNonNull(footprintLevel()).reach(), Optional.of(corners));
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
  public @Nullable String levelRangeText() {
    return levelRange().map(LevelValidation::text).orElse(null);
  }

  /// Why a level cannot be picked, naming what can be, or null when it can.
  public @Nullable String levelError(long y) {
    return LevelValidation.refusal(y, levelRange().orElse(null));
  }

  private DrawingDraft.Kind draftKind() {
    return new DrawingDraft.Kind(placement(), hostDraft(), heightOnly());
  }

  public boolean redrawingBox() {
    return draftKind().redrawingBox();
  }

  public boolean drawingFootprint() {
    return draftKind().footprint();
  }

  public @Nullable FootprintLevel footprintLevel() {
    return draftKind().footprintLevel();
  }

  public boolean footprintLevelStep() {
    return drawingDraft.footprintLevelStep();
  }

  public void footprintGroundAt(BiFunction<Point, Point, @Nullable Point> sample) {
    drawingDraft.groundAt(sample);
  }

  public void refreshFootprintGround() {
    if (drawingDraft.resampleGround()) changed();
  }

  private @Nullable MemberValue levelValue() {
    return drawingDraft.levelValue();
  }

  public @Nullable Point levelPick() {
    return drawingDraft.levelPick();
  }

  boolean needsFootprintLevelPick() {
    return !drawingDraft.levelPicked();
  }

  boolean usesGroundFootprintLevel() {
    return drawingDraft.usesGroundLevel();
  }

  public @Nullable String footprintLevelText() {
    return levelText(levelValue());
  }

  boolean usesDefaultFootprintLevel() {
    return drawingDraft.usesDefaultLevel();
  }

  public static @Nullable String levelText(@Nullable MemberValue level) {
    return switch (level) {
      case MemberValue.IntegerValue integer -> Long.toString(integer.value());
      case MemberValue.NumberValue number -> number.spelling();
      case null, default -> null;
    };
  }

  public long footprintY() {
    return drawingDraft.footprintY();
  }

  public boolean heightStep() {
    return drawingDraft.heightStep();
  }

  public boolean adjustableHeight() {
    return heightStep() && !drawingDraft.heightFixed() && !busy();
  }

  public boolean heightOnly() {
    var open = openHostDrawing();
    return open != null && open.heightOnly();
  }

  private HostDrawing.@Nullable Open openHostDrawing() {
    return hostDrawing == null ? null : hostDrawing.open();
  }

  public @Nullable String backReason() {
    var open = openHostDrawing();
    if (drawing().isEmpty() || open != null && open.heightOnly() && open.returnTo() == null)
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
    // Asked only while there is an offer.
    return Objects.requireNonNull((HostDrawing.HeightOffer) hostDrawing).facts();
  }

  public void changeHeight() {
    if (!hasRedrawHeightOffer() || !available("begin")) return;
    var redraw = Objects.requireNonNull((HostDrawing.HeightOffer) hostDrawing);
    startHeight(redraw.changeHeightDraft(), redraw.footprint(), redraw);
  }

  public void beginHeight(HostDraft draft, List<Point> box) {
    if (!available("begin")) return;
    startHeight(draft, box, null);
  }

  private void startHeight(
      HostDraft draft, List<Point> box, HostDrawing.@Nullable HeightOffer returnTo) {
    ownership++;
    hostDrawing = new HostDrawing.Open(draft, box, returnTo);
    phase = Phase.ACTIVE;
    drawingDraft.startHeight(box);
    changed();
  }

  private void returnToRedrawnFootprint() {
    // Only a height change goes back to an offer.
    var redraw = Objects.requireNonNull(openHostDrawing()).returnTo();
    endTool();
    hostDrawing = redraw;
    say("Height change cancelled. The redrawn footprint is kept.");
  }

  public void beginDrawing(HostDraft draft) {
    if (!available("begin")) return;
    ownership++;
    hostDrawing = HostDrawing.Open.of(draft);
    phase = Phase.ACTIVE;
    drawingDraft.clearError();
    notice = null;
    if (draft.pickLevel()) levelCheck.begin(draft.reach(), Optional.empty());
    changed();
  }

  public @Nullable Point groundCorner() {
    return drawingDraft.groundCorner();
  }

  public void siteBounds(@Nullable Span value) {
    show(drawingDraft.siteBounds(value));
  }

  public @Nullable String typedPointError(Point point) {
    return drawingDraft.typedPointError(point);
  }

  public @Nullable String typedHeightError(long y) {
    String reason = drawingDraft.typedHeightError(y);
    boolean level = footprintLevelStep() || hostDraft() != null && hostDraft().pickLevel();
    return reason == null && level ? levelError(y) : reason;
  }

  public @Nullable String drawingError() {
    return drawingDraft.error();
  }

  public void drawingError(String reason) {
    // A listener that reports again what stands would be told of it again.
    if (telling && reason.equals(drawingDraft.error())) return;
    drawingDraft.error(reason);
    if (notice != null && notice.text().equals(reason)) changed();
    else say(reason);
  }

  public void drawingError(String reason, String actionId) {
    problem(reason, null, actionId);
  }

  public void dismissError() {
    if (!canDismissError()) return;
    drawingDraft.clearError();
    retryStart = null;
    fileToOpen = null;
    say("");
  }

  public boolean canDismissError() {
    return phase == Phase.IDLE
        && !solverJob.pending()
        && (drawingError() != null || notice != null);
  }

  public @Nullable Notice notice() {
    return notice;
  }

  public @Nullable String fileToOpen() {
    return notice != null && "tools.open-design-file".equals(notice.actionId()) ? fileToOpen : null;
  }

  public void designFileOpened() {
    var file = fileToOpen();
    if (file == null || host.text(file) == null) return;
    fileToOpen = null;
    drawingDraft.clearError();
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
    return drawingDraft.points();
  }

  public boolean previewsSequence() {
    return hostDraft() == null && placement() instanceof ToolClient.Sequence seq && seq.preview();
  }

  /// The pointer contributes an automatic point to a preview only. It never enters the draft.
  public void previewPoint(@Nullable Point point) {
    requireEdt();
    if (phase != Phase.ACTIVE || live() == null) return;
    if (!previewsSequence() || Objects.equals(tentativePoint, point)) return;
    tentativePoint = point;
    changed();
  }

  public @Nullable Point tentativePoint() {
    requireEdt();
    return tentativePoint;
  }

  public List<ToolClient.OverlayMark> sequenceMarks() {
    requireEdt();
    return previews.marks();
  }

  public String sequenceExplanation() {
    requireEdt();
    return previews.explanation();
  }

  private void updatePreviews() {
    if (phase != Phase.ACTIVE || live() == null || !previewsSequence()) {
      tentativePoint = null;
      previews.update(null, null, drawingDraft, null);
      return;
    }
    var sequence = (ToolClient.Sequence) Objects.requireNonNull(placement());
    if (drawing().size() >= sequence.max()) tentativePoint = null;
    previews.update(live(), sequence, drawingDraft, tentativePoint);
  }

  private void previewFailed(Throwable failure) {
    if (failure instanceof ServeError.WorkerStopped
        || failure instanceof ServeError.Unknown unknown && unknown.subject().equals("session")) {
      String reason = ((ServeError) failure).describe();
      if (hasWorkerDraft())
        keepDraft("The drawing tool stopped. Your draft hasn’t been saved.", reason);
      else {
        endTool();
        fail("The tool stopped. The edit wasn’t saved.", failure, null);
      }
    } else if (failure instanceof MalformedReply) {
      notificationFailure(failure);
    } else {
      fail("Studio couldn’t preview this draft.", failure, null);
    }
  }

  public void choosePointHeight(int index, long y) {
    if (canEditPoint(index)) show(drawingDraft.chooseHeight(index, y));
  }

  public void moveDraftPoint(int index, Point point) {
    if (canEditPoint(index)) show(drawingDraft.movePoint(index, point));
  }

  public void insertDraftPoint(int index, Point point) {
    if (canEditPoint(index)) show(drawingDraft.insertPoint(index, point));
  }

  public void removeDraftPoint(int index) {
    if (canEditPoint(index)) removedPoint(drawingDraft.removePoint(index));
  }

  private boolean canEditPoint(int index) {
    if (!available("place") || !previewsSequence()) return false;
    if (index >= 0 && index < drawing().size()) return true;
    refuseDrawing("Choose a placed point.");
    return false;
  }

  public ToolClient.@Nullable Placement placement() {
    if (hostDraft() != null) return hostDraft().placement();
    return tool == null ? null : tool.gesture().orElse(null);
  }

  /// Whether the tool cannot be finished without its drawing. Finish, station pointing, the drawing
  /// prompt and the drawing keys ask this, while [#placement] says whether it takes points at all.
  /// A tool with a pick has a second form, which needs no drawing once a pick holds an element. An
  /// existing element needs none until a pick is taken for it: the engine starts every session with
  /// its picks empty, so they cannot say which form the element is in. A drawing that was started
  /// is always needed.
  public boolean needsDrawing() {
    requireEdt();
    if (placement() == null) return false;
    // A placement that no host drawing gives is the tool's.
    if (hostDraft() != null
        || !drawing().isEmpty()
        || Objects.requireNonNull(tool).picks().isEmpty()) return true;
    boolean kept = bound && (live() == null || !live().pickUnknown());
    return !kept && picks().stream().allMatch(pick -> pick.elements().isEmpty());
  }

  /// Whether the tool takes a drawn gesture or picked elements.
  public boolean takesEitherForm() {
    return tool != null && tool.gesture().isPresent() && !tool.picks().isEmpty();
  }

  /// Why a tool of either form can't be picked for or finished: its engine session has ended and
  /// nothing is drawn that Finish could begin a new one for. Null otherwise.
  public @Nullable String lostSessionReason() {
    requireEdt();
    if (!takesEitherForm() || live() != null || !drawing().isEmpty() || phase != Phase.ACTIVE)
      return null;
    return canRetry()
        ? "The tool session ended. Retry the drawing tool first."
        : "The tool session ended. Cancel and start the tool again.";
  }

  private List<ToolClient.PickState> heldPicks() {
    return picks().stream().filter(pick -> !pick.elements().isEmpty()).toList();
  }

  /// Whether clearing what is picked is a way to finish the drawing. A pick that needs an element
  /// can't be emptied.
  public boolean canClearHeldPicks() {
    return !heldPicks().isEmpty() && heldPicks().stream().allMatch(pick -> pick.min() == 0);
  }

  // A tool takes its gesture or its elements, not both, and it sees the gesture only at Finish. So
  // points over a held pick stop here, whatever the tool would have made of them.
  private @Nullable String heldPickReason() {
    if (drawing().isEmpty() || heldPicks().isEmpty()) return null;
    var needed = heldPicks().stream().filter(pick -> pick.min() > 0).findFirst();
    var pick = needed.orElseGet(() -> heldPicks().getFirst());
    return "The %s pick holds %s. Remove the points%s."
        .formatted(
            pick.name(),
            String.join(" and ", pick.elements()),
            needed.isPresent() ? " to finish with it" : ", or clear the pick");
  }

  // A removed gesture must not be finished by a session that may still hold it, and without a
  // session there is nothing to pick for or to finish.
  private boolean needsNewSession() {
    var worker = live();
    return takesEitherForm() && drawing().isEmpty() && (worker == null || worker.gestureUnknown());
  }

  private void submitLevelPick(Point point, Contributions.@Nullable ReachableLevels range) {
    var reason = LevelValidation.refusal(point.y(), range);
    if (reason != null) {
      refuseDrawing(reason);
      return;
    }
    drawingDraft.only(point);
    commit();
  }

  /// Adds a point whose coordinates somebody typed, so its Y isn't moved as a picked one is.
  public void addTypedCell(Point point) {
    boolean first = drawing().isEmpty();
    addCell(point);
    if (first && !drawing().isEmpty()) drawingDraft.firstCornerTyped();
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
      show(drawingDraft.redrawCorner(point));
      return;
    }
    if (drawingFootprint() && drawing().size() == 1) {
      oppositeCorner(point);
      return;
    }
    if (heightStep() && !drawingDraft.heightFixed()) {
      setHeight(point.y(), true);
      return;
    }
    tentativePoint = null;
    show(drawingDraft.append(point));
  }

  /// Reports what a change to the draft did. A footprint whose corners changed asks again which
  /// levels it can reach.
  private void show(DrawingDraft.DraftChange change) {
    switch (change) {
      case DrawingDraft.DraftChange.Refused refused -> {
        if (!refused.repeated()) refuseDrawing(refused.reason());
      }
      case DrawingDraft.DraftChange.Full full -> refuse(full.reason());
      case DrawingDraft.DraftChange.Placed placed -> say(placed.message());
      case DrawingDraft.DraftChange.Moved moved -> {
        if (moved.footprintResized()) checkFootprintLevel();
        changed();
      }
      case DrawingDraft.DraftChange.Same same -> {}
    }
  }

  private void pickFootprintLevel(Point point) {
    var reason = drawingDraft.heightError(point.y());
    if (reason == null) reason = levelError(point.y());
    if (reason != null) {
      refuseDrawing(reason);
      return;
    }
    drawingDraft.pickLevel(point);
    drawingDraft.clearError();
    changed();
  }

  private void pickDraftLevel(Point point) {
    if (pendingLevelPick != null) return;
    var range = levelRange();
    if (levelCheck.shouldWait(range)) {
      pendingLevelPick = point;
      drawingDraft.clearError();
      changed();
      return;
    }
    submitLevelPick(point, range.orElse(null));
  }

  public void setHeight(long y, boolean fixed) {
    if (!adjustableHeight() || !available("place")) return;
    show(drawingDraft.setHeight(y, fixed));
  }

  public void adjustBoxEdge(boolean bottom, long y) {
    if (adjustableHeight()) show(drawingDraft.adjustBoxEdge(bottom, y));
  }

  public void nudgeBoxEdge(boolean bottom, int delta) {
    if (adjustableHeight()) show(drawingDraft.nudgeBoxEdge(bottom, delta));
  }

  public void oppositeCorner(Point point) {
    if (!available("place") || drawing().size() != 1) return;
    if (redrawingBox()) {
      show(drawingDraft.redrawCorner(point));
      return;
    }
    String reason = drawingDraft.oppositeCornerError(point);
    if (reason != null) {
      refuseDrawing(reason);
      return;
    }
    var last = drawingDraft.band(point);
    // Any other box places its second corner, and then its height, the way a click does.
    if (drawingFootprint()) show(drawingDraft.footprintCorner(last));
    else addCell(last);
  }

  /// Whether a refused height keeps the drawn box from being finished.
  boolean refusesHeight() {
    return drawingDraft.refusesHeight();
  }

  public @Nullable String boxDimensionsError(long width, long length) {
    return drawingDraft.boxDimensionsError(width, length);
  }

  public boolean setBoxDimensions(long width, long length) {
    if (!available("place")) return false;
    String reason = boxDimensionsError(width, length);
    if (reason != null) {
      refuseDrawing(reason);
      return false;
    }
    var next = drawingDraft.sizedCorner(width, length);
    if (drawing().size() == 1) {
      oppositeCorner(next);
      return drawing().size() > 1;
    }
    show(drawingDraft.resize(next));
    return true;
  }

  public void removeCell() {
    if (backReason() != null) return;
    if (heightOnly()) {
      returnToRedrawnFootprint();
      return;
    }
    levelCheck.clear();
    removedPoint(drawingDraft.removeLast());
  }

  private void removedPoint(DrawingDraft.DraftChange change) {
    // Do not publish an empty drawing while its old session may still commit the removed gesture.
    if (needsNewSession()) rebase(false);
    else show(change);
  }

  private void finishDrawing(boolean retried) {
    var worker = live();
    if (worker == null || !Objects.equals(baseline, host.text(path()))) {
      rebase(true);
      return;
    }
    phase = Phase.CHANGING;
    drawingDraft.clearError();
    var points = drawingDraft.gesturePoints();
    var shape = Objects.requireNonNull(placement());
    changed();
    if (!ownsWorker(worker)) return;
    worker
        .place(shape, points, drawingDraft.explicitHeights())
        .whenCompleteAsync(
            (preview, failure) -> {
              if (!ownsWorker(worker)) return;
              if (failure != null) refusedDrawing(failure, retried);
              else commitWorker(worker, points, retried);
            },
            ToolSession::onEdt);
  }

  private void refusedDrawing(Throwable failure, boolean retried) {
    if (!Objects.equals(baseline, host.text(path()))
        || (!retried && unwrap(failure) instanceof ServeError.ContentModified)) {
      rebase(true);
    } else {
      phase = Phase.ACTIVE;
      var worker = live();
      // A refused commit has already retired the session.
      if (worker != null && unwrap(failure) instanceof ServeError.ResponseTooLarge)
        worker.forgetGesture();
      var general = "The drawing wasn’t saved. Check the draft before finishing again.";
      refused(worker, RefusalReason.or(unwrap(failure), general), failure);
    }
  }

  // A gesture belongs to the text it started against. Never apply an edit with stale ranges.
  private void rebase(boolean finish) {
    phase = Phase.STARTING;
    drawingDraft.clearError();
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
    var file = path();
    var current = host.text(file);
    if (!ownsWorker(owner)) return;
    baseline = current;
    if (baseline == null) {
      phase = Phase.ACTIVE;
      fileToOpen = file;
      problem(
          "The drawing can’t be saved while " + file + " is closed.",
          null,
          "tools.open-design-file");
      return;
    }
    var settled = new CompletableFuture<Void>();
    earlierStart = new EarlierStart(connection, settled);
    var elements = host.pickElements();
    openDraft(owner, client)
        .whenCompleteAsync(
            (fresh, failure) -> {
              if (!ownsWorker(owner)) {
                cancelLateStart(connection, client, fresh)
                    .whenComplete((unused, refused) -> settled.complete(null));
                return;
              }
              settled.complete(null);
              if (failure != null) {
                phase = Phase.ACTIVE;
                reopenFailed(
                    takesEitherForm() && drawing().isEmpty()
                        ? "Studio couldn’t reopen the tool."
                        : "Studio couldn’t reopen the drawing. Your draft is still here.",
                    failure);
                return;
              }
              link.adopt(
                  new LiveToolSession(client, fresh, connection, elements, this::flushMoves));
              String lost = lostPick;
              lostPick = null;
              if (finish) finishDrawing(true);
              else {
                phase = Phase.ACTIVE;
                say(lost == null ? "" : lost);
              }
            },
            ToolSession::onEdt);
  }

  /// A draft outlives its connection. A replacement may advertise the same name without the
  /// capability that lets us send its explicit height choices.
  private CompletableFuture<ToolClient.Session> openDraft(long owner, ToolClient client) {
    var opening = Objects.requireNonNull(reopen);
    if (!previewsSequence() || !verifyDeclarationOnReopen) return opening.open(owner, client);
    return client
        .list()
        .thenComposeAsync(
            tools -> {
              if (!ownsWorker(owner))
                return CompletableFuture.failedFuture(new CancellationException());
              if (!tools.contains(tool))
                throw new ReopenRefused(
                    "The drawing tool changed on this connection. Your draft is still here. Retry"
                        + " with a tool that supports sequence previews and explicit heights.");
              verifyDeclarationOnReopen = false;
              return opening.open(owner, client);
            },
            ToolSession::onEdt);
  }

  private void reopenFailed(String fallback, Throwable failure) {
    if (unwrap(failure) instanceof ReopenRefused refusal) {
      problem(Objects.requireNonNull(refusal.getMessage()), null, "tools.retry-drawing");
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

  private @Nullable String path;
  private @Nullable String baseline;
  private String message = "";
  private boolean closed;
  private long ownership;
  // The editor owns the result and the drawing stays reserved until the callback claims it.
  private @Nullable LocalApply localApply;
  private final List<Runnable> listeners = new ArrayList<>();
  // Set while the listeners are being told of a change.
  private boolean telling;

  public ToolSession(ServeChannel channel, Host host) {
    requireEdt();
    this.host = host;
    this.channel = channel;
    link = new WorkerLink(channel.generation());
    solverJob = new SolverJob(channel, this::solverJobUpdated);
    notifications = new WorkerNotifications(channel, new NotificationUpdates());
  }

  /// Hands each current notification to the part of the session it is about.
  private final class NotificationUpdates implements WorkerNotifications.Updates {
    @Override
    public void preview(ToolClient.Preview preview, long arrived) {
      ToolSession.this.preview(preview, arrived);
    }

    @Override
    public void progress(JobClient.Progress progress, long arrived) {
      solverJob.progress(progress, arrived);
    }

    @Override
    public void stopped(WorkerNotifications.WorkerStop stop, long arrived) {
      workerStopped(stop, arrived);
    }

    @Override
    public void malformedStop(Map<String, Object> params) {
      malformedWorkerStop(params);
    }

    @Override
    public void failed(MalformedReply failure) {
      notificationFailure(failure);
    }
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

  public ToolClient.@Nullable ToolInfo tool() {
    requireEdt();
    return tool;
  }

  public @Nullable String session() {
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

  public boolean hasCandidates(ToolClient.PickState pick) {
    requireEdt();
    var worker = live();
    return worker != null && worker.hasCandidates(pick);
  }

  public WorkspaceClient.@Nullable ElementRef pickTarget(WorkspaceClient.ElementRef selected) {
    requireEdt();
    var worker = live();
    return worker == null ? null : worker.pickTarget(selected);
  }

  public boolean noPickCandidates() {
    return !picks().isEmpty() && picks().stream().noneMatch(this::hasCandidates);
  }

  public List<ToolClient.PickState> picks() {
    requireEdt();
    return live() == null ? List.of() : live().picks();
  }

  public List<ToolClient.RangeState> ranges() {
    requireEdt();
    return live() == null ? List.of() : live().ranges();
  }

  /// The ranges that have a line in the world, so their stations can be pointed at.
  public List<String> rangeLines() {
    requireEdt();
    return live() == null
        ? List.of()
        : live().lines().stream().map(ToolClient.RangeLine::range).toList();
  }

  /// The line of `range`, or empty while the session gives none.
  Optional<ToolClient.RangeLine> rangeLine(String range) {
    requireEdt();
    return live() == null
        ? Optional.empty()
        : live().lines().stream().filter(line -> line.range().equals(range)).findFirst();
  }

  /// Whether an answer too large to send left the range lines unknown, until a reply or a preview
  /// gives them again.
  boolean linesUnknown() {
    requireEdt();
    return live() != null && live().linesUnknown();
  }

  /// Whether the value of `range` may not be what the builder gave for the elements picked now.
  boolean outdated(String range) {
    requireEdt();
    return live() != null && live().outdated(range);
  }

  public String message() {
    requireEdt();
    return message;
  }

  public boolean busy() {
    requireEdt();
    return (phase != Phase.IDLE && phase != Phase.ACTIVE) || solverJob.pending();
  }

  public @Nullable String job() {
    requireEdt();
    return solverJob.jobId();
  }

  public boolean jobPending() {
    requireEdt();
    return solverJob.pending();
  }

  public JobClient.@Nullable Result jobResult() {
    requireEdt();
    return solverJob.result();
  }

  /// Null means available. A pending start also owns the single worker slot.
  public @Nullable String unavailableReason(String operation) {
    requireEdt();
    if (closed) return "This tool is closed.";
    if (operation.equals("cancel-job")) return solverJob.cancelUnavailableReason();
    if (solverJob.pending()) return "Wait for the tool job to finish.";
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

  private @Nullable String workerPointUnavailable() {
    String reason = unavailableReason("move");
    if (reason != null) return reason;
    return live() == null ? "Select a point in an extension tool first." : null;
  }

  private @Nullable String commitUnavailable() {
    if (footprintLevelStep() && checkingLevelRange()) return "Wait for the level check to finish.";
    String stopped = lostSessionReason();
    if (stopped == null) stopped = heldPickReason();
    if (stopped != null) return stopped;
    if (needsDrawing() && drawing().size() < Objects.requireNonNull(placement()).min())
      return missingPoints();
    if (footprintLevelStep() && levelValue() == null) {
      return "No ground is loaded at the centre of this footprint.";
    }
    return unavailableReason("move");
  }

  private String missingPoints() {
    int minimum = Objects.requireNonNull(placement()).min();
    String points = minimum == 1 ? "Place a point" : "Place at least " + minimum + " points";
    // Once a point is placed, only the drawing can finish the tool.
    boolean eitherWay =
        drawing().isEmpty() && tool != null && !tool.picks().isEmpty() && !noPickCandidates();
    return points + (eitherWay ? " or pick an element first." : " first.");
  }

  /// Checks the applied drawing. The workspace checks any unsubmitted input first.
  public @Nullable String finishRefusal() {
    String reason = unavailableReason("commit");
    return reason != null ? reason : drawingCommitError();
  }

  private @Nullable String drawingCommitError() {
    if (needsDrawing() && placement() instanceof ToolClient.Box) {
      String reason = drawingDraft.finishError();
      if (reason != null) return reason;
    }
    return footprintLevelStep()
        ? LevelValidation.refusal(levelValue(), levelRange().orElse(null))
        : null;
  }

  public void begin(ToolClient.ToolInfo info, Target target) {
    begin(info, target, () -> {});
  }

  /// Runs the continuation only for this successful start, never for a late answer or a retry.
  public void begin(ToolClient.ToolInfo info, Target target, Runnable opened) {
    begin(info, target, false, opened);
  }

  private void begin(ToolClient.ToolInfo info, Target target, boolean refresh, Runnable opened) {
    if (!available("begin")) return;
    String text = host.text(target.path());
    if (text == null) {
      refuse("Open the design file before starting a tool.");
      return;
    }
    long owner = start(info, target.path(), text, true);
    if (!ownsWorker(owner)) return;
    var client = new ToolClient(pinned(link.generation()));
    Runnable restart = () -> begin(info, target, true, () -> {});
    retryStart = restart;
    Reopen current = (attempt, pinnedClient) -> beginCurrent(attempt, pinnedClient, info, target);
    reopen = current;
    begun(
        owner,
        link.lifetime(),
        client,
        () ->
            refresh
                ? current.open(owner, client)
                : client.begin(info.component(), info.name(), target),
        restart,
        false,
        opened);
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
      ToolClient.ToolInfo info, String path, String kind, String name, @Nullable String snapshot) {
    scratch(info, path, kind, name, snapshot, () -> {});
  }

  /// As for a bound edit, the continuation belongs only to this start.
  public void scratch(
      ToolClient.ToolInfo info,
      String path,
      String kind,
      String name,
      @Nullable String snapshot,
      Runnable opened) {
    if (!available("scratch")) return;
    if (!host.acceptsElements(Path.of(path))) {
      refuse("Open a design file other than site.ae before drawing.");
      return;
    }
    String text = host.text(path);
    if (text == null) {
      refuse("Open the design file before starting a tool.");
      return;
    }
    long owner = start(info, path, text, false);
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
        () -> client.scratch(info.component(), info.name(), path, kind, name, snapshot),
        restart,
        true,
        opened);
  }

  private long start(ToolClient.ToolInfo info, String file, String text, boolean existing) {
    long owner = ++ownership;
    link.rebind(channel.generation());
    verifyDeclarationOnReopen = false;
    hostDrawing = null;
    tool = info;
    bound = existing;
    lostPick = null;
    path = file;
    baseline = text;
    phase = Phase.STARTING;
    drawingDraft.clearError();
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
      Supplier<CompletableFuture<ToolClient.Session>> request,
      Runnable restart,
      boolean scratch,
      Runnable onOpened) {
    var settled = new CompletableFuture<Void>();
    var elements = host.pickElements();
    var opened = afterEarlierStart(owner, connection, request);
    earlierStart = new EarlierStart(connection, settled);
    opened.whenComplete((begun, failure) ->
        onEdt(() -> {
          if (!ownsWorker(owner)) {
            cancelLateStart(connection, client, begun)
                .whenComplete((unused, refused) -> settled.complete(null));
            return;
          }
          settled.complete(null);
          if (failure != null) {
            endTool();
            var cause = unwrap(failure);
            if (scratch
                && cause instanceof ServeError error
                && "Invalid params".equals(error.getMessage())) {
              fail("The tool couldn’t start on a new element.", cause, "go.element");
            } else {
              retryStart = restart;
              reopenFailed("The tool couldn’t start.", cause);
            }
            return;
          }
          retryStart = null;
          link.adopt(new LiveToolSession(client, begun, connection, elements, this::flushMoves));
          phase = Phase.ACTIVE;
          say(
              switch (placement()) {
                case ToolClient.Box box ->
                    "Place two opposite corners in 3D or Top, or enter coordinates.";
                case ToolClient.Sequence sequence ->
                    "Place points in 3D or Top, or enter coordinates.";
                case null -> "";
              });
          if (ownsWorker(owner) && phase == Phase.ACTIVE) onOpened.run();
        }));
  }

  /// Sends a start once the engine has let go of one cancelled before it was answered. The engine
  /// keeps one session open and refuses a second, and the cancelled one can only be closed by the
  /// id in its answer. A start cancelled while it waits is never sent.
  private CompletableFuture<ToolClient.Session> afterEarlierStart(
      long owner, long connection, Supplier<CompletableFuture<ToolClient.Session>> request) {
    var earlier = earlierStart;
    if (earlier == null || earlier.connection() != connection || earlier.settled().isDone())
      return request.get();
    return earlier
        .settled()
        .thenComposeAsync(
            unused ->
                ownsWorker(owner)
                    ? request.get()
                    : CompletableFuture.failedFuture(new CancellationException()),
            ToolSession::onEdt);
  }

  private CompletableFuture<Void> cancelLateStart(
      long connection, ToolClient client, ToolClient.@Nullable Session opened) {
    return opened != null && connection == link.lifetime()
        ? client.cancel(opened.session())
        : CompletableFuture.completedFuture(null);
  }

  public @Nullable String drawingProgress(String title) {
    return switch (phase) {
      case STARTING -> drawing().isEmpty() ? "Starting " + title + "…" : "Reopening the drawing…";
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
    if (worker == null || current == null || spec == null) {
      refuseInput("That point is no longer available. Select another point.", null);
      return;
    }
    if (!worker.queueMove(spec, current, candidate)) return;
    if (notice != null && "tools.coordinates".equals(notice.actionId())) {
      notice = null;
      message = "";
      drawingDraft.clearError();
    }
    changed();
  }

  private boolean flushMoves(@Nullable LiveToolSession worker) {
    if (worker == null) return true;
    if (worker != live()) return false;
    if (worker.flushMoves()) return worker == live();
    // A move refused because its connection was replaced has already ended the tool.
    if (worker == live())
      refuseInput("The point couldn’t be sent to the engine. Wait for it to reconnect.", null);
    return false;
  }

  public void insert(String handle, long index, Point position) {
    if (!available("insert")) return;
    var worker = Objects.requireNonNull(live());
    if (!flushMoves(worker)) return;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.insert(handle, index, position),
        failure -> "The point wasn’t added. Check the coordinates and enter them again.",
        Effects.NONE,
        null,
        null);
  }

  public void remove(String handle, long index) {
    if (!available("remove")) return;
    var worker = Objects.requireNonNull(live());
    if (!flushMoves(worker)) return;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.remove(handle, index),
        failure -> "The point wasn’t removed. Select a point that is still in the preview.",
        Effects.NONE,
        null,
        null);
  }

  private boolean validPickElement(@Nullable String element) {
    if (element == null) return false;
    var assembly = host.assembly();
    if (assembly != null && element.startsWith(assembly + "."))
      element = element.substring(assembly.length() + 1);
    return element.matches("[a-z][a-z0-9_]*");
  }

  public void pick(String name, List<String> elements) {
    pick(name, elements, null);
  }

  public void pick(String name, List<String> elements, @Nullable Runnable accepted) {
    if (!available("pick")) return;
    if (name == null
        || !name.matches("[a-z][a-z0-9_]*")
        || elements == null
        || elements.stream().anyMatch(element -> !validPickElement(element))) {
      refuseInput(
          "The tool couldn’t use that selection. Select the elements again.", "Invalid params");
      return;
    }
    var spec = picks().stream().filter(pick -> pick.name().equals(name)).findFirst();
    if (spec.isEmpty()) {
      refuseInput("The tool no longer offers " + name + ". Choose another selection.", null);
      return;
    }
    if (elements.size() < spec.get().min() || elements.size() > spec.get().max()) {
      refuseInput(
          "Choose " + spec.get().min() + " to " + spec.get().max() + " elements for " + name + ".",
          null);
      return;
    }
    var seen = new HashSet<String>();
    for (String element : elements) {
      if (!seen.add(element)) {
        refuseInput(element + " is already selected. Choose a different element.", null);
        return;
      }
    }
    // Only a live worker offers picks.
    var worker = Objects.requireNonNull(live());
    for (String element : elements) {
      String reason = worker.pickRefusal(spec.get(), element);
      if (reason != null) {
        refuseInput(reason, null);
        return;
      }
    }
    if (!flushMoves(worker)) return;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.pick(name, elements),
        failure -> pickRefusal(spec.get(), failure),
        new Effects(
            worker::outdateRanges,
            () -> {
              worker.outdateRanges();
              worker.forgetPick();
            }),
        accepted,
        null);
  }

  private static String pickRefusal(ToolClient.PickState pick, Throwable failure) {
    if (failure instanceof ServeError refusal
        && "Wrong kind".equals(refusal.getMessage())
        && refusal.data().get("element") instanceof String element
        && refusal.data().get("kind") instanceof String kind)
      return pick.spec().rule().isPresent()
          ? "The %s pick doesn’t accept %s. Choose a different element."
              .formatted(pick.name(), element)
          : "The element %s has the kind %s, and the %s pick takes %s."
              .formatted(element, kind, pick.name(), String.join(" or ", pick.kinds()));
    return RefusalReason.or(
        failure, "The selection didn’t change. Check the selected elements and preview again.");
  }

  public void range(String name, String from, String to) {
    range(name, from, to, null);
  }

  /// As [#range(String,String,String)], telling `answered` whether the tool took the range. It runs
  /// on the event thread, unless the request was not sent or the session ended first.
  ///
  /// @return whether the request was sent
  boolean range(String name, String from, String to, @Nullable Consumer<Boolean> answered) {
    if (!available("range")) return false;
    if (name == null || !name.matches("[a-z][a-z0-9_]*") || from == null || to == null) {
      refuseInput("The tool couldn’t use that range. Enter both endpoints.", "Invalid params");
      return false;
    }
    if (ranges().stream().noneMatch(range -> range.name().equals(name))) {
      refuseInput("The tool no longer offers " + name + ". Choose another range.", null);
      return false;
    }
    ExactNumber first;
    ExactNumber last;
    try {
      first = ExactNumber.parse(from);
    } catch (IllegalArgumentException invalid) {
      refuseInput("Enter a number for From in " + name + ".", null);
      return false;
    }
    try {
      last = ExactNumber.parse(to);
    } catch (IllegalArgumentException invalid) {
      refuseInput("Enter a number for To in " + name + ".", null);
      return false;
    }
    if (first.compareTo(last) > 0) {
      refuseInput("In " + name + ", enter a To value at or above From.", null);
      return false;
    }
    // Only a live worker offers ranges.
    var worker = Objects.requireNonNull(live());
    if (!flushMoves(worker)) return false;
    phase = Phase.CHANGING;
    handled(
        worker,
        worker.range(name, from, to),
        failure ->
            RefusalReason.or(
                failure, "The range didn’t change. Check both endpoints and preview again."),
        new Effects(() -> worker.given(name), () -> worker.outdate(name)),
        answered == null ? null : () -> answered.accept(true),
        answered == null ? null : () -> answered.accept(false));
    return true;
  }

  /// What a request leaves behind beside the reply's own state, when the tool took it and when an
  /// answer too large to send leaves that unknown. Each runs before listeners hear of the reply.
  private record Effects(Runnable taken, Runnable unknown) {
    static final Effects NONE = new Effects(() -> {}, () -> {});
  }

  private void handled(
      LiveToolSession worker,
      CompletableFuture<ToolClient.State> request,
      Function<Throwable, String> refusal,
      Effects effects,
      @Nullable Runnable accepted,
      @Nullable Runnable refused) {
    // A request refused because its connection was replaced has already ended the tool and said
    // why, which clearing the message here would hide.
    if (!ownsWorker(worker)) return;
    notice = null;
    message = "";
    // A refusal from an earlier selection must not greet the drawing when the pick is cleared.
    if (drawing().isEmpty() && !Objects.requireNonNull(tool).picks().isEmpty())
      drawingDraft.clearError();
    changed();
    request.whenCompleteAsync(
        (state, failure) -> {
          if (!ownsWorker(worker)) return;
          phase = Phase.ACTIVE;
          if (failure != null) {
            var cause = unwrap(failure);
            if (cause instanceof ServeError.ResponseTooLarge) effects.unknown().run();
            refused(worker, refusal.apply(cause), failure);
            if (refused != null && ownsWorker(worker)) refused.run();
            return;
          }
          worker.accept(state);
          effects.taken().run();
          say("");
          if (accepted != null && ownsWorker(worker)) accepted.run();
        },
        ToolSession::onEdt);
  }

  /// Says why a request changed nothing that Studio can see. After an answer too large to send, the
  /// input may have been taken and the range lines are unknown, so the stations are typed.
  private void refused(@Nullable LiveToolSession worker, String refusal, Throwable failure) {
    if (unwrap(failure) instanceof ServeError.ResponseTooLarge && !ranges().isEmpty()) {
      // Only a live worker offers ranges.
      Objects.requireNonNull(worker).forgetLines();
      fail(
          "The answer was too large to send, so the range lines are unknown. Enter the stations"
              + " as numbers.",
          failure,
          "tools.range");
    } else {
      fail(refusal, failure, null);
    }
  }

  private void preview(ToolClient.Preview preview, long arrived) {
    if (live() == null || arrived != link.generation()) return;
    boolean lines = live().takeLines(preview);
    boolean shown = phase == Phase.ACTIVE && live().preview(preview);
    if (lines || shown) changed();
  }

  public void commit() {
    if (!available("commit")) return;
    String reason = drawingCommitError();
    if (reason != null) {
      refuseDrawing(reason);
      return;
    }
    if (hostDraft() != null) {
      commitHostDraft();
      return;
    }
    if (needsDrawing()) {
      if (flushMoves(live())) finishDrawing(false);
      return;
    }
    if (!Objects.equals(baseline, host.text(path()))) {
      cancelTool(EDIT_NOT_APPLIED);
      return;
    }
    var worker = live();
    if (!flushMoves(worker)) return;
    // With nothing drawn, a lost session has already refused the commit.
    commitWorker(Objects.requireNonNull(worker), List.of(), false);
  }

  private void commitHostDraft() {
    var level = footprintLevelStep() ? levelValue() : null;
    var points = drawingDraft.gesturePoints();
    var open = (HostDrawing.Open) Objects.requireNonNull(hostDrawing);
    if (open.unchanged(points)) {
      endTool();
      say("Drawing finished.");
      return;
    }
    phase = Phase.APPLYING;
    drawingDraft.clearError();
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
    say(Objects.requireNonNull(drawingProgress("the tool")));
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
    say(Objects.requireNonNull(drawingProgress("the tool")));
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

  private void finishWorkerApply(LocalApply apply, @Nullable String refusal) {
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
    String currentText = host.text(path());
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
      String appliedText = applied ? host.text(path()) : null;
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
    if (!Objects.equals(baseline, host.text(path()))) {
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

  private void cancelTool(String reason, @Nullable Runnable activate) {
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
    say("Cancelling tool…");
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

  private void malformedWorkerStop(Map<String, Object> params) {
    if (closed) return;
    problem(
        "Studio couldn’t tell whether the tool or job stopped.",
        "ae/worker/stopped: " + Json.encode(params),
        null);
  }

  private void workerStopped(WorkerNotifications.WorkerStop stop, long arrived) {
    if (closed) return;
    String reason = stop.reason();
    // Ids are per connection, so a stop read from another one says nothing about these.
    boolean toolStopped = workerToolStopped(arrived, stop.sessions());
    boolean jobStopped = solverJob.workerStopped(arrived, stop.jobs());
    if (toolStopped) {
      if (placement() != null && !drawing().isEmpty()) {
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

  private void notificationFailure(Throwable failure) {
    if (!closed) fail("Studio couldn’t read an update from the engine.", failure, null);
  }

  private @Nullable HandleSpec spec(String handle) {
    for (var spec : Objects.requireNonNull(tool).handles())
      if (spec.name().equals(handle)) return spec;
    return null;
  }

  private boolean available(String operation) {
    String refusal = unavailableReason(operation);
    if (refusal == null) return true;
    if (!closed) refuse(refusal);
    return false;
  }

  // A listener that asks for something while it is being told of a change would be told that it
  // was refused, ask again and never return. So a refused request tells the listeners only when
  // the request came from somewhere else.
  private void refuse(String reason) {
    if (!telling) say(reason);
  }

  private void refuseDrawing(String reason) {
    if (!telling) drawingError(reason);
  }

  private void refuseInput(String text, @Nullable String details) {
    if (!telling) problem(text, details, null);
  }

  private boolean owns(long owner) {
    return !closed && owner == ownership;
  }

  private boolean ownsWorker(long owner) {
    return owns(owner) && onWorkerConnection();
  }

  private boolean ownsWorker(@Nullable LiveToolSession worker) {
    return !closed && worker != null && worker == live() && onWorkerConnection();
  }

  private boolean onWorkerConnection() {
    // A reply can pass its transport pin before the EDT handles it.
    if (link.generation() == channel.generation()) return true;
    connectionLost(link.generation());
    return false;
  }

  private @Nullable LiveToolSession live() {
    return link.live();
  }

  private @Nullable LiveToolSession retireWorker() {
    return link.retire();
  }

  private boolean hostSaveOrphaned() {
    return hostDrawing instanceof HostDrawing.Saving saving && saving.orphanedBy(link.lifetime());
  }

  /// The design file of the current tool, which has one from its start to [#endTool].
  private String path() {
    return Objects.requireNonNull(path);
  }

  private void endTool() {
    ownership++;
    localApply = null;
    retireWorker();
    levelCheck.clear();
    pendingLevelPick = null;
    phase = Phase.IDLE;
    drawingDraft.clear();
    tool = null;
    hostDrawing = null;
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

  // A listener can change the session, which tells the listeners again from inside this.
  private void changed() {
    updatePreviews();
    boolean nested = telling;
    telling = true;
    try {
      for (int i = 0; i < listeners.size(); i++) listeners.get(i).run();
    } finally {
      telling = nested;
    }
  }

  static Throwable unwrap(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null)
      failure = failure.getCause();
    return failure;
  }

  private void problem(String text, @Nullable String details, @Nullable String action) {
    notice = new Notice(text, details, action);
    message = text;
    if (placement() != null) drawingDraft.error(text);
    changed();
  }

  private void fail(String text, Throwable failure, @Nullable String action) {
    var cause = unwrap(failure);
    var detail =
        cause instanceof ServeError error
            ? Json.encode(
                Map.of(
                    "code",
                    error.code(),
                    "message",
                    Objects.requireNonNull(error.getMessage()),
                    "data",
                    error.data()))
            : cause.toString();
    problem(text, detail, action);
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
    notifications.invalidate();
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
    var kept = Objects.requireNonNull(hostDrawing).keptNotice();
    if (kept != null) say(kept);
  }

  private void keepDisconnectedDraft(@Nullable String refusal) {
    // A refused editor handoff can discover the replacement before the host reports it.
    verifyDeclarationOnReopen = true;
    link.rebind(channel.generation());
    keepDraft(DRAFT_KEPT, refusal);
  }

  private boolean hasNotice() {
    return notice != null || drawingError() != null;
  }

  private boolean hasWorkerDraft() {
    return hostDraft() == null && placement() != null && !drawing().isEmpty();
  }

  /// Ends the engine session of a drawing but keeps its points, and offers to reopen it.
  private void keepDraft(String text, @Nullable String details) {
    // The points stay here, but what was picked is the engine session's.
    if (!heldPicks().isEmpty())
      lostPick = "The %s pick wasn’t kept.".formatted(heldPicks().getFirst().name());
    ownership++;
    retireWorker();
    phase = Phase.ACTIVE;
    problem(lostPick == null ? text : text + " " + lostPick, details, "tools.retry-drawing");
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
    notifications.close();
    // Releasing a draft provider can call back while the session is closing.
    solverJob.close();
    endTool();
    if (abandoned != null) abandoned.cancel(link.lifetime());
    listeners.clear();
  }
}
