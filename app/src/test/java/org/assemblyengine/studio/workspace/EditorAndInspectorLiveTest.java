package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions.LevelRange;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.ValueSource;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.editor.SourceChangeMarks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises Inspector help and the drawing-to-source path with the real engine and Earthworks.
class EditorAndInspectorLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final int GRADE_CARET = 8;
  private static final int PLAN_LAYER = -56;
  private static final int PAD_LEVEL = -61;

  @TempDir Path temporary;

  private record Live(Path root, WorkspaceView view) {
    void close() throws Exception {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private Live open(Theme theme, UnaryOperator<String> fixtureEdit) throws Exception {
    var fixture =
        EarthworksWorkspaceFixture.copyTo(temporary.resolve("site"), temporary.resolve("state"));
    var design = fixture.site().resolve("grade.ae");
    Files.writeString(design, fixtureEdit.apply(Files.readString(design)));
    var model = DemoSite.openLocal(fixture.site());
    var view = fixture.open(theme, model);
    try {
      var engine = (LanguageServerSession) model.lsp();
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
      fixture.selectStoredInputs(engine);
      EngineWaits.await(
          engine,
          () -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")),
          "the engine to publish grade");
      SwingUtilities.invokeAndWait(() -> {
        view.reveal("grade");
        view.view3dPane().setMode(ViewMode.PLAN);
      });
      awaitState(() -> view.elementInspector().currentAddress() != null, "grade in Inspector", 60);
      SwingUtilities.invokeAndWait(() -> {
        // At this width the task slot shows one pane, Site first. These checks work in Inspector.
        view.dockHost().showPane("inspector");
        view.setSize(WINDOW);
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      return new Live(fixture.site(), view);
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  @Test
  void anInspectorPadMarksTheSourceAtTheCheckedLevel() throws Exception {
    var live = open(Theme.DARK, text -> text + "\n# Site notes\n" + "\n".repeat(80));
    var view = live.view();
    try {
      var source = edt(() -> view.editorPanel().selectedEditor().area());
      var before = edt(source::getText);
      assertTrue(
          edt(() ->
              view.extensionSession().loadedModules().stream()
                  .anyMatch(module ->
                      module.name().equals("earthworks") && module.context().hasLevelRanges())),
          "Earthworks must register its level provider");
      SwingUtilities.invokeAndWait(() -> view.run("view.soft-wrap-source"));
      addPadAtCheckedLevel(view, source);
      SwingUtilities.invokeAndWait(() -> assertPadSourceNavigation(view, source));
      assertEquals(
          before, Files.readString(live.root().resolve(EarthworksWorkspaceFixture.DESIGN)));
    } finally {
      live.close();
    }
  }

  private static void addPadAtCheckedLevel(WorkspaceView view, JTextComponent source)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      source.setCaretPosition(GRADE_CARET);
      click(view, named(view.elementInspector(), "add-pads"));
    });
    awaitState(() -> view.unavailableReason("tools.cancel") == null, "Add pad drawing", 60);
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().sliceView().setLayerY(PLAN_LAYER);
      clickPlanCell(view, 9, 9);
      clickPlanCell(view, 10, 10);
    });
    awaitState(
        () -> {
          var slice = view.view3dPane().sliceView();
          var pixel = slice.placementPixel(9, PLAN_LAYER, 9);
          var surface = slice.levelCell((int) pixel[0], (int) pixel[1], null);
          return surface != null && surface.y() == PAD_LEVEL;
        },
        "the fixture's ground surface in Top",
        60);
    SwingUtilities.invokeAndWait(() -> clickPlanCell(view, 9, 9));
    awaitCheckedLevel(view);
    ReviewScreenshotTest.shootEveryTheme("source-change-pad-level-checked", view, WINDOW);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.unavailableReason("tools.commit"));
      view.run("tools.commit");
    });
    awaitPublished(
        () -> source.getText().contains("level = " + PAD_LEVEL),
        source::getText,
        "the printed pad");
  }

  private static void clickPlanCell(WorkspaceView view, int x, int z) {
    var slice = view.view3dPane().sliceView();
    var pixel = slice.placementPixel(x, PLAN_LAYER, z);
    clickAt(slice, (int) pixel[0], (int) pixel[1]);
  }

  private static void awaitCheckedLevel(WorkspaceView view) throws Exception {
    awaitState(() -> view.unavailableReason("tools.commit") == null, "the pad level step", 15);
    // Commit also becomes available after a timeout, when the level would be saved unchecked.
    SwingUtilities.invokeAndWait(() -> {
      var session = view.toolsForTest().session();
      assertTrue(session.footprintLevelStep());
      assertFalse(session.levelPickCheckTimedOut(), "Earthworks must answer before the timeout");
      assertEquals(new LevelRange(PAD_LEVEL, PAD_LEVEL), session.levelRange().orElse(null));
      var prompt = WorkspaceTestSupport.component(view.view3dPane(), DrawingPrompt.class);
      assertTrue(
          prompt.guidance().contains("Reachable levels: " + PAD_LEVEL + " only"), prompt::guidance);
    });
  }

  private static void assertPadSourceNavigation(WorkspaceView view, JTextComponent source) {
    layout(view);
    assertEquals(GRADE_CARET, source.getCaretPosition(), "Printing leaves the caret at grade");
    var viewport = view.editorPanel().selectedEditor().component().getViewport();
    viewport.setViewPosition(new Point(0, source.getHeight() - viewport.getHeight()));
    var marks = SwingUtilities.getAncestorOfClass(SourceChangeMarks.class, source);
    assertNotNull(marks);
    var marker = (JButton) named(marks, "sourceChangeMarker");
    assertNotNull(marker);
    assertEquals("Changed ↑", marker.getText());
    assertNull(view.unavailableReason("go.source-change"));

    click(view, marker);
    int level = source.getText().indexOf("level = " + PAD_LEVEL);
    var visible = viewport.getViewRect();
    var levelPosition = rect(source, level);
    assertTrue(
        visible.contains(levelPosition), "The new level is shown: " + levelPosition + visible);
    int caret = source.getCaretPosition();
    assertTrue(caret > GRADE_CARET && caret < level, "The caret moved to the printed pad");
    assertFalse(marker.isVisible());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theCaretLeavingEveryElementKeepsSolveAndTheSplit(Theme theme) throws Exception {
    var live =
        open(
            theme,
            text ->
                text.replace("fits = [berm]", "fits = [berm]\n  cut_slope = 1/2")
                    + "\n# site notes\n");
    var view = live.view();
    try {
      var source = edt(() -> view.editorPanel().selectedEditor().area());
      var solve = (JButton) edt(() -> named(view, "workspaceSolve"));
      awaitPublished(
          () -> solve.getParent().isVisible() && solve.getText().equals("Solve grade"),
          () -> solve.getText() + " / " + solve.getToolTipText(),
          "Solve grade to appear");
      // Replant has no site value, so its Remove explains the effect of clearing the override.
      SwingUtilities.invokeAndWait(() -> {
        var remove = (JButton) named(view.elementInspector(), "remove-replant--1");
        assertNotNull(remove);
        assertEquals("Remove", remove.getText());
        assertEquals(
            "Removes this value. Choose how to plant changed ground here. Leave blank to"
                + " follow Default replanting, except when clearing throughout the work"
                + " areas, which turns matching off.",
            remove.getToolTipText());
        var slope = (ValueSource) named(view.elementInspector(), "source-cut_slope--1-null");
        assertNotNull(slope);
        assertEquals(ValueSource.Source.HERE, slope.source());
        var reset = findAction(slope, "inspector.resetToSite");
        assertNotNull(reset);
        assertEquals("Reset to site value 1/3", reset.getAccessibleContext().getAccessibleName());
        assertEquals("Reset to site value 1/3", reset.getToolTipText());
      });
      var placed =
          edt(() -> {
            layout(view);
            return new Rectangle[] {
              bounds(solve, view), bounds(view.editorPanel(), view), bounds(view.view3dPane(), view)
            };
          });
      // The dock keeps the preview's room for a shape: a smaller minimum lets the split move.
      int previewMinimum = edt(() -> previewSlot(view).getMinimumSize().width);
      assertEquals(PaneLayout.minimumPreview(true), previewMinimum);
      SwingUtilities.invokeAndWait(() -> source.setCaretPosition(source.getDocument().getLength()));
      // The Inspector empties once the engine answers; the layout is checked after that.
      awaitPublished(
          () ->
              view.elementInspector().currentAddress() == null
                  && text(view.elementInspector()).contains("No element selected"),
          () -> text(view.elementInspector()),
          "the Inspector to empty");
      awaitRememberedSolve(view, solve, placed, previewMinimum);
      SwingUtilities.invokeAndWait(() -> {
        // Solve keeps targeting grade, the element last selected, as a run configuration does.
        assertTrue(solve.isVisible() && solve.getParent().isVisible());
        assertEquals("Solve grade", solve.getText());
        assertTrue(solve.isEnabled());
        assertEquals("Selects grade and solves it.", solve.getToolTipText());
        assertSolveLayout(view, solve, placed, previewMinimum);
      });
      ReviewScreenshotTest.shoot("caret-outside-elements", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> source.setCaretPosition(8));
      awaitPublished(
          () ->
              solve.isEnabled()
                  && "extension.earthworks.action.solve"
                      .equals(solve.getClientProperty("studio.actionId")),
          () -> solve.getText() + " / " + solve.getToolTipText(),
          "the selected Solve grade action after the caret returns");
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertEquals(placed[1], bounds(view.editorPanel(), view));
      });
    } finally {
      live.close();
    }
  }

  private static void awaitRememberedSolve(
      WorkspaceView view, JButton solve, Rectangle[] placed, int previewMinimum) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.selectedElementForTest());
      assertTrue(solve.isVisible() && solve.getParent().isVisible());
      assertEquals("Solve grade", solve.getText());
      if (!solve.isEnabled()) {
        assertEquals("Loading solve options for grade.", solve.getToolTipText());
        assertNull(solve.getClientProperty("studio.actionId"));
      }
      assertSolveLayout(view, solve, placed, previewMinimum);
    });
    awaitPublished(
        () ->
            solve.isEnabled()
                && "solve.last-element".equals(solve.getClientProperty("studio.actionId")),
        () -> solve.getText() + " / " + solve.getToolTipText(),
        "the remembered Solve grade action");
  }

  private static void assertSolveLayout(
      WorkspaceView view, JButton solve, Rectangle[] placed, int previewMinimum) {
    for (int pass = 0; pass < 4; pass++) layout(view);
    assertEquals(placed[0].getLocation(), bounds(solve, view).getLocation());
    assertEquals(placed[1], bounds(view.editorPanel(), view), "the editor stays put");
    assertEquals(placed[2], bounds(view.view3dPane(), view), "the preview stays put");
    assertEquals(previewMinimum, previewSlot(view).getMinimumSize().width);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aBowlWithoutAFloorSaysSoAndHelpIsNeverCut(Theme theme) throws Exception {
    var live = open(theme, text -> text.replace("shape = hill", "shape = bowl"));
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("berm"));
      awaitPublished(
          () -> text(view.elementInspector()).contains("Bowl floor not set"),
          () -> text(view.elementInspector()),
          "the bowl floor message");
      ReviewScreenshotTest.shoot(
          "bowl-floor-not-set-help", theme, view, WINDOW, () -> assertBowlHelp(view));
      ReviewScreenshotTest.shoot(
          "bowl-floor-not-set-help-compact",
          theme,
          view,
          new Dimension(960, 640),
          () -> assertBowlHelp(view));
    } finally {
      live.close();
    }
  }

  private static void assertBowlHelp(WorkspaceView view) {
    view.dockHost().showPane("inspector");
    for (int pass = 0; pass < 4; pass++) layout(view);
    assertEquals("inspector", view.dockHost().selectedTaskPane());
    var inspector = view.elementInspector();
    var row = named(inspector, "shape-facts-points--1");
    assertNotNull(row);
    assertTrue(text(row).contains("Bowl floor not set"), text(row));
    var shape = assertInstanceOf(DescribedMenu.class, named(inspector, "field-shape"));
    var target = shape.combo();
    var note = assertInstanceOf(Prose.class, named(inspector, "description-shape"));
    var footer = assertInstanceOf(Prose.class, named(inspector, "inspectorSettingHelp"));
    String description =
        "Choose whether to raise or lower the ground along a line or inside an outline.";
    assertEquals(description, note.getText());
    assertEquals(description, note.getAccessibleContext().getAccessibleName());
    var inspectorText = text(inspector);
    assertTrue(inspectorText.contains(description));
    assertEquals(inspectorText.indexOf(description), inspectorText.lastIndexOf(description));
    target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_ENTERED, 1, 0, 2, 2, 0, false));
    assertEquals("", footer.getText());
    assertNull(footer.getToolTipText());
    var visibleHelp = SwingUtilities.convertRectangle(note, new Rectangle(note.getSize()), target);
    target.scrollRectToVisible(new Rectangle(target.getSize()).union(visibleHelp));
    row.dispatchEvent(new MouseEvent(row, MouseEvent.MOUSE_ENTERED, 1, 0, 2, 2, 0, false));
    assertEquals(new ShapeId("points", -1, null), view.shapesForTest().hovered().orElseThrow());
    assertTrue(target.isFocusable() && target.isEnabled());
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .redispatchEvent(
            target,
            new FocusEvent(
                target, FocusEvent.FOCUS_GAINED, false, null, FocusEvent.Cause.TRAVERSAL_FORWARD));
    assertTrue(view.shapesForTest().hovered().isEmpty(), "Keyboard focus has reached the menu.");
    assertEquals("", footer.getText());
    assertEquals("Landform shape", target.getAccessibleContext().getAccessibleName());
    assertEquals(description, target.getToolTipText());
    assertEquals(
        description
            + " Lower ground inside an outline, with the deepest cut farthest from its edge.",
        target.getAccessibleContext().getAccessibleDescription());
    assertBowlHelpFits(target, note);
    var center = SwingUtilities.convertPoint(note, note.getWidth() / 2, note.getHeight() / 2, view);
    assertEquals(note, SwingUtilities.getDeepestComponentAt(view, center.x, center.y));
  }

  private static void assertBowlHelpFits(JComponent target, Prose note) {
    assertEquals(new Rectangle(target.getSize()), target.getVisibleRect(), "The menu fits.");
    assertTrue(note.isVisible());
    assertTrue(note.getWidth() > 0 && note.getWidth() <= note.getParent().getWidth());
    var metrics = note.getFontMetrics(note.getFont());
    assertTrue(metrics.stringWidth(note.getText()) > note.getWidth(), "The dock needs wrapping.");
    assertTrue(note.getHeight() >= 2 * metrics.getHeight(), "The note wraps: " + note.getBounds());
    assertTrue(note.getHeight() >= note.getPreferredSize().height, "All lines fit.");
    assertEquals(
        new Rectangle(note.getSize()), note.getVisibleRect(), "The whole note is visible.");
  }

  private static Rectangle rect(JTextComponent source, int offset) {
    try {
      return source.modelToView2D(offset).getBounds();
    } catch (BadLocationException e) {
      throw new AssertionError(e);
    }
  }

  /// The preview's side of the editor and preview split.
  private static Component previewSlot(WorkspaceView view) {
    Component slot = view.view3dPane();
    while (!(slot.getParent() instanceof JSplitPane)) slot = slot.getParent();
    return slot;
  }

  private static Rectangle bounds(Component component, Component root) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
  }

  private static String text(Component component) {
    if (component == null) return "<missing>";
    var out = new StringBuilder();
    collect(component, out);
    return out.toString().trim();
  }

  private static void collect(Component component, StringBuilder out) {
    if (!component.isVisible()) return;
    if (component instanceof JTextComponent text) out.append(text.getText()).append(" | ");
    else if (component instanceof JButton button)
      out.append("[").append(button.getText()).append("] ");
    else if (component instanceof JLabel label) out.append(label.getText()).append(" | ");
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, out);
  }

  private static JButton findAction(Component root, String id) {
    if (root instanceof JButton button && id.equals(button.getActionCommand())) return button;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findAction(child, id);
        if (found != null) return found;
      }
    return null;
  }

  private static void click(Container root, Component button) {
    assertNotNull(button);
    layout(root);
    layout(root);
    assertTrue(button.isVisible() && button.getWidth() > 0, () -> button.getName() + " is hidden");
    var point =
        SwingUtilities.convertPoint(button, button.getWidth() / 2, button.getHeight() / 2, root);
    var hit = SwingUtilities.getDeepestComponentAt(root, point.x, point.y);
    assertTrue(
        hit == button || SwingUtilities.isDescendingFrom(hit, button),
        () -> button.getName() + " is covered by " + hit);
    var local = SwingUtilities.convertPoint(root, point, hit);
    clickAt(hit, local.x, local.y);
  }

  private static void clickAt(Component hit, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      hit.dispatchEvent(new MouseEvent(hit, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static void awaitPublished(
      BooleanSupplier matches, Supplier<String> current, String expected) throws Exception {
    try {
      awaitState(matches, expected, 60);
    } catch (AssertionError timeout) {
      throw new AssertionError("Expected " + expected + ". Found: " + edt(current::get), timeout);
    }
  }
}
