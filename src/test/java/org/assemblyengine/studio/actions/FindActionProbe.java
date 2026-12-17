package org.assemblyengine.studio.actions;

import java.awt.Container;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JLabel;
import org.assemblyengine.studio.ui.QuickPicker;

/// Drives Find action as a person does, by typing a search and pressing Enter, for tests of a
/// window that live outside this package.
public final class FindActionProbe {
  private final QuickPicker<StudioAction> picker;

  private FindActionProbe(QuickPicker<StudioAction> picker) {
    this.picker = picker;
  }

  /// Opens Find action for a window and types a search.
  public static FindActionProbe search(ActionContext context, String query) {
    var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5), null);
    picker.search().setText(query);
    return new FindActionProbe(picker);
  }

  /// The id of the row Enter would choose, or null when nothing matches.
  public String first() {
    var selected = picker.results().getSelectedValue();
    return selected == null ? null : selected.id();
  }

  /// Every text the first row shows.
  public List<String> firstRowText() {
    var list = picker.results();
    var row =
        list.getCellRenderer()
            .getListCellRendererComponent(list, list.getSelectedValue(), 0, true, false);
    var texts = new ArrayList<String>();
    collect((Container) row, texts);
    return texts;
  }

  /// Presses Enter in the search field.
  public void enter() {
    var search = picker.search();
    search
        .getActionMap()
        .get("choose")
        .actionPerformed(new ActionEvent(search, ActionEvent.ACTION_PERFORMED, "choose"));
  }

  private static void collect(Container root, List<String> texts) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label && label.getText() != null) texts.add(label.getText());
      if (child instanceof Container nested) collect(nested, texts);
    }
  }
}
