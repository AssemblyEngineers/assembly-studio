package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.ValueSource;
import org.assemblyengine.studio.view3d.ViewMode;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises source navigation, layout and Inspector help in Studio with the real engine and an
/// Earthworks site.
class R10EditorLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final String WIDER =
      "The change is wider than the editor. Turn on soft wrap to see all of it.";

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

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aChangeWiderThanTheEditorShowsItsStartThenOffersSoftWrap(Theme theme) throws Exception {
    // A long comment gives the narrow editor room to scroll sideways.
    var live = open(theme, text -> text + "# " + "wide ".repeat(300) + "\n");
    var view = live.view();
    try {
      var change = addWidePad(view);
      SwingUtilities.invokeAndWait(change::assertOffscreenMarker);
      ReviewScreenshotTest.shoot("r10-source-change-wide-offscreen", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> click(view, change.marker()));
      SwingUtilities.invokeAndWait(change::assertStartAndWrapOffer);
      ReviewScreenshotTest.shoot("r10-source-change-wide-start", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> click(view, change.marker()));
      awaitState(change::wholeChangeVisible, "the wrapped change to be fully visible");
      SwingUtilities.invokeAndWait(change::assertWrappedChange);

      StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
      assertTrue(
          new StudioPreferences(temporary.resolve("state/preferences.properties"))
              .sourceSoftWrap(live.root()));
      ReviewScreenshotTest.shoot("r10-source-change-wide-wrapped", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static WideChange addWidePad(WorkspaceView view) throws Exception {
    var editor = edt(() -> view.editorPanel().selectedEditor());
    var source = edt(editor::area);
    var viewport = edt(() -> editor.component().getViewport());
    SwingUtilities.invokeAndWait(() -> narrowSource(view, viewport));
    var before = edt(source::getText);
    addPad(view, source, 8);
    return edt(() -> {
      var changed = ChangedOffsets.between(before, source.getText());
      var marks =
          (SourceChangeMarks) SwingUtilities.getAncestorOfClass(SourceChangeMarks.class, source);
      assertNotNull(marks);
      var marker = (JButton) named(marks, "sourceChangeMarker");
      assertNotNull(marker);
      var focused = new AtomicReference<Component>();
      marks.focusRequest(focused::set);
      return new WideChange(view, source, viewport, marker, changed, focused);
    });
  }

  private static void narrowSource(WorkspaceView view, JViewport viewport) {
    // The engine prints a fixed-width pad. Narrow the editor below that width.
    for (var parent = viewport.getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof JSplitPane split
          && split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
          && SwingUtilities.isDescendingFrom(viewport, split.getLeftComponent())) {
        split.setDividerLocation(360);
        break;
      }
    }
    for (int pass = 0; pass < 4; pass++) layout(view);
  }

  private record ChangedOffsets(int first, int last) {
    static ChangedOffsets between(String before, String after) {
      assertFalse(before.equals(after), "the engine must write a source change");
      int start = 0;
      int shared = Math.min(before.length(), after.length());
      while (start < shared && before.charAt(start) == after.charAt(start)) start++;
      int end = after.length();
      for (int kept = before.length();
          kept > start && end > start && before.charAt(kept - 1) == after.charAt(end - 1);
          kept--) end--;
      return new ChangedOffsets(start, end);
    }
  }

  private record WideChange(
      WorkspaceView view,
      RSyntaxTextArea source,
      JViewport viewport,
      JButton marker,
      ChangedOffsets offsets,
      AtomicReference<Component> focused) {

    void assertOffscreenMarker() {
      layout(view);
      viewport.setViewPosition(new Point());
      var span = changedSpan();
      assertTrue(
          span.width + StudioTheme.px("space-16") > viewport.getWidth(),
          "The pad must be wider than the editor: " + span + " in " + viewport.getSize());
      assertEquals(8, source.getCaretPosition());
      assertTrue(marker.isVisible());
      assertEquals("Changed →", marker.getText());
      assertNull(view.unavailableReason("go.source-change"));
    }

    void assertStartAndWrapOffer() {
      var visible = viewport.getViewRect();
      var opening = rect(source, offsets.first());
      assertTrue(visible.contains(opening), "The start is shown: " + opening + visible);
      assertEquals(StudioTheme.px("space-16"), opening.x - visible.x, "The start has a margin");
      assertEquals(offsets.first(), source.getCaretPosition(), "The caret is at the change");
      assertSame(source, focused.get(), "Focus is in the editor");
      assertTrue(marker.isVisible());
      assertEquals("Turn on soft wrap", marker.getText());
      assertEquals("Turn on soft wrap", marker.getAccessibleContext().getAccessibleName());
      assertEquals("view.soft-wrap-source", marker.getClientProperty("studio.actionId"));
      assertEquals(WIDER, view.unavailableReason("go.source-change"));
      assertFalse(wrapped());
    }

    boolean wholeChangeVisible() {
      return wrapped() && viewport.getViewRect().contains(changedSpan()) && !marker.isVisible();
    }

    void assertWrappedChange() {
      assertTrue(wrapped());
      assertTrue(view.isActionSelected("view.soft-wrap-source"));
      var visible = viewport.getViewRect();
      assertTrue(
          visible.contains(changedSpan()), "The whole change is shown: " + changedSpan() + visible);
      assertFalse(marker.isVisible());
      assertEquals(offsets.first(), source.getCaretPosition());
    }

    private boolean wrapped() {
      return source.getLineWrap();
    }

    private Rectangle changedSpan() {
      return span(source, offsets.first(), offsets.last());
    }
  }

  /// A change across wrapped rows is offered and revealed even when it starts below the viewport.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aWrappedChangeRunningPastTheEditorIsShownWhole(Theme theme) throws Exception {
    var live = open(theme, text -> "# site notes\n".repeat(60) + text);
    var view = live.view();
    try {
      var source = edt(() -> view.editorPanel().selectedEditor().area());
      var viewport = edt(() -> view.editorPanel().selectedEditor().component().getViewport());
      SwingUtilities.invokeAndWait(() -> view.run("view.soft-wrap-source"));
      assertTrue(edt(source::getLineWrap));
      var before = edt(source::getText);
      // Inside grade's first line, below the notes.
      int caret = before.indexOf("earthwork grade") + 8;
      addPad(view, source, caret);
      var after = edt(source::getText);
      int start = 0;
      while (before.charAt(start) == after.charAt(start)) start++;
      int end = after.length();
      for (int kept = before.length();
          kept > start && end > start && before.charAt(kept - 1) == after.charAt(end - 1);
          kept--) end--;
      int first = start;
      int last = end;
      var marker =
          (JButton)
              edt(() ->
                  named(
                      SwingUtilities.getAncestorOfClass(SourceChangeMarks.class, source),
                      "sourceChangeMarker"));
      var focused = new AtomicReference<Component>();
      SwingUtilities.invokeAndWait(() ->
          ((SourceChangeMarks) SwingUtilities.getAncestorOfClass(SourceChangeMarks.class, source))
              .focusRequest(focused::set));
      SwingUtilities.invokeAndWait(() -> {
        layout(view);
        var opening = rect(source, first);
        var span = span(source, first, last);
        assertTrue(span.height > opening.height, "The change wraps: " + span + opening);
        // Only the change's first row shows, at the bottom of the editor.
        viewport.setViewPosition(new Point(0, opening.y + opening.height - viewport.getHeight()));
        var visible = viewport.getViewRect();
        assertTrue(visible.contains(opening), "The first row shows: " + opening + visible);
        assertFalse(visible.contains(span), "The rest runs past the editor");
        assertTrue(marker.isVisible());
        assertEquals("Changed ↓", marker.getText());
        assertNull(view.unavailableReason("go.source-change"));
      });
      ReviewScreenshotTest.shoot("r11-source-change-wrapped-offscreen", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> click(view, marker));
      SwingUtilities.invokeAndWait(() -> {
        var visible = viewport.getViewRect();
        assertTrue(
            visible.contains(span(source, first, last)),
            "The whole change is shown: " + span(source, first, last) + visible);
        assertFalse(marker.isVisible());
        assertEquals(
            "No source change is outside the editor view.",
            view.unavailableReason("go.source-change"));
        assertEquals(first, source.getCaretPosition(), "The caret is at the change");
        assertSame(source, focused.get(), "Focus is in the editor");
        assertTrue(source.getLineWrap());
      });
      ReviewScreenshotTest.shoot("r11-source-change-wrapped-shown", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Adds a pad at 9, 9 to 10, 10 through Add pad and the Top view, with the caret left at an
  /// offset inside grade.
  private static void addPad(WorkspaceView view, JTextComponent source, int caret)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      source.setCaretPosition(caret);
      click(view, named(view.elementInspector(), "add-pads"));
    });
    awaitState(() -> view.unavailableReason("tools.cancel") == null, "Add pad drawing", 60);
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.view3dPane().sliceView();
      slice.setLayerY(-56);
      for (int[] cell : new int[][] {{9, 9}, {10, 10}}) {
        var pixel = slice.placementPixel(cell[0], -56, cell[1]);
        clickAt(slice, (int) pixel[0], (int) pixel[1]);
      }
    });
    awaitState(
        () -> {
          var slice = view.view3dPane().sliceView();
          var pixel = slice.placementPixel(9, -56, 9);
          var surface = slice.levelCell((int) pixel[0], (int) pixel[1], null);
          return surface != null && surface.y() == -61;
        },
        "the fixture's ground surface in Top",
        60);
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.view3dPane().sliceView();
      var pixel = slice.placementPixel(9, -56, 9);
      clickAt(slice, (int) pixel[0], (int) pixel[1]);
    });
    awaitState(() -> view.unavailableReason("tools.commit") == null, "checked pad level", 60);
    SwingUtilities.invokeAndWait(() -> view.run("tools.commit"));
    awaitPublished(
        () -> source.getText().contains("level = -61"), source::getText, "the written pad");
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
          () -> solve.isVisible() && solve.getText().equals("Solve grade"),
          solve::getText,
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
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        // Solve keeps targeting grade, the element last selected, as a run configuration does.
        assertTrue(solve.isVisible() && solve.getParent().isVisible());
        assertEquals("Solve grade", solve.getText());
        assertTrue(solve.isEnabled());
        assertEquals("Selects grade and solves it.", solve.getToolTipText());
        assertEquals(placed[0].getLocation(), bounds(solve, view).getLocation());
        assertEquals(placed[1], bounds(view.editorPanel(), view), "the editor stays put");
        assertEquals(placed[2], bounds(view.view3dPane(), view), "the preview stays put");
        assertEquals(previewMinimum, previewSlot(view).getMinimumSize().width);
      });
      ReviewScreenshotTest.shoot("r10-caret-outside-elements", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> source.setCaretPosition(8));
      awaitPublished(
          () -> "Solve grade".equals(solve.getText()),
          solve::getText,
          "Solve grade after the caret returns");
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertEquals(placed[1], bounds(view.editorPanel(), view));
      });
    } finally {
      live.close();
    }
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
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        var row = named(view.elementInspector(), "shape-facts-points--1");
        if (row != null) assertTrue(text(row).contains("Bowl floor not set"), text(row));
        var shape = (DescribedMenu<?>) named(view.elementInspector(), "field-shape");
        assertNotNull(shape);
        var target = shape.combo();
        target.dispatchEvent(
            new MouseEvent(target, MouseEvent.MOUSE_ENTERED, 1, 0, 2, 2, 0, false));
        for (int pass = 0; pass < 4; pass++) layout(view);
        var help = (JTextArea) named(view.elementInspector(), "inspectorSettingHelp");
        assertTrue(help.isShowing() || help.isVisible());
        assertTrue(help.getText().startsWith("Choose whether to raise or lower"), help.getText());
        var metrics = help.getFontMetrics(help.getFont());
        assertTrue(
            metrics.stringWidth(help.getText()) > help.getWidth(),
            "The help is longer than one line at the dock's width");
        assertTrue(
            help.getHeight() >= 2 * metrics.getHeight(), "The help wraps: " + help.getBounds());
        assertTrue(help.getWidth() <= help.getParent().getWidth());
      });
      ReviewScreenshotTest.shoot("r10-bowl-floor-not-set-help", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static Rectangle rect(JTextComponent source, int offset) {
    try {
      return source.modelToView2D(offset).getBounds();
    } catch (javax.swing.text.BadLocationException e) {
      throw new AssertionError(e);
    }
  }

  private static Rectangle span(JTextComponent source, int first, int last) {
    return rect(source, first).union(rect(source, last));
  }

  /// The preview's side of the editor and preview split.
  private static Component previewSlot(WorkspaceView view) {
    Component slot = view.view3dPane();
    while (!(slot.getParent() instanceof javax.swing.JSplitPane)) slot = slot.getParent();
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
