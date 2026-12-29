package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.AddressChanges.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.jspecify.annotations.Nullable;

/// A review in the 3D view: one view of the checkpoint and the proposed files (see [ReviewCanvas]),
/// what there is to say about the cells of either above it, and a key with the counts below.
///
/// It draws the loaded world and never the current editor's design meshes.
final class ReviewComparison extends StudioPanel implements AutoCloseable {
  // Blocks of ground the view shows around the marked shapes.
  private static final int SURROUND = 6;

  private static JLabel key(String word, boolean was) {
    var label = Ui.small(word, "text-secondary");
    label.setIcon(new LineIcon(was));
    label.setIconTextGap(StudioTheme.px("space-4"));
    label.setName(was ? "reviewKeyBefore" : "reviewKeyAfter");
    var meaning = was ? "Dashed outline: where the shape was" : "Solid outline: where the shape is";
    label.setToolTipText(meaning);
    label.getAccessibleContext().setAccessibleDescription(meaning);
    label.setVisible(false);
    return label;
  }

  /// A short line in the stroke of a mark, which is what the key shows next to its word.
  private record LineIcon(boolean was) implements Icon {
    @Override
    public int getIconWidth() {
      return StudioTheme.px("space-24");
    }

    @Override
    public int getIconHeight() {
      return StudioTheme.px("space-12");
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
      var g2 = (Graphics2D) g.create();
      try {
        g2.setColor(StudioTheme.color("accent"));
        g2.setStroke(ReviewCanvas.markStroke(was));
        g2.drawLine(x, y + getIconHeight() / 2, x + getIconWidth(), y + getIconHeight() / 2);
      } finally {
        g2.dispose();
      }
    }
  }

  private final ReviewCanvas canvas;
  private final ReviewSideNote before = new ReviewSideNote("Before · checkpoint", "reviewBefore");
  private final ReviewSideNote after = new ReviewSideNote("After · proposed files", "reviewAfter");
  private final Prose graphicsNotice =
      Prose.small("3D view unavailable. Leave Review and return to try again.", "warning-text");
  private final JLabel removed = Ui.small("", "danger-text"),
      added = Ui.small("", "success-text"),
      changed = Ui.small("", "warning-text"),
      unknown = Ui.small("", "text-secondary"),
      pointed = Ui.small("", "text-primary");
  private @Nullable Review review;
  private @Nullable Change selectedAddress;
  private boolean cellsPending;
  private List<ReviewLayer.Box> boxes = List.of();
  private ReviewMarks marks = ReviewMarks.NONE;
  // Where the changed shapes were and are, as outlines the key names: dashed before, solid after.
  private final JLabel beforeKey = key("Before", true), afterKey = key("After", false);
  // Reads today's cells again after they could not be read; hidden until then.
  private final JButton retry = Buttons.quiet("Retry", Buttons.Height.COMPACT);
  private @Nullable Runnable retryRead;

  ReviewComparison(SceneSource world, Camera camera) {
    super(new BorderLayout());
    canvas = new ReviewCanvas(world, camera, this::graphicsFailed, this::showPointed);
    graphicsNotice.setName("reviewGraphicsNotice");
    graphicsNotice.setBorder(Ui.pad(0, StudioTheme.px("space-12"), StudioTheme.px("space-8"), 0));
    graphicsNotice.setVisible(false);
    unknown.setName("reviewCellResult");
    pointed.setName("reviewPointed");
    pointed.setVisible(false);
    retry.setName("reviewCellsRetry");
    retry.putClientProperty("studio.actionId", "proposal.refresh");
    retry.getAccessibleContext().setAccessibleDescription(Review.CELLS_UNREAD);
    retry.setVisible(false);
    FocusReturn.install(retry);
    retry.addActionListener(event -> {
      if (retryRead != null) retryRead.run();
    });
    add(
        Ui.stack(0, Ui.toolHeader("Before and after"), graphicsNotice, before, after),
        BorderLayout.NORTH);
    add(canvas);
    // The key wraps to a second line before it cuts a word off in a narrow pane.
    add(
        PaneContent.bar(
            new WrapRow(
                StudioTheme.px("space-8"),
                beforeKey,
                afterKey,
                removed,
                added,
                changed,
                unknown,
                retry,
                pointed)),
        BorderLayout.SOUTH);
  }

  private void graphicsFailed(Throwable cause) {
    graphicsNotice.setToolTipText(cause.toString());
    graphicsNotice.setVisible(true);
    revalidate();
  }

  private void showPointed(@Nullable String change) {
    pointed.setText(change == null ? "" : change);
    pointed.setVisible(change != null);
  }

  /// Which side of the review shows and the steps through its changes.
  PlanChangesView changes() {
    return canvas.changes();
  }

  /// What Retry does when cells could not be read: read them again.
  void onRetry(Runnable read) {
    retryRead = read;
  }

