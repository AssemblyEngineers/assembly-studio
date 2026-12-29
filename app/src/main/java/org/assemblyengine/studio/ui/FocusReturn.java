package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.ContainerEvent;
import java.awt.event.ContainerListener;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.lang.ref.WeakReference;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// A surface that comes and goes over the builder's work (the drawing prompt, a banner, a notice
/// row, the run widget) gives focus back to where the builder left it, the rule Escape follows.
///
/// A click on one of its buttons leaves focus where it was, as a macOS button does. When the
/// surface, or the part of it that holds focus, closes or is disabled while focus is inside it
/// (reached with Tab), focus goes back to where it was before the surface took it. Without this the
/// window hands focus to its next control, often the toolbar's site button, so the next key goes
/// somewhere the builder never chose.
public final class FocusReturn {
  private static final String SURFACE = "studio.focusReturn";

  /// A focus manager that grants focus itself, as tests with no window do.
  public interface Grants {
    void grant(Component target);
  }

  private FocusReturn() {}

  /// Makes `surface` give focus back. Its children, including those added later, follow.
  public static <T extends JComponent> T install(T surface) {
    if (surface.getClientProperty(SURFACE) == null) new Surface(surface);
    return surface;
  }

  /// Asks for focus on `target` the way this class gives it back, so a focus manager that grants
  /// focus itself sees the request too.
  public static void request(Component target) {
    if (KeyboardFocusManager.getCurrentKeyboardFocusManager() instanceof Grants grants)
      grants.grant(target);
    else target.requestFocusInWindow();
  }

  private static final class Surface
      implements ContainerListener, FocusListener, HierarchyListener, PropertyChangeListener {
    private final JComponent root;
    private WeakReference<Component> before = new WeakReference<>(null);
    private @Nullable Component focused;

    Surface(JComponent root) {
      this.root = root;
      adopt(root);
    }

    private void adopt(Component component) {
      if (!(component instanceof JComponent child)) return;
      var owner = child.getClientProperty(SURFACE);
      // A surface inside this one, such as a banner in a notice slot, keeps its own place.
      if (owner != null) return;
      child.putClientProperty(SURFACE, this);
      if (child instanceof AbstractButton button) button.setRequestFocusEnabled(false);
      child.addFocusListener(this);
      child.addHierarchyListener(this);
      child.addPropertyChangeListener("enabled", this);
      child.addContainerListener(this);
      for (var grandchild : child.getComponents()) adopt(grandchild);
    }

    @Override
    public void focusGained(FocusEvent event) {
      focused = event.getComponent();
      var from = event.getOppositeComponent();
      if (from != null && !inside(from, root)) before = new WeakReference<>(from);
    }

    @Override
    public void focusLost(FocusEvent event) {
      if (!event.isTemporary() && focused == event.getComponent()) focused = null;
    }

    @Override
    public void componentAdded(ContainerEvent event) {
      adopt(event.getChild());
    }

    @Override
    public void componentRemoved(ContainerEvent event) {
      if (holds(event.getChild())) giveBack();
    }

    @Override
    public void hierarchyChanged(HierarchyEvent event) {
      var component = event.getComponent();
      long flags = event.getChangeFlags();
      boolean gone =
          (flags & HierarchyEvent.SHOWING_CHANGED) != 0 && !component.isShowing()
              || (flags & HierarchyEvent.PARENT_CHANGED) != 0
                  && event.getChanged().getParent() == null;
      if (gone && holds(component)) giveBack();
    }

    @Override
    public void propertyChange(PropertyChangeEvent event) {
      if (Boolean.FALSE.equals(event.getNewValue()) && holds((Component) event.getSource()))
        giveBack();
    }

    /// Whether focus sits in `part`. The window moves focus on only after this surface hears of the
    /// change, so the request here comes last and wins.
    private boolean holds(Component part) {
      return focused != null && inside(focused, part);
    }

    private void giveBack() {
      var target = before.get();
      before = new WeakReference<>(null);
      focused = null;
      if (target == null || !target.isFocusable() || !target.isEnabled() || inside(target, root))
        return;
      request(target);
    }

    private static boolean inside(Component component, Component part) {
      return component == part
          || part instanceof Container container
              && SwingUtilities.isDescendingFrom(component, container);
    }
  }
}
