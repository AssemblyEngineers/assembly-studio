package org.assemblyengine.studio.workspace.editor;

import com.formdev.flatlaf.util.UIScale;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.util.Optional;
import javax.swing.JTabbedPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.workspace.editor.TabTitle.CloseState;

/// The strip of file tabs above the editor.
///
/// The strip owns pointer input for the whole tab: it decides whether a press landed on a file, on
/// its close mark or between tabs, and whether a drag has begun. It never decides what a close or a
/// move means. It asks its [Owner], which keeps the documents and their order.
public final class FileTabs extends JTabbedPane {
  /// Where the documents live. Both requests are made on the event thread.
  interface Owner {
    /// The person asked to close the tab at `index`, by its close mark or a middle click.
    void closeRequested(int index);

    /// The person dropped the tab at `from` where `to` is now. The owner moves it, or does not.
    void moveRequested(int from, int to);
  }

  /// What lies under a point.
  public sealed interface Hit {
    /// The close mark of a tab, with the extra reach that makes it easy to press.
    record Close(int index) implements Hit {}

    /// Any other part of a tab: its text, padding and badges.
    record Body(int index) implements Hit {}

    /// No tab.
    record Gap() implements Hit {}
  }

  /// Where a press that began on this strip stands.
  ///
  /// A press remembers the tab, not its index. Files can open and close while a button is down, as
  /// when an agent deletes one, and the press must still act on the file it began on.
  private sealed interface Gesture {
    record Idle() implements Gesture {}

    record PressingClose(TabTitle title) implements Gesture {}

    record PressingMiddle(Component title) implements Gesture {}

    /// A press on a tab that has not moved far enough to be a drag.
    record PressingBody(Component title, Point origin) implements Gesture {}

    record Dragging(TabDrag drag) implements Gesture {}

    /// A drag that Escape ended. The rest of the press does nothing.
    record Cancelled() implements Gesture {}
  }

  private static final int DRAG_THRESHOLD = StudioTheme.px("space-4");
  private static final int CLOSE_REACH = StudioTheme.px("space-4");

  private final Owner owner;
  private Gesture gesture = new Gesture.Idle();
  private TabTitle litClose;

  FileTabs(Owner owner) {
    this.owner = owner;
    Tabs.style(this);
    setTabLayoutPolicy(SCROLL_TAB_LAYOUT);
    enableEvents(AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK);
  }

  /// Adds a file at the end without selecting it, unless it is the only one.
  void append(Component page, TabTitle title, String path) {
    addTab(path, null, page, path);
    int index = indexOfComponent(page);
    if (index >= 0) setTabComponentAt(index, title);
  }

  /// Puts the tab at `from` at index `to` and leaves the selection on the same page.
  ///
  /// The page and its title are moved, never rebuilt, so the document, caret and scroll position
  /// stay in them. Swing selects a neighbour while the page is out, so a caller that listens for
  /// selection changes must ignore them for the length of this call.
  void moveTab(int from, int to) {
    var page = getComponentAt(from);
    var title = getTabComponentAt(from);
    var name = getTitleAt(from);
    var tip = getToolTipTextAt(from);
    var selected = getSelectedComponent();
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean focusInside = focus != null && SwingUtilities.isDescendingFrom(focus, this);
    unlightClose();
    removeTabAt(from);
    insertTab(name, null, page, tip, to);
    setTabComponentAt(to, title);
    setSelectedComponent(selected);
    if (title instanceof TabTitle moved) moved.describe();
    if (focusInside) focus.requestFocusInWindow();
  }

  /// What lies under `point`, in this strip's coordinates.
  public Hit hit(Point point) {
    int index = indexAtLocation(point.x, point.y);
    if (index < 0) return new Hit.Gap();
    if (getTabComponentAt(index) instanceof TabTitle title) {
      var mark = SwingUtilities.convertRectangle(title, title.closeBounds(), this);
      int reach = UIScale.scale(CLOSE_REACH);
      mark.grow(reach, reach);
      if (mark.contains(point)) return new Hit.Close(index);
    }
    return new Hit.Body(index);
  }

  /// The index of the tab before which a tab dropped at horizontal position `x` would land. It
  /// equals the tab count when the position is past the middle of the last tab.
  ///
  /// This reads the tab titles' own bounds. Asking the UI for a tab's bounds revalidates the strip,
  /// and a revalidation scrolls the selected tab back into view, which would undo the scrolling
  /// that a drag does near the ends.
  int slotAt(int x) {
    for (int index = 0; index < getTabCount(); index++) {
      var title = titleBounds(index);
      if (x < title.x + title.width / 2) return index;
    }
    return getTabCount();
  }

  /// The horizontal position of the boundary before the tab at `slot`, between two tabs or at
  /// either end of the row.
  int slotEdge(int slot) {
    int padding = StudioTheme.px("space-8");
    int count = getTabCount();
    if (slot <= 0) return titleBounds(0).x - padding;
    var before = titleBounds(slot - 1);
    if (slot >= count) return before.x + before.width + padding;
    return (before.x + before.width + titleBounds(slot).x) / 2;
  }

  private Rectangle titleBounds(int index) {
    var title = getTabComponentAt(index);
    return SwingUtilities.convertRectangle(title.getParent(), title.getBounds(), this);
  }

  /// The bar that marks where a dragged tab would land, while one is dragged and would move.
  public Optional<Rectangle> dropIndicator() {
    return gesture instanceof Gesture.Dragging dragging
        ? dragging.drag().indicator()
        : Optional.empty();
  }

  /// The viewport that scrolls the tabs when they overflow, or null before the first layout.
  public JViewport tabViewport() {
    for (var child : getComponents()) if (child instanceof JViewport viewport) return viewport;
    return null;
  }