  void showReview(
      Review next,
      List<ReviewLayer.Box> changes,
      ReviewMarks drawn,
      @Nullable Change selected,
      boolean pending) {
    boolean framingChanged = review == null || !boxes.equals(changes) || !marks.equals(drawn);
    if (!Objects.equals(selectedAddress, selected)) {
      selectedAddress = selected;
      canvas.selectAddress(selected);
    }
    if (!framingChanged && sameCellComparison(next, pending)) return;
    review = next;
    boxes = changes;
    marks = drawn;
    cellsPending = pending;
    // Until something is framed, the cells of today stand in for changes that cannot be measured
    // yet, so the view never stays on a place that holds none of the design.
    if (framingChanged || !canvas.isFramed()) frameChanges(changes, drawn, next.after());
    // A caution about the cells never hides them, it is said above the view. The marks draw whether
    // or not the cells are known: where a shape was and is does not wait for the engine.
    canvas.cells().show(runs(next.before()), runs(next.after()), changes);
    var again = next.beforeAgain();
    noteCheckpointCells(next, again);
    boolean unread = noteProposedCells(next, pending);
    retry.setVisible((unread || again.map(Review.Again::retry).orElse(false)) && retryRead != null);
    showOutlines(drawn);
    showCellCounts(next, pending);
  }

  private static List<DesignCellsFile.Run> runs(Optional<DesignCellsFile> cells) {
    return cells.map(DesignCellsFile::runs).orElse(List.of());
  }

  private boolean sameCellComparison(Review next, boolean pending) {
    // The framing is only unchanged when an earlier review set it.
    var last = Objects.requireNonNull(review);
    return last.before().equals(next.before())
        && last.after().equals(next.after())
        && review.design().equals(next.design())
        && review.designNote().equals(next.designNote())
        && review.beforeUnread().equals(next.beforeUnread())
        && review.afterUnread().equals(next.afterUnread())
        && review.beforeReadAgain() == next.beforeReadAgain()
        && review.beforeAgain().equals(next.beforeAgain())
        && cellsPending == pending;
  }

  private void noteCheckpointCells(Review next, Optional<Review.Again> again) {
    // A checkpoint keeps the cells read when it was saved. When none could be read then, they are
    // read again from its files once the inputs allow, and Before then says how that read stands
    // rather than why the checkpoint kept none, which is no longer the whole story.
    // Why cells are missing is said with the sentence that they are, and the exact answer behind
    // it is under Details, as other problems give it.
    before.show(
        next.before().isPresent(),
        again
            .map(Review.Again::says)
            .orElseGet(() ->
                withReason(
                    "Studio couldn’t read the cells when this checkpoint was saved.",
                    next.beforeUnread())),
        next.beforeReadAgain()
            ? "Read from the checkpoint’s files with the world snapshot and block list chosen now."
            : "",
        again.isPresent()
            ? again.map(a -> new Review.Unread(a.says(), a.detail()))
            : next.beforeUnread());
  }

  private boolean noteProposedCells(Review next, boolean pending) {
    boolean unread =
        !pending && next.after().isEmpty() && Review.CELLS_UNREAD.equals(next.designNote());
    after.show(
        next.after().isPresent(),
        pending
            ? "Cells pending a solve."
            : next.designNote().isBlank()
                ? "No proposed cells are available."
                : unread ? withReason(next.designNote(), next.afterUnread()) : next.designNote(),
        pending ? "Some cells are from the last solve." : next.designNote(),
        unread ? next.afterUnread() : Optional.empty());
    return unread;
  }

  private void showOutlines(ReviewMarks drawn) {
    canvas.outline(drawn);
    beforeKey.setVisible(!drawn.before().isEmpty());
    afterKey.setVisible(!drawn.after().isEmpty());
  }

  private void showCellCounts(Review next, boolean pending) {
    var design =
        pending || !next.designNote().isBlank()
            ? Optional.<DesignChanges>empty()
            : next.design().filter(d -> d.outcome() == DesignChanges.Outcome.COMPARED);
    var counts = design.map(CellCounts::of).orElse(CellCounts.ZERO);
    removed.setText(counts.removed() == 0 ? "" : "−" + counts.removed() + " removed");
    added.setText(counts.added() == 0 ? "" : "+" + counts.added() + " added");
    changed.setText(counts.changed() == 0 ? "" : counts.changed() + " changed");
    unknown.setText(
        pending
            ? "Cells pending a solve"
            : design.isEmpty()
                ? "Cell counts are not known yet"
                : counts.equals(CellCounts.ZERO) ? "No cell changes" : "");
    // A count with nothing to say takes no place in the key.
    for (var count : List.of(removed, added, changed, unknown))
      count.setVisible(!count.getText().isEmpty());
  }

  private record CellCounts(long added, long removed, long changed) {
    private static final CellCounts ZERO = new CellCounts(0, 0, 0);

    static CellCounts of(DesignChanges design) {
      long added = 0, removed = 0, changed = 0;
      for (var element : design.elements()) {
        added += element.cellsAdded();
        removed += element.cellsRemoved();
        changed += element.cellsChanged();
      }
      return new CellCounts(added, removed, changed);
    }
  }

