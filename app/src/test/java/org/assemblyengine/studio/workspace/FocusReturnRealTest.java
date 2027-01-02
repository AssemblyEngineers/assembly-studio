package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.FocusEvent.Cause;
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// In the real workspace, switching views or leaving a surface that comes and goes (a prompt, a
/// banner, a notice or the run widget) leaves focus where the builder expects the next key to go.
class FocusReturnRealTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);

  @TempDir Path temporary;

  /// Keyboard focus with no window, as the platform moves it: a press on a control that takes focus
  /// on click moves focus there first, and when the focus owner is hidden, removed or disabled, the
  /// window moves focus on to its first control, the toolbar's site button, as AWT did in the live
  /// check.
  private static final class Platform extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants {
    private Component owner;
    private Container window;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    @Override
    public void grant(Component next) {
      grant(next, Cause.UNKNOWN);
    }

    private void grant(Component next, Cause cause) {
      var old = owner;
      if (old == next) return;
      owner = next;
      if (old != null)
        for (var listener : old.getFocusListeners())
          listener.focusLost(new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next, cause));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old, cause));
    }

    void traverseOnRemoval(Component component) {
      component.addHierarchyListener(event -> {
        if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0
            && owner == component
            && !shown(component)) grant(named(window, "workspaceSite"), Cause.TRAVERSAL_FORWARD);
      });
    }

    void type(char character) {
      redispatchEvent(
          owner, new KeyEvent(owner, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, character));
    }

    /// A mouse click: the press takes focus when the button asks for it, then the button acts.
    void click(AbstractButton button) {
      assertTrue(shown(button), () -> button.getText() + " is not on screen");
      assertTrue(
          button.isEnabled(),
          () -> button.getAccessibleContext().getAccessibleName() + ": " + button.getToolTipText());
      if (button.isRequestFocusEnabled() && button.isFocusable()) grant(button);
      button.doClick(0);
      settle();
    }

    void press(java.awt.event.KeyEvent key) {
      var dispatchers = getKeyEventDispatchers();
      if (dispatchers == null || dispatchers.stream().noneMatch(d -> d.dispatchKeyEvent(key)))
        SwingUtilities.processKeyBindings(key);
    }

    /// What the window does when the focus owner leaves the screen or is disabled.
    void settle() {
      if (owner != null && (!shown(owner) || !owner.isEnabled()))
        grant(named(window, "workspaceSite"));
    }

    private boolean shown(Component component) {
      for (var at = component; at != null; at = at.getParent()) {
        if (!at.isVisible()) return false;
        if (at == window) return true;
      }
      return false;
    }
  }

  private enum PickerInput {
    RETURN,
    CLICK
  }

  @ParameterizedTest
  @EnumSource(PickerInput.class)
  void choosingBenchIntervalTakesFocusAfterTheOverrideIsWritten(PickerInput input)
      throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    Files.writeString(
        FixtureSite.inAssembly(fixture.site(), "earthworks.ae"),
        "settings earthworks { bench_every = 6 }\n");
    var live = open(Theme.DARK, fixture);
    try {
      var inspector = live.view().elementInspector();
      var add = await(() -> (AbstractButton) named(inspector, "addSetting"), "Add setting");
      SwingUtilities.invokeAndWait(() -> chooseBenchInterval(live, add, input));
      until(
          () -> edt(() -> live.view().editorPanel().currentText().contains("bench_every = 6")),
          "the printed Bench interval override");
      until(
          () -> edt(() -> live.window().getFocusOwner() == named(inspector, "field-bench_every")),
          "focus on the written Bench interval");
      SwingUtilities.invokeAndWait(() -> {
        var field = (JTextField) live.window().getFocusOwner();
        assertEquals("6", field.getSelectedText());
        live.window().type('8');
        assertEquals("8", field.getText());
      });
    } finally {
      live.close();
    }
  }

  private static void chooseBenchInterval(Earthwork live, AbstractButton add, PickerInput input) {
    var view = live.view();
    var inspector = view.elementInspector();
    var window = live.window();
    assertEquals("6", ((JTextField) named(inspector, "field-bench_every")).getText());
    window.click(add);
    var search = (JTextField) named(inspector, "settingSearch");
    assertSame(search, window.getFocusOwner());
    search.setText("bench");
    if (input == PickerInput.RETURN) {
      window.traverseOnRemoval(search);
      window.press(new KeyEvent(search, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n'));
    } else {
      layout(view);
      var list = (JList<?>) named(inspector, "unsetSettings");
      var cell = list.getCellBounds(0, 0);
      window.grant(list);
      window.traverseOnRemoval(list);
      list.dispatchEvent(
          new MouseEvent(
              list,
              MouseEvent.MOUSE_CLICKED,
              0,
              0,
              cell.x + 2,
              cell.y + 2,
              1,
              false,
              MouseEvent.BUTTON1));
    }
    assertSame(named(view, "workspaceSite"), window.getFocusOwner());
  }

  private record Earthwork(Path site, WorkspaceView view, Platform window) {
    void close() throws Exception {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
    }

    JComponent editor() throws Exception {
      return edt(() -> view.editorPanel().selectedEditor().area());
    }

    /// Lets queued work run, as the window would before the next key, then settles focus.
    void flush() throws Exception {
      for (int pass = 0; pass < 3; pass++) {
        SwingUtilities.invokeAndWait(() -> {
          layout(view);
          window.settle();
        });
      }
    }
  }

  /// Area starts from the strip, Inspector, and command dispatch all end on the canvas.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void cancellingAreaLeavesFocusOnTheCanvas(Theme theme) throws Exception {
    var live = open(theme);
    try {
      var preview = edt(live.view()::view3dPane);
      var area =
          await(() -> toolStripButton(live.view(), preview, "Area"), "the Area tool, available");
      var drawing = new AreaDrawing(live, preview, area);
      for (var start : AreaStart.values()) {
        drawing.selectAreaFor(start);
        for (var exit : AreaExit.values()) {
          drawing.start(start);
          drawing.cancel(exit);
          drawing.checkFocusAfterCancel(start, exit, theme);
        }
      }
    } finally {
      live.close();
    }
  }

  private enum AreaStart {
    STRIP,
    INSPECTOR,
    COMMAND,
    REDRAW,
    HEIGHT
  }

  private enum AreaExit {
    BUTTON,
    CANVAS,
    CANVAS_BINDING,
    PROMPT,
    INSPECTOR
  }

  private record AreaDrawing(Earthwork live, View3dPane preview, AbstractButton area) {
    void selectAreaFor(AreaStart start) throws Exception {
      if (start == AreaStart.REDRAW || start == AreaStart.HEIGHT) {
        SwingUtilities.invokeAndWait(() ->
            assertTrue(
                live.view().elementInspector().revealAddress(new ShapeId("areas", 0, "box")),
                "Select Area 1 for " + start));
      }
    }

    void start(AreaStart start) throws Exception {
      var view = live.view();
      var action =
          switch (start) {
            case STRIP, INSPECTOR, COMMAND -> (String) area.getClientProperty("studio.actionId");
            case REDRAW -> "inspector.redraw";
            case HEIGHT -> "inspector.changeHeight";
          };
      // The cancelled tool is still finishing when its button comes back, and a start asked for
      // meanwhile does nothing. So the start goes in the same event that finds it available.
      SwingTestSignals.awaitState(
          () -> {
            if (view.unavailableReason(action) != null) return false;
            press(start, action);
            return true;
          },
          start + " to be available",
          60);
      SwingTestSignals.awaitState(
          () -> view.unavailableReason("tools.cancel") == null, start + " to start drawing", 60);
      try {
        SwingTestSignals.awaitState(
            () -> {
              var prompt = LiveSelectionTest.drawingPrompt(preview);
              return prompt != null && find(prompt, AbstractButton.class, "Cancel") != null;
            },
            "the prompt's Cancel after " + start,
            20);
      } catch (AssertionError missing) {
        throw new AssertionError(missing.getMessage() + ". " + edt(this::describePrompt), missing);
      }
      live.flush();
    }

    private String describePrompt() {
      var prompt = LiveSelectionTest.drawingPrompt(preview);
      var said = new StringBuilder("Prompt visible: " + (prompt != null && prompt.isVisible()));
      for (var id : List.of("tools.cancel", "tools.commit", "inspector.redraw"))
        said.append(", ").append(id).append(": ").append(live.view().unavailableReason(id));
      if (prompt != null)
        said.append(", saying: ")
            .append(prompt.getAccessibleContext().getAccessibleName())
            .append(" / ")
            .append(prompt.getAccessibleContext().getAccessibleDescription());
      return said.toString();
    }

    private void press(AreaStart start, String action) {
      var view = live.view();
      var window = live.window();
      switch (start) {
        case STRIP -> window.click(area);
        case INSPECTOR -> {
          var add = (AbstractButton) named(view.elementInspector(), "add-areas");
          assertNotNull(add);
          window.grant(add);
          add.doClick(0);
        }
        case COMMAND, REDRAW, HEIGHT -> {
          window.grant(view.editorPanel().selectedEditor().area());
          view.run(action);
        }
      }
    }

    void cancel(AreaExit exit) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        layout(live.view());
        var prompt = LiveSelectionTest.drawingPrompt(preview);
        var cancel = find(prompt, AbstractButton.class, "Cancel");
        assertNotNull(cancel, () -> exit + " needs the prompt's Cancel. " + describePrompt());
        assertFalse(cancel.isRequestFocusEnabled(), "Cancel never takes focus on click");
        if (exit == AreaExit.BUTTON) live.window().click(cancel);
        else escapeFrom(exit, cancel);
      });
      SwingTestSignals.awaitState(area::isEnabled, "Area to be available after " + exit, 60);
      live.flush();
    }

    private void escapeFrom(AreaExit exit, AbstractButton cancel) {
      Component target =
          switch (exit) {
            case PROMPT -> cancel;
            case INSPECTOR -> named(live.view().elementInspector(), "shape-areas-0-box");
            case CANVAS, CANVAS_BINDING -> preview.sliceView();
            case BUTTON -> throw new AssertionError(exit);
          };
      assertNotNull(target, exit.toString());
      var window = live.window();
      window.grant(target);
      var key = new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, (char) 27);
      if (exit == AreaExit.CANVAS_BINDING) assertTrue(SwingUtilities.processKeyBindings(key));
      else window.press(key);
    }

    void checkFocusAfterCancel(AreaStart start, AreaExit exit, Theme theme) throws Exception {
      var view = live.view();
      var window = live.window();
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(view.unavailableReason("tools.cancel"), "Cancel ended the drawing");
        if (exit == AreaExit.INSPECTOR) {
          assertSame(
              named(view.elementInspector(), "shape-areas-0-box"),
              window.getFocusOwner(),
              () -> start + " / " + exit + ": " + describe(window.getFocusOwner()));
          return;
        }
        assertSame(
            preview.sliceView(),
            window.getFocusOwner(),
            () -> start + " / " + exit + ": " + describe(window.getFocusOwner()));
        if (start == AreaStart.INSPECTOR && exit == AreaExit.BUTTON) {
          checkCanvasFocusRing(theme);
        }
        assertKeysDoNotRestartArea();
      });
    }

    private void checkCanvasFocusRing(Theme theme) {
      var window = live.window();
      var canvas = preview.sliceView();
      int width = canvas.getWidth(), height = canvas.getHeight();
      assertTrue(width > 4 && height > 4, "Canvas has room to show its focus");
      var image = paint(canvas);
      int ring = StudioTheme.color("focus-ring").getRGB();
      assertEquals(ring, image.getRGB(width / 2, 0), "Top focus edge");
      assertEquals(ring, image.getRGB(width / 2, height - 1), "Bottom focus edge");
      assertEquals(ring, image.getRGB(0, height / 2), "Left focus edge");
      assertEquals(ring, image.getRGB(width - 1, height / 2), "Right focus edge");
      window.grant(area);
      var unfocused = paint(canvas);
      assertNotEquals(ring, unfocused.getRGB(width / 2, 0), "Focus ring clears");
      window.grant(canvas);
      try {
        var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
        Files.createDirectories(output);
        ImageIO.write(
            image, "png", output.resolve("area-cancel-focus-" + theme.id() + ".png").toFile());
      } catch (IOException exception) {
        throw new UncheckedIOException(exception);
      }
    }

    private void assertKeysDoNotRestartArea() {
      var view = live.view();
      var window = live.window();
      var owner = window.getFocusOwner();
      for (int code : new int[] {KeyEvent.VK_SPACE, KeyEvent.VK_ENTER}) {
        for (int event : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED}) {
          window.press(
              new KeyEvent(
                  owner,
                  event,
                  System.currentTimeMillis(),
                  0,
                  code,
                  code == KeyEvent.VK_SPACE ? ' ' : '\n'));
        }
        assertNotNull(view.unavailableReason("tools.cancel"), "Keys must not restart Area");
      }
    }

    private static BufferedImage paint(Component component) {
      var image =
          new BufferedImage(
              component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_RGB);
      var graphics = image.createGraphics();
      try {
        component.printAll(graphics);
      } finally {
        graphics.dispose();
      }
      return image;
    }
  }

  @Test
  void finishingAHeightDrawingLeavesFocusOnTheCanvas() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      SwingUtilities.invokeAndWait(() ->
          assertTrue(
              view.elementInspector()
                  .revealAddress(
                      new org.assemblyengine.studio.shapes.ElementShapes.ShapeId(
                          "areas", 0, "box"))));
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        window.grant(view.editorPanel().selectedEditor().area());
        assertNull(view.unavailableReason("inspector.changeHeight"));
        view.run("inspector.changeHeight");
      });
      until(
          () -> edt(() -> view.unavailableReason("tools.commit") == null), "Height did not start");
      SwingUtilities.invokeAndWait(() -> view.run("tools.commit"));
      until(
          () -> edt(() -> view.unavailableReason("tools.cancel") != null), "Height did not finish");
      live.flush();
      SwingUtilities.invokeAndWait(
          () -> assertSame(view.view3dPane().sliceView(), window.getFocusOwner()));
    } finally {
      live.close();
    }
  }

  /// While drawing an area, coordinates appear when the pointer enters the canvas and clear when it
  /// leaves. The prompt stays in place so the Cancel button remains under the pointer.
  @Test
  void thePromptStaysPutAsThePointersCoordinatesComeAndGo() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      var preview = edt(view::view3dPane);
      var area = await(() -> toolStripButton(view, preview, "Area"), "the Area tool, available");
      SwingUtilities.invokeAndWait(() -> window.click(area));
      until(() -> edt(() -> view.unavailableReason("tools.cancel") == null), "Area did not start");
      until(
          () ->
              edt(() -> {
                var prompt = LiveSelectionTest.drawingPrompt(preview);
                var name =
                    prompt == null ? null : prompt.getAccessibleContext().getAccessibleName();
                return name != null && name.startsWith("Step 1 of 3");
              }),
          "the Area drawing never asked for its first corner");
      live.flush();
      // The pointer's coordinates appear under the canvas as it enters and go as it leaves for the
      // prompt; the prompt stays where it is, so a click aimed at Cancel lands on Cancel.
      int[] promptTop = new int[1];
      whenReadoutAvailable(
          preview,
          () -> {
            promptTop[0] = promptTop(view);
            var slice = preview.sliceView();
            assertFalse(pointerCoordinatesShown(preview), "No pointer yet");
            var pixel = slice.shapePixel(7.5, -60, 7.5);
            slice.dispatchEvent(
                new MouseEvent(
                    slice,
                    MouseEvent.MOUSE_MOVED,
                    1,
                    0,
                    (int) pixel[0],
                    (int) pixel[1],
                    0,
                    false,
                    MouseEvent.NOBUTTON));
            assertTrue(
                pointerCoordinatesShown(preview),
                () ->
                    "The pointer's coordinates show at "
                        + java.util.Arrays.toString(pixel)
                        + " in "
                        + slice.getSize()
                        + ": Y "
                        + ((javax.swing.JLabel) named(preview, "previewPointerY")).getText());
            assertEquals(
                promptTop[0], promptTop(view), "The prompt moved when the coordinates came");
          });
      ReviewScreenshotTest.shootEveryTheme("focus-prompt-pointer", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        var slice = preview.sliceView();
        slice.dispatchEvent(new MouseEvent(slice, MouseEvent.MOUSE_EXITED, 1, 0, -1, -1, 0, false));
        assertFalse(pointerCoordinatesShown(preview), "The coordinates went with the pointer");
        assertEquals(promptTop[0], promptTop(view), "The prompt moved when the coordinates went");
      });
    } finally {
      live.close();
    }
  }

  /// The focusable content of a hidden card hands the keys to the Render viewport, not to its
  /// Create plan button.
  @Test
  void switchingToRenderFromTheCanvasFocusesTheEmptyViewportNotItsAction() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      var preview = edt(view::view3dPane);
      SwingUtilities.invokeAndWait(() -> {
        layout(view);
        window.grant(preview.sliceView());
        var render = find(preview, AbstractButton.class, "Render");
        assertNotNull(render, "the Render tab");
        window.click(render);
      });
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        var owner = window.getFocusOwner();
        assertEquals(
            "No render to show",
            owner.getAccessibleContext().getAccessibleName(),
            () -> describe(owner));
      });
      ReviewScreenshotTest.shootEveryTheme("focus-render-viewport", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void renderWithoutAPlanLeavesTheEditorOrExplicitlyFocusedTabInCharge() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      var preview = edt(view::view3dPane);
      var editor = live.editor();
      var render =
          edt(() -> {
            var tab = find(preview, AbstractButton.class, "Render");
            assertNotNull(tab, "the Render tab");
            assertTrue(tab.isFocusable(), "Reachable with the keyboard");
            window.grant(editor);
            window.click(tab);
            return tab;
          });
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(ViewMode.RENDER, preview.mode());
        var create = named(preview.renders(), "renderEmptyAction");
        assertTrue(create.isVisible() && create.isEnabled() && create.isFocusable());
        assertSame(editor, window.getFocusOwner(), () -> describe(window.getFocusOwner()));
      });
      ReviewScreenshotTest.shootEveryTheme("focus-render-editor", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> preview.setMode(ViewMode.PLAN));
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        window.grant(editor);
        view.run("scene.mode-render");
      });
      live.flush();
      assertSame(editor, edt(window::getFocusOwner));
      SwingUtilities.invokeAndWait(() -> preview.setMode(ViewMode.PLAN));
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        window.grant(render);
        render.doClick(0);
      });
      live.flush();
      assertSame(render, edt(window::getFocusOwner));
    } finally {
      live.close();
    }
  }

  /// Clicking a World tree row reveals its source and keeps keyboard focus on the row, even when
  /// Studio must open the file. Enter moves focus to the editor.
  @Test
  void aSiteTreeRowKeepsTheKeysUntilEnter() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      SwingUtilities.invokeAndWait(() -> view.dockHost().showPane("site"));
      var tree = await(() -> siteTree(view), "the World tree");
      var berm =
          await(
              () -> {
                try {
                  return SiteTreeTest.path(tree, "element:bay.berm");
                } catch (AssertionError missing) {
                  return null;
                }
              },
              "berm in the World tree");
      SwingUtilities.invokeAndWait(() -> {
        window.grant(tree);
        tree.setSelectionPath(berm);
      });
      until(
          () ->
              edt(() -> {
                var area = view.editorPanel().selectedEditor().area();
                int line = area.getLineOfOffset(area.getCaretPosition());
                int start = area.getLineStartOffset(line);
                return area.getText(start, area.getLineEndOffset(line) - start)
                    .contains("landform berm");
              }),
          "the editor never showed berm");
      live.flush();
      SwingUtilities.invokeAndWait(
          () -> assertSame(tree, window.getFocusOwner(), () -> describe(window.getFocusOwner())));
      ReviewScreenshotTest.shootEveryTheme("focus-site-row", view, WINDOW);

      // A file not yet open opens in its own tab, and the keys stay on the row.
      var assembly = Path.of("bay/assembly.ae");
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(view.editorPanel().hasTab(assembly));
        tree.setSelectionPath(SiteTreeTest.path(tree, "file:" + assembly));
      });
      until(
          () -> edt(() -> assembly.equals(view.editorPanel().currentFile())),
          "bay/assembly.ae did not open");
      live.flush();
      SwingUtilities.invokeAndWait(
          () -> assertSame(tree, window.getFocusOwner(), () -> describe(window.getFocusOwner())));

      // Enter asks to go to the source.
      SwingUtilities.invokeAndWait(() ->
          tree.getActionMap()
              .get("activateSiteRow")
              .actionPerformed(new java.awt.event.ActionEvent(tree, 0, "enter")));
      live.flush();
      SwingUtilities.invokeAndWait(() ->
          assertSame(
              view.editorPanel().selectedEditor().area(),
              window.getFocusOwner(),
              () -> describe(window.getFocusOwner())));
    } finally {
      live.close();
    }
  }

  private static javax.swing.JTree siteTree(Component root) {
    if (root instanceof javax.swing.JTree tree
        && "World tree".equals(tree.getAccessibleContext().getAccessibleName())) return tree;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = siteTree(child);
        if (found != null) return found;
      }
    return null;
  }

  /// Where the drawing prompt's top edge sits in the window, after the window's layout.
  private static int promptTop(WorkspaceView view) {
    for (int pass = 0; pass < 4; pass++) layout(view);
    var prompt = LiveSelectionTest.drawingPrompt(view.view3dPane());
    assertNotNull(prompt);
    assertTrue(prompt.isVisible(), "The drawing prompt shows");
    return SwingUtilities.convertPoint(prompt, 0, 0, view).y;
  }

  private static boolean pointerCoordinatesShown(Component preview) {
    for (int pass = 0; pass < 2; pass++) layout((Container) preview);
    var coordinates = named(preview, "previewPointerCoordinates");
    for (var at = coordinates; at != null; at = at.getParent()) if (!at.isVisible()) return false;
    return coordinates != null;
  }

  private static String hidden(Component preview) {
    var said = new StringBuilder();
    for (var at = named(preview, "previewPointerCoordinates"); at != null; at = at.getParent())
      if (!at.isVisible())
        said.append(at.getClass().getSimpleName()).append(' ').append(at.getName()).append("; ");
    var prompt = LiveSelectionTest.drawingPrompt(preview);
    return said
        + (prompt == null ? "no prompt" : prompt.getAccessibleContext().getAccessibleName())
        + "; on screen: "
        + shownText(preview);
  }

  private static List<String> shownText(Component at) {
    if (!at.isVisible()) return List.of();
    var said = new java.util.ArrayList<String>();
    var text =
        switch (at) {
          case javax.swing.JLabel label -> label.getText();
          case javax.swing.AbstractButton button -> button.getText();
          case javax.swing.text.JTextComponent area -> area.getText();
          default -> null;
        };
    if (text != null && !text.isBlank()) said.add(text);
    if (at instanceof Container nested)
      for (var child : nested.getComponents()) said.addAll(shownText(child));
    return said;
  }

  // A progress or diagnostic notice owns the footer until it finishes. Wait for the ordinary
  // readout before moving the pointer, but still assert coordinate visibility immediately.
  private static void whenReadoutAvailable(Component preview, Runnable action) throws Exception {
    var done = new java.util.concurrent.CompletableFuture<Void>();
    var timer = new javax.swing.Timer(20, null);
    timer.addActionListener(event -> {
      var coordinates = named(preview, "previewPointerCoordinates");
      if (coordinates == null) return;
      for (var at = coordinates.getParent(); at != null; at = at.getParent())
        if (!at.isVisible()) return;
      timer.stop();
      try {
        action.run();
        done.complete(null);
      } catch (Throwable failure) {
        done.completeExceptionally(failure);
      }
    });
    SwingUtilities.invokeAndWait(timer::start);
    try {
      done.get(60, TimeUnit.SECONDS);
    } catch (java.util.concurrent.TimeoutException never) {
      throw new AssertionError("The readout never showed: " + edt(() -> hidden(preview)), never);
    } finally {
      SwingUtilities.invokeAndWait(timer::stop);
    }
  }

  /// Reload from disk and Keep my version, clicked in the editor's banner: focus stays in the
  /// editor, where the builder was typing. Reached with Tab, the banner gives focus back to the
  /// editor when it closes.
  @Test
  void theChangedOnDiskBannersAnswersLeaveFocusInTheEditor() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      var grade = live.site().resolve(EarthworksWorkspaceFixture.WORLD_DESIGN);
      String original = Files.readString(grade);
      var editor = live.editor();

      // Reload from disk, by click.
      var reload = changedOnDisk(live, original, "\n# typed\n", "\n# outside one\n", "Reload");
      SwingUtilities.invokeAndWait(() -> {
        window.grant(editor);
        window.click(reload);
      });
      until(() -> edt(() -> named(view, "editorDiskChanged") == null), "Reload kept the banner");
      live.flush();
      SwingUtilities.invokeAndWait(
          () -> assertSame(editor, window.getFocusOwner(), () -> describe(window.getFocusOwner())));
      ReviewScreenshotTest.shootEveryTheme("focus-banner-reloaded", view, WINDOW);

      // Keep my version, by click.
      var keep = changedOnDisk(live, original, "\n# typed again\n", "\n# outside two\n", "Keep");
      SwingUtilities.invokeAndWait(() -> {
        window.grant(editor);
        window.click(keep);
      });
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        assertNull(named(view, "editorDiskChanged"), "Keep my version took the banner away");
        assertSame(editor, window.getFocusOwner(), () -> describe(window.getFocusOwner()));
      });

      // Keep my version reached with Tab from the editor, then pressed with Space.
      var tabbed =
          changedOnDisk(live, original, "\n# typed thrice\n", "\n# outside three\n", "Keep");
      SwingUtilities.invokeAndWait(() -> {
        window.grant(editor);
        window.grant(tabbed);
        var panel = view.editorPanel();
        panel.refreshTab(panel.current());
        window.settle();
        assertSame(tabbed, window.getFocusOwner());
        tabbed.doClick(0);
        window.settle();
      });
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        assertNull(named(view, "editorDiskChanged"));
        assertSame(editor, window.getFocusOwner(), () -> describe(window.getFocusOwner()));
      });
      ReviewScreenshotTest.shootEveryTheme("focus-banner-kept", view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// The Undo beside an Inspector edit's message in the status line, clicked while the builder is
  /// in the editor: the edit is undone and focus stays in the editor.
  @Test
  void aNoticesActionLeavesFocusWhereItWas() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      String before = edt(() -> view.editorPanel().selectedEditor().area().getText());
      var field =
          await(
              () -> (JTextField) named(view.elementInspector(), "field-cut_slope"),
              "the cut slope field");
      SwingUtilities.invokeAndWait(() -> {
        window.grant(field);
        field.setText("3/4");
        field.postActionEvent();
      });
      until(
          () ->
              edt(() -> view.editorPanel().selectedEditor().area().getText())
                  .contains("cut_slope = 3/4"),
          "the edit was not written");
      var undo =
          await(
              () -> {
                var link = (AbstractButton) named(view.statusBar(), "statusRecovery");
                return link != null && link.isVisible() && "Undo".equals(link.getText())
                    ? link
                    : null;
              },
              "the Undo beside the message");
      var editor = live.editor();
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(undo.isRequestFocusEnabled(), "Undo never takes focus on click");
        window.grant(editor);
        window.click(undo);
      });
      until(
          () -> before.equals(edt(() -> view.editorPanel().selectedEditor().area().getText())),
          "Undo did not undo the edit");
      live.flush();
      SwingUtilities.invokeAndWait(
          () -> assertSame(editor, window.getFocusOwner(), () -> describe(window.getFocusOwner())));
      ReviewScreenshotTest.shootEveryTheme("focus-notice-undo", view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Starting a solve from the run control leaves focus with the editor through run status changes
  /// when the editor had focus at activation.
  @Test
  void startingASolveLeavesFocusWhereItWas() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      observeSolve(live, solveButton(view), live.editor(), SolveActivation.CLICK);
      ReviewScreenshotTest.shootEveryTheme("focus-solve-started", view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Solve reached with Tab and pressed with Space: focus stays on Solve while it can be pressed,
  /// and goes back to the editor the builder came from once it cannot.
  @Test
  void aSolveReachedWithTabGivesFocusBackOnceItCannotBePressed() throws Exception {
    var live = open(Theme.DARK);
    try {
      observeSolve(live, solveButton(live.view()), live.editor(), SolveActivation.FOCUSED);
    } finally {
      live.close();
    }
  }

  private enum SolveActivation {
    CLICK,
    FOCUSED
  }

  private static void observeSolve(
      Earthwork live, AbstractButton solve, Component editor, SolveActivation activation)
      throws Exception {
    var window = live.window();
    var view = live.view();
    var seen = new ArrayList<String>();
    var priorRuns =
        edt(() -> {
          var prior = view.runLog().runs();
          window.grant(editor);
          if (activation == SolveActivation.CLICK) {
            assertFalse(solve.isRequestFocusEnabled(), "Solve never takes focus on click");
            window.click(solve);
          } else {
            window.grant(solve);
            solve.doClick(0);
            window.settle();
          }
          recordSolveFocus(live, solve, editor, activation, seen);
          return prior;
        });
    SolvePreviewSteps.start(view);
    // The Run pane records the terminal solver result before Review finishes presenting it.
    SwingTestSignals.awaitState(
        () -> {
          layout(view);
          window.settle();
          recordSolveFocus(live, solve, editor, activation, seen);
          return !proposals(view.proposals()).busy()
              && view.runLog().runs().stream()
                  .anyMatch(
                      run -> !priorRuns.contains(run) && run.title().startsWith("Solver job "));
        },
        "a new solver report and settled Review after " + activation,
        20);
    live.flush();
    SwingUtilities.invokeAndWait(() -> {
      recordSolveFocus(live, solve, editor, activation, seen);
      assertTrue(seen.size() > 1, "The solve widget did not change: " + seen);
    });
  }

  private static void recordSolveFocus(
      Earthwork live,
      AbstractButton solve,
      Component editor,
      SolveActivation activation,
      List<String> seen) {
    var owner = live.window().getFocusOwner();
    if (activation == SolveActivation.CLICK) {
      assertSame(editor, owner, () -> describe(owner));
    } else {
      boolean pressable = solve.isEnabled();
      assertTrue(
          owner == editor || owner == solve && pressable,
          () -> "Solve " + (pressable ? "can" : "cannot") + " be pressed and " + describe(owner));
    }
    var step =
        (owner == solve ? "on Solve: " : "in the editor: ")
            + solve.getAccessibleContext().getAccessibleName();
    if (seen.isEmpty() || !seen.getLast().equals(step)) seen.add(step);
  }

  /// Makes the open tab differ from its file on disk and returns the banner's button whose label
  /// starts with `answer`.
  private static AbstractButton changedOnDisk(
      Earthwork live, String original, String typed, String outside, String answer)
      throws Exception {
    var view = live.view();
    var grade = live.site().resolve(EarthworksWorkspaceFixture.WORLD_DESIGN);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().setText(original + typed));
    Files.writeString(grade, original + outside);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().followDisk());
    return await(
        () -> {
          var banner = named(view, "editorDiskChanged");
          if (banner == null) return null;
          layout(view);
          var button = find(banner, AbstractButton.class, answer);
          if (button != null) assertFalse(button.isRequestFocusEnabled(), answer);
          return button;
        },
        "the changed on disk banner");
  }

  private static AbstractButton solveButton(WorkspaceView view) throws Exception {
    return await(
        () -> {
          var solve = (AbstractButton) named(view, "workspaceSolve");
          return solve != null && solve.isEnabled() && solve.getText().startsWith("Solve ")
              ? solve
              : null;
        },
        "Solve bay.grade in the run widget");
  }

  private static AbstractButton toolStripButton(
      WorkspaceView view, Component preview, String title) {
    if (preview instanceof AbstractButton button
        && button.getName() != null
        && button.getName().startsWith("extension-action-")
        && title.equals(button.getAccessibleContext().getAccessibleName())
        && button.getClientProperty("studio.actionId") instanceof String id
        && view.unavailableReason(id) == null) return button;
    if (preview instanceof Container container)
      for (var child : container.getComponents()) {
        var found = toolStripButton(view, child, title);
        if (found != null) return found;
      }
    return null;
  }

  /// The first shown button whose text starts with `label`.
  private static <T extends AbstractButton> T find(Component root, Class<T> type, String label) {
    if (root == null || !root.isVisible()) return null;
    if (type.isInstance(root)
        && type.cast(root).getText() != null
        && type.cast(root).getText().startsWith(label)) return type.cast(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type, label);
        if (found != null) return found;
      }
    return null;
  }

  private static String describe(Component owner) {
    if (owner == null) return "nothing has focus";
    var text = owner instanceof AbstractButton button ? " \"" + button.getText() + "\"" : "";
    return "focus is on " + owner.getClass().getSimpleName() + " " + owner.getName() + text;
  }

  private Earthwork open(Theme theme) throws Exception {
    return open(theme, EarthworksWorkspaceFixture.copy(temporary));
  }

  private static Earthwork open(Theme theme, EarthworksWorkspaceFixture fixture) throws Exception {
    var model = fixture.world();
    var window = new Platform();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var workspace =
              WorkspaceView.of(model)
                  .changeTheme(t -> {})
                  .preferences(fixture.preferences())
                  .build();
          window.window = workspace;
          InspectorTestHooks.focusRequest(workspace.elementInspector(), window::grant);
          DrawingTestHooks.focusRequest(workspace.toolsForTest(), window::grant);
          return workspace;
        });
    var live = new Earthwork(fixture.site(), view, window);
    try {
      loadEarthwork(view, (LanguageServerSession) model.lsp(), fixture);
      return live;
    } catch (Exception | Error failure) {
      try {
        live.close();
      } catch (Exception | Error cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  private static void loadEarthwork(
      WorkspaceView view, LanguageServerSession engine, EarthworksWorkspaceFixture fixture)
      throws Exception {
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().open(EarthworksWorkspaceFixture.WORLD_DESIGN, 1, 1));
    EngineWaits.awaitResponsive(engine, 60);
    fixture.worldInputs().select(engine);
    EarthworksWorkspaceFixture.awaitWorldGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("bay.grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    SwingTestSignals.awaitState(
        () -> view.elementInspector().currentAddress() != null, "grade to become current", 60);
    SwingUtilities.invokeAndWait(() -> {
      // The task slot starts with Site at this width. The drawing checks use Inspector.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private interface Probe<T> {
    T get() throws Exception;
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private static <T> T await(Probe<T> probe, String what) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (true) {
      var found = edt(probe::get);
      if (found != null) return found;
      if (System.nanoTime() >= deadline) fail("Never found " + what);
      Thread.sleep(20);
    }
  }

  private static void until(Condition condition, String message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message);
      Thread.sleep(20);
    }
  }
}
