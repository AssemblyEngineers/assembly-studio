package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.util.function.Consumer;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JToggleButton;
import org.assemblyengine.studio.theme.StudioTheme;

/// A quiet toggle that shows or hides more detail under it.
///
/// Collapsed, it is the height of its toggle and nothing else: no placeholder strip stays behind.
/// Expanding or collapsing asks the enclosing dialog to fit its content again.
public final class Disclosure extends StudioPanel {
  private final JToggleButton toggle;
  private final JComponent content;
  private final Consumer<Boolean> expanded;

  public Disclosure(String label, String name, JComponent content) {
    this(label, name, content, shown -> {});
  }

  /// @param expanded told after each change whether the detail is now shown
  public Disclosure(String label, String name, JComponent content, Consumer<Boolean> expanded) {
    this.content = content;
    this.expanded = expanded;
    setOpaque(false);
    setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    toggle = Buttons.quietToggle(label, Buttons.Height.COMPACT);
    toggle.setName(name);
    toggle.getAccessibleContext().setAccessibleName(label);
    toggle.setFont(StudioTheme.font("ui-small"));
    // The chevron turns with the state, so the toggle reads as a control.
    toggle.setIcon(Icons.get("chevron-right", StudioTheme.px("icon-sm"), "text-secondary"));
    toggle.setSelectedIcon(Icons.get("chevron-down", StudioTheme.px("icon-sm"), "text-secondary"));
    toggle.setIconTextGap(StudioTheme.px("space-4"));
    toggle.setAlignmentX(Component.LEFT_ALIGNMENT);
    toggle.addActionListener(event -> setExpanded(toggle.isSelected()));
    content.setAlignmentX(Component.LEFT_ALIGNMENT);
    content.setVisible(false);
    add(toggle);
    add(content);
    setAlignmentX(Component.LEFT_ALIGNMENT);
  }

  /// Shows or hides the detail.
  public void setExpanded(boolean shown) {
    toggle.setSelected(shown);
    content.setVisible(shown);
    expanded.accept(shown);
    // Layouts cache what they measured; drop it all the way up, with or without a window.
    for (Component parent = this; parent != null; parent = parent.getParent()) {
      parent.invalidate();
    }
    DialogScaffold.refit(this);
  }

  /// The toggle, for tests and accessibility.
  public JToggleButton toggle() {
    return toggle;
  }

  /// The detail that is shown and hidden.
  public JComponent content() {
    return content;
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }
}
