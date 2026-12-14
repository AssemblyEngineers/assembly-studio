package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.ui.FlatUIUtils;
import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Container;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;

/// How far a control's focus ring reaches outside its outline, and the layout rule that follows.
///
/// FlatLaf puts the ring inside a control's bounds, so a text field's visible edge sits two pixels
/// in from its bounds. A layout that lines labels and fields up by their bounds therefore leaves
/// the field two pixels right of the label. The layouts of this package align visible edges
/// instead: they place a control expanded by its [#bleed], so its outline lands on the column edge
/// and the ring hangs outside it.
///
/// The parent of an expanded control must itself contain the ring, or it clips it. Containers that
/// hold controls this way ([FormLayout], [DialogScaffold]'s button row and body) are therefore
/// [Bleeding] and are placed expanded in turn.
final class Focus {
  /// A component whose visible box is its bounds inset by [#bleed] on every side, because it holds
  /// controls that its parent aligns by outline.
  interface Bleeding {
    int bleed();
  }

  private Focus() {}

  /// The ring width of a default control, in pixels at the current scale.
  static int width() {
    return UIScale.scale(StudioTheme.px("stroke-focus"));
  }

  /// How far the visible box of a component lies inside its bounds.
  static int bleed(Component component) {
    if (component instanceof Bleeding bleeding) {
      return bleeding.bleed();
    }
    return component instanceof JComponent j ? Math.round(FlatUIUtils.getBorderFocusWidth(j)) : 0;
  }

  /// The width a component has to work with before it has been laid out: its own, or what is left
  /// of the dialog scaffold's content column after the insets of every container between them.
  ///
  /// Wrapping text needs a width to know its height, and a dialog asks for heights before it
  /// assigns widths.
  static int available(JComponent component, int fallback) {
    if (component.getWidth() > 0) {
      return component.getWidth();
    }
    int used = 0;
    for (Container parent = component.getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof DialogScaffold scaffold) {
        return Math.max(1, scaffold.contentWidth() - used);
      }
      if (parent instanceof DialogScaffold.BodyHost) {
        // The host is placed wider than the content column by the ring on each side.
        used -= 2 * width();
      }
      var insets = parent.getInsets();
      used += insets.left + insets.right;
    }
    return fallback;
  }
}
