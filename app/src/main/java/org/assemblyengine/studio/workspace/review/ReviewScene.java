package org.assemblyengine.studio.workspace.review;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.ReviewLayer;
import org.assemblyengine.studio.view3d.ReviewMarks;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.preview.SceneMarks;
import org.jspecify.annotations.Nullable;

/// The review layer of the 3D view, joined to the rest of the workspace: the cells that changed, or
/// the design as it was or is, a click on those cells, and the camera going to a change.
///
/// The change view draws the cells that were added, removed or changed over the design as it is
/// now. The before and after views draw the design cells of the checkpoint and of today with the
/// design layer's colors, and hide the design tiles of today, so the two can be compared with the
/// same look.
///
/// Everything runs on the event thread. The boxes are built on the layer's own thread, and a view
/// chosen after another supersedes it.
public final class ReviewScene {
  enum CellNotice {
    IN_REVIEW,
    SHARED,
    UNSAVED
  }

  private static final String UNSAVED_COMPARISON = "unsaved-comparison";
  private static final PreviewProgress UNSAVED_PREVIEW =
      new PreviewProgress("Unsaved edits. Review shows saved files.", 0, 0, null, null, null);

  // The camera looks at a change from this many times its longer side, and never from nearer than
  // this many blocks.
  private static final double FRAMING_SPAN = 1.6;
  private static final double MIN_FRAMING_BLOCKS = 16;

  private final View3dPane pane;
  private final LayeredScene layers;
  private final ReviewLayer layer;
  private final SceneMarks marks;
  private Predicate<ChangeTree.Target> picked = target -> true;
  private @Nullable DesignChanges design;
  private List<ReviewLayer.Box> changeBoxes = List.of();
  private List<AddressChanges.Change> comparedAddresses = List.of();
  private ReviewMarks comparisonMarks = ReviewMarks.NONE;
  private boolean cellsPending;
  private boolean showingUnsavedNotice;
  private @Nullable ReviewView view;
  private boolean closed;

  public ReviewScene(View3dPane pane, LayeredScene layers, SceneMarks marks) {
    this.pane = pane;
    this.layers = layers;
    this.layer = layers.review();
    this.marks = marks;
    pane.onPickClaim(this::claim, layer::isBuilding);
  }

  /// Chooses how a click on drawn cells selects a row of the change list.
  void onPick(Predicate<ChangeTree.Target> selector) {
    picked = selector;
  }

  void compare(
      @Nullable Review review,
      List<AddressChanges.Change> changes,
      AddressChanges.@Nullable Change selected) {
    if (review != null && !comparedAddresses.equals(changes)) {
      comparedAddresses = changes;
      comparisonMarks = marks(changes);
    }
    pane.compareReview(review, changeBoxes, comparisonMarks, selected, cellsPending);
  }

  void prepareComparison(Review review, boolean cellsPending) {
    this.cellsPending = cellsPending;
    changeBoxes = cellsPending ? List.of() : boxes(review.design().orElse(null));
  }

  static ReviewMarks marks(List<AddressChanges.Change> changes) {
    var before = new ArrayList<Span>();
    var after = new ArrayList<Span>();
    for (var change : changes) {
      change.before().ifPresent(before::add);
      change.after().ifPresent(after::add);
    }
    return new ReviewMarks(before, after);
  }

  /// Moves the view to the places a change marks, before and after.
  void lookAt(AddressChanges.Change change) {
    if (closed) return;
    var spans = new ArrayList<org.assemblyengine.studio.serve.Span>();
    change.before().ifPresent(spans::add);
    change.after().ifPresent(spans::add);
    if (spans.isEmpty()) return;
    double[] low = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
    double[] high = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
    for (var span : spans) {
      low[0] = Math.min(low[0], span.min().x());
      low[1] = Math.min(low[1], span.min().y());
      low[2] = Math.min(low[2], span.min().z());
      high[0] = Math.max(high[0], span.max().x());
      high[1] = Math.max(high[1], span.max().y());
      high[2] = Math.max(high[2], span.max().z());
    }
    pane.frameReview(low, high);
  }

  /// Draws what the review shows for `view`: the changed cells, or the design cells of the
  /// checkpoint or of today. The preview supplies the cell reason when Review does not own it.
  void show(ReviewView next, Review review, CellNotice notice) {
    if (closed) return;
    if (review.after().isEmpty() && (view == ReviewView.AFTER || !changeBoxes.isEmpty()))
      pane.pickNote(null);
    view = next;
    design = review.design().orElse(null);
    changeBoxes = boxes(design);
    switch (next) {
      case CHANGES -> {
        layers.hideDesign(review.after().isEmpty());
        if (design == null) layer.clear();
        else layer.showChanges(changeBoxes);
      }
      case BEFORE -> {
        layers.hideDesign(true);
        review.before().ifPresentOrElse(file -> layer.showCells(file.runs()), layer::clear);
      }
      case AFTER -> {
        layers.hideDesign(true);
        review.after().ifPresentOrElse(file -> layer.showCells(file.runs()), layer::clear);
      }
    }
    marks.reviewNote(readout(next, review, notice != CellNotice.SHARED));
  }

  /// Use a standing notice when Review is hidden. The preview footer can wrap it independently of
  /// the coordinates, layer counts and editing guidance.
  void showUnsavedNotice(boolean shown) {
    if (showingUnsavedNotice == shown) return;
    showingUnsavedNotice = shown;
    pane.showPreviewProblem(UNSAVED_COMPARISON, shown ? UNSAVED_PREVIEW : null);
  }

