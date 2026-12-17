package org.assemblyengine.studio.workspace.dock;

import java.awt.Component;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.lang.ref.WeakReference;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;

/// Remembers which part of a drawer pane last held focus, so coming back to the pane from another
/// drawer tab returns the person to the filter they were typing in or the row they were on, not to
/// the first control.
///
/// A remembered component that has since left the pane, been hidden or been disabled is not
/// returned to: the pane's own default takes its place.
public final class FocusMemory {
  private final JComponent pane;
  private final Supplier<JComponent> fallback;
  private final FocusListener remember =
      new FocusAdapter() {
        @Override
        public void focusGained(FocusEvent event) {
          last = new WeakReference<>(event.getComponent());
        }
      };
  private WeakReference<Component> last = new WeakReference<>(null);

  /// @param pane what holds the controls; a control outside it is never returned to
  /// @param fallback where focus goes when nothing usable is remembered
  public FocusMemory(JComponent pane, Supplier<JComponent> fallback) {
    this.pane = pane;
    this.fallback = fallback;
  }

  /// Starts remembering when any of these takes focus.
  public void track(Component... controls) {
    for (var control : controls) control.addFocusListener(remember);
  }

  /// For controls that are made later, such as the buttons of a detail that is rebuilt.
  public FocusListener listener() {
    return remember;
  }

  /// Where focus should go on coming back to the pane.
  public JComponent target() {
    var remembered = last.get();
    if (remembered instanceof JComponent control && usable(control)) return control;
    return fallback.get();
  }

  private boolean usable(JComponent control) {
    return control.isEnabled()
        && control.isFocusable()
        && control.isVisible()
        && SwingUtilities.isDescendingFrom(control, pane);
  }
}
