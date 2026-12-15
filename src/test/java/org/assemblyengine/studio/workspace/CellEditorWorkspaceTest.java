package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CellEditorWorkspaceTest {
  private static final String CHOOSE = "studio.choose-block";
  private static final Path DEMO = Path.of("demo/sites/neotrains-east").toAbsolutePath();
  private static final Path BLOCKS = Path.of("blocks.ae");
  private static final String STONE = "minecraft:stone";
  private static final String DIRT = "minecraft:dirt";
  private static final String SOURCE =
      """
      cells first {
        box = { min = [1, 1, 1] max = [1, 1, 1] }
        block = "minecraft:stone"
      }
      cells second {
        box = { min = [2, 1, 1] max = [2, 1, 1] }
        block = "minecraft:stone"
      }
      """;

  @Test
  void aPathWithoutTheDemoLayoutGetsTheNormalOpenFailure() {
    for (var site : List.of(DEMO.getRoot(), DEMO.getRoot().resolve("copied-demo"))) {
      var failure = assertThrows(IllegalArgumentException.class, () -> DemoSite.open(site));
      assertTrue(failure.getMessage().contains("recorded demo"));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void demoCatalogBrowsesTheSelectedBlockInTheInspector(Theme theme) throws Exception {
    var surface = open(DemoSite.open(DEMO), theme);
    try {
      var file = Path.of("plots/east.ae");
      var source = surface.model().read(file);
      surface.inspect(file, "platform_deck");
      edt(() -> {
        assertNull(surface.view().blockListFile());
        assertFalse(surface.view().hasPlanInputs());
        assertNull(surface.view().commandLine(CHOOSE));
        assertFalse(surface.block().isEditable());
        assertTrue(surface.notice().contains("read-only"));
        assertEquals("Browse blocks…", surface.choose().getText());
        checkRecordedCells(surface, source);
        paint(surface.view().elementInspector(), "demo-block-inspector-" + theme.id());
        var menu = find(MenuBars.build(surface.view()), JMenuItem.class, CHOOSE);
        assertNotNull(menu);
        assertTrue(menu.isEnabled());
        menu.doClick(0);
      });
      await("demo block picker", () -> surface.picker().get() != null);
      edt(() -> {
        var picker = surface.picker().get();
        assertEquals(10, picker.rows().size());
        assertEquals("minecraft:smooth_stone", surface.block().getText());
        assertEquals(surface.block().getText(), picker.results().getSelectedValue());
        paint(picker, "demo-block-picker-" + theme.id());
        key(picker.search(), "DOWN");
        assertEquals("minecraft:spruce_fence", picker.results().getSelectedValue());
        picker.search().setText("bricks");
        assertEquals(List.of("minecraft:stone_bricks"), picker.rows());
        key(picker.search(), "ENTER");
        assertEquals("minecraft:smooth_stone", surface.block().getText());
        assertEquals(source, surface.view().editorPanel().currentText());
      });
    } finally {
      surface.close();
    }
  }

  private static void checkRecordedCells(Surface surface, String source) {
    var view = surface.view();
    var inspector = view.elementInspector();
    var minimum = find(inspector, JTextField.class, "Box Min Y");
    assertNotNull(minimum);
    assertEquals("64", minimum.getText());
    assertFalse(minimum.isEnabled());
    key(minimum, "ENTER");
    assertNull(find(inspector, JButton.class, "addSetting"));
    assertNull(find(inspector, JButton.class, "remove-adopt--1"));
    for (var action :
        List.of(
            "inspector.addSetting",
            "inspector.removeSetting",
            "inspector.redraw",
            "inspector.changeHeight",
            "inspector.editWithKeys",
            "handles.right")) {
      assertNotNull(view.unavailableReason(action), action);
      MenuBars.dispatch(view, action);
    }
    assertTrue(view.unavailableReason("inspector.redraw").contains("Open a local site"));
    assertTrue(view.unavailableReason("handles.right").contains("Open a local site"));
    assertNull(inspector.recoveryDetails());
    checkRecordedGrip(view);
    assertEquals(source, view.editorPanel().currentText());
  }

  private static void checkRecordedGrip(WorkspaceView view) {
    var preview = view.view3dPane();
    preview.setMode(ViewMode.PLAN);
    var shapes = view.shapesForTest();
    var box = new ShapeId("box", -1, null);
    shapes.select(box, view);
    var before = shapes.currentShape().orElseThrow().value();
    layout(view);
    var canvas = preview.sliceView();
    var from = canvas.shapePixel(112, 64, -32);
    var to = canvas.shapePixel(113, 64, -32);
    assertTrue(canvas.drawingBounds().contains(from[0], from[1]));
    mouse(canvas, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK, MouseEvent.BUTTON1);
    mouse(canvas, MouseEvent.MOUSE_DRAGGED, to, MouseEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON);
    assertEquals(before, shapes.currentShape().orElseThrow().value());
    mouse(canvas, MouseEvent.MOUSE_RELEASED, to, 0, MouseEvent.BUTTON1);
    key(canvas, "RIGHT");
    assertEquals(before, shapes.currentShape().orElseThrow().value());
  }

  private static void mouse(
      JComponent canvas, int id, double[] position, int modifiers, int button) {
    canvas.dispatchEvent(
        new MouseEvent(
            canvas,
            id,
            0,
            modifiers,
            (int) Math.round(position[0]),
            (int) Math.round(position[1]),
            1,
            false,
            button));
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void aLocalSiteWithoutAListOffersTheRegisteredChooserAndAcceptsManualEdits(@TempDir Path site)
      throws Exception {
    var local = localSite(site);
    var surface = open(local, Theme.DARK);
    try {
      connect(local);
      surface.inspect(BLOCKS, "first");
      edt(() -> {
        assertNull(surface.view().blockListFile());
        assertTrue(surface.block().isEditable());
        surface.choose().doClick(0);
        assertTrue(surface.notice().contains("No block list is selected"));
        assertRecovery(surface);
        assertNull(surface.picker().get());
      });
      for (var theme : Theme.values())
        edt(() -> {
          StudioTheme.switchTo(theme);
          SwingUtilities.updateComponentTreeUI(surface.view());
          var inspector = surface.view().elementInspector();
          paint(inspector, "missing-block-list-" + theme.id());
        });
      edt(() -> {
        verifyRecoveryControls(surface);
        surface.block().setEnabled(false);
        surface.choose().doClick(0);
        assertTrue(surface.notice().contains("can’t be edited right now"));
        assertFalse(surface.notice().contains("type a block ID"));
        assertEquals("Browse blocks…", surface.choose().getText());
        surface.block().setEnabled(true);
        assertTrue(surface.notice().contains("type a block ID"));
        assertEquals("Choose block…", surface.choose().getText());
        surface.block().setText(DIRT);
        key(surface.block(), "ENTER");
      });
      await(
          "manual block written",
          () -> surface.view().editorPanel().currentText().equals(firstBlock(DIRT)));
    } finally {
      surface.close();
    }
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  void aLocalPickerRejectsChangesToItsSettingAndList(@TempDir Path site) throws Exception {
    var local = localSite(site);
    var registry = storedRegistry(site);
    var contents = Files.readAllBytes(registry);
    var surface = open(local, Theme.LIGHT);
    try {
      connect(local);
      String digest = registry.getFileName().toString().replace(".json", "");
      ((LanguageServerSession) local.lsp())
          .setContext(Change.KEEP, Change.select(digest))
          .get(12, TimeUnit.SECONDS);
      surface.inspect(BLOCKS, "first");
      assertEquals(registry, onEdt(surface.view()::blockListFile));

      rejectsChangedDraft(surface);
      rejectsChangedElement(surface);
      browsesReadOnlyField(surface);
      Files.delete(registry);
      edt(() -> surface.view().run(CHOOSE));
      await("missing selected list", () -> surface.notice().contains("couldn’t verify"));
      edt(() -> assertRecovery(surface));
      Files.write(registry, contents);

      edt(() -> {
        var browse = surface.choose().getAccessibleContext().getAccessibleAction();
        assertTrue(browse.doAccessibleAction(0));
        assertEquals("Reading the block list…", surface.notice());
      });
      await("local block picker", () -> surface.picker().get() != null);
      edt(() -> checkWritableBlockNames(surface.picker().get()));
      Files.writeString(registry, "{}");
      edt(() -> chooseDirt(surface.picker().get()));
      await("changed list refused", () -> surface.notice().contains("couldn’t verify"));
      edt(() -> {
        assertEquals(STONE, surface.block().getText());
        assertEquals(SOURCE, surface.view().editorPanel().currentText());
        assertRecovery(surface);
        surface.picker().set(null);
      });

      Files.write(registry, contents);
      edt(() -> surface.choose().doClick(0));
      await("restored list picker", () -> surface.picker().get() != null);
      edt(() -> chooseDirt(surface.picker().get()));
      await(
          "picked block written",
          () -> surface.view().editorPanel().currentText().equals(firstBlock(DIRT)));
    } finally {
      surface.close();
    }
  }

  private static void rejectsChangedDraft(Surface surface) throws Exception {
    edt(() -> {
      surface.choose().doClick(0);
      surface.block().setText(DIRT);
    });
    await(
        "changed setting acknowledged",
        () -> surface.notice().contains("setting or block list changed"));
    edt(() -> {
      assertNull(surface.picker().get());
      assertEquals(DIRT, surface.block().getText());
      assertEquals(SOURCE, surface.view().editorPanel().currentText());
      key(surface.block(), "ESCAPE");
      assertEquals(STONE, surface.block().getText());
    });
  }

  private static void rejectsChangedElement(Surface surface) throws Exception {
    edt(() -> {
      surface.choose().doClick(0);
      surface.view().reveal("second");
    });
    await(
        "second element selected",
        () ->
            "second".equals(surface.view().elementInspector().shownElement())
                && surface.view().unavailableReason(CHOOSE) == null);
    edt(() -> {
      assertNull(surface.picker().get());
      assertEquals(STONE, surface.block().getText());
    });
    surface.inspect(BLOCKS, "first");
  }

  private static void browsesReadOnlyField(Surface surface) throws Exception {
    edt(() -> {
      surface.block().setEditable(false);
      surface.choose().doClick(0);
    });
    await("read-only block picker", () -> surface.picker().get() != null);
    edt(() -> {
      assertTrue(surface.notice().contains("read-only"));
      assertEquals("Browse blocks…", surface.choose().getText());
      var results = surface.picker().get().results();
      var selection = results.getAccessibleContext().getAccessibleSelection();
      var selected = selection.getAccessibleSelection(0).getAccessibleContext();
      assertEquals(
          "Stone, " + STONE + ", This block setting is read-only.", selected.getAccessibleName());
      assertEquals(
          STONE + ". This block setting is read-only.", selected.getAccessibleDescription());
      chooseDirt(surface.picker().get());
      assertEquals(STONE, surface.block().getText());
      assertEquals(SOURCE, surface.view().editorPanel().currentText());
      surface.block().setEditable(true);
      surface.picker().set(null);
    });
  }

  private static void checkWritableBlockNames(QuickPicker<String> picker) {
    var results = picker.results();
    results.setSelectedValue(STONE, true);
    assertEquals(STONE, results.getSelectedValue());
    var list = results.getAccessibleContext();
    var dirt = list.getAccessibleChild(picker.rows().indexOf(DIRT)).getAccessibleContext();
    assertEquals("Dirt, " + DIRT, dirt.getAccessibleName());
    assertEquals(DIRT, dirt.getAccessibleDescription());
    var selection = list.getAccessibleSelection();
    var stone = selection.getAccessibleSelection(0).getAccessibleContext();
    assertEquals("Stone, " + STONE, stone.getAccessibleName());
    assertEquals(STONE, stone.getAccessibleDescription());

    picker.search().setText("no-matching-block");
    assertEquals(0, list.getAccessibleChildrenCount());
    assertEquals(0, selection.getAccessibleSelectionCount());
    assertTrue(picker.message().getParent().isVisible());
    assertEquals(
        "No blocks match this search.",
        picker.message().getAccessibleContext().getAccessibleName());
  }

  private static void assertRecovery(Surface surface) {
    var action = recoveryAction(surface);
    assertNotNull(action);
    assertTrue(action.isVisible());
    assertTrue(action.isEnabled());
    assertTrue(action.isFocusable());
    assertEquals("engine.change-block-list", action.getClientProperty("studio.actionId"));
    assertNull(surface.view().commandLine("engine.change-block-list"));
  }

  private static JButton recoveryAction(Surface surface) {
    return find(surface.view().elementInspector(), JButton.class, "engine.change-block-list");
  }

  private static void verifyRecoveryControls(Surface surface) {
    var connection = surface.view().engineConnection();
    try {
      assertTrue(hasBlockListChooser(connection));
    } finally {
      connection.close();
    }
  }

  private static boolean hasBlockListChooser(Container parent) {
    for (var component : parent.getComponents()) {
      if (!component.isVisible()) continue;
      if (component instanceof JComboBox<?> choice
          && "Block list".equals(choice.getAccessibleContext().getAccessibleName())) return true;
      if (component instanceof Container nested && hasBlockListChooser(nested)) return true;
    }
    return false;
  }

  private static void chooseDirt(QuickPicker<String> picker) {
    picker.search().setText("dirt");
    assertEquals(List.of(DIRT), picker.rows());
    key(picker.search(), "ENTER");
  }

  static void key(JComponent control, String stroke) {
    var binding = control.getInputMap().get(KeyStroke.getKeyStroke(stroke));
    assertNotNull(binding);
    control.getActionMap().get(binding).actionPerformed(new ActionEvent(control, 0, stroke));
  }

  private static String firstBlock(String block) {
    return SOURCE.replaceFirst(STONE, block);
  }

  private static DemoSite localSite(Path root) throws Exception {
    Files.writeString(
        root.resolve("site.ae"),
        """
        site example {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);
    Files.writeString(root.resolve(BLOCKS), SOURCE);
    return DemoSite.openLocal(root);
  }

  static Path storedRegistry(Path site) throws Exception {
    var fixture = Path.of(System.getenv("STUDIO_NEXT_EARTHWORKS"));
    var entry = StoredInputs.list(fixture).newestRegistry().orElseThrow();
    var file = Path.of(".ae/registry", entry.digest() + ".json");
    var copy = site.toRealPath().resolve(file);
    Files.createDirectories(copy.getParent());
    return Files.copy(fixture.resolve(file), copy);
  }

  static LanguageServerSession connect(DemoSite site) throws Exception {
    var session = (LanguageServerSession) site.lsp();
    var engine = Path.of(System.getenv("AE_TEST_RUNTIME"), "ae");
    session.connect(List.of(engine.toString(), "serve"), site.root());
    await("Engine source check", session::designCurrent);
    return session;
  }

  static Surface open(DemoSite model, Theme theme) throws Exception {
    return onEdt(() -> {
      StudioTheme.install(theme);
      var previous = WorkspaceView.hostFactory;
      StudioDesk.install();
      WorkspaceView view;
      try {
        view = new WorkspaceView(model);
      } finally {
        WorkspaceView.hostFactory = previous;
      }
      view.setSize(1440, 900);
      layout(view);
      var picker = new AtomicReference<QuickPicker<String>>();
      ((CellEditor) view.elementInspector().cellControls)
          .pickerDisplayForTest((content, anchor) -> {
            assertTrue(SwingUtilities.isDescendingFrom(anchor, view.elementInspector()));
            picker.set(content);
            return null;
          });
      return new Surface(model, view, picker);
    });
  }

  record Surface(DemoSite model, WorkspaceView view, AtomicReference<QuickPicker<String>> picker) {
    void inspect(Path file, String element) throws Exception {
      edt(() -> view.dockHost().showPane("site"));
      await(element + " in the site tree", () -> selectFromTree(view, file, element));
      edt(() -> view.dockHost().showPane("inspector"));
      await(
          element + " block setting",
          () ->
              element.equals(view.elementInspector().shownElement())
                  && view.unavailableReason(CHOOSE) == null);
    }

    JTextField block() {
      return find(view.elementInspector(), JTextField.class, "field-block");
    }

    JButton choose() {
      return find(view.elementInspector(), JButton.class, CHOOSE);
    }

    String notice() {
      var message = find(view.elementInspector(), Prose.class, "blockListMessage");
      return message == null ? "" : message.getText();
    }

    void close() throws Exception {
      edt(view::dispose);
      WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
          .completion()
          .get(5, TimeUnit.SECONDS);
    }
  }

  private static boolean selectFromTree(WorkspaceView view, Path file, String element) {
    var tree = find(view, JTree.class, null);
    if (tree == null) return false;
    for (int row = 0; row < tree.getRowCount(); row++) {
      var path = tree.getPathForRow(row);
      var node = (DefaultMutableTreeNode) path.getLastPathComponent();
      if (!(node.getUserObject() instanceof SiteTree.Item item) || !file.equals(item.file()))
        continue;
      if (item.declaration() == null) {
        tree.expandPath(path);
      } else if (element.equals(item.declaration().name())) {
        tree.setSelectionPath(path);
        return true;
      }
    }
    return false;
  }

  static <T extends Component> T find(Component component, Class<T> type, String name) {
    if (type.isInstance(component)
        && (name == null
            || name.equals(component.getName())
            || component instanceof JComponent control
                && name.equals(control.getClientProperty("studio.actionId"))))
      return type.cast(component);
    if (component instanceof JMenu menu) return findIn(menu.getMenuComponents(), type, name);
    if (component instanceof Container parent) return findIn(parent.getComponents(), type, name);
    return null;
  }

  private static <T extends Component> T findIn(Component[] children, Class<T> type, String name) {
    for (var child : children) {
      var match = find(child, type, name);
      if (match != null) return match;
    }
    return null;
  }

  static void paint(JComponent component, String name) {
    var size = component.getSize();
    if (size.width <= 0 || size.height <= 0) size = component.getPreferredSize();
    component.setSize(size);
    layout(component);
    var shot = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = shot.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-panel"));
      graphics.fillRect(0, 0, size.width, size.height);
      component.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var folder = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
      ImageIO.write(shot, "png", folder.resolve(name + ".png").toFile());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents())
      if (child.isVisible() && child instanceof Container panel) layout(panel);
  }

  static void await(String state, BooleanSupplier ready) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      if (onEdt(ready::getAsBoolean)) return;
      Thread.sleep(20);
    }
    assertTrue(onEdt(ready::getAsBoolean), "Timed out waiting for " + state);
  }

  static void edt(Runnable task) throws Exception {
    SwingUtilities.invokeAndWait(task);
  }

  static <T> T onEdt(Callable<T> task) throws Exception {
    var result = new FutureTask<>(task);
    SwingUtilities.invokeAndWait(result);
    return result.get();
  }
}
