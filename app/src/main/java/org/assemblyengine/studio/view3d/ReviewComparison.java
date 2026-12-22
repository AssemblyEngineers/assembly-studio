package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.schematic.MacGestures;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.AddressChanges.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;

/// Both sides share the loaded world and camera, never the current editor's design meshes.
final class ReviewComparison extends StudioPanel implements AutoCloseable {
  // Blocks of ground the views show around the marked shapes.
  private static final int SURROUND = 6;

  /// The stroke of a mark of a shape: where it was is dashed, where it is is solid, so the two are
  /// told apart by their pattern whatever the viewer's color vision.
  static BasicStroke markStroke(boolean was) {
    int width = StudioTheme.px("stroke-selection");
    if (!was) return new BasicStroke(width);
    return new BasicStroke(
        width,
        BasicStroke.CAP_BUTT,
        BasicStroke.JOIN_MITER,
        10f,
        new float[] {StudioTheme.px("space-6"), StudioTheme.px("space-4")},
        0f);
  }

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
        g2.setStroke(markStroke(was));
        g2.drawLine(x, y + getIconHeight() / 2, x + getIconWidth(), y + getIconHeight() / 2);
      } finally {
        g2.dispose();
      }
    }
  }

  private final Side before, after;
  private final JLabel removed = Ui.small("", "danger-text"),
      added = Ui.small("", "success-text"),
      changed = Ui.small("", "warning-text"),
      unknown = Ui.small("", "text-secondary");
  private final SceneSource world;
  private Camera camera;
  private Review review;
  private Change selectedAddress;
  private boolean cellsPending;
  private List<ReviewLayer.Box> boxes = List.of();
  private ReviewMarks marks = ReviewMarks.NONE;
  // Where the changed shapes were and are, as outlines the key names: dashed before, solid after.
  private final JLabel beforeKey = key("Before", true), afterKey = key("After", false);
  // Reads today's cells again after they could not be read; hidden until then.
  private final JButton retry = Buttons.quiet("Retry", Buttons.Height.COMPACT);
  private Runnable retryRead;
  // The cells the shared camera frames, fitted to the room each side has once it is laid out.
  private double[] framedLow, framedHigh;
  private Dimension fittedTo;
  // Whether the reviewer has moved the camera since the last framing, which a resize keeps.
  private boolean cameraMoved;
  private volatile boolean closed;

  ReviewComparison(SceneSource world, Camera camera) {
    super(new BorderLayout());
    this.world = world;
    this.camera = camera;
    before = new Side("Before · checkpoint", true);
    after = new Side("After · proposed files", false);
    unknown.setName("reviewCellResult");
    retry.setName("reviewCellsRetry");
    retry.putClientProperty("studio.actionId", "proposal.refresh");
    retry.getAccessibleContext().setAccessibleDescription(Review.CELLS_UNREAD);
    retry.setVisible(false);
    FocusReturn.install(retry);
    retry.addActionListener(event -> {
      if (retryRead != null) retryRead.run();
    });
    add(Ui.toolHeader("Before and after"), BorderLayout.NORTH);
    var pair = new StudioPanel(new GridLayout(1, 2, StudioTheme.px("pane-gap"), 0));
    StudioTheme.bg(pair, "surface-base");
    pair.add(before);
    pair.add(after);
    // Both views answer the pointer as the 3D view does, and move the camera they share, so they
    // stay in step.
    var mouse = new CameraMouse(new SharedCamera());
    for (var side : List.of(before, after)) {
      side.addMouseListener(mouse);
      side.addMouseMotionListener(mouse);
      side.addMouseWheelListener(mouse);
      side.setFocusable(true);
      MacGestures.onMagnify(side, magnification -> moveCamera(camera.zoom(1 + magnification)));
    }
    add(pair);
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
                retry)),
        BorderLayout.SOUTH);
  }

  /// What Retry does when cells could not be read: read them again.
  void onRetry(Runnable read) {
    retryRead = read;
  }

  void showReview(
      Review next,
      List<ReviewLayer.Box> changes,
      ReviewMarks drawn,
      Change selected,
      boolean pending) {
    boolean framingChanged = review == null || !boxes.equals(changes) || !marks.equals(drawn);
    if (!Objects.equals(selectedAddress, selected)) {
      selectedAddress = selected;
      before.selectAddress(selected);
      after.selectAddress(selected);
    }
    if (!framingChanged && sameCellComparison(next, pending)) return;
    review = next;
    boxes = changes;
    marks = drawn;
    cellsPending = pending;
    // Until something is framed, the cells of today stand in for changes that cannot be measured
    // yet, so the views never stay on a place that holds none of the design.
    if (framingChanged || framedLow == null) frameChanges(changes, drawn, next.after());
    // The same layers on both sides: the world, the design cells and the marks. A caution about
    // the cells never hides them, it is said under the side's title.
    var beforeBoxes = changes.stream().filter(b -> b.kind() != ReviewLayer.Kind.ADDED).toList();
    var afterBoxes = changes.stream().filter(b -> b.kind() != ReviewLayer.Kind.REMOVED).toList();
    var again = next.beforeAgain();
    showCheckpointCells(next, beforeBoxes, again);
    boolean unread = showProposedCells(next, afterBoxes, pending);
    retry.setVisible((unread || again.map(Review.Again::retry).orElse(false)) && retryRead != null);
    showOutlines(drawn);
    showCellCounts(next, pending);
  }

  private boolean sameCellComparison(Review next, boolean pending) {
    return review.before().equals(next.before())
        && review.after().equals(next.after())
        && review.design().equals(next.design())
        && review.designNote().equals(next.designNote())
        && review.beforeUnread().equals(next.beforeUnread())
        && review.afterUnread().equals(next.afterUnread())
        && review.beforeReadAgain() == next.beforeReadAgain()
        && review.beforeAgain().equals(next.beforeAgain())
        && cellsPending == pending;
  }

  private void showCheckpointCells(
      Review next, List<ReviewLayer.Box> beforeBoxes, Optional<Review.Again> again) {
    // A checkpoint keeps the cells read when it was saved. When none could be read then, they are
    // read again from its files once the inputs allow, and Before then says how that read stands
    // rather than why the checkpoint kept none, which is no longer the whole story.
    // Why cells are missing is said with the sentence that they are, and the exact answer behind
    // it is under Details, as other problems give it.
    before.showCells(
        next.before(),
        beforeBoxes,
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

  private boolean showProposedCells(
      Review next, List<ReviewLayer.Box> afterBoxes, boolean pending) {
    boolean unread =
        !pending && next.after().isEmpty() && Review.CELLS_UNREAD.equals(next.designNote());
    after.showCells(
        next.after(),
        afterBoxes,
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
    before.outlines = drawn.before();
    after.outlines = drawn.after();
    beforeKey.setVisible(!before.outlines.isEmpty());
    afterKey.setVisible(!after.outlines.isEmpty());
    before.repaint();
    after.repaint();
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
    var runs = today.map(DesignCellsFile::runs).orElse(List.of());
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

  /// Moves the camera both views share, as the reviewer asked.
  void moveCamera(Camera next) {
    camera = next;
    cameraMoved = true;
    before.repaint();
    after.repaint();
  }

  /// What the pointer on either view does to the camera they share.
  private final class SharedCamera implements CameraMouse.Target {
    @Override
    public void pan(double dx, double dy) {
      double height = Math.max(1, before.getHeight());
      moveCamera(camera.pan(-dx / height, dy / height));
    }

    @Override
    public void orbit(double yaw, double pitch) {
      moveCamera(camera.orbit(yaw, pitch));
    }

    @Override
    public void zoom(double factor) {
      moveCamera(camera.zoom(factor));
    }

    @Override
    public void focus() {}

    @Override
    public void click(int x, int y) {}
  }

  private void frameBox(double[] low, double[] high) {
    cameraMoved = false;
    framedLow = low.clone();
    framedHigh = high.clone();
    fittedTo = null;
    camera = Camera.framing(low, high, camera.yaw(), camera.pitch());
  }

  /// Fits the framed cells to the room a side has. A sphere fit assumes the view is as wide as it
  /// is tall, so a narrow side cut off both ends of a wide shape. Kept centred and clear of the
  /// caption above it, which takes the same room at the bottom.
  private void fit(int width, int height, int top) {
    if (framedLow == null || cameraMoved || width <= 0 || height <= 2 * top) return;
    var room = new Dimension(width, height);
    if (room.equals(fittedTo)) return;
    fittedTo = room;
    var box =
        new SliceSource.Extent(
            (int) Math.floor(framedLow[0]),
            (int) Math.floor(framedLow[1]),
            (int) Math.floor(framedLow[2]),
            (int) Math.ceil(framedHigh[0]),
            (int) Math.ceil(framedHigh[1]),
            (int) Math.ceil(framedHigh[2]));
    camera = camera.frame(box, (double) width / height, (height - 2.0 * top) / height);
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

  /// One view's outlines painted alone on black, fitted to that size as the view paints, for tests.
  java.awt.image.BufferedImage outlinesForTest(boolean was, int width, int height) {
    var side = was ? before : after;
    side.setSize(width, height);
    fit(width, height, side.caption.getHeight());
    var image =
        new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      g.setColor(Color.BLACK);
      g.fillRect(0, 0, width, height);
      side.paintOutlines(g);
    } finally {
      g.dispose();
    }
    return image;
  }

  /// Moves both views to the cells from `low` to `high` inclusive.
  void frame(double[] low, double[] high) {
    frameBox(low, high);
    before.repaint();
    after.repaint();
  }

  /// The camera both views share, for tests.
  Camera camera() {
    return camera;
  }

  /// The boxes marked on the view of the checkpoint, for tests.
  List<Span> beforeMarks() {
    return marks.before();
  }

  /// The boxes marked on the view of the proposal, for tests.
  List<Span> afterMarks() {
    return marks.after();
  }

  /// The checkpoint's cell explanation, for tests.
  String beforeSays() {
    return before.explanation.isVisible() ? before.explanation.getText() : "";
  }

  /// The exact answer under the checkpoint's view's Details, for tests.
  String beforeDetails() {
    return before.detailsText();
  }

  /// The exact answer under the proposal's view's Details, for tests.
  String afterDetails() {
    return after.detailsText();
  }

  /// The proposal's cell explanation, for tests.
  String afterSays() {
    return after.explanation.isVisible() ? after.explanation.getText() : "";
  }

  /// Whether both sides have received the comparison, even when cells are missing.
  boolean bothAvailable() {
    return before.available && after.available;
  }

  /// The design cells drawn on the view of the checkpoint, for tests.
  List<DesignCellsFile.Run> beforeCells() {
    return before.cells.runs();
  }

  /// The design cells drawn on the view of the proposal, for tests.
  List<DesignCellsFile.Run> afterCells() {
    return after.cells.runs();
  }

  void worldChanged() {
    // Textures can arrive or change after the cells were drawn.
    before.cells.worldChanged();
    after.cells.worldChanged();
    before.wake();
    after.wake();
  }

  boolean drawn() {
    return before.drawn() && after.drawn();
  }

  /// Closes each side on the event thread so shutdown cannot interleave with presentation.
  @Override
  public void close() {
    closed = true;
    before.closeSide();
    after.closeSide();
  }

  final class Side extends StudioPanel implements SceneSource {
    final ComparedCells cells = new ComparedCells(world, this::wake);
    private final java.util.List<Runnable> listeners =
        new java.util.concurrent.CopyOnWriteArrayList<>();
    final Prose explanation = Prose.small("", "text-secondary");
    private final Prose graphicsNotice =
        Prose.small("3D view unavailable. Leave Review and return to try again.", "warning-text");
    // The exact answer behind missing cells, under Details; empty while there is none.
    final StudioPanel details = new StudioPanel(new BorderLayout());
    private Optional<Review.Unread> shownUnread = Optional.empty();
    private final JComponent caption;
    private final FrameMailbox frameMailbox =
        new FrameMailbox(this::presentLatestFrame, this::showGraphicsFailure);
    private volatile RenderThread renderer;
    private boolean graphicsFailed;
    RenderThread.Frame frame;
    RenderThread.Params lastParams;
    boolean available;
    // The boxes of the changed shapes on this side, which paint as outlines and not as cells.
    List<Span> outlines = List.of();
    private Span selectedSpan;
    private String addressName;
    Color lastBackground;

    // Whether this side shows where the shapes were, which its outlines draw dashed.
    private final boolean was;

    Side(String title, boolean was) {
      super(new BorderLayout());
      this.was = was;
      StudioTheme.bg(this, "surface-canvas");
      graphicsNotice.setName(was ? "reviewBeforeGraphicsNotice" : "reviewAfterGraphicsNotice");
      graphicsNotice.setVisible(false);
      explanation.setVisible(false);
      details.setOpaque(false);
      details.setVisible(false);
      caption =
          PaneContent.header(
              Ui.stack(
                  StudioTheme.px("space-4"),
                  Ui.title(title),
                  graphicsNotice,
                  explanation,
                  details));
      // A presented frame can outlive its theme. The caption covers it with the current surface.
      StudioTheme.bg(caption, "surface-header");
      setName(was ? "reviewBeforeCanvas" : "reviewAfterCanvas");
      add(caption, BorderLayout.NORTH);
      getAccessibleContext().setAccessibleName(title);
    }

    private void showDetails(Optional<Review.Unread> unread) {
      if (unread.equals(shownUnread)) return;
      shownUnread = unread;
      details.removeAll();
      unread.ifPresent(u ->
          details.add(
              ProblemDetails.prose(
                  was ? "reviewBeforeCellsDetails" : "reviewAfterCellsDetails", u.detail())));
      details.setVisible(unread.isPresent());
      details.revalidate();
    }

    /// The exact answer under Details, or empty when the side shows none.
    String detailsText() {
      return shownUnread.map(Review.Unread::detail).orElse("");
    }

    void selectAddress(Change selected) {
      selectedSpan =
          selected == null ? null : (was ? selected.before() : selected.after()).orElse(null);
      addressName = selectedSpan == null ? null : selected.address();
      getAccessibleContext().setAccessibleDescription(addressName);
      repaint();
    }

    void showCells(
        Optional<DesignCellsFile> file,
        List<ReviewLayer.Box> boxes,
        String missing,
        String caution,
        Optional<Review.Unread> unread) {
      // Missing cells have their own explanation. The world and marks can still be drawn.
      available = true;
      var say = file.isPresent() ? caution : missing;
      explanation.setText(say);
      explanation.setToolTipText(say.isBlank() ? null : say);
      explanation.setVisible(!say.isBlank());
      showDetails(
          file.isPresent()
              ? Optional.empty()
              : unread.filter(u -> !u.detail().isBlank() && !u.detail().equals(u.reason())));
      // The marks draw whether or not the cells are known: where a shape was and is does not
      // wait for the engine to check the design.
      cells.show(file.map(DesignCellsFile::runs).orElse(List.of()), boxes);
      repaint();
    }

    void wake() {
      var r = renderer;
      if (!closed && r != null) r.sceneChanged();
      if (!closed) for (var changed : listeners) changed.run();
    }

    public TextureAtlas atlas() {
      return world.atlas();
    }

    public List<TileMesh> meshes() {
      return world.meshes();
    }

    public List<TileMesh> designMeshes() {
      return cells.blocks();
    }

    // The design's pass draws without blending, so a mark drawn there would cover the blocks.
    public List<TileMesh> planMeshes() {
      return cells.marks();
    }

    public void onChange(Runnable listener) {
      listeners.add(listener);
    }

    public void removeChangeListener(Runnable listener) {
      listeners.remove(listener);
    }

    RenderThread.Sink attachFrameSink(Consumer<RenderThread.Frame> recycle) {
      return frameMailbox.attach(recycle);
    }

    private void presentLatestFrame() {
      var latest = frameMailbox.take();
      if (latest == null) return;
      frameMailbox.recycle(frame);
      frame = latest;
      repaint();
    }

    boolean drawn() {
      return frame != null && !frame.isEmpty();
    }

    private void showGraphicsFailure(Throwable cause) {
      if (closed || graphicsFailed) return;
      // Only a new comparison can attach another renderer. Seal this mailbox before a late
      // readback can appear under outlines from a subsequent cell refresh.
      graphicsFailed = true;
      closeFrames();
      stopRenderer();
      graphicsNotice.setToolTipText(cause.toString());
      graphicsNotice.setVisible(true);
      revalidate();
      repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (closed || !available || getWidth() <= 0 || getHeight() <= 0) return;
      fit(getWidth(), getHeight(), caption.getHeight());
      if (!graphicsFailed) updateRenderer();
      if (frame != null) graphics.drawImage(frame.image(), 0, 0, getWidth(), getHeight(), null);
      paintOutlines((Graphics2D) graphics);
    }

    private void updateRenderer() {
      var bg = getBackground();
      if (lastParams == null
          || lastParams.width() != getWidth()
          || lastParams.height() != getHeight()
          || lastParams.camera() != camera
          || bg != lastBackground) {
        lastBackground = bg;
        lastParams =
            new RenderThread.Params(
                camera,
                null,
                getWidth(),
                getHeight(),
                1f,
                bg.getRed() / 255f,
                bg.getGreen() / 255f,
                bg.getBlue() / 255f,
                0,
                MarkStyle.fromTheme());
        if (renderer == null)
          renderer = RenderThread.start(this, lastParams, this::attachFrameSink);
        else renderer.update(lastParams);
      }
    }

    /// Draws the outlines of the changed shapes over the view, on this side's own mark: the dashed
    /// one where the shape was, the solid one where it is. Both are the accent color.
    void paintOutlines(Graphics2D graphics) {
      if (outlines.isEmpty() || getWidth() < 1 || getHeight() < 1) return;
      var g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(StudioTheme.color("accent"));
        g.setStroke(markStroke(was));
        int top = caption.getHeight();
        OutlineLayer.reviewOutlines(
            g,
            outlines,
            selectedSpan,
            addressName,
            camera,
            getWidth(),
            getHeight(),
            new Rectangle(0, top, getWidth(), Math.max(0, getHeight() - top)));
      } finally {
        g.dispose();
      }
    }

    void closeSide() {
      closeFrames();
      cells.close();
      stopRenderer();
    }

    private void closeFrames() {
      var shown = frame;
      frame = null;
      frameMailbox.close(shown);
    }

    private void stopRenderer() {
      var old = renderer;
      renderer = null;
      if (old != null) old.requestStop();
    }
  }
}
