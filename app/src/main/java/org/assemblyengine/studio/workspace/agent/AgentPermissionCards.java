package org.assemblyengine.studio.workspace.agent;

import static org.assemblyengine.studio.workspace.agent.AgentPanel.note;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentLimits;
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
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Reading;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Review;
import org.assemblyengine.studio.workspace.agent.AgentThread.CallRow;
import org.assemblyengine.studio.workspace.dock.PinnedFoot;

/// Owns the permission interaction on the event dispatch thread. The panel supplies turn admission
/// and lifecycle events. Only the installed card may answer the head of the queue.
final class AgentPermissionCards {
  enum Choice {
    ALLOW("agent.allow", "agentAllow"),
    REJECT("agent.reject", "agentReject");

    private final String id;
    private final String componentName;

    Choice(String id, String componentName) {
      this.id = id;
      this.componentName = componentName;
    }

    Optional<PermissionOption> option(Pending pending) {
      return this == ALLOW ? pending.allowOnce() : pending.rejectOnce();
    }
  }

  private record HeldCall(Pending pending, CallRow row) {}

  private record PermissionChoices(WrapRow row, String labels) {}

  /// The first and each changed version of a request get their own interval on screen.
  static final int READ_MILLIS = 1_500;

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
  private final JPanel view = new StudioPanel(new BorderLayout());
  private HeldCall held;
  private Card installed;
  private BiConsumer<Integer, Runnable> later =
      (millis, task) -> {
        var timer = new Timer(millis, event -> task.run());
        timer.setRepeats(false);
        timer.start();
      };

  AgentPermissionCards(AgentPanel panel, AgentThread thread, ActionContext actions, Path site) {
    this.panel = panel;
    this.thread = thread;
    this.actions = actions;
    this.site = site;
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

  void offer(
      Session accepting, PermissionRequest request, CompletableFuture<PermissionDecision> answer) {
    switch (queue.offer(accepting, request, answer)) {
      case FIRST -> showFirst();
      case REFUSED -> panel.presentationChanged();
      case IGNORED, QUEUED -> {}
    }
  }

  private void showFirst() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    showAndRefresh();
    // A builder typing a message keeps the keys: a request never takes focus from the draft, and
    // the pane offers "Show request" instead.
    if (focus == null || SwingUtilities.isDescendingFrom(focus, panel) && !panel.drafting(focus))
      focus();
  }

  void focus() {
    var pending = queue.first();
    if (pending == null) return;
    panel.setTranscriptMode(false);
    SwingUtilities.invokeLater(() -> {
      if (!panel.isShowing() || !queue.isFirst(pending)) return;
      view.scrollRectToVisible(new Rectangle(view.getSize()));
      view.requestFocusInWindow();
    });
  }

  void toolUpdated(CallRow row) {
    if (held == null || row != held.row() || !row.changedWhileHeld()) return;
    if (!queue.changed(held.pending())) return;
    showAndRestoreFocus(hasFocus());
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
    return choiceUnavailable(installed.call.pending(), action);
  }

  private String choiceUnavailable(Pending pending, Choice action) {
    if (action.option(pending).isEmpty()) return "The agent did not offer this permission choice.";
    if (action == Choice.REJECT) return null;
    return switch (queue.review()) {
      case READING -> "Read the request first.";
      case CHANGED -> "Show the changed request first.";
      case READING_CHANGE -> "Read the changed request first.";
      case READY -> null;
    };
  }

  void decide(Choice action) {
    var card = installed;
    if (card == null || !card.isCurrent()) return;
    action.option(card.call.pending()).ifPresent(card::answer);
  }

  /// Replaces the read interval in tests so transitions can be exercised without a wall clock.
  void laterWith(BiConsumer<Integer, Runnable> later) {
    this.later = later;
  }

  private void showAndRefresh() {
    panel.render(this::renderCard);
    panel.refresh();
  }

