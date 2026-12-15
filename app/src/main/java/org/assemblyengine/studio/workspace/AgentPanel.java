package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentProtocol.TextUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentProtocol.ToolUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.Update;
import org.assemblyengine.studio.agent.AgentRecording;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.proposal.AgentHandoff;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.AgentPermissionCards.Choice;

/// Presents the workspace's agent connection, conversation and commands on the EDT.
final class AgentPanel extends ToolWindow implements AutoCloseable, AgentHandoff {
  private static final System.Logger LOG = System.getLogger(AgentPanel.class.getName());

  @FunctionalInterface
  interface SaveTabs {
    void save(Runnable ready, Consumer<String> refused);
  }

  @FunctionalInterface
  interface Connect {
    CompletableFuture<AgentClient> start(
        AgentDiscovery.Found agent, AgentPolicy policy, AgentClient.PermissionHandler permissions);
  }

  private final ActionContext actions;
  private final Path site;
  private final Connect connect;
  private final AgentTurnLifecycle turns;
  // The engine the window checks the site with now, which a session is told about as it starts.
  private Supplier<Optional<Path>> engine = Optional::empty;
  // The engine the open session was told to run. A session keeps it until it is connected again.
  private Optional<Path> sessionEngine = Optional.empty();
  // Each note is said once in a window, not with every connection.
  private boolean settingsNoted;
  private boolean engineNoted;
  private final boolean demo;
  private final JTextArea discovery = note("Looking for an agent…", "text-primary");
  private final JTextArea location = note("", "text-secondary");
  private final JTextArea state = note("Not connected", "text-secondary");
  private final JTextArea transcript = note("", "text-primary");
  private final AgentThread thread =
      new AgentThread(this::displayFailure, this::site, () -> this.changed.run());
  private final JLabel activity = Ui.small("", "text-secondary");
  private String turnActivity = "Waiting for the agent";

  /// What heads words the agent sent marked as the builder's.
  static final String AS_YOURS = "Sent by the agent as your message";

  /// Said when the agent can't start because its commands can't run in a sandbox.
  static final String NO_SANDBOX =
      "The agent didn't start, because its commands can't run in a sandbox on this computer, and"
          + " Studio doesn't run the agent without one. On Linux, install bubblewrap and socat,"
          + " then connect again. On macOS the sandbox is part of the system: the details say what"
          + " stopped it.";

  /// Said under a request whose only way to allow is for good. Studio never grants that, since it
  /// would write a rule into the site for every later session.
  static final String ENGINE_SHUT =
      "The engine's folder also holds your home folder or Studio's settings, so the agent's"
          + " commands can't read it. The agent asks before each engine command, and the command"
          + " may fail.";

  static final String SERVERS_CHANGED =
      "Studio knows a servers file this agent was not told to stay out of. Stop the agent and"
          + " connect it again before you send another message.";

  /// The line between an earlier session's rows and a new session's.
  static final String NEW_CONVERSATION = "New conversation. The agent has not seen anything above.";

  /// What a running turn does to the site. An agent writes its files as it goes, before anything is
  /// reviewed, so the pane says so for as long as the turn runs.
  static final String TURN_NOTE =
      "The agent changes files in this site as it works. Review follows when the turn ends.";

  /// Said wherever a conversation would be expected back: Studio holds a conversation only in the
  /// open window, and the agent's session ends with its process.
  static final String NOT_KEPT = "An earlier conversation is not kept.";

  private final JTextArea turnNote = note(TURN_NOTE, "text-secondary");
  private final JPanel busyBar =
      Ui.column(
          StudioTheme.px("space-6"),
          Ui.title("Agent working"),
          activity,
          org.assemblyengine.studio.ui.Progress.bar("Agent working"),
          turnNote);
  private final JLabel chip = Ui.small("", "accent-text");
  private JPanel attachmentRow;
  private AnnotationsPanel annotations;
  private Annotation attached;
  private final java.awt.CardLayout transcriptCards = new java.awt.CardLayout();
  private final JPanel transcriptContent = new StudioPanel(transcriptCards);
  private final JLabel emptyTitle = Ui.heading("No agent connected");
  private final JLabel emptyMessage = Ui.small("", "text-secondary");
  private final JButton emptyAgent = Buttons.secondary("Set up agent", Buttons.Height.COMPACT);
  private final JButton emptySetup = Buttons.quiet("Set up agent…", Buttons.Height.COMPACT);
  private final JPanel connectionDetails;
  private final JPanel composeContent;
  private final JPanel messageActions;
  private final JPanel input;
  private final JTextArea receiptNotice = note("", "warning-text");
  private final JPanel receiptDetails = new StudioPanel(new BorderLayout());
  private final JPanel receiptProblem = new StudioPanel(new BorderLayout());
  private final JPanel agentProblem = new StudioPanel(new BorderLayout());
  private final Prose pendingReviewText = Prose.small("", "text-secondary");
  private final JButton pendingReviewButton =
      Buttons.secondary("Review edits", Buttons.Height.COMPACT);
  private final JPanel pendingReview =
      Ui.stack(StudioTheme.px("space-4"), pendingReviewText, Ui.row(0, pendingReviewButton));
  private final JPanel displayDetails = new StudioPanel(new BorderLayout());
  private final JTextArea sendNotice = note("", "danger-text");
  private final JButton retrySend = Buttons.secondary("Retry", Buttons.Height.COMPACT);
  private final JPanel sendProblem;
  private boolean composerSaveFailed;
  private final JTextArea reviewSendNotice = note("", "danger-text");
  private final JPanel reviewSendDetails = new StudioPanel(new BorderLayout());
  private final JPanel reviewSendProblem;
  private final JLabel displayNotice =
      Ui.small(
          "Studio couldn't show the agent's messages. The session is still open.", "warning-text");
  private final JPanel displayRecovery = Ui.row(StudioTheme.px("space-6"), displayNotice);
  private final javax.swing.JCheckBoxMenuItem logItem =
      new javax.swing.JCheckBoxMenuItem("Show complete transcript");
  private final TranscriptCards threadView = new TranscriptCards();
  private final AgentText discoveryText =
      new AgentText(discovery, this::displayFailure, this::presentationChanged);
  private final AgentText locationText =
      new AgentText(location, this::displayFailure, this::presentationChanged);
  private final AgentText stateText =
      new AgentText(state, this::displayFailure, this::presentationChanged);
  private final AgentText transcriptText =
      new AgentText(transcript, this::displayFailure, this::presentationChanged);
  private final AgentText receiptText =
      new AgentText(receiptNotice, this::displayFailure, this::presentationChanged);
  private final JTextArea composer = new Composer();
  private final AgentPermissionCards permissionCards;
  private final Map<String, JButton> buttons = new LinkedHashMap<>();
  private AgentDiscovery.Found found;
  private StudioPreferences preferences;
  private long discoveryGeneration;
  private boolean discovering = true;
  private AgentClient client;
  private Runnable unsubscribe = () -> {};
  private Runnable changed = () -> {};
  private final ProposalController proposals;
  private boolean starting;
  private boolean disposed;
  private boolean refreshQueued;
  private long generation;
  private String textRole = "";
  // The words the heading shows for the connection, so they are set only when they change.
  private String shownConnection;

  AgentPanel(WorkspaceToolbar.Mode mode, ActionContext actions) {
    this(mode, actions, () -> AgentDiscovery.system().find("", Path.of(".")));
  }

