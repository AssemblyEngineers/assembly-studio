package org.assemblyengine.studio.workspace.agent;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.HeadlessException;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.text.DefaultCaret;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.RowMenuPlacement;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigUpdate;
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
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.diagnostics.TraceOnly;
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
import org.assemblyengine.studio.workspace.agent.AgentPermissionCards.Choice;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.review.AgentReview;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Presents the workspace's agent connection, conversation and commands on the EDT.
public final class AgentPanel extends ToolWindow implements AutoCloseable, AgentHandoff {
  private static final Logger LOG = LoggerFactory.getLogger(AgentPanel.class);

  @FunctionalInterface
  public interface SaveTabs {
    void save(Runnable ready, Consumer<String> refused);
  }

  @FunctionalInterface
  interface Connect {
    CompletableFuture<AgentClient> start(
        AgentDiscovery.Found agent, AgentPolicy policy, AgentClient.PermissionHandler permissions);
  }

  private final ActionContext actions;
  private final Runnable unsubscribeAvailability;
  private final Path site;
  private @Nullable WorldFormat world;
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
  private final JTextArea location = note("", "text-secondary");
  private final JTextArea state = note("Not connected", "text-secondary");
  private final JTextArea transcript = style(new Log(), "text-primary");
  static final String COPY_MESSAGE = "agent.copy-message";
  static final String COPY_COMMAND = "agent.copy-command";

  private final AgentThread thread =
      new AgentThread(this::displayFailure, this::site, () -> this.changed.run());
  // What a screen reader is told a running turn is doing, between the turn's other events.
  private String turnActivity = "Waiting for the agent";

  /// What heads words the agent sent marked as the builder's.
  static final String AS_YOURS = "Sent by the agent as your message";

  /// Said when the agent can't start because its commands can't run in a sandbox.
  static final String NO_SANDBOX =
      "The agent didn’t start, because its commands can’t run in a sandbox on this computer, and"
          + " Studio doesn’t run the agent without one. On Linux, install bubblewrap and socat,"
          + " then connect again. On macOS the sandbox is part of the system: the details say what"
          + " stopped it.";

  /// Said under a request whose only way to allow is for good. Studio never grants that, since it
  /// would write a rule into the site for every later session.
  static final String ENGINE_SHUT =
      "The engine’s folder also holds your home folder or Studio’s settings, so the agent’s"
          + " commands can’t read it. The agent asks before each engine command, and the command"
          + " may fail.";

  static final String SERVERS_CHANGED =
      "Studio knows a servers file this agent was not told to stay out of. Stop the agent and"
          + " connect it again before you send another message.";

  /// The line between an earlier session's rows and a new session's.
  static final String NEW_CONVERSATION = "New conversation. The agent has not seen anything above.";

  /// Says a sample's steps are scripted.
  static final String RECORDED_STEPS = "Simulated: nothing in this sample was edited.";

  /// Said wherever a conversation would be expected back: Studio holds a conversation only in the
  /// open window, and the agent's session ends with its process.
  static final String NOT_KEPT = AgentHeader.NOT_KEPT;

