package org.assemblyengine.studio.view3d;

import java.awt.AWTEvent;
import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.DoublePredicate;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;
import org.assemblyengine.studio.serve.Point;
import org.jspecify.annotations.Nullable;

/// How a 3D view looks at an open plan or review: which side of it shows, whether the changes are
/// highlighted, and which group of changes the builder last went to.
///
/// Changing the side never moves the camera, so the two sides can be compared by eye. Only going to
/// a change moves it. Everything here runs on the event thread, but for the picks it returns.
public final class PlanChangesView {
  /// What shows: the world without the plan, with it, or the two side by side in one view.
  public enum Side {
    BEFORE,
    AFTER,
    SPLIT;

    private Side other() {
      return this == BEFORE ? AFTER : BEFORE;
    }
  }

  /// What the view compares.
  enum Subject {
    PLAN(Side.AFTER),
    // A review outlines where a shape was and where it is, which only a split shows together.
    REVIEW(Side.SPLIT);

    private final Side opensOn;

    Subject(Side opensOn) {
      this.opensOn = opensOn;
    }
  }

  private static final String NO_CHANGES = "This review has no changed cells to go to.";
  private static final String NO_PLAN =
      "Open a plan that changes blocks to compare before and after.";
  private static final String HIDDEN = "Show plan changes to compare before and after.";

  private static final double MARGIN = 0.04;

  private final Subject subject;
  private final Runnable changed;
  private final Consumer<SliceSource.Extent> goTo;
  private final PlanChangesBar bar;
  private final SplitDivider divider = new SplitDivider(this);
  private final HeldKey flipKey = new HeldKey();
  private PlanLayer.@Nullable State plan;
  private boolean visible;
  private boolean sceneShown = true;
  private Side side;
  private boolean highlighted = true;
  private double split = 0.5;
  // Where to go once the plan now being read is drawn, or null.
  private @Nullable Runnable pending;
  private Runnable drawnChanged = () -> {};
  private Consumer<String> unreached = reason -> {};
  private Runnable dismissed = () -> {};
  // The group last gone to, or -1 before the first.
  private int at = -1;

  /// @param changed draws the view again
  /// @param goTo moves the camera to a box of cells
  PlanChangesView(Subject subject, Runnable changed, Consumer<SliceSource.Extent> goTo) {
    this.subject = subject;
    this.side = subject.opensOn;
    this.changed = changed;
    this.goTo = goTo;
    // A review is not a layer of the view, so there is nothing for its bar to switch off.
    this.bar = new PlanChangesBar(this, subject == Subject.PLAN);
  }

  /// Takes what the close button of a plan's bar does.
  void onDismiss(Runnable run) {
    dismissed = run;
  }

  void dismiss() {
    dismissed.run();
  }

  PlanChangesBar bar() {
    return bar;
  }

  SplitDivider divider() {
    return divider;
  }

  /// Takes the plan the scene now draws, or null for none, and whether its layer is shown. Another
  /// plan opens on After, at its first change. The same plan read again keeps its place.
  public void show(PlanLayer.@Nullable State next, boolean layerShown) {
    if (next == plan && layerShown == visible) return;
    boolean another = next == null || plan == null || !next.plan().equals(plan.plan());
    if (another && subject == Subject.PLAN) {
      side = subject.opensOn;
      at = -1;
      flipKey.stop();
    }
    boolean redrawn = next != plan;
    plan = next;
    visible = layerShown;
    at = Math.min(at, groups().size() - 1);
    refresh();
    if (redrawn) drawnChanged.run();
    if (plan == null) return;
    var go = pending;
    pending = null;
    if (go != null) go.run();
  }

  /// The 3D view came forward, or another took its place.
  void sceneShown(boolean shown) {
    if (sceneShown == shown) return;
    sceneShown = shown;
    refresh();
  }

  private void refresh() {
    bar.refresh();
    divider.setVisible(barShown() && side == Side.SPLIT);
    changed.run();
  }

  /// Why the commands that choose a side can't run, or null when they can. A review has both sides
  /// from the start, since the places of its shapes do not wait for cells.
  public @Nullable String unavailable() {
    if (subject == Subject.REVIEW) return null;
    if (plan == null || plan.extent() == null) return NO_PLAN;
    return visible ? null : HIDDEN;
  }

  /// Why there is no change to go to, or null when there is.
  public @Nullable String stepUnavailable() {
    var why = unavailable();
    return why != null || !groups().isEmpty() ? why : NO_CHANGES;
  }

  boolean barShown() {
    return sceneShown && unavailable() == null;
  }

  public Side side() {
    return side;
  }

  public void choose(Side next) {
    if (next == side) return;
    side = next;
    refresh();
  }

  /// Shows the other side. Run from a key that is then held, it goes back when the key is let go.
  public void flip() {
    flip(EventQueue.getCurrentEvent());
  }

  void flip(AWTEvent cause) {
    if (flipKey.isDown(cause)) return;
    var was = side;
    choose(side.other());
    flipKey.follow(cause, () -> choose(was));
  }

  /// The share of the view's width, from the left, that Before has in a split.
  double split() {
    return split;
  }

  /// Moves the divider, which stays in reach at both ends.
  void splitAt(double share) {
    double next = Math.clamp(share, MARGIN, 1 - MARGIN);
    if (next == split) return;
    split = next;
    refresh();
  }

  public boolean highlighted() {
    return highlighted;
  }

  public void toggleHighlight() {
    highlighted = !highlighted;
    refresh();
  }

