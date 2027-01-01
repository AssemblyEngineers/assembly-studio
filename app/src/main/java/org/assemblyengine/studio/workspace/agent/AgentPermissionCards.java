package org.assemblyengine.studio.workspace.agent;

import static org.assemblyengine.studio.workspace.agent.AgentPanel.note;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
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
import javax.swing.BorderFactory;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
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
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Pending;
import org.assemblyengine.studio.workspace.agent.AgentThread.CallRow;
import org.jspecify.annotations.Nullable;

/// Owns the permission interaction on the event dispatch thread. The panel supplies turn admission
/// and lifecycle events. Only the installed card may answer the head of the queue.
///
/// The request is shown in the dock above the composer, never in the thread: the call's row stays
/// in the thread, marked as waiting, and the turn's last step says that the builder is asked.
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

  /// What the heading of a request asks, by the kind of call. The words are Studio's: the agent's
  /// own account of the call is the command or file under it.
  static String heading(AgentToolText.Kind kind, int files) {
    return switch (kind) {
      case TERMINAL -> "Run this command?";
      case WRITE -> files > 1 ? "Edit these files?" : "Edit this file?";
      case READ -> files > 1 ? "Read these files?" : "Read this file?";
      case DELETE -> files > 1 ? "Delete these files?" : "Delete this file?";
      case MOVE -> files > 1 ? "Move these files?" : "Move this file?";
      case SEARCH -> "Search these files?";
      case FETCH -> "Fetch this page?";
      case WEB_SEARCH -> "Search the web?";
      case NETWORK -> "Connect to this host?";
      case HELPER -> "Start a helper agent?";
      case OTHER -> "Use this tool?";
    };
  }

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
  // The card, which takes the keys when a request arrives, and the place it has in the dock.
  private final JPanel view = new StudioPanel(new BorderLayout());
  private final JPanel host = new StudioPanel(new BorderLayout());
  private @Nullable HeldCall held;
  private @Nullable Card installed;
  // The policy of the open session, which the gate and the Always allow offer judge by.
  private @Nullable AgentPolicy policy;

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

  /// The place in the dock the card shows in. It takes no room while no request waits.
  JComponent dockRequest() {
    return host;
  }

  int size() {
    return queue.size();
  }

  /// Studio answers the request itself when the gate rules on it, and otherwise queues it for the
  /// builder.
  void offer(
      @Nullable Session accepting,
      PermissionRequest request,
      CompletableFuture<PermissionDecision> answer,
      @Nullable AgentPolicy sessionPolicy) {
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
      case QUEUED -> {
        // The card says how many wait, so a request that arrives behind it changes its count.
        if (installed != null) installed.count();
      }
      case IGNORED -> {}
    }
  }

  private void showFirst() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    showAndRefresh();
    if (arrival(focus) != null) focusCard();
  }

  /// What gets the keys when a request arrives while `focus` has them, or null when the builder
  /// keeps them.
  @Nullable Component arrival(@Nullable Component focus) {
    return takesKeys(focus) ? keysTarget(false) : null;
  }

  /// Whether a request that has just arrived takes the keys from `focus`. A builder typing a
  /// message keeps them: a Return meant for the message cannot reach a choice. An empty draft has
  /// nothing to lose, but a key the builder is about to type must not land on a choice either, so
  /// the keys go to the card, which no key acts on. Tab then reaches the choices. A request that
  /// left the keys where they were is reached from the "Agent needs permission" item in the status
  /// bar, or by opening the pane again.
  private boolean takesKeys(@Nullable Component focus) {
    if (focus != null && panel.drafting(focus)) return panel.draftEmpty();
    return focus == null || SwingUtilities.isDescendingFrom(focus, panel);
  }

  /// Gives the keys to the request's card, which no key acts on, so a key the builder was already
  /// pressing cannot answer it.
  private void focusCard() {
    focus(false);
  }

  /// Gives the keys to Allow once.
  void focus() {
    focus(true);
  }

  private void focus(boolean onChoice) {
    var pending = queue.first();
    if (pending == null) return;
    // The dock stays in view whichever view of the conversation is shown, so nothing is scrolled.
    SwingUtilities.invokeLater(() -> {
      if (!panel.isShowing() || !queue.isFirst(pending)) return;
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

  @Nullable String unavailableReason(Choice action) {
    if (installed == null || !installed.isCurrent()) return "No permission request is pending.";
    return choiceUnavailable(installed, action);
  }

  private static @Nullable String choiceUnavailable(Card card, Choice action) {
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
    view.setVisible(pending != null);
    host.setVisible(pending != null);
    if (pending != null) install(pending);
    host.revalidate();
    host.repaint();
  }

  private void releaseAnsweredCall() {
    if (held == null || queue.isFirst(held.pending())) return;
    // Once answered, the row catches up with what the agent sent while it was held.
    var row = held.row();
    row.asking(false);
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
    view.add(card.content, BorderLayout.CENTER);
    // The row stays in the thread, marked as waiting. The request itself is answered in the dock.
    held.row().asking(true);
    var root = SwingUtilities.getRootPane(panel);
    if (root != null) root.setDefaultButton(null);
    installed = card;
  }

  private void configurePermissionFocus() {
    // The card is the request's band across the top of the dock, so it fills to the dock's edge.
    StudioTheme.bg(view, "warning-bg");
    view.setOpaque(true);
    view.setVisible(false);
    view.setFocusable(true);
    view.setName("agentPermissionCard");
    view.getAccessibleContext().setAccessibleName("Permission requested");
    int permissionFocus = StudioTheme.px("stroke-focus");
    int inset = StudioTheme.px("space-8");
    var padding = Ui.pad(inset, inset, inset, inset);
    var hidden =
        BorderFactory.createCompoundBorder(
            Ui.pad(permissionFocus, permissionFocus, permissionFocus, permissionFocus), padding);
    view.setBorder(hidden);
    view.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            view.setBorder(
                BorderFactory.createCompoundBorder(
                    Ui.outline("focus-ring", permissionFocus, false), padding));
          }

          @Override
          public void focusLost(FocusEvent event) {
            view.setBorder(hidden);
          }
        });
    host.setName("agentDockRequest");
    host.setOpaque(false);
    host.setVisible(false);
    host.add(view, BorderLayout.CENTER);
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
    if (byBuilder(outcome)) panel.requestAnswered();
    var said = tool.command().orElse(tool.title()).code() + "\n" + label;
    var detail =
        refused
            ? SAME_IDS
            : resolution.reason().isEmpty() ? said : said + ": " + resolution.reason();
    panel.permissionRecorded(tool, detail);
  }

  /// Whether the builder gave the answer, rather than Studio by its rules or by ending the turn.
  private static boolean byBuilder(AgentPermissions.Outcome outcome) {
    return switch (outcome) {
      case DENIED, ALLOWED_ONCE, ALWAYS_ALLOWED, REJECTED_ONCE, ALWAYS_DENIED, ANSWERED -> true;
      default -> false;
    };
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
      default -> "Choice of unknown kind";
    };
  }

  /// The choices a request card offers, of those the agent sent. The card offers Allow once,
  /// Studio's own Always allow and Deny, as the agent pane design sets out. An agent's Always deny
  /// is left out: Studio cannot see what it covers or for how long the agent keeps it, and turning
  /// a request down for good is no answer the builder can check or undo from the card.
  static List<PermissionOption> shown(List<PermissionOption> offered) {
    return offered.stream().filter(option -> !option.kind().equals("reject_always")).toList();
  }

  /// One line saying how far an answer reaches, from what each choice the card shows does when
  /// Studio sends it. Allow once, Deny once and Studio's own Deny end this request and nothing
  /// else. A choice of a kind Studio doesn't know may reach further.
  static String reach(List<PermissionOption> options) {
    var once = new ArrayList<String>();
    boolean denies = false;
    boolean unknown = false;
    for (var option : shown(options)) {
      denies |= AgentPermissions.rejects(option);
      switch (option.kind()) {
        case "allow_once", "reject_once" -> once.add(choiceName(option.kind()));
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
    private final JComponent content;
    // The rule Always allow would add, judged by the request as the builder is shown it.
    private final Optional<AgentGrant> always;
    private final JLabel count = Ui.small("", "text-secondary");
    private @Nullable JButton allowButton;
    private @Nullable JButton rejectButton;
    private @Nullable JButton denyButton;

    Card(HeldCall call) {
      this.call = call;
      always =
          policy == null
              ? Optional.empty()
              : AgentGate.offer(call.pending().request(), call.row().fields, policy);
      content = build();
    }

    /// Says how many requests wait, this one and those behind it, when more than this one does.
    private void count() {
      int waiting = queue.size();
      count.setText(waiting > 1 ? "1 of " + waiting : "");
      count.setVisible(waiting > 1);
      count.getAccessibleContext().setAccessibleName(waiting > 1 ? "Request 1 of " + waiting : "");
      count.revalidate();
    }

    private JComponent build() {
      var request = call.pending().request();
      // The card describes the agent's account of the call. It cannot verify what the agent runs.
      var asked = AgentToolText.asked(call.row().fields, site, request.network());
      int gap = StudioTheme.px("space-6");
      boolean runs = asked.kind() == AgentToolText.Kind.TERMINAL;
      var exact = exactText(asked);
      var engine =
          runs && !exact.isEmpty()
              ? AgentToolText.engineEffect(call.row().fields, request.network(), policy)
              : Optional.<AgentToolText.EngineEffect>empty();
      var body = new ArrayList<Component>();
      addPermissionSubject(body, asked, runs, exact, engine);
      addPermissionWrites(body, asked, runs);
      // Studio knows what its own engine does, so the caution that it can't check does not apply.
      addConsequence(body, request, engine.isPresent() ? withoutCaution(asked) : asked);
      var choices = permissionChoices();
      var parts = new ArrayList<Component>();
      parts.add(header(asked, engine));
      parts.add(new RequestBody(Ui.stack(gap, body.toArray(Component[]::new))));
      parts.add(choices.row());
      if (always.isPresent()) {
        // Said under the choices, where the rule is offered, and not folded away: how long it
        // lasts is part of what is being agreed to.
        var scope = note(ALWAYS_SCOPE, "text-primary");
        scope.setName("agentPermissionAlwaysScope");
        parts.add(scope);
      }
      var after = permissionChoiceDetails(request, asked, choices.labels());
      if (after != null) parts.add(after);
      view.getAccessibleContext()
          .setAccessibleDescription(
              exact.isEmpty()
                  ? asked.unsaid()
                  : engine.isPresent()
                      ? engine.get().heading() + " " + engine.get().line() + " " + exact
                      : asked.says() + " " + exact);
      return Ui.stack(gap, parts.toArray(Component[]::new));
    }

    /// The warning icon and what is asked, with how many requests wait at the right.
    private JComponent header(
        AgentToolText.Asked asked, Optional<AgentToolText.EngineEffect> engine) {
      var heading =
          Ui.title(
              engine.isPresent()
                  ? engine.get().heading()
                  : heading(asked.kind(), asked.files().size()));
      heading.setName("agentPermissionTitle");
      heading.setIcon(Icons.get("warning", StudioTheme.px("icon-md"), "warning-text"));
      heading.setIconTextGap(StudioTheme.px("space-6"));
      count.setName("agentPermissionCount");
      count.setHorizontalAlignment(SwingConstants.TRAILING);
      var row = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
      row.setOpaque(false);
      row.add(heading, BorderLayout.CENTER);
      row.add(count, BorderLayout.EAST);
      count();
      return row;
    }

    private boolean isCurrent() {
      return installed == this && queue.isFirst(call.pending());
    }

    /// The choice the keys go to when a request arrives: Allow once, or the one the agent gave.
    private @Nullable JButton firstChoice() {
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

    private static AgentToolText.Asked withoutCaution(AgentToolText.Asked asked) {
      return new AgentToolText.Asked(
          asked.kind(),
          asked.says(),
          asked.exact(),
          asked.unsaid(),
          asked.described(),
          asked.files(),
          asked.changes(),
          asked.places(),
          asked.moreContent(),
          "");
    }

    private static void addPermissionSubject(
        List<Component> parts,
        AgentToolText.Asked asked,
        boolean runs,
        String exact,
        Optional<AgentToolText.EngineEffect> engine) {
      if (!exact.isEmpty()) {
        // What the agent says it will do is the heading's question and the text under it, so the
        // sentence that used to introduce the text is only the accessible description now.
        var command =
            new CodeScroll(
                "agentPermissionCommand",
                runs ? "Command to allow" : "What to allow",
                runs ? 8 : Math.min(8, asked.files().size() + 1));
        command.setText(exact);
        if (engine.isPresent()) {
          // Studio's own engine: the sentence leads and the exact command is one click away.
          var effect = note(engine.get().line(), "text-primary");
          effect.setName("agentPermissionEffect");
          parts.add(effect);
          parts.add(new Disclosure("Show command", "agentPermissionCommandDisclosure", command));
        } else {
          parts.add(command);
        }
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
      var files = new CodeScroll("agentPermissionFiles", "Files the agent says it will write", 8);
      files.setText(fileLines(written));
      parts.add(files);
    }

    /// The one line of what allowing does that Studio knows, and the notes on choices that are
    /// missing. Everything else the agent sent with the request is under Details.
    private static void addConsequence(
        List<Component> parts, PermissionRequest request, AgentToolText.Asked asked) {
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
      if (request.onlyPermanent()) {
        var permanent = note(ONLY_PERMANENT, "text-primary");
        permanent.setName("agentPermissionPermanentOnly");
        parts.add(permanent);
      }
      if (request.moreOptions() > 0) {
        var more =
            note(
                String.format(
                    "The agent sent %,d more choices than Studio offers.", request.moreOptions()),
                "text-primary");
        more.setName("agentPermissionMoreChoices");
        parts.add(more);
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
      for (var offered : AgentPermissionCards.shown(pending.choices())) {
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
      button.setToolTipText(HINTS.get(Choice.ALWAYS) + ". " + ALWAYS_SCOPE);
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
        var hint = plain ? PLAIN_KEYS.get(choice) : HINTS.get(choice);
        // The scope is said where the rule is offered, since the details are folded away.
        button.setToolTipText(choice == Choice.ALWAYS ? hint + ". " + ALWAYS_SCOPE : hint);
      }
    }

    private JButton permissionOptionButton(
        PermissionOption offered,
        int position,
        @Nullable PermissionOption rejectOnce,
        @Nullable PermissionOption allowOnce) {
      if (offered.equals(rejectOnce))
        return rejectButton = registeredButton(Choice.REJECT, offered);
      if (offered.equals(allowOnce)) return allowButton = registeredButton(Choice.ALLOW, offered);
      var choice = Buttons.secondary(choiceName(offered.kind()), Buttons.Height.COMPACT);
      choice.setName("agentChoice:" + position);
      choice.setDefaultCapable(false);
      // No command answers with a choice of another kind, so the wait is asked about here.
      choice.addActionListener(e -> {
        var waiting = panel.restoreReason();
        if (waiting != null && !AgentPermissions.rejects(offered)) actions.status(waiting);
        else answer(offered);
      });
      return choice;
    }

    private JButton registeredButton(Choice action, PermissionOption offered) {
      var button = Buttons.secondary(choiceName(offered.kind()), Buttons.Height.COMPACT);
      // Allow once is the main answer of the band. Return still does not press it: the keys are
      // taken off every choice below, and only the group's own keys reach one.
      Buttons.main(button, action == Choice.ALLOW);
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

    /// What the agent sent beside the request and how far each choice reaches, behind one
    /// disclosure so the request itself stays short.
    private JComponent permissionChoiceDetails(
        PermissionRequest request, AgentToolText.Asked asked, String labels) {
      var after = new ArrayList<Component>();
      var reach = note(reach(request.options()), "text-primary");
      reach.setName("agentPermissionReach");
      after.add(reach);
      if (asked.moreContent() > 0) {
        var more =
            note(
                String.format(
                    "The agent sent %,d more parts of content with this request. Studio does not"
                        + " show them.",
                    asked.moreContent()),
                "text-primary");
        more.setName("agentPermissionMoreContent");
        after.add(more);
      }
      if (!asked.described().isBlank()) {
        after.add(note("The agent describes this as:", "text-primary"));
        var described = new CodeScroll("agentPermissionDescribed", "The agent’s description", 3);
        described.setText(asked.described().codeLine(200));
        after.add(AgentThread.agents(described));
      }
      if (!labels.isEmpty()) {
        var said = new CodeScroll("agentChoiceLabels", "The agent’s labels for the choices", 6);
        said.setText(labels);
        after.add(note("The agent’s labels for the choices:", "text-primary"));
        after.add(AgentThread.agents(said));
      }
      int gap = StudioTheme.px("space-6");
      return new Disclosure(
          "Details",
          "agentChoiceLabelsToggle",
          Ui.stack(gap, after.toArray(Component[]::new)),
          shown -> content.revalidate());
    }
  }

  /// The part of a request that can be long: the command or file, the lines to write and the notes.
  /// It takes its own height up to half of the pane's and scrolls past that, so the choices under
  /// it are never pushed out of the pane and the conversation keeps some room.
  private final class RequestBody extends JScrollPane {
    RequestBody(JComponent content) {
      super(
          new Tracking(content),
          JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
          JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
      setName("agentPermissionBody");
      setBorder(null);
      setOpaque(false);
      getViewport().setOpaque(false);
    }

    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      int most = panel.getHeight() / 2;
      if (most > 0 && size.height > most) size.height = most;
      return size;
    }

    @Override
    public Dimension getMinimumSize() {
      return new Dimension(0, Math.min(getPreferredSize().height, StudioTheme.px("row-height")));
    }
  }

  /// The view of a [RequestBody]: as wide as the viewport, and as tall as its content at that
  /// width.
  private static final class Tracking extends StudioPanel implements Scrollable {
    Tracking(JComponent content) {
      super(new BorderLayout());
      setOpaque(false);
      add(content, BorderLayout.CENTER);
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return StudioTheme.px("row-height-compact");
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return visible.height;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return false;
    }
  }
}
