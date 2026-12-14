package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.PromptResult;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentProtocol.TextUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentProtocol.ToolUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.Update;
import org.assemblyengine.studio.agent.AgentReceipts;
import org.assemblyengine.studio.agent.AgentRecording;
import org.assemblyengine.studio.agent.AgentReviewMessage;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.proposal.AgentHandoff;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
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

/// Owns a session for this workspace, not for a docking attachment. All view state belongs to EDT.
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

  private record PendingPermission(
      PermissionRequest request, CompletableFuture<PermissionDecision> answer) {}

  private enum Origin {
    COMPOSER,
    REVIEW
  }

  private static final class Turn {
    private final AgentClient owner;
    private final ProposalController.AgentTurn checkpoint;
    private AgentReceipts receipts;
    private boolean finishing;
    private boolean polling;
    private boolean observationFailed;

    private Turn(AgentClient owner, ProposalController.AgentTurn checkpoint) {
      this.owner = owner;
      this.checkpoint = checkpoint;
    }
  }

  private final ActionContext actions;
  private final Path site;
  private final SaveTabs saveTabs;
  private final Supplier<String> context;
  private final Connect connect;
  // The engine the window checks the site with now, which a session is told about as it starts.
  private Supplier<Optional<Path>> engine = Optional::empty;
  // The servers files and preferences folder the agent is refused, read as a session starts.
  private Supplier<List<Path>> secrets = List::of;
  // The servers files the open session refuses, and whether Studio has learned of another since.
  private List<Path> sessionSecrets = List.of();
  private boolean serversChanged;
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

  static final String NETWORK =
      "This is a network request: a command the agent runs wants to reach another computer. If"
          + " you allow it, what the command sends leaves your computer.";

  static final String ONLY_PERMANENT =
      "The agent offered only permanent permission for this, which Studio doesn't grant.";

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
  private Runnable retryMessage;
  private Origin retryOrigin;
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
  private final JPanel permissions = new StudioPanel(new BorderLayout());
  // The card of the request that waits, or null.
  private PinnedFoot pinned;
  private final List<PendingPermission> waiting = new ArrayList<>();
  private AgentThread.CallRow pendingRow;
  // The request the card is showing, the fields it was last drawn from, and whether the agent has
  // changed them since it asked.
  private PendingPermission carded;
  // The agent changed the request the card shows, and the builder has not asked to see it.
  private boolean unseen;
  // The changed request has just been shown. Allowing waits until it can have been read.
  private boolean allowHeld;
  // Whether the card shows a request as the agent changed it, which it says while allow is held.
  private boolean changedShown;
  private long holdTicket;
  // What runs a task after some milliseconds, which a test replaces to run it when it chooses.
  private java.util.function.BiConsumer<Integer, Runnable> later =
      (millis, task) -> {
        var timer = new javax.swing.Timer(millis, event -> task.run());
        timer.setRepeats(false);
        timer.start();
      };

  /// How long a changed request is shown before it can be allowed.
  static final int READ_MILLIS = 1_500;

  static final String SAME_IDS =
      "Studio refused this request. Two of its choices had the same id, so an answer would not"
          + " say which was meant.";
  private final Map<String, JButton> buttons = new LinkedHashMap<>();
  private AgentDiscovery.Found found;
  private StudioPreferences preferences;
  private long discoveryGeneration;
  private boolean discovering = true;
  private AgentClient client;
  private Session session;
  private Runnable unsubscribe = () -> {};
  private Runnable changed = () -> {};
  private final ExecutorService receiptWorker =
      Executors.newSingleThreadExecutor(Thread.ofVirtual().name("agent-receipts").factory());
  private final javax.swing.Timer receiptTimer =
      new javax.swing.Timer(500, event -> pollReceipts());
  private ProposalController proposals;
  private Turn activeTurn;
  private Turn receiptRetry;
  private final ArrayDeque<String> reviewMessages = new ArrayDeque<>();
  private boolean starting;
  private boolean saving;
  private boolean working;
  private boolean cancelling;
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
        AgentClient::start);
    engine(engine);
    this.secrets = () -> AgentPolicy.secrets(preferences);
    this.proposals = proposals;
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
    super("agent", "Agent", "agent");
    this.actions = actions;
    this.site = site;
    this.saveTabs = saveTabs;
    this.context = context;
    this.connect = connect;
    demo = mode == WorkspaceToolbar.Mode.RECORDED_DEMO;
    configureConnectionLabels();
    var gap = StudioTheme.px("space-6");
    configureComposerAndReceiptNotice();
    configurePermissionFocus();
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
    compose.add(Ui.column(gap, sendProblem, input), BorderLayout.NORTH);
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

  private void configurePermissionFocus() {
    permissions.setOpaque(false);
    permissions.setVisible(false);
    permissions.setFocusable(true);
    permissions.setName("agentPermissionCard");
    permissions.getAccessibleContext().setAccessibleName("Permission requested");
    int permissionFocus = StudioTheme.px("stroke-focus");
    var hiddenRing = Ui.pad(permissionFocus, permissionFocus, permissionFocus, permissionFocus);
    permissions.setBorder(hiddenRing);
    // A request is brought into view when it gets its size, wherever the keyboard focus is: one
    // left under the bar at the foot of the pane is a request with choices nobody can see. Only
    // a change of its size does this, so reading back up the conversation is not undone by rows
    // that move it.
    permissions.addComponentListener(
        new java.awt.event.ComponentAdapter() {
          @Override
          public void componentResized(java.awt.event.ComponentEvent event) {
            if (!waiting.isEmpty() && permissions.isVisible())
              permissions.scrollRectToVisible(new Rectangle(permissions.getSize()));
          }
        });
    permissions.addFocusListener(
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusGained(java.awt.event.FocusEvent event) {
            permissions.setBorder(Ui.outline("focus-ring", permissionFocus, false));
          }

          @Override
          public void focusLost(java.awt.event.FocusEvent event) {
            permissions.setBorder(hiddenRing);
          }
        });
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
      if (retryMessage != null && !saving && !working && activeTurn == null && session != null)
        retryMessage.run();
    });
    return FocusReturn.install(Ui.column(gap, sendNotice, Ui.row(gap, retrySend)));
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
    // The choices of a request taller than the view are held at the end of what shows of it. The
    // card is told when the view moves or changes size, and the view is drawn again whole when
    // the choices move, since a scroll otherwise copies the pixels they were drawn on.
    messages
        .getViewport()
        .addChangeListener(event -> {
          if (pinned != null && pinned.place()) messages.getViewport().repaint();
        });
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
      AgentRecording.replay(this::user, this::update, this::recordedPermission);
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
    var request = waiting.isEmpty() ? null : waiting.getFirst();
    button.addActionListener(event -> {
      if (!(id.equals("agent.allow") || id.equals("agent.reject"))
          || (!waiting.isEmpty() && waiting.getFirst() == request)) actions.run(id);
    });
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
    return working;
  }

  boolean needsPermission() {
    return !waiting.isEmpty();
  }

  /// How many requests wait for an answer, the open one and those behind it.
  int waitingPermissions() {
    return waiting.size();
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
          session == null
              ? "Connect an agent first."
              : working || saving
                  ? "Wait for this turn to finish."
                  : id.equals("agent.remove-annotation")
                      ? attached == null ? "No annotation attached." : null
                      : annotations == null || annotations.notes().isEmpty()
                          ? "Add an annotation first."
                          : null;
      case "agent.send" ->
          session == null
              ? "Connect an agent first."
              : serversChanged
                  ? "Connect the agent again first."
                  : working || saving || activeTurn != null
                      ? "Wait for this turn to finish."
                      : composer.getText().isBlank() ? "Write a message first." : null;
      case "agent.cancel" ->
          !working ? "No agent turn is running." : cancelling ? "Stopping the turn." : null;
      case "agent.check-receipts" ->
          receiptRetry == null
              ? "There is no receipt check to retry."
              : receiptRetry.polling ? "Studio is checking for new receipts." : null;
      case "agent.allow", "agent.reject" ->
          waiting.isEmpty()
              ? "No permission request is pending."
              : option(waiting.getFirst().request(), id).isEmpty()
                  ? "The agent did not offer this permission choice."
                  // A request the agent changed is not allowed before it is shown and read, by
                  // the button or by the keyboard.
                  : id.equals("agent.allow") && unseen
                      ? "Show the changed request first."
                      : id.equals("agent.allow") && allowHeld
                          ? changedShown
                              ? "Read the changed request first."
                              : "Read the request first."
                          : null;
      default -> "Proposal review is separate from the agent session.";
    };
  }

  void run(String id) {
    requireEdt();
    if (unavailableReason(id) != null) return;
    switch (id) {
      case "agent.start" -> open();
      case "agent.configure" -> setUp();
      case "agent.stop" -> stop();
      case "agent.send" -> send();
      case "agent.attach-annotation" -> attachAnnotation();
      case "agent.remove-annotation" -> attach(null);
      case "agent.cancel" -> stopTurn();
      case "agent.check-receipts" -> retryReceiptScan(receiptRetry);
      case "agent.allow", "agent.reject" -> decide(id);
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
    var known = secrets;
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
        .thenCompose(ready -> connect.start(found, ready, this::requestPermission))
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
    opened.exit().thenAccept(exit -> edt(() -> agentExited(opened, exit)));
    try {
      unsubscribe =
          opened.subscribe(update ->
              edt(() -> {
                if (client == opened) update(update);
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

  private void agentExited(AgentClient opened, AgentClient.Exit exit) {
    if (client == opened) {
      client = null;
      unsubscribe.run();
      unsubscribe = () -> {};
      starting = working = saving = false;
      session = null;
      cancelPermissions();
      showProblem(
          agentProblem,
          "The agent stopped.",
          "Exit status " + exit.code() + "\n" + exit.said(),
          "Connect agent",
          "agent.start",
          () -> actions.run("agent.start"));
      if (!exit.said().isEmpty()) append("\nAgent diagnostics\n" + AgentSaid.code(exit.said()));
      refresh();
    }
    var turn = activeTurn;
    if (turn != null && turn.owner == opened) finishTurn(turn);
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
      session = created;
      sessionEngine = policy.join().engine();
      sessionSecrets = policy.join().secrets();
      serversChanged = false;
      engineNoted = false;
      if (policy.join().engineShut()) {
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
    this.secrets = secrets;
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
    if (session == null || engineNoted) return;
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
    send(composer.getText(), Origin.COMPOSER);
  }

  @Override
  public void handOff(long checkpoint, List<Annotation> comments) {
    captureReviewConversation().handOff(checkpoint, comments);
  }

  private AgentHandoff captureReviewConversation() {
    var reviewedSession = session;
    return (checkpoint, comments) ->
        SwingUtilities.invokeLater(() -> {
          if (disposed) return;
          if (session == null || session != reviewedSession) {
            reviewCommentsNotSent();
            return;
          }
          reviewMessages.addLast(AgentReviewMessage.text(checkpoint, comments));
          sendNextReview();
        });
  }

  private void sendNextReview() {
    if (reviewMessages.isEmpty() || working || saving || activeTurn != null) return;
    if (session == null) {
      reviewMessages.clear();
      reviewCommentsNotSent();
      return;
    }
    send(reviewMessages.removeFirst(), Origin.REVIEW);
  }

  /// Says that the session must be connected again before it takes another turn, and holds turns
  /// until it is.
  private void serversChanged(Origin origin) {
    if (!serversChanged) {
      serversChanged = true;
      thread.note("agentServersChanged", SERVERS_CHANGED);
      append("\n" + SERVERS_CHANGED + "\n");
      textRole = "";
    }
    if (origin == Origin.REVIEW) reviewCommentsNotSent();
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

  private record OutgoingMessage(
      long epoch,
      String message,
      Origin origin,
      Annotation attachment,
      String subject,
      AgentClient owner) {}

  private void send(String message, Origin origin) {
    if (saving) return;
    long epoch = generation;
    var attachment = origin == Origin.COMPOSER ? attached : null;
    // The subject is what the builder had selected as they pressed Send. Saving and the checkpoint
    // come after, and a selection made meanwhile belongs to the next message, not this one.
    var subject = context.get();
    var opened = client;
    clearProblem(agentProblem);
    retryMessage = null;
    retryOrigin = null;
    sendNotice.setText("");
    saving = true;
    stateText.setText("Saving design files…");
    refresh();
    var outgoing = new OutgoingMessage(epoch, message, origin, attachment, subject, opened);
    var unchanged = checkSessionServers();
    saveTabs.save(
        () -> unchanged.thenAccept(fine -> edt(() -> prepareTurn(outgoing, fine))),
        reason -> edt(() -> saveForTurnFailed(epoch, message, origin, reason)));
  }

  private CompletableFuture<Boolean> checkSessionServers() {
    // The agent only knows which server files to refuse from the start of its session.
    // Compare off the EDT while the tabs save, before handing it a turn.
    var known = secrets;
    var told = sessionSecrets;
    var unchanged = new CompletableFuture<Boolean>();
    Thread.ofVirtual()
        .name("agent-servers-files")
        .start(() -> {
          try {
            unchanged.complete(
                known.get().stream()
                    .allMatch(path -> told.contains(path.toAbsolutePath().normalize())));
          } catch (RuntimeException unreadable) {
            // Files Studio can't list now are not ones it would use.
            unchanged.complete(true);
          }
        });
    return unchanged;
  }

  private void saveForTurnFailed(long epoch, String message, Origin origin, String reason) {
    if (disposed || epoch != generation) return;
    saving = false;
    if (session != null) {
      sendNotice.setText(reason + " Studio didn’t send your message.");
      retryOrigin = origin;
      retryMessage = origin == Origin.COMPOSER ? this::send : () -> send(message, origin);
    }
    refresh();
  }

  private void prepareTurn(OutgoingMessage outgoing, boolean serversUnchanged) {
    if (disposed || outgoing.epoch() != generation || session == null) return;
    if (!serversUnchanged) {
      saving = false;
      serversChanged(outgoing.origin());
      refresh();
      return;
    }
    stateText.setText("Taking a checkpoint…");
    var preparation =
        proposals == null
            ? CompletableFuture.<ProposalController.AgentTurn>completedFuture(null)
            : proposals.prepareAgentTurn();
    preparation.whenComplete((checkpoint, failure) ->
        SwingUtilities.invokeLater(() -> checkpointReady(outgoing, checkpoint, failure)));
  }

  private void checkpointReady(
      OutgoingMessage outgoing, ProposalController.AgentTurn checkpoint, Throwable failure) {
    // A checkpoint reserved before disconnect still needs to be released by its original turn.
    if (disposed || outgoing.epoch() != generation || client != outgoing.owner()) {
      if (checkpoint != null) proposals.finishAgentTurn(checkpoint);
      return;
    }
    if (failure != null) {
      saving = false;
      sendFailed(
          outgoing.epoch(), outgoing.message(), outgoing.origin(), "save a checkpoint", failure);
      refresh();
      return;
    }
    var turn = new Turn(outgoing.owner(), checkpoint);
    activeTurn = turn;
    CompletableFuture.supplyAsync(
            () -> {
              try {
                return AgentReceipts.begin(site);
              } catch (IOException problem) {
                throw new CompletionException(problem);
              }
            },
            receiptWorker)
        .whenComplete(
            (receipts, problem) -> edt(() -> receiptsReady(outgoing, turn, receipts, problem)));
  }

  private void receiptsReady(
      OutgoingMessage outgoing, Turn turn, AgentReceipts receipts, Throwable problem) {
    if (activeTurn != turn || turn.finishing) return;
    if (problem != null) {
      sendFailed(
          outgoing.epoch(),
          outgoing.message(),
          outgoing.origin(),
          "check for existing receipts",
          problem);
      finishTurn(turn);
      return;
    }
    turn.receipts = receipts;
    if (outgoing.epoch() != generation || client != outgoing.owner()) {
      finishTurn(turn);
      return;
    }
    promptAgent(outgoing, turn);
  }

  private void promptAgent(OutgoingMessage outgoing, Turn turn) {
    saving = false;
    working = true;
    turnActivity = "Waiting for the agent";
    cancelling = false;
    var message = outgoing.message();
    var attachment = outgoing.attachment();
    user(message);
    if (attachment != null) thread.attachment(annotationLabel(attachment));
    stateText.setText("Working…");
    receiptTimer.start();
    CompletableFuture<PromptResult> prompt;
    try {
      var blocks =
          attachment == null
              ? List.of(outgoing.subject(), message)
              : List.of(outgoing.subject(), AnnotationsPanel.copyText(attachment), message);
      prompt = outgoing.owner().prompt(session, blocks);
    } catch (RuntimeException error) {
      sendFailed(outgoing.epoch(), message, outgoing.origin(), null, error);
      finishTurn(turn);
      return;
    }
    prompt.whenComplete((result, error) -> edt(() -> promptFinished(turn, result, error)));
    if (outgoing.origin() == Origin.COMPOSER) {
      attached = null;
      clearComposer(message);
    }
    refresh();
  }

  private void promptFinished(Turn turn, PromptResult result, Throwable error) {
    if (activeTurn != turn || turn.finishing || client != turn.owner) return;
    if (error != null) {
      var cause = rootCause(error);
      if (needsLogin(cause)) connectionFailed(cause);
      else
        showProblem(
            agentProblem,
            "The agent couldn't finish this turn.",
            cause.toString(),
            null,
            null,
            null);
    } else if (cancelling && "cancelled".equals(result.stopReason()))
      actions.status("Agent turn stopped.");
    stateText.setText("Ready");
    finishTurn(turn);
  }

  private void pollReceipts() {
    var turn = activeTurn;
    if (turn == null
        || turn.receipts == null
        || turn.finishing
        || turn.polling
        || turn.observationFailed) return;
    turn.polling = true;
    scanReceipts(turn)
        .whenComplete((ids, failure) ->
            edt(() -> {
              turn.polling = false;
              if (activeTurn != turn) return;
              showReceipts(turn, ids, failure);
            }));
  }

  private CompletableFuture<List<String>> scanReceipts(Turn turn) {
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            return turn.receipts == null ? List.of() : turn.receipts.poll();
          } catch (IOException failure) {
            throw new CompletionException(failure);
          }
        },
        receiptWorker);
  }

  private void showReceipts(Turn turn, List<String> ids, Throwable failure) {
    if (failure != null) {
      turn.observationFailed = true;
      receiptRetry = turn;
      showProblem(
          receiptProblem,
          "Studio couldn't check for new receipts. Check the world before applying again.",
          rootCause(failure).toString(),
          "Retry",
          "agent.check-receipts",
          () -> run("agent.check-receipts"));
    } else {
      if (receiptRetry == turn) {
        receiptRetry = null;
        clearProblem(receiptProblem);
      }
      turn.observationFailed = false;
      for (var id : ids) {
        var note =
            "A new receipt appeared during the agent turn. The receipt does not prove what"
                + " changed in the world. Check the world before applying again.";
        receiptText.setText(note);
        receiptNotice.setVisible(true);
        receiptDetails.removeAll();
        receiptDetails.add(ProblemDetails.disclosure("agentReceiptDetails", "Receipt " + id));
        receiptDetails.setVisible(true);
        append("\n" + note + "\nReceipt " + id + "\n");
        render(() -> actions.status("A new receipt appeared during the agent turn."));
      }
    }
    presentationChanged();
  }

  private void retryReceiptScan(Turn turn) {
    if (disposed || turn.polling) return;
    turn.polling = true;
    scanReceipts(turn)
        .whenComplete((ids, failure) ->
            edt(() -> {
              turn.polling = false;
              if (!disposed) showReceipts(turn, ids, failure);
            }));
  }

  private void finishTurn(Turn turn) {
    if (activeTurn != turn || turn.finishing) return;
    turn.finishing = true;
    working = saving = cancelling = false;
    // The last parts of a reply may still be waiting their turn to be laid out.
    thread.settle();
    receiptTimer.stop();
    cancelPermissions();
    refresh();
    scanReceipts(turn)
        .whenComplete((ids, failure) ->
            edt(() -> {
              if (activeTurn != turn) return;
              showReceipts(turn, ids, failure);
              var finished =
                  turn.checkpoint == null
                      ? CompletableFuture.completedFuture("")
                      : proposals.finishAgentTurn(turn.checkpoint, this::ownsReviewFocus);
              finished.whenComplete((message, problem) ->
                  edt(() -> {
                    if (activeTurn != turn) return;
                    activeTurn = null;
                    if (problem != null) {
                      showProblem(
                          agentProblem,
                          "The agent finished, but Studio couldn't open its changes for review.",
                          rootCause(problem).toString(),
                          "Review changes",
                          "proposal.review",
                          () -> actions.run("proposal.review"));
                    } else if (!message.isEmpty()) append("\n" + message + "\n");
                    sendNextReview();
                    refresh();
                  }));
            }));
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

  private void stopTurn() {
    try {
      client.cancel(session);
    } catch (RuntimeException failure) {
      showProblem(
          agentProblem,
          "Studio couldn't ask the agent to stop the turn.",
          failure.toString(),
          "Stop agent",
          "agent.stop",
          () -> actions.run("agent.stop"));
      refresh();
      return;
    }
    cancelling = true;
    cancelPermissions();
    refresh();
  }

  private CompletableFuture<PermissionDecision> requestPermission(PermissionRequest request) {
    var answer = new CompletableFuture<PermissionDecision>();
    SwingUtilities.invokeLater(() -> {
      if (disposed
          || !working
          || cancelling
          || session == null
          || !session.id().equals(request.sessionId())) {
        answer.complete(PermissionDecision.cancel());
        return;
      }
      if (request.sameIds()) {
        // Nothing is offered and nothing can be allowed. The row says what Studio did.
        var row = thread.callFor(request.tool());
        row.outcome = "Refused by Studio";
        row.refusal.setText(SAME_IDS);
        row.refusal.setVisible(true);
        row.status();
        append("\nPermission · " + toolName(request.tool()) + "\n" + SAME_IDS + "\n");
        textRole = "";
        answer.complete(PermissionDecision.cancel());
        presentationChanged();
        return;
      }
      waiting.add(new PendingPermission(request, answer));
      if (waiting.size() != 1) return;
      var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
      showPermission();
      refresh();
      if (focus == null || SwingUtilities.isDescendingFrom(focus, this)) focusPermission();
    });
    return answer;
  }

  private void showPermission() {
    render(this::renderPermission);
  }

  void focusPermission() {
    if (waiting.isEmpty()) return;
    setTranscriptMode(false);
    var request = waiting.getFirst();
    SwingUtilities.invokeLater(() -> {
      if (!isShowing() || waiting.isEmpty() || waiting.getFirst() != request) return;
      permissions.scrollRectToVisible(new Rectangle(permissions.getSize()));
      permissions.requestFocusInWindow();
    });
  }

  private void setTranscriptMode(boolean log) {
    logItem.setSelected(log);
    var view = log ? transcript : thread;
    if (view.isVisible()) return;
    ((java.awt.CardLayout) threadView.getLayout()).show(threadView, log ? "log" : "thread");
    threadView.scrollRectToVisible(new Rectangle(0, 0, 1, 1));
  }

  private void renderPermission() {
    permissions.removeAll();
    releaseAnsweredPermission();
    buttons.remove("agent.allow");
    buttons.remove("agent.reject");
    if (waiting.isEmpty()) {
      pinned = null;
      permissions.setVisible(false);
    } else installPermissionCard(waiting.getFirst());
    permissions.revalidate();
    permissions.repaint();
  }

  private void releaseAnsweredPermission() {
    if (pendingRow != null) {
      pendingRow.decision.removeAll();
      if (waiting.isEmpty() || waiting.getFirst() != carded) {
        // Answered. The row catches up with what the agent sent while the request was open.
        pendingRow.release();
        pendingRow.status();
        pendingRow.refreshDetails();
        pendingRow.revalidate();
        pendingRow = null;
        carded = null;
        unseen = false;
        allowHeld = false;
        holdTicket++;
      }
    }
  }

  private void installPermissionCard(PendingPermission pending) {
    var request = pending.request();
    holdPermissionRow(pending, request);
    var call = pendingRow;
    // The card describes the agent's account of the call. It does not verify what the agent runs.
    var asked = AgentToolText.asked(call.fields, site, request.network());
    int gap = StudioTheme.px("space-6");
    int inset = StudioTheme.px("space-8");
    var parts = new ArrayList<Component>();
    var heading = Ui.title("Permission requested · " + asked.kind().card());
    heading.setName("agentPermissionTitle");
    parts.add(heading);
    addPermissionChangeNotice(parts, pending);
    boolean runs = asked.kind() == AgentToolText.Kind.TERMINAL;
    var exact = exactText(asked);
    addPermissionSubject(parts, asked, runs, exact);
    addPermissionWrites(parts, asked, runs);
    addPermissionContext(parts, request, asked);
    var choices = permissionChoices(pending, request);
    var after = permissionChoiceDetails(request, choices.labels());
    var card =
        new PinnedFoot(
            Ui.column(gap, parts.toArray(Component[]::new)),
            choices.row(),
            after.isEmpty() ? null : Ui.column(gap, after.toArray(Component[]::new)),
            gap,
            inset,
            "warning-bg");
    pinned = card;
    permissions
        .getAccessibleContext()
        .setAccessibleDescription(exact.isEmpty() ? asked.unsaid() : asked.says() + " " + exact);
    permissions.add(card, BorderLayout.CENTER);
    permissions.setVisible(true);
    call.decision.add(permissions);
    call.status();
    call.revalidate();
    var root = SwingUtilities.getRootPane(this);
    if (root != null) root.setDefaultButton(null);
    call.refreshDetails();
  }

  private void holdPermissionRow(PendingPermission pending, PermissionRequest request) {
    if (pending != carded) {
      // The request's own account of the call is merged into the row once, and the row is then
      // held as it is: the card is drawn from it, and what the agent sends afterwards changes
      // neither until the builder asks to see it.
      pendingRow = thread.callFor(request.tool());
      pendingRow.hold();
      carded = pending;
      // A request new to the card cannot be allowed before it has been on the screen long
      // enough to read: the first one, and one that takes the place of another just answered,
      // where a press meant for the one before would otherwise land.
      changedShown = false;
      holdAllow();
    }
  }

  private void addPermissionChangeNotice(List<Component> parts, PendingPermission pending) {
    if (unseen) {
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
      show.addActionListener(event -> {
        if (!waiting.isEmpty() && waiting.getFirst() == pending) showChangedRequest();
      });
      parts.add(Ui.row(0, show));
    } else if (allowHeld && changedShown) {
      var read = note("This is the changed request. Read it before you allow it.", "text-primary");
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

  private void addPermissionWrites(List<Component> parts, AgentToolText.Asked asked, boolean runs) {
    if (!asked.changes().isEmpty()) {
      if (runs) {
        // A command that also writes files: every one of them is named here, by Studio.
        var also =
            note(
                asked.files().size() == 1
                    ? "The agent says it will also write 1 file:"
                    : "The agent says it will also write " + asked.files().size() + " files:",
                "text-primary");
        also.setName("agentPermissionAlso");
        parts.add(also);
        var files =
            new CodeScroll("agentPermissionFiles", "Files the agent says it will write", 21);
        files.setText(fileLines(asked.files()));
        parts.add(files);
      }
      // Each write is under its own file, whatever the request is headed with.
      var content =
          thread.writes("agentPermissionContent", "Lines the agent says it will write", 8, 5);
      var written = asked.changes();
      // The lines are compared off the event thread. Until they are here each block shows where
      // the new text starts and ends, and the request can be answered all the while.
      Runnable[] fill = new Runnable[1];
      fill[0] =
          () -> {
            boolean first = content.isEmpty();
            if (!first && !content.isDisplayable() && content.getParent() == null) return;
            content.set(written, fill[0]);
            if (!first) {
              permissions.revalidate();
              changed.run();
            }
          };
      fill[0].run();
      parts.add(content);
    }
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

  private record PermissionChoices(WrapRow row, String labels) {}

  private PermissionChoices permissionChoices(
      PendingPermission pending, PermissionRequest request) {
    // Each choice is named by Studio for what its kind does. The agent's own label for it is
    // never on the button, and is under the choices for whoever wants to read it.
    boolean mayAllow = !unseen && !allowHeld;
    var choices = new ArrayList<JButton>();
    var labels = new StringBuilder();
    boolean denies = false;
    Optional<String> allowOnce = option(request, "agent.allow");
    Optional<String> rejectOnce = option(request, "agent.reject");
    var ordered = orderedPermissionOptions(request, rejectOnce, allowOnce);
    for (var offered : ordered) {
      boolean deny = offered.kind().startsWith("reject");
      denies |= deny;
      var choice = permissionOptionButton(pending, offered, choices.size(), rejectOnce, allowOnce);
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
      deny.addActionListener(e -> {
        if (!waiting.isEmpty() && waiting.getFirst() == pending) deny(pending);
      });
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
      PendingPermission pending,
      PermissionOption offered,
      int position,
      Optional<String> rejectOnce,
      Optional<String> allowOnce) {
    if (rejectOnce.isPresent() && offered.id().equals(rejectOnce.get()))
      return button("agent.reject", choiceName("reject_once"), "agentReject");
    if (allowOnce.isPresent() && offered.id().equals(allowOnce.get()))
      return button("agent.allow", choiceName("allow_once"), "agentAllow");
    var choice = Buttons.secondary(choiceName(offered.kind()), Buttons.Height.COMPACT);
    choice.setName("agentChoice:" + position);
    choice.setDefaultCapable(false);
    choice.addActionListener(e -> {
      if (!waiting.isEmpty() && waiting.getFirst() == pending) answer(pending, offered.id());
    });
    return choice;
  }

  private static List<PermissionOption> orderedPermissionOptions(
      PermissionRequest request, Optional<String> rejectOnce, Optional<String> allowOnce) {
    // Deny first, then allow, then the others in the order they came.
    var ordered = new ArrayList<PermissionOption>();
    for (var first : List.of(rejectOnce, allowOnce))
      first.ifPresent(id ->
          ordered.add(
              request.options().stream()
                  .filter(item -> item.id().equals(id))
                  .findFirst()
                  .orElseThrow()));
    for (var offered : request.options()) if (!ordered.contains(offered)) ordered.add(offered);
    return ordered;
  }

  private List<Component> permissionChoiceDetails(PermissionRequest request, String labels) {
    var after = new ArrayList<Component>();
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
                permissions.revalidate();
                if (pendingRow != null) pendingRow.revalidate();
              });
      after.add(disclosure);
    }
    return after;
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

  /// Holds back every choice that allows for [#READ_MILLIS] from now, for a request that has just
  /// been drawn.
  private void holdAllow() {
    allowHeld = true;
    long ticket = ++holdTicket;
    later.accept(
        READ_MILLIS,
        () -> {
          if (ticket != holdTicket || !allowHeld) return;
          allowHeld = false;
          showPermission();
          refresh();
        });
  }

  /// Draws the request again as the agent changed it. It can be allowed once it has been on the
  /// screen for [#READ_MILLIS], so a change made as the builder reaches for a choice is never the
  /// thing allowed.
  private void showChangedRequest() {
    if (pendingRow == null || !unseen) return;
    pendingRow.release();
    pendingRow.hold();
    unseen = false;
    changedShown = true;
    holdAllow();
    showPermission();
    refresh();
  }

  /// Replaces what waits out [#READ_MILLIS], for a test that decides when the time has passed.
  void laterWith(java.util.function.BiConsumer<Integer, Runnable> later) {
    this.later = later;
  }

  /// Studio's name for a choice, by the kind the protocol gives it. A kind Studio does not know is
  /// named as that, and never by the label the agent gave it.
  static String choiceName(String kind) {
    return switch (kind) {
      case "allow_once" -> "Allow once";
      case "allow_always" -> "Always allow";
      case "reject_once" -> "Deny once";
      case "reject_always" -> "Always deny";
      default -> "Choice of unknown kind";
    };
  }

  private static Optional<String> option(PermissionRequest request, String action) {
    var kind = action.equals("agent.allow") ? "allow_once" : "reject_once";
    return request.options().stream()
        .filter(item -> item.kind().equals(kind))
        .map(PermissionOption::id)
        .findFirst();
  }

  private void decide(String action) {
    var pending = waiting.getFirst();
    answer(pending, option(pending.request(), action).orElseThrow());
  }

  /// Turns a request down when the agent offered no choice that does.
  private void deny(PendingPermission pending) {
    waiting.removeFirst();
    recordedPermission(pending.request(), PermissionDecision.cancel(), "Denied");
    pending.answer().complete(PermissionDecision.cancel());
    showPermission();
    refresh();
  }

  private void answer(PendingPermission pending, String id) {
    boolean deny =
        pending.request().options().stream()
            .anyMatch(item -> item.id().equals(id) && item.kind().startsWith("reject"));
    // What is allowed is what is on the card, and has been for long enough to read.
    if (!deny && (unseen || allowHeld)) return;
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean focused = focus != null && SwingUtilities.isDescendingFrom(focus, permissions);
    waiting.removeFirst();
    var decision = PermissionDecision.select(id);
    recordedPermission(pending.request(), decision);
    pending.answer().complete(decision);
    showPermission();
    refresh();
    if (focused) focusPermission();
  }

  private void cancelPermissions() {
    for (var pending : waiting) {
      recordedPermission(pending.request(), PermissionDecision.cancel());
      pending.answer().complete(PermissionDecision.cancel());
    }
    waiting.clear();
    showPermission();
  }

  private void recordedPermission(PermissionRequest request, PermissionDecision decision) {
    recordedPermission(request, decision, "Cancelled");
  }

  /// @param unanswered what the row says when no choice of the agent's was taken
  private void recordedPermission(
      PermissionRequest request, PermissionDecision decision, String unanswered) {
    var label =
        decision
            .optionId()
            .flatMap(
                id -> request.options().stream().filter(item -> item.id().equals(id)).findFirst())
            .map(item ->
                switch (item.kind()) {
                  case "allow_once" -> "Allowed once";
                  case "reject_once" -> "Rejected once";
                  case "allow_always" -> "Always allowed";
                  case "reject_always" -> "Always denied";
                  // The outcome is Studio's word too, never the agent's label.
                  default -> "Answered";
                })
            .orElse(unanswered);
    var row = thread.callFor(request.tool());
    row.outcome = label;
    row.status();
    append(
        "\nPermission · "
            + toolName(request.tool())
            + "\n"
            + request.tool().command().orElse(request.tool().title()).code()
            + "\n"
            + label
            + "\n");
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
    updatePermissionForTool(updated);
    turnActivity = "Using a tool";
    if (working && waiting.isEmpty() && !cancelling) activity.setText(turnActivity);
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

  private void updatePermissionForTool(AgentThread.CallRow updated) {
    // An open request is not redrawn under the builder's hand. It says the agent changed it,
    // and nothing can be allowed until the change has been shown and read.
    if (updated != null
        && updated == pendingRow
        && !waiting.isEmpty()
        && !unseen
        && updated.changedWhileHeld()) {
      var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
      boolean focused = focus != null && SwingUtilities.isDescendingFrom(focus, permissions);
      unseen = true;
      allowHeld = false;
      holdTicket++;
      showPermission();
      refresh();
      if (focused) focusPermission();
    }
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

  private void sendFailed(long epoch, String message, Origin origin, String step, Throwable error) {
    showProblem(
        agentProblem,
        step == null
            ? "Studio couldn't send your message to the agent."
            : "Studio couldn't " + step + ", so it didn't send your message.",
        rootCause(error).toString(),
        "Retry",
        "agent.send",
        () -> {
          if (disposed
              || epoch != generation
              || session == null
              || saving
              || working
              || activeTurn != null) return;
          if (origin == Origin.REVIEW) send(message, origin);
          else if (!composer.getText().isBlank()) send();
        });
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
    unsubscribe.run();
    unsubscribe = () -> {};
    cancelPermissions();
    receiptTimer.stop();
    if (!reviewMessages.isEmpty()) {
      reviewMessages.clear();
      append(
          "\nThe agent stopped before the queued comments were sent. They are still in the annotations file.\n");
    }
    if (client != null) client.close();
    client = null;
    session = null;
    clearProblem(agentProblem);
    retryMessage = null;
    retryOrigin = null;
    sendNotice.setText("");
    starting = saving = working = cancelling = false;
    stateText.setText("");
    refresh();
  }

  private void refresh() {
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
    cancel.setVisible(working || cancelling);
    refreshComposerEditability();
    if (working && waiting.isEmpty() && wasComposing) cancel.requestFocusInWindow();
    else if (!working && wasCancelling && session != null) composer.requestFocusInWindow();
    changed.run();
  }

  private void refreshComposerControls() {
    busyBar.setVisible(working);
    activity.setText(
        !waiting.isEmpty()
            ? "Waiting for your permission."
            : cancelling ? "Stopping the turn…" : turnActivity);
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
    buttons.get("agent.send").setText(saving ? "Preparing…" : "Send message");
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
    composer.setEditable(!demo && !saving && !working && !disposed);
    composer.setEnabled(!working);
    composer
        .getAccessibleContext()
        .setAccessibleDescription(
            working ? "Waiting for the current turn" : "Message to the agent");
    composer.setToolTipText(
        working
            ? waiting.isEmpty()
                ? "Wait for the turn to finish or stop it before sending another message."
                : "Answer the permission request or stop the turn before sending another message."
            : null);
  }

  private void clearComposer(String sent) {
    SwingUtilities.invokeLater(() -> {
      if (!disposed && composer.getText().equals(sent)) render(() -> composer.setText(""));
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

  private void presentationChanged() {
    render(() -> {
      updateTranscriptState();
      changed.run();
    });
  }

  private void updateTranscriptState() {
    boolean connected = session != null;
    boolean empty = !demo && !connected;
    refreshSendRetry(connected);
    transcriptCards.show(transcriptContent, empty ? "empty" : "messages");
    state.setVisible(starting || saving);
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
    boolean sendFailed = retryMessage != null && connected;
    sendNotice.setVisible(sendFailed);
    retrySend.setVisible(sendFailed);
    sendProblem.setVisible(sendFailed);
    retrySend.setEnabled(
        sendFailed
            && !saving
            && !working
            && activeTurn == null
            && (retryOrigin == Origin.REVIEW || !composer.getText().isBlank()));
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

  private void render(Runnable update) {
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

  private static JTextArea note(String text, String color) {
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
    receiptWorker.shutdownNow();
    thread.close();
    discoveryText.close();
    locationText.close();
    stateText.close();
    transcriptText.close();
    receiptText.close();
    changed = () -> {};
  }
}
