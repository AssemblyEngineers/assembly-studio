package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.jspecify.annotations.Nullable;

/// The header of the Plan pane. It is always about one plan, the one on show: its name and state,
/// what is true of it, the buttons that act on it (Apply, Render and the step that moves the design
/// on), and where Apply would send it. History and details follow in tabs.
///
/// The buttons keep their place when they cannot be pressed. The reason is their tooltip and
/// accessible description, and for Apply the sentence under the row, so nothing below moves as
/// availability changes. [PlanPane] decides availability; the header only places and styles.
final class PlanLead extends StudioPanel {
  static final String SHOW_CURRENT = "go.newest-plan";

  /// What the header says about the current design.
  ///
  /// @param sentence what is true of the current design and its newest plan, and which input
  ///   changed when one did
  /// @param server the server Apply would send a plan to, or null when the site has none chosen
  /// @param step the action that moves the design on, or null when there is none
  /// @param currentId the plan the current design would apply, or null when there is none
  /// @param stepLabel what the step's button says, or null for the action's own name
  /// @param movedOn whether the newest plan is applied and there is a next step to lead with
  record State(
      String sentence,
      @Nullable String server,
      @Nullable String step,
      @Nullable String currentId,
      @Nullable String stepLabel,
      boolean movedOn) {
    static final State NONE = new State("", null, null, null);

    State(String sentence, @Nullable String server, @Nullable String step) {
      this(sentence, server, step, null);
    }

    State(
        String sentence,
        @Nullable String server,
        @Nullable String step,
        @Nullable String currentId) {
      this(sentence, server, step, currentId, null, false);
    }
  }

  /// What the pane has on show, which decides the title and the buttons.
  ///
  /// @param title the name of the plan or receipt on show, or "No plan yet"
  /// @param fullTitle the title with the plan's whole id, for the tooltip and a screen reader
  /// @param sentence what to say instead of the current design's sentence, or null for that one
  /// @param earlier whether the plan on show is not the current one
  /// @param receipt whether a receipt is on show, which Apply and Render do not act on
  /// @param noPlan whether there is nothing to show yet
  record Shown(
      String title,
      String fullTitle,
      @Nullable String sentence,
      boolean earlier,
      boolean receipt,
      boolean noPlan) {
    static final Shown NOTHING = new Shown("No plan yet", "No plan yet", null, false, false, true);
  }

  private final JLabel title = Ui.label("", "text-primary");
  private final JPanel badge = new StudioPanel(new BorderLayout());
  private final Prose sentence = Prose.of("", "text-primary");
  private final JLabel destination = Ui.small("", "text-secondary");
  private final Prose applyBlock = Prose.small("", "text-secondary");
  private final JButton apply = Buttons.primary("Apply…", Buttons.Height.COMPACT);
  private final JButton render = Buttons.secondary("Render…", Buttons.Height.COMPACT);
  private final JButton step = Buttons.secondary("", Buttons.Height.COMPACT);
  private final Prose stepBlock = Prose.small("", "text-secondary");
  private final Prose applied = Prose.small("", "text-secondary");
  private final JPanel applyRow;
  private final Prose earlier = Prose.small("This is an earlier plan.", "text-secondary");
  private final JButton showCurrent = Buttons.link("Show current plan", Buttons.Height.COMPACT);
  private final JPanel earlierRow;
  private final JPanel actionRow;
  private @Nullable ActionContext actions;
  private @Nullable String action;
  private State state = State.NONE;
  private Shown shown = Shown.NOTHING;

