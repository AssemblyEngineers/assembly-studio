package org.assemblyengine.studio.workspace.editor;

import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

/// A search bar owned by the editor panel. The supplier always resolves the selected document.
public final class EditorSearch extends StudioPanel {
  private final Supplier<RSyntaxTextArea> selected;
  private final JTextField query = new JTextField(16);
  private final JTextField replacement = new JTextField(12);
  private final JLabel status = Ui.small("", "text-secondary");
  private final JLabel replacementLabel = Ui.label("Replace with", "text-primary");
  private final JButton replace = Buttons.secondary("Replace", Buttons.Height.COMPACT);
  private final JButton replaceAll = Buttons.secondary("Replace all", Buttons.Height.COMPACT);
  private final JPanel replacementActions = Ui.row(StudioTheme.px("space-4"), replace, replaceAll);
  private boolean disposed;

  public EditorSearch(Supplier<RSyntaxTextArea> selected, Runnable close) {
    super(new BorderLayout());
    this.selected = selected;
    var label = Ui.label("Find", "text-primary");
    label.setLabelFor(query);
    replacementLabel.setLabelFor(replacement);
    var previous = Buttons.secondary("Previous", Buttons.Height.COMPACT);
    previous.addActionListener(e -> find(false));
    var next = Buttons.secondary("Next", Buttons.Height.COMPACT);
    next.addActionListener(e -> find(true));
    query.addActionListener(e -> find(true));
    query.getInputMap().put(KeyStroke.getKeyStroke("shift ENTER"), "findPrevious");
    query
        .getActionMap()
        .put(
            "findPrevious",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                find(false);
              }
            });
    replace.addActionListener(e -> replaceCurrent());
    replaceAll.addActionListener(e -> replaceAll());
    var closeButton = Buttons.secondary("Close", Buttons.Height.COMPACT);
    closeButton.addActionListener(e -> close.run());
    getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke("ESCAPE"), "closeSearch");
    getActionMap()
        .put(
            "closeSearch",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                close.run();
              }
            });
    var controls = new StudioPanel(new GridBagLayout());
    controls.setOpaque(false);
    addCell(controls, label, 0, 0, 0);
    addCell(controls, query, 1, 0, 1);
    addCell(controls, previous, 2, 0, 0);
    addCell(controls, next, 3, 0, 0);
    addCell(controls, closeButton, 4, 0, 0);
    addCell(controls, replacementLabel, 0, 1, 0);
    addCell(controls, replacement, 1, 1, 1);
    // Do not make Next as wide as Replace all. The fields need that space in the narrow editor.
    addCell(controls, replacementActions, 2, 1, 0, 3);
    // The result sits inside the field it answers, so a message never adds a row and moves the
    // text below the bar.
    query.putClientProperty("JTextField.trailingComponent", status);
    setOpaque(false);
    setName("editorSearch");
    add(PaneContent.bar(controls), BorderLayout.CENTER);
    setVisible(false);
  }

  private static void addCell(JPanel row, JComponent component, int x, int y, double weight) {
    addCell(row, component, x, y, weight, 1);
  }

  private static void addCell(
      JPanel row, JComponent component, int x, int y, double weight, int columns) {
    var constraints = new GridBagConstraints();
    constraints.gridx = x;
    constraints.gridy = y;
    constraints.gridwidth = columns;
    constraints.weightx = weight;
    constraints.fill = weight > 0 ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
    constraints.anchor = GridBagConstraints.BASELINE_LEADING;
    int gap = StudioTheme.px("space-4");
    constraints.insets = new Insets(y == 0 ? 0 : gap, x == 0 ? 0 : gap, 0, 0);
    row.add(component, constraints);
  }

  void showFind() {
    showSearch(false);
  }

  void showReplace() {
    showSearch(true);
  }

  private void showSearch(boolean replacing) {
    replacementLabel.setVisible(replacing);
    replacement.setVisible(replacing);
    replacementActions.setVisible(replacing);
    say("");
    setVisible(true);
    query.requestFocusInWindow();
    query.selectAll();
  }

  void documentChanged() {
    say("");
  }

  private void say(String result) {
    status.setText(result);
    query.getAccessibleContext().setAccessibleDescription(result.isEmpty() ? null : result);
  }

  void disposeSearch() {
    disposed = true;
    setVisible(false);
  }

  public void setQuery(String text) {
    query.setText(text);
  }

  public void setReplacement(String text) {
    replacement.setText(text);
  }

  public boolean find(boolean forward) {
    var area = area();
    var needle = query.getText();
    if (area == null || needle.isEmpty()) {
      say(needle.isEmpty() ? "Enter text to find" : "No editable file");
      return false;
    }
    String text = area.getText();
    int start = forward ? area.getSelectionEnd() : area.getSelectionStart() - 1;
    int match = forward ? text.indexOf(needle, start) : text.lastIndexOf(needle, start);
    if (match < 0) {
      match = forward ? text.indexOf(needle) : text.lastIndexOf(needle);
    }
    if (match < 0) {
      say("No matches");
      return false;
    }
    area.select(match, match + needle.length());
    say("");
    return true;
  }

  public boolean replaceCurrent() {
    var area = area();
    String needle = query.getText();
    if (area == null || needle.isEmpty()) return false;
    if (!needle.equals(area.getSelectedText())) {
      find(true);
      return false;
    }
    int first = area.getSelectionStart();
    String value = replacement.getText();
    if (!needle.equals(value)) area.replaceRange(value, first, area.getSelectionEnd());
    area.setCaretPosition(first + value.length());
    find(true);
    return true;
  }

  public int replaceAll() {
    var area = area();
    String needle = query.getText();
    if (area == null || needle.isEmpty()) return 0;
    String text = area.getText();
    int first = text.indexOf(needle);
    if (first < 0) {
      say("No matches");
      return 0;
    }
    String value = replacement.getText();
    int count = 1;
    int end = first + needle.length();
    var result = new StringBuilder(value);
    for (int match = text.indexOf(needle, end); match >= 0; match = text.indexOf(needle, end)) {
      result.append(text, end, match).append(value);
      end = match + needle.length();
      count++;
    }
    // Replace the matched range directly. Selecting and retyping the whole buffer goes
    // through Swing's input path and exposes an empty document between removal and insertion.
    if (!needle.equals(value)) area.replaceRange(result.toString(), first, end);
    say("Replaced " + count + (count == 1 ? " match." : " matches."));
    return count;
  }

  private RSyntaxTextArea area() {
    return disposed ? null : selected.get();
  }
}
