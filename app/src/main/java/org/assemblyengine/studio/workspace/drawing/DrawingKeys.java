package org.assemblyengine.studio.workspace.drawing;

import java.awt.Component;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.StationGesture;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.view3d.ToolLayer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.jspecify.annotations.Nullable;

/// Keys that drive a drawing, from the 3D and slice views and from anywhere in the workspace
/// window.
///
/// The canvas key listeners and the Escape and Return bindings share the views' lifetime and are
/// never removed. [#watch] adds one global [KeyEventDispatcher] on the current keyboard focus
/// manager, which [#close] removes; watching again replaces the earlier dispatcher. All calls
/// belong on the EDT.
final class DrawingKeys {
  /// What the keys ask of the tool panel.
  interface Commands {
    /// Why a `tools.*` command cannot run now, or null.
    @Nullable String unavailableReason(String id);

    /// Whether the in-view element pick is open, which takes Return, Backspace and Escape.
    boolean picking();

    /// Opens the drawing's number field with `initial` typed.
    void openEditor(String initial);

    /// Gives up a chosen tool that has not started yet.
    void dropKeptStart();
  }

  private final View3dPane view;
  private final ToolSession session;
  private final ToolLayer layer;
  private final ToolDrawingEditor editor;
  private final ActionContext context;
  private final Commands commands;
  private @Nullable KeyboardFocusManager escapeFocus;
  private @Nullable KeyEventDispatcher escapeDrawing;

  DrawingKeys(
      View3dPane view,
      ToolSession session,
      ToolLayer layer,
      ToolDrawingEditor editor,
      ActionContext context,
      Commands commands) {
    this.view = view;
    this.session = session;
    this.layer = layer;
    this.editor = editor;
    this.context = context;
    this.commands = commands;
    var drawingKeys =
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent event) {
            drawingKeyPressed(event);
          }

