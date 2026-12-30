package org.assemblyengine.studio.workspace.drawing;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowFocusListener;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.jspecify.annotations.Nullable;

/// Who has keyboard focus while a drawing is open, and where it goes back once the drawing ends.
///
/// Opening a drawing keeps the control it started from. While the drawing is open the canvas takes
/// keys; if the window is not focused, a window focus listener hands the canvas focus once it is.
/// When the drawing closes, focus goes back to a Member form field it started from, or else stays
/// on the canvas. [#close] removes the window listener and drops a return still queued. All calls
/// belong on the EDT.
final class DrawingFocus {
  private final View3dPane view;
  private final Component drawingEditor;

  /// Keep the starting control so focus can be handed back after the drawing closes.
  private @Nullable Component focusBeforeDrawing;

  private boolean drawingOpen;
  private Runnable drawingOpened = () -> {};
  private boolean focusReturnPending;
  private boolean closed;
  private @Nullable Window activationWindow;
  private final WindowFocusListener drawingActivation =
      new WindowAdapter() {
        @Override
        public void windowGainedFocus(WindowEvent event) {
          clearActivation();
          SwingUtilities.invokeLater(() -> {
            var window = SwingUtilities.getWindowAncestor(view);
            if (!closed && drawingOpen && window != null && window.isFocused()) canvas();
          });
        }
      };
  private Consumer<Component> focusRequest = Component::requestFocusInWindow;

  /// @param drawingEditor the drawing's own number field, which counts as part of the drawing
  DrawingFocus(View3dPane view, Component drawingEditor) {
    this.view = view;
    this.drawingEditor = drawingEditor;
  }

  /// Runs once each time a drawing opens.
  void onOpened(Runnable listener) {
    drawingOpened = listener;
  }

  /// Tests with no window stand in for the focus request a window would deliver.
  void focusRequest(Consumer<Component> request) {
    focusRequest = request;
  }

  boolean open() {
    return drawingOpen;
  }

  /// Says when a drawing opens, and gives focus back once it has closed.
  void follow(boolean open) {
    if (drawingOpen && !open) {
      moveOffOrigin();
      focusReturnPending = true;
      clearActivation();
    }
    boolean opened = open && !drawingOpen;
    drawingOpen = open;
    if (opened) drawingOpened.run();
    if (focusReturnPending && !open) returnFocus();
  }

  void request(Component component) {
    focusRequest.accept(component);
  }

  /// Puts keys on the 3D view, or on the slice view in Plan and Elevation.
  void canvas() {
    var canvas = canvasComponent();
    if (KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner() != canvas)
      focusRequest.accept(canvas);
    var window = SwingUtilities.getWindowAncestor(view);
    if (drawingOpen && window != null && !window.isFocused() && activationWindow != window) {
      clearActivation();
      activationWindow = window;
      window.addWindowFocusListener(drawingActivation);
    }
  }

  private Component canvasComponent() {
    var mode = view.mode();
    return mode == ViewMode.PLAN || mode == ViewMode.ELEVATION ? view.sliceView() : view;
  }

  private void clearActivation() {
    if (activationWindow != null) activationWindow.removeWindowFocusListener(drawingActivation);
    activationWindow = null;
  }

  void remember() {
    // Replacing a drawing keeps the origin until its focus handoff is complete.
    if (drawingOpen || focusReturnPending) return;
    focusBeforeDrawing =
        KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    var window = SwingUtilities.getWindowAncestor(view);
    if (window != null
        && focusBeforeDrawing != null
        && SwingUtilities.getWindowAncestor(focusBeforeDrawing) != window)
      focusBeforeDrawing = null;
  }

  /// Move focus before the starting control can be disabled or hidden.
  private void moveOffOrigin() {
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    if (owner == null || owner != focusBeforeDrawing || drawingFocus(owner)) return;
    focusRequest.accept(canvasComponent());
  }

  /// Keep keys on the canvas unless the builder deliberately moved focus during the drawing.
  private void returnFocus() {
    SwingUtilities.invokeLater(() -> {
      if (!focusReturnPending) return;
      focusReturnPending = false;
      if (drawingOpen || closed) return;
      var target = focusBeforeDrawing;
      focusBeforeDrawing = null;
      var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
      if (owner != null && !drawingFocus(owner) && owner != target) return;
      if (target instanceof JTextComponent text
          && text.isEditable()
          && text.isEnabled()
          && SwingUtilities.getAncestorOfClass(MemberForm.class, text) != null
          && visibleInWorkspace(text)) {
        focusRequest.accept(target);
      } else {
        view.focusCanvasWithoutGrip();
        canvas();
      }
    });
  }

  /// The preview canvas and the drawing's own prompt and number field.
  private boolean drawingFocus(Component component) {
    return component == view
        || component == view.sliceView()
        || SwingUtilities.getAncestorOfClass(DrawingPrompt.class, component) != null
        || SwingUtilities.isDescendingFrom(component, drawingEditor);
  }

  private boolean visibleInWorkspace(Component component) {
    Component root = view;
    while (root.getParent() != null) root = root.getParent();
    for (var at = component; at != null; at = at.getParent()) {
      if (!at.isVisible()) return false;
      if (at == root) return true;
    }
    return false;
  }

  /// Removes the window listener. A focus return still queued does nothing.
  void close() {
    clearActivation();
    closed = true;
  }
}