  /// The sentence that cells are missing, with why when that is known.
  private static String withReason(String missing, Optional<Review.Unread> unread) {
    return unread.map(u -> missing + " " + u.reason()).orElse(missing);
  }

  private void frameChanges(
      List<ReviewLayer.Box> changes, ReviewMarks drawn, Optional<DesignCellsFile> today) {
    var runs = runs(today);
    if (drawn.isEmpty() && changes.isEmpty() && runs.isEmpty()) return;
    double[] low = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY},
        high = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
    if (!drawn.isEmpty()) {
      include(low, high, drawn.before());
      include(low, high, drawn.after());
      // Room around the marked shapes so the ground and cells next to them show.
      low[0] -= SURROUND;
      low[2] -= SURROUND;
      high[0] += SURROUND;
      high[2] += SURROUND;
    } else if (changes.isEmpty()) {
      for (var run : runs) {
        include(low, high, run.x(), run.y(), run.z());
        include(low, high, run.lastX(), run.y(), run.z());
      }
    } else {
      for (var box : changes) {
        include(low, high, box.x(), box.y(), box.z());
        include(
            low,
            high,
            (long) box.x() + box.length() - 1,
            box.y(),
            (long) box.z() + box.depth() - 1);
      }
    }
    frameBox(low, high);
  }

  /// Frames an element that has no place today, as one the change removed: where its cells were, or
  /// else where the selected address was and is.
  ///
  /// @return whether anything was framed
  boolean frameElement(String element) {
    double[] low = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY},
        high = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
    for (var box : boxes)
      if (box.element() != null && box.element().equals(element)) {
        include(low, high, box.x(), box.y(), box.z());
        include(
            low,
            high,
            (long) box.x() + box.length() - 1,
            box.y(),
            (long) box.z() + box.depth() - 1);
      }
    if (low[0] == Double.POSITIVE_INFINITY
        && selectedAddress != null
        && selectedAddress.element().equals(element)) {
      var spans = new ArrayList<Span>(2);
      selectedAddress.before().ifPresent(spans::add);
      selectedAddress.after().ifPresent(spans::add);
      include(low, high, spans);
    }
    if (low[0] == Double.POSITIVE_INFINITY) return false;
    frameBox(low, high);
    return true;
  }

  private void frameBox(double[] low, double[] high) {
    canvas.frame(
        new SliceSource.Extent(
            (int) Math.floor(low[0]),
            (int) Math.floor(low[1]),
            (int) Math.floor(low[2]),
            (int) Math.ceil(high[0]),
            (int) Math.ceil(high[1]),
            (int) Math.ceil(high[2])));
  }

  private static void include(double[] low, double[] high, List<Span> spans) {
    for (var span : spans) {
      var min = span.min();
      var max = span.max();
      include(low, high, min.x(), min.y(), min.z());
      include(low, high, max.x(), max.y(), max.z());
    }
  }

  private static void include(double[] low, double[] high, double x, double y, double z) {
    low[0] = Math.min(low[0], x);
    low[1] = Math.min(low[1], y);
    low[2] = Math.min(low[2], z);
    high[0] = Math.max(high[0], x);
    high[1] = Math.max(high[1], y);
    high[2] = Math.max(high[2], z);
  }

  /// One side's outlines painted alone on black, for tests.
  BufferedImage outlinesForTest(boolean was, int width, int height) {
    return canvas.outlinesForTest(was, width, height);
  }

  /// Moves the view to the cells from `low` to `high` inclusive.
  void frame(double[] low, double[] high) {
    frameBox(low, high);
  }

  Camera camera() {
    return canvas.camera();
  }

  /// The boxes outlined on the side of the checkpoint, for tests.
  List<Span> beforeMarks() {
    return marks.before();
  }

  /// The boxes outlined on the side of the proposal, for tests.
  List<Span> afterMarks() {
    return marks.after();
  }

  /// What is said of the checkpoint's cells, for tests.
  String beforeSays() {
    return before.says();
  }

  /// The exact answer under the checkpoint's Details, for tests.
  String beforeDetails() {
    return before.detailsText();
  }

  /// What is said of the proposal's cells, for tests.
  String afterSays() {
    return after.says();
  }

  /// The exact answer under the proposal's Details, for tests.
  String afterDetails() {
    return after.detailsText();
  }

  /// The design cells drawn for the checkpoint, for tests.
  List<DesignCellsFile.Run> beforeCells() {
    return canvas.cells().before();
  }

  /// The design cells drawn for the proposal, for tests.
  List<DesignCellsFile.Run> afterCells() {
    return canvas.cells().after();
  }

  void worldChanged() {
    canvas.worldChanged();
  }

  boolean drawn() {
    return canvas.drawn();
  }

  @Override
  public void close() {
    canvas.close();
  }
}
