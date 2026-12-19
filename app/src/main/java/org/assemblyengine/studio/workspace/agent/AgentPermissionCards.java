package org.assemblyengine.studio.workspace.agent;

import static org.assemblyengine.studio.workspace.agent.AgentPanel.note;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.swing.AbstractAction;
import javax.swing.ActionMap;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.agent.AgentGate;
import org.assemblyengine.studio.agent.AgentGrant;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Pending;
import org.assemblyengine.studio.workspace.agent.AgentThread.CallRow;
import org.assemblyengine.studio.workspace.dock.PinnedFoot;

/// Owns the permission interaction on the event dispatch thread. The panel supplies turn admission
/// and lifecycle events. Only the installed card may answer the head of the queue.
final class AgentPermissionCards {
  enum Choice {
    ALLOW("agent.allow", "agentAllow"),
    ALWAYS("agent.allow-always", "agentAlwaysAllow"),
    REJECT("agent.reject", "agentReject");

    private final String id;
    private final String componentName;

    Choice(String id, String componentName) {
      this.id = id;
      this.componentName = componentName;
    }

    /// The choice of the agent's that answers for this one. Always allow answers with allow once:
    /// the rule it adds is Studio's own, and the agent's own allow always is never sent.
    Optional<PermissionOption> option(Pending pending) {
      return this == REJECT ? pending.rejectOnce() : pending.allowOnce();
    }
  }

  private record HeldCall(Pending pending, CallRow row) {}

  private record PermissionChoices(WrapRow row, String labels) {}

  /// Said under the choices when Always allow is one of them.
  static final String ALWAYS_SCOPE = "Always allow lasts until this agent is disconnected.";

  /// What each choice says on hover when the keys are not in its group: the keymap shortcut, if the
  /// action has one. Allow has none, so nothing the agent may do to the files is one stroke away.
  private static final Map<Choice, String> HINTS =
      Map.of(
          Choice.ALLOW, "Use Allow once from the command palette",
          Choice.ALWAYS, "Use Always allow from the command palette",
          Choice.REJECT, "Shortcut: " + Actions.get("agent.reject").keyText());

  /// The same when the keys are in the group of choices.
  private static final Map<Choice, String> PLAIN_KEYS =
      Map.of(Choice.ALLOW, "Return", Choice.ALWAYS, "A", Choice.REJECT, "Escape");

  static final String NETWORK =
      "This is a network request: a command the agent runs wants to reach another computer. If"
          + " you allow it, what the command sends leaves your computer.";

  static final String ONLY_PERMANENT =
      "The agent offered only permanent permission for this, which Studio doesn’t grant.";

  static final String SAME_IDS =
      "Studio refused this request. Two of its choices had the same id, so an answer would not"
          + " say which was meant.";

  private final AgentPanel panel;
  private final AgentThread thread;
  private final ActionContext actions;
  private final Path site;
  private final AgentPermissions queue;
  private final AgentGrants grants;
  private final JPanel view = new StudioPanel(new BorderLayout());
  private HeldCall held;
  private Card installed;
  // The policy of the open session, which the gate and the Always allow offer judge by.
  private AgentPolicy policy;

  AgentPermissionCards(
      AgentPanel panel, AgentThread thread, ActionContext actions, Path site, AgentGrants grants) {
    this.panel = panel;
    this.thread = thread;
    this.actions = actions;
    this.site = site;
    this.grants = grants;
    queue = new AgentPermissions(resolution -> panel.render(() -> recorded(resolution)));
    configurePermissionFocus();
  }

  void trackViewport(JViewport viewport) {
    // Scrolling can copy pixels already drawn. Repaint when the choices move over the card.
    viewport.addChangeListener(event -> {
      if (installed != null && installed.foot.place()) viewport.repaint();
    });
  }

  /// The card of the request waiting for an answer, or null when none is.
  JComponent request() {
    return queue.first() != null && view.isVisible() ? view : null;
  }

  int size() {
    return queue.size();
  }

