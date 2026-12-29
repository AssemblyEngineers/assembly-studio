package org.assemblyengine.studio.view3d;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.HierarchyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// One bay of a kit section as the blocks its cells set, drawn off the main scene by a renderer of
/// its own, with the textures the window's 3D view has.
///
/// The section stands across a path running east, as a kit's parts are written: the bay runs toward
/// x, the rows come down in y and the columns run south, to the right of the path.
///
/// Meshes are built away from the event thread and the last frame stays up until the next is ready.
/// At most one build runs and one waits, the newest, so painting fast on a large section doesn't
/// pile them up. Each has a number and only a newer one than the one shown is taken. The first
/// paint starts the renderer and its GL context, which end when the preview closes or has been off
/// the screen for two minutes. A hidden preview draws nothing. Everything else is used on the event
/// thread, apart from what [SceneSource] gives the render thread.
public final class KitPreviewCanvas extends StudioPanel implements SceneSource, AutoCloseable {
  /// A cell of the section that sets a block.
  ///
  /// @param column from 0 at the left, looking along the path
  /// @param row from 0 at the top
  /// @param paint the color, as `0xRRGGBB`, that stands for the block where it has no model
  /// @param written the names of the properties the kit writes for the block, where `properties`
  ///   are the engine's from a checked compile, or null where they are only the kit's own
  public record Cell(
      int column,
      int row,
      String block,
      Map<String, String> properties,
      int paint,
      @Nullable Set<String> written) {
    /// A cell as the kit writes it.
    public Cell(int column, int row, String block, Map<String, String> properties, int paint) {
      this(column, row, block, properties, paint, null);
    }
  }

  /// A section and how many cells of its bay to draw.
  ///
  /// @param blockList the site's block list, which completes the properties of its cells, or null
  public record Bay(int width, int height, int length, List<Cell> cells, Path blockList) {
    public Bay {
      cells = List.copyOf(cells);
    }
  }

  /// The actions that orbit the preview, which have keys of their own only while it has focus.
  public static final List<String> ORBIT_ACTIONS =
      List.of("kit.orbit-left", "kit.orbit-right", "kit.orbit-up", "kit.orbit-down");

  private static final double ORBIT_STEP = Math.toRadians(10);
  // A drag of this many pixels turns the view by one radian, as in the 3D view.
  private static final double DRAG_PIXELS_PER_RADIAN = 200;
  // Behind the first cell of the bay, above and to the right of the path, so the section shows face
  // on with its top and one side.
  private static final Camera FIRST_VIEW =
      new Camera(0, 0, 0, Math.toRadians(-125), Math.toRadians(25), Camera.MIN_DISTANCE);

  private record Built(
      List<TileMesh> meshes,
      @Nullable BlockMeshes blocks,
      @Nullable Bay bay,
      List<String> plain,
      List<String> unlisted,
      List<String> answeredWithout) {}

  private static final Built NOTHING =
      new Built(List.of(), null, null, List.of(), List.of(), List.of());

  // The macOS graphics driver keeps what it compiled for a context after the context is gone, about
  // 350 KB a renderer, until Studio quits. So switching away from a kit and back must not end one.
  // A kept renderer holds its frames and atlas, tens of megabytes, so it is kept only long enough
  // for switching back and forth.
  private static final int KEPT_HIDDEN_MILLIS = 2 * 60 * 1000;

  private final SceneSource world;
  private final Executor builds;
  private final Executor events;
  private final Runnable shownChanged;
  private final Consumer<Throwable> failed;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final Runnable worldListener = () -> SwingUtilities.invokeLater(this::texturesChanged);
  // A mailbox serves one renderer, so each renderer has its own.
  private FrameMailbox frames = new FrameMailbox(this::present, this::fail);
  private volatile Built drawn = NOTHING;
  private long asked;
  private long shown;
  // Guards the build that waits and whether one is running.
  private final Object queue = new Object();
  @Nullable private Runnable next;
  private boolean building;
  @Nullable private volatile RenderThread renderer;
  @Nullable private volatile BlockList listed;
  private final Timer expiry = new Timer(KEPT_HIDDEN_MILLIS, event -> release());
  // Whether a build is one the renderer has not been told of. Only a paint tells it.
  private boolean unsent;
  private RenderThread.@Nullable Frame frame;
  private Camera camera = FIRST_VIEW;
  @Nullable private Bay wanted;
  @Nullable private BlockMeshes textures;
  private boolean closed;

