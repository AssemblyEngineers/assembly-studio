package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.currentEditor;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ToolCoordinateEntryTest {
  private static final Dimension WIDE = new Dimension(1440, 900);
  private static final Dimension NARROW = new Dimension(1280, 800);
  private static final Dimension COMPACT = new Dimension(960, 640);
  private static final String PENDING = "Submit the typed value or clear the field first.";
  private static final String INVALID =
      "Enter whole numbers for X, Y and Z within the coordinate range.";

  @TempDir Path temporary;

  @Test
  void theAreaCoordinateEntryFitsTheWorkspaceBeforeAndAfterResize() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var design = fixture.site().resolve(EarthworksWorkspaceFixture.DESIGN);
    var original = Files.readString(design);
    var previous = onEdt(KeyboardFocusManager::getCurrentKeyboardFocusManager);
    var focus = new Focus();
    SwingUtilities.invokeAndWait(() -> KeyboardFocusManager.setCurrentKeyboardFocusManager(focus));
    try {
      var model = DemoSite.openLocal(fixture.site());
      var view = fixture.open(Theme.LIGHT, model);
      try {
        loadArea(fixture, view, (LanguageServerSession) model.lsp(), focus);
        SwingUtilities.invokeAndWait(() -> typeFirstCorner(view, focus));
        ReviewScreenshotTest.shootEveryTheme("area-coordinate-entry", view, WIDE);
        SwingUtilities.invokeAndWait(() -> refuseAndResize(view, focus));
        ReviewScreenshotTest.shootEveryTheme("area-coordinate-validation", view, NARROW);
        SwingUtilities.invokeAndWait(() -> resizeCompact(view, focus));
        ReviewScreenshotTest.shootEveryTheme("area-coordinate-validation-compact", view, COMPACT);
        SwingUtilities.invokeAndWait(() -> {
          resize(view, NARROW);
          correctFirstCorner(view, focus);
          clickOppositeCorner(view);
          typeHeight(view, focus);
          assertEquals(original, currentEditor(view.editorPanel()).getText());
        });
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
      assertEquals(original, Files.readString(design));
    } finally {
      SwingUtilities.invokeAndWait(
          () -> KeyboardFocusManager.setCurrentKeyboardFocusManager(previous));
    }
  }

  private static void loadArea(
      EarthworksWorkspaceFixture fixture,
      WorkspaceView view,
      LanguageServerSession engine,
      Focus focus)
      throws Exception {
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    fixture.selectStoredInputs(engine);
    EarthworksWorkspaceFixture.awaitGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      DrawingTestHooks.focusRequest(view.toolsForTest(), focus::grant);
      view.editorPanel().open(EarthworksWorkspaceFixture.DESIGN, 1, 1);
      view.reveal("grade");
      view.dockHost().showPane("inspector");
    });
    awaitState(() -> view.elementInspector().currentAddress() != null, "grade selection", 60);
    SwingUtilities.invokeAndWait(() -> {
      view.run("scene.mode-render");
      assertEquals(ViewMode.RENDER, view.view3dPane().mode());
      // The reference workspace shares a narrow preview with both source and a task pane.
      var sizes = view.dockHost().sizes();
      view.dockHost().sizes(new PaneLayout.Sizes(sizes.left(), sizes.right(), .61, sizes.bottom()));
      resize(view, WIDE);
    });
    awaitState(
        () -> {
          var area = areaButton(view);
          return area != null
              && view.unavailableReason((String) area.getClientProperty("studio.actionId")) == null;
        },
        "enabled Area tool",
        60);
    SwingUtilities.invokeAndWait(() -> {
      var action = (String) areaButton(view).getClientProperty("studio.actionId");
      assertNull(view.unavailableReason(action));
      MenuBars.dispatch(view, action);
    });
    awaitState(() -> !view.toolsForTest().session().busy(), "Area tool startup", 15);
    SwingUtilities.invokeAndWait(() ->
        assertTrue(
            view.drawingGuide().contains("First corner"),
            () -> view.drawingGuide() + " / " + view.toolsForTest().session().notice()));
  }

  private static AbstractButton areaButton(WorkspaceView view) {
    return find(
        view.view3dPane(),
        AbstractButton.class,
        button ->
            "Area".equals(button.getAccessibleContext().getAccessibleName())
                && button.getName() != null
                && button.getName().startsWith("extension-action-"));
  }

  private static void typeFirstCorner(WorkspaceView view, Focus focus) {
    assertEquals(ViewMode.SCENE, view.view3dPane().mode());
    assertSame(view.view3dPane(), focus.getFocusOwner());
    focus.type(KeyEvent.VK_7, '7');
    var field = field(view);
    assertEquals("7", field.getText());
    assertEquals(PENDING, view.unavailableReason("tools.commit"));
    resize(view, WIDE);
    assertEntryFits(view, null);
    assertSame(field, focus.getFocusOwner());
  }

  private static void refuseAndResize(WorkspaceView view, Focus focus) {
    var field = field(view);
    focus.press(KeyEvent.VK_ENTER, '\n');
    assertEquals(INVALID, field.getAccessibleContext().getAccessibleDescription());
    resize(view, WIDE);
    assertEntryFits(view, INVALID);
    resize(view, NARROW);
    assertEntryFits(view, INVALID);
    var prompt = prompt(view);
    // The tool palette floats over the canvas, so the prompt spans the whole narrow preview.
    assertTrue(prompt.getWidth() <= 360, () -> "Narrow canvas width: " + prompt.getWidth());
    assertEquals("7", field.getText());
    assertEquals("7", field.getSelectedText());
    assertSame(field, focus.getFocusOwner());
    assertEquals(List.of(), view.toolsForTest().session().drawing());
  }

  private static void correctFirstCorner(WorkspaceView view, Focus focus) {
    var field = field(view);
    focus.press(KeyEvent.VK_ESCAPE, (char) 27);
    assertFalse(DrawingTestHooks.isOpen(field));
    assertSame(view.view3dPane(), focus.getFocusOwner());
    assertTrue(view.toolsForTest().session().drawing().isEmpty());
    focus.type(KeyEvent.VK_7, '7');
    focus.press(KeyEvent.VK_BACK_SPACE, '\b');
    assertEquals("", field.getText());
    assertTrue(DrawingTestHooks.isOpen(field));
    assertTrue(view.toolsForTest().session().drawing().isEmpty());
    field.setText("7,-63,7");
    focus.press(KeyEvent.VK_ENTER, '\n');
    assertEquals(List.of(new Point(7, -63, 7)), view.toolsForTest().session().drawing());
    assertFalse(DrawingTestHooks.isOpen(field));
    assertSame(view.view3dPane(), focus.getFocusOwner());
  }

  private static void resizeCompact(WorkspaceView view, Focus focus) {
    var camera = view.view3dPane().camera();
    resize(view, COMPACT);
    var field = field(view);
    assertEntryFits(view, INVALID);
    // The compact canvas is narrower than the refusal, so the refusal has to wrap to stay whole.
    var validation = find(prompt(view), Prose.class, prose -> INVALID.equals(prose.getText()));
    assertTrue(
        validation.getHeight() > validation.getFontMetrics(validation.getFont()).getHeight(),
        "the refusal wraps in a compact canvas");
    assertEquals(camera, view.view3dPane().camera());
    assertEquals("7", field.getSelectedText());
    assertSame(field, focus.getFocusOwner());
    assertTrue(view.toolsForTest().session().drawing().isEmpty());
  }

  private static void clickOppositeCorner(WorkspaceView view) {
    view.run("scene.mode-plan");
    var slice = view.view3dPane().sliceView();
    slice.setLayerY(-60);
    resize(view, NARROW);
    var pixel = slice.placementPixel(9, -63, 9);
    int x = (int) Math.floor(pixel[0]), y = (int) Math.floor(pixel[1]);
    assertTrue(slice.drawingBounds().contains(x, y), "opposite corner is on the canvas");
    click(slice, x, y);
    var session = view.toolsForTest().session();
    assertTrue(session.heightStep());
    assertEquals(9, session.drawing().getLast().x());
    assertEquals(9, session.drawing().getLast().z());
  }

  private static void typeHeight(WorkspaceView view, Focus focus) {
    MenuBars.dispatch(view, "tools.draw");
    var field = field(view);
    assertSame(field, focus.getFocusOwner());
    var prompt = prompt(view);
    var submit = button(prompt, "Set height");
    field.setText("-1000");
    resize(view, NARROW);
    var bounds = visibleBounds(prompt, submit);
    assertSame(
        submit,
        SwingUtilities.getDeepestComponentAt(
            prompt, bounds.x + bounds.width / 2, bounds.y + bounds.height / 2));
    focus.grant(submit);
    click(submit, submit.getWidth() / 2, submit.getHeight() / 2);
    assertSame(field, focus.getFocusOwner());
    assertEquals("-1000", field.getSelectedText());
    assertEquals(PENDING, view.unavailableReason("tools.commit"));
    var refusal = field.getAccessibleContext().getAccessibleDescription();
    assertTrue(refusal.startsWith("Y -1000 is outside the site"));
    visibleBounds(prompt, find(prompt, Prose.class, prose -> refusal.equals(prose.getText())));
    field.setText("-59");
    focus.grant(submit);
    focus.press(KeyEvent.VK_ENTER, '\n');
    assertFalse(DrawingTestHooks.isOpen(field));
    assertSame(view.view3dPane().sliceView(), focus.getFocusOwner());
    assertEquals(new Point(9, -59, 9), view.toolsForTest().session().drawing().getLast());
    assertNull(view.unavailableReason("tools.commit"));
    assertTrue(Buttons.acts(button(prompt, "Add area")));
  }

  private static void click(Component component, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED))
      component.dispatchEvent(
          new MouseEvent(component, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
  }

  private static void assertEntryFits(WorkspaceView view, String validationText) {
    var prompt = prompt(view);
    visibleBounds(view, prompt);
    var field = field(view);
    var submit = button(prompt, "Place point");
    var fieldBounds = visibleBounds(prompt, field);
    var submitBounds = visibleBounds(prompt, submit);
    assertTrue(fieldBounds.width >= 2 * submitBounds.width, "room for a complete coordinate");
    assertTrue(fieldBounds.height >= field.getPreferredSize().height, "field height");
    assertTrue(submitBounds.width >= submit.getPreferredSize().width, "submit label fits");
    assertTrue(fieldBounds.x + fieldBounds.width <= submitBounds.x, "entry row separates controls");
    assertTrue(Buttons.acts(submit));
    BlockedButtons.assertInert(button(prompt, "Add area"));
    for (var label : List.of("Back", "Cancel", "Add area"))
      assertFalse(visibleBounds(prompt, button(prompt, label)).intersects(fieldBounds), label);
    for (var text : List.of("First corner", "Click a corner or type X, Y, and Z.")) {
      var instruction = find(prompt, JTextComponent.class, part -> part.getText().contains(text));
      assertFalse(visibleBounds(prompt, instruction).intersects(fieldBounds), text);
    }
    if (validationText != null) {
      var validation = find(prompt, Prose.class, prose -> validationText.equals(prose.getText()));
      var bounds = visibleBounds(prompt, validation);
      assertTrue(bounds.y >= submitBounds.y + submitBounds.height, "validation is below the row");
      assertTrue(bounds.height >= validation.getPreferredSize().height, "validation fits");
    }
  }

  private static Rectangle visibleBounds(Component root, Component child) {
    assertTrue(child != null, "expected component in " + root.getClass().getSimpleName());
    for (var part = child; part != root; part = part.getParent()) {
      assertTrue(part.isVisible(), () -> "Hidden ancestor of " + describe(child));
      assertTrue(part.getWidth() > 0 && part.getHeight() > 0, "Empty bounds for " + describe(part));
      assertTrue(
          new Rectangle(part.getParent().getSize()).contains(part.getBounds()),
          describe(child)
              + " is clipped at "
              + part.getBounds()
              + " in "
              + part.getParent().getSize());
    }
    var bounds = SwingUtilities.convertRectangle(child.getParent(), child.getBounds(), root);
    assertTrue(
        new Rectangle(root.getSize()).contains(bounds), () -> describe(child) + ": " + bounds);
    return bounds;
  }

  private static String describe(Component component) {
    return component instanceof JComponent swing
        ? component.getClass().getSimpleName()
            + " "
            + swing.getAccessibleContext().getAccessibleName()
        : component.getClass().getSimpleName();
  }

  private static JTextField field(WorkspaceView view) {
    return WorkspaceTestSupport.component(view.view3dPane(), DrawingTestHooks.DRAWING_EDITOR);
  }

  private static DrawingPrompt prompt(WorkspaceView view) {
    return WorkspaceTestSupport.component(view.view3dPane(), DrawingPrompt.class);
  }

  private static AbstractButton button(Component root, String label) {
    return find(root, AbstractButton.class, button -> label.equals(button.getText()));
  }

  private static <T extends Component> T find(Component root, Class<T> type, Predicate<T> matches) {
    var pending = new ArrayDeque<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var next = pending.removeFirst();
      if (type.isInstance(next) && matches.test(type.cast(next))) return type.cast(next);
      if (next instanceof Container nested) pending.addAll(List.of(nested.getComponents()));
    }
    return null;
  }

  private static void resize(WorkspaceView view, Dimension size) {
    view.setSize(size);
    for (int pass = 0; pass < 6; pass++) layout(view);
  }

  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static final class Focus extends DefaultKeyboardFocusManager {
    private Component owner;

    void grant(Component component) {
      var previous = owner;
      if (previous == component) return;
      owner = component;
      // JTextField's Enter action uses the text component's last FocusEvent.
      if (previous != null)
        for (var listener : previous.getFocusListeners())
          listener.focusLost(new FocusEvent(previous, FocusEvent.FOCUS_LOST, false, component));
      for (var listener : component.getFocusListeners())
        listener.focusGained(new FocusEvent(component, FocusEvent.FOCUS_GAINED, false, previous));
    }

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    void type(int code, char value) {
      var source = owner;
      redispatchEvent(source, new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, code, value));
      redispatchEvent(
          source, new KeyEvent(source, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, value));
      redispatchEvent(source, new KeyEvent(source, KeyEvent.KEY_RELEASED, 0, 0, code, value));
    }

    void press(int code, char value) {
      var source = owner;
      keyBinding(new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, code, value));
      keyBinding(new KeyEvent(source, KeyEvent.KEY_RELEASED, 0, 0, code, value));
    }

    private void keyBinding(KeyEvent event) {
      var dispatchers = getKeyEventDispatchers();
      if (dispatchers == null
          || dispatchers.stream().noneMatch(dispatcher -> dispatcher.dispatchKeyEvent(event)))
        SwingUtilities.processKeyBindings(event);
    }
  }
}