  private boolean hasFocus() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    return focus != null && SwingUtilities.isDescendingFrom(focus, view);
  }

  private void showAndRestoreFocus(boolean restoreFocus) {
    showAndRefresh();
    if (restoreFocus) focus();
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
    // Register the read hold before file comparisons queue their own layout updates.
    queue.startReading(pending).ifPresent(this::waitForRead);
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
    queue.displayed(pending);
    installed = card;
  }

  private void waitForRead(Reading ticket) {
    later.accept(
        READ_MILLIS,
        () -> {
          if (queue.read(ticket) && installed != null && installed.isCurrent()) showAndRefresh();
        });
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
          case ALWAYS_ALLOWED -> "Always allowed";
          case REJECTED_ONCE -> "Rejected once";
          case ALWAYS_DENIED -> "Always denied";
          case ANSWERED -> "Answered";
        };
    row.outcome = label;
    boolean refused = resolution.outcome() == AgentPermissions.Outcome.AMBIGUOUS;
    if (refused) {
      row.refusal.setText(SAME_IDS);
      row.refusal.setVisible(true);
    }
    row.status();
    var detail = refused ? SAME_IDS : tool.command().orElse(tool.title()).code() + "\n" + label;
    panel.permissionRecorded(tool, detail);
    // A refused request can still update the held row when it names the same tool call.
    if (refused) toolUpdated(row);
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

    Card(HeldCall call) {
      this.call = call;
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
      addPermissionChangeNotice(parts);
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

    private void showChangedRequest() {
      if (!isCurrent() || queue.review() != Review.CHANGED) return;
      call.row().release();
      call.row().hold();
      queue.showChange(call.pending());
      showAndRefresh();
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
      if (queue.first() != null) focus();
      else if (shown(call.row().title)) FocusReturn.request(call.row().title);
      else panel.focusDraft();
    }

    private boolean shown(Component component) {
      for (var at = component; at != null && at != panel; at = at.getParent())
        if (!at.isVisible()) return false;
      return SwingUtilities.isDescendingFrom(component, panel);
    }

    private void addPermissionChangeNotice(List<Component> parts) {
      if (queue.review() == Review.CHANGED) {
        var again =
            note(
                "The agent changed this request after asking. This is what it asked first, and it"
                    + " can no longer be allowed.",
                "text-primary");
        again.setName("agentPermissionChanged");
        parts.add(again);
        var show = Buttons.secondary("Show the changed request", Buttons.Height.COMPACT);
        show.setName("agentPermissionShowChange");
        show.setDefaultCapable(false);
        show.addActionListener(event -> showChangedRequest());
        parts.add(Ui.row(0, show));
      } else if (queue.review() == Review.READING_CHANGE) {
        var read =
            note("This is the changed request. Read it before you allow it.", "text-primary");
        read.setName("agentPermissionChanged");
        parts.add(read);
      }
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
      boolean mayAllow = queue.review() == Review.READY;
      var choices = new ArrayList<JButton>();
      var labels = new StringBuilder();
      boolean denies = false;
      var allowOnce = pending.allowOnce().orElse(null);
      var rejectOnce = pending.rejectOnce().orElse(null);
      for (var offered : pending.choices()) {
        boolean deny = AgentPermissions.rejects(offered);
        denies |= deny;
        var choice = permissionOptionButton(offered, choices.size(), rejectOnce, allowOnce);
        // Only a denial stays live while a changed request is unread.
        if (!deny) choice.setEnabled(mayAllow);
        if (!offered.name().isBlank())
          labels
              .append(labels.isEmpty() ? "" : "\n")
              .append(choiceName(offered.kind()))
              .append(": ")
              .append(offered.name().codeLine(AgentLimits.OPTION_LABEL));
        choices.add(choice);
      }
      if (!denies) {
        // A request can always be turned down, whatever the agent offered.
        var deny = Buttons.secondary("Deny", Buttons.Height.COMPACT);
        deny.setName("agentDeny");
        deny.setDefaultCapable(false);
        deny.addActionListener(e -> deny());
        choices.addFirst(deny);
      }
      for (var button : choices) {
        // Even a look and feel that maps Enter on a focused button cannot approve a tool.
        button.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "none");
        button.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, true), "none");
      }
      var optionList = new WrapRow(StudioTheme.px("space-4"), choices.toArray(Component[]::new));
      optionList.setName("agentPermissionChoices");
      return new PermissionChoices(optionList, labels.toString());
    }

    private JButton permissionOptionButton(
        PermissionOption offered,
        int position,
        PermissionOption rejectOnce,
        PermissionOption allowOnce) {
      if (offered.equals(rejectOnce)) return registeredButton(Choice.REJECT, offered);
      if (offered.equals(allowOnce)) return registeredButton(Choice.ALLOW, offered);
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
      var reason = choiceUnavailable(call.pending(), action);
      button.setToolTipText(reason);
      button.getAccessibleContext().setAccessibleDescription(reason);
      // The workspace dispatches the action synchronously. Only the installed card can invoke it.
      button.addActionListener(event -> {
        if (isCurrent()) actions.run(action.id);
      });
      return button;
    }

    private List<Component> permissionChoiceDetails(PermissionRequest request, String labels) {
      var after = new ArrayList<Component>();
      var reach = note(reach(request.options()), "text-primary");
      reach.setName("agentPermissionReach");
      after.add(reach);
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
