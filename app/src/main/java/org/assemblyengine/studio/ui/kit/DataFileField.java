package org.assemblyengine.studio.ui.kit;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.util.Objects;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// A setting that names a file: the value, a button that lists the files it can name, a button that
/// opens the one it names, and a line under them that says what Studio knows about that file.
///
/// The value stays an ordinary field, so a path can still be typed, and choosing from the list
/// types it and commits the field as Enter does. Every method is called on the event thread.
public final class DataFileField extends StudioPanel {
  private final JComponent value;
  private final @Nullable JButton choose;
  private final JButton open;
  private final StudioPanel status = new StudioPanel(new BorderLayout(px("space-4"), 0));
  private final JLabel mark = new JLabel();
  private final Prose note = Prose.small("", "text-secondary");
  private final @Nullable String described;
  private int widthHint;

  /// @param value the field, or a label when nothing can be edited
  /// @param label the setting's name, for the buttons' accessible names
  /// @param choosing shows the files, or null when the value cannot be changed
  /// @param opening opens the file the value names
  public DataFileField(
      JComponent value, String label, @Nullable Runnable choosing, Runnable opening) {
    super(new GridBagLayout());
    setOpaque(false);
    this.value = value;
    described = value.getAccessibleContext().getAccessibleDescription();
    var at = new GridBagConstraints();
    at.gridy = 0;
    at.weightx = 1;
    at.fill = GridBagConstraints.HORIZONTAL;
    at.anchor = GridBagConstraints.LINE_START;
    add(value, at);
    at.weightx = 0;
    at.fill = GridBagConstraints.NONE;
    at.insets = new Insets(0, px("space-4"), 0, 0);
    choose = choosing == null ? null : chooser(label, choosing);
    if (choose != null) add(choose, at);
    open = Buttons.secondary("Open", Buttons.Height.COMPACT);
    open.getAccessibleContext().setAccessibleName("Open the file of " + label);
    open.addActionListener(event -> opening.run());
    open.setEnabled(false);
    add(open, at);
    addStatus();
    if (choosing != null && value instanceof JTextField field) bindList(field, choosing);
  }

  private static JButton chooser(String label, Runnable choosing) {
    var button =
        Buttons.quiet(
            Icons.get("chevron-down", px("icon-sm"), "text-secondary"),
            "Choose a file for " + label,
            Buttons.Height.COMPACT);
    // The list is a part of this form, so Tab reaches it as it reaches the value.
    button.setFocusable(true);
    // A click must not take the focus from the value: that commits what is typed, and the button is
    // unavailable while that is written.
    button.setRequestFocusEnabled(false);
    button.addActionListener(event -> choosing.run());
    return button;
  }

  private void addStatus() {
    status.setOpaque(false);
    // The value's accessible description carries the line, so Tab passes it by.
    note.setFocusable(false);
    mark.setVerticalAlignment(JLabel.TOP);
    mark.setIcon(Icons.get("error", px("icon-sm"), "danger-text"));
    status.add(mark, BorderLayout.LINE_START);
    status.add(note, BorderLayout.CENTER);
    status.setVisible(false);
    var at = new GridBagConstraints();
    at.gridx = 0;
    at.gridy = 1;
    at.gridwidth = GridBagConstraints.REMAINDER;
    at.weightx = 1;
    at.fill = GridBagConstraints.HORIZONTAL;
    at.insets = new Insets(px("space-4"), 0, 0, 0);
    add(status, at);
  }

  private static void bindList(JTextField field, Runnable choosing) {
    field.getInputMap().put(KeyStroke.getKeyStroke("alt DOWN"), "chooseDataFile");
    field
        .getActionMap()
        .put(
            "chooseDataFile",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                choosing.run();
              }
            });
  }

  /// The field that holds the value, or the label that shows it.
  public JComponent input() {
    return value;
  }

  /// Names the buttons after the field, so each row's controls can be told apart.
  @Override
  public void setName(String name) {
    super.setName("file-" + name);
    open.setName("open-" + name);
    if (choose != null) choose.setName("choose-" + name);
  }

  /// Takes the width the control will get, so the line's height is measured at the width it wraps
  /// in.
  void setWidthHint(int width) {
    widthHint = width;
    hintNote();
  }

  private void hintNote() {
    if (widthHint <= 0) return;
    int beside = mark.isVisible() ? mark.getPreferredSize().width + px("space-4") : 0;
    note.setWidthHint(Math.max(1, widthHint - beside));
  }

  /// Holds the list back while the form writes, since a choice made then would be dropped.
  public void writing(boolean writing) {
    if (choose != null) choose.setEnabled(!writing);
  }

  /// Shows what is known about the file the value names.
  ///
  /// @param text one line, or null for none
  /// @param problem whether the line says something is wrong
  /// @param openable whether there is a file to open
  public void state(@Nullable String text, boolean problem, boolean openable) {
    open.setEnabled(openable);
    boolean changed = !Objects.equals(text == null ? "" : text, note.getText());
    note.setText(text == null ? "" : text);
    note.getAccessibleContext().setAccessibleName(text);
    mark.setVisible(problem);
    status.setVisible(text != null);
    hintNote();
    String help = described == null ? "" : described;
    value
        .getAccessibleContext()
        .setAccessibleDescription(
            text == null ? described : (help.isEmpty() ? text : help + " " + text));
    if (!changed) return;
    revalidate();
    repaint();
  }

  public boolean opens() {
    return open.isEnabled();
  }
}
