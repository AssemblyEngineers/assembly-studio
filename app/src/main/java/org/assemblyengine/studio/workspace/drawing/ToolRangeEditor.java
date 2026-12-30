package org.assemblyengine.studio.workspace.drawing;

import java.awt.event.ActionEvent;
import java.util.List;
import java.util.Objects;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.setup.WizardStep;
import org.jspecify.annotations.Nullable;

/// Endpoints stay as text so an exact fraction never makes a round trip through floating point.
final class ToolRangeEditor extends DialogScaffold {
  private final JComboBox<String> range;
  private final JTextField from = new JTextField();
  private final JTextField to = new JTextField();
  private final JTextArea message = WizardStep.text("toolRangeMessage", "danger-text");
  private final JTextArea unshown = WizardStep.text("toolRangeLines", "text-secondary");
  private final JButton details = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private List<ToolClient.RangeState> ranges;
  // The field whose arrow key is being dispatched, or null.
  private @Nullable JTextField nudged;
  // The field the message asks a number for, or null while it says something else.
  private @Nullable JTextField asked;

  /// @param lines the ranges that have a line in the world
  /// @param close runs once when the editor is closed, however it is closed
  ToolRangeEditor(
      List<ToolClient.RangeState> ranges,
      List<String> lines,
      String finishGuidance,
      ActionContext context,
      Runnable close) {
    super(Width.COMPACT, Risk.ORDINARY);
    heading("Set the endpoints for the tool’s range.");
    this.ranges = List.copyOf(ranges);
    range =
        new JComboBox<>(ranges.stream().map(ToolClient.RangeState::name).toArray(String[]::new));
    range.getAccessibleContext().setAccessibleName("Tool range");
    from.getAccessibleContext().setAccessibleName("Range start");
    to.getAccessibleContext().setAccessibleName("Range end");
    message.getAccessibleContext().setAccessibleName("Tool range result");
    Runnable update =
        () -> {
          var value = this.ranges.get(range.getSelectedIndex()).value();
          from.setText(value.map(ToolClient.RangeValue::from).orElse(""));
          to.setText(value.map(ToolClient.RangeValue::to).orElse(""));
        };
    range.addActionListener(event -> update.run());
    update.run();
    bindNudge(from, context);
    bindNudge(to, context);
    clearWhenNumber(from);
    clearWhenNumber(to);
    from.addActionListener(event -> MenuBars.dispatch(context, "tools.range"));
    to.addActionListener(event -> MenuBars.dispatch(context, "tools.range"));
    intro("Use numbers such as -2, 0.5 or 1/3. This changes only the preview." + finishGuidance);
    lines(lines);
    details.setVisible(false);
    details.putClientProperty("studio.actionId", "tools.notice-details");
    details.addActionListener(event -> MenuBars.dispatch(context, "tools.notice-details"));
    body(
        WizardStep.page(
            FormLayout.form().field("Tool range", range).pair("From", from, "To", to),
            unshown,
            message,
            details));
    var preview = primary("Preview range");
    preview.putClientProperty("studio.actionId", "tools.range");
    preview.addActionListener(event -> MenuBars.dispatch(context, "tools.range"));
    onDismiss(close);
  }

  String range() {
    return (String) range.getSelectedItem();
  }

  String from() {
    return from.getText();
  }

  String to() {
    return to.getText();
  }

  void message(String text, boolean hasDetails) {
    asked = null;
    message.setText(text);
    details.setVisible(hasDetails);
    fit();
  }

  private void clearWhenNumber(JTextField field) {
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                numberTyped(field);
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                numberTyped(field);
              }

              @Override
              public void changedUpdate(DocumentEvent event) {}
            });
  }

  private void numberTyped(JTextField field) {
    if (field != asked) return;
    try {
      ExactNumber.parse(field.getText().strip());
    } catch (IllegalArgumentException stillNot) {
      return;
    }
    message("", false);
  }

  // Up and Down move a whole station in either field. Left and Right stay with the caret.
  private void bindNudge(JTextField field, ActionContext context) {
    bindNudge(field, context, "UP", "tools.station-next");
    bindNudge(field, context, "DOWN", "tools.station-previous");
  }

  private void bindNudge(JTextField field, ActionContext context, String key, String id) {
    field.getInputMap().put(KeyStroke.getKeyStroke(key), id);
    field
        .getActionMap()
        .put(
            id,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                nudged = field;
                try {
                  MenuBars.dispatch(context, id);
                } finally {
                  nudged = null;
                }
              }
            });
  }

  /// Whether an arrow key in one of the fields is being handled.
  boolean nudging() {
    return nudged != null;
  }

  /// Moves the number in the field whose arrow was pressed. An empty field starts at 0, and text
  /// that is not a number is left as it is for the builder to correct.
  void nudge(int by) {
    var field = Objects.requireNonNull(nudged);
    String text = field.getText().strip();
    try {
      field.setText(text.isEmpty() ? "0" : ExactNumber.parse(text).plus(by).canonical());
    } catch (IllegalArgumentException notANumber) {
      message("Enter a number to move it by one.", false);
      asked = field;
    }
  }

  /// Says which ranges have a line in the world, whose stations can also be pointed at.
  private void lines(List<String> ranges) {
    unshown.setText(
        "To point at the stations of "
            + String.join(" and ", ranges)
            + " in the view, use Pick stations in view.");
    unshown.setVisible(!ranges.isEmpty());
  }

  void states(List<ToolClient.RangeState> states, List<String> lines) {
    ranges = List.copyOf(states);
    lines(lines);
    fit();
  }
}