  PlanLead() {
    super(new BorderLayout());
    setOpaque(false);
    setName("planLead");
    int gap = StudioTheme.px("space-4");
    title.setName("selectedPlanTitle");
    badge.setOpaque(false);
    sentence.setName("planLeadSentence");
    destination.setName("planLeadDestination");
    applyBlock.setName("selectedPlanApplyReason");
    step.setName("planLeadStep");
    step.addActionListener(event -> {
      if (actions != null && action != null) MenuBars.dispatch(actions, action);
    });
    apply.setName("applyPlan");
    apply.getAccessibleContext().setAccessibleName("Apply selected plan");
    apply.putClientProperty("studio.actionId", "server.apply");
    render.setName("renderPlan");
    render.getAccessibleContext().setAccessibleName("Render selected plan");
    render.putClientProperty("studio.actionId", "plan.render");
    stepBlock.setName("planLeadStepReason");
    applied.setName("planLeadApplied");
    earlier.setName("planLeadEarlier");
    showCurrent.setName("planLeadShowCurrent");
    showCurrent.putClientProperty("studio.actionId", SHOW_CURRENT);
    showCurrent.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, SHOW_CURRENT);
    });
    var identity = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
    identity.setOpaque(false);
    identity.add(title);
    identity.add(badge, BorderLayout.EAST);
    actionRow = new WrapRow(StudioTheme.px("space-6"), apply, render, step);
    actionRow.setName("selectedPlanActions");
    earlierRow = Ui.column(gap, earlier, Ui.row(0, showCurrent));
    // The pane decides whether the reason shows, so the header hides the row around it.
    applyRow = Ui.column(0, applyBlock);
    add(
        Ui.column(
            gap,
            identity,
            sentence,
            actionRow,
            stepBlock,
            applyRow,
            destination,
            applied,
            earlierRow),
        BorderLayout.CENTER);
    // The header opens the pane, so it keeps the content inset the Site and Inspector panes start
    // at and its title lines up with theirs when the person switches tabs.
    int inset = PaneContent.inset();
    setBorder(Ui.pad(inset, inset, StudioTheme.px("space-8"), inset));
    show(State.NONE, Shown.NOTHING);
  }

  void attachActions(ActionContext actions) {
    this.actions = actions;
  }

  void show(State state, Shown shown) {
    this.state = state;
    this.shown = shown;
    // A recorded sample has no current design of its own to lead with.
    // An applied change is on show by itself there, and needs its name and the way back.
    setVisible(state != State.NONE || shown.receipt());
    boolean onCurrent = !shown.earlier() && !shown.receipt();
    // The next plan leads, and the applied one stays behind it.
    boolean behind = state.movedOn() && onCurrent && !shown.noPlan();
    var next = "Next plan";
    PlanPane.exactText(title, behind ? next : shown.title(), behind ? next : shown.fullTitle());
    badge.setVisible(!behind);
    sentence.setText(shown.sentence() != null ? shown.sentence() : state.sentence());
    sentence.setVisible(!sentence.getText().isEmpty());
    destination.setText(
        state.server() == null
            ? "Apply asks for a server. None is chosen for this site."
            : "Apply sends this plan to " + state.server() + ".");
    destination.setVisible(!shown.receipt() && !behind);
    applied.setText(shown.title() + " is applied. Render and the summary below are about it.");
    applied.setVisible(behind);
    earlierRow.setVisible(!onCurrent);
    earlier.setVisible(!shown.receipt());
    apply.setVisible(!shown.receipt() && !behind);
    applyRow.setVisible(!behind);
    render.setVisible(!shown.receipt());
    showStep(onCurrent ? state.step() : null, behind);
    restyle();
  }

  private void showStep(@Nullable String offered, boolean first) {
    // Apply and Render have buttons of their own.
    action = "server.apply".equals(offered) || "plan.render".equals(offered) ? null : offered;
    step.setVisible(action != null && Actions.has(action));
    actionRow.setComponentZOrder(step, first ? 0 : actionRow.getComponentCount() - 1);
    var reason = (String) null;
    if (action != null && step.isVisible()) {
      var label = state.stepLabel();
      step.setText(label != null ? label : Actions.get(action).name());
      reason = actions == null ? null : actions.unavailableReason(action);
      Buttons.block(step, reason);
    }
    // A step the builder waits on says why in words, not only in its tooltip.
    var said = state.stepLabel() == null || reason == null ? "" : reason;
    stepBlock.setText(said);
    stepBlock.setVisible(!said.isEmpty() && !said.equals(sentence.getText()));
  }

  /// Apply is the main button while it can open and the lead step is not something else to do
  /// first. Otherwise the step is, and Apply stays beside it. Called after availability changes.
  void restyle() {
    boolean stepFirst = step.isVisible() && Buttons.acts(step);
    Buttons.main(apply, !stepFirst);
    Buttons.main(step, stepFirst);
  }

  /// Whether the header shows a button for `action`, pressable or not.
  boolean offers(String action) {
    return isVisible() && step.isVisible() && action.equals(this.action);
  }

  String sentence() {
    return sentence.getText();
  }

  String destination() {
    return destination.getText();
  }

  State state() {
    return state;
  }

  Shown shown() {
    return shown;
  }

  JButton step() {
    return step;
  }

  JButton apply() {
    return apply;
  }

  JButton render() {
    return render;
  }

  JLabel title() {
    return title;
  }

  JPanel badge() {
    return badge;
  }

  Prose applyBlock() {
    return applyBlock;
  }

  JButton showCurrent() {
    return showCurrent;
  }

  Prose earlierLine() {
    return earlier;
  }
}