  private @Nullable AnnotationsPanel annotations;
  private final CardLayout transcriptCards = new CardLayout();
  private final JPanel transcriptContent = new StudioPanel(transcriptCards);
  private final JLabel emptyTitle = Ui.heading("No agent connected");
  private final JLabel emptyMessage = Ui.small("", "text-secondary");
  private final JButton emptyAgent = Buttons.secondary("Set up agent", Buttons.Height.COMPACT);
  private final JButton emptySetup = Buttons.quiet("Set up agent…", Buttons.Height.COMPACT);
  private final JPanel connectionDetails;
  // What is said above the dock when a message could not be sent, and the dock itself.
  private final JPanel composeProblems;
  private final AgentDock dock;
  private final JPanel messageActions;
  private final CardLayout sendOrStop = new CardLayout();
  private final JPanel sendOrStopCards = new StudioPanel(sendOrStop);
  private final AgentHeader header;
  private final AgentDraft draft;
  private ThreadScroll scroll;
  // What review said is outstanding, in its words, for the turn summary in the thread.
  private String reviewNotice = "";
  private String missingReason = "";
  private final JTextArea receiptNotice = note("", "warning-text");
  private final JPanel receiptDetails = new StudioPanel(new BorderLayout());
  private final JPanel receiptProblem = new StudioPanel(new BorderLayout());
  private final JPanel agentProblem = new StudioPanel(new BorderLayout());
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
          "Studio couldn’t show the agent’s messages. The session is still open.", "warning-text");
  private final JPanel displayRecovery = Ui.row(StudioTheme.px("space-6"), displayNotice);
  private final TranscriptCards threadView = new TranscriptCards();
  private final AgentText locationText =
      new AgentText(location, this::displayFailure, this::presentationChanged);
  private final AgentText stateText =
      new AgentText(state, this::displayFailure, this::presentationChanged);
  private final AgentText transcriptText =
      new AgentText(transcript, this::displayFailure, this::presentationChanged);
  private final AgentText receiptText =
      new AgentText(receiptNotice, this::displayFailure, this::presentationChanged);
  private final JTextArea composer;
  // What the builder allowed for good in this session, which the gate honors.
  private final AgentGrants grants = new AgentGrants();
  private final AgentOptions agentOptions =
      new AgentOptions(
          this::preferences, this::optionsChanged, this::optionProblem, this::optionOverridden);
  private final AgentOptionChips optionChips = new AgentOptionChips(agentOptions);
  private final AgentPermissionCards permissionCards;
  private final Map<String, JButton> buttons = new LinkedHashMap<>();
  private AgentDiscovery.@Nullable Found found;
  private @Nullable StudioPreferences preferences;
  private long discoveryGeneration;
  private boolean discovering = true;
  private @Nullable AgentClient client;
  private CompletableFuture<Void> writers = CompletableFuture.completedFuture(null);
  private Runnable unsubscribe = () -> {};
  private Runnable changed = () -> {};
  private final @Nullable AgentReview proposals;
  private boolean starting;
  // The newest options the agent sent while its session was being opened, or null.
  private @Nullable ConfigUpdate opening;
  private boolean disposed;
  private boolean refreshQueued;
  private long generation;
  private String textRole = "";

  AgentPanel(boolean demo, ActionContext actions) {
    this(demo, actions, () -> AgentDiscovery.system().find("", Path.of(".")));
  }

  public AgentPanel(
      boolean demo,
      ActionContext actions,
      @Nullable StudioPreferences preferences,
      Path site,
      @Nullable WorldFormat world,
      SaveTabs saveTabs,
      Supplier<String> context,
      Supplier<Optional<Path>> engine,
      AgentReview proposals) {
    this(
        demo,
        actions,
        () -> AgentDiscovery.system().find(preferences, site),
        site,
        saveTabs,
        context,
        AgentClient::start,
        proposals);
    this.world = world;
    if (world != null) {
      draft.world(world);
      header.showWorld(world.world(), world.assembly());
    }
    engine(engine);
    // Without preferences Studio can't say where the servers files are, so no session starts.
    secrets(() -> AgentPolicy.secrets(Objects.requireNonNull(preferences)));
    this.preferences = preferences;
    proposals.handoffForReview(this::captureReviewConversation);
    proposals.agentOutcomes(this::changesDecided);
    proposals.agentReviewNotice(this::reviewPending);
  }

  /// What review has outstanding, in its own words. The turn's summary carries it, so there is one
  /// route into review and one account of what is undecided.
  private void reviewPending(String notice) {
    if (disposed) return;
    reviewNotice = notice;
    summarizeTurn();
  }

  private void summarizeTurn() {
    thread.summarize(
        reviewNotice,
        reviewRouteBlocked(),
        demo ? RECORDED_STEPS : "",
        () -> actions.run(ProposalController.REVIEW));
  }

  private @Nullable String reviewRouteBlocked() {
    return demo
        ? "The recorded sample has no review."
        : Availability.of(actions, ProposalController.REVIEW).reason();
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

  AgentPanel(boolean demo, ActionContext actions, Supplier<AgentDiscovery.Result> discovery) {
    this(
        demo,
        actions,
        discovery,
        Path.of("."),
        (ready, cancelled) -> ready.run(),
        () -> "Site details\n{}",
        AgentClient::start);
  }

  AgentPanel(
      boolean demo,
      ActionContext actions,
      Supplier<AgentDiscovery.Result> discover,
      Path site,
      SaveTabs saveTabs,
      Supplier<String> context,
      Connect connect) {
    this(demo, actions, discover, site, saveTabs, context, connect, null);
  }

  private AgentPanel(
      boolean demo,
      ActionContext actions,
      Supplier<AgentDiscovery.Result> discover,
      Path site,
      SaveTabs saveTabs,
      Supplier<String> context,
      Connect connect,
      @Nullable AgentReview proposals) {
    super("agent", "Agent", "agent");
    this.actions = actions;
    this.site = site;
    this.connect = connect;
    this.proposals = proposals;
    agentOptions.holdWhile(this::restoreReason);
    turns =
        new AgentTurnLifecycle(
            site, saveTabs, context, proposals, this::ownsReviewFocus, this::showTurnEvent);
    this.demo = demo;
    var siteName = site.toAbsolutePath().normalize().getFileName();
    header =
        new AgentHeader(
            demo ? "Pavilion sample" : siteName == null ? "This site" : siteName.toString(),
            this::displayFailure,
            this::presentationChanged,
            id -> availability(id).reason(),
            actions::run,
            this::setTranscriptMode);
    draft =
        new AgentDraft(
            site,
            () -> annotations == null ? List.of() : annotations.notes(),
            context,
            this::scheduleRefresh);
    composer = draft.field();
    thread.onRowMenu(this::showRowMenu);
    configureConnectionLabels();
    var gap = StudioTheme.px("space-6");
    configureComposerAndReceiptNotice();
    permissionCards = new AgentPermissionCards(this, thread, actions, site, grants);
    var send = button("agent.send", "Send", "agentSend");
    // Attach is an icon like Send, and keeps the keyboard: its action has a keyboard path of its
    // own, but a button that Tab skips would be one more thing to learn.
    var attach = Buttons.quiet(Icons.get("attach"), "Attach annotation", Buttons.Height.COMPACT);
    attach.setFocusable(true);
    attach.setName("agentAttach");
    attach.setActionCommand("agent.attach-annotation");
    attach.addActionListener(event -> {
      if (availability("agent.attach-annotation") instanceof Availability.Ready)
        pickAttachment(attach);
    });
    buttons.put("agent.attach-annotation", attach);
    var cancel = button("agent.cancel", "Stop turn", "agentCancel");
    buttons.put("agent.new-conversation", header.newConversation());
    connectionDetails = createConnectionDetails(gap);
    configureConnectionNotices();
    sendProblem = createSendProblem(gap);
    reviewSendProblem = createReviewSendProblem(gap);
    configureTranscript(gap);
    draft.sendWith(() -> actions.run("agent.send"));
    sendOrStopCards.setOpaque(false);
    sendOrStopCards.add(send, "send");
    sendOrStopCards.add(cancel, "stop");
    // The dock's footer: Attach, the model controls, and Send or Stop at the far end. The chips
    // give way first when the pane is narrow: they take a line of their own, then fold, as the
    // fold below describes.
    messageActions =
        new StudioPanel(new AgentDockFooter(attach, optionChips, sendOrStopCards, gap));
    messageActions.setOpaque(false);
    messageActions.setName("agentDockFooter");
    messageActions.add(attach);
    messageActions.add(optionChips);
    messageActions.add(sendOrStopCards);
    // The chips fold to one button in a narrow pane, which only the pane's own width says.
    addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent event) {
            optionChips.paneWidth(UIScale.unscale(getWidth()));
          }
        });
    // The dock is anchored to the foot of the pane. What appears above it takes room from the
    // conversation, so the controls the builder is about to press do not move.
    var composerStack =
        Ui.stack(gap, draft.view(), draft.box(), optionChips.problemLine(), messageActions);
    dock = new AgentDock(permissionCards.dockRequest(), composerStack, composer);
    composeProblems = Ui.stack(gap, sendProblem, reviewSendProblem);
    mountAgentContent(gap);
    startPresentation(discover);
    refresh();
    unsubscribeAvailability = actions.onAvailabilityChanged(this::refreshConnectionActions);
  }

  private void configureConnectionLabels() {
    location.setName("agentLocation");
    state.setName("agentState");
    transcript.setName("agentTranscript");
    // Updating the hidden log must not scroll the conversation that shares this viewport.
    ((DefaultCaret) transcript.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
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

  private JPanel createConnectionDetails(int gap) {
    var showLog = Buttons.secondary("Show transcript", Buttons.Height.COMPACT);
    showLog.setName("agentShowTranscript");
    showLog.addActionListener(e -> setTranscriptMode(true));
    displayRecovery.add(showLog);
    // What is hidden takes no gap, so a connected pane has the header's row and nothing above the
    // conversation.
    return Ui.stack(gap, header, location, state, displayRecovery, receiptNotice);
  }

  private void configureConnectionNotices() {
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
    scroll = new ThreadScroll(threadView);
    transcriptContent.add(scroll, "messages");
  }

  private void mountAgentContent(int gap) {
    var content = new StudioPanel(new BorderLayout(0, gap));
    content.setOpaque(false);
    content.add(connectionDetails, BorderLayout.NORTH);
    content.add(transcriptContent, BorderLayout.CENTER);
    content.add(composeProblems, BorderLayout.SOUTH);
    body().add(PaneContent.fill(content), BorderLayout.CENTER);
    // The dock keeps its own inset from the pane's edges, so it sits outside the pane's padding.
    body().add(dock, BorderLayout.SOUTH);
  }

  private void startPresentation(Supplier<AgentDiscovery.Result> discover) {
    if (demo) {
      locationText.setText("Simulated steps. Studio runs no commands and changes no files.");
      stateText.setText("Finished (recorded)");
      composer.setEditable(false);
      AgentRecording.replay(
          this::user, this::attachment, this::update, permissionCards::recordReplay);
      summarizeTurn();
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
                  locationText.setText("Found at " + agent.executable());
                  location.setToolTipText(String.join(" ", agent.command()));
                }
                case AgentDiscovery.Missing missing -> {
                  found = null;
                  missingReason = missing.reason();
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
              missingReason = "Studio couldn’t check for an agent.";
              showProblem(
                  agentProblem,
                  "Studio couldn’t check for an agent.",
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
              .collect(Collectors.joining(" "));
    agentSetup(new JTextField(saved), this::connectConfiguredAgent).showModal(this, "Set up agent");
  }

  void connectConfiguredAgent(AgentDiscovery.Found agent) {
    found = agent;
    locationText.setText("Found at " + agent.executable());
    location.setToolTipText(String.join(" ", agent.command()));
    // The workspace may have found an unfinished restore while the command was being checked.
    refresh();
    actions.run("agent.start");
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
    var feedback = Objects.requireNonNull(form.hintAt(0, 0));
    feedback.setName("agentCommandFeedback");
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading(
                world == null
                    ? "Choose the agent command for this site."
                    : "Choose the agent command for this world.")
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
            var checked = findAndRemember(text, cancelled);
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
                if (missing.cause() == AgentDiscovery.Cause.NOT_SAVED)
                  connectButton.setText("Retry");
                scaffold.fit();
              }
            });
          });
    });
  }

  /// Looks the command up, then remembers it for this site if it was found and the setup is still
  /// open. A lookup that fails saved nothing, so only a failure to remember says the save failed.
  private AgentDiscovery.Result findAndRemember(String command, AtomicBoolean cancelled) {
    AgentDiscovery.Result result;
    try {
      result = AgentDiscovery.system().find(command, site);
    } catch (RuntimeException failure) {
      return new AgentDiscovery.Missing(
          "Studio couldn’t check the agent command.", "", failure.toString());
    }
    if (!(result instanceof AgentDiscovery.Found) || preferences == null || cancelled.get())
      return result;
    try {
      preferences.setAgentCommand(command);
      return result;
    } catch (IOException | RuntimeException failure) {
      return new AgentDiscovery.Missing(
          "Studio couldn’t save the agent command.",
          "",
          failure.toString(),
          AgentDiscovery.Cause.NOT_SAVED);
    }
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
          case "agent.send" ->
              Buttons.primary(
                  Icons.get("send", StudioTheme.px("icon-md"), "on-accent"),
                  label,
                  Buttons.Height.COMPACT);
          case "agent.stop", "agent.configure" -> Buttons.quiet(label, Buttons.Height.COMPACT);
          default -> Buttons.secondary(label, Buttons.Height.COMPACT);
        };
    button.setName(name);
    button.setActionCommand(id);
    button.setDefaultCapable(false);
    button.addActionListener(event -> actions.run(id));
    buttons.put(id, button);
    return button;
  }

  public void annotations(AnnotationsPanel notes) {
    annotations = notes;
    // The draft compares attached notes when the panel reports a change, so a note without a
    // file needs no timer.
    draft.watchNotes(notes::onNotesChanged);
  }

  /// Attaches the selected note, or offers the notes to choose from. The selection is read when the
  /// builder acts and never afterward, so a later selection cannot change what is attached.
  private void attachAnnotation() {
    // The action is only offered while the window's notes hold one that isn't attached.
    var notes = Objects.requireNonNull(annotations);
    var selected = notes.selectedNote();
    if (selected != null && !draft.isAttached(selected)) {
      attach(selected);
      return;
    }
    pickAttachment(Objects.requireNonNull(buttons.get("agent.attach-annotation")));
  }

  private void pickAttachment(JButton invoker) {
    draft.attachMenu(
        invoker, annotations == null ? null : annotations.selectedNote(), this::attach);
  }

  private void attach(Annotation note) {
    draft.attach(note);
    refresh();
  }

  public boolean turnRunning() {
    return turns.running();
  }

  public boolean needsPermission() {
    return waitingPermissions() > 0;
  }

  /// How many requests wait for an answer, the open one and those behind it.
  int waitingPermissions() {
    return permissionCards.size();
  }

  public void onChange(Runnable listener) {
    requireEdt();
    changed = listener;
  }

  public @Nullable String unavailableReason(String id) {
    if (disposed) return world == null ? "This site is closed." : "This world is closed.";
    // These two only show words, so a recorded session has them too.
    if (id.equals("agent.about-turns") || id.equals("agent.show-sent")) return null;
    // Copying only reads the transcript, so a recorded session has these too.
    if (id.equals(COPY_MESSAGE)) return thread.copyMessageReason();
    if (id.equals(COPY_COMMAND)) return thread.copyCommandReason();
    if (demo) return "The recorded agent session is read-only.";
    return switch (id) {
      case "agent.start", "agent.configure" ->
          discovering
              ? "Looking for an agent."
              : starting || client != null
                  ? "Stop the current agent first."
                  : id.equals("agent.start") && found == null ? "Set up an agent first." : null;
      case "agent.stop" -> starting || client != null ? null : "No session is open.";
      case "agent.new-conversation" ->
          turns.session() == null
              ? "Connect an agent first."
              : turns.busy() ? "Wait for this turn to finish, or stop it first." : null;
      case "agent.attach-annotation", "agent.remove-annotation" ->
          turns.session() == null
              ? "Connect an agent first."
              : turns.saving()
                  ? "Wait for the message to be prepared."
                  : id.equals("agent.remove-annotation")
                      ? draft.hasAttachments() ? null : "No annotation attached."
                      : annotations == null || annotations.notes().isEmpty()
                          ? "Add an annotation first."
                          : annotations.notes().stream().allMatch(draft::isAttached)
                              ? "Every annotation is already attached."
                              : null;
      case "agent.send" ->
          turns.session() == null
              ? "Connect an agent first."
              : turns.serversChanged()
                  ? "Connect the agent again first."
                  : turns.busy()
                      ? "Wait for this turn to finish."
                      : draft.stale() != null
                          ? draft.stale()
                          : composer.getText().isBlank() ? "Write a message first." : null;
      case "agent.retry-review-send", "agent.dismiss-review-send" -> reviewSendUnavailable(id);
      case "agent.cancel" ->
          !turns.running()
              ? "No agent turn is running."
              : turns.cancelling() ? "Stopping the turn." : null;
      case "agent.check-receipts" ->
          switch (turns.receiptRetry()) {
            case NONE -> "There is no check for applied changes to retry.";
            case CHECKING -> "Studio is checking for new applied changes.";
            case READY -> null;
          };
      case "agent.previous-message" -> thread.messageMoveReason(-1);
      case "agent.next-message" -> thread.messageMoveReason(1);
      case "agent.choose-model", "agent.choose-thinking", "agent.choose-mode" ->
          agentOptions.unavailableReason(optionCategory(id));
      case "agent.allow" -> permissionCards.unavailableReason(Choice.ALLOW);
      case "agent.allow-always" -> permissionCards.unavailableReason(Choice.ALWAYS);
      case "agent.reject" -> permissionCards.unavailableReason(Choice.REJECT);
      default -> "Proposal review is separate from the agent session.";
    };
  }

  private @Nullable String reviewSendUnavailable(String id) {
    if (!turns.reviewSendFailed()) return "No review comments are waiting to be sent again.";
    if (turns.busy()) return "Wait for this turn to finish.";
    return turns.serversChanged() && id.equals("agent.retry-review-send")
        ? "Connect the agent again first."
        : null;
  }

  public void run(String id) {
    requireEdt();
    if (!(availability(id) instanceof Availability.Ready)) return;
    switch (id) {
      case "agent.start" -> open();
      case "agent.configure" -> setUp();
      case "agent.stop" -> stop();
      case "agent.new-conversation" -> {
        // A new conversation is a new session, so the agent starts over and sees nothing above.
        stop();
        open();
      }
      case "agent.about-turns" -> header.showAbout();
      case "agent.show-sent" -> header.showSent(sentWithMessages());
      case "agent.send" -> send();
      case "agent.retry-review-send" -> turns.retryReviewSend();
      case "agent.dismiss-review-send" -> {
        turns.dismissReviewSend();
        refresh();
      }
      case "agent.attach-annotation" -> attachAnnotation();
      case "agent.remove-annotation" -> removeLastAttachment();
      case "agent.cancel" -> turns.cancel();
      case "agent.check-receipts" -> turns.retryReceipts();
      case "agent.previous-message" -> thread.moveMessage(-1);
      case "agent.next-message" -> thread.moveMessage(1);
      case COPY_MESSAGE -> copy(thread.targetMessage(), "Message copied.");
      case COPY_COMMAND -> copy(thread.targetCommand(), "Command copied.");
      case "agent.choose-model", "agent.choose-thinking", "agent.choose-mode" ->
          optionChips.open(agentOptions.first(optionCategory(id)).orElseThrow().id());
      case "agent.allow" -> permissionCards.decide(Choice.ALLOW);
      case "agent.allow-always" -> permissionCards.decide(Choice.ALWAYS);
      case "agent.reject" -> permissionCards.decide(Choice.REJECT);
      default -> {}
    }
  }

  /// The category of the option an action chooses.
  private static String optionCategory(String id) {
    return switch (id) {
      case "agent.choose-model" -> "model";
      case "agent.choose-thinking" -> "thought_level";
      default -> "mode";
    };
  }

  private @Nullable StudioPreferences preferences() {
    return preferences;
  }

  private void optionsChanged() {
    optionChips.refresh();
    changed.run();
  }

  /// Why the agent may be given nothing new because a restore waits, or null.
  @Nullable String restoreReason() {
    return proposals == null ? null : proposals.restoreReason();
  }

  private void optionProblem(String line) {
    optionChips.problem(line);
  }

  /// The agent answered a choice with another value, or moved off one on its own. The chip shows
  /// what the agent says is in force, and this line, kept in the conversation, says that it is not
  /// what the builder chose.
  private void optionOverridden(String says) {
    thread.note("agentOptionOverridden", says);
    append("\n" + says + "\n");
    textRole = "";
    presentationChanged();
  }

  private void open() {
    // Starting is only offered once an agent is found, and a chosen one is kept before this.
    var agent = Objects.requireNonNull(found);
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
            policy.complete(AgentPolicy.forSession(site, chosen, known.get(), world));
          } catch (java.io.IOException | RuntimeException failed) {
            policy.completeExceptionally(failed);
          }
        });
    var ignoredFiles = new CompletableFuture<List<Path>>();
    if (settingsNoted) ignoredFiles.complete(List.of());
    else
      Thread.ofVirtual()
          .name("agent-settings")
          .start(() -> ignoredFiles.complete(AgentPolicy.ignoredSettings(site)));
    var launch =
        policy.thenCompose(ready ->
            connect.start(agent, ready, request -> requestPermission(epoch, ready, request)));
    // A window can close during launch, before the EDT has received the client. Keep the
    // barrier even when a later connection replaces this one or a stop clears the client.
    var stopped =
        launch
            .handle((opened, failure) ->
                opened == null
                    ? CompletableFuture.<Void>completedFuture(null)
                    : opened.termination())
            .thenCompose(termination -> termination);
    writers = CompletableFuture.allOf(writers, stopped);
    launch.whenComplete((opened, failure) ->
        SwingUtilities.invokeLater(
            () -> connectSession(epoch, policy, ignoredFiles, opened, failure)));
  }

  private void connectSession(
      long epoch,
      CompletableFuture<AgentPolicy> policy,
      CompletableFuture<List<Path>> ignoredFiles,
      @Nullable AgentClient opened,
      @Nullable Throwable failure) {
    if (disposed || epoch != generation) {
      if (opened != null) opened.close();
      return;
    }
    if (failure != null) {
      starting = false;
      connectionFailed(failure);
      return;
    }
    // A start that didn't fail has a client.
    Objects.requireNonNull(opened);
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
    opening = null;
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
      grants.clear();
      agentOptions.close();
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
      @Nullable Session created,
      @Nullable Throwable error) {
    if (client != opened || epoch != generation) return;
    starting = false;
    if (error != null) connectionFailed(error);
    else {
      // Without an error there is a session.
      Objects.requireNonNull(created);
      // Insert the divider before publishing the session so its first message appears below it.
      if (thread.divide(NEW_CONVERSATION)) append("\n" + NEW_CONVERSATION + "\n");
      var sessionPolicy = policy.join();
      // A rule belongs to the session it was given in.
      grants.clear();
      turns.connect(
          epoch, opened, created, sessionPolicy.secrets(), sessionPolicy.instructionsBlock());
      agentOptions.open(
          opened,
          created,
          found == null ? "the agent" : found.name(),
          found == null ? "the agent" : String.join(" ", found.command()));
      if (opening != null && opening.sessionId().equals(created.id()))
        agentOptions.replace(opening.options());
      opening = null;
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
        (world == null
                ? "This site has Claude permission rules in "
                : "This world has Claude permission rules in ")
            + String.join(" and ", names)
            + (world == null
                ? ". Studio doesn’t use them: the agent follows Studio’s rules for this site."
                : ". Studio doesn’t use them. The agent follows Studio’s rules for this world.")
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
  public void engineChanged() {
    if (turns.session() == null) return;
    var now = engine.get();
    if (now.equals(sessionEngine)) return;
    // What the builder allowed was allowed for the engine the session started with.
    grants.clear();
    if (engineNoted) return;
    engineNoted = true;
    var says =
        "The agent still uses the engine it started with. Stop the agent and connect it again to"
            + " use the one you chose.";
    thread.note("agentEngineChanged", says);
    append("\n" + says + "\n");
    textRole = "";
    presentationChanged();
  }

  private void removeLastAttachment() {
    draft.removeLast();
    refresh();
  }

  private void send() {
    turns.send(draft.text(), draft.outgoing());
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

  private void showReviewSendFailure(String notice, @Nullable String detail) {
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
    // The agent was told to stay out of other servers files than the ones Studio knows now.
    grants.clear();
    thread.note("agentServersChanged", SERVERS_CHANGED);
    append("\n" + SERVERS_CHANGED + "\n");
    textRole = "";
    stateText.setText("Connect the agent again");
    presentationChanged();
  }

  private void reviewCommentsNotSent() {
    var note =
        "Studio saved the review comments in the annotations file but couldn’t send them"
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
    user(sent.shown());
    if (sent.instructed()) thread.sent(AgentPolicy.INSTRUCTIONS_HEADING);
    for (var attachment : outgoing.attachments())
      attachment(
          AgentDraft.label(attachment.annotation()) + " · " + attachment.annotation().note());
    stateText.setText("Working…");
    if (!sent.review()) {
      draft.sent(outgoing.attachments());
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
          agentProblem, "The agent couldn’t finish this turn.", cause.toString(), null, null, null);
    } else if (ended.stopped()) {
      actions.status("Agent turn stopped.");
    }
    stateText.setText("Ready");
  }

  private void showReceipts(AgentTurnLifecycle.ReceiptsChecked checked) {
    if (checked.problem() != null) {
      showProblem(
          receiptProblem,
          "Studio couldn’t check whether anything was applied. Check the world before applying again.",
          rootCause(checked.problem()).toString(),
          "Retry",
          "agent.check-receipts",
          () -> run("agent.check-receipts"));
    } else {
      if (checked.retryResolved()) clearProblem(receiptProblem);
      for (var id : checked.ids()) {
        var note =
            "A new Apply or Roll back was recorded during the agent turn. The record does not prove what"
                + " changed in the world. Check the world before applying again.";
        receiptText.setText(note);
        receiptNotice.setVisible(true);
        receiptDetails.removeAll();
        receiptDetails.add(ProblemDetails.disclosure("agentReceiptDetails", "Record " + id));
        receiptDetails.setVisible(true);
        if (checked.latestConversation()) append("\n" + note + "\nRecord " + id + "\n");
        render(
            () -> actions.status("A new Apply or Roll back was recorded during the agent turn."));
      }
    }
    presentationChanged();
  }

  private void showCompletion(AgentTurnLifecycle.Completed completed) {
    if (!completed.latestConversation()) return;
    if (completed.problem() != null) {
      showProblem(
          agentProblem,
          "The agent finished, but Studio couldn’t open its changes for review.",
          rootCause(completed.problem()).toString(),
          "Review changes",
          "proposal.review",
          () -> actions.run("proposal.review"));
    } else {
      var message = completed.message();
      if (message != null && !message.isEmpty()) append("\n" + message + "\n");
    }
  }

  private boolean ownsReviewFocus() {
    var window = SwingUtilities.getWindowAncestor(this);
    // Only a turn that reserved a checkpoint in a review asks this.
    var review = Objects.requireNonNull(proposals);
    if (window == null) return review.agentTaskSelected();
    if (!isShowing() || !window.isFocused()) return false;
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    return focus == null
        ? review.agentTaskSelected()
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
        "Studio couldn’t ask the agent to stop the turn.",
        problem.toString(),
        "Disconnect agent",
        "agent.stop",
        () -> actions.run("agent.stop"));
    refresh();
  }

  private CompletableFuture<PermissionDecision> requestPermission(
      long epoch, AgentPolicy policy, PermissionRequest request) {
    var answer = new CompletableFuture<PermissionDecision>();
    SwingUtilities.invokeLater(() -> {
      // A replacement agent may reuse a session ID, but only the current connection may ask.
      var accepting = !disposed && epoch == generation ? turns.permissionSession() : null;
      permissionCards.offer(accepting, request, answer, policy);
    });
    return answer;
  }

  /// Whether `focus` is the message being written.
  boolean drafting(Component focus) {
    return focus == composer;
  }

  /// Whether the message being written has no words in it.
  boolean draftEmpty() {
    return composer.getText().isBlank();
  }

  /// Puts the keys in the message being written.
  void focusDraft() {
    FocusReturn.request(composer);
  }

  /// What gets the keys when a request arrives while `focus` has them, or null when none does.
  @Nullable Component permissionArrival(@Nullable Component focus) {
    return permissionCards.arrival(focus);
  }

  public void focusPermission() {
    permissionCards.focus();
  }

  void setTranscriptMode(boolean log) {
    header.transcriptItem().setSelected(log);
    var view = log ? transcript : thread;
    if (view.isVisible()) return;
    ((CardLayout) threadView.getLayout()).show(threadView, log ? "log" : "thread");
    threadView.scrollRectToVisible(new Rectangle(0, 0, 1, 1));
  }

  /// The builder answered one of the agent's requests, which may move one of its options.
  void requestAnswered() {
    agentOptions.requestAnswered();
  }

  void permissionRecorded(ToolCall tool, String detail) {
    append("\nPermission · " + toolName(tool) + "\n" + detail + "\n");
    textRole = "";
  }

  private void attachment(String label) {
    thread.attachment(label);
  }

  private void user(String message) {
    thread.nextTurn();
    agentOptions.turnStarted();
    thread.said("You", message);
    append("\nYou\n" + message + "\n");
    textRole = "";
  }

  void update(Update update) {
    // What a closed session, or one Studio never opened, still sends has no place here.
    var session = turns.session();
    if (!demo && session == null && starting && update instanceof ConfigUpdate config) {
      // The agent may say its options while Studio is still opening the session, as the Claude
      // adapter does when Studio sets the manual mode. The session is not Studio's yet, but what
      // it says is the mode in force, which the chip must show once the session is.
      opening = config;
      return;
    }
    if (!demo && (session == null || !session.id().equals(update.sessionId()))) return;
    if (update instanceof ConfigUpdate config) {
      agentOptions.replace(config.options());
      return;
    }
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
    // The header names the connection, so a turn is only ever headed with who is speaking.
    thread.text(role, text.text());
    append(text.text().prosePart());
    textRole = role;
  }

  private void updateTool(ToolUpdate tool) {
    var updated = thread.call(tool.tool());
    turnActivity = "Using a tool";
    if (turns.running() && !needsPermission() && !turns.cancelling()) showTurnState();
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
            : noSandbox ? NO_SANDBOX : "Studio couldn’t connect to the agent.",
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
    var message = String.valueOf(refusal.getMessage()).toLowerCase(Locale.ROOT);
    return message.contains("sandbox") && message.contains("unavailable");
  }

  private static boolean needsLogin(Throwable cause) {
    if (!(cause instanceof AgentProtocol.Refusal refusal) || refusal.code() != -32000) return false;
    var message = refusal.getMessage();
    return message != null && message.contains("Authentication required");
  }

  private void showSendFailure(AgentTurnLifecycle.SendFailed failed) {
    var detail = rootCause(failed.problem()).toString();
    var step =
        switch (failed.step()) {
          case SAVE -> "save your design files";
          case SERVER_FILES -> "check which servers files the agent must stay out of";
          case CHECKPOINT -> "save a checkpoint";
          case INVENTORY -> "check what was already applied";
          case PROMPT -> null;
        };
    if (failed.review()) {
      var notice =
          step == null
              ? "Studio couldn’t send your review comments to the agent."
              : "Studio couldn’t " + step + ", so it didn’t send your review comments.";
      showReviewSendFailure(notice, detail);
    } else {
      showProblem(
          agentProblem,
          step == null
              ? "Studio couldn’t send your message to the agent."
              : "Studio couldn’t " + step + ", so it didn’t send your message.",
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
      JPanel panel,
      String headline,
      @Nullable String detail,
      @Nullable String label,
      @Nullable String id,
      @Nullable Runnable action) {
    int gap = StudioTheme.px("space-4");
    var content = Ui.column(gap, Prose.small(headline, "danger-text"));
    if (action != null) {
      var button = Buttons.secondary(Objects.requireNonNull(label), Buttons.Height.COMPACT);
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
    grants.clear();
    agentOptions.close();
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
    var send = buttons.get("agent.send");
    var cancel = buttons.get("agent.cancel");
    boolean wasSending = focus == send;
    boolean wasStopping = focus == cancel;
    updateTranscriptState();
    refreshComposerControls();
    refreshButtons();
    var working = turns.running();
    sendOrStop.show(sendOrStopCards, working ? "stop" : "send");
    refreshComposerEditability();
    // Send and Stop share one place. Focus never lands on the one that replaces the other, so
    // pressing Space twice cannot stop a turn that was only just sent.
    if (wasSending && (working || turns.busy())) composer.requestFocusInWindow();
    else if (wasStopping && !working && turns.session() != null) composer.requestFocusInWindow();
    draft.refresh();
    var summary = thread.summary();
    if (summary != null) summary.review(reviewNotice, reviewRouteBlocked());
    changed.run();
  }

  /// Shows the dock for what the pane waits for: a request takes the place of the chips of what
  /// Studio sends, and the field says what a message written now is for.
  private void refreshDock() {
    boolean asked = needsPermission();
    draft.showSent(!asked);
    draft.placeholder(
        asked
            ? "Tell the agent what to do instead…"
            : turns.running()
                ? "Write the next message. Send waits for this turn to finish."
                : world == null ? "Ask about this site…" : "Ask about this assembly…");
  }

  /// The whole text of the site details a message carries, for the agent options menu.
  private String sentWithMessages() {
    return draft.sentWithMessages();
  }

  /// Tells the turn's last step what the turn is doing, in the words a screen reader has always
  /// been told, which the step carries as its accessible name.
  private void showTurnState() {
    var working = turns.running();
    var phase =
        !working
            ? null
            : needsPermission()
                ? AgentTurnState.Phase.WAITING
                : turns.cancelling() ? AgentTurnState.Phase.STOPPING : AgentTurnState.Phase.RUNNING;
    var says =
        phase == AgentTurnState.Phase.WAITING
            ? "Needs your permission"
            : phase == AgentTurnState.Phase.STOPPING ? "Stopping the turn…" : turnActivity;
    thread.turnState(phase, says);
  }

  private void refreshComposerControls() {
    showTurnState();
    refreshDock();
    messageActions.setVisible(!demo);
    // Send is an icon, so what it is doing is its accessible name.
    Objects.requireNonNull(buttons.get("agent.send"))
        .getAccessibleContext()
        .setAccessibleName(turns.saving() ? "Preparing…" : "Send");
    draft.lock(turns.saving());
  }

  /// Opens the menu of a transcript row under the part of it in view. A message offers Copy message
  /// and a shell call offers Copy agent command. Any other call has nothing to copy, so it has no
  /// menu.
  private void showRowMenu(JComponent row, Rectangle shown, int x) {
    if (actions == null) return;
    String id = null;
    if (AgentThread.messageText(row) != null) id = COPY_MESSAGE;
    else if (AgentThread.commandText(row) != null) id = COPY_COMMAND;
    if (id == null) return;
    var name = id.equals(COPY_MESSAGE) ? "Actions for message" : "Actions for command";
    var menu = ContextMenus.build(name, actions, row, List.of(List.of(id)));
    if (menu != null) RowMenuPlacement.show(menu, row, shown, x);
  }

  private void copy(@Nullable String text, String done) {
    if (text == null) return;
    try {
      Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
      if (actions != null) actions.status(done);
    } catch (HeadlessException | IllegalStateException unavailable) {
      if (actions != null) actions.status("The clipboard is unavailable.");
    }
  }

  /// Whether `id` can run, answered as every surface does: first whether the window offers the
  /// action at all, then this pane's own reason. The window asks the pane for that reason too, so a
  /// button, a menu item and a shortcut cannot disagree.
  private Availability availability(String id) {
    var window = Availability.of(actions, id);
    if (!(window instanceof Availability.Ready)) return window;
    var reason = unavailableReason(id);
    return reason == null ? Availability.READY : new Availability.Blocked(reason);
  }

  private void refreshConnectionActions() {
    header.refreshActions();
    Buttons.block(header.newConversation(), availability("agent.new-conversation").reason());
    refreshEmptyStateActions(!demo && turns.session() == null);
  }

  private void refreshButtons() {
    buttons.forEach((id, button) -> {
      var reason = availability(id).reason();
      Buttons.block(button, reason);
    });
  }

  /// The draft stays editable while a turn runs, so the next message can be written ahead. Only
  /// sending waits.
  private void refreshComposerEditability() {
    boolean working = turns.running();
    composer.setEditable(!demo && !turns.saving() && !disposed);
    composer.setEnabled(true);
    composer
        .getAccessibleContext()
        .setAccessibleDescription(
            working
                ? "You can write the next message now. Send waits for the turn to finish."
                : "Message to the agent");
    composer.setToolTipText(null);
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
    composeProblems.setVisible(connected);
    dock.setVisible(connected);
    header.show(connection(), found == null ? null : String.join(" ", found.command()));
    refreshEmptyState(empty);
  }

  private void refreshSendRetry(boolean connected) {
    boolean sendFailed = composerSaveFailed && connected;
    sendNotice.setVisible(sendFailed);
    retrySend.setVisible(sendFailed);
    sendProblem.setVisible(sendFailed);
    retrySend.setEnabled(sendFailed && availability("agent.send") instanceof Availability.Ready);
  }

  /// How the pane describes the agent, from the state that decides it.
  private AgentHeader.Connection connection() {
    var name = found == null ? "the agent" : found.name();
    if (demo) return new AgentHeader.Connection.Recorded();
    if (turns.session() != null) return new AgentHeader.Connection.Connected(name);
    if (discovering) return new AgentHeader.Connection.Looking();
    if (starting) return new AgentHeader.Connection.Starting(name);
    return found == null
        ? new AgentHeader.Connection.Missing(missingReason)
        : new AgentHeader.Connection.Ready(name);
  }

  private void refreshEmptyState(boolean empty) {
    // Once connected the empty state is not just hidden: its words are cleared too, so a screen
    // reader never reads "Agent found" beside a live session.
    var connection = connection();
    emptyTitle.setText(empty ? connection.headline() : "");
    emptyMessage.setText(empty ? header.explanation(connection) : "");
    refreshEmptyStateActions(empty);
  }

  private void refreshEmptyStateActions(boolean empty) {
    emptyAgent.setText(found == null ? "Set up agent…" : "Connect agent");
    emptyAgent
        .getAccessibleContext()
        .setAccessibleName(found == null ? "Set up agent" : "Connect " + found.name());
    emptyAgent.setVisible(empty && !starting && !discovering);
    emptyAgent.setToolTipText(found == null ? null : String.join(" ", found.command()));
    emptyAgent.setEnabled(
        availability(found == null ? "agent.configure" : "agent.start").reason() == null);
    emptySetup.setVisible(empty && found != null && !starting && !discovering);
    emptySetup.setEnabled(availability("agent.configure").reason() == null);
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
    LOG.warn("Agent presentation failed; session remains open", TraceOnly.of(failure));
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
      LOG.warn("Could not show the agent presentation error", TraceOnly.of(reportingFailure));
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
    return style(area, color);
  }

  private static JTextArea style(JTextArea area, String color) {
    area.setEditable(false);
    area.setFocusable(false);
    area.setOpaque(false);
    // A null border is the look and feel's to fill, so a theme change would pad the text.
    area.setBorder(BorderFactory.createEmptyBorder());
    area.setMargin(new Insets(0, 0, 0, 0));
    area.setLineWrap(true);
    area.setWrapStyleWord(true);
    area.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(area, color);
    return area;
  }

  /// The complete transcript. Its text keeps the caret at the end, and a caret moving asks the
  /// viewport to show it. While the transcript is hidden behind the conversation that would move
  /// the reader's place, so it asks only when it is the one shown.
  private static final class Log extends JTextArea {
    @Override
    public void scrollRectToVisible(Rectangle visible) {
      if (isVisible()) super.scrollRectToVisible(visible);
    }
  }

  private static final class TranscriptCards extends StudioPanel implements Scrollable {
    TranscriptCards() {
      super(new CardLayout());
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

  public CompletableFuture<Void> writerShutdown() {
    requireEdt();
    return writers.copy();
  }

  @Override
  public void close() {
    requireEdt();
    if (disposed) return;
    disposed = true;
    unsubscribeAvailability.run();
    stop();
    turns.close();
    thread.close();
    draft.close();
    header.lineText().close();
    locationText.close();
    stateText.close();
    transcriptText.close();
    receiptText.close();
    changed = () -> {};
  }
}