          @Override
          public void keyTyped(KeyEvent event) {
            drawingKeyTyped(event);
          }
        };
    view.addKeyListener(drawingKeys);
    view.sliceView().addKeyListener(drawingKeys);
    bindEscape(view);
    bindEscape(view.sliceView());
    bindReturn(view);
    bindReturn(view.sliceView());
  }

  /// The viewport pick binds its own keys, which Swing checks after these listeners.
  private void drawingKeyPressed(KeyEvent event) {
    if (view.isPickingElement()
        || hasCommandModifier(event)
        || dispatchPickKey(event)
        || dispatchStationKey(event)
        || dispatchPlacementKey(event)) return;

    int key = event.getKeyCode();
    String id = drawingAction(key, event.isShiftDown());
    if (id != null) {
      event.consume();
      MenuBars.dispatch(context, id);
    } else if (key == KeyEvent.VK_ESCAPE
        && !event.isShiftDown()
        && session.placement() == null
        && session.canDismissError()) {
      event.consume();
      MenuBars.dispatch(context, "tools.dismiss-notice");
    }
  }

  private boolean dispatchPickKey(KeyEvent event) {
    if (!commands.picking() || event.isShiftDown()) return false;
    String action =
        switch (event.getKeyCode()) {
          case KeyEvent.VK_ENTER -> "tools.pick";
          case KeyEvent.VK_BACK_SPACE -> "tools.draw-remove";
          case KeyEvent.VK_ESCAPE -> "tools.cancel";
          default -> null;
        };
    if (action == null) return false;
    event.consume();
    MenuBars.dispatch(context, action);
    return true;
  }

  /// While a station is waited for, the arrows move it by one, Return takes it and Escape or
  /// Backspace steps back. Return at the element step does nothing, so that it cannot finish the
  /// tool. An open pick editor owns all of these keys.
  private boolean dispatchStationKey(KeyEvent event) {
    if (commands.picking() || event.isShiftDown()) return false;
    if (layer.stations().phase() == StationGesture.Phase.ELEMENT
        && event.getKeyCode() == KeyEvent.VK_ENTER) {
      event.consume();
      return true;
    }
    if (!layer.stations().pointing()) return false;
    String action =
        switch (event.getKeyCode()) {
          case KeyEvent.VK_RIGHT, KeyEvent.VK_UP -> "tools.station-next";
          case KeyEvent.VK_LEFT, KeyEvent.VK_DOWN -> "tools.station-previous";
          case KeyEvent.VK_ENTER -> "tools.station-set";
          case KeyEvent.VK_ESCAPE, KeyEvent.VK_BACK_SPACE -> "tools.draw-remove";
          default -> null;
        };
    if (action == null) return false;
    event.consume();
    MenuBars.dispatch(context, action);
    return true;
  }

  private boolean dispatchPlacementKey(KeyEvent event) {
    int key = event.getKeyCode();
    if (key == KeyEvent.VK_TAB
        && editor.editingHeight()
        && commands.unavailableReason("tools.draw") == null) {
      event.consume();
      if (event.isShiftDown()) event.getComponent().transferFocusBackward();
      else MenuBars.dispatch(context, "tools.draw");
      return true;
    }
    if ((key != KeyEvent.VK_ENTER && key != KeyEvent.VK_ESCAPE)
        || event.isShiftDown()
        || !session.needsDrawing()) return false;
    event.consume();
    if (key == KeyEvent.VK_ENTER) {
      confirmDrawing();
    } else if (!layer.escapeMeasurement()) {
      MenuBars.dispatch(context, "tools.cancel");
    }
    return true;
  }

  private void drawingKeyTyped(KeyEvent event) {
    char character = event.getKeyChar();
    if (!hasCommandModifier(event) && layer.typeMeasurement(character)) {
      event.consume();
      return;
    }
    boolean edit =
        session.previewsSequence()
            && !session.drawing().isEmpty()
            && "imr".indexOf(Character.toLowerCase(character)) >= 0;
    if (commands.unavailableReason("tools.draw") != null
        || hasCommandModifier(event)
        || (!edit && character != '-' && (character < '0' || character > '9'))) return;
    event.consume();
    commands.openEditor(String.valueOf(character));
  }

  private static boolean hasCommandModifier(KeyEvent event) {
    return event.isAltDown() || event.isControlDown() || event.isMetaDown();
  }

  /// An in-progress measurement consumes Return before the drawing can finish.
  private void confirmDrawing() {
    if (layer.measurementTyping()) layer.acceptMeasurement();
    else layer.finishDrawing();
  }

  private void bindEscape(JComponent canvas) {
    var stroke = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
    var keys = canvas.getInputMap(JComponent.WHEN_FOCUSED);
    var previousKey = keys.get(stroke);
    var previous = previousKey == null ? null : canvas.getActionMap().get(previousKey);
    keys.put(stroke, "tools.drawingEscape");
    canvas
        .getActionMap()
        .put(
            "tools.drawingEscape",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (session.needsDrawing() && layer.escapeMeasurement()) return;
                if (session.needsDrawing() && commands.unavailableReason("tools.cancel") == null)
                  MenuBars.dispatch(context, "tools.cancel");
                else if (previous != null && previous.isEnabled()) previous.actionPerformed(event);
              }
            });
  }

  private void bindReturn(JComponent canvas) {
    var stroke = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
    var keys = canvas.getInputMap(JComponent.WHEN_FOCUSED);
    var previousKey = keys.get(stroke);
    var previous = previousKey == null ? null : canvas.getActionMap().get(previousKey);
    keys.put(stroke, "tools.drawingReturn");
    canvas
        .getActionMap()
        .put(
            "tools.drawingReturn",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (session.needsDrawing()) {
                  confirmDrawing();
                } else if (previous != null && previous.isEnabled())
                  previous.actionPerformed(event);
              }
            });
  }

  /// Lets Return and Escape drive an open drawing from anywhere in `workspace`'s window. Watching
  /// again replaces the earlier dispatcher, so a second call cannot leak the first.
  void watch(JComponent workspace) {
    close();
    escapeFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    escapeDrawing = event -> dispatchWorkspaceKey(event, workspace);
    escapeFocus.addKeyEventDispatcher(escapeDrawing);
  }

  /// Workspace shortcuts stay with the focused window and leave open menus in control.
  private boolean dispatchWorkspaceKey(KeyEvent event, JComponent workspace) {
    if (view.isPickingElement()
        || event.getID() != KeyEvent.KEY_PRESSED
        || event.getModifiersEx() != 0
        || !inWorkspaceWindow(event.getComponent(), workspace)
        || MenuSelectionManager.defaultManager().getSelectedPath().length != 0) return false;
    // The key goes on to whatever else it does, since no drawing is open for it to cancel.
    if (event.getKeyCode() == KeyEvent.VK_ESCAPE) commands.dropKeptStart();
    if (!session.needsDrawing()) return false;

    return switch (event.getKeyCode()) {
      case KeyEvent.VK_ENTER -> finishDrawingFrom(event.getComponent());
      case KeyEvent.VK_ESCAPE -> escapeDrawingFrom(event);
      default -> false;
    };
  }

  /// Submit controls handle Return before it can finish the drawing.
  private boolean finishDrawingFrom(Component source) {
    if (source instanceof JTextComponent
        || SwingUtilities.isDescendingFrom(source, editor.component())
        || !(source == view || SwingUtilities.isDescendingFrom(source, view))
        || (source instanceof AbstractButton
            && SwingUtilities.getAncestorOfClass(DrawingPrompt.class, source) == null)) {
      return false;
    }
    confirmDrawing();
    return true;
  }

  private boolean escapeDrawingFrom(KeyEvent event) {
    if (layer.escapeMeasurement()) return true;
    if (commands.unavailableReason("tools.cancel") != null) return false;
    // An editor can revert its own input without abandoning the drawing.
    if (event.getComponent() instanceof JComponent control
        && (control instanceof JTextComponent
            || SwingUtilities.isDescendingFrom(control, editor.component()))) {
      var stroke = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
      var key = control.getInputMap(JComponent.WHEN_FOCUSED).get(stroke);
      return key != null
          && SwingUtilities.notifyAction(
              control.getActionMap().get(key), stroke, event, control, 0);
    }
    MenuBars.dispatch(context, "tools.cancel");
    return true;
  }

  private static boolean inWorkspaceWindow(Component source, JComponent workspace) {
    var window = SwingUtilities.getWindowAncestor(workspace);
    return window != null
        ? SwingUtilities.getWindowAncestor(source) == window
        : source == workspace || SwingUtilities.isDescendingFrom(source, workspace);
  }

  private @Nullable String drawingAction(int key, boolean shift) {
    if (session.adjustableHeight()) {
      if (key == KeyEvent.VK_UP) return shift ? "tools.raise-box-bottom" : "tools.raise-box-top";
      if (key == KeyEvent.VK_DOWN) return shift ? "tools.lower-box-bottom" : "tools.lower-box-top";
    }
    if (shift) return null;
    if (session.hasRedrawHeightOffer()) {
      if (key == KeyEvent.VK_H) return "inspector.changeHeight";
      if (key == KeyEvent.VK_ESCAPE) return "tools.dismiss-notice";
    }
    if (!session.needsDrawing())
      return key == KeyEvent.VK_ESCAPE && session.tool() != null ? "tools.cancel" : null;
    return switch (key) {
      case KeyEvent.VK_ESCAPE -> "tools.cancel";
      case KeyEvent.VK_BACK_SPACE -> "tools.draw-remove";
      default -> null;
    };
  }

  /// Removes the workspace dispatcher. The canvas bindings stay with the views.
  void close() {
    if (escapeFocus != null) escapeFocus.removeKeyEventDispatcher(escapeDrawing);
    escapeFocus = null;
    escapeDrawing = null;
  }
}