  @Override
  public String getToolTipText(MouseEvent event) {
    if (hit(event.getPoint()) instanceof Hit.Close close) {
      return "Close " + getToolTipTextAt(close.index());
    }
    return super.getToolTipText(event);
  }

  @Override
  protected void processMouseEvent(MouseEvent event) {
    boolean handled =
        switch (event.getID()) {
          case MouseEvent.MOUSE_PRESSED -> press(event);
          case MouseEvent.MOUSE_RELEASED -> release(event);
          case MouseEvent.MOUSE_EXITED -> {
            if (gesture instanceof Gesture.Idle) unlightClose();
            yield false;
          }
          default -> false;
        };
    if (!handled) super.processMouseEvent(event);
  }

  @Override
  protected void processMouseMotionEvent(MouseEvent event) {
    boolean handled =
        switch (event.getID()) {
          case MouseEvent.MOUSE_DRAGGED -> drag(event);
          case MouseEvent.MOUSE_MOVED -> {
            hover(event.getPoint());
            yield false;
          }
          default -> false;
        };
    if (!handled) super.processMouseMotionEvent(event);
  }

  @Override
  protected void paintChildren(Graphics g) {
    super.paintChildren(g);
    if (gesture instanceof Gesture.Dragging dragging) {
      dragging
          .drag()
          .indicator()
          .ifPresent(bar -> {
            g.setColor(StudioTheme.color("accent"));
            g.fillRect(bar.x, bar.y, bar.width, bar.height);
          });
    }
  }

  @Override
  public void removeNotify() {
    abandonDrag();
    super.removeNotify();
  }

  /// Returns whether the strip consumed the press. A press on a close mark or a middle press must
  /// not reach the selection logic, or closing another file would first make it the active one.
  private boolean press(MouseEvent event) {
    // A second button can go down during a drag. The drag holds Escape, so it must end first.
    abandonDrag();
    var hit = hit(event.getPoint());
    if (SwingUtilities.isMiddleMouseButton(event) && indexOf(hit) >= 0) {
      gesture = new Gesture.PressingMiddle(getTabComponentAt(indexOf(hit)));
      return true;
    }
    if (!SwingUtilities.isLeftMouseButton(event) || event.isPopupTrigger()) return false;
    switch (hit) {
      case Hit.Close close -> {
        var title = (TabTitle) getTabComponentAt(close.index());
        gesture = new Gesture.PressingClose(title);
        light(title, CloseState.PRESSED);
        return true;
      }
      case Hit.Body body -> {
        unlightClose();
        gesture = new Gesture.PressingBody(getTabComponentAt(body.index()), event.getPoint());
      }
      case Hit.Gap gap -> {}
    }
    return false;
  }

  private boolean release(MouseEvent event) {
    var ended = gesture;
    gesture = new Gesture.Idle();
    switch (ended) {
      case Gesture.PressingClose pressing -> {
        unlightClose();
        if (overClose(pressing.title(), event.getPoint())) {
          owner.closeRequested(indexOfTabComponent(pressing.title()));
        }
        hover(event.getPoint());
        return true;
      }
      case Gesture.PressingMiddle pressing -> {
        int index = indexOfTabComponent(pressing.title());
        if (index >= 0 && indexOf(hit(event.getPoint())) == index) owner.closeRequested(index);
        return true;
      }
      case Gesture.Dragging dragging -> {
        dragging.drag().end();
        dragging.drag().move().ifPresent(move -> owner.moveRequested(move.from(), move.to()));
        return false;
      }
      default -> {
        return false;
      }
    }
  }

  private boolean drag(MouseEvent event) {
    switch (gesture) {
      case Gesture.PressingBody pressing -> {
        double moved = pressing.origin().distance(event.getPoint());
        if (moved < UIScale.scale(DRAG_THRESHOLD) || getTabCount() < 2) return false;
        var started = new TabDrag(this, pressing.title(), event.getPoint(), this::escapeDrag);
        gesture = new Gesture.Dragging(started);
        return true;
      }
      case Gesture.Dragging dragging -> {
        dragging.drag().moveTo(event.getPoint());
        return true;
      }
      case Gesture.PressingClose pressing -> {
        boolean over = overClose(pressing.title(), event.getPoint());
        light(pressing.title(), over ? CloseState.PRESSED : CloseState.HOT);
        return true;
      }
      case Gesture.PressingMiddle ignored -> {
        return true;
      }
      case Gesture.Cancelled ignored -> {
        return true;
      }
      default -> {
        return false;
      }
    }
  }

  private boolean overClose(TabTitle title, Point point) {
    return hit(point) instanceof Hit.Close close && getTabComponentAt(close.index()) == title;
  }

  private void escapeDrag() {
    gesture = new Gesture.Cancelled();
    repaint();
  }

  private void abandonDrag() {
    if (gesture instanceof Gesture.Dragging dragging) dragging.drag().end();
    gesture = new Gesture.Idle();
  }

  private void hover(Point point) {
    if (hit(point) instanceof Hit.Close close
        && getTabComponentAt(close.index()) instanceof TabTitle title) {
      light(title, CloseState.HOT);
    } else {
      unlightClose();
    }
  }

  private void light(TabTitle title, CloseState state) {
    if (litClose != null && litClose != title) litClose.closeState(CloseState.IDLE);
    litClose = title;
    title.closeState(state);
  }

  private void unlightClose() {
    if (litClose != null) litClose.closeState(CloseState.IDLE);
    litClose = null;
  }

  private static int indexOf(Hit hit) {
    return switch (hit) {
      case Hit.Close close -> close.index();
      case Hit.Body body -> body.index();
      case Hit.Gap gap -> -1;
    };
  }
}
