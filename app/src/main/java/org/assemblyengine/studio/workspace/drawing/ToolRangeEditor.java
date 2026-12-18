package org.assemblyengine.studio.workspace.drawing;

import java.util.List;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.setup.WizardStep;

/// Endpoints stay as text so an exact fraction never makes a round trip through floating point.
final class ToolRangeEditor extends DialogScaffold {
  private final JComboBox<String> range;
  private final JTextField from = new JTextField();
  private final JTextField to = new JTextField();
  private final JTextArea message = WizardStep.text("toolRangeMessage", "danger-text");
  private final JButton details = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private List<ToolClient.RangeState> ranges;

  /// @param close runs once when the editor is closed, however it is closed
  ToolRangeEditor(
      List<ToolClient.RangeState> ranges,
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
    from.addActionListener(event -> MenuBars.dispatch(context, "tools.range"));
    to.addActionListener(event -> MenuBars.dispatch(context, "tools.range"));
    intro("Use numbers such as -2, 0.5 or 1/3. This changes only the preview." + finishGuidance);
    details.setVisible(false);
    details.putClientProperty("studio.actionId", "tools.notice-details");
    details.addActionListener(event -> MenuBars.dispatch(context, "tools.notice-details"));
    body(
        WizardStep.page(
            FormLayout.form().field("Tool range", range).pair("From", from, "To", to),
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
    message.setText(text);
    details.setVisible(hasDetails);
    fit();
  }

  void states(List<ToolClient.RangeState> states) {
    ranges = List.copyOf(states);
  }
}
