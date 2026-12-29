package org.assemblyengine.studio.ui;

import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.swing.JLayeredPane;
import org.jspecify.annotations.Nullable;

/// A layered pane whose accessible children are only the ones that show, as [StudioPanel] does.
public class StudioLayers extends JLayeredPane {
  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new QuietLayers();
    return accessibleContext;
  }

  /// The pane's accessible context, listing the children that show.
  protected class QuietLayers extends AccessibleJLayeredPane {
    @Override
    public int getAccessibleChildrenCount() {
      return Quiet.count(StudioLayers.this);
    }

    @Override
    public @Nullable Accessible getAccessibleChild(int index) {
      return Quiet.child(StudioLayers.this, index);
    }

    @Override
    public @Nullable String getAccessibleName() {
      return Quiet.spoken(StudioLayers.this, super.getAccessibleName());
    }

    @Override
    public @Nullable String getAccessibleDescription() {
      return Quiet.spoken(StudioLayers.this, super.getAccessibleDescription());
    }
  }
}