  /// @param world the scene whose textures the blocks take, plain cubes while it has none
  /// @param builds runs each build, away from the event thread
  /// @param shownChanged told on the event thread when another build is shown
  /// @param failed told once, on the event thread, when the preview can't be drawn here. The canvas
  ///   has closed itself by then.
  public KitPreviewCanvas(
      SceneSource world, Executor builds, Runnable shownChanged, Consumer<Throwable> failed) {
    this(world, builds, SwingUtilities::invokeLater, shownChanged, failed);
  }

  /// @param events runs on the event thread what a build leaves to be shown. A test holds it back
  ///   to have an older build arrive after a newer one.
  KitPreviewCanvas(
      SceneSource world,
      Executor builds,
      Executor events,
      Runnable shownChanged,
      Consumer<Throwable> failed) {
    super(null);
    this.world = world;
    this.builds = builds;
    this.events = events;
    this.shownChanged = shownChanged;
    this.failed = failed;
    StudioTheme.bg(this, "surface-canvas");
    setName("kitPreviewCanvas");
    setFocusable(true);
    getAccessibleContext().setAccessibleName("Preview of one bay");
    var help = "Drag to orbit, or hold Shift and press I, J, K or L.";
    getAccessibleContext().setAccessibleDescription(help);
    setToolTipText(help);
    bindKeys();
    var mouse = new CameraMouse(new Movement());
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
    addMouseWheelListener(mouse);
    addFocusListener(new Ring());
    expiry.setRepeats(false);
    addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0) return;
      // Showing or hiding anything around a hidden preview tells it again, which must not start
      // its time over.
      if (isShowing()) expiry.stop();
      else if (renderer != null && !expiry.isRunning()) expiry.start();
    });
    world.onChange(worldListener);
  }

  /// Draws `bay` from the next build on.
  public void show(Bay bay) {
    if (closed || bay.equals(wanted) && ComparedCells.blocksOf(world) == textures) return;
    wanted = bay;
    build();
  }

  /// Turns the view as one of [#ORBIT_ACTIONS] does.
  public void orbit(String action) {
    switch (ORBIT_ACTIONS.indexOf(action)) {
      case 0 -> turn(-ORBIT_STEP, 0);
      case 1 -> turn(ORBIT_STEP, 0);
      case 2 -> turn(0, ORBIT_STEP);
      case 3 -> turn(0, -ORBIT_STEP);
      default -> throw new IllegalArgumentException(action);
    }
  }

  /// Whether the blocks shown have an asset archive to take their models from.
  public boolean textured() {
    return drawn.blocks() == null || drawn.blocks().textured();
  }

  /// The blocks shown as cubes of their paint color, for want of a model.
  public List<String> plain() {
    return drawn.plain();
  }

  /// The blocks shown that the block list doesn't have, so nothing completed their properties,
  /// short of those the engine knew from the list it connected them with.
  public List<String> unlisted() {
    return drawn.unlisted();
  }

  /// The blocks shown that the engine connected without knowing them, since the list of its last
  /// checked compile is not the one Studio reads.
  public List<String> answeredWithout() {
    return drawn.answeredWithout();
  }

  private void texturesChanged() {
    if (!closed && wanted != null && ComparedCells.blocksOf(world) != textures) build();
  }

  private void build() {
    // Only a canvas that was shown a bay builds one.
    var bay = Objects.requireNonNull(wanted);
    var blocks = ComparedCells.blocksOf(world);
    textures = blocks;
    long number = ++asked;
    synchronized (queue) {
      next = () -> build(number, bay, blocks);
      if (building) return;
      building = true;
    }
    builds.execute(this::drain);
  }

  private void drain() {
    while (true) {
      Runnable build;
      synchronized (queue) {
        build = next;
        next = null;
        building = build != null;
        if (build == null) return;
      }
      build.run();
    }
  }

  private void build(long number, Bay bay, BlockMeshes blocks) {
    try {
      listed = BlockList.read(bay.blockList(), listed);
      var built = draw(bay, blocks, listed);
      events.execute(() -> publish(number, built));
    } catch (RuntimeException | Error failure) {
      // Running out of memory too, which would otherwise leave the preview as it was for good.
      events.execute(() -> fail(failure));
    }
  }

  /// One run for each cell, the length of the bay.
  private static Built draw(Bay bay, BlockMeshes blocks, BlockList list) {
    var runs = new ArrayList<Run>();
    var paints = new HashMap<Run, Integer>();
    var unlisted = new LinkedHashSet<String>();
    var answeredWithout = new LinkedHashSet<String>();
    for (var cell : bay.cells()) {
      // Air is a block with nothing to draw, not one that lacks a model.
      if (PlanCellFiles.isAir(new PlanCells.Content(cell.block(), cell.properties(), null)))
        continue;
      // The answer, not the list chosen now, says what the engine knew when it connected.
      if (list.lacks(cell.block())) {
        if (!gained(cell)) unlisted.add(cell.block());
      } else if (cell.written() != null && lacksDefault(cell, list)) {
        answeredWithout.add(cell.block());
      }
      var run =
          new Run(
              0,
              bay.height() - 1 - cell.row(),
              cell.column(),
              bay.length(),
              Role.WRITE,
              List.of(),
              cell.block(),
              false,
              false,
              list.complete(cell.block(), cell.properties()));
      runs.add(run);
      paints.put(run, cell.paint());
    }
    var painted = blocks.paint("kit", runs, paints::get);
    return new Built(
        painted.meshes(),
        blocks,
        bay,
        painted.plain(),
        List.copyOf(unlisted),
        List.copyOf(answeredWithout));
  }

  /// Whether the engine gave the block a property the kit doesn't write, which it can only take
  /// from a block list that has the block.
  private static boolean gained(Cell cell) {
    return cell.written() != null && !cell.written().containsAll(cell.properties().keySet());
  }

  /// Whether the block lacks a property this list gives it, which an engine that knows the block
  /// fills in.
  private static boolean lacksDefault(Cell cell, BlockList list) {
    return list.complete(cell.block(), cell.properties()).size() > cell.properties().size();
  }

  private void publish(long number, Built built) {
    if (closed || number <= shown) return;
    shown = number;
    drawn = built;
    unsent = true;
    for (var listener : listeners) listener.run();
    repaint();
    shownChanged.run();
  }

  // ---- what is drawn ----

  @Override
  public @Nullable TextureAtlas atlas() {
    var blocks = drawn.blocks();
    return blocks == null ? null : blocks.atlas();
  }

  @Override
  public List<TileMesh> meshes() {
    return List.of();
  }

  @Override
  public List<TileMesh> designMeshes() {
    return drawn.meshes();
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }

  @Override
  public void removeChangeListener(Runnable listener) {
    listeners.remove(listener);
  }

  // ---- camera ----

  private void turn(double yaw, double pitch) {
    camera = camera.orbit(yaw, pitch);
    repaint();
  }

  /// The view fitted to the bay shown, from the direction the builder turned it to.
  Camera view() {
    var bay = drawn.bay();
    if (bay == null || getWidth() <= 0 || getHeight() <= 0) return camera;
    var box = new SliceSource.Extent(0, 0, 0, bay.length() - 1, bay.height() - 1, bay.width() - 1);
    return camera.frame(box, getWidth() / (double) getHeight(), 1);
  }

  private final class Movement implements CameraMouse.Target {
    // Nothing is out of view to slide to, so a plain drag orbits too.
    @Override
    public void pan(double dx, double dy) {
      turn(dx / DRAG_PIXELS_PER_RADIAN, dy / DRAG_PIXELS_PER_RADIAN);
    }

    @Override
    public void orbit(double yaw, double pitch) {
      turn(yaw, pitch);
    }

    @Override
    public void zoom(double factor) {}

    @Override
    public void focus() {
      requestFocusInWindow();
    }

    @Override
    public void click(int x, int y) {}
  }

  private void bindKeys() {
    for (var id : ORBIT_ACTIONS) {
      getInputMap(JComponent.WHEN_FOCUSED).put(Actions.get(id).keyStroke(), id);
      getActionMap()
          .put(
              id,
              new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                  orbit(id);
                }
              });
    }
  }

  // ---- layout and paint ----

  @Override
  public Dimension getPreferredSize() {
    int size = StudioTheme.px("dock-navigation-width");
    return new Dimension(size, size);
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    if (closed || drawn == NOTHING || getWidth() <= 0 || getHeight() <= 0) return;
    update();
    if (frame != null) graphics.drawImage(frame.image(), 0, 0, getWidth(), getHeight(), null);
  }

  private void update() {
    expiry.stop();
    var params = params();
    if (renderer == null) renderer = RenderThread.start(this, params, frames::attach);
    else {
      if (unsent) renderer.sceneChanged();
      renderer.update(params);
    }
    unsent = false;
  }

  /// What the renderer is to draw: a frame of device pixels, as the 3D view asks for.
  RenderThread.Params params() {
    double scale = screenScale();
    var background = getBackground();
    return new RenderThread.Params(
        view(),
        null,
        (int) Math.round(getWidth() * scale),
        (int) Math.round(getHeight() * scale),
        (float) scale,
        background.getRed() / 255f,
        background.getGreen() / 255f,
        background.getBlue() / 255f,
        0,
        MarkStyle.fromTheme());
  }

  /// Device pixels per pixel on the screen the preview is on, or 1 before it has one.
  private double screenScale() {
    var configuration = getGraphicsConfiguration();
    return configuration == null ? 1 : configuration.getDefaultTransform().getScaleX();
  }

  @Override
  protected void paintBorder(Graphics graphics) {
    super.paintBorder(graphics);
    int stroke = StudioTheme.px("stroke-focus");
    if (!isFocusOwner()) return;
    graphics.setColor(StudioTheme.color("focus-ring"));
    for (int i = 0; i < stroke; i++)
      graphics.drawRect(i, i, getWidth() - 1 - 2 * i, getHeight() - 1 - 2 * i);
  }

  private final class Ring implements FocusListener {
    @Override
    public void focusGained(FocusEvent event) {
      repaint();
    }

    @Override
    public void focusLost(FocusEvent event) {
      repaint();
    }
  }

  // ---- frames ----

  private void present() {
    var latest = frames.take();
    if (latest == null) return;
    frames.recycle(frame);
    frame = latest;
    repaint();
  }

  void fail(Throwable cause) {
    if (closed) return;
    close();
    failed.accept(cause);
  }

  /// Ends the renderer, which releases its GL objects on its own thread.
  @Override
  public void close() {
    if (closed) return;
    closed = true;
    synchronized (queue) {
      next = null;
    }
    world.removeChangeListener(worldListener);
    drawn = NOTHING;
    release();
  }

  /// Ends the renderer, if one runs. The next paint starts another.
  private void release() {
    expiry.stop();
    var old = renderer;
    if (old == null) return;
    renderer = null;
    var last = frame;
    frame = null;
    frames.close(last);
    frames = new FrameMailbox(this::present, this::fail);
    old.requestStop();
  }

  /// What was last asked to be drawn, for tests.
  @Nullable Bay wanted() {
    return wanted;
  }

  /// Whether the build shown is the last one asked for and its frame has been drawn, for captures.
  boolean settled() throws InterruptedException {
    if (shown != asked || getWidth() <= 0 || getHeight() <= 0) return false;
    update();
    // The update above starts a renderer for a canvas that has a size.
    return Objects.requireNonNull(renderer).awaitRest(1) && frame != null;
  }

  /// How long a hidden preview keeps its renderer, for tests.
  int keptHiddenForTest() {
    return expiry.getInitialDelay();
  }

  /// Keeps a hidden renderer for this long, from the next time it is hidden, for tests.
  void keepHiddenForTest(int millis) {
    expiry.setInitialDelay(millis);
  }

  /// The renderer while there is one, for tests of its release.
  @Nullable RenderThread rendererForTest() {
    return renderer;
  }
}
