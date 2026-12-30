package org.assemblyengine.studio.workspace.command;

import java.awt.BorderLayout;
import javax.swing.JPanel;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// A place under a form's problem that discloses the Engine's details, hidden while there are none.
public final class DetailSlot {
  private DetailSlot() {}

  /// An empty, hidden slot.
  public static JPanel create() {
    var slot = new StudioPanel(new BorderLayout());
    slot.setOpaque(false);
    slot.setVisible(false);
    return slot;
  }

  /// Shows `detail` in `slot` behind a disclosure named `name`, or hides the slot for no detail.
  public static void show(JPanel slot, String name, @Nullable String detail) {
    slot.removeAll();
    if (detail != null && !detail.isBlank()) slot.add(ProblemDetails.disclosure(name, detail));
    slot.setVisible(slot.getComponentCount() > 0);
  }
}
