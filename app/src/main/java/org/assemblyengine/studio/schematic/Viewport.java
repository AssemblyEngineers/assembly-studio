package org.assemblyengine.studio.schematic;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.settings.SiteState;
import org.jspecify.annotations.Nullable;

/// The geometry of the schematic: which slice is shown, how far it is zoomed and panned, and how
/// cells map to pixels.
///
/// A plan lays out X across and Z down, looking down at one layer Y. An elevation lays out X across
/// and Y up, looking north at one section Z. Zoom is relative to the cell size that fits the whole
/// site, so 1 is always "fit" whatever the component's size; pan moves the origin in pixels.
/// Nothing here paints or repaints: callers do that after a change.
final class Viewport {
  /// Width of the left margin that holds the row labels.
  static final int LABEL_WIDTH = 48;

  /// Height of the top margin that holds the column labels.
  static final int LABEL_HEIGHT = 28;

  /// Empty cells kept around the elements' boxes so a mark never touches the edge.
  static final int MARGIN = 2;

  /// The smallest a cell is drawn, in pixels, however far the view is zoomed out.
  static final int MIN_CELL = 2;

  /// The largest a cell is drawn, in pixels, however far the view is zoomed in.
  static final int MAX_CELL = 64;

  // The fit never draws a cell larger than this, so a small site is not blown up to fill the view.
  private static final int MAX_FIT_CELL = 24;

  // Room left free on the right and bottom edges when fitting.
  private static final int FIT_MARGIN = 24;

  // Share of the view that a framed element fills along its tighter axis.
  private static final double FRAME_FILL = 0.6;

  /// The cells the drawing spans, with the margin included.
  record Extent(long minX, long maxX, long minY, long maxY, long minZ, long maxZ) {
    /// Nothing drawn yet.
    static final Extent EMPTY = new Extent(0, 0, 0, 0, 0, 0);

    // The extent of a site with no element that has a box: one chunk.
    private static final Box DEFAULT_BOX = new Box(0, 0, 0, 15, 15, 15);

    /// The extent of the elements' boxes with a margin, or one chunk if none has a box.
    static Extent around(List<Element> elements) {
      var boxes = elements.stream().map(Element::box).filter(box -> box != null).toList();
      if (boxes.isEmpty()) {
        boxes = List.of(DEFAULT_BOX);
      }

      return new Extent(
          (long) lowest(boxes, Box::minX) - MARGIN,
          (long) highest(boxes, Box::maxX) + MARGIN,
          (long) lowest(boxes, Box::minY) - MARGIN,
          (long) highest(boxes, Box::maxY) + MARGIN,
          (long) lowest(boxes, Box::minZ) - MARGIN,
          (long) highest(boxes, Box::maxZ) + MARGIN);
    }

    static Extent around(Box box) {
      return new Extent(
          (long) box.minX() - MARGIN,
          (long) box.maxX() + MARGIN,
          (long) box.minY() - MARGIN,
          (long) box.maxY() + MARGIN,
          (long) box.minZ() - MARGIN,
          (long) box.maxZ() + MARGIN);
    }

    /// The lowest layer Y the controls offer: the boxes' own minimum, without the margin.
    int firstY() {
      return (int) (minY + MARGIN);
    }

    /// The highest layer Y the controls offer.
    int lastY() {
      return (int) (maxY - MARGIN);
    }

    /// The lowest section Z the controls offer.
    int firstZ() {
      return (int) (minZ + MARGIN);
    }

    /// The highest section Z the controls offer.
    int lastZ() {
      return (int) (maxZ - MARGIN);
    }

    private static int lowest(List<Box> boxes, ToIntFunction<Box> side) {
      return boxes.stream().mapToInt(side).min().orElseThrow();
    }

    private static int highest(List<Box> boxes, ToIntFunction<Box> side) {
      return boxes.stream().mapToInt(side).max().orElseThrow();
    }
  }

  /// A cell's coordinates in the world.
  record Cell(int x, int y, int z) {}

  private final Supplier<Dimension> size;
  private Extent extent = Extent.EMPTY;
  // Slider limits belong to the whole source. The displayed box can be just one slice.
  private Extent range = Extent.EMPTY;
  private boolean centered;
  private Mode mode = Mode.PLAN;
  private int layerY;
  private int sectionZ;
  private double zoom = 1;
  private double panX;
  private double panY;
  // The strip along the bottom that was under an overlay when the view was last fitted. A fit keeps
  // its cells out of it; nothing moves the frame afterwards, so an overlay can come and go over the
  // drawing without the drawing shifting.
  private int frameBottomInset;
  private final IntSupplier overlaid;

