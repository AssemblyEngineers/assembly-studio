package org.assemblyengine.studio.view3d;

import java.awt.AWTEvent;
import java.awt.EventQueue;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;
import org.assemblyengine.studio.serve.Point;

/// How the 3D view looks at the open plan: which side of it shows, whether the rest of the world is
/// faded, and which group of changes the builder last went to.
///
/// Changing the side never moves the camera, so the two sides can be compared by eye. Only going to
/// a change moves it. Everything here runs on the event thread, but for the picks it returns.
public final class PlanChangesView {
  /// A side of the plan: the world without it, or with it.
  public enum Side {
    BEFORE,
    AFTER;

    private Side other() {
      return this == BEFORE ? AFTER : BEFORE;
    }
  }

  private static final String NO_PLAN =
      "Open a plan that changes blocks to compare before and after.";
  private static final String HIDDEN = "Show plan changes to compare before and after.";

  private final Runnable changed;
  private final Consumer<SliceSource.Extent> goTo;
  private final PlanChangesBar bar = new PlanChangesBar(this);
  private final HeldKey flipKey = new HeldKey();
  private PlanLayer.State plan;
  private boolean visible;
  private boolean sceneShown = true;
  private Side side = Side.AFTER;
  private boolean faded = true;
  // The group last gone to, or -1 before the first.
  private int at = -1;

  /// @param changed draws the view again
  /// @param goTo moves the camera to a box of cells
  PlanChangesView(Runnable changed, Consumer<SliceSource.Extent> goTo) {
    this.changed = changed;
    this.goTo = goTo;
  }

  PlanChangesBar bar() {
    return bar;
  }

  /// Takes the plan the scene now draws, or null for none, and whether its layer is shown. Another
  /// plan opens on After, at its first change. The same plan read again keeps its place.
  public void show(PlanLayer.State next, boolean layerShown) {
    if (next == plan && layerShown == visible) return;
    if (next == null || plan == null || !next.plan().equals(plan.plan())) {
      side = Side.AFTER;
      at = -1;
      flipKey.stop();
    }
    plan = next;
    visible = layerShown;
    at = Math.min(at, groups().size() - 1);
    refresh();
  }

  /// The 3D view came forward, or another took its place.
  void sceneShown(boolean shown) {
    if (sceneShown == shown) return;
    sceneShown = shown;
    refresh();
  }

  private void refresh() {
    bar.refresh();
    changed.run();
  }

  /// Why the plan's commands can't run, or null when they can.
  public String unavailable() {
    if (plan == null || plan.extent() == null) return NO_PLAN;
    return visible ? null : HIDDEN;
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

  public boolean faded() {
    return faded;
  }

  public void toggleFaded() {
    faded = !faded;
    refresh();
  }

  ComparisonLook look() {
    return new ComparisonLook(side == Side.BEFORE ? 1 : 0, faded);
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

  private void go(int group) {
    var groups = groups();
    if (groups.isEmpty()) return;
    at = Math.floorMod(group, groups.size());
    bar.refresh();
    goTo.accept(groups.get(at).extent());
  }

  /// The search for what a ray reaches first among the blocks the plan's side draws and the world
  /// around them, or empty when no plan is drawn.
  Optional<View3dPane.PointerPick> pick(Ray ray, CutRegion cut, List<TileMesh> world) {
    if (unavailable() != null) return Optional.empty();
    var changes = plan.changes();
    boolean before = side == Side.BEFORE;
    // The world draws its own blocks in Before unless the plan was made from another snapshot.
    boolean worldOnly = before && plan.worldIsBefore();
    return Optional.of(cancelled -> {
      var ground = WorldCellPick.pick(ray, cut, world, cancelled);
      if (!worldOnly && !cancelled.getAsBoolean()) {
        var hit = changes.first(ray, change -> isDrawn(change, before, cut));
        if (hit != null && (ground == null || hit.distance() <= ground.distance()))
          return Optional.of(pointed(hit.change()));
      }
      return Optional.ofNullable(ground)
          .flatMap(WorldCellPick.Hit::named)
          .map(hit -> onWorld(hit, changes));
    });
  }

  private static boolean isDrawn(Change change, boolean before, CutRegion cut) {
    if (cut != null && cut.hidesCell(change.x(), change.y(), change.z())) return false;
    return !before || change.kind() != Kind.ADDED;
  }

  private static View3dPane.Pointed onWorld(WorldCellPick.Hit hit, PlanChangeIndex changes) {
    var cell = hit.cell();
    var change = hit.exact() ? changes.at(cell.x(), cell.y(), cell.z()) : null;
    return change == null ? new View3dPane.Pointed(cell, null, hit.exact()) : pointed(change);
  }

  private static View3dPane.Pointed pointed(Change change) {
    return new View3dPane.Pointed(
        new Point(change.x(), change.y(), change.z()),
        change.element(),
        true,
        PlanChangeText.of(change));
  }

  void close() {
    flipKey.stop();
  }
}