  AgentPanel(
      WorkspaceToolbar.Mode mode,
      ActionContext actions,
      StudioPreferences preferences,
      Path site,
      SaveTabs saveTabs,
      Supplier<String> context,
      Supplier<Optional<Path>> engine,
      ProposalController proposals) {
    this(
        mode,
        actions,
        () -> AgentDiscovery.system().find(preferences, site),
        site,
        saveTabs,
        context,
        AgentClient::start,
        proposals);
    engine(engine);
    secrets(() -> AgentPolicy.secrets(preferences));
    this.preferences = preferences;
    proposals.handoffForReview(this::captureReviewConversation);
    proposals.agentOutcomes(this::changesDecided);
    proposals.agentReviewNotice(this::reviewPending);
  }

  private void reviewPending(String notice) {
    if (disposed) return;
    if (!pendingReviewText.getText().equals(notice)) {
      pendingReviewText.setText(notice);
      pendingReviewText.getAccessibleContext().setAccessibleName(notice);
    }
    pendingReview.setVisible(!notice.isEmpty());
    var reason = actions.unavailableReason(ProposalController.REVIEW);
    pendingReviewButton.setEnabled(reason == null);
    pendingReviewButton.setToolTipText(reason);
    pendingReviewButton.getAccessibleContext().setAccessibleDescription(reason);
  }

  /// Says in the conversation what became of the agent's changes, where the builder asked for them,
  /// as a Keep said nothing there.
  void changesDecided(String says) {
    if (disposed) return;
    thread.note("agentChangesDecided", says);
    append("\n" + says + "\n");
    textRole = "";
    presentationChanged();
  }

  AgentPanel(
      WorkspaceToolbar.Mode mode,
      ActionContext actions,
      Supplier<AgentDiscovery.Result> discovery) {
    this(
        mode,
        actions,
        discovery,
        Path.of("."),
        (ready, cancelled) -> ready.run(),
        () -> "Site details\n{}",
        AgentClient::start);
  }

  AgentPanel(
      WorkspaceToolbar.Mode mode,
      ActionContext actions,
      Supplier<AgentDiscovery.Result> discover,
      Path site,
      SaveTabs saveTabs,
      Supplier<String> context,
      Connect connect) {
    this(mode, actions, discover, site, saveTabs, context, connect, null);
  }

  private AgentPanel(
      WorkspaceToolbar.Mode mode,
      ActionContext actions,
      Supplier<AgentDiscovery.Result> discover,
      Path site,
      SaveTabs saveTabs,
      Supplier<String> context,
      Connect connect,
      ProposalController proposals) {
    super("agent", "Agent", "agent");
    this.actions = actions;
    this.site = site;
    this.connect = connect;
    this.proposals = proposals;
    turns =
        new AgentTurnLifecycle(
            site, saveTabs, context, proposals, this::ownsReviewFocus, this::showTurnEvent);
    demo = mode == WorkspaceToolbar.Mode.RECORDED_DEMO;
    configureConnectionLabels();
    var gap = StudioTheme.px("space-6");
    configureComposerAndReceiptNotice();
    permissionCards = new AgentPermissionCards(this, thread, actions, site);
    var send = button("agent.send", "Send message", "agentSend");
    var attach = button("agent.attach-annotation", "Attach annotation", "agentAttach");
    var remove = button("agent.remove-annotation", "Remove", "agentRemove");
    remove.getAccessibleContext().setAccessibleName("Remove attached annotation");
    attachmentRow = Ui.row(gap, chip, remove);
    configureAttachmentChip();
    var cancel = button("agent.cancel", "Stop turn", "agentCancel");
    connectionDetails = createConnectionDetails(gap);
    configureConnectionNotices();
    sendProblem = createSendProblem(gap);
    reviewSendProblem = createReviewSendProblem(gap);
    configureTranscript(gap);
    var compose = new StudioPanel(new BorderLayout(0, gap));
    compose.setOpaque(false);
    var editor = new JViewport();
    editor.setView(composer);
    int inset = StudioTheme.px("space-6");
    var ring = StudioTheme.px("stroke-focus");
    var rest = StudioTheme.px("stroke-hairline");
    var bezel = Ui.outline("border-control", rest, true);
    var padding = Ui.pad(inset, inset, inset, inset);
    var base = BorderFactory.createCompoundBorder(bezel, padding);
    var normal = BorderFactory.createCompoundBorder(Ui.pad(ring, ring, ring, ring), base);
    var focused = BorderFactory.createCompoundBorder(Ui.outline("focus-ring", ring, true), base);
    input = new StudioPanel(new BorderLayout());
    input.setBorder(normal);
    StudioTheme.bg(input, "surface-editor");
    input.setOpaque(true);
    input.add(editor);
    composer.addFocusListener(
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusGained(java.awt.event.FocusEvent event) {
            input.setBorder(focused);
          }

          @Override
          public void focusLost(java.awt.event.FocusEvent event) {
            input.setBorder(normal);
          }
        });
    compose.add(
        Ui.column(gap, Ui.stack(gap, sendProblem, reviewSendProblem), input), BorderLayout.NORTH);
    messageActions = Ui.row(gap, attach, Box.createHorizontalGlue(), send);
    compose.add(Ui.column(gap, attachmentRow, messageActions), BorderLayout.CENTER);
    compose.add(Ui.row(0, Box.createHorizontalGlue(), cancel), BorderLayout.SOUTH);
    composeContent = new StudioPanel(new BorderLayout(0, gap));
    composeContent.setOpaque(false);
    turnNote.setName("agentTurnNote");
    composeContent.add(busyBar, BorderLayout.NORTH);
    composeContent.add(compose, BorderLayout.CENTER);