  /// @param size the size of the component the geometry is drawn into, read on every use because
  ///   the component is resized under the viewport
  Viewport(Supplier<Dimension> size) {
    this(size, () -> 0);
  }

  /// @param overlaid the height, below the component, that overlays cover and the drawing's frame
  ///   still spans. A notice row that grows takes this from the component's own height, so the
  ///   frame, which is the sum of both, stays where it was.
  Viewport(Supplier<Dimension> size, IntSupplier overlaid) {
    this.size = size;
    this.overlaid = overlaid;
  }

  int width() {
    return size.get().width;
  }

  int height() {
    return size.get().height;
  }

  Extent extent() {
    return extent;
  }

  void setExtent(Extent extent) {
    this.extent = extent;
    this.range = extent;
    centered = false;
  }

  void setRange(Extent range) {
    this.range = range;
  }

  Extent range() {
    return range;
  }

  /// What is framed and how far it is zoomed and panned, so a view can be put back as it was.
  record Frame(
      Extent extent, boolean centered, double zoom, double panX, double panY, int bottomInset) {
    SiteState.SliceFrame remembered() {
      return new SiteState.SliceFrame(
          extent.minX(),
          extent.maxX(),
          extent.minY(),
          extent.maxY(),
          extent.minZ(),
          extent.maxZ(),
          centered,
          zoom,
          panX,
          panY,
          bottomInset);
    }

    static Frame from(SiteState.SliceFrame saved) {
      return new Frame(
          new Extent(
              saved.minX(), saved.maxX(), saved.minY(), saved.maxY(), saved.minZ(), saved.maxZ()),
          saved.centered(),
          saved.zoom(),
          saved.panX(),
          saved.panY(),
          saved.bottomInset());
    }
  }

  Frame frame() {
    return new Frame(extent, centered, zoom, panX, panY, frameBottomInset);
  }

  void restore(Frame saved) {
    extent = saved.extent();
    centered = saved.centered();
    zoom = saved.zoom();
    panX = saved.panX();
    panY = saved.panY();
    frameBottomInset = saved.bottomInset();
  }

  void frameSlice(@Nullable Extent slice) {
    extent = slice == null ? range : slice;
    centered = true;
  }

  private int frameHeight() {
    return Math.max(
        1, height() + overlaid.getAsInt() - LABEL_HEIGHT - (centered ? frameBottomInset : 0));
  }

  Mode mode() {
    return mode;
  }

  void setMode(Mode mode) {
    this.mode = mode;
  }

  int layerY() {
    return layerY;
  }

  void setLayerY(int layerY) {
    this.layerY = layerY;
  }

  int sectionZ() {
    return sectionZ;
  }

  void setSectionZ(int sectionZ) {
    this.sectionZ = sectionZ;
  }

  double zoom() {
    return zoom;
  }

  /// Whether a run lies in the slice the current mode shows.
  boolean inSlice(Run run) {
    return mode == Mode.PLAN ? run.y() == layerY : run.z() == sectionZ;
  }

  /// Whether a point is over the label margins rather than over the cells.
  static boolean isOverLabels(int px, int py) {
    return px < LABEL_WIDTH || py < LABEL_HEIGHT;
  }

  /// Back to the whole site in view.
  void fit() {
    zoom = 1;
    panX = 0;
    panY = 0;
    frameBottomInset = overlaid.getAsInt();
  }

  void panBy(double dx, double dy) {
    panX += dx;
    panY += dy;
  }

  /// Zooms by a factor, keeping the cell under a point where it is. The zoom stays within the
  /// minimum and maximum cell size.
  void zoomAt(double factor, int px, int py) {
    double before = cell();
    double worldX = (px - originX()) / before;
    double worldY = (py - originY()) / before;
    double fitCell = fitCell();
    zoom = Math.max(Math.min(1, MIN_CELL / fitCell), Math.min(MAX_CELL / fitCell, zoom * factor));
    panX += px - originX() - worldX * cell();
    panY += py - originY() - worldY * cell();
  }

  /// Zooms and pans so a box of pixels, as [#projectedBounds] returns it, fills most of the view,
  /// centered.
  void frame(Projected box) {
    double c = cell();
    double cellsWide = box.width() / c;
    double cellsHigh = box.height() / c;
    double centerX = (box.x() + box.width() / 2.0 - originX()) / c;
    double centerY = (box.y() + box.height() / 2.0 - originY()) / c;
    frameBottomInset = overlaid.getAsInt();
    double target =
        Math.min(
            (width() - LABEL_WIDTH) * FRAME_FILL / cellsWide, frameRoom() * FRAME_FILL / cellsHigh);
    zoom = Math.max(MIN_CELL, Math.min(MAX_CELL, target)) / fitCell();

    double after = cell();
    panX += LABEL_WIDTH + (width() - LABEL_WIDTH) / 2.0 - centerX * after - originX();
    panY += LABEL_HEIGHT + frameRoom() / 2.0 - centerY * after - originY();
  }

