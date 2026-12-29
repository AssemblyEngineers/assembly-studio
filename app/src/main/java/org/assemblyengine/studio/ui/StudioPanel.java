package org.assemblyengine.studio.ui;

import java.awt.FlowLayout;
import java.awt.LayoutManager;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.swing.JPanel;
import org.jspecify.annotations.Nullable;

/// The panel the interface is built from: a [JPanel] whose accessible children are only the ones
/// that show, so a hidden label, button or pane says nothing to a screen reader. See [Quiet].
public class StudioPanel extends JPanel {
  public StudioPanel() {
    super();
  }

  public StudioPanel(@Nullable LayoutManager layout) {
    super(layout);
  }

  public StudioPanel(boolean doubleBuffered) {
    super(new FlowLayout(), doubleBuffered);
  }

  public StudioPanel(LayoutManager layout, boolean doubleBuffered) {
    super(layout, doubleBuffered);
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new QuietPanel();
    return accessibleContext;
  }

  /// The panel's accessible context, listing the children that show.
  protected class QuietPanel extends AccessibleJPanel {
    @Override
    public int getAccessibleChildrenCount() {
      return Quiet.count(StudioPanel.this);
    }

    @Override
    public @Nullable Accessible getAccessibleChild(int index) {
      return Quiet.child(StudioPanel.this, index);
    }

    @Override
    public @Nullable String getAccessibleName() {
      return Quiet.spoken(StudioPanel.this, super.getAccessibleName());
    }

    @Override
    public @Nullable String getAccessibleDescription() {
      return Quiet.spoken(StudioPanel.this, super.getAccessibleDescription());
    }
  }
}
