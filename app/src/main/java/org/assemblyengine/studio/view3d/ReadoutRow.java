package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.util.Locale;
import java.util.function.IntSupplier;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The numbers and notes along the bottom of the 3D view: the camera's or the pointer's
/// coordinates, the camera's distance and the readout's notes, or a focused grip's line in place of
/// all of them.
///
/// The row keeps whole phrases. A note that does not fit is left out rather than cut, and the whole
/// account stays in the tooltip and the accessible name. When the pointer is over a cell its
/// coordinates keep their place and the notes take what is left; otherwise the first note does.
/// Only the event thread uses it. [#coordinates] and then [#show] put up what the pane decided;
/// layout fits that to the width it is given.
final class ReadoutRow {
  private static final String SEPARATOR = "   ";

  private final IntSupplier gripWidth;
  private final JLabel notes = Ui.small("", "text-secondary");
  private final JTextArea grip = new JTextArea();
  private final JLabel source = Ui.small("3D", "text-primary");
  private final JLabel x = value();
  private final JLabel y = value();
  private final JLabel z = value();
  private final JLabel distance = Ui.small("", "text-secondary");
  private final JPanel coordinates =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
  private final JPanel card = new Card();
  private final JPanel row = new Row();
  // The camera the numbers show, so a pose that did not change formats nothing.
  private @Nullable Camera shownCamera;
  private String[] parts = {};
  private @Nullable String override;
  private @Nullable String leading;
  private boolean scene;
  private boolean scenePose;
  private boolean pointing;
  private boolean drawingCell;
  private boolean drawing;

  /// @param gripWidth the width a grip's line may wrap to
  ReadoutRow(IntSupplier gripWidth) {
    this.gripWidth = gripWidth;
    coordinates.setOpaque(false);
    coordinates.setName("previewPointerCoordinates");
    y.setName("previewPointerY");
    coordinates.add(source, BorderLayout.WEST);
    coordinates.add(
        Ui.row(
            StudioTheme.px("space-4"),
            axis("X", "cad-axis-x", x),
            axis("Y", "cad-axis-y", y),
            axis("Z", "cad-axis-z", z)),
        BorderLayout.CENTER);
    row.setOpaque(false);
    notes.setName("previewReadout");
    notes.putClientProperty("html.disable", true);
    row.add(coordinates, BorderLayout.WEST);
    grip.setName("previewGripStatus");
    grip.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(grip, "text-secondary");
    grip.setOpaque(false);
    grip.setBorder(null);
    grip.setLineWrap(true);
    grip.setWrapStyleWord(true);
    grip.setFocusable(false);
    grip.setEditable(false);
    card.setOpaque(false);
    card.add(notes, "regular");
    card.add(grip, "grip");
    row.add(card, BorderLayout.CENTER);
    row.add(distance, BorderLayout.EAST);
  }

  JPanel component() {
    return row;
  }

  boolean showsGrip() {
    return grip.isVisible();
  }

  /// The grip's line while it shows, or else the notes as they fit, for tests.
  String shown() {
    return grip.isVisible() ? grip.getText() : notes.getText();
  }

  /// Shows a focused grip's line in place of everything else, or the rest for an empty line.
  void grip(String line) {
    if (!line.equals(grip.getText())) grip.setText(line);
    ((CardLayout) card.getLayout()).show(card, line.isEmpty() ? "regular" : "grip");
  }

  /// Chooses the numbers: a cell the tool is drawing at, the cell under the pointer, or the camera.
  ///
  /// @param scene whether the 3D view's pose is shown, and no footprint note stands in for it
  /// @param scenePose whether the 3D view's pose is shown at all
  /// @param drawing whether a tool is drawing, so the row keeps the coordinates' height
  /// @param cell where a tool is drawing, or null
  /// @param pointed the cell under the pointer in 3D, or null
  void coordinates(
      boolean scene,
      boolean scenePose,
      boolean drawing,
      @Nullable Point cell,
      View3dPane.@Nullable Pointed pointed,
      Camera camera) {
    this.scene = scene;
    this.scenePose = scenePose;
    this.drawing = drawing;
    drawingCell = cell != null;
    pointing = pointed != null;
    coordinates.setVisible(!grip.isVisible() && (scene || cell != null));
    source.setVisible(scene);
    if (!pointing) showLevel(true);
    String name = pointing ? "Pointer" : "3D";
    if (!name.equals(source.getText())) source.setText(name);
    if (cell != null) {
      showCell(cell);
    } else if (pointed != null) {
      showLevel(pointed.exact());
      showCell(pointed.cell());
    } else if (scene && camera != shownCamera) {
      shownCamera = camera;
      x.setText(String.format(Locale.ROOT, "%.1f", camera.x()));
      y.setText(String.format(Locale.ROOT, "%.1f", camera.y()));
      z.setText(String.format(Locale.ROOT, "%.1f", camera.z()));
      distance.setText("Distance " + Math.round(camera.distance()));
    }
  }

  private void showCell(Point cell) {
    x.setText(Long.toString(cell.x()));
    y.setText(Long.toString(cell.y()));
    z.setText(Long.toString(cell.z()));
    shownCamera = null;
  }