  /// Draws nothing and shows the design tiles again, as when no proposal is under review.
  void clear() {
    design = null;
    changeBoxes = List.of();
    comparedAddresses = List.of();
    comparisonMarks = ReviewMarks.NONE;
    cellsPending = false;
    view = null;
    layer.clear();
    layers.hideDesign(false);
    showUnsavedNotice(false);
    if (!closed) marks.reviewNote(null);
  }

  private @Nullable String readout(ReviewView next, Review review, boolean reasonInReview) {
    return switch (next) {
      case CHANGES -> {
        if (reasonInReview
            && (design == null || design.outcome() != DesignChanges.Outcome.COMPARED)) yield null;
        if (design == null)
          yield review.designNote().isBlank()
              ? "Review: the cells that changed are not known."
              : review.designNote();
        long added = 0;
        long removed = 0;
        long changed = 0;
        for (var element : design.elements()) {
          added += element.cellsAdded();
          removed += element.cellsRemoved();
          changed += element.cellsChanged();
        }
        yield "Review: "
            + added
            + " cells added, "
            + removed
            + " removed, "
            + changed
            + " changed.";
      }
      case BEFORE ->
          review.before().isPresent()
              ? "Review: the cells as the checkpoint has them."
              : "Review: the checkpoint kept no cells.";
      case AFTER -> {
        if (review.after().isEmpty())
          yield reasonInReview ? null : "Review: today’s cells are not known.";
        if (!reasonInReview && !review.designNote().isBlank()) yield review.designNote();
        yield "Review: the cells as they are now.";
      }
    };
  }

  static List<ReviewLayer.Box> boxes(@Nullable DesignChanges changes) {
    if (changes == null) return List.of();
    var all = new ArrayList<ReviewLayer.Box>();
    for (var element : changes.elements()) {
      for (int i = 0; i < element.cells().size(); i++) {
        var cells = element.cells().get(i);
        all.add(
            new ReviewLayer.Box(
                element.name(),
                i,
                switch (cells.kind()) {
                  case ADDED -> ReviewLayer.Kind.ADDED;
                  case REMOVED -> ReviewLayer.Kind.REMOVED;
                  case CHANGED -> ReviewLayer.Kind.CHANGED;
                },
                Math.toIntExact(cells.x()),
                Math.toIntExact(cells.y()),
                Math.toIntExact(cells.z()),
                cells.length(),
                cells.depth()));
      }
    }
    return List.copyOf(all);
  }

  /// Moves the camera to the cells of a row of the change list. A row of an element looks at all of
  /// its changed cells; a row of cells looks at them.
  ///
  /// @return whether the camera moved, which it does not for an element with no changed cells here
  boolean lookAt(ChangeTree.Target target) {
    if (closed) return false;
    int minX = Integer.MAX_VALUE;
    int minY = Integer.MAX_VALUE;
    int minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE;
    int maxY = Integer.MIN_VALUE;
    int maxZ = Integer.MIN_VALUE;
    boolean any = false;
    for (var box : changeBoxes) {
      if (!Objects.equals(box.element(), target.element())) continue;
      if (target instanceof ChangeTree.Target.OfCells cells && !sameBox(box, cells)) continue;
      any = true;
      minX = Math.min(minX, box.x());
      minY = Math.min(minY, box.y());
      minZ = Math.min(minZ, box.z());
      maxX = Math.max(maxX, box.x() + box.length());
      maxY = Math.max(maxY, box.y() + 1);
      maxZ = Math.max(maxZ, box.z() + box.depth());
    }
    if (!any) return false;
    var base = pane.framingCamera();
    pane.goToPlace(
        new Camera(
            (minX + maxX) / 2.0,
            (minY + maxY) / 2.0,
            (minZ + maxZ) / 2.0,
            base.yaw(),
            base.pitch(),
            Math.max(MIN_FRAMING_BLOCKS, FRAMING_SPAN * Math.max(maxX - minX, maxZ - minZ))));
    return true;
  }

  private static boolean sameBox(ReviewLayer.Box box, ChangeTree.Target.OfCells row) {
    var cells = row.cells();
    return box.x() == cells.x()
        && box.y() == cells.y()
        && box.z() == cells.z()
        && box.length() == cells.length()
        && box.depth() == cells.depth();
  }

  /// Takes a click on drawn cells, selecting their row. A click elsewhere is left to the layers
  /// below.
  private boolean claim(Ray ray) {
    if (closed) return false;
    var hit = layer.pick(ray, pane.cutRegion());
    if (hit.isEmpty()) return false;
    var box = hit.get();
    // Review draws only boxes that belong to an element.
    ChangeTree.Target target =
        new ChangeTree.Target.OfElement(Objects.requireNonNull(box.element()));
    if (box.index() >= 0 && design != null) {
      for (var element : design.elements()) {
        if (element.name().equals(box.element()) && box.index() < element.cells().size()) {
          target = new ChangeTree.Target.OfCells(element.name(), element.cells().get(box.index()));
          break;
        }
      }
    }
    if (!picked.test(target)) return false;
    pane.pickNote(describe(box));
    return true;
  }

  static String describe(ReviewLayer.Box box) {
    var place = box.x() + ", " + box.y() + ", " + box.z();
    if (box.kind() == null) return "Selected " + box.element() + " at " + place + ".";
    var word =
        switch (box.kind()) {
          case ADDED -> "added";
          case REMOVED -> "removed";
          case CHANGED -> "changed";
        };
    return "Selected " + box.element() + ": cells " + word + " at " + place + ".";
  }

  /// The view now drawn, or null when none is.
  @Nullable ReviewView view() {
    return view;
  }

  /// Ends the layer's work with the workspace.
  void close() {
    showUnsavedNotice(false);
    closed = true;
  }
}
