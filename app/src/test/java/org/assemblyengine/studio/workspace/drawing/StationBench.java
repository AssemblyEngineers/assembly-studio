package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.tools.LineWorker.pump;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.LineWorker;
import org.assemblyengine.studio.tools.StationGesture;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CellRun;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.ViewMode;

/// The real tool panel over a fake worker, driven the way a builder drives it: clicks and keys go
/// to the listeners of the views and the prompt.
final class StationBench implements AutoCloseable {
  static final List<Point> ROAD_A = LineWorker.curve();
  static final List<Point> ROAD_B = straight(10);

  /// An element of another kind, on a cell that no walk crosses.
  static final Point GATE = new Point(2, 4, 6);

  final LineWorker worker = new LineWorker(Map.of("road_a", ROAD_A, "road_b", ROAD_B));
  final ToolPanelHarness ui;
  final StationGesture stations;
  final List<DialogScaffold> dialogs = new ArrayList<>();
  final List<Component> focused = new ArrayList<>();

  /// What the design file reads, or null while it is closed.
  volatile String text = "original";

  /// Why the editor refuses the next save, or null to take it.
  volatile String refusal;

  private final ViewMode mode;

  StationBench(ViewMode mode) throws Exception {
    this(mode, new ToolPanelHarness.CatalogLanguage());
  }

  StationBench(ViewMode mode, ToolPanelHarness.CatalogLanguage language) throws Exception {
    this(mode, language, Theme.DARK);
  }

  StationBench(ViewMode mode, ToolPanelHarness.CatalogLanguage language, Theme theme)
      throws Exception {
    this.mode = mode;
    var source =
        new ToolPanelHarness.DesignBuffer() {
          @Override
          public String text(String path) {
            return StationBench.this.text;
          }

          @Override
          public void apply(WorkspaceEdit edit, Consumer<String> done) {
            done.accept(refusal);
          }
        };
    ui = onEdt(() -> new ToolPanelHarness(theme, language.server, worker, source));
    stations = ui.panel.layer().stations();
    edt(() -> {
      ui.panel.presentDialogs((dialog, title, modal) -> dialogs.add(dialog));
      ui.view.setSize(800, 560);
      ui.view.useSlices(slices());
      ui.view.setMode(mode);
      ui.view.moveTo(new Camera(6, 4, 6, 0.3, 1.2, 24));
      layout(ui.view);
      layout(ui.view);
      ui.panel.focusRequest(focused::add);
    });
  }

  private static List<Point> straight(int z) {
    var cells = new ArrayList<Point>();
    for (int x = 0; x < 9; x++) cells.add(new Point(x, 4, z));
    return List.copyOf(cells);
  }

