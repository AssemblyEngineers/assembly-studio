package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.schematic.MacGestures;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.AddressChanges.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// The 3D view of a review: the world with the design as the checkpoint has it, as the proposed
/// files do, or the two split by a divider, under the same bar an open plan has.
///
/// It has a camera of its own, so looking round a review leaves the 3D view where it was. The
/// places of changed shapes are outlined on their own side: dashed where a shape was, solid where
/// it is.
final class ReviewCanvas extends StudioPanel implements SceneSource, AutoCloseable {
  private final SceneSource world;
  private final Consumer<Throwable> failed;
  private final Consumer<@Nullable String> pointed;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final ReviewCells cells;
  private final PlanChangesView changes =
      new PlanChangesView(PlanChangesView.Subject.REVIEW, this::lookChanged, this::frame);
  private final PreviewPointer pointer = new PreviewPointer(this::projection, this::showPointed);
  private final FrameMailbox frameMailbox =
      new FrameMailbox(this::presentLatestFrame, this::graphicsFailed);
  private volatile @Nullable RenderThread renderer;
  private volatile boolean closed;
  private boolean graphicsFailed;
  // Nothing is drawn before the first review arrives, which says where to look.
  private boolean available;
  RenderThread.@Nullable Frame frame;
  RenderThread.@Nullable Params lastParams;
  private @Nullable Color lastBackground;
  private @Nullable ComparisonLook lastLook;

  private Camera camera;
  // The cells the camera frames, fitted to the room the view has once it is laid out.
  private SliceSource.@Nullable Extent framed;
  private @Nullable Dimension fittedTo;
  // Whether the reviewer has moved the camera since the last framing, which a resize keeps.
  private boolean cameraMoved;

  private ReviewMarks marks = ReviewMarks.NONE;
  private @Nullable Change selected;

  /// @param failed called once when the view cannot be drawn
  /// @param pointed takes what happens to the changed block under the pointer, or null for none
  ReviewCanvas(
      SceneSource world,
      Camera camera,
      Consumer<Throwable> failed,
      Consumer<@Nullable String> pointed) {
    super(null);
    this.world = world;
    this.camera = camera;
    this.failed = failed;
    this.pointed = pointed;
    this.cells = new ReviewCells(world, this::cellsChanged);
    StudioTheme.bg(this, "surface-canvas");
    setName("reviewCanvas");
    setFocusable(true);
    getAccessibleContext().setAccessibleName("Before and after");
    add(changes.bar());
    add(changes.divider());
    changes.bar().refresh();
    var mouse = new CameraMouse(new Movement());
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
    addMouseWheelListener(mouse);
    MacGestures.onMagnify(this, magnification -> moveCamera(this.camera.zoom(1 + magnification)));
    pointer.sceneCells(
        ray -> changes.pick(ray, pointer.across(), null, world.meshes(), distance -> false));
    var pointing =
        new MouseAdapter() {
          @Override
          public void mouseMoved(MouseEvent event) {
            if (pointer.moved(new PreviewPointer.Pixel(event.getX(), event.getY()))) showPointed();
          }

          @Override
          public void mouseExited(MouseEvent event) {
            if (pointer.leftScene()) showPointed();
          }
        };
    addMouseListener(pointing);
    addMouseMotionListener(pointing);
  }

  /// Which side shows and the steps through the changes.
  PlanChangesView changes() {
    return changes;
  }

  ReviewCells cells() {
    return cells;
  }

  /// Outlines the places of the changed shapes.
  void outline(ReviewMarks next) {
    marks = next;
    available = true;
    repaint();
  }

  void selectAddress(@Nullable Change next) {
    selected = next;
    getAccessibleContext().setAccessibleDescription(next == null ? null : next.address());
    repaint();
  }

  // ---- what is drawn ----

  private void cellsChanged() {
    wake();
    SwingUtilities.invokeLater(() -> {
      if (!closed) changes.show(cells.state(), true);
    });
  }

  void worldChanged() {
    // Textures can arrive or change after the cells were drawn.
    cells.worldChanged();
    wake();
  }

  private void wake() {
    if (closed) return;
    pointer.scenePublished();
    var drawing = renderer;
    if (drawing != null) drawing.sceneChanged();
    for (var listener : listeners) listener.run();
  }

  @Override
  public @Nullable TextureAtlas atlas() {
    return world.atlas();
  }

  @Override
  public List<TileMesh> meshes() {
    return world.meshes();
  }

  @Override
  public SceneComparison comparison() {
    return cells.comparison();
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }

  @Override
  public void removeChangeListener(Runnable listener) {
    listeners.remove(listener);
  }

  // ---- pointer ----

  private SceneProjection projection() {
    return new SceneProjection(
        camera, getWidth(), getHeight(), new Rectangle(0, 0, getWidth(), getHeight()));
  }

  private void showPointed() {
    var hit = pointer.shown();
    pointed.accept(hit == null ? null : hit.change());
  }

  // ---- camera ----

  Camera camera() {
    return camera;
  }

  /// Moves the camera, as the reviewer asked.
  void moveCamera(Camera next) {
    camera = next;
    cameraMoved = true;
    pointer.cameraMoved(null);
    showPointed();
    repaint();
  }

  /// Whether the view has been sent to any cells yet.
  boolean isFramed() {
    return framed != null;
  }

