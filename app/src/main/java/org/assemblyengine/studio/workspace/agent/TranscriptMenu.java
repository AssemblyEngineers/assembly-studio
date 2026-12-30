package org.assemblyengine.studio.workspace.agent;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ContextMenus;
import org.jspecify.annotations.Nullable;

/// The right-click menu of the transcript's rows, and the row its commands act on.
///
/// Copy message and Copy agent command act on one row. A right click names it, and so does moving
/// the focus to a message or a call with the keyboard. The command palette takes the focus while it
/// is open, so the row is remembered when it is named rather than read from the focus when the
/// command runs.
final class TranscriptMenu {
  /// Builds and shows the menu of a row. The pane builds it, since the commands are the window's.
  @FunctionalInterface
  interface Opener {
    /// @param row the row the menu acts on
    /// @param shown the part of the row in view, in the row's coordinates
    /// @param x the pointer's horizontal position in the row, or the left of `shown` when the
    ///   keyboard opened the menu
    void open(JComponent row, Rectangle shown, int x);
  }

  private @Nullable JComponent target;
  private Opener opener = (row, shown, x) -> {};

  void onOpen(Opener opener) {
    this.opener = opener;
  }

  /// The row named last, which may since have folded out of the transcript.
  @Nullable JComponent target() {
    return target;
  }

  /// Lets a right click anywhere in `row`, and Shift+F10 or the Context Menu key while `focusable`
  /// has the focus, open the row's menu, and names the row when `focusable` takes the focus.
  ///
  /// The listener goes on every part of the row, now and later, since Swing gives a click to the
  /// innermost part that listens and the row's text areas listen for selection.
  void arm(JComponent row, JComponent focusable) {
    var mouse =
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            menuAt(event);
          }

          @Override
          public void mouseReleased(MouseEvent event) {
            menuAt(event);
          }

          private void menuAt(MouseEvent event) {
            if (!event.isPopupTrigger()) return;
            target = row;
            var at = SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), row);
            opener.open(row, shown(row), at.x);
          }
        };
    listen(row, mouse);
    focusable.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            target = row;
          }
        });
    ContextMenus.installKeys(
        focusable,
        () -> SwingUtilities.convertRectangle(row, shown(row), focusable),
        (x, y) -> {
          target = row;
          var shown = shown(row);
          opener.open(row, shown, shown.x);
        });
  }

  /// A call row adds its details when they open, and a reply its parts as they arrive, so each
  /// container also hands the listener to the parts it gains later.
  private static void listen(Component part, MouseAdapter mouse) {
    part.addMouseListener(mouse);
    if (!(part instanceof Container container)) return;
    for (var child : container.getComponents()) listen(child, mouse);
    container.addContainerListener(
        new ContainerAdapter() {
          @Override
          public void componentAdded(ContainerEvent event) {
            listen(event.getChild(), mouse);
          }
        });
  }

  /// The part of the row in view. A long message can be taller than the pane, and its menu opens
  /// under the part that shows rather than under its far end.
  static Rectangle shown(JComponent row) {
    var visible = row.getVisibleRect();
    return visible.isEmpty() ? new Rectangle(0, 0, row.getWidth(), row.getHeight()) : visible;
  }
}
