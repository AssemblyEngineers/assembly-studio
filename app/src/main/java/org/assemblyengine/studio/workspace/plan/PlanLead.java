package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The top of the Plan pane: what a plan of the current design would change next, where Apply would
/// send it, and the one step to take. Saved plans and receipts follow it as history.
///
/// The step keeps its place when it cannot be pressed. Its reason is the sentence above it, and its
/// accessible description, so nothing below moves as availability changes.
final class PlanLead extends StudioPanel {
  /// What the lead says.
  ///
  /// @param sentence what is true of the current design and its newest plan, and which input
  ///   changed when one did
  /// @param server the server Apply would send a plan to, or null when the site has none chosen
  /// @param step the action that moves the design on, or null when there is none
  record State(String sentence, String server, String step) {
    static final State NONE = new State("", null, null);
  }

  private final Prose sentence = Prose.of("", "text-primary");
  private final JLabel destination = Ui.small("", "text-secondary");
  private final JButton step = Buttons.secondary("", Buttons.Height.COMPACT);
  private ActionContext actions;
  private String action;

  PlanLead() {
    super(new BorderLayout());
    setOpaque(false);
    setName("planLead");
    int gap = StudioTheme.px("space-4");
    var heading = Ui.heading("Current design");
    sentence.setName("planLeadSentence");
    destination.setName("planLeadDestination");
    step.setName("planLeadStep");
    step.addActionListener(event -> {
      if (actions != null && action != null) MenuBars.dispatch(actions, action);
    });
    add(Ui.column(gap, heading, sentence, destination, Ui.row(0, step)), BorderLayout.CENTER);
    // The lead opens the pane, so it keeps the content inset the Site and Inspector panes start at
    // and its heading lines up with theirs when the person switches tabs.
    int inset = PaneContent.inset();
    setBorder(Ui.pad(inset, inset, StudioTheme.px("space-8"), inset));
    show(State.NONE);
  }

  void attachActions(ActionContext actions) {
    this.actions = actions;
  }

  void show(State state) {
    // A recorded sample has no current design of its own to lead with.
    setVisible(state != State.NONE);
    sentence.setText(state.sentence());
    destination.setText(
        state.server() == null
            ? "Apply asks for a server. None is chosen for this site."
            : "Apply sends a plan to " + state.server() + ".");
    action = state.step();
    step.setVisible(action != null && Actions.has(action));
    if (!step.isVisible()) return;
    step.setText(Actions.get(action).name());
    var reason = actions == null ? null : actions.unavailableReason(action);
    Buttons.block(step, reason);
  }

  /// Whether the lead shows a button for `action`, pressable or not.
  boolean offers(String action) {
    return isVisible() && step.isVisible() && action.equals(this.action);
  }

  String sentence() {
    return sentence.getText();
  }

  String destination() {
    return destination.getText();
  }

  JButton step() {
    return step;
  }
}