  /// Moves the camera to a box of cells.
  void frame(SliceSource.Extent box) {
    cameraMoved = false;
    framed = box;
    fittedTo = null;
    camera =
        Camera.framing(
            new double[] {box.minX(), box.minY(), box.minZ()},
            new double[] {box.maxX(), box.maxY(), box.maxZ()},
            camera.yaw(),
            camera.pitch());
    pointer.cameraMoved(null);
    showPointed();
    repaint();
  }

  /// Fits the framed cells to the room there is. A sphere fit assumes the view is as wide as it is
  /// tall, so a narrow one cut off both ends of a wide shape. The cells stay centred and clear of
  /// the bar, which takes the same room at the bottom.
  private void fit() {
    int top = clearTop();
    if (framed == null || cameraMoved || getWidth() <= 0 || getHeight() <= 2 * top) return;
    var room = getSize();
    if (room.equals(fittedTo)) return;
    fittedTo = room;
    double height = getHeight();
    camera = camera.frame(framed, getWidth() / height, (height - 2.0 * top) / height);
  }

  /// What the pointer does to the camera.
  private final class Movement implements CameraMouse.Target {
    @Override
    public void pan(double dx, double dy) {
      double height = Math.max(1, getHeight());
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

  // ---- layout and paint ----

  private void lookChanged() {
    revalidate();
    repaint();
  }

  /// The height the bar takes from the top, with the space around it.
  private int clearTop() {
    var bar = changes.bar();
    return bar.isVisible() ? bar.getPreferredSize().height + 2 * StudioTheme.px("space-8") : 0;
  }

  @Override
  public void doLayout() {
    int gap = StudioTheme.px("space-8");
    var bar = changes.bar();
    var size = bar.fit(getWidth() - 2 * gap);
    bar.setBounds((getWidth() - size.width) / 2, gap, size.width, size.height);
    changes.divider().place(getWidth(), getHeight(), clearTop());
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    if (closed || !available || getWidth() <= 0 || getHeight() <= 0) return;
    fit();
    if (!graphicsFailed) updateRenderer();
    if (frame != null) graphics.drawImage(frame.image(), 0, 0, getWidth(), getHeight(), null);
    paintOutlines((Graphics2D) graphics);
  }

  private void updateRenderer() {
    var background = getBackground();
    var look = changes.look();
    if (lastParams != null
        && lastParams.width() == getWidth()
        && lastParams.height() == getHeight()
        && lastParams.camera() == camera
        && look.equals(lastLook)
        && background == lastBackground) return;
    lastBackground = background;
    lastLook = look;
    lastParams =
        new RenderThread.Params(
            camera,
            null,
            getWidth(),
            getHeight(),
            1f,
            background.getRed() / 255f,
            background.getGreen() / 255f,
            background.getBlue() / 255f,
            0,
            MarkStyle.fromTheme(),
            0,
            0,
            false,
            look,
            List.of());
    if (renderer == null) renderer = RenderThread.start(this, lastParams, this::attachFrameSink);
    else renderer.update(lastParams);
  }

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

  /// Outlines each side's shapes within its own part of the view.
  private void paintOutlines(Graphics2D graphics) {
    if (!changes.highlighted()) return;
    int divider = (int) Math.round(changes.look().split() * getWidth());
    paintOutlines(graphics, true, 0, divider);
    paintOutlines(graphics, false, divider, getWidth());
  }

  private void paintOutlines(Graphics2D graphics, boolean was, int left, int right) {
    var spans = was ? marks.before() : marks.after();
    if (spans.isEmpty() || right <= left || getHeight() < 1) return;
    Span chosen =
        selected == null ? null : (was ? selected.before() : selected.after()).orElse(null);
    var g = (Graphics2D) graphics.create();
    try {
      g.clipRect(left, 0, right - left, getHeight());
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setColor(StudioTheme.color("accent"));
      g.setStroke(markStroke(was));
      int top = clearTop();
      OutlineLayer.reviewOutlines(
          g,
          spans,
          chosen,
          selected == null || chosen == null ? null : selected.address(),
          camera,
          getWidth(),
          getHeight(),
          new Rectangle(left, top, right - left, Math.max(0, getHeight() - top)));
    } finally {
      g.dispose();
    }
  }

  /// One side's outlines painted alone on black, fitted to that size as the view paints, for tests.
  BufferedImage outlinesForTest(boolean was, int width, int height) {
    setSize(width, height);
    fit();
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      g.setColor(Color.BLACK);
      g.fillRect(0, 0, width, height);
      paintOutlines(g, was, 0, width);
    } finally {
      g.dispose();
    }
    return image;
  }

  // ---- frames ----

  RenderThread.Sink attachFrameSink(Consumer<RenderThread.Frame> recycle) {
    return frameMailbox.attach(recycle);
  }

  private void presentLatestFrame() {
    var latest = frameMailbox.take();
    if (latest == null) return;
    frameMailbox.recycle(frame);
    frame = latest;
    pointer.sceneFrameReady();
    repaint();
  }

  boolean drawn() {
    return frame != null && !frame.isEmpty();
  }

  private void graphicsFailed(Throwable cause) {
    if (closed || graphicsFailed) return;
    // Only a new comparison can attach another renderer. Seal this mailbox before a late readback
    // can appear under outlines from a subsequent cell refresh.
    graphicsFailed = true;
    closeFrames();
    stopRenderer();
    failed.accept(cause);
    repaint();
  }

  /// Closes on the event thread so shutdown cannot interleave with presentation.
  @Override
  public void close() {
    closed = true;
    closeFrames();
    changes.close();
    pointer.close();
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
