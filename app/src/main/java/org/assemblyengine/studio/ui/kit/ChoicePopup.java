package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// Search and list mechanics shared by Inspector pickers. The owner decides what Enter submits.
final class ChoicePopup<T> extends JPopupMenu {
  private final JTextField search = new JTextField();
  private final DefaultListModel<T> matches = new DefaultListModel<>();
  private final JList<T> choices = new JList<>(matches);
  private final JLabel empty;
  private boolean dismissed;
  private Runnable onDismiss = () -> {};

  ChoicePopup(int width, boolean searchable, JLabel empty) {
    this.empty = empty;
    choices.setFixedCellWidth(Math.max(1, width - StudioTheme.px("space-24")));
    var panel = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
    if (searchable) panel.add(search, BorderLayout.NORTH);
    panel.add(new JScrollPane(choices), BorderLayout.CENTER);
    panel.add(empty, BorderLayout.SOUTH);
    add(panel);
  }

  JTextField search() {
    return search;
  }

  JList<T> choices() {
    return choices;
  }

  @Override
  public void setVisible(boolean visible) {
    // Key and mouse actions can still arrive from a popup whose interaction has ended.
    boolean ending = !visible && !dismissed;
    if (!visible) dismissed = true;
    super.setVisible(visible && !dismissed);
    if (ending) onDismiss.run();
  }

  /// Runs `listener` once, when the popup's interaction ends.
  void onDismiss(Runnable listener) {
    onDismiss = listener;
  }

  boolean dismissed() {
    return dismissed;
  }

  int textWidth() {
    return Math.max(1, choices.getFixedCellWidth() - StudioTheme.px("space-12"));
  }

  void onQuery(Consumer<String> filter) {
    search
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                update();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                update();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                update();
              }

              private void update() {
                filter.accept(search.getText().strip().toLowerCase(Locale.ROOT));
              }
            });
  }

  void showMatches(List<T> found, @Nullable Object preferredSelection) {
    matches.clear();
    found.forEach(matches::addElement);
    if (!matches.isEmpty()) {
      if (preferredSelection != null) choices.setSelectedValue(preferredSelection, true);
      if (choices.getSelectedIndex() < 0) choices.setSelectedIndex(0);
    }
    choices.setVisibleRowCount(Math.clamp(matches.size(), 1, 5));
    empty.setVisible(matches.isEmpty());
  }

  void moveSelection(int step) {
    if (matches.isEmpty()) return;
    choices.setSelectedIndex(Math.clamp(choices.getSelectedIndex() + step, 0, matches.size() - 1));
  }

  void acceptOnRowClick(Runnable accept) {
    choices.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            // JList returns the nearest row even when the pointer is over blank space.
            var point = event.getPoint();
            int index = choices.locationToIndex(point);
            if (index >= 0 && choices.getCellBounds(index, index).contains(point)) accept.run();
          }
        });
  }
}