  /// Shows `parts` as fit the row, and returns the whole account, which the tooltip and the
  /// accessible name carry.
  ///
  /// @param override a footprint's note that replaces the numbers and every part, or null
  /// @param leading the notice that leads, kept first even when it must be clipped, or null
  String show(
      String gripLine, String[] parts, @Nullable String override, @Nullable String leading) {
    this.parts = parts;
    this.override = override;
    this.leading = leading;
    String note = join(parts);
    String account =
        !gripLine.isEmpty()
            ? join(gripLine, note)
            : scene ? join(numbers(), distance.getText(), note) : note;
    // Before the first dock layout the label has no width, not an instruction to erase its text.
    // Publish the complete account now; layout fits it to the measured space when there is one.
    if (row.getWidth() == 0) notes.setText(note);
    else {
      fit();
      row.revalidate();
    }
    row.setToolTipText(account);
    notes.setToolTipText(account);
    grip.setToolTipText(account);
    grip.getAccessibleContext().setAccessibleName(gripLine);
    card.revalidate();
    row.getAccessibleContext().setAccessibleName(account);
    return account;
  }

  private String numbers() {
    return source.getText()
        + " X "
        + x.getText()
        + (y.getParent().isVisible() ? " Y " + y.getText() : "")
        + " Z "
        + z.getText();
  }

  /// Shows or hides the Y of the coordinates with the space before it, so X and Z stand together
  /// when far ground has no level to give.
  private void showLevel(boolean shown) {
    var axis = y.getParent();
    var axes = axis.getParent();
    axis.setVisible(shown);
    for (int at = 1; at < axes.getComponentCount(); at++)
      if (axes.getComponent(at) == axis) axes.getComponent(at - 1).setVisible(shown);
  }

  // Keeps complete phrases.
  private void fit() {
    if (override != null) {
      notes.setText(override);
      return;
    }
    var metrics = notes.getFontMetrics(notes.getFont());
    int available = notes.getWidth();
    if (leading != null && metrics.stringWidth(leading) > available) {
      // Keep the important notice first even when the label has to clip it.
      notes.setText(leading);
      return;
    }
    int gap = metrics.stringWidth(SEPARATOR);
    var line = new StringBuilder();
    boolean overflow = false;
    for (String part : parts) {
      if (part.isEmpty()) continue;
      int width = metrics.stringWidth(part);
      if (width > available) {
        overflow = true;
        continue;
      }
      if (!line.isEmpty()) line.append(SEPARATOR);
      line.append(part);
      available -= width + gap;
    }
    String visible = line.toString();
    if (visible.isEmpty() && overflow && metrics.stringWidth("Details") <= notes.getWidth()) {
      visible = "Details";
    }
    if (!visible.equals(notes.getText())) notes.setText(visible);
  }

  private int firstPartWidth(int gap) {
    for (var part : parts)
      if (!part.isEmpty()) return notes.getFontMetrics(notes.getFont()).stringWidth(part) + gap;
    return 0;
  }

  private static String join(String... parts) {
    var text = new StringBuilder();
    for (var part : parts) {
      if (part == null || part.isEmpty()) continue;
      if (!text.isEmpty()) text.append(SEPARATOR);
      text.append(part);
    }
    return text.toString();
  }

  private static JLabel value() {
    var value = Ui.small("", "text-secondary");
    value.setFont(StudioTheme.font("numeric"));
    return value;
  }

  private static JPanel axis(String name, String token, JLabel value) {
    var label = Ui.small(name, token);
    label.setFont(StudioTheme.font("numeric"));
    return Ui.row(StudioTheme.px("space-2"), label, value);
  }

  // A grip's line wraps to the pane's width; the notes take one line.
  private final class Card extends StudioPanel {
    Card() {
      super(new CardLayout());
    }

    @Override
    public Dimension getPreferredSize() {
      if (!grip.isVisible()) return notes.getPreferredSize();
      grip.setSize(Math.max(1, gripWidth.getAsInt()), Short.MAX_VALUE);
      return grip.getPreferredSize();
    }
  }

  private final class Row extends StudioPanel {
    Row() {
      super(new BorderLayout(StudioTheme.px("space-6"), 0));
    }

    // During a drawing the pointer's coordinates come and go as it crosses the canvas. The row
    // keeps their line, so the drawing prompt above never moves under the pointer.
    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      if (drawing) size.height = Math.max(size.height, coordinates.getPreferredSize().height);
      return size;
    }

    @Override
    public void doLayout() {
      if (grip.isVisible() || override != null) {
        coordinates.setVisible(false);
        distance.setVisible(false);
        super.doLayout();
        card.doLayout();
        return;
      }
      // The cell under the pointer is what the builder asked for by pointing, so its coordinates
      // keep their place and the notes take what is left.
      boolean pointer = scenePose && pointing && !drawingCell;
      int gap = ((BorderLayout) getLayout()).getHgap();
      int noteWidth = firstPartWidth(gap);
      int available = pointer ? getWidth() : getWidth() - noteWidth;
      int coords = coordinates.getPreferredSize().width;
      coordinates.setVisible((scenePose || drawingCell) && coords <= available);
      if (coordinates.isVisible()) available -= coords + gap;
      if (pointer) available -= noteWidth;
      distance.setVisible(scenePose && distance.getPreferredSize().width + gap <= available);
      super.doLayout();
      card.doLayout();
      if (getWidth() > 0) fit();
    }
  }
}