  ComparisonLook look() {
    return new ComparisonLook(
        switch (side) {
          case BEFORE -> 1;
          case AFTER -> 0;
          case SPLIT -> split;
        },
        highlighted);
  }

  /// Whether the groups are of only the first of the plan's changed cells.
  boolean cutOff() {
    return plan != null && plan.truncated();
  }

  /// @param drawn run when another reading of a plan is drawn, or none is
  /// @param unreached takes why there was no going to the element that was asked for
  public void onDrawn(Runnable drawn, Consumer<String> unreached) {
    this.drawnChanged = drawn;
    this.unreached = unreached;
  }

  /// Why there is no going to what the plan changes of `element`: its cells lie past the ones that
  /// are drawn. Null when there is, or when the plan's cells are not read yet.
  public @Nullable String elementUnavailable(@Nullable String element) {
    if (plan == null || !plan.truncated() || plan.changes().has(element)) return null;
    return String.format(
        Locale.ROOT,
        "3D draws only the first %,d changed cells, and none of this element’s are among them.",
        plan.added() + plan.replaced() + plan.removed());
  }

  List<PlanChangeIndex.Group> groups() {
    return plan == null ? List.of() : plan.changes().groups();
  }

  /// The position of the group last gone to, from 0, or -1 before the first.
  int at() {
    return at;
  }

  /// Goes to the next group of changes, or the first after the last.
  public void next() {
    go(at + 1);
  }

  /// Goes to the previous group of changes, or the last before the first.
  public void previous() {
    go(at < 0 ? groups().size() - 1 : at - 1);
  }

  /// Goes to everything the plan changes, once it is drawn.
  public void goToAll() {
    whenDrawn(() -> {
      // whenDrawn runs this only with a plan on show.
      var extent = Objects.requireNonNull(plan).extent();
      if (extent != null) goTo.accept(extent);
    });
  }

  /// Goes to what the plan changes of one element, or of none for null, once it is drawn. Next
  /// change goes on from there.
  public void goToElement(@Nullable String element) {
    whenDrawn(() -> {
      var boxes = new ArrayList<SliceSource.Extent>();
      var groups = groups();
      for (int i = 0; i < groups.size(); i++) {
        if (!Objects.equals(groups.get(i).element(), element)) continue;
        if (boxes.isEmpty()) at = i;
        boxes.add(groups.get(i).extent());
      }
      if (boxes.isEmpty()) {
        var why = elementUnavailable(element);
        if (why != null) unreached.accept(why);
        return;
      }
      bar.refresh();
      goTo.accept(PlanChangeIndex.around(boxes));
    });
  }

  private void whenDrawn(Runnable go) {
    if (plan == null) pending = go;
    else go.run();
  }

  private void go(int group) {
    var groups = groups();
    if (groups.isEmpty()) return;
    at = Math.floorMod(group, groups.size());
    bar.refresh();
    goTo.accept(groups.get(at).extent());
  }

  /// The search for what a ray reaches first among the blocks the plan's side draws and the world
  /// around them, or empty when no plan is drawn.
  ///
  /// @param across how far across the view the ray starts, as a share of its width from the left
  /// @param dimmed the distances along the ray at which see-through dims the world, so that a
  ///   changed cell behind it is read
  Optional<View3dPane.PointerPick> pick(
      Ray ray,
      double across,
      @Nullable CutRegion cut,
      List<TileMesh> world,
      DoublePredicate dimmed) {
    if (plan == null || unavailable() != null) return Optional.empty();
    var changes = plan.changes();
    boolean before = across < look().split();
    // The world draws its own blocks in Before unless the plan was made from another snapshot.
    boolean worldOnly = before && plan.worldIsBefore();
    return Optional.of(cancelled -> {
      var ground = WorldCellPick.pick(ray, cut, world, cancelled);
      var solid =
          Optional.ofNullable(ground)
              .flatMap(WorldCellPick.Hit::named)
              .map(hit -> onWorld(hit, changes));
      if (!worldOnly && !cancelled.getAsBoolean()) {
        var hit = changes.first(ray, change -> isDrawn(change, before, cut));
        if (hit != null && (ground == null || hit.distance() <= ground.distance()))
          return Optional.of(pointed(hit.change()));
        // The branch above took a hit with no ground.
        if (hit != null
            && WorldCellPick.showsThrough(
                ray, cut, world, Objects.requireNonNull(ground), hit.distance(), dimmed, cancelled))
          return Optional.of(pointed(hit.change()).shownThrough(solid));
      }
      return solid;
    });
  }

  private static boolean isDrawn(Change change, boolean before, @Nullable CutRegion cut) {
    if (cut != null && cut.hidesCell(change.x(), change.y(), change.z())) return false;
    return !before || change.kind() != Kind.ADDED;
  }

  private static View3dPane.Pointed onWorld(WorldCellPick.Hit hit, PlanChangeIndex changes) {
    // Hit.named keeps only a hit with a cell.
    var cell = Objects.requireNonNull(hit.cell());
    var change = hit.exact() ? changes.at(cell.x(), cell.y(), cell.z()) : null;
    return change == null ? new View3dPane.Pointed(cell, null, hit.exact()) : pointed(change);
  }

  private static View3dPane.Pointed pointed(Change change) {
    var cell = new Point(change.x(), change.y(), change.z());
    return new View3dPane.Pointed(cell, change.element(), true, cell, PlanChangeText.of(change));
  }

  void close() {
    flipKey.stop();
  }
}