  /// Studio answers the request itself when the gate rules on it, and otherwise queues it for the
  /// builder.
  void offer(
      Session accepting,
      PermissionRequest request,
      CompletableFuture<PermissionDecision> answer,
      AgentPolicy sessionPolicy) {
    // Only the current connection's policy is kept. A late request from one that was replaced is
    // answered cancelled below, and must not decide what the next card offers Always allow for.
    if (accepting != null) policy = sessionPolicy;
    if (sessionPolicy != null && accepting != null && !request.sameIds()) {
      // The gate judges the call as the builder would be shown it: what the agent said of it
      // before, with this request merged in.
      var call = thread.callFor(request.tool()).latest();
      var ruling = AgentGate.judge(request, call, sessionPolicy, grants.all());
      if (queue.answerForStudio(accepting, request, answer, ruling)) return;
    }
    switch (queue.offer(accepting, request, answer)) {
      case FIRST -> showFirst();
      case REFUSED -> panel.presentationChanged();
      case IGNORED, QUEUED -> {}
    }
  }

  private void showFirst() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    showAndRefresh();
    if (arrival(focus) != null) focusCard();
  }

  /// What gets the keys when a request arrives while `focus` has them, or null when the builder
  /// keeps them.
  Component arrival(Component focus) {
    return takesKeys(focus) ? keysTarget(false) : null;
  }

  /// Whether a request that has just arrived takes the keys from `focus`. A builder typing a
  /// message keeps them: a Return meant for the message cannot reach a choice. An empty draft has
  /// nothing to lose, but a key the builder is about to type must not land on a choice either, so
  /// the keys go to the card, which no key acts on. Tab then reaches the choices. The pane offers
  /// "Show request" when the request left the keys where they were.
  private boolean takesKeys(Component focus) {
    if (focus != null && panel.drafting(focus)) return panel.draftEmpty();
    return focus == null || SwingUtilities.isDescendingFrom(focus, panel);
  }

  /// Brings the request into view with the keys on its card, which no key acts on, so a key the
  /// builder was already pressing cannot answer it.
  private void focusCard() {
    focus(false);
  }

  /// Brings the request into view with the keys on Allow once.
  void focus() {
    focus(true);
  }

  private void focus(boolean onChoice) {
    var pending = queue.first();
    if (pending == null) return;
    panel.setTranscriptMode(false);
    SwingUtilities.invokeLater(() -> {
      if (!panel.isShowing() || !queue.isFirst(pending)) return;
      view.scrollRectToVisible(new Rectangle(view.getSize()));
      keysTarget(onChoice).requestFocusInWindow();
    });
  }

  /// The card, or its first choice when `onChoice` and there is one.
  private Component keysTarget(boolean onChoice) {
    var card = installed;
    var choice = card == null || !onChoice ? null : card.firstChoice();
    return choice != null ? choice : view;
  }

  void cancelAll() {
    // Completing an answer can call back synchronously while the queue is being drained.
    installed = null;
    queue.cancelAll();
    panel.render(this::renderCard);
  }

  void recordReplay(PermissionRequest request, PermissionDecision decision) {
    queue.recordReplay(request, decision);
  }

  String unavailableReason(Choice action) {
    if (installed == null || !installed.isCurrent()) return "No permission request is pending.";
    return choiceUnavailable(installed, action);
  }

  private static String choiceUnavailable(Card card, Choice action) {
    if (action.option(card.call.pending()).isEmpty())
      return "The agent did not offer this permission choice.";
    if (action == Choice.ALWAYS && card.always.isEmpty())
      return "Studio can’t offer Always allow for this request.";
    return null;
  }

  void decide(Choice action) {
    var card = installed;
    if (card == null || !card.isCurrent()) return;
    if (action == Choice.ALWAYS) card.alwaysAllow();
    else action.option(card.call.pending()).ifPresent(card::answer);
  }

  private void showAndRefresh() {
    panel.render(this::renderCard);
    panel.refresh();
  }

  private boolean hasFocus() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    return focus != null && SwingUtilities.isDescendingFrom(focus, view);
  }

  private void renderCard() {
    installed = null;
    view.removeAll();
    releaseAnsweredCall();
    var pending = queue.first();
    if (pending == null) view.setVisible(false);
    else install(pending);
    view.revalidate();
    view.repaint();
  }

  private void releaseAnsweredCall() {
    if (held == null) return;
    var row = held.row();
    row.decision.removeAll();
    if (queue.isFirst(held.pending())) return;
    // Once answered, the row catches up with what the agent sent while it was held.
    row.release();
    row.status();
    row.refreshDetails();
    row.revalidate();
    held = null;
  }

  private void install(Pending pending) {
    if (held == null) {
      // Merge the request once, then hold the row at exactly what the card describes.
      var row = thread.callFor(pending.request().tool());
      row.hold();
      held = new HeldCall(pending, row);
    }
    var card = new Card(held);
    var row = held.row();
    view.add(card.foot, BorderLayout.CENTER);
    view.setVisible(true);
    row.decision.add(view);
    row.status();
    row.revalidate();
    var root = SwingUtilities.getRootPane(panel);
    if (root != null) root.setDefaultButton(null);
    row.refreshDetails();
    installed = card;
  }

  private void configurePermissionFocus() {
    view.setOpaque(false);
    view.setVisible(false);
    view.setFocusable(true);
    view.setName("agentPermissionCard");
    view.getAccessibleContext().setAccessibleName("Permission requested");
    int permissionFocus = StudioTheme.px("stroke-focus");
    var hiddenRing = Ui.pad(permissionFocus, permissionFocus, permissionFocus, permissionFocus);
    view.setBorder(hiddenRing);
    // A request is brought into view when it gets its size, wherever the keyboard focus is: one
    // left under the bar at the foot of the pane is a request with choices nobody can see. Only
    // a change of its size does this, so reading back up the conversation is not undone by rows
    // that move it.
    view.addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent event) {
            if (queue.first() != null && view.isVisible())
              view.scrollRectToVisible(new Rectangle(view.getSize()));
          }
        });
    view.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            view.setBorder(Ui.outline("focus-ring", permissionFocus, false));
          }

          @Override
          public void focusLost(FocusEvent event) {
            view.setBorder(hiddenRing);
          }
        });
  }

  private void recorded(AgentPermissions.Resolution resolution) {
    var tool = resolution.request().tool();
    var row = thread.callFor(tool);
    // The outcome is Studio's word too, never the agent's label.
    var label =
        switch (resolution.outcome()) {
          case AMBIGUOUS -> "Refused by Studio";
          case CANCELLED -> "Cancelled";
          case DENIED -> "Denied";
          case ALLOWED_ONCE -> "Allowed once";
          case ALLOWED_BY_STUDIO -> "Allowed by Studio";
          case ALLOWED_BY_GRANT -> "Allowed by Always allow";
          case DENIED_BY_STUDIO -> "Denied by Studio";
          case ALWAYS_ALLOWED -> "Always allowed";
          case REJECTED_ONCE -> "Rejected once";
          case ALWAYS_DENIED -> "Always denied";
          case ANSWERED -> "Answered";
        };
    var outcome = resolution.outcome();
    // A call Studio allowed is an ordinary step in its run: it stays folded away like one that
    // needed no permission, and says why Studio let it run when the run is opened. Anything Studio
    // refused or the builder decided stays in view.
    boolean quiet =
        outcome == AgentPermissions.Outcome.ALLOWED_BY_STUDIO
            || outcome == AgentPermissions.Outcome.ALLOWED_BY_GRANT;
    if (quiet) row.allowed(label, resolution.reason());
    else row.decided(label, turnedDown(outcome));
    boolean refused = outcome == AgentPermissions.Outcome.AMBIGUOUS;
    boolean denied = outcome == AgentPermissions.Outcome.DENIED_BY_STUDIO;
    if (refused || denied) {
      row.refusal.setText(refused ? SAME_IDS : resolution.reason());
      row.refusal.setVisible(true);
    }
    row.status();
    var said = tool.command().orElse(tool.title()).code() + "\n" + label;
    var detail =
        refused
            ? SAME_IDS
            : resolution.reason().isEmpty() ? said : said + ": " + resolution.reason();
    panel.permissionRecorded(tool, detail);
  }

  /// Whether an outcome is the request being turned down, rather than allowed or answered.
  private static boolean turnedDown(AgentPermissions.Outcome outcome) {
    return switch (outcome) {
      case AMBIGUOUS, CANCELLED, DENIED, REJECTED_ONCE, ALWAYS_DENIED, DENIED_BY_STUDIO -> true;
      default -> false;
    };
  }

  /// Studio's name for a choice, by the kind the protocol gives it. A kind Studio does not know is
  /// named as that, and never by the label the agent gave it.
  private static String choiceName(String kind) {
    return switch (kind) {
      case "allow_once" -> "Allow once";
      case "allow_always" -> "Always allow";
      case "reject_once" -> "Deny once";
      case "reject_always" -> "Always deny";
      default -> "Choice of unknown kind";
    };
  }

  /// One line saying how far an answer reaches, from what each offered choice does when Studio
  /// sends it. Allow once, Deny once and Studio's own Deny end this request and nothing else. An
  /// Always deny is the agent's to keep, and Studio cannot see for how long. A choice of a kind
  /// Studio doesn't know may do either.
  static String reach(List<PermissionOption> options) {
    var once = new ArrayList<String>();
    boolean denies = false;
    boolean always = false;
    boolean unknown = false;
    for (var option : options) {
      denies |= AgentPermissions.rejects(option);
      switch (option.kind()) {
        case "allow_once", "reject_once" -> once.add(choiceName(option.kind()));
        case "reject_always" -> always = true;
        default -> unknown = true;
      }
    }
    if (!denies) once.add("Deny");
    var line = new StringBuilder();
    if (!once.isEmpty()) {
      line.append(String.join(" and ", once))
          .append(once.size() == 1 ? " covers" : " cover")
          .append(" this request only.");
    }
    if (always) {
      line.append(line.isEmpty() ? "" : " ")
          .append("Always deny also covers later requests like this one, for as long as the agent")
          .append(" keeps it.");
    }
    if (unknown) {
      line.append(line.isEmpty() ? "" : " ")
          .append("A choice of unknown kind may reach beyond this request, and Studio can’t tell")
          .append(" how far.");
    }
    return line.toString();
  }

  /// The exact text of what a request asks to allow, in code mode: the command of a call that runs
  /// one, and otherwise every file the call names, each on its own line. Empty when the agent gave
  /// none.
  private static String exactText(AgentToolText.Asked asked) {
    if (asked.kind() == AgentToolText.Kind.TERMINAL || asked.files().isEmpty())
      return asked.exact().map(AgentSaid::code).orElse("");
    if (asked.files().size() == 1) return asked.files().getFirst().code();
    return fileLines(asked.files());
  }

  /// One line for each file, in code mode. A path that holds a line break shows its first line and
  /// a mark that there is more, so no path can add a line that reads as another file.
  private static String fileLines(List<AgentSaid> files) {
    var lines = new StringBuilder();
    for (var file : files)
      lines.append(lines.isEmpty() ? "" : "\n").append(file.codeLine(AgentLimits.TITLE));
    return lines.toString();
  }

  private final class Card {
    private final HeldCall call;
    private final PinnedFoot foot;
    // The rule Always allow would add, judged by the request as the builder is shown it.
    private final Optional<AgentGrant> always;
    private JButton allowButton;
    private JButton rejectButton;
    private JButton denyButton;

    Card(HeldCall call) {
      this.call = call;
      always =
          policy == null
              ? Optional.empty()
              : AgentGate.offer(call.pending().request(), call.row().fields, policy);
      foot = build();
    }

    private PinnedFoot build() {
      var request = call.pending().request();
      // The card describes the agent's account of the call. It cannot verify what the agent runs.
      var asked = AgentToolText.asked(call.row().fields, site, request.network());
      int gap = StudioTheme.px("space-6");
      int inset = StudioTheme.px("space-8");
      var parts = new ArrayList<Component>();
      var heading = Ui.title("Permission requested · " + asked.kind().card());
      heading.setName("agentPermissionTitle");
      parts.add(heading);
      boolean runs = asked.kind() == AgentToolText.Kind.TERMINAL;
      var exact = exactText(asked);
      addPermissionSubject(parts, asked, runs, exact);
      addPermissionWrites(parts, asked, runs);
      addPermissionContext(parts, request, asked);
      var choices = permissionChoices();
      var after = permissionChoiceDetails(request, choices.labels());
      view.getAccessibleContext()
          .setAccessibleDescription(exact.isEmpty() ? asked.unsaid() : asked.says() + " " + exact);
      return new PinnedFoot(
          Ui.column(gap, parts.toArray(Component[]::new)),
          choices.row(),
          after.isEmpty() ? null : Ui.column(gap, after.toArray(Component[]::new)),
          gap,
          inset,
          "warning-bg");
    }

    private boolean isCurrent() {
      return installed == this && queue.isFirst(call.pending());
    }

    /// The choice the keys go to when a request arrives: Allow once, or the one the agent gave.
    private JButton firstChoice() {
      if (allowButton != null) return allowButton;
      return rejectButton != null ? rejectButton : denyButton;
    }

    private void answer(PermissionOption option) {
      boolean focused = hasFocus();
      if (!isCurrent() || !queue.answer(call.pending(), option)) return;
      showAndKeepFocus(focused);
    }

    /// Turns a request down when the agent offered no choice that does.
    private void deny() {
      boolean focused = hasFocus();
      if (isCurrent() && queue.deny(call.pending())) showAndKeepFocus(focused);
    }

    /// The answered card leaves with the button that had the keys. They go to the next request, or
    /// else to the call just answered, where its outcome now shows, so the next key does not land
    /// on whatever control the window picks.
    private void showAndKeepFocus(boolean focused) {
      showAndRefresh();
      if (!focused) return;
      if (queue.first() != null) focusCard();
      else if (shown(call.row().toggle)) FocusReturn.request(call.row().toggle);
      else panel.focusDraft();
    }

    private boolean shown(Component component) {
      for (var at = component; at != null && at != panel; at = at.getParent())
        if (!at.isVisible()) return false;
      return SwingUtilities.isDescendingFrom(component, panel);
    }

    private static void addPermissionSubject(
        List<Component> parts, AgentToolText.Asked asked, boolean runs, String exact) {
      if (!exact.isEmpty()) {
        var says = note(asked.says(), "text-primary");
        says.setName("agentPermissionSays");
        parts.add(says);
        var command =
            new CodeScroll(
                "agentPermissionCommand",
                runs ? "Command to allow" : "What to allow",
                runs ? 8 : Math.max(8, asked.files().size() + 1));
        command.setText(exact);
        parts.add(command);
      } else {
        // Nothing stands in for a command the agent did not give: not its title, which is free
        // text, and not a guess.
        var unsaid = note(asked.unsaid(), "text-primary");
        unsaid.setName("agentPermissionUnsaid");
        parts.add(unsaid);
      }
      if (!asked.places().isEmpty()) {
        var differ = note("The agent names different files for this request:", "text-primary");
        differ.setName("agentPermissionPlacesDiffer");
        parts.add(differ);
        var places = new CodeScroll("agentPermissionPlaces", "Files the request names", 6);
        var lines = new StringBuilder();
        for (var place : asked.places())
          lines.append(lines.isEmpty() ? "" : "\n").append(place.codeLine(AgentLimits.TITLE));
        places.setText(lines.toString());
        parts.add(places);
      }
    }

    private void addPermissionWrites(
        List<Component> parts, AgentToolText.Asked asked, boolean runs) {
      if (asked.changes().isEmpty()) return;
      if (runs) addAdditionalFiles(parts, asked.files());
      // A comparison can finish after the builder has answered or shown a different version.
      // Its callback may update only the card that requested it.
      var content =
          thread.writes("agentPermissionContent", "Lines the agent says it will write", 8, 5);
      var written = asked.changes();
      content.set(written, () -> refreshWrites(content, written));
      parts.add(content);
    }

    private void refreshWrites(AgentWrites content, List<AgentToolText.Change> written) {
      if (!isCurrent()) return;
      content.set(written, () -> refreshWrites(content, written));
      view.revalidate();
      panel.presentationChanged();
    }

    private static void addAdditionalFiles(List<Component> parts, List<AgentSaid> written) {
      var also =
          note(
              written.size() == 1
                  ? "The agent says it will also write 1 file:"
                  : "The agent says it will also write " + written.size() + " files:",
              "text-primary");
      also.setName("agentPermissionAlso");
      parts.add(also);
      var files = new CodeScroll("agentPermissionFiles", "Files the agent says it will write", 21);
      files.setText(fileLines(written));
      parts.add(files);
    }

    private static void addPermissionContext(
        List<Component> parts, PermissionRequest request, AgentToolText.Asked asked) {
      if (asked.moreContent() > 0) {
        var more =
            note(
                String.format(
                    "The agent sent %,d more parts of content with this request. Studio does not"
                        + " show them.",
                    asked.moreContent()),
                "text-primary");
        more.setName("agentPermissionMoreContent");
        parts.add(more);
      }
      if (!asked.described().isBlank()) {
        parts.add(note("The agent describes this as:", "text-primary"));
        var described = new CodeScroll("agentPermissionDescribed", "The agent’s description", 3);
        described.setText(asked.described().codeLine(200));
        parts.add(AgentThread.agents(described));
      }
      if (request.network()) {
        // Claude Code asks this of a command in its sandbox that tries to reach a host. The host
        // in the request is the agent's word, so the card says what kind of request it is.
        var network = note(NETWORK, "text-primary");
        network.setName("agentPermissionNetwork");
        parts.add(network);
      }
      if (!asked.caution().isEmpty()) {
        var caution = note(asked.caution(), "text-primary");
        caution.setName("agentPermissionCaution");
        parts.add(caution);
      }
    }

    private PermissionChoices permissionChoices() {
      // Each choice is named by Studio for what its kind does. The agent's own label for it is
      // never on the button, and is under the choices for whoever wants to read it.
      var pending = call.pending();
      var choices = new ArrayList<JButton>();
      var labels = new StringBuilder();
      boolean denies = false;
      var allowOnce = pending.allowOnce().orElse(null);
      var rejectOnce = pending.rejectOnce().orElse(null);
      for (var offered : pending.choices()) {
        denies |= AgentPermissions.rejects(offered);
        var choice = permissionOptionButton(offered, choices.size(), rejectOnce, allowOnce);
        if (!offered.name().isBlank())
          labels
              .append(labels.isEmpty() ? "" : "\n")
              .append(choiceName(offered.kind()))
              .append(": ")
              .append(offered.name().codeLine(AgentLimits.OPTION_LABEL));
        choices.add(choice);
        if (offered.equals(allowOnce) && always.isPresent()) choices.add(alwaysButton());
      }
      if (!denies) {
        // A request can always be turned down, whatever the agent offered.
        var deny = Buttons.secondary("Deny", Buttons.Height.COMPACT);
        deny.setName("agentDeny");
        deny.setDefaultCapable(false);
        deny.addActionListener(e -> deny());
        denyButton = deny;
        choices.addFirst(deny);
      }
      for (var button : choices) {
        // Even a look and feel that maps Enter on a focused button cannot approve a tool. The
        // keys of the group below are the only way Return reaches a choice.
        button.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "none");
        button.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, true), "none");
      }
      var optionList = new WrapRow(StudioTheme.px("space-4"), choices.toArray(Component[]::new));
      optionList.setName("agentPermissionChoices");
      groupKeys(optionList, choices);
      return new PermissionChoices(optionList, labels.toString());
    }

    private JButton alwaysButton() {
      var grant = always.orElseThrow();
      var button = Buttons.secondary(grant.label(), Buttons.Height.COMPACT);
      button.setName(Choice.ALWAYS.componentName);
      button.setActionCommand(Choice.ALWAYS.id);
      button.setDefaultCapable(false);
      // A file name in the label is the agent's, so no markup in it is read as markup.
      button.putClientProperty("html.disable", Boolean.TRUE);
      button.setToolTipText(HINTS.get(Choice.ALWAYS));
      button.addActionListener(event -> {
        if (isCurrent()) actions.run(Choice.ALWAYS.id);
      });
      return button;
    }

    /// Return, A and Escape act on the request only while the keys are in its group of buttons, so
    /// a Return meant for the message can never allow a command. The keymap shortcuts of the
    /// actions work from anywhere in the window.
    private void groupKeys(WrapRow group, List<JButton> choices) {
      var inputs = group.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      var map = group.getActionMap();
      key(inputs, map, KeyEvent.VK_ENTER, "choose", this::pressFocusedOrAllow);
      key(inputs, map, KeyEvent.VK_A, "always", () -> press(Choice.ALWAYS.componentName, group));
      key(inputs, map, KeyEvent.VK_ESCAPE, "deny", this::pressDeny);
      var focusing =
          new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
              hints(choices, true);
            }

            @Override
            public void focusLost(FocusEvent event) {
              if (event.getOppositeComponent() == null
                  || !SwingUtilities.isDescendingFrom(event.getOppositeComponent(), group))
                hints(choices, false);
            }
          };
      for (var button : choices) button.addFocusListener(focusing);
      hints(choices, false);
    }

    private static void key(
        InputMap inputs, ActionMap map, int code, String name, Runnable action) {
      inputs.put(KeyStroke.getKeyStroke(code, 0), name);
      map.put(
          name,
          new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
              action.run();
            }
          });
    }

    /// Return presses the choice that has the keys, as Space does, and Allow once when the keys are
    /// on the group and no choice.
    private void pressFocusedOrAllow() {
      var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
      if (focus instanceof JButton button && button.getName() != null && button.isEnabled())
        button.doClick();
      else if (allowButton != null) allowButton.doClick();
    }

    private void press(String name, JComponent group) {
      for (var component : group.getComponents())
        if (component instanceof JButton button && name.equals(button.getName())) button.doClick();
    }

    private void pressDeny() {
      var button = denyButton != null ? denyButton : rejectButton;
      if (button != null) button.doClick();
    }

    private void hints(List<JButton> choices, boolean plain) {
      for (var button : choices) {
        var name = button.getName();
        var choice =
            Choice.ALLOW.componentName.equals(name)
                ? Choice.ALLOW
                : Choice.ALWAYS.componentName.equals(name)
                    ? Choice.ALWAYS
                    : Choice.REJECT.componentName.equals(name) || "agentDeny".equals(name)
                        ? Choice.REJECT
                        : null;
        if (choice == null) continue;
        button.setToolTipText(plain ? PLAIN_KEYS.get(choice) : HINTS.get(choice));
      }
    }

    private JButton permissionOptionButton(
        PermissionOption offered,
        int position,
        PermissionOption rejectOnce,
        PermissionOption allowOnce) {
      if (offered.equals(rejectOnce))
        return rejectButton = registeredButton(Choice.REJECT, offered);
      if (offered.equals(allowOnce)) return allowButton = registeredButton(Choice.ALLOW, offered);
      var choice = Buttons.secondary(choiceName(offered.kind()), Buttons.Height.COMPACT);
      choice.setName("agentChoice:" + position);
      choice.setDefaultCapable(false);
      choice.addActionListener(e -> answer(offered));
      return choice;
    }

    private JButton registeredButton(Choice action, PermissionOption offered) {
      var button = Buttons.secondary(choiceName(offered.kind()), Buttons.Height.COMPACT);
      button.setName(action.componentName);
      button.setActionCommand(action.id);
      button.setDefaultCapable(false);
      button.setToolTipText(HINTS.get(action));
      // The workspace dispatches the action synchronously. Only the installed card can invoke it.
      button.addActionListener(event -> {
        if (isCurrent()) actions.run(action.id);
      });
      return button;
    }

    /// Answers allow once and adds the rule, which belongs to the session and to Studio. The
    /// agent's own allow always is never sent.
    private void alwaysAllow() {
      var grant = always.orElse(null);
      var once = call.pending().allowOnce();
      if (grant == null || once.isEmpty()) return;
      boolean focused = hasFocus();
      if (!isCurrent() || !queue.answer(call.pending(), once.get(), grant.label())) return;
      grants.add(grant);
      showAndKeepFocus(focused);
    }

    private List<Component> permissionChoiceDetails(PermissionRequest request, String labels) {
      var after = new ArrayList<Component>();
      var reach = note(reach(request.options()), "text-primary");
      reach.setName("agentPermissionReach");
      after.add(reach);
      if (always.isPresent()) {
        var scope = note(ALWAYS_SCOPE, "text-primary");
        scope.setName("agentPermissionAlwaysScope");
        after.add(scope);
      }
      if (request.onlyPermanent()) {
        var permanent = note(ONLY_PERMANENT, "text-primary");
        permanent.setName("agentPermissionPermanentOnly");
        after.add(permanent);
      }
      if (request.moreOptions() > 0) {
        var more =
            note(
                String.format(
                    "The agent sent %,d more choices than Studio offers.", request.moreOptions()),
                "text-primary");
        more.setName("agentPermissionMoreChoices");
        after.add(more);
      }
      if (!labels.isEmpty()) {
        var said = new CodeScroll("agentChoiceLabels", "The agent’s labels for the choices", 6);
        said.setText(labels);
        var disclosure =
            new Disclosure(
                "The agent’s labels",
                "agentChoiceLabelsToggle",
                AgentThread.agents(said),
                shown -> {
                  view.revalidate();
                  call.row().revalidate();
                });
        after.add(disclosure);
      }
      return after;
    }
  }
}