  private static SliceSource slices() {
    var runs = new ArrayList<CellRun>();
    ROAD_A.forEach(cell -> runs.add(run(cell, "road_a")));
    ROAD_B.forEach(cell -> runs.add(run(cell, "road_b")));
    runs.add(run(GATE, "gate"));
    return new SliceSource() {
      @Override
      public Slice slice(Plane plane, int at, int limit) {
        return new Slice(plane == Plane.LAYER && at == 4 ? runs : List.of(), false);
      }

      @Override
      public Optional<Extent> extent() {
        return Optional.of(new Extent(0, 0, 0, 11, 8, 11));
      }

      @Override
      public int nearest(Plane plane, int at) {
        return plane == Plane.LAYER ? 4 : 2;
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }

  private static CellRun run(Point cell, String element) {
    return new CellRun(
        (int) cell.x(),
        (int) cell.y(),
        (int) cell.z(),
        1,
        CellRun.Kind.WRITE,
        List.of(element),
        "stone");
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  interface Work {
    void run() throws Exception;
  }

  /// Runs on the event thread and lets the replies it asked for arrive.
  void edt(Work work) throws Exception {
    var failed = new Exception[1];
    SwingUtilities.invokeAndWait(() -> {
      try {
        work.run();
      } catch (Exception failure) {
        failed[0] = failure;
      }
    });
    if (failed[0] != null) throw failed[0];
    pump();
  }

  void begin(ToolClient.ToolInfo tool) throws Exception {
    worker.offer(tool);
    edt(() -> ui.panel.session().begin(tool, LineWorker.target()));
  }

  void begin() throws Exception {
    begin(LineWorker.TOOL);
  }

  Component canvas() throws Exception {
    return onEdt(() -> mode == ViewMode.SCENE ? ui.view : ui.view.sliceView());
  }

  /// Where the view draws the middle of a cell.
  int[] pixel(Point cell) throws Exception {
    return onEdt(() -> {
      if (mode != ViewMode.SCENE) {
        var pixel = ui.view.sliceView().placementPixel(cell.x(), cell.y(), cell.z());
        return new int[] {(int) pixel[0], (int) pixel[1]};
      }
      var m = ui.view.viewProjection();
      double x = cell.x() + 0.5, y = cell.y() + 0.5, z = cell.z() + 0.5;
      double w = m[3] * x + m[7] * y + m[11] * z + m[15];
      return new int[] {
        (int)
            Math.round(((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * ui.view.getWidth() / 2),
        (int)
            Math.round((1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * ui.view.getHeight() / 2)
      };
    });
  }

  private static void send(Component on, int id, int[] at, int count) {
    boolean button = id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_RELEASED;
    on.dispatchEvent(
        new MouseEvent(
            on,
            id,
            System.currentTimeMillis(),
            id == MouseEvent.MOUSE_PRESSED ? InputEvent.BUTTON1_DOWN_MASK : 0,
            at[0],
            at[1],
            count,
            false,
            button ? MouseEvent.BUTTON1 : MouseEvent.NOBUTTON));
  }

  /// The press and release that make the `count`th click of a multiple click.
  void click(int[] at, int count) throws Exception {
    var on = canvas();
    edt(() -> {
      send(on, MouseEvent.MOUSE_PRESSED, at, count);
      send(on, MouseEvent.MOUSE_RELEASED, at, count);
    });
  }

  void click(Point cell) throws Exception {
    click(pixel(cell), 1);
  }

  /// Station `station` of road a.
  void clickStation(long station) throws Exception {
    click(ROAD_A.get((int) (station - LineWorker.START)));
  }

  void move(Point cell) throws Exception {
    var on = canvas();
    var at = pixel(cell);
    edt(() -> send(on, MouseEvent.MOUSE_MOVED, at, 0));
  }

  /// Drags the view from an empty corner by so many pixels, which pans it.
  void drag(int across) throws Exception {
    var on = canvas();
    edt(() -> {
      send(on, MouseEvent.MOUSE_PRESSED, new int[] {20, 20}, 1);
      send(on, MouseEvent.MOUSE_DRAGGED, new int[] {20 + across, 20}, 1);
      send(on, MouseEvent.MOUSE_RELEASED, new int[] {20 + across, 20}, 1);
    });
  }

  void leave() throws Exception {
    var on = canvas();
    edt(() -> send(on, MouseEvent.MOUSE_EXITED, new int[] {-1, -1}, 0));
  }

  void press(Component on, int key, int modifiers) throws Exception {
    edt(() ->
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .redispatchEvent(
                on,
                new KeyEvent(
                    on,
                    KeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(),
                    modifiers,
                    key,
                    KeyEvent.CHAR_UNDEFINED)));
  }

  /// Keys on the view.
  void press(int... keys) throws Exception {
    var on = canvas();
    for (int key : keys) press(on, key, 0);
  }

  /// Keys where the focus is in the prompt: on the pick editor's list while it is open, and on the
  /// finish button otherwise.
  void pressInPrompt(int... keys) throws Exception {
    for (int key : keys) {
      var on =
          onEdt(() -> {
            var list = find(ui.view, JList.class);
            return list != null ? list : finish();
          });
      press(on, key, 0);
    }
  }

  AbstractButton finish() {
    return all(ui.view, AbstractButton.class).stream()
        .filter(button -> "drawingFinish".equals(button.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static <T> T find(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container inner) {
        var found = find(inner, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  static <T> List<T> all(Container root, Class<T> type) {
    var found = new ArrayList<T>();
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) found.add(type.cast(child));
      if (child instanceof Container inner) found.addAll(all(inner, type));
    }
    return found;
  }

  /// Everything the views and the prompt say in words.
  String said() throws Exception {
    return onEdt(() -> String.join("\n", words(ui.view)));
  }

  private static List<String> words(Container container) {
    var found = new ArrayList<String>();
    for (var child : container.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel label && label.getText() != null) found.add(label.getText());
      if (child instanceof JTextComponent text) found.add(text.getText());
      if (child instanceof Container inner) found.addAll(words(inner));
    }
    return found;
  }

  /// Types a range into the range dialog and previews it.
  void type(String range, String from, String to) throws Exception {
    edt(() -> {
      ui.run("tools.range");
      var dialog = dialogs.getLast();
      @SuppressWarnings("unchecked")
      var names =
          (javax.swing.JComboBox<String>) all(dialog, javax.swing.JComboBox.class).getFirst();
      names.setSelectedItem(range);
      var fields = all(dialog, JTextField.class);
      fields.get(0).setText(from);
      fields.get(1).setText(to);
      ui.run("tools.range");
    });
    edt(() -> dialogs.getLast().dismiss());
  }

  StationGesture.Phase phase() throws Exception {
    return onEdt(stations::phase);
  }

  OptionalLong from() throws Exception {
    return onEdt(stations::from);
  }

  OptionalLong at() throws Exception {
    return onEdt(stations::at);
  }

  String range() throws Exception {
    return onEdt(() -> stations.line().map(ToolClient.RangeLine::range).orElse(""));
  }

  long commits() {
    return worker.count("ae/tool/commit");
  }

  @Override
  public void close() {
    ui.close();
  }
}
