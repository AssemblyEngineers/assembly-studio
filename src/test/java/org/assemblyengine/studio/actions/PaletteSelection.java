package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Component;
import org.assemblyengine.studio.ui.QuickPicker;

/// Builds the real command picker with the focus supplied by the windowless desk.
public final class PaletteSelection {
  private PaletteSelection() {}

  public static QuickPicker<StudioAction> open(ActionContext context, Component origin) {
    return CommandPalette.createPicker(context, new QuickPicker.Recents(5), origin);
  }

  public static QuickPicker<StudioAction> forAction(
      ActionContext context, String id, Component origin) {
    var picker = open(context, origin);
    picker.search().setText(id);
    assertEquals(id, picker.results().getSelectedValue().id());
    return picker;
  }
}