    mountAgentContent(gap);
    startPresentation(discover);
    refresh();
  }

  private void configureConnectionLabels() {
    discovery.setName("agentDiscovery");
    location.setName("agentLocation");
    state.setName("agentState");
    transcript.setName("agentTranscript");
    // Updating the hidden log must not scroll the conversation that shares this viewport.
    ((javax.swing.text.DefaultCaret) transcript.getCaret())
        .setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
    transcript.setFocusable(true);
    displayNotice.setName("agentDisplayNotice");
    displayNotice.setVisible(false);
    displayRecovery.setVisible(false);
    FocusReturn.install(displayRecovery);
    receiptNotice.setName("agentReceiptNotice");
    receiptNotice.setVisible(false);
    receiptNotice.setOpaque(true);
  }

  private void configureComposerAndReceiptNotice() {
    var noticeInset = StudioTheme.px("space-8");
    receiptNotice.setBorder(Ui.pad(noticeInset, noticeInset, noticeInset, noticeInset));
    StudioTheme.bg(receiptNotice, "warning-bg");
    composer.setName("agentComposer");
    composer.setLineWrap(true);
    composer.setWrapStyleWord(true);
    composer.setFont(StudioTheme.font("ui-body"));
    composer.getAccessibleContext().setAccessibleName("Message to agent");
    transcriptText.limit(AgentLimits.TRANSCRIPT);
  }

  private void configureAttachmentChip() {
    chip.setName("attachedAnnotation");
    chip.setIcon(Icons.get("annotation"));
    StudioTheme.bg(chip, "surface-selected");
    chip.setOpaque(true);
  }

  private JPanel createConnectionDetails(int gap) {
    var options = Buttons.quiet(Icons.get("more"), "Agent options", Buttons.Height.COMPACT);
    options.setFocusable(true);
    var menu = new javax.swing.JPopupMenu();
    var showLog = Buttons.secondary("Show transcript", Buttons.Height.COMPACT);
    showLog.setName("agentShowTranscript");
    showLog.addActionListener(e -> setTranscriptMode(true));
    displayRecovery.add(showLog);
    menu.add(logItem);
    var disconnect = menu.add("Stop agent");
    disconnect.addActionListener(e -> actions.run("agent.stop"));
    options.addActionListener(e -> {
      disconnect.setEnabled(unavailableReason("agent.stop") == null);
      menu.show(options, 0, options.getHeight());
    });
    // The words wrap before they push the options button out of the pane.
    var heading = new StudioPanel(new BorderLayout(gap, 0));
    heading.setOpaque(false);
    heading.add(discovery, BorderLayout.CENTER);
    heading.add(options, BorderLayout.EAST);
    return Ui.column(gap, heading, location, state, displayRecovery, receiptNotice);
  }

  private void configureConnectionNotices() {
    pendingReview.setVisible(false);
    pendingReview.setName("agentPendingReview");
    pendingReviewButton.setName("agentReviewEdits");
    pendingReviewButton.putClientProperty("studio.actionId", ProposalController.REVIEW);
    pendingReviewButton.addActionListener(e -> actions.run(ProposalController.REVIEW));
    for (var panel : List.of(receiptDetails, receiptProblem, agentProblem, displayDetails)) {
      panel.setOpaque(false);
      panel.setVisible(false);
    }
    connectionDetails.add(agentProblem);
    connectionDetails.add(displayDetails);
    connectionDetails.add(receiptDetails);
    connectionDetails.add(receiptProblem);
  }

  private JPanel createSendProblem(int gap) {
    sendNotice.setName("agentSendNotice");
    retrySend.setName("agentRetrySend");
    retrySend.setActionCommand("agent.send");
    retrySend.addActionListener(event -> {
      if (composerSaveFailed) run("agent.send");
    });
    return FocusReturn.install(Ui.column(gap, sendNotice, Ui.row(gap, retrySend)));
  }

  private JPanel createReviewSendProblem(int gap) {
    reviewSendNotice.setName("agentReviewSendNotice");
    var retry = button("agent.retry-review-send", "Retry", "agentRetryReviewSend");
    retry.getAccessibleContext().setAccessibleName("Retry sending review comments");
    var dismiss = button("agent.dismiss-review-send", "Dismiss", "agentDismissReviewSend");
    dismiss.getAccessibleContext().setAccessibleName("Dismiss unsent review comments");
    reviewSendDetails.setOpaque(false);
    return FocusReturn.install(
        Ui.stack(gap, reviewSendNotice, new WrapRow(gap, retry, dismiss), reviewSendDetails));
  }

  private void configureTranscript(int gap) {
    emptyAgent.setName("agentEmptyAction");
    emptyAgent.addActionListener(
        event -> actions.run(found == null ? "agent.configure" : "agent.start"));
    emptySetup.setName("agentSecondarySetup");
    emptySetup.addActionListener(event -> actions.run("agent.configure"));
    transcriptContent.setOpaque(false);
    var empty = new EmptyState("agent", emptyTitle, emptyMessage, emptyAgent);
    var setupRow = new GridBagConstraints();
    setupRow.gridx = 0;
    setupRow.gridy = empty.stack().getComponentCount();
    setupRow.insets.top = gap;
    empty.stack().add(emptySetup, setupRow);
    transcriptContent.add(empty, "empty");
    threadView.setOpaque(false);
    threadView.add(thread, "thread");
    threadView.add(transcript, "log");
    logItem.addActionListener(e -> setTranscriptMode(logItem.isSelected()));
    var messages =
        new JScrollPane(
            threadView,
            JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
            JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    messages.setBorder(null);
    permissionCards.trackViewport(messages.getViewport());
    StudioTheme.bg(messages.getViewport(), "surface-panel");
    transcriptContent.add(messages, "messages");
  }

  private void mountAgentContent(int gap) {
    var content = new StudioPanel(new BorderLayout(0, gap));
    content.setOpaque(false);
    content.add(Ui.stack(gap, connectionDetails, pendingReview), BorderLayout.NORTH);
    content.add(transcriptContent, BorderLayout.CENTER);
    content.add(composeContent, BorderLayout.SOUTH);
    body().add(PaneContent.fill(content), BorderLayout.CENTER);
    composer
        .getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              public void insertUpdate(javax.swing.event.DocumentEvent event) {
                scheduleRefresh();
              }

              public void removeUpdate(javax.swing.event.DocumentEvent event) {
                scheduleRefresh();
              }

              public void changedUpdate(javax.swing.event.DocumentEvent event) {
                scheduleRefresh();
              }
            });
  }

  private void startPresentation(Supplier<AgentDiscovery.Result> discover) {
    if (demo) {
      discoveryText.setText("Recorded Claude Agent session");
      locationText.setText("Read-only demo. No commands run.");
      stateText.setText("Finished (recorded)");
      composer.setEditable(false);
      AgentRecording.replay(this::user, this::update, permissionCards::recordReplay);
      discoveryText.flush();
      locationText.flush();
      stateText.flush();
      transcriptText.flush();
      render(() -> transcript.setCaretPosition(0));
    } else {
      discover(discover);
    }
  }

  private Path site() {
    return site;
  }

  private void discover(Supplier<AgentDiscovery.Result> discover) {
    long epoch = ++discoveryGeneration;
    Thread.ofVirtual()
        .name("agent-discovery")
        .start(() -> {
          try {
            var result = discover.get();
            edt(() -> {
              if (epoch != discoveryGeneration) return;
              discovering = false;
              starting = false;
              switch (result) {
                case AgentDiscovery.Found agent -> {
                  found = agent;
                  shownConnection = null;
                  discoveryText.setText(agent.name());
                  locationText.setText("Found at " + agent.executable());
                  location.setToolTipText(String.join(" ", agent.command()));
                }
                case AgentDiscovery.Missing missing -> {
                  found = null;
                  shownConnection = null;
                  discoveryText.setText(missing.reason());
                  locationText.setText("Choose an agent executable to connect.");
                  stateText.setText("Not connected. Set up an agent to begin.");
                  if (missing.details() != null)
                    showProblem(
                        agentProblem,
                        missing.reason(),
                        missing.details(),
                        "Set up agent…",
                        "agent.configure",
                        () -> actions.run("agent.configure"));
                }
              }
              refresh();
            });
          } catch (RuntimeException failure) {
            edt(() -> {
              if (epoch != discoveryGeneration) return;
              starting = false;
              discovering = false;
              showProblem(
                  agentProblem,
                  "Studio couldn't check for an agent.",
                  failure.toString(),
                  "Set up agent…",
                  "agent.configure",
                  () -> actions.run("agent.configure"));
              refresh();
            });
          }
        });
  }

  private void setUp() {
    var saved = preferences == null ? "" : preferences.agentCommand().orElse("");
    if (saved.isEmpty() && found != null)
      saved =
          found.command().stream()
              .map(arg ->
                  arg.matches("[A-Za-z0-9_@./:=+-]+") ? arg : "'" + arg.replace("'", "'\\''") + "'")
              .collect(java.util.stream.Collectors.joining(" "));
    agentSetup(new JTextField(saved), this::connectConfiguredAgent).showModal(this, "Set up agent");
  }

  void connectConfiguredAgent(AgentDiscovery.Found agent) {
    found = agent;
    shownConnection = null;
    discoveryText.setText(agent.name());
    locationText.setText("Found at " + agent.executable());
    location.setToolTipText(String.join(" ", agent.command()));
    open();
  }

  DialogScaffold agentSetup(JTextField command, Consumer<AgentDiscovery.Found> connect) {
    command.setName("agentCommand");
    command.getAccessibleContext().setAccessibleName("Agent command");
    command.setFont(StudioTheme.font("code-small"));
    command.putClientProperty("JTextField.placeholderText", "/path/to/agent --acp");
    var choose = Buttons.secondary("Choose executable…");
    choose.setName("agentChoose");
    choose.addActionListener(event ->
        FilePickers.file(choose, "Choose executable", "Use executable", null)
            .ifPresent(path -> command.setText("'" + path.toString().replace("'", "'\\''") + "'")));
    var folder = site.toAbsolutePath().normalize().toString();
    var path = Prose.small(folder, "text-primary");
    path.setFont(StudioTheme.font("code-small"));
    path.setToolTipText(folder);
    path.getAccessibleContext().setAccessibleName("Working folder: " + folder);
    String example = "Enter an executable followed by its arguments. Quote paths with spaces.";
    var form =
        FormLayout.form()
            .field("Agent command", FormLayout.inline(command, choose), example)
            .field("Working folder", path)
            .full(
                Prose.small(
                    "The agent can edit files and run commands with your permissions, outside a sandbox.",
                    "text-primary"));
    var feedback = form.hintAt(0, 0);
    feedback.setName("agentCommandFeedback");
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("Choose the agent command for this site.")
            .intro("Use a local command that supports Agent Client Protocol (ACP).")
            .body(form)
            .initialFocus(command)
            .closeLabel("Cancel");
    var details = new StudioPanel(new BorderLayout());
    details.setOpaque(false);
    details.setVisible(false);
    form.full(details);
    bindSetupCommand(scaffold, command, choose, feedback, details, connect);
    return scaffold;
  }

  private void bindSetupCommand(
      DialogScaffold scaffold,
      JTextField command,
      JButton choose,
      Prose feedback,
      JPanel details,
      Consumer<AgentDiscovery.Found> connect) {
    var connectButton = scaffold.primary("Connect agent");
    connectButton.setActionCommand("agent.configure");
    var cancelled = new AtomicBoolean();
    scaffold.onDismiss(() -> cancelled.set(true));
    connectButton.setName("agentConnect");
    connectButton.addActionListener(event -> {
      if (scaffold.dismissed() || disposed) return;
      var text = command.getText().strip();
      if (text.isEmpty()) {
        setupError(command, feedback, "Enter a command or choose an executable.");
        return;
      }
      command.setEnabled(false);
      choose.setEnabled(false);
      connectButton.setEnabled(false);
      details.removeAll();
      details.setVisible(false);
      connectButton.setText("Connect agent");
      command.putClientProperty("JComponent.outline", null);
      StudioTheme.fg(feedback, "text-secondary");
      feedback.setText("Checking the command…");
      Thread.ofVirtual()
          .name("agent-command-check")
          .start(() -> {
            AgentDiscovery.Result result;
            try {
              result = AgentDiscovery.system().find(text, site);
              if (result instanceof AgentDiscovery.Found
                  && preferences != null
                  && !cancelled.get()) {
                preferences.setAgentCommand(text);
              }
            } catch (IOException | RuntimeException failure) {
              result =
                  new AgentDiscovery.Missing(
                      "Studio couldn't save the agent command.", "", failure.toString());
            }
            var checked = result;
            edt(() -> {
              if (scaffold.dismissed()) return;
              if (checked instanceof AgentDiscovery.Found accepted) {
                scaffold.dismiss();
                connect.accept(accepted);
              } else {
                command.setEnabled(true);
                choose.setEnabled(true);
                connectButton.setEnabled(true);
                var missing = (AgentDiscovery.Missing) checked;
                setupError(command, feedback, missing.reason());
                if (missing.details() != null) {
                  details.add(ProblemDetails.disclosure("agentSetupDetails", missing.details()));
                  details.setVisible(true);
                }
                if (missing.reason().equals("Studio couldn't save the agent command."))
                  connectButton.setText("Retry");
                scaffold.fit();
              }
            });
          });
    });
  }

  private static void setupError(JTextField command, Prose feedback, String error) {
    command.putClientProperty("JComponent.outline", "error");
    command.getAccessibleContext().setAccessibleDescription(error);
    StudioTheme.fg(feedback, "danger-text");
    feedback.setText(error);
    command.requestFocusInWindow();
  }

  private JButton button(String id, String label, String name) {
    var button =
        switch (id) {
          case "agent.send" -> Buttons.primary(label, Buttons.Height.COMPACT);
          case "agent.stop", "agent.configure", "agent.cancel" ->
              Buttons.quiet(label, Buttons.Height.COMPACT);
          default -> Buttons.secondary(label, Buttons.Height.COMPACT);
        };
    button.setName(name);
    button.setActionCommand(id);
    button.setDefaultCapable(false);
    button.addActionListener(event -> actions.run(id));
    buttons.put(id, button);
    return button;
  }

  void annotations(AnnotationsPanel notes) {
    annotations = notes;
  }

  private void attachAnnotation() {
    var selected = annotations.selectedNote();
    if (selected != null) {
      attach(selected);
      return;
    }
    var picker = new javax.swing.JPopupMenu();
    for (var note : annotations.notes()) {
      var item = picker.add(annotationLabel(note));
      item.addActionListener(e -> {
        annotations.select(note.id());
        attach(note);
      });
    }
    var button = buttons.get("agent.attach-annotation");
    picker.show(button, 0, button.getHeight());
  }

  private static String annotationLabel(Annotation note) {
    return "Annotation " + note.id() + " · " + note.note();
  }

  private void attach(Annotation note) {
    attached = note;
    refresh();
  }

  boolean turnRunning() {
    return turns.running();
  }

  boolean needsPermission() {
    return waitingPermissions() > 0;
  }

  /// How many requests wait for an answer, the open one and those behind it.
  int waitingPermissions() {
    return permissionCards.size();
  }

  void onChange(Runnable listener) {
    requireEdt();
    changed = listener;
  }

  String unavailableReason(String id) {
    if (disposed) return "This site is closed.";
    if (demo) return "The recorded agent session is read-only.";
    return switch (id) {
      case "agent.start", "agent.configure" ->
          discovering
              ? "Looking for an agent."
              : starting || client != null
                  ? "Stop the current agent first."
                  : id.equals("agent.start") && found == null ? "Set up an agent first." : null;
      case "agent.stop" -> starting || client != null ? null : "No session is open.";
      case "agent.attach-annotation", "agent.remove-annotation" ->
          turns.session() == null
              ? "Connect an agent first."
              : turns.running() || turns.saving()
                  ? "Wait for this turn to finish."
                  : id.equals("agent.remove-annotation")
                      ? attached == null ? "No annotation attached." : null
                      : annotations == null || annotations.notes().isEmpty()
                          ? "Add an annotation first."
                          : null;
      case "agent.send" ->
          turns.session() == null
              ? "Connect an agent first."
              : turns.serversChanged()
                  ? "Connect the agent again first."
                  : turns.busy()
                      ? "Wait for this turn to finish."
                      : composer.getText().isBlank() ? "Write a message first." : null;
      case "agent.retry-review-send", "agent.dismiss-review-send" -> reviewSendUnavailable(id);
      case "agent.cancel" ->
          !turns.running()
              ? "No agent turn is running."
              : turns.cancelling() ? "Stopping the turn." : null;
      case "agent.check-receipts" ->
          switch (turns.receiptRetry()) {
            case NONE -> "There is no receipt check to retry.";
            case CHECKING -> "Studio is checking for new receipts.";
            case READY -> null;
          };
      case "agent.allow" -> permissionCards.unavailableReason(Choice.ALLOW);
      case "agent.reject" -> permissionCards.unavailableReason(Choice.REJECT);
      default -> "Proposal review is separate from the agent session.";
    };
  }

  private String reviewSendUnavailable(String id) {
    if (!turns.reviewSendFailed()) return "No review comments are waiting to be sent again.";
    if (turns.busy()) return "Wait for this turn to finish.";
    return turns.serversChanged() && id.equals("agent.retry-review-send")
        ? "Connect the agent again first."
        : null;
  }

  void run(String id) {
    requireEdt();
    if (unavailableReason(id) != null) return;
    switch (id) {
      case "agent.start" -> open();
      case "agent.configure" -> setUp();
      case "agent.stop" -> stop();
      case "agent.send" -> send();
      case "agent.retry-review-send" -> turns.retryReviewSend();
      case "agent.dismiss-review-send" -> {
        turns.dismissReviewSend();
        refresh();
      }
      case "agent.attach-annotation" -> attachAnnotation();
      case "agent.remove-annotation" -> attach(null);
      case "agent.cancel" -> turns.cancel();
      case "agent.check-receipts" -> turns.retryReceipts();
      case "agent.allow" -> permissionCards.decide(Choice.ALLOW);
      case "agent.reject" -> permissionCards.decide(Choice.REJECT);
      default -> {}
    }
  }

  private void open() {
    long epoch = ++generation;
    clearProblem(agentProblem);
    starting = true;
    stateText.setText("Starting the agent");
    refresh();
    // The policy reads where the site and engine really are and which servers files Studio
    // knows, and the site's settings files are read, off the event thread.
    var chosen = engine.get().orElse(null);
    var known = turns.knownServers();
    var policy = new CompletableFuture<AgentPolicy>();
    Thread.ofVirtual()
        .name("agent-policy")
        .start(() -> {
          try {
            policy.complete(AgentPolicy.of(site, chosen, known.get()));
          } catch (RuntimeException failed) {
            policy.completeExceptionally(failed);
          }
        });
    var ignoredFiles = new CompletableFuture<List<Path>>();
    if (settingsNoted) ignoredFiles.complete(List.of());
    else
      Thread.ofVirtual()
          .name("agent-settings")
          .start(() -> ignoredFiles.complete(AgentPolicy.ignoredSettings(site)));
    policy
        .thenCompose(
            ready -> connect.start(found, ready, request -> requestPermission(epoch, request)))
        .whenComplete((opened, failure) ->
            SwingUtilities.invokeLater(
                () -> connectSession(epoch, policy, ignoredFiles, opened, failure)));
  }

  private void connectSession(
      long epoch,
      CompletableFuture<AgentPolicy> policy,
      CompletableFuture<List<Path>> ignoredFiles,
      AgentClient opened,
      Throwable failure) {
    if (disposed || epoch != generation) {
      if (opened != null) opened.close();
      return;
    }
    if (failure != null) {
      starting = false;
      connectionFailed(failure);
      return;
    }
    client = opened;
    opened.exit().thenAccept(exit -> SwingUtilities.invokeLater(() -> agentExited(epoch, exit)));
    try {
      unsubscribe =
          opened.subscribe(update ->
              edt(() -> {
                if (epoch == generation && client == opened) update(update);
              }));
    } catch (RuntimeException failureToSubscribe) {
      connectionFailed(failureToSubscribe);
      return;
    }
    opened
        .initialize()
        .thenCompose(ignored -> opened.newSession())
        .thenCompose(created -> opened.setMode(created, "default").thenApply(ignored -> created))
        .whenComplete((created, error) ->
            edt(() -> sessionReady(epoch, policy, ignoredFiles, opened, created, error)));
  }

  private void agentExited(long epoch, AgentClient.Exit exit) {
    if (!disposed && epoch == generation) {
      client = null;
      unsubscribe.run();
      unsubscribe = () -> {};
      starting = false;
      var unsent = turns.disconnect();
      render(() -> showAgentExit(exit, unsent));
      refresh();
    }
    turns.processExited(epoch);
  }

  private void showAgentExit(AgentClient.Exit exit, boolean unsent) {
    permissionCards.cancelAll();
    discardReviewMessages(unsent);
    clearComposerSaveFailure();
    showProblem(
        agentProblem,
        "The agent stopped.",
        "Exit status " + exit.code() + "\n" + exit.said(),
        "Connect agent",
        "agent.start",
        () -> actions.run("agent.start"));
    if (!exit.said().isEmpty()) append("\nAgent diagnostics\n" + AgentSaid.code(exit.said()));
  }

  private void sessionReady(
      long epoch,
      CompletableFuture<AgentPolicy> policy,
      CompletableFuture<List<Path>> ignoredFiles,
      AgentClient opened,
      Session created,
      Throwable error) {
    if (client != opened || epoch != generation) return;
    starting = false;
    if (error != null) connectionFailed(error);
    else {
      // Insert the divider before publishing the session so its first message appears below it.
      if (thread.divide(NEW_CONVERSATION)) append("\n" + NEW_CONVERSATION + "\n");
      var sessionPolicy = policy.join();
      turns.connect(epoch, opened, created, sessionPolicy.secrets());
      sessionEngine = sessionPolicy.engine();
      engineNoted = false;
      if (sessionPolicy.engineShut()) {
        thread.note("agentEngineShut", ENGINE_SHUT);
        append("\n" + ENGINE_SHUT + "\n");
      }
      textRole = "";
      ignoredFiles.thenAccept(files -> edt(() -> noteIgnored(opened, files)));
      stateText.setText("Ready");
      refresh();
      render(composer::requestFocusInWindow);
    }
  }

  /// Where the panel reads the engine the window checks the site with, as a session starts.
  void engine(Supplier<Optional<Path>> engine) {
    this.engine = engine;
  }

  /// Where the panel reads the servers files the agent is refused, as a session starts.
  void secrets(Supplier<List<Path>> secrets) {
    turns.knownServers(secrets);
  }

  /// Says once that Claude settings in the site are not used. A site an agent worked in before may
  /// hold rules it was allowed then, and the builder may expect them to hold.
  private void noteIgnored(AgentClient opened, List<Path> files) {
    if (settingsNoted || files.isEmpty() || client != opened || disposed) return;
    settingsNoted = true;
    var names = files.stream().map(file -> site.relativize(file).toString()).toList();
    var says =
        "This site has Claude permission rules in "
            + String.join(" and ", names)
            + ". Studio doesn't use them: the agent follows Studio's rules for this site."
            + (files.size() == 1
                ? " Studio leaves the file as it is."
                : " Studio leaves the files as they are.");
    thread.note("agentIgnoredSettings", says);
    append("\n" + says + "\n");
    textRole = "";
    presentationChanged();
  }

  /// The window's engine changed. A session keeps the engine it was told about as it started, so
  /// the builder is told once that the agent still runs that one.
  void engineChanged() {
    if (turns.session() == null || engineNoted) return;
    var now = engine.get();
    if (now.equals(sessionEngine)) return;
    engineNoted = true;
    var says =
        "The agent still uses the engine it started with. Stop the agent and connect it again to"
            + " use the one you chose.";
    thread.note("agentEngineChanged", says);
    append("\n" + says + "\n");
    textRole = "";
    presentationChanged();
  }

  private void send() {
    var attachment =
        attached == null
            ? null
            : new AgentTurnLifecycle.Attachment(attached, AnnotationsPanel.copyText(attached));
    turns.send(composer.getText(), attachment);
  }

  @Override
  public void handOff(long checkpoint, List<Annotation> comments) {
    captureReviewConversation().handOff(checkpoint, comments);
  }

  private AgentHandoff captureReviewConversation() {
    var reviewedConversation = turns.conversation();
    return (checkpoint, comments) ->
        SwingUtilities.invokeLater(() -> {
          if (disposed) return;
          if (!turns.enqueueReview(reviewedConversation, checkpoint, comments)) {
            reviewCommentsNotSent();
          }
        });
  }

  private void showReviewSendFailure(String notice, String detail) {
    reviewSendNotice.setText(notice);
    reviewSendDetails.removeAll();
    if (detail != null)
      reviewSendDetails.add(
          ProblemDetails.disclosure("agentReviewSendDetails", AgentSaid.code(detail)));
    reviewSendDetails.setVisible(detail != null);
  }

  private void showServersChanged(boolean review) {
    if (review)
      showReviewSendFailure(
          "Studio didn’t send your review comments. Connect the agent again to send messages.",
          null);
    thread.note("agentServersChanged", SERVERS_CHANGED);
    append("\n" + SERVERS_CHANGED + "\n");
    textRole = "";
    stateText.setText("Connect the agent again");
    presentationChanged();
  }

  private void reviewCommentsNotSent() {
    var note =
        "Studio saved the review comments in the annotations file but couldn't send them"
            + " without an agent connection.";
    append("\n" + note + "\n");
    render(() -> actions.status(note));
    showProblem(
        agentProblem,
        note,
        null,
        found == null ? "Set up agent…" : "Connect agent",
        found == null ? "agent.configure" : "agent.start",
        () -> actions.run(found == null ? "agent.configure" : "agent.start"));
    presentationChanged();
  }

  private void showTurnEvent(AgentTurnLifecycle.Event event) {
    if (disposed) return;
    render(() -> {
      switch (event) {
        case AgentTurnLifecycle.Progress progress -> showTurnProgress(progress);
        case AgentTurnLifecycle.Saving saving -> showSaving(saving.review());
        case AgentTurnLifecycle.SaveRefused refusal -> showSaveRefusal(refusal);
        case AgentTurnLifecycle.ServersChanged changed -> {
          showServersChanged(changed.review());
          refresh();
        }
        case AgentTurnLifecycle.SendFailed failed -> showSendFailure(failed);
        case AgentTurnLifecycle.Sent sent -> showSent(sent);
        case AgentTurnLifecycle.CancelFailed failed -> showCancelFailure(failed.problem());
        case AgentTurnLifecycle.PromptEnded ended -> showPromptEnded(ended);
        case AgentTurnLifecycle.ReceiptsChecked checked -> showReceipts(checked);
        case AgentTurnLifecycle.Completed completed -> showCompletion(completed);
      }
    });
  }

  private void showTurnProgress(AgentTurnLifecycle.Progress progress) {
    switch (progress) {
      case CHECKPOINTING -> stateText.setText("Taking a checkpoint…");
      case CANCELLING -> {
        permissionCards.cancelAll();
        refresh();
      }
      case FINISHING -> {
        // Reply fragments may still be waiting for layout when the prompt completes.
        render(thread::settle);
        permissionCards.cancelAll();
        refresh();
      }
      case IDLE -> refresh();
    }
  }

  private void showSaving(boolean review) {
    clearProblem(agentProblem);
    if (!review) clearComposerSaveFailure();
    stateText.setText("Saving design files…");
    refresh();
  }

  private void showSaveRefusal(AgentTurnLifecycle.SaveRefused refusal) {
    if (refusal.review()) {
      showReviewSendFailure(refusal.reason() + " Studio didn’t send your review comments.", null);
    } else {
      sendNotice.setText(refusal.reason() + " Studio didn’t send your message.");
      composerSaveFailed = true;
    }
    refresh();
  }

  private void showSent(AgentTurnLifecycle.Sent sent) {
    var outgoing = sent.outgoing();
    turnActivity = "Waiting for the agent";
    user(outgoing.text());
    if (outgoing.attachment() != null)
      thread.attachment(annotationLabel(outgoing.attachment().annotation()));
    stateText.setText("Working…");
    if (!sent.review()) {
      attached = null;
      clearComposer(outgoing);
    }
    refresh();
  }

  private void showPromptEnded(AgentTurnLifecycle.PromptEnded ended) {
    if (ended.problem() != null) {
      var cause = rootCause(ended.problem());
      if (needsLogin(cause)) {
        connectionFailed(cause);
        return;
      }
      showProblem(
          agentProblem, "The agent couldn't finish this turn.", cause.toString(), null, null, null);
    } else if (ended.stopped()) {
      actions.status("Agent turn stopped.");
    }
    stateText.setText("Ready");
  }

  private void showReceipts(AgentTurnLifecycle.ReceiptsChecked checked) {
    if (checked.problem() != null) {
      showProblem(
          receiptProblem,
          "Studio couldn't check for new receipts. Check the world before applying again.",
          rootCause(checked.problem()).toString(),
          "Retry",
          "agent.check-receipts",
          () -> run("agent.check-receipts"));
    } else {
      if (checked.retryResolved()) clearProblem(receiptProblem);
      for (var id : checked.ids()) {
        var note =
            "A new receipt appeared during the agent turn. The receipt does not prove what"
                + " changed in the world. Check the world before applying again.";
        receiptText.setText(note);
        receiptNotice.setVisible(true);
        receiptDetails.removeAll();
        receiptDetails.add(ProblemDetails.disclosure("agentReceiptDetails", "Receipt " + id));
        receiptDetails.setVisible(true);
        if (checked.latestConversation()) append("\n" + note + "\nReceipt " + id + "\n");
        render(() -> actions.status("A new receipt appeared during the agent turn."));
      }
    }
    presentationChanged();
  }

  private void showCompletion(AgentTurnLifecycle.Completed completed) {
    if (!completed.latestConversation()) return;
    if (completed.problem() != null) {
      showProblem(
          agentProblem,
          "The agent finished, but Studio couldn't open its changes for review.",
          rootCause(completed.problem()).toString(),
          "Review changes",
          "proposal.review",
          () -> actions.run("proposal.review"));
    } else if (!completed.message().isEmpty()) {
      append("\n" + completed.message() + "\n");
    }
  }

  private boolean ownsReviewFocus() {
    var window = SwingUtilities.getWindowAncestor(this);
    if (window == null) return proposals.agentTaskSelected();
    if (!isShowing() || !window.isFocused()) return false;
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    return focus == null
        ? proposals.agentTaskSelected()
        : SwingUtilities.isDescendingFrom(focus, this);
  }

  private static Throwable rootCause(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null)
      failure = failure.getCause();
    return failure;
  }

  private void showCancelFailure(Throwable problem) {
    showProblem(
        agentProblem,
        "Studio couldn't ask the agent to stop the turn.",
        problem.toString(),
        "Stop agent",
        "agent.stop",
        () -> actions.run("agent.stop"));
    refresh();
  }

  private CompletableFuture<PermissionDecision> requestPermission(
      long epoch, PermissionRequest request) {
    var answer = new CompletableFuture<PermissionDecision>();
    SwingUtilities.invokeLater(() -> {
      // A replacement agent may reuse a session ID, but only the current connection may ask.
      var accepting = !disposed && epoch == generation ? turns.permissionSession() : null;
      permissionCards.offer(accepting, request, answer);
    });
    return answer;
  }

  void focusPermission() {
    permissionCards.focus();
  }

  void setTranscriptMode(boolean log) {
    logItem.setSelected(log);
    var view = log ? transcript : thread;
    if (view.isVisible()) return;
    ((java.awt.CardLayout) threadView.getLayout()).show(threadView, log ? "log" : "thread");
    threadView.scrollRectToVisible(new Rectangle(0, 0, 1, 1));
  }

  void laterWith(java.util.function.BiConsumer<Integer, Runnable> later) {
    permissionCards.laterWith(later);
  }

  void permissionRecorded(ToolCall tool, String detail) {
    append("\nPermission · " + toolName(tool) + "\n" + detail + "\n");
    textRole = "";
  }

  private void user(String message) {
    thread.nextTurn();
    thread.said("You", message);
    append("\nYou\n" + message + "\n");
    textRole = "";
  }

  void update(Update update) {
    // What a closed session, or one Studio never opened, still sends has no place here.
    var session = turns.session();
    if (!demo && (session == null || !session.id().equals(update.sessionId()))) return;
    if (update instanceof TextUpdate text) updateText(text);
    else if (update instanceof ToolUpdate tool) updateTool(tool);
    else return;
    presentationChanged();
  }

  private void updateText(TextUpdate text) {
    var role =
        switch (text.kind()) {
          case "agent_message_chunk" -> "Agent";
          // The builder's own messages are shown as they are sent and never come back from
          // the agent. Words the agent sends marked as the builder's are the agent's.
          case "user_message_chunk" -> AS_YOURS;
          default -> "Agent thinking";
        };
    if (!textRole.equals(role)) append("\n" + role + "\n");
    String speaker =
        role.equals("Agent") ? (demo ? "Claude Agent" : found == null ? role : found.name()) : role;
    thread.text(speaker, text.text());
    append(text.text().prosePart());
    textRole = role;
  }

  private void updateTool(ToolUpdate tool) {
    var updated = thread.call(tool.tool());
    permissionCards.toolUpdated(updated);
    turnActivity = "Using a tool";
    if (turns.running() && !needsPermission() && !turns.cancelling())
      activity.setText(turnActivity);
    var merged = updated != null ? updated.latest() : tool.tool().fields();
    var title = AgentToolText.title(merged);
    var command =
        AgentToolText.command(merged)
            ? AgentToolText.subject(merged, site).orElse(AgentSaid.nothing())
            : AgentSaid.nothing();
    append(
        "\nTool · "
            + toolName(tool.tool())
            + " · "
            + AgentToolText.status(merged)
            + "\n"
            + (title.isBlank() ? "Tool call" : title.code())
            + "\n"
            + (command.isBlank() || command.equals(title) ? "" : command.code() + "\n"));
    textRole = "";
  }

  /// The tool's name as the complete transcript writes it, in code mode.
  private static String toolName(ToolCall tool) {
    var name = AgentToolText.name(tool);
    return name.isBlank() ? "Tool" : name.codeLine(AgentLimits.TITLE);
  }

  /// Adds to the complete transcript. What is added is Studio's own words, the builder's, or an
  /// agent's already in code or prose mode.
  private void append(String shown) {
    transcriptText.append(shown);
  }

  private void connectionFailed(Throwable failure) {
    stop();
    var cause = rootCause(failure);
    boolean needsLogin = needsLogin(cause);
    boolean noSandbox = !needsLogin && noSandbox(cause);
    showProblem(
        agentProblem,
        needsLogin
            ? "Log in to your agent in a terminal, then reconnect."
            : noSandbox ? NO_SANDBOX : "Studio couldn't connect to the agent.",
        (needsLogin ? "For Claude, run claude and then /login.\n" : "") + cause,
        "Connect agent",
        "agent.start",
        () -> actions.run("agent.start"));
    refresh();
  }

  /// Whether the agent refused to start because its commands can't be put in a sandbox. Studio asks
  /// for one and never runs the agent without it.
  static boolean noSandbox(Throwable cause) {
    if (!(cause instanceof AgentProtocol.Refusal refusal)) return false;
    if (refusal.data() instanceof Map<?, ?> data
        && "sandbox_required_unavailable".equals(data.get("startupFailureReason"))) return true;
    var message = String.valueOf(refusal.getMessage()).toLowerCase(java.util.Locale.ROOT);
    return message.contains("sandbox") && message.contains("unavailable");
  }

  private static boolean needsLogin(Throwable cause) {
    return cause instanceof AgentProtocol.Refusal refusal
        && refusal.code() == -32000
        && refusal.getMessage().contains("Authentication required");
  }

  private void showSendFailure(AgentTurnLifecycle.SendFailed failed) {
    var detail = rootCause(failed.problem()).toString();
    var step =
        switch (failed.step()) {
          case SAVE -> "save your design files";
          case SERVER_FILES -> "check which servers files the agent must stay out of";
          case CHECKPOINT -> "save a checkpoint";
          case INVENTORY -> "check for existing receipts";
          case PROMPT -> null;
        };
    if (failed.review()) {
      var notice =
          step == null
              ? "Studio couldn't send your review comments to the agent."
              : "Studio couldn't " + step + ", so it didn't send your review comments.";
      showReviewSendFailure(notice, detail);
    } else {
      showProblem(
          agentProblem,
          step == null
              ? "Studio couldn't send your message to the agent."
              : "Studio couldn't " + step + ", so it didn't send your message.",
          detail,
          "Retry",
          "agent.send",
          () -> {
            if (turns.isCurrent(failed.conversation())) run("agent.send");
          });
    }
    refresh();
  }

  private static void clearProblem(JPanel panel) {
    panel.setVisible(false);
    panel.removeAll();
  }

  private static void showProblem(
      JPanel panel, String headline, String detail, String label, String id, Runnable action) {
    int gap = StudioTheme.px("space-4");
    var content = Ui.column(gap, Prose.small(headline, "danger-text"));
    if (action != null) {
      var button = Buttons.secondary(label, Buttons.Height.COMPACT);
      button.setActionCommand(id);
      button.addActionListener(event -> action.run());
      content.add(Ui.row(gap, button));
    }
    // A detail can quote what the agent answered with.
    if (detail != null)
      content.add(ProblemDetails.disclosure("agentProblemDetails", AgentSaid.code(detail)));
    panel.removeAll();
    panel.add(content);
    panel.setVisible(true);
    panel.revalidate();
    panel.repaint();
  }

  private void stop() {
    generation++;
    discoveryGeneration++;
    discovering = false;
    var stopped = client;
    client = null;
    starting = false;
    unsubscribe.run();
    unsubscribe = () -> {};
    var unsent = turns.disconnect();
    render(() -> {
      discardReviewMessages(unsent);
      clearProblem(agentProblem);
      clearComposerSaveFailure();
      stateText.setText("");
    });
    render(permissionCards::cancelAll);
    if (stopped != null) stopped.close();
    refresh();
  }

  private void discardReviewMessages(boolean unsent) {
    reviewSendNotice.setText("");
    reviewSendDetails.removeAll();
    if (unsent)
      append(
          "\nThe agent stopped before the queued comments were sent. They are still in the annotations file.\n");
  }

  private void clearComposerSaveFailure() {
    composerSaveFailed = false;
    sendNotice.setText("");
  }

  void refresh() {
    render(this::refreshComponents);
  }

  private void refreshComponents() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    var cancel = buttons.get("agent.cancel");
    boolean wasComposing =
        focus != null && focus != cancel && SwingUtilities.isDescendingFrom(focus, composeContent);
    boolean wasCancelling = focus == cancel;
    updateTranscriptState();
    refreshComposerControls();
    refreshButtons();
    var working = turns.running();
    cancel.setVisible(working);
    refreshComposerEditability();
    if (working && !needsPermission() && wasComposing) cancel.requestFocusInWindow();
    else if (!working && wasCancelling && turns.session() != null) composer.requestFocusInWindow();
    changed.run();
  }

  private void refreshComposerControls() {
    var working = turns.running();
    busyBar.setVisible(working);
    activity.setText(
        needsPermission()
            ? "Waiting for your permission."
            : turns.cancelling() ? "Stopping the turn…" : turnActivity);
    input.setVisible(!working && !demo);
    messageActions.setVisible(!working && !demo);
    attachmentRow.setVisible(attached != null && !working && !demo);
    if (attached != null) {
      chip.setText(annotationLabel(attached));
      chip.setToolTipText(AnnotationsPanel.copyText(attached));
    }
    buttons
        .get("agent.attach-annotation")
        .setText(
            annotations != null && annotations.selectedNote() != null
                ? "Attach annotation"
                : "Choose annotation…");
    buttons.get("agent.send").setText(turns.saving() ? "Preparing…" : "Send message");
  }

  private void refreshButtons() {
    buttons.forEach((id, button) -> {
      var reason = unavailableReason(id);
      button.setEnabled(reason == null);
      button.setToolTipText(reason);
      button.getAccessibleContext().setAccessibleDescription(reason);
    });
  }

  private void refreshComposerEditability() {
    var working = turns.running();
    composer.setEditable(!demo && !turns.saving() && !working && !disposed);
    composer.setEnabled(!working);
    composer
        .getAccessibleContext()
        .setAccessibleDescription(
            working ? "Waiting for the current turn" : "Message to the agent");
    composer.setToolTipText(
        working
            ? !needsPermission()
                ? "Wait for the turn to finish or stop it before sending another message."
                : "Answer the permission request or stop the turn before sending another message."
            : null);
  }

  private void clearComposer(AgentTurnLifecycle.Outgoing sent) {
    SwingUtilities.invokeLater(() -> {
      if (turns.isCurrent(sent.conversation()) && composer.getText().equals(sent.text()))
        render(() -> composer.setText(""));
    });
  }

  private void scheduleRefresh() {
    // Editability rebuilds wrapped views, so the document's own listeners must finish first.
    if (refreshQueued) return;
    refreshQueued = true;
    SwingUtilities.invokeLater(() -> {
      refreshQueued = false;
      if (!disposed) refresh();
    });
  }

  void presentationChanged() {
    render(() -> {
      updateTranscriptState();
      changed.run();
    });
  }

  private void updateTranscriptState() {
    boolean connected = turns.session() != null;
    boolean empty = !demo && !connected;
    refreshSendRetry(connected);
    reviewSendProblem.setVisible(turns.reviewSendFailed());
    transcriptCards.show(transcriptContent, empty ? "empty" : "messages");
    state.setVisible(starting || turns.saving());
    location.setVisible(demo);
    connectionDetails.setVisible(
        !empty
            || state.isVisible()
            || displayRecovery.isVisible()
            || receiptNotice.isVisible()
            || receiptProblem.isVisible()
            || agentProblem.isVisible());
    composeContent.setVisible(connected);
    showConnection(connected);
    refreshEmptyState(empty);
  }

  private void refreshSendRetry(boolean connected) {
    boolean sendFailed = composerSaveFailed && connected;
    sendNotice.setVisible(sendFailed);
    retrySend.setVisible(sendFailed);
    sendProblem.setVisible(sendFailed);
    retrySend.setEnabled(sendFailed && unavailableReason("agent.send") == null);
  }

  private void refreshEmptyState(boolean empty) {
    // Once connected the empty state is not just hidden: its words are cleared too, so a screen
    // reader never reads "Agent found" beside a live session.
    emptyTitle.setText(
        !empty
            ? ""
            : discovering
                ? "Looking for an agent…"
                : found == null ? "No agent connected" : "Agent found");
    emptyMessage.setText(
        !empty
            ? ""
            : starting
                ? "Opening the agent session."
                : discovering
                    ? "Studio is checking for an agent."
                    : found == null
                        ? "Set up an agent to work on design files."
                        : "Connect the agent Studio found. " + NOT_KEPT);
    refreshEmptyStateActions(empty);
  }

  private void refreshEmptyStateActions(boolean empty) {
    emptyAgent.setText(found == null ? "Set up agent…" : "Connect " + found.name());
    emptyAgent.setVisible(empty && !starting && !discovering);
    emptyAgent.setToolTipText(found == null ? null : String.join(" ", found.command()));
    emptyAgent.setEnabled(
        unavailableReason(found == null ? "agent.configure" : "agent.start") == null);
    emptySetup.setVisible(empty && found != null && !starting && !discovering);
    emptySetup.setEnabled(unavailableReason("agent.configure") == null);
  }

  /// A connected pane says so, with the command that runs the agent in the tooltip. The text only
  /// changes when the words do, since setting it again would announce it again.
  private void showConnection(boolean connected) {
    if (demo || found == null || discovering) return;
    var line = connected ? "Connected to " + found.name() : found.name();
    if (!line.equals(shownConnection)) {
      shownConnection = line;
      discoveryText.setText(line);
    }
    discovery.setToolTipText(connected ? String.join(" ", found.command()) : null);
    discovery.getAccessibleContext().setAccessibleName(line);
  }

  void render(Runnable update) {
    requireEdt();
    try {
      update.run();
    } catch (RuntimeException failure) {
      displayFailure(failure);
    }
  }

  void displayFailure(RuntimeException failure) {
    LOG.log(
        System.Logger.Level.WARNING, "Agent presentation failed; session remains open", failure);
    try {
      displayDetails.removeAll();
      // A failure to show the agent's text can quote that text.
      displayDetails.add(
          ProblemDetails.disclosure("agentDisplayDetails", AgentSaid.code(failure.toString())));
      displayDetails.setVisible(true);
      displayNotice.setVisible(true);
      displayRecovery.setVisible(true);
      connectionDetails.setVisible(true);
      revalidate();
      repaint();
    } catch (RuntimeException reportingFailure) {
      LOG.log(
          System.Logger.Level.WARNING,
          "Could not show the agent presentation error",
          reportingFailure);
    }
  }

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Agent view state belongs to the event dispatch thread");
  }

  private void edt(Runnable update) {
    SwingUtilities.invokeLater(() -> {
      if (!disposed) update.run();
    });
  }

  static JTextArea note(String text, String color) {
    var area = new JTextArea(text);
    area.setEditable(false);
    area.setFocusable(false);
    area.setOpaque(false);
    // A null border is the look and feel's to fill, so a theme change would pad the text.
    area.setBorder(javax.swing.BorderFactory.createEmptyBorder());
    area.setMargin(new Insets(0, 0, 0, 0));
    area.setLineWrap(true);
    area.setWrapStyleWord(true);
    area.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(area, color);
    return area;
  }

  private static final class Composer extends JTextArea {
    Composer() {
      super(2, 0);
      setBorder(null);
      setMargin(new Insets(0, 0, 0, 0));
      StudioTheme.bg(this, "surface-editor");
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      var size = super.getPreferredScrollableViewportSize();
      size.height = getRows() * getRowHeight();
      return size;
    }

    @Override
    protected void paintComponent(java.awt.Graphics graphics) {
      super.paintComponent(graphics);
      if (getDocument().getLength() != 0) return;
      graphics.setColor(StudioTheme.color("text-muted"));
      graphics.setFont(getFont());
      graphics.drawString("Message to agent", 0, graphics.getFontMetrics().getAscent());
    }
  }

  private static final class TranscriptCards extends StudioPanel implements Scrollable {
    TranscriptCards() {
      super(new java.awt.CardLayout());
    }

    @Override
    public Dimension getPreferredSize() {
      for (var card : getComponents()) if (card.isVisible()) return card.getPreferredSize();
      return super.getPreferredSize();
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

  @Override
  public void close() {
    requireEdt();
    if (disposed) return;
    disposed = true;
    stop();
    turns.close();
    thread.close();
    discoveryText.close();
    locationText.close();
    stateText.close();
    transcriptText.close();
    receiptText.close();
    changed = () -> {};
  }
}