  // The height the frame spans below the labels, less the strip the last fit kept clear.
  private double frameRoom() {
    return Math.max(1, height() + overlaid.getAsInt() - LABEL_HEIGHT - frameBottomInset);
  }

  long columns() {
    return extent.maxX() - extent.minX() + 1;
  }

  long rows() {
    return mode == Mode.PLAN
        ? extent.maxZ() - extent.minZ() + 1
        : extent.maxY() - extent.minY() + 1;
  }

  /// The pixel size of one cell: the size that fits the site, scaled by the zoom.
  double cell() {
    double scaled = Math.min(MAX_CELL, fitCell() * zoom);
    return centered ? scaled : Math.max(MIN_CELL, Math.round(scaled));
  }

  double originX() {
    return LABEL_WIDTH + panX + (centered ? (width() - LABEL_WIDTH - columns() * cell()) / 2 : 0);
  }

  double originY() {
    return LABEL_HEIGHT + panY + (centered ? (frameHeight() - rows() * cell()) / 2 : 0);
  }

  record Projected(long x, long y, long width, long height) {
    boolean contains(int px, int py) {
      return width > 0 && px >= x && px < x + width && py >= y && py < y + height;
    }

    Rectangle clipped(Rectangle clip) {
      long left = Math.max(x, clip.x);
      long top = Math.max(y, clip.y);
      long right = Math.min(x + width, (long) clip.x + clip.width);
      long bottom = Math.min(y + height, (long) clip.y + clip.height);
      return right <= left || bottom <= top
          ? new Rectangle()
          : new Rectangle((int) left, (int) top, (int) (right - left), (int) (bottom - top));
    }
  }

  Projected project(Run run, double c) {
    return project(run, c, originX(), originY());
  }

  Projected project(Run run, double c, double ox, double oy) {
    long x = (long) run.x() - extent.minX();
    long row = mode == Mode.PLAN ? (long) run.z() - extent.minZ() : extent.maxY() - run.y();
    long left = edge(ox, c, x);
    long top = edge(oy, c, row);
    return new Projected(
        left,
        top,
        Math.max(1, edge(ox, c, x + run.length()) - left),
        Math.max(1, edge(oy, c, row + 1) - top));
  }

  /// The smallest projected box that holds all of the runs.
  Optional<Projected> projectedBounds(Stream<Run> runs) {
    double c = cell();
    double ox = originX(), oy = originY();
    return runs.map(run -> project(run, c, ox, oy))
        .filter(r -> r.width() > 0)
        .reduce((a, b) -> {
          long x = Math.min(a.x(), b.x());
          long y = Math.min(a.y(), b.y());
          return new Projected(
              x,
              y,
              Math.max(a.x() + a.width(), b.x() + b.width()) - x,
              Math.max(a.y() + a.height(), b.y() + b.height()) - y);
        });
  }

  /// The cell under a point, the slice giving the third coordinate.
  Cell cellAt(int px, int py) {
    double c = cell();
    long x = extent.minX() + band(px, originX(), c);
    long row = band(py, originY(), c);
    return mode == Mode.PLAN
        ? new Cell(clamp(x), layerY, clamp(extent.minZ() + row))
        : new Cell(clamp(x), clamp(extent.maxY() - row), sectionZ);
  }

  private static long edge(double origin, double cell, long boundary) {
    return Math.round(origin + boundary * cell);
  }

  private static long band(int pixel, double origin, double cell) {
    long index = (long) Math.ceil((pixel + 0.5 - origin) / cell) - 1;
    // Check the painter's exact arithmetic: at a half pixel the inverse can drift by one cell.
    if (edge(origin, cell, index) > pixel) return index - 1;
    if (edge(origin, cell, index + 1) <= pixel) return index + 1;
    return index;
  }

  static int clamp(long value) {
    return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, value));
  }

  private double fitCell() {
    double c =
        Math.min(
            (width() - LABEL_WIDTH - FIT_MARGIN) / (double) columns(),
            (frameHeight() - FIT_MARGIN) / (double) rows());
    return centered
        ? Math.min(MAX_FIT_CELL, Math.max(1.0 / Math.max(columns(), rows()), c))
        : Math.max(MIN_CELL, Math.min(MAX_FIT_CELL, c));
  }
}
