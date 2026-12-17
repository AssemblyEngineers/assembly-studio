package org.assemblyengine.studio.workspace.editor;

import java.awt.Component;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.ListRows;

/// Asks which of several design locations to go to.
public final class LanguageLocationPicker {
  private LanguageLocationPicker() {}

  static LanguageLocation choose(Component parent, String action, List<LanguageLocation> choices) {
    var list = locationsList(choices);
    var scaffold = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Choose where to go in the design.");
    scaffold.fill(new JScrollPane(list), 8);
    scaffold.initialFocus(list);
    scaffold.closeLabel("Cancel");
    var chosen = new AtomicReference<LanguageLocation>();
    Runnable accept =
        () -> {
          var selection = list.getSelectedValue();
          if (selection == null) return;
          chosen.set(selection);
          scaffold.dismiss();
        };
    scaffold.primary("Go to location").addActionListener(event -> accept.run());
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            if (event.getClickCount() == 2) accept.run();
          }
        });
    scaffold.showModal(parent, action);
    return chosen.get();
  }

  public static JList<LanguageLocation> locationsList(List<LanguageLocation> choices) {
    var model = new DefaultListModel<LanguageLocation>();
    model.addAll(choices);
    var list = new JList<>(model);
    list.setName("languageLocations");
    list.getAccessibleContext().setAccessibleName("Locations");
    ListRows.install(list, choice -> new ListRows.Cell(choice.label(), null));
    list.setSelectedIndex(0);
    return list;
  }
}
