package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// In the real workspace, switching views or leaving a surface that comes and goes (a prompt, a
/// banner, a notice or the run widget) leaves focus where the builder expects the next key to go.
class FocusReturnRealTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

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
      var old = owner;
      if (old == next) return;
      owner = next;
      if (old != null)
        for (var listener : old.getFocusListeners())
          listener.focusLost(new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old));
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

  /// Area starts from the strip, inspector, and command dispatch all end on the canvas.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void cancellingAreaLeavesFocusOnTheCanvas(Theme theme) throws Exception {
    var live = open(theme);
    var view = live.view();
    var window = live.window();
    try {
      var preview = edt(view::view3dPane);
      var area = await(() -> toolStripButton(view, preview, "Area"), "the Area tool, available");
      for (String start : List.of("strip", "inspector", "command", "redraw", "height")) {
        if (start.equals("redraw") || start.equals("height")) {
          SwingUtilities.invokeAndWait(() ->
              assertTrue(
                  view.elementInspector()
                      .revealAddress(
                          new org.assemblyengine.studio.shapes.ElementShapes.ShapeId(
                              "areas", 0, "box"))));
        }
        for (String exit : List.of("button", "canvas", "canvasBinding", "prompt", "inspector")) {
          SwingUtilities.invokeAndWait(() -> {
            if (start.equals("strip")) {
              window.click(area);
            } else if (start.equals("inspector")) {
              var add = (AbstractButton) named(view.elementInspector(), "add-areas");
              assertNotNull(add);
              window.grant(add);
              add.doClick(0);
            } else {
              window.grant(view.editorPanel().selectedEditor().area());
              var action =
                  switch (start) {
                    case "command" -> (String) area.getClientProperty("studio.actionId");
                    case "redraw" -> "inspector.redraw";
                    case "height" -> "inspector.changeHeight";
                    default -> throw new AssertionError(start);
                  };
              assertNull(view.unavailableReason(action), start);
              view.run(action);
            }
          });
          until(
              () -> edt(() -> view.unavailableReason("tools.cancel") == null),
              start + " did not start");
          live.flush();
          SwingUtilities.invokeAndWait(() -> {
            layout(view);
            var prompt = LiveSelectionTest.drawingPrompt(preview);
            var cancel = find(prompt, AbstractButton.class, "Cancel");
            assertNotNull(cancel, "the prompt's Cancel");
            assertFalse(cancel.isRequestFocusEnabled(), "Cancel never takes focus on click");
            if (exit.equals("button")) {
              window.click(cancel);
            } else {
              Component target =
                  switch (exit) {
                    case "prompt" -> cancel;
                    case "inspector" -> named(view.elementInspector(), "shape-areas-0-box");
                    default -> preview.sliceView();
                  };
              assertNotNull(target);
              window.grant(target);
              var key =
                  new java.awt.event.KeyEvent(
                      target,
                      java.awt.event.KeyEvent.KEY_PRESSED,
                      0,
                      0,
                      java.awt.event.KeyEvent.VK_ESCAPE,
                      (char) 27);
              if (exit.equals("canvasBinding")) assertTrue(SwingUtilities.processKeyBindings(key));
              else window.press(key);
            }
          });
          until(() -> edt(area::isEnabled), "Area remained unavailable after Cancel");
          live.flush();
          SwingUtilities.invokeAndWait(() -> {
            assertNotNull(view.unavailableReason("tools.cancel"), "Cancel ended the drawing");
            if (exit.equals("inspector")) {
              assertSame(
                  named(view.elementInspector(), "shape-areas-0-box"), window.getFocusOwner());
              return;
            }
            assertSame(
                preview.sliceView(),
                window.getFocusOwner(),
                () -> describe(window.getFocusOwner()));
            if (start.equals("inspector") && exit.equals("button")) {
              var canvas = preview.sliceView();
              int width = canvas.getWidth(), height = canvas.getHeight();
              assertTrue(width > 4 && height > 4, "Canvas has room to show its focus");
              var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
              var graphics = image.createGraphics();
              try {
                canvas.printAll(graphics);
              } finally {
                graphics.dispose();
              }
              int ring = StudioTheme.color("focus-ring").getRGB();
              assertEquals(ring, image.getRGB(width / 2, 0), "Top focus edge");
              assertEquals(ring, image.getRGB(width / 2, height - 1), "Bottom focus edge");
              assertEquals(ring, image.getRGB(0, height / 2), "Left focus edge");
              assertEquals(ring, image.getRGB(width - 1, height / 2), "Right focus edge");
              window.grant(area);
              var unfocused = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
              graphics = unfocused.createGraphics();
              try {
                canvas.printAll(graphics);
              } finally {
                graphics.dispose();
              }
              assertNotEquals(ring, unfocused.getRGB(width / 2, 0), "Focus ring clears");
              window.grant(canvas);
              try {
                var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
                Files.createDirectories(output);
                ImageIO.write(
                    image,
                    "png",
                    output.resolve("area-cancel-focus-" + theme.id() + ".png").toFile());
              } catch (java.io.IOException exception) {
                throw new java.io.UncheckedIOException(exception);
              }
            }
            var owner = window.getFocusOwner();
            for (int code :
                new int[] {java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.VK_ENTER}) {
              for (int event :
                  new int[] {
                    java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_RELEASED
                  }) {
                window.press(
                    new java.awt.event.KeyEvent(
                        owner,
                        event,
                        System.currentTimeMillis(),
                        0,
                        code,
                        code == java.awt.event.KeyEvent.VK_SPACE ? ' ' : '\n'));
              }
              assertNotNull(view.unavailableReason("tools.cancel"), "Keys must not restart Area");
            }
          });
        }
      }
    } finally {
      live.close();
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

  /// Blind round ten, workflow 2: during an Area drawing the pointer's coordinates appear under the
  /// canvas as it enters and go as it leaves for the prompt; the prompt stays where it is, so a
  /// click aimed at Cancel lands on Cancel.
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
      ReviewScreenshotTest.shootEveryTheme("r11-focus-prompt-pointer", view, WINDOW);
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
      ReviewScreenshotTest.shootEveryTheme("r12-focus-render-viewport", view, WINDOW);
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
      ReviewScreenshotTest.shootEveryTheme("r12-focus-render-editor", view, WINDOW);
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

  /// Blind round ten, workflow 9: a Site tree row, clicked, shows its source in the editor and
  /// keeps the keys on the row, for an open file and for one that opens; Enter goes to the source.
  @Test
  void aSiteTreeRowKeepsTheKeysUntilEnter() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      SwingUtilities.invokeAndWait(() -> view.dockHost().showPane("site"));
      var tree = await(() -> siteTree(view), "the Site tree");
      var berm =
          await(
              () -> {
                try {
                  return SiteTreeTest.path(tree, "element:berm");
                } catch (AssertionError missing) {
                  return null;
                }
              },
              "berm in the Site tree");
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
      ReviewScreenshotTest.shootEveryTheme("r11-focus-site-row", view, WINDOW);

      // A file not yet open opens in its own tab, and the keys stay on the row.
      var siteFile = edt(() -> SiteTreeTest.path(tree, "file:site.ae"));
      SwingUtilities.invokeAndWait(() -> tree.setSelectionPath(siteFile));
      until(
          () -> edt(() -> Path.of("site.ae").equals(view.editorPanel().currentFile())),
          "site.ae did not open");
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
        && "Site tree".equals(tree.getAccessibleContext().getAccessibleName())) return tree;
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
      done.get(15, TimeUnit.SECONDS);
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
      var grade = live.site().resolve("grade.ae");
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
      ReviewScreenshotTest.shootEveryTheme("r11-focus-banner-reloaded", view, WINDOW);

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
        tabbed.doClick(0);
        window.settle();
      });
      live.flush();
      SwingUtilities.invokeAndWait(() -> {
        assertNull(named(view, "editorDiskChanged"));
        assertSame(editor, window.getFocusOwner(), () -> describe(window.getFocusOwner()));
      });
      ReviewScreenshotTest.shootEveryTheme("r11-focus-banner-kept", view, WINDOW);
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
      ReviewScreenshotTest.shootEveryTheme("r11-focus-notice-undo", view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// R10-11: Solve grade, clicked while the builder is in the editor, starts the solve and focus
  /// stays in the editor for as long as the run widget changes, never Find action.
  @Test
  void startingASolveLeavesFocusWhereItWas() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      var editor = live.editor();
      var solve = solveButton(view);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(solve.isRequestFocusEnabled(), "Solve never takes focus on click");
        window.grant(editor);
        window.click(solve);
      });
      var widget = watchSolve(live, solve, editor);
      assertTrue(widget.size() > 1, "The solve never started: " + widget);
      ReviewScreenshotTest.shootEveryTheme("r11-focus-solve-started", view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Solve reached with Tab and pressed with Space: focus stays on Solve while it can be pressed,
  /// and goes back to the editor the builder came from once it cannot.
  @org.junit.jupiter.api.Test
  void aSolveReachedWithTabGivesFocusBackOnceItCannotBePressed() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var window = live.window();
    try {
      var editor = live.editor();
      var solve = solveButton(view);
      SwingUtilities.invokeAndWait(() -> {
        window.grant(editor);
        window.grant(solve);
        solve.doClick(0);
        window.settle();
      });
      var seen = new java.util.ArrayList<String>();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      while (System.nanoTime() < deadline) {
        live.flush();
        String step =
            edt(() -> {
              var owner = window.getFocusOwner();
              boolean pressable = solve.isEnabled();
              assertTrue(
                  owner == editor || owner == solve && pressable,
                  () ->
                      "Solve "
                          + (pressable ? "can" : "cannot")
                          + " be pressed and "
                          + describe(owner));
              return (owner == solve ? "on Solve: " : "in the editor: ")
                  + solve.getAccessibleContext().getAccessibleName();
            });
        if (seen.isEmpty() || !seen.getLast().equals(step)) seen.add(step);
        Thread.sleep(50);
      }
      assertTrue(seen.size() > 1, "The solve never started: " + seen);
    } finally {
      live.close();
    }
  }

  /// Watches the run widget for 20 seconds after a solve starts, asserting at every change that
  /// focus is still in `editor`, and returns what the widget said.
  private static List<String> watchSolve(Earthwork live, AbstractButton solve, Component editor)
      throws Exception {
    var window = live.window();
    var seen = new java.util.ArrayList<String>();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (System.nanoTime() < deadline) {
      live.flush();
      String standing =
          edt(() -> {
            assertSame(editor, window.getFocusOwner(), () -> describe(window.getFocusOwner()));
            return solve.getAccessibleContext().getAccessibleName();
          });
      if (seen.isEmpty() || !seen.getLast().equals(standing)) seen.add(standing);
      Thread.sleep(50);
    }
    return seen;
  }

  /// Makes the open tab differ from its file on disk and returns the banner's button whose label
  /// starts with `answer`.
  private static AbstractButton changedOnDisk(
      Earthwork live, String original, String typed, String outside, String answer)
      throws Exception {
    var view = live.view();
    var grade = live.site().resolve("grade.ae");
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
        "Solve grade in the run widget");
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
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to drive the full workspace");
    var site = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    var window = new Platform();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var workspace = new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
          window.window = workspace;
          workspace.elementInspector().focusRequest(window::grant);
          workspace.toolsForTest().focusRequest(window::grant);
          return workspace;
        });
    try {
      var engine = (LanguageServerSession) model.lsp();
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
      until(
          () ->
              engine.state() == LanguageServer.State.READY
                  || engine.state() == LanguageServer.State.PAUSED,
          "The fixture engine did not become ready: " + engine.state());
      try (var snapshots = Files.list(site.resolve(".ae/snapshots"));
          var registries = Files.list(site.resolve(".ae/registry"))) {
        engine
            .setContext(
                LanguageContext.Change.select(selector(snapshots.toList())),
                LanguageContext.Change.select(selector(registries.toList())))
            .get(60, TimeUnit.SECONDS);
      }
      until(
          () -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")),
          "The engine never listed grade");
      SwingUtilities.invokeAndWait(() -> {
        view.reveal("grade");
        view.view3dPane().setMode(ViewMode.PLAN);
      });
      until(
          () -> edt(() -> view.elementInspector().currentAddress() != null),
          "grade never became current");
      SwingUtilities.invokeAndWait(() -> {
        // At this width the task slot shows one pane, Site first; these checks work in
        // Inspector.
        view.dockHost().showPane("inspector");
        view.setSize(WINDOW);
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      return new Earthwork(site, view, window);
    } catch (Exception | Error failure) {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
      throw failure;
    }
  }

  private static String selector(List<Path> entries) {
    return entries.stream()
        .map(path -> path.getFileName().toString())
        .filter(name -> name.endsWith(".json"))
        .findFirst()
        .orElseThrow()
        .substring(0, 12);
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
