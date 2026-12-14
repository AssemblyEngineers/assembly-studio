package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.actions.HelpDialogs;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.FetchSnapshot;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.demo.DemoScene;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.editor.AeEditor.FindingMark;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.RecordedScene;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TestProfile;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;

/// The workspace of one site: toolbar, docked tool windows around the editor, status bar.
///
/// It is a panel, so the screenshot tests can paint it without a window. It owns the wiring between
/// the parts (the language server's changes, the editor's caret and the preview's selection) and
/// runs every action id the menus, the palette and the toolbar send it.
public final class WorkspaceView extends StudioPanel implements ActionContext {
  static java.util.function.BiFunction<PaneRegistry, WorkspaceView, DockHost> hostFactory =
      DockHost::create;

  Path blockListFile() {
    var registry = usedInputs().registry();
    if (registry == null || !registry.matches("[0-9a-f]{64}")) return null;
    return site.root().resolve(".ae/registry").resolve(registry + ".json");
  }

  boolean hasPlanInputs() {
    var inputs = usedInputs();
    return inputs.snapshot() != null && inputs.registry() != null && lsp.designCurrent();
  }

  String newestPlanId() {
    return commandFacts.newestPlan();
  }

  private static final String UNDO_DESIGN_EDIT = "edit.undo-workspace-edit";

  /// The files open when the workspace appears, in tab order. The last one is selected.
  private static final List<Path> STARTING_FILES =
      List.of(Path.of("plots/yard.ae"), Path.of("site.ae"), Path.of("plots/east.ae"));

  /// Where the caret starts in the last starting file, 1-based.
  // How long the 3D camera rests before the tile streamer is told where it is.
  private static final int SCENE_PAUSE_MILLIS = 120;

  // How long the view rests before what it shows is remembered for the site.
  private static final int REMEMBER_PAUSE_MILLIS = 800;

  private static final int STARTING_LINE = 11;

  private static final int STARTING_COLUMN = 3;

  private final DemoSite site;
  private Path lastElementDesignFile;
  private boolean snapshotSelectionPending;
  private StoredInputs.Stored rejectedSnapshot;
  private WorkspaceEngine.Problem snapshotSelectionProblem;
  private final StudioPreferences preferences;
  private final MutationRuns mutationRuns;
  // Null for a demo site, which remembers nothing, and for a window with no preferences to keep it
  // in.
  private final SiteMemory memory;
  // The files of the remembered window that still exist, which open in place of site.ae.
  private final SiteState.Tabs restorable;
  private SiteState.Selection siteSelectionToRestore;
  private SiteState.OpenTab siteCaretToRestore;

  interface MutationReviewOpener {
    Runnable open(
        Path site,
        StudioPreferences preferences,
        MutationRuns runs,
        MutationReview.Mode mode,
        String plan);
  }

  private MutationReviewOpener mutationReviewOpener =
      (site, preferences, runs, mode, plan) -> {
        var pending =
            new Runnable() {
              private javax.swing.JDialog dialog;
              private boolean closed;

              void open(CommandDefaults defaults) {
                if (closed || disposed) return;
                if (mode == MutationReview.Mode.APPLY
                    && plan != null
                    && !plan.equals(defaults.plan())) {
                  planUnavailable(defaults);
                  return;
                }
                dialog =
                    MutationPanel.show(
                        WorkspaceView.this, site, preferences, runs, mode, engines(), defaults);
                mutationDialog = dialog;
                mutationForm = (MutationPanel) dialog.getContentPane();
                // The form's own Close ends it too, and a closed form is not kept or told of
                // anything.
                var opened = dialog;
                dialog.addWindowListener(
                    new java.awt.event.WindowAdapter() {
                      @Override
                      public void windowClosed(java.awt.event.WindowEvent event) {
                        if (mutationDialog != opened) return;
                        mutationDialog = null;
                        mutationForm = null;
                      }
                    });
              }

              @Override
              public void run() {
                closed = true;
                if (dialog == null) return;
                ((MutationPanel) dialog.getContentPane()).close();
                dialog.dispose();
                if (mutationDialog == dialog) {
                  mutationDialog = null;
                  mutationForm = null;
                }
              }
            };
        loadDefaults(plan, pending::open);
        return pending;
      };
  private Runnable closeMutationReview = () -> {};
  private javax.swing.JDialog mutationDialog;
  // The form in that dialog, which is told when the site's files change. A closed one ignores it.
  private MutationPanel mutationForm;
  // The engine every command of this window runs with. A demo site has none and looks for none.
  private final WorkspaceEngine engines;
  private final LocalCommandRuns localCommandRuns;
  private final LanguageServer lsp;
  // Null unless this is a local site with preferences to remember trust and context in.
  private final LanguageStartup startup;
  private final Consumer<Path> openSite;
  private final Consumer<Theme> changeTheme;
  private final Runnable appQuit;
  private Runnable stateChanged = () -> {};
  private final SessionOperations operations;
  private final FormatSession formatSession;
  // Read off the event thread too, as when Review starts a second engine.
  private volatile boolean disposed;
  private final java.util.concurrent.atomic.AtomicBoolean serverUpdateQueued =
      new java.util.concurrent.atomic.AtomicBoolean();
  private final ExtensionWorkspace extensions;
  private KitPanes kitPanes;
  private final JPanel extensionNotices = new StudioPanel();

  /// What docking, tools and extension modules add to this window. Each window has its own, so a
  /// second site never sees the first one's actions.
  private final SiteActions siteActions = new SiteActions();

  private javax.swing.JDialog languageDialog;
  private final java.util.List<CloseRequest> pendingCloseRequests = new java.util.ArrayList<>();

  private final class CloseRequest {
    private final Runnable accepted;
    private final Runnable cancelled;
    private boolean finished;

    private CloseRequest(Runnable accepted, Runnable cancelled) {
      this.accepted = accepted;
      this.cancelled = cancelled;
    }

    private void finish(boolean accept) {
      if (finished) return;
      finished = true;
      pendingCloseRequests.remove(this);
      (accept ? accepted : cancelled).run();
    }
  }

  private javax.swing.SwingWorker<DemoSite.Listing, Void> fileRefresh;
  private long fileRefreshGeneration;
  private java.util.function.Supplier<DemoSite.Listing> fileDiscovery;
  private Runnable fileRefreshFinished = () -> {};
  private java.util.function.ToIntFunction<Path> reloadDecision = this::askReloadDecision;
  private java.util.function.ToIntFunction<Path> conflictDecision = this::askConflictDecision;
  private java.util.function.IntSupplier closeDecision;
  private java.util.function.BiConsumer<EditorPanel.SaveOutcome, Boolean> saveFailureReporter =
      this::showSaveFailure;
  private Consumer<EditorPanel.SaveOutcome> reloadFailureReporter = this::showReloadFailure;
  private Consumer<Runnable> reloadSaveContinuation = Runnable::run;
  private final Runnable unsubscribe;
  private final Runnable unsubscribeEngine;
  private final StatusBar status = new StatusBar();
  private final ServerStatus serverStatus = new ServerStatus(this);
  private final TasksPopover tasks;
  private final EditorPanel editor;
  private final ServerBanners banners;
  private final SiteTree tree;
  private final AllFindings findings;
  private Findings.Finding inlineFinding;
  private org.assemblyengine.studio.editor.AeEditor inlineEditor;
  private final PreviewData preview;
  private final PlanPane planPane;
  private final ReceiptSummary receiptSummary;
  private String selectedPlanId;
  private String selectedReceiptId;
  private CommandFlow.Facts commandFacts = CommandFlow.Facts.EMPTY;
  private boolean siteFilesLoaded;
  private boolean inspectingPlan;
  private SiteState.Planned confirmedPlan;
  private SiteServerChoice serverChoice;
  // The window's bounds and the screens, read when the site's state is saved; null until the
  // window has been placed, so a window that never opened saves no place for its site.
  private java.util.function.Supplier<java.awt.Rectangle> windowBounds;
  private java.util.function.Supplier<List<WindowPlacement.Screen>> screens;
  private long lastPlanConfirmationEntry;
  // Fetches whose stored files the engine has been told about, or that ended before this window.
  private final Set<Long> followedFetches = new java.util.HashSet<>();
  private SiteArtifacts.Snapshot siteArtifacts = new SiteArtifacts.Snapshot(List.of(), List.of());
  private final Set<String> verifiedExtensionReceipts = ConcurrentHashMap.newKeySet();
  private Map<String, ArtifactDate> artifactDates = Map.of();
  private Map<String, SiteArtifacts.SnapshotFacts> snapshotTicks = Map.of();
  private ArtifactWatcher artifactWatcher;
  private Runnable unsubscribeArtifacts = () -> {};
  private Runnable unsubscribeMutations = () -> {};
  private Runnable unsubscribeOperations = () -> {};
  private final Runnable localHistoryChanged = this::commandsChanged;
  private javax.swing.SwingWorker<ArtifactState, Void> artifactRefresh;
  private long artifactGeneration;

  /// The plan the status bar's kept result names, so the result is taken back once the plan is
  /// deleted or replaced.
  ///
  /// @param after the read of saved files under way when the result was given, which may predate
  ///   the plan, so only a later read says what became of it
  /// @param modified when the plan was written, from the first read after the result, or null
  /// @param plans the site's plans in that read, or null before it
  private record PlanResult(
      String plan, long after, java.time.Instant modified, Set<String> plans) {
    String key() {
      return "plan " + plan;
    }
  }

  private PlanResult planResult;
  private javax.swing.SwingWorker<PlanDisplay, Void> planRefresh;
  private javax.swing.SwingWorker<ReceiptInspection.Result, Void> receiptRefresh;
  private long planGeneration;
  private long receiptGeneration;

  private record PlanDisplay(
      PlanInspection.Result plan, java.time.Instant modified, String record) {}

  /// What the manifest of the plan in the Plan pane records it was made from.
  private record PlanSnapshot(
      String plan, java.time.Instant modified, String snapshot, String registry) {}

  private PlanSnapshot planSnapshot;

  private record ArtifactState(
      SiteArtifacts.Snapshot artifacts,
      Map<String, ArtifactDate> dates,
      CommandFlow.Facts facts,
      DemoSite.Listing designs,
      List<String> components,
      java.util.Optional<SnapshotExtent.SiteBounds> bounds,
      // The dates to save, worked out here since a receipt's identity reads its request file.
      Map<String, SiteState.Dated> remember,
      // The game tick of each world snapshot a plan was made from, by its digest.
      Map<String, SiteArtifacts.SnapshotFacts> ticks) {}

  private final View3dPane view3d;
  private final org.assemblyengine.studio.view3d.HandleLayer handles;
  private final ToolPanel tools;
  private long solveOwnerRequest;
  private List<LanguageServer.Element> solveOwners = List.of();
  // Whether the Inspector found that the selected element declares no solve of its own.
  private boolean selectedHasNoSolve;
  // The run widget's standing for the selected element, whose Solve a Review out of date offers.
  private org.assemblyengine.studio.api.Contributions.SolveStatus shownSolve;
  // What Solve targets while no element is selected: the last element selected in this window that
  // has a solve, as a run configuration stays after the editor moves on.
  private SolveTarget solveTarget;
  // The target the run widget selected to solve, which runs once its own standing offers Solve.
  private SolveTarget pendingSolve;
  private final WorkspaceToolbar toolbar;
  private final AnnotationsPanel annotations;
  // The demo's scene, or null. Closed with the window, since its meshes are direct memory.
  private RecordedScene recordedScene;
  private final LayeredScene layers;
  private final SceneMarks marks;
  private final ReviewScene reviewScene;
  private final ProposalController proposals;
  private final AgentPanel agent;
  private List<Findings.Finding> agentFindings = List.of();
  // Null for a demo site, which draws the built-in scene.
  private final LocalScene localScene;
  private final ElementSelection selection = new ElementSelection();
  private final ElementShapes shapes = new ElementShapes();
  private final ElementInspector inspector;
  private final HostShapeDrawing shapeDrawing;
  private final DesignMessages messages;
  private AddressAction pendingAddressAction;

  private record AddressAction(DesignAddress address, String actionId) {}

  private Map<String, Integer> formVersions = Map.of();
  private final PaneRegistry panes = new PaneRegistry();
  private final RunLog runLog = new RunLog();
  private final RunPane runPane = new RunPane(runLog);
  private final DockHost dock;
  private javax.swing.JDialog standalonePlanDialog;
  private javax.swing.JDialog comparisonDialog;
  private long renderRequest;
  private javax.swing.JDialog formatCheckDialog;
  private javax.swing.JDialog formatRewriteDialog;
  private javax.swing.JDialog checkEvidenceDialog;
  private javax.swing.JDialog serversDialog;
  private javax.swing.JDialog recoveryDialog;
  private javax.swing.JDialog fetchWorldDialog;
  private javax.swing.JDialog applyDryRunDialog;
  private javax.swing.JDialog planGenerationDialog;
  private javax.swing.JDialog renderAllDialog;
  private javax.swing.JDialog receiptNoteDialog;
  private javax.swing.JDialog elementDialog;

  public WorkspaceView(DemoSite site) {
    this(site, path -> {}, StudioTheme::switchTo);
  }

  public WorkspaceView(DemoSite site, Consumer<Path> openSite, Consumer<Theme> changeTheme) {
    this(site, openSite, changeTheme, null);
  }

  public WorkspaceView(
      DemoSite site, Consumer<Path> openSite, Consumer<Theme> changeTheme, Runnable appQuit) {
    this(site, openSite, changeTheme, appQuit, null);
  }

  public WorkspaceView(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      Runnable appQuit,
      StudioPreferences preferences) {
    this(site, openSite, changeTheme, appQuit, preferences, new MutationRuns());
  }

  public WorkspaceView(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      Runnable appQuit,
      StudioPreferences preferences,
      MutationRuns mutationRuns) {
    this(
        site,
        openSite,
        changeTheme,
        appQuit,
        preferences,
        mutationRuns,
        new LocalCommandRuns(mutationRuns.ownership()));
  }

  public WorkspaceView(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      Runnable appQuit,
      StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns) {
    this(
        site,
        openSite,
        changeTheme,
        appQuit,
        preferences,
        mutationRuns,
        localCommandRuns,
        new SessionOperations());
  }

  public WorkspaceView(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      Runnable appQuit,
      StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations) {
    this(
        site,
        openSite,
        changeTheme,
        appQuit,
        preferences,
        mutationRuns,
        localCommandRuns,
        operations,
        (SiteMemory.Prepared) null);
  }

  public WorkspaceView(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      Runnable appQuit,
      StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations,
      SiteMemory.Prepared siteMemory) {
    this(
        site,
        openSite,
        changeTheme,
        appQuit,
        preferences,
        mutationRuns,
        localCommandRuns,
        operations,
        LanguageStartup::forWorkspace,
        null,
        siteMemory);
  }

  /// @param startups builds what starts the language service, which a test replaces with one over
  ///   stand-ins
  /// @param engines the window's engine, which a test supplies, or null for the one found where the
  ///   preferences say
  WorkspaceView(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      Runnable appQuit,
      StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations,
      LanguageStartup.Factory startups,
      WorkspaceEngine engines) {
    this(
        site,
        openSite,
        changeTheme,
        appQuit,
        preferences,
        mutationRuns,
        localCommandRuns,
        operations,
        startups,
        engines,
        null);
  }

  private WorkspaceView(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      Runnable appQuit,
      StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations,
      LanguageStartup.Factory startups,
      WorkspaceEngine engines,
      SiteMemory.Prepared siteMemory) {
    super(new BorderLayout());
    this.operations = java.util.Objects.requireNonNull(operations);
    this.formatSession = operations.formatSession(mutationRuns.ownership());
    this.localCommandRuns = java.util.Objects.requireNonNull(localCommandRuns);
    this.mutationRuns = java.util.Objects.requireNonNull(mutationRuns);
    this.preferences = preferences;
    this.openSite = openSite;
    this.changeTheme = changeTheme;
    this.appQuit = appQuit;
    this.site = site;
    this.fileDiscovery = site::discoverEditorFiles;
    this.lsp = site.lsp();
    tasks = createTasksPopover();
    status.setEngine(serverStatus.control());
    memory = openSiteMemory(siteMemory);
    initializeRememberedChoices();
    restorable = restorableTabs(siteMemory);
    this.engines = resolveWorkspaceEngine(engines);
    startup = createLanguageStartup(startups);
    this.engines.sessionState(() -> engineState().settingsState);
    StudioTheme.bg(this, "surface-base");

    banners = new ServerBanners(lsp, this::goTo, site.isDemo(), startup, this);
    editor = new EditorPanel(site, status::right, banners::bannerFor, operations);
    configureEditorActions();
    var mode = site.isDemo() ? WorkspaceToolbar.Mode.RECORDED_DEMO : WorkspaceToolbar.Mode.LOCAL;
    tree = createSiteTree(mode);
    findings = new AllFindings(site, localCommandRuns, this::openFinding, this::showFindingRun);
    preview = new PreviewData(lsp, site.isDemo());
    var worldScene = new SwitchingScene(null);
    layers = new LayeredScene(worldScene);
    view3d = createSceneView();
    configureSceneView(worldScene);
    planPane = new PlanPane(site.root(), this::renderPlan);
    connectPlanActions();
    receiptSummary = createReceiptSummary();
    connectRenderActions();
    annotations = new AnnotationsPanel(site, layers.annotations(), view3d, this);
    connectDesignAnnotations();
    // The plan and finding layers draw over either scene, so a demo site gets them too.
    marks = new SceneMarks(view3d, layers);
    connectPreviewAndFindings();
    localScene = createLocalScene(worldScene);
    connectLocalScene();
    inspector = createInspector();
    configureInspectorEdits();
    handles = createDesignHandles();
    handles.onOpenDesignFile(editor::open);
    editor.onExternalReload(handles::externalReload);
    tools = createDrawingTools();
    bindDrawingFiles();
    shapeDrawing =
        new HostShapeDrawing(tools, shapes, inspector, this::shapeEditRefusal, this::levelReach);
    connectDrawingAndInspector();
    messages = createDesignMessages();
    connectInspectorMessagesAndSelection();
    reviewScene = new ReviewScene(view3d, layers, marks);
    proposals =
        new ProposalController(
            site, preferences, lsp, editor, status, selection, reviewScene, new ProposalLinks());
    connectSolverJobReporting();
    agent = createAgent(mode);
    connectAgentAndSiteEdits();
    registerWorkspacePanes();
    if (site.isDemo()) replayRecordedFetch();
    dock = hostFactory.apply(panes, this);
    bindDockEvents();
    connectAgentStatus();
    restoreLayoutAndBindWindowActions();

    toolbar = new WorkspaceToolbar(site.name(), mode, this);
    assembleWorkspaceChrome();

    openAndObserveEditorFiles();
    linkSelection();
    unsubscribe = lsp.onChange(this::serverChanged);
    unsubscribeEngine = this.engines.onChange(this::engineChanged);
    scheduleLanguageStartupAndSiteRestore();
    extensions = createLocalExtensions();
    recoverCheckpointsThenStartExtensions();
    watchWorkspaceInputs();
  }

  private TasksPopover createTasksPopover() {
    return new TasksPopover(
        site.root(),
        localCommandRuns,
        () -> {
          runPane.showDesignCheck();
          run("view.runs");
        },
        entry -> {
          runPane.showLocalRun(entry);
          run("view.runs");
        },
        () -> run("language.disconnect"),
        serverStatus.control());
  }

  private SiteMemory openSiteMemory(SiteMemory.Prepared siteMemory) {
    return preferences != null && !site.isDemo()
        ? SiteMemory.open(
            siteMemory == null
                ? SiteMemory.prepare(preferences.siteStatesDirectory(), site.root())
                : siteMemory,
            REMEMBER_PAUSE_MILLIS,
            this,
            status)
        : null;
  }

  private void initializeRememberedChoices() {
    confirmedPlan = memory == null ? null : memory.saved().planned();
    serverChoice =
        new SiteServerChoice(
            memory,
            site.root(),
            task -> Thread.ofVirtual().name("studio-use-server").start(task),
            SwingUtilities::invokeLater);
  }

  private SiteState.Tabs restorableTabs(SiteMemory.Prepared siteMemory) {
    return memory == null
        ? SiteState.Tabs.NONE
        : siteMemory == null ? existing(memory.saved().tabs()) : siteMemory.restorable();
  }

  private WorkspaceEngine resolveWorkspaceEngine(WorkspaceEngine engines) {
    return engines != null
        ? engines
        : site.isDemo()
            ? WorkspaceEngine.none()
            : WorkspaceEngine.forWindow(preferences, this, status::message);
  }

  private LanguageStartup createLanguageStartup(LanguageStartup.Factory startups) {
    return preferences != null && !site.isDemo() && lsp instanceof LanguageServerSession session
        ? startups.create(site.root(), session, preferences, this.engines, this, status::message)
        : null;
  }

  private void configureEditorActions() {
    if (preferences != null) {
      var loaded = preferences.loaded();
      if (loaded.isDone()) {
        editor.setSoftWrap(preferences.sourceSoftWrap(site.root()));
      } else {
        loaded.thenRun(() ->
            SwingUtilities.invokeLater(() -> {
              if (disposed) return;
              editor.setSoftWrap(preferences.sourceSoftWrap(site.root()));
              arrangementChanged();
            }));
      }
    }
    formatSession.register(editor);
    KeyBindings.install(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, this);
    // Focus can be outside the view, or nowhere, as when a pane is maximized and every pane leaves
    // and returns. A key still reaches the window's actions then; one a component binds itself, or
    // one that needs a text focus, keeps its priority.
    KeyBindings.install(this, WHEN_IN_FOCUSED_WINDOW, this);
    editor.bindActions(this);
    runPane.attachActions(this);
    runPane.onLocalResult(this::commandResultAction);
  }

  private SiteTree createSiteTree(WorkspaceToolbar.Mode mode) {
    return new SiteTree(
        site,
        mode,
        new SiteTree.FileActions(
            editor::open,
            this::copySitePath,
            this::selectTreeElement,
            this::selectTreeDeclaration,
            editor::withoutFocus,
            site.isDemo() ? null : folder -> newDesignFile(newDesignFileFolder(folder))),
        this::run);
  }

  private View3dPane createSceneView() {
    return site.isDemo()
        ? new View3dPane(layers, this::notice, DemoScene.home())
        : new View3dPane(layers, this::notice);
  }

  private void configureSceneView(SwitchingScene worldScene) {
    view3d.setName("view3d");
    view3d.attachActions(this);
    // A window with no preferences cannot remember that the hint has done its work, so it would
    // show it at every open; it says nothing instead.
    if (preferences != null)
      view3d.cameraHint(() -> !preferences.viewControlsUsed(), preferences::markViewControlsUsed);
    view3d.onBlockingFinding(this::jumpTo);
    if (site.isDemo()) loadRecordedPreview(worldScene);
  }

  private void connectPlanActions() {
    planPane.attachActions(this);
    planPane.planFindings(this::planFindings);
    planPane.world(this::planInPlace, this::planWorld);
    planPane.records.outOfDate(this::planLate);
    planPane.records.applicable(this::planApplicable);
    planPane.records.onSelection(this::selectStoredPlan, this::openReceipt);
    planPane
        .renders()
        .onOpen((view, image) ->
            camera(() -> {
              view3d.setMode(ViewMode.RENDER);
              view3d.renders().selectRender(view, image);
            }));
    planPane.onApply(id -> planCommand(id, "server.apply"));
    planPane.applied(id -> PlanList.applyOf(siteArtifacts, id));
    planPane.stoppedPartway(id -> PlanList.stoppedPartway(siteArtifacts, id));
    planPane.onRollBack(id -> {
      var receipt = PlanList.applyOf(siteArtifacts, id);
      if (receipt != null) receiptCommand(receipt, "server.rollback");
    });
    planPane.material().onStateChanged(() -> stateChanged.run());
  }

  private ReceiptSummary createReceiptSummary() {
    return new ReceiptSummary(
        id -> receiptCommand(id, "server.rollback"),
        id -> receiptCommand(id, "server.check"),
        id -> {
          if (id.equals(selectedReceiptId)) run("receipt.retry-read");
        });
  }

  private void connectRenderActions() {
    view3d
        .renders()
        .onNextStep(
            () -> run("plan.again"),
            () -> run("file.open-site"),
            Actions.get("engine.settings").name(),
            () -> run("engine.settings"));
    view3d.renders().useSite(site.root());
    view3d.renders().onRender(this::renderPlan);
    view3d.renders().onShowPlan(() -> run("view.plan"));
  }

  private void connectDesignAnnotations() {
    annotations.onChanged(() -> stateChanged.run());
    annotations.selection(this::annotationTarget);
    planPane.designEmpty(() -> lsp.designCurrent() && lsp.elements().isEmpty());
    // A design that is not yet read cannot say an element is gone, so every note counts as found.
    annotations.elementKnown(name ->
        !lsp.designCurrent()
            || lsp.elements().stream().anyMatch(element -> element.name().equals(name)));
    annotations.addressedShape(this::annotationShape);
    annotations.onHistory((name, replay) ->
        editor.rememberHistory(
            name, List.of(Annotations.file(Path.of(""))), replay, () -> {}, null));
  }

  private void connectPreviewAndFindings() {
    marks.onFindingActions(
        () -> run("view.findings"),
        finding ->
            navigateFinding(
                finding.diagnostic() == null
                    ? DiagnosticLocation.from(finding.sourceLocation())
                    : DiagnosticLocation.from(finding.diagnostic()),
                true));
    marks.onShowPlan(() -> run("view.plan"));

    // A demo has no live tile source, so its slice modes use the recorded design cells.
    if (site.isDemo()) {
      var recorded = new DemoSlices();
      view3d.useSlices(recorded);
      preview.onSite(recorded::set);
      view3d.useProfile(new TestProfile());
    }
    preview.onPlanCells(cells -> {
      if (cells == null) view3d.clearPlanCells();
      else view3d.showPlanCells(cells);
    });
    preview.onChange(() -> {
      refreshSliceNotice();
      view3d.updating(PreviewData.updating(lsp));
      if (!site.isDemo()) view3d.refreshDesign(lsp, site.root(), site.designFiles());
      syncDesignState();
    });

    findings.onShown(shown -> {
      marks.findingsShown(shown);
      agentFindings = shown;
    });
    findings.onFindingSelected(marks::findingSelected);
    findings.onShowInView(finding -> camera(() -> marks.showFinding(finding, status::message)));
    marks.onSelect(findings::select);

    // A local site's scene names the cell itself, from its streamer's tiles and its design. The
    // demo's recorded scene is searched the same way.
    if (site.isDemo())
      view3d.pointerCells(ray -> {
        var meshes = layers.meshes();
        Integer cut = view3d.cutLevel();
        // The recorded scene has no design layer of its own to point at.
        return LocalScene.pointerPick(ray, cut, meshes, Optional.empty());
      });
  }

  private LocalScene createLocalScene(SwitchingScene worldScene) {
    return site.isDemo()
        ? null
        : new LocalScene(
            site.root(),
            lsp,
            AssetArchiveStore.forSite(preferences, site.root(), site.name()),
            GameAssets.in(preferences == null ? null : preferences.directory()),
            view3d,
            worldScene,
            LocalScene.Streamers.over(lsp),
            SCENE_PAUSE_MILLIS);
  }

  private void connectLocalScene() {
    if (localScene != null) annotations.picker(localScene::annotationAt);
    if (localScene != null) {
      localScene.attachActions(this);
      localScene.onOpening(status::siteOpening);
      status.onCancelLoading("scene.cancel-loading", () -> run("scene.cancel-loading"));
      // The preview says how loading goes; the status bar takes over only while it is hidden.
      view3d.addHierarchyListener(event -> {
        if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0)
          status.previewHidden(!view3d.isShowing());
      });
      status.previewHidden(!view3d.isShowing());
      localScene.bindSetup(
          () -> startup == null || startup.trusted(),
          () -> startup != null && startup.choosingSnapshot(),
          () -> run("language.trust"),
          () -> run("language.choose-engine"),
          () -> run("server.fetch-world"));
    }
  }

  private ElementInspector createInspector() {
    return new ElementInspector(
        lsp,
        view3d.sliceView(),
        selection,
        new org.assemblyengine.studio.serve.WorkspaceClient(
            site.isDemo()
                ? new org.assemblyengine.studio.demo.RecordedServe(
                    site.root().getParent().getParent().resolve("serve"))
                : org.assemblyengine.studio.serve.ServeChannel.over(lsp)),
        this::applyDesignEdit,
        this::run);
  }

  private void configureInspectorEdits() {
    inspector.trustState(() -> startup == null || startup.trusted());
    inspector.onNamedEdit(editor::applyPrintedEdit);
    inspector.onPreviewSaving(view3d::editSaveProgress);
    var settingsFile = Path.of("settings.ae");
    inspector.onRecoveryNavigation(
        this::jumpTo,
        () -> editor.open(settingsFile),
        () -> java.nio.file.Files.isRegularFile(site.root().resolve(settingsFile)));
  }

  private org.assemblyengine.studio.view3d.HandleLayer createDesignHandles() {
    return new org.assemblyengine.studio.view3d.HandleLayer(
        view3d,
        shapes,
        path ->
            Path.of(path).equals(editor.currentFile()) && !editor.isBusy()
                ? editor.currentText()
                : null,
        inspector::commit);
  }

  private ToolPanel createDrawingTools() {
    return new ToolPanel(
        lsp,
        site.isDemo()
            ? new org.assemblyengine.studio.demo.RecordedServe(
                site.root().getParent().getParent().resolve("serve"))
            : org.assemblyengine.studio.serve.ServeChannel.over(lsp),
        siteActions,
        this,
        view3d,
        path -> {
          if (editor.isBusy()) return null;
          var file = Path.of(path);
          if (file.equals(editor.currentFile())) return editor.currentText();
          if (!lsp.fileVersions().containsKey(path)) return null;
          return editor.editBuffer(file).map(EditorPanel.EditBuffer::text).orElse(null);
        },
        (edit, done) ->
            editor.applyDrawing(
                edit,
                drawingHistoryName(),
                outcome ->
                    done.accept(
                        outcome
                                instanceof
                                org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused
                                    refused
                            ? refused.message()
                            : null)));
  }

  private void bindDrawingFiles() {
    tools.watchDrawingEscape(this);
    tools.openDesignFile(editor::open);
    tools.openDesignFileForDrawing(editor::openForDrawing);
    tools.designFiles(site::designFiles);
  }

  private void connectDrawingAndInspector() {
    inspector.configureShapes(shapes, shapeDrawing);
    inspector.onPickReference((picked, cancelled) -> {
      var names =
          lsp.elements().stream()
              .map(org.assemblyengine.studio.lsp.LanguageServer.Element::name)
              .collect(java.util.stream.Collectors.toUnmodifiableSet());
      return view3d.pickElement("Pick an element.", names::contains, picked, cancelled);
    });
    inspector.elementPictures(this::elementPictures);
    inspector.configureGripFocus(this::previewGripUnavailable);
    inspector.onDesignEdit(this::notice);
    tools.onStateChanged(() -> {
      syncDockShape();
      refreshExtensionAvailability();
    });
    tools.selectedName(selection::current);
    tools.onSelectElement((element, position) -> {
      var file = Path.of(element.file().orElseThrow());
      editor.open(
          file, Math.toIntExact(position.line() + 1), Math.toIntExact(position.character() + 1));
      selection.select(element.id(), file);
    });
    if (localScene != null) {
      localScene.onTilesChanged(() -> {
        if (serverStatus.showingWorldTiles()) serverStatus.updateWorldTiles(completedWorldTiles());
        tools.layer().terrainChanged();
      });
      tools
          .layer()
          .terrain(() ->
              localScene
                  .streamer()
                  .map(org.assemblyengine.studio.view3d.TileStreamer::meshes)
                  .orElseGet(List::of));
    }
    tools.externalJobs(this::hasExtensionJobs, this::cancelExtensionJobs);
    tools.externalJobWaits(this::solveWaitsForCheck);
    tools.activeFile(() -> {
      var file = editor.currentFile();
      if (file == null || !org.assemblyengine.studio.contracts.DesignFiles.acceptsElements(file))
        file = lastElementDesignFile;
      // Engine paths use forward slashes on every platform.
      return file == null
          ? null
          : file.toString().replace(file.getFileSystem().getSeparator(), "/");
    });
  }

  private DesignMessages createDesignMessages() {
    return new DesignMessages(
        inspector,
        view3d::designMessage,
        lsp,
        editor,
        selection,
        this::runAt,
        this::stopsFor,
        this::showStopInView,
        finding -> navigateFinding(finding.diagnostic(), true));
  }

  private void connectInspectorMessagesAndSelection() {
    messages.onShowFinding(finding -> camera(() -> marks.showFinding(finding, status::message)));
    messages.onSnapshotWorld(
        this::siteSnapshotWorld,
        () ->
            canFetchForTest != null
                ? canFetchForTest.getAsBoolean()
                : unavailableReason("server.fetch-world") == null,
        () -> run("server.fetch-world"));
    if (!site.isDemo())
      messages.onNewDesignFile(
          (suggested, finding) -> askMoveBlock(finding, suggested, null, seen(finding), null),
          file -> site.designFiles().contains(file),
          this::moveBlockTo);
    inspector.onMemberWritten(this::memberWritten);
    inspector.onAddressChanged(() -> {
      messages.refresh();
      if (memory != null) memory.changed();
    });
    findings.present(messages::finding);

    inspector.onMembers(selected -> {
      if (selected == null) handles.show(null, null, true);
      else handles.show(selected.target(), selected.members(), selected.readOnly());
      restoreSiteAddress(selected);
      tools.select(selected);
      syncSolveOwners(selected);
      syncDockShape();
      messages.refresh();
      syncInlineFinding();
      applyShownAddress();
      if (selected != null && pendingAddressAction != null) {
        var pending = pendingAddressAction;
        // The member callback updates geometry before the Inspector has installed the rows.
        SwingUtilities.invokeLater(() -> finishAddressAction(pending, selected));
      }
    });
    // A reload of the members rebuilds the shapes, and a decision's address returns with them.
    shapes.listen((model, source) -> applyShownAddress());
  }

  private void connectSolverJobReporting() {
    tools
        .session()
        .onJobStarted((start, solver) ->
            proposals.jobStarted(start.started().job(), solver.component(), start.binding()));
  }

  private AgentPanel createAgent(WorkspaceToolbar.Mode mode) {
    return new AgentPanel(
        mode,
        this,
        preferences,
        site.root(),
        this::saveForAgent,
        this::agentContext,
        () -> this.engines.current().map(engine -> engine.executable()),
        proposals);
  }

  private void connectAgentAndSiteEdits() {
    editor.diskOwnedElsewhere(this::agentWriting);
    // What the editor writes for an accepted proposal, a restored checkpoint, an undo or a fix
    // is said to an open Apply form by the editor, without waiting for the watcher.
    editor.onSiteWritten(() -> reviewedSiteChanged(true));
    editor.onSiteFilesChanged(this::refreshSiteFiles);
    agent.annotations(annotations);
  }

  private void registerWorkspacePanes() {
    WorkspacePanes.register(
        panes,
        tree,
        editor,
        runPane,
        inspector,
        agent,
        view3d,
        proposals.pane(),
        planPane,
        annotations,
        findings.pane(this::revealFindings));
  }

  private void bindDockEvents() {
    returnFromDrawerOnEscape(panes);
    dock.component()
        .addComponentListener(
            new java.awt.event.ComponentAdapter() {
              @Override
              public void componentResized(java.awt.event.ComponentEvent event) {
                fitInspectorPin();
              }
            });
  }

  private void connectAgentStatus() {
    agent.onChange(() -> {
      if (!disposed) {
        inspector.refreshDrawingAvailability();
        fillAgentStatus();
        refreshCommandAvailability();
      }
      stateChanged.run();
    });
  }

  private void restoreLayoutAndBindWindowActions() {
    if (!site.isDemo()) this.engines.bindSettings(() -> run("engine.settings"));
    restorePaneSizes();
    restorePendingOperation();
    restoreInspectorPin();
    registerComparisonCommand(PlanComparisonBrowser.SWAP, "Swap compared plans");
    registerComparisonCommand(PlanComparisonBrowser.RENDER, "Render the destination plan…");
    registerComparisonCommand(PlanComparisonBrowser.APPLY, "Review applying the destination plan…");
    DockActions.register(
        siteActions,
        panes,
        dock,
        dock.arrangementStore(workspaceLayouts()),
        this::status,
        this::arrangementChanged);
    dock.onArrangementChanged(this::arrangementChanged);
    view3d.sliceView().bindActions(this);
  }

  private void assembleWorkspaceChrome() {
    dock.configureToolbar(toolbar);
    toolbar.onDrawingToolsChanged(this::syncDesignState);
    view3d.previewTools(dock.previewTools(toolbar));
    var header = new StudioPanel(new BorderLayout());
    header.add(toolbar, BorderLayout.NORTH);
    extensionNotices.setLayout(
        new javax.swing.BoxLayout(extensionNotices, javax.swing.BoxLayout.Y_AXIS));
    StudioTheme.bg(extensionNotices, "warning-bg");
    extensionNotices.setVisible(false);
    FocusReturn.install(extensionNotices);
    header.add(extensionNotices, BorderLayout.SOUTH);
    add(header, BorderLayout.NORTH);
    add(dock.component(), BorderLayout.CENTER);
    add(status, BorderLayout.SOUTH);
    fillStatus();
  }

  private void openAndObserveEditorFiles() {
    if (site.isDemo()) {
      for (var file : STARTING_FILES) {
        editor.open(
            file,
            file.equals(STARTING_FILES.getLast()) ? STARTING_LINE : 1,
            file.equals(STARTING_FILES.getLast()) ? STARTING_COLUMN : 1);
      }
    } else {
      if (restorable.open().isEmpty()) editor.open(Path.of("site.ae"));
    }
    editor.onStateChanged(() -> {
      tree.setDirtyFiles(editor.dirtyFiles());
      view3d.clearObsoleteEditRetry();
      var versions = lsp.fileVersions();
      if (!versions.equals(formVersions)) {
        formVersions = versions;
        view3d.updating(PreviewData.updating(lsp));
        inspector.refreshFromLanguage();
      }
      proposals.fileOperationsChanged();
      stateChanged.run();
      refreshCommandAvailability();
    });
  }

  private void scheduleLanguageStartupAndSiteRestore() {
    // Before the language service starts, so the forms of a site nobody has trusted have it too.
    if (!site.isDemo()) this.engines.locate();
    if (startup != null) {
      startup.onChange(this::serverChanged);
      // After the window is shown, so a question has a window to sit over.
      SwingUtilities.invokeLater(startup::begin);
    }
    // After the window is built and the 3D view exists.
    if (memory != null) SwingUtilities.invokeLater(this::restoreSiteState);
  }

  private ExtensionWorkspace createLocalExtensions() {
    return preferences != null && !site.isDemo()
        ? new ExtensionWorkspace(site.root(), preferences.directory(), selection, lsp, this)
        : null;
  }

  private void recoverCheckpointsThenStartExtensions() {
    // Register the extension watcher only after checkpoint recovery has finished moving site files.
    // Both can run off the event thread, but watcher registration enumerates the site directory.
    SwingUtilities.invokeLater(() ->
        proposals.begin(() -> {
          if (extensions != null) extensions.start();
        }));
  }

  private void watchWorkspaceInputs() {
    // Opening the site already chose from what earlier fetches stored.
    for (var entry : localCommandRuns.history(site.root(), "fetchWorld"))
      if (!entry.running()) followedFetches.add(entry.id);
    localCommandRuns.subscribeHistory(localHistoryChanged);
    runPane.refreshLocalRuns(localCommandRuns.backgroundRuns(site.root()));
    unsubscribeMutations = mutationRuns.onCompletion(this::commandsChanged);
    unsubscribeOperations =
        operations.onAvailabilityChanged(() -> {
          if (disposed) return;
          proposals.fileOperationsChanged();
          for (var listener : List.copyOf(availabilityListeners)) listener.run();
        });
    if (!site.isDemo()) startArtifactWatcher();
    refreshArtifacts();
  }

  private void startArtifactWatcher() {
    var failed = new boolean[1];
    Thread.ofVirtual()
        .name("open-artifact-watcher")
        .start(() -> {
          try {
            var opened =
                new ArtifactWatcher(
                    site.root(),
                    failure -> {
                      failed[0] = true;
                      artifactWatchFailed(failure);
                    });
            SwingUtilities.invokeLater(() -> {
              if (disposed || failed[0] || siteWatchingOff) opened.close();
              else {
                artifactWatcher = opened;
                opened.onDesignChange(proposals::designFileChanged);
                unsubscribeArtifacts = opened.onChange(this::siteFilesChanged);
              }
            });
          } catch (java.io.IOException failure) {
            SwingUtilities.invokeLater(() -> artifactWatchFailed(failure));
          }
        });
  }

  org.assemblyengine.studio.api.Jobs.OwnedJob startExtensionJob(
      ExtensionJobs jobs, org.assemblyengine.studio.api.Jobs.Request request) {
    var started = jobs.start(request);
    proposals.solveStarted();
    return started;
  }

  private boolean siteWatchingOff;

  /// Stops the watcher, so a test sees what Studio does about a file it wrote without the watcher's
  /// later word on the same file.
  void stopWatchingSiteForTest() {
    siteWatchingOff = true;
    if (artifactWatcher == null) return;
    unsubscribeArtifacts.run();
    artifactWatcher.close();
    artifactWatcher = null;
  }

  private void artifactWatchFailed(Exception failure) {
    if (disposed) return;
    if (artifactWatcher != null) {
      unsubscribeArtifacts.run();
      artifactWatcher.close();
      artifactWatcher = null;
    }
    String text = "Studio can’t watch for changes to site files.";
    status.persistentProblem(
        text,
        "status.details",
        "Details",
        () ->
            showWorkspaceDetails(
                "Site file watching",
                text,
                failureText(failure),
                "file.refresh-site",
                "Refresh site files",
                () -> run("file.refresh-site")));
  }

  private String agentContext() {
    var eye = view3d.camera();
    var used = usedInputs();
    var file = editor.currentFile();
    return new org.assemblyengine.studio.agent.AgentContext(
            selection.current() == null ? "" : selection.current(),
            file == null
                ? ""
                : (file.isAbsolute() ? site.root().relativize(file) : file).toString(),
            List.of(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance()),
            agentFindings.stream()
                .map(f -> f.severity() + " " + f.code() + " " + f.place() + ": " + f.message())
                .toList(),
            org.assemblyengine.studio.proposal.Annotations.file(site.root()).toString(),
            // A fetch stores several snapshots, such as the whole site and its tiles. The agent is
            // told the one the site uses, so a plan it makes is made from what Studio checks.
            used.snapshot(),
            used.registry())
        .text();
  }

  /// The remembered tabs whose files are still in the site, so a deleted file is not opened.
  private SiteState.Tabs existing(SiteState.Tabs saved) {
    var open =
        saved.open().stream()
            .filter(tab -> java.nio.file.Files.isRegularFile(site.root().resolve(tab.file())))
            .toList();
    return new SiteState.Tabs(open, saved.active());
  }

  /// Puts back what the site was last showing: the camera and its options, the layers and the
  /// files, and then starts remembering what changes.
  private void restoreSiteState() {
    if (disposed) return;
    var saved = memory.saved();
    var view = saved.view();
    if (view != null) {
      siteSelectionToRestore = view.selection();
      siteCaretToRestore =
          restorable.open().stream()
              .filter(tab -> tab.file().equals(restorable.active()))
              .findFirst()
              .orElse(null);
      restoreView(view);
    } else if (saved.region() != null && localScene != null) {
      // A site whose region was fetched and whose view was never saved has not been looked at yet,
      // so it opens on its world.
      dock.focusPane("view3d");
    }
    restoreLayers(saved.layers());

    view3d.onCameraChange(camera -> memory.changed());
    view3d.onModeChange(memory::changed);
    view3d.onOptionChange(memory::changed);
    view3d.sliceView().onViewChange(memory::changed);
    view3d.sliceView().onPan(memory::changed);
    editor.onPlaceChanged(memory::changed);
    memory.begin(this::rememberedState);
    editor.restore(
        restorable,
        () -> {
          restoreSiteElement();
          memory.changed();
        });
  }

  private void restoreSiteElement() {
    var saved = siteSelectionToRestore;
    if (saved == null || editor.restoring() || !lsp.designCurrent()) return;
    if (lsp.elements().stream()
        .noneMatch(element ->
            element.name().equals(saved.element()) && element.path().equals(saved.file()))) {
      siteSelectionToRestore = null;
      editor.refresh(selection.current() == null);
      return;
    }
    selection.select(saved.element(), Path.of(saved.file()));
    restoreSiteAddress(inspector.currentMembers());
  }

  private void restoreSiteAddress(ElementInspector.MemberSelection members) {
    var saved = siteSelectionToRestore;
    if (saved == null
        || members == null
        || !saved.element().equals(members.members().element().name())
        || !saved.file().equals(members.target().path())) return;
    siteSelectionToRestore = null;
    var part =
        saved.member() == null ? null : new ShapeId(saved.member(), saved.row(), saved.field());
    if (part == null || shapes.contains(part)) shapes.select(part, this);
  }

  private SiteState.Selection rememberedSelection() {
    if (siteSelectionToRestore != null) return siteSelectionToRestore;
    var name = selection.current();
    if (name == null) return null;
    var chosenPath = selection.file();
    var file =
        chosenPath == null
            ? lsp.elements().stream()
                .filter(element -> name.equals(element.name()))
                .map(LanguageServer.Element::path)
                .findFirst()
                .orElse(null)
            : chosenPath.toString().replace(chosenPath.getFileSystem().getSeparator(), "/");
    var part = inspector.currentAddress();
    try {
      return new SiteState.Selection(
          file,
          name,
          part == null ? null : part.member(),
          part == null ? -1 : part.row(),
          part == null ? null : part.field());
    } catch (IllegalArgumentException outsideSite) {
      return null;
    }
  }

  private Optional<Annotations.Target> annotationTarget() {
    var element = selection.current();
    if (element == null) return Optional.empty();
    var file =
        Optional.ofNullable(selection.file())
            .map(path -> path.toString().replace(path.getFileSystem().getSeparator(), "/"))
            .or(() ->
                lsp.elements().stream()
                    .filter(candidate -> candidate.name().equals(element))
                    .findFirst()
                    .map(LanguageServer.Element::path));
    var selected = inspector.currentMembers();
    var part = inspector.currentAddress();
    var address =
        part != null && selected != null && selected.members().element().name().equals(element)
            ? Optional.of(
                new Annotation.MemberAddress(part, MemberNames.address(selected.members(), part)))
            : Optional.<Annotation.MemberAddress>empty();
    return Optional.of(new Annotations.Target(element, file, address));
  }

  private Optional<ElementShapes.Shape> annotationShape() {
    var part = inspector.currentAddress();
    return part != null && shapes.current().filter(part::equals).isPresent()
        ? shapes.currentShape()
        : Optional.empty();
  }

  /// Profile data is supplied for the session, so it is not assumed to exist on reopen.
  private static ViewMode viewMode(String name) {
    try {
      var mode = ViewMode.valueOf(name);
      return mode == ViewMode.PROFILE ? null : mode;
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }

  /// What the window shows now, written over what was remembered of it.
  private SiteState withCurrentView(SiteState base) {
    var now = view3d.camera();
    // Do not stamp an unframed default with the new generation while terrain is still loading.
    var eye =
        view3d.rememberCamera()
            ? new SiteState.Camera(
                now.x(), now.y(), now.z(), now.yaw(), now.pitch(), now.distance())
            : null;
    var view =
        new SiteState.View(
            eye,
            eye == null ? null : SiteState.View.FRAMING_GENERATION,
            view3d.mode().name(),
            view3d.isSeeThrough(),
            view3d.cutLevel(),
            view3d.rememberSlice(SchematicView.Mode.PLAN),
            view3d.rememberSlice(SchematicView.Mode.ELEVATION),
            rememberedSelection());
    var layerState =
        new SiteState.Layers(
            localScene == null || localScene.worldShown(),
            localScene == null || localScene.designShown(),
            marks.planVisible(),
            marks.findingsVisible(),
            layers.review().isVisible());
    return base.withView(view).withLayers(layerState);
  }

  private SiteState rememberedState(SiteState base) {
    // Until every remembered file is open, the live list is shorter than the one saved.
    var tabs = editor.restoring() || editor.opening() ? memory.saved().tabs() : editor.places();
    return withCurrentView(base).withTabs(tabs).withWindow(rememberedWindow(base));
  }

  private SiteState.Window rememberedWindow(SiteState base) {
    if (windowBounds == null) return base.window();
    var now = WindowPlacement.remembered(windowBounds.get(), screens.get());
    // A window minimized or off every screen keeps the place it last had on one.
    return now == null ? base.window() : now;
  }

  /// Where this site's window opens on `available` screens: where it last was, kept on the screen
  /// it was on, or null for the default placement when it has no saved place or that screen is
  /// gone.
  java.awt.Rectangle savedWindowBounds(List<WindowPlacement.Screen> available) {
    return memory == null ? null : WindowPlacement.restored(memory.saved().window(), available);
  }

  /// From now on the site's state saves where the window is: `bounds` reads the window's bounds, or
  /// null while it has none to keep, such as while minimized, and `available` the screens.
  void windowPlaced(
      java.util.function.Supplier<java.awt.Rectangle> bounds,
      java.util.function.Supplier<List<WindowPlacement.Screen>> available) {
    windowBounds = bounds;
    screens = available;
    windowChanged();
  }

  /// The window moved or changed size.
  void windowChanged() {
    if (memory != null && windowBounds != null) memory.changed();
  }

  /// Puts the demo's recorded snapshot fetch in the Run pane, so the pane shows a finished run
  /// before anything has been run. The recording follows the Engine's event shapes; the command is
  /// previewed as a real fetch of the demo site would be, with a stand-in path for `ae` and for the
  /// servers file, which is never in the site.
  private void replayRecordedFetch() {
    site.recordedEvents("fetch-snapshot")
        .ifPresent(lines -> {
          var command =
              FetchSnapshot.invocation(
                  Path.of("/usr/local/bin/ae"),
                  site.root(),
                  Path.of(System.getProperty("user.home"), ".config/assembly/servers.json"),
                  "main",
                  "minecraft:overworld",
                  0,
                  0,
                  2,
                  2);
          runLog.record("Fetch world snapshot", command.preview(), lines);
        });
  }

  @Override
  public List<String> viewPaneActions() {
    return panes.viewActions();
  }

  /// The editor, preview and inspector share one selection. Historical plan cells do not select
  /// live source elements.
  private void linkSelection() {
    editor.onSelectedFileChanged(file -> {
      if (file != null && org.assemblyengine.studio.contracts.DesignFiles.acceptsElements(file))
        lastElementDesignFile = file;
      if (selection.current() == null) tree.selectFile(file);
      syncInlineFinding();
    });
    editor.onElementAtCaret(name -> {
      if (preview.isPlanShowing()) return;
      var file = editor.currentFile();
      if (siteSelectionToRestore != null) {
        var saved = siteCaretToRestore;
        if (editor.restoring()
            || saved != null
                && Path.of(saved.file()).equals(file)
                && saved.line() == editor.caretLine()
                && saved.column() == editor.caretColumn()) return;
        siteSelectionToRestore = null;
      }
      if (name == null && file != null) name = tree.declarationAt(file, editor.caretLine() - 1);
      // Keep the selection while editing its source if the retained element ranges cannot
      // locate the caret. A different file or a closed tab is not a source repair.
      if (name == null && file != null && file.equals(selection.file()) && sourceUnsettled(file))
        return;
      selection.select(name, name == null ? null : file);
    });
    selection.onChange(name -> {
      if (siteSelectionToRestore != null
          && (!siteSelectionToRestore.element().equals(name)
              || !Path.of(siteSelectionToRestore.file()).equals(selection.file())))
        siteSelectionToRestore = null;
      if (memory != null) memory.changed();
      clearSolveOwners();
      shapes.clear();
      var extent =
          lsp.elements().stream()
              .filter(e -> e.name().equals(name))
              .map(LanguageServer.Element::box)
              .filter(java.util.Objects::nonNull)
              .findFirst()
              .orElse(null);
      view3d.selectElement(name, extent);
    });
    selection.onChange(
        name -> tree.selectElement(name, name == null ? editor.currentFile() : selection.file()));
    view3d.onElementPick(name -> {
      if (preview.isPlanShowing()) return;
      siteSelectionToRestore = null;
      selection.select(name);
      if (name != null) revealSelectedElement(name);
    });
    // Scene picks follow the same selection path as slice picks.
    if (localScene != null) localScene.bindSelection(selection, this::revealSelectedElement);
    selection.forExtension(lsp).listen(unused -> syncNeedsSolve());
  }

  private void revealSelectedElement(String name) {
    inspector.showElementTab();
    editor.reveal(name);
  }

  /// The title of the window around this workspace: the site, then the file being edited.
  public String title() {
    var file = editor.currentFile();
    return site.name() + (file == null ? "" : " · " + file);
  }

  /// Starts keyboard focus in the editor, not on the first button of the toolbar.
  void focusEditor() {
    editor.focusText();
  }

  @Override
  public java.awt.Window actionWindow() {
    return SwingUtilities.getWindowAncestor(this);
  }

  @Override
  public boolean hasOpenTab() {
    return editor.currentFile() != null;
  }

  @Override
  public boolean isTextEditLocked(java.awt.Component focused) {
    var selected = editor.selectedEditor();
    return selected != null && selected.area() == focused && editor.isBusy();
  }

  @Override
  public boolean isActionSelected(String id) {
    return switch (id) {
      case "view.workspace-labels", "view.preview-labels" ->
          dock != null && dock.sidebarSelected(id);
      case "app.reopen-sites" -> preferences == null || preferences.reopenSitesAtStartup();
      case "view.soft-wrap-source" -> editor.softWrap();
      case "view.pin-inspector" -> inspectorPinned();
      case "scene.toggle-world" -> localScene != null && localScene.worldShown();
      case "scene.toggle-design" -> localScene != null && localScene.designShown();
      case "scene.toggle-plan" -> marks.planVisible();
      case "scene.toggle-findings" -> marks.findingsVisible();
      case "scene.toggle-outlines" -> view3d.outlinesShown();
      case "scene.mode-3d" -> view3d.mode() == ViewMode.SCENE;
      case "scene.mode-plan" -> view3d.mode() == ViewMode.PLAN;
      case "scene.mode-elevation" -> view3d.mode() == ViewMode.ELEVATION;
      case "scene.mode-render" -> view3d.mode() == ViewMode.RENDER;
      case "scene.mode-profile" -> view3d.mode() == ViewMode.PROFILE;
      default -> false;
    };
  }

  private final List<Runnable> availabilityListeners = new ArrayList<>();

  @Override
  public Runnable onAvailabilityChanged(Runnable listener) {
    availabilityListeners.add(listener);
    return () -> availabilityListeners.remove(listener);
  }

  /// Native docking changes also update the window menu.
  private void arrangementChanged() {
    if (disposed) return;
    for (var listener : List.copyOf(availabilityListeners)) listener.run();
  }

  private void toggleSourceSoftWrap() {
    setSourceSoftWrap(!editor.softWrap());
  }

  private void setSourceSoftWrap(boolean enabled) {
    try {
      if (preferences != null) preferences.setSourceSoftWrap(site.root(), enabled);
      editor.setSoftWrap(enabled);
      status.clearProblem("view.soft-wrap-source");
      arrangementChanged();
    } catch (java.io.IOException failure) {
      showWorkspaceProblem(
          "view.soft-wrap-source",
          "Wrap source text",
          "Studio couldn’t save your text wrapping setting.",
          failure,
          () -> setSourceSoftWrap(enabled));
    }
  }

  private void toggleReopenSites() {
    try {
      preferences.setReopenSitesAtStartup(!preferences.reopenSitesAtStartup());
      arrangementChanged();
    } catch (java.io.IOException failure) {
      showWorkspaceProblem(
          "app.reopen-sites",
          "Reopen sites at startup",
          "Studio couldn’t save your startup setting.",
          failure,
          this::toggleReopenSites);
    }
  }

  private void restorePaneSizes() {
    var store = LayoutStore.forSite(preferences, site.root(), site.name());
    if (store.file() == null) return;
    var original = dock.sizes();
    new org.assemblyengine.studio.lifecycle.BackgroundRead<>(
            org.assemblyengine.studio.lifecycle.BackgroundRead.readers(),
            java.time.Duration.ofSeconds(10),
            store::readSizes)
        .result()
        .whenCompleteAsync(
            (sizes, failure) -> {
              if (!disposed && failure == null && original.equals(dock.sizes())) dock.sizes(sizes);
            },
            SwingUtilities::invokeLater);
  }

  private void syncInlineFinding() {
    var active = editor.selectedEditor();
    if (inlineEditor != null
        && (inlineEditor != active || !lsp.diagnostics().contains(inlineFinding.diagnostic()))) {
      inlineEditor.hideCard();
      inlineEditor = null;
      inlineFinding = null;
    }
    if (active == null) return;
    var byLine = new HashMap<Integer, Findings.Finding>();
    String path = active.file().toString();
    int lines = active.area().getLineCount();
    for (var finding : findings.live()) {
      var diagnostic = finding.diagnostic();
      int line = diagnostic.line();
      if (!diagnostic.positioned() || !path.equals(diagnostic.file()) || line < 0 || line >= lines)
        continue;
      byLine.merge(
          line, finding, (first, next) -> !first.isError() && next.isError() ? next : first);
    }
    var lineMarks = new HashMap<Integer, FindingMark>();
    byLine.forEach((line, finding) -> {
      var icon =
          Icons.get(
              SeverityStyle.iconName(finding),
              StudioTheme.px("icon-sm"),
              SeverityStyle.textToken(finding));
      String title = messages.title(finding);
      lineMarks.put(
          line,
          new FindingMark(
              FindingCopy.inlineTitle(finding, title),
              FindingCopy.plain(title),
              icon,
              () -> openFinding(finding)));
    });
    active.findingMarks(lineMarks);
  }

  private void showInline(Findings.Finding f) {
    var active = editor.selectedEditor();
    var d = f.diagnostic();
    if (active == null || !active.file().toString().equals(d.file())) return;
    if (inlineEditor != null && inlineEditor != active) inlineEditor.hideCard();
    inlineFinding = f;
    inlineEditor = active;
    var card = new FindingCard(messages.finding(f), () -> run("finding.close"));
    card.bindFindingKeys(this::run);
    active.showCard(d.line(), card, true);
  }

  private void openFinding(Findings.Finding f) {
    if (f.diagnostic() == null) {
      navigateFinding(DiagnosticLocation.from(f.sourceLocation()), true);
      return;
    }
    var target = DiagnosticLocation.from(f.diagnostic());
    if (target.isEmpty()) {
      status.message("This finding has no usable location in a design file.");
      return;
    }
    editor.openDiagnostic(
        target.get(),
        result -> {
          if (result == EditorPanel.DiagnosticNavigation.OPENED
              && lsp.diagnostics().contains(f.diagnostic())) {
            status.message(null);
            if (dock.bottomExpanded()) dock.toggleBottom();
            showInline(f);
          } else status.message("This finding’s location is no longer available.");
        });
  }

  private void showFindingRun(LocalCommandRuns.Entry entry) {
    if (entry != null) runPane.showLocalRun(entry);
    run("view.runs");
  }

  /// The commands that stream their events into the Run pane.
  public RunLog runLog() {
    return runLog;
  }

  public SchematicView previewSlice() {
    return view3d.sliceView();
  }

  PreviewData previewData() {
    return preview;
  }

  /// Puts the caret on an element's block, which selects it in the preview too.
  public void reveal(String element) {
    editor.reveal(element);
  }

  private void selectTreeElement(LanguageServer.Element element) {
    if (!editor.reveal(element)) {
      status.message("Studio couldn’t go to " + element.name() + " in its design file.");
      return;
    }
    siteSelectionToRestore = null;
    if (preview.isPlanShowing()) clearInspectedPlan();
    if (view3d.mode() == ViewMode.RENDER || view3d.mode() == ViewMode.PROFILE)
      view3d.setMode(ViewMode.SCENE);
    selection.select(element.name(), Path.of(element.path()));
    inspector.showElementTab();
  }

  private void selectTreeDeclaration(SiteTree.Declaration declaration) {
    editor.open(declaration.file(), declaration.first() + 1, 1);
    if (preview.isPlanShowing()) clearInspectedPlan();
    selection.select(declaration.name(), declaration.file());
    inspector.showElementTab();
  }

  private String newDesignFileUnavailableReason() {
    if (site.isDemo()) return "Creating a design file requires a local site.";
    if (editor.isBusy()) return "Wait for the current file operation.";
    // A file that appears during a turn or an open review would be counted as the agent's change.
    if (agentWriting()) return "Wait for the agent to finish before creating a design file.";
    if (proposals != null && proposals.isOpen())
      return "Finish the open review before creating a design file.";
    return null;
  }

  /// The start of a name for a new design file made from a Site tree row in `folder`, or empty when
  /// the row is in the site folder or in a folder that holds no design files, such as `data`.
  private static String newDesignFileFolder(Path folder) {
    if (folder == null) return "";
    var prefix = folder.toString().replace('\\', '/') + "/";
    return org.assemblyengine.studio.documents.NewDesignFile.spelled(prefix + "name")
            instanceof org.assemblyengine.studio.documents.NewDesignFile.Accepted
        ? prefix
        : "";
  }

  /// Asks for the name of a new design file, creates it empty and opens it.
  ///
  /// @param suggested the name the dialog starts from: empty, a folder ending in `/`, or a name
  private void newDesignFile(String suggested) {
    newDesignFile(suggested, editor::open);
  }

  /// A06: a design file the builder names, holding one small element inside the site, so a first
  /// plan has cells to show. The builder sees and saves it as any other design file.
  private void addExampleDesign() {
    newDesignFile(
        "example.ae",
        file -> {
          var path = site.root().resolve(file);
          try {
            // Only the empty file just made is filled; one that gained text meanwhile is kept.
            if (java.nio.file.Files.size(path) == 0)
              java.nio.file.Files.writeString(
                  path,
                  exampleDesign(
                      SnapshotExtent.readSiteBounds(site.root()).orElse(null), view3d::surface),
                  java.nio.file.StandardOpenOption.WRITE);
          } catch (java.io.IOException unwritten) {
            status.message(
                "Studio made " + file + " but couldn't add the example. Write a design there.");
          }
          editor.open(file);
        });
  }

  /// A five by five stone floor in the site's lowest corner, kept inside the site's bounds. A 5 by
  /// 5 floor in the middle of the site, resting on the ground where the 3D view has the world: the
  /// bottom of the site bounds is usually far below where anyone builds.
  static String exampleDesign(
      SnapshotExtent.SiteBounds bounds,
      java.util.function.BiFunction<Long, Long, Integer> surface) {
    long x = 0, y = 0, z = 0, maxX = 4, maxZ = 4;
    if (bounds != null) {
      x = Math.max(bounds.min().x(), Math.floorDiv(bounds.min().x() + bounds.max().x(), 2) - 2);
      z = Math.max(bounds.min().z(), Math.floorDiv(bounds.min().z() + bounds.max().z(), 2) - 2);
      maxX = Math.min(x + 4, bounds.max().x());
      maxZ = Math.min(z + 4, bounds.max().z());
      // Above the highest ground under the whole floor, so every cell it writes was air and no
      // block standing on the terrain loses its support.
      Integer ground = null;
      for (long cx = x; cx <= maxX; cx++)
        for (long cz = z; cz <= maxZ; cz++) {
          Integer top = surface.apply(cx, cz);
          if (top != null && (ground == null || top > ground)) ground = top;
        }
      y =
          ground == null
              ? bounds.min().y()
              : Math.max(bounds.min().y(), Math.min(bounds.max().y(), ground + 1L));
    }
    return "# An example to start from. Change it, or delete this file when you have your own.\n"
        + "cells example_floor {\n"
        + "  box = { min = ["
        + x
        + ", "
        + y
        + ", "
        + z
        + "] max = ["
        + maxX
        + ", "
        + y
        + ", "
        + maxZ
        + "] }\n"
        + "  block = \"minecraft:stone\"\n"
        + "}\n";
  }

  /// Moves the block a finding is about to a design file, then opens that file. The finding's file
  /// keeps the change in its tab, where it can be undone or saved like any edit. How the builder
  /// saw a finding when they asked to move its block: whether a check was in flight, and the
  /// version of its file. Making the design file can start a check of its own, so the move compares
  /// with this and not with whether the engine is checking when it runs.
  private record Seen(boolean checking, Integer version) {}

  private Seen seen(LanguageServer.Diagnostic finding) {
    return new Seen(lsp.checkingDesign(), lsp.fileVersions().get(finding.file()));
  }

  /// Moves a block to a design file the site has. With nothing unsaved in either file the move
  /// simply runs; otherwise, or when it is refused, the dialog says why and offers it again.
  private void moveBlockTo(Path file, LanguageServer.Diagnostic finding) {
    if (disposed) return;
    var seen = seen(finding);
    var unsaved = editor.unsavedBeforeMove(List.of(Path.of(finding.file()), file));
    if (unsaved != null) {
      askMoveBlock(finding, "", file, seen, null);
      return;
    }
    moveBlock(
        finding,
        file,
        false,
        false,
        seen,
        reason -> askMoveBlock(finding, "", file, seen, reason),
        notSaved -> {});
  }

  /// Opens the Move block dialog: for a new design file when `existing` is null.
  ///
  /// @param problem why an earlier try did not move the block, or null
  private void askMoveBlock(
      LanguageServer.Diagnostic finding,
      String suggested,
      Path existing,
      Seen seen,
      String problem) {
    if (disposed) return;
    var open = newDesignFileOpen;
    var window = open == null ? null : open.dialog();
    if (open != null && !open.dismissed() && (window == null || window.isDisplayable())) {
      if (window != null) window.toFront();
      return;
    }
    var from = Path.of(finding.file());
    var unsaved =
        editor.unsavedBeforeMove(existing == null ? List.of(from) : List.of(from, existing));
    moveBlockAsk.ask(
        new MoveBlockRequest(suggested, existing, unsaved, problem),
        existing == null ? this::newDesignFileUnavailableReason : () -> null,
        editor::siteIo,
        (file, refused, moved) ->
            moveBlock(finding, file, existing == null, true, seen, refused, moved));
  }

  /// What the Move block dialog is opened with.
  ///
  /// @param existing the design file the block goes to, or null when a new one is named
  /// @param unsaved the sentence that says which files have unsaved edits, or null
  /// @param problem why an earlier try did not move the block, or null
  record MoveBlockRequest(String suggested, Path existing, String unsaved, String problem) {}

  /// How the Move block dialog is shown, which a test replaces to answer without a window.
  interface MoveBlockAsk {
    void ask(
        MoveBlockRequest request,
        java.util.function.Supplier<String> blocked,
        NewDesignFileDialog.Io io,
        NewDesignFileDialog.Mover mover);
  }

  private MoveBlockAsk moveBlockAsk = this::showMoveBlock;

  private void showMoveBlock(
      MoveBlockRequest request,
      java.util.function.Supplier<String> blocked,
      NewDesignFileDialog.Io io,
      NewDesignFileDialog.Mover mover) {
    var dialog =
        NewDesignFileDialog.moveScaffold(
            site.root(),
            request.suggested(),
            request.existing(),
            request.unsaved(),
            request.problem(),
            blocked,
            io,
            mover);
    newDesignFileOpen = dialog;
    // Showing returns when the dialog closes. Until then it is found through the field.
    dialog.showModal(this, "Move block");
    if (dialog.dismissed() && newDesignFileOpen == dialog) newDesignFileOpen = null;
  }

  void moveBlockAskForTest(MoveBlockAsk ask) {
    moveBlockAsk = ask;
  }

  /// Runs the move and opens the file the block went to.
  ///
  /// @param create whether the move makes the file
  /// @param saveUnsaved whether the builder agreed that unsaved edits are saved with the move
  /// @param refused hears why nothing was moved
  /// @param moved hears once the block is in the file: null, or why the files aren't all saved
  private void moveBlock(
      LanguageServer.Diagnostic finding,
      Path file,
      boolean create,
      boolean saveUnsaved,
      Seen seen,
      Consumer<String> refused,
      Consumer<String> moved) {
    if (disposed) return;
    var notSaved = new String[1];
    var moving = blockName(finding);
    editor.moveBlock(
        finding,
        file,
        create,
        saveUnsaved,
        () ->
            seen.checking()
                || !java.util.Objects.equals(
                    seen.version(), lsp.fileVersions().get(finding.file())),
        reason -> refused.accept("Studio didn't move the block. " + reason),
        reason -> notSaved[0] = reason,
        outcome -> {
          if (outcome instanceof WorkspaceEditApplier.Refused no) {
            refused.accept("Studio couldn't move the block. " + no.message());
            return;
          }
          if (create) listDesignFile(file);
          if (moving != null) {
            movedBlocks.put(moving, sitePath(file.toString()));
            // The engine may report the block where it went already, as it keeps the elements of
            // its last good check while site.ae has the block it refuses.
            noteNewElements();
          }
          lsp.watchedFilesChanged();
          if (notSaved[0] != null) status.message(notSaved[0]);
          moved.accept(notSaved[0]);
          editor.open(file);
          if (create) refreshArtifacts();
        });
  }

  /// As above, and then hands the new file to `created` in place of opening it.
  private void newDesignFile(String suggested, Consumer<Path> created) {
    // The dialog blocks this window's input and not every way the command is run: a finding's
    // repair, an extension or the agent can ask again. Two dialogs could each make a file, so
    // the one that is open is brought forward.
    var open = newDesignFileOpen;
    var window = open == null ? null : open.dialog();
    if (open != null && !open.dismissed() && (window == null || window.isDisplayable())) {
      if (window != null) window.toFront();
      return;
    }
    var reason = newDesignFileUnavailableReason();
    if (reason != null) {
      status.message(reason);
      return;
    }
    newDesignFileAsk.ask(
        suggested,
        this::newDesignFileUnavailableReason,
        editor::siteIo,
        file -> designFileCreated(file, created));
  }

  /// How the name of a new design file is asked for, which a test replaces to answer without a
  /// window.
  interface NewDesignFileAsk {
    void ask(
        String suggested,
        java.util.function.Supplier<String> blocked,
        NewDesignFileDialog.Io io,
        Consumer<Path> created);
  }

  private NewDesignFileAsk newDesignFileAsk = this::askNewDesignFile;
  // The New design file dialog from when it is made until it closes.
  private DialogScaffold newDesignFileOpen;
  private Consumer<DialogScaffold> newDesignFileShow =
      dialog -> dialog.showModal(this, "New design file");

  void askNewDesignFile(
      String suggested,
      java.util.function.Supplier<String> blocked,
      NewDesignFileDialog.Io io,
      Consumer<Path> created) {
    var dialog =
        NewDesignFileDialog.createScaffold(
            site.root(), suggested, blocked, io, created, this::designFileLeft);
    newDesignFileOpen = dialog;
    // Showing returns when the dialog closes. Until then it is found through the field.
    newDesignFileShow.accept(dialog);
    if (dialog.dismissed() && newDesignFileOpen == dialog) newDesignFileOpen = null;
  }

  void newDesignFileAskForTest(NewDesignFileAsk ask) {
    newDesignFileAsk = ask;
  }

  /// Replaces the showing of the dialog, which needs a window, and leaves the rest as it is.
  void newDesignFileShowForTest(Consumer<DialogScaffold> show) {
    newDesignFileShow = show;
  }

  private void designFileCreated(Path file, Consumer<Path> then) {
    if (disposed) return;
    listDesignFile(file);
    then.accept(file);
    refreshArtifacts();
  }

  /// A file made as Cancel was pressed that Studio could not take back. It is listed like any other
  /// and not opened: nobody asked for it.
  private void designFileLeft(Path file) {
    if (disposed) return;
    listDesignFile(file);
    refreshArtifacts();
  }

  private void listDesignFile(Path file) {
    reviewedSiteChanged(true);
    // Listed before the next scan of the folder, so the tree has the row the editor selects.
    site.addDesignFile(file);
    tree.refresh();
    // The engine learns of the file from Studio, since its own watcher may not be running.
    lsp.watchedFileChanged(file, LanguageServer.FileEvent.CREATED);
  }

  private void copySitePath(Path path) {
    try {
      java.awt.Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new java.awt.datatransfer.StringSelection(path.toString()), null);
      status.clearProblem("file.copy-relative-path");
      status("Relative path copied.");
    } catch (java.awt.HeadlessException | IllegalStateException unavailable) {
      status.problem(
          "file.copy-relative-path",
          "The clipboard is unavailable.",
          "status.retry",
          "Retry",
          () -> copySitePath(path));
    }
  }

  private LanguageServer.Element renameTarget() {
    var name = selection.current();
    if (name == null) return null;
    return renameTarget(name, selection.file());
  }

  private LanguageServer.Element renameTarget(String name, Path source) {
    var target = lsp.retainedTarget(name).orElse(null);
    if (target == null) return null;
    var file = Path.of(target.path());
    if (source != null && !file.equals(source)) return null;
    for (var element : lsp.elements())
      if (element.name().equals(name) && element.path().equals(target.path())) return element;
    return null;
  }

  private String renameElementUnavailableReason() {
    if (site.isDemo()) return "Renaming elements requires a local site.";
    if (selection.current() == null) return "Select an element in the design.";
    var problem = renameOperationUnavailableReason();
    if (problem != null) return problem;
    var element = renameTarget();
    if (element == null) return "Wait for the engine to check the selected element.";
    if (!site.designFiles().contains(Path.of(element.path())))
      return "Select an element in an editable design file.";
    return null;
  }

  /// Whether an agent may be writing the site's files: from the checkpoint its turn reserves, which
  /// is taken before the Agent pane reports a running turn, until its files reach Review.
  private boolean agentWriting() {
    return proposals != null && proposals.agentOwnsDisk() || agent != null && agent.turnRunning();
  }

  String renameOperationUnavailableReason() {
    var problem = editor.elementRenameUnavailableReason();
    if (problem != null) return problem;
    if (agentWriting()) return "Wait for the agent to finish before renaming an element.";
    if (proposals.isOpen()) return "Finish the open review before renaming an element.";
    return null;
  }

  private static boolean sameDeclaration(
      LanguageServer.Element captured, LanguageServer.Element current) {
    return current != null
        && captured.kind().equals(current.kind())
        && captured.component().equals(current.component())
        && captured.first() == current.first()
        && captured.firstCharacter() == current.firstCharacter()
        && captured.last() == current.last()
        && captured.endCharacter() == current.endCharacter();
  }

  private void renameElement() {
    var target = renameTarget();
    if (target == null) return;
    var pending = new boolean[1];
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY) {
          @Override
          protected boolean canDismiss() {
            return !pending[0];
          }
        };
    var file = Path.of(target.path());
    var field = new javax.swing.JTextField(target.name());
    field.setName("messageInput");
    field.selectAll();
    var form = FormLayout.form().field("New name", field, " ");
    var hint = form.hintAt(0, 0);
    var diagnostics = new StudioPanel(new BorderLayout());
    diagnostics.setOpaque(false);
    diagnostics.setVisible(false);
    form.full(diagnostics);
    // Shown for the builder to run in the site folder. Studio does not run it from here.
    var convert = new org.assemblyengine.studio.ui.CommandBlock("renameConvert");
    convert.setVisible(false);
    form.full(convert);
    dialog
        .heading("What should " + target.name() + " be named?")
        .intro("Updates references and moves any saved solve files and files the element owns.")
        .body(form)
        .closeLabel("Cancel")
        .initialFocus(field);
    var rename = dialog.primary("Rename");
    rename.setActionCommand("edit.rename-element");
    var go = Buttons.secondary("Go to element…");
    go.setActionCommand("go.element");
    go.addActionListener(event -> {
      dialog.dismiss();
      SwingUtilities.invokeLater(() -> run("go.element"));
    });
    dialog.secondary(go);
    Runnable refresh =
        () -> {
          if (disposed || pending[0]) return;
          boolean checking = lsp.checkingDesign();
          boolean changed =
              !checking
                  && (!site.designFiles().contains(file)
                      || !sameDeclaration(target, renameTarget(target.name(), file)));
          rename.setEnabled(!checking && !changed);
          go.setVisible(changed && unavailableReason("go.element") == null);
          hint.setText(
              checking
                  ? "The engine is still checking the design."
                  : changed ? target.name() + " changed or was removed." : " ");
          dialog.fit();
        };
    rename.addActionListener(event -> {
      refresh.run();
      if (!rename.isEnabled()) return;
      var problem = renameOperationUnavailableReason();
      if (problem != null) {
        hint.setText(problem);
        dialog.fit();
        return;
      }
      pending[0] = true;
      diagnostics.removeAll();
      diagnostics.setVisible(false);
      convert.setVisible(false);
      rename.setEnabled(false);
      field.setEditable(false);
      dialog.closeButton().setEnabled(false);
      editor.renameElement(
          target,
          field.getText(),
          selection::select,
          result -> {
            pending[0] = false;
            if (result == null) {
              dialog.dismiss();
              return;
            }
            field.setEditable(true);
            dialog.closeButton().setEnabled(true);
            refresh.run();
            if (rename.isEnabled()) hint.setText(result.message());
            if (result.command() != null) {
              convert.show(result.command());
              convert.setVisible(true);
            }
            if (result.details() != null) {
              diagnostics.add(
                  org.assemblyengine.studio.ui.ProblemDetails.disclosure(
                      "renameElementDetails", result.details()));
              diagnostics.setVisible(true);
            }
            dialog.fit();
            field.requestFocusInWindow();
          });
    });
    var unsubscribe = lsp.onChange(() -> SwingUtilities.invokeLater(refresh));
    try {
      refresh.run();
      dialog.showModal(this, "Rename element");
    } finally {
      unsubscribe.run();
    }
  }

  /// The file and 1-based line of the editor's caret, such as `plots/yard.ae:2`.
  public String caretPlace() {
    return editor.currentFile() + ":" + editor.caretLine();
  }

  /// Puts the demo's stand-in server in a recorded state, as the Demo menu does.
  public void serverState(LanguageServer.State state) {
    if (site.isDemo()) {
      site.demoLsp().setState(state);
    }
  }

  private void loadRecordedPreview(SwitchingScene source) {
    if (disposed) return;
    if (recordedScene != null) recordedScene.close();
    Runnable retry = () -> loadRecordedPreview(source);
    try {
      var scene = DemoScene.open(site.root());
      recordedScene = scene;
      source.use(scene);
      view3d.showPreviewProgress(
          new PreviewProgress(
              "Loading the recorded preview…",
              0,
              0,
              null,
              () -> {
                if (recordedScene != scene) return;
                recordedScene = null;
                scene.close();
                source.use(null);
                view3d.showPreviewProgress(
                    new PreviewProgress(
                        "Recorded preview loading cancelled.", 0, 0, null, null, retry));
              },
              null));
      scene
          .loaded()
          .whenComplete((ignored, failure) ->
              SwingUtilities.invokeLater(() -> {
                if (disposed || recordedScene != scene) return;
                if (failure == null) view3d.showPreviewProgress(null);
                else recordedPreviewFailed(failure, retry);
              }));
    } catch (RuntimeException failure) {
      recordedScene = null;
      source.use(null);
      recordedPreviewFailed(failure, retry);
    }
  }

  private void recordedPreviewFailed(Throwable failure, Runnable retry) {
    view3d.showPreviewProgress(
        new PreviewProgress(
            "Could not load the recorded preview.", 0, 0, failure.toString(), null, retry));
  }

  /// The engine of this window, which every command runs with.
  WorkspaceEngine engines() {
    return engines;
  }

  /// The commands that need an engine are available or not with it.
  private void engineChanged() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::engineChanged);
      return;
    }
    if (disposed) return;
    refreshCommandAvailability();
    fillStatus();
    if (agent != null) agent.engineChanged();
    stateChanged.run();
  }

  /// The names of the elements the engine has reported since the site opened, or null before its
  /// first current check of the design.
  private java.util.Set<String> knownElements;

  /// The files that held errors when the site's elements were first taken, by site path. The engine
  /// leaves out elements it could not read, so those of such a file were there all along and are
  /// not new when it reports them; once it reports the file without errors, its later elements are.
  private final java.util.Set<Path> unreadAtOpen = new java.util.HashSet<>();

  /// The element the last report placed at each file and first line, so a renamed element is known
  /// by where it is and what it is rather than taken for a new one.
  private java.util.Map<String, Placed> elementPlaces = java.util.Map.of();

  /// What an element is, apart from its name: a renamed element keeps all of it, while a new one
  /// written where a deleted one started, as the agent does when it replaces a block, differs.
  private record Placed(String name, String kind, String component, LanguageServer.Box box) {
    boolean renamed(LanguageServer.Element element) {
      return java.util.Objects.equals(kind, element.kind())
          && java.util.Objects.equals(component, element.component())
          && java.util.Objects.equals(box, element.box());
    }
  }

  /// Tells the 3D view of each element the engine reports for the first time since the site's first
  /// check: a new element is placed where its design says, often out of the frame the builder
  /// holds, and nothing said so but its shape's name.
  private void noteNewElements() {
    // A design with findings is paused, and its elements are still the engine's: the first new
    // element is often the one with a finding, as a block moved out of site.ae was.
    var state = lsp.state();
    if (state != LanguageServer.State.READY && state != LanguageServer.State.PAUSED
        || lsp.checkingDesign()) return;
    // The first names are taken from a check of the files as they are: a check that failed keeps
    // an older binding, and its elements would make every old element new when it passes.
    if (knownElements == null && !lsp.designCurrent()) return;
    var boxes = new java.util.HashMap<String, SliceSource.Extent>();
    var paths = new java.util.HashMap<String, String>();
    var places = new java.util.HashMap<String, Placed>();
    var placeOf = new java.util.HashMap<String, String>();
    var reported = new java.util.HashMap<String, LanguageServer.Element>();
    for (var element : lsp.elements()) {
      var box = element.box();
      boxes.put(
          element.name(),
          box == null
              ? null
              : new SliceSource.Extent(
                  box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()));
      paths.put(element.name(), element.path());
      String place = sitePath(element.path()) + ":" + element.first();
      places.put(
          place, new Placed(element.name(), element.kind(), element.component(), element.box()));
      placeOf.put(element.name(), place);
      reported.put(element.name(), element);
    }
    var erring = new java.util.HashSet<Path>();
    for (var finding : lsp.diagnostics())
      if (finding.error() && finding.file() != null) erring.add(sitePath(finding.file()));
    var before = elementPlaces;
    elementPlaces = places;
    if (knownElements == null) {
      knownElements = new java.util.HashSet<>(boxes.keySet());
      unreadAtOpen.addAll(erring);
      return;
    }
    if (view3d == null) return;
    // A check that failed leaves the engine's last good one, whose elements may be of a file that
    // is gone since, as Undo of Move block removes the file the block went to.
    boolean current = lsp.designCurrent();
    java.util.function.Predicate<String> gone =
        name ->
            paths.containsKey(name)
                && !java.nio.file.Files.exists(
                    sitePath(paths.get(name)), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    view3d.elementCells(boxes, current, gone);
    for (var entry : boxes.entrySet()) {
      String name = entry.getKey();
      Path file = sitePath(paths.get(name));
      // An older check's element from a file that is gone says nothing of where it is now, so it
      // is neither taken as known nor as the block Move block moved: a check of the file it was
      // renamed or moved to tells it as new. Review of journey 13: it was marked known first, and
      // never named again.
      if (!current && gone.test(name)) continue;
      // A block Move block put in another file keeps its name, so it may be known already; it is
      // new all the same once the engine reports it where it went, as it is to the builder. It is
      // told once: a report from before the engine read the file again leaves it to the next.
      boolean moved = file.equals(movedBlocks.get(name));
      if (moved) movedBlocks.remove(name);
      if (!knownElements.add(name) && !moved) continue;
      // An element of a file the engine could not read at first was there all along.
      if (!moved && unreadAtOpen.contains(file)) continue;
      // The element that stood here before is gone and this is the same thing: it is renamed.
      var was = before.get(placeOf.get(name));
      if (!moved
          && was != null
          && !boxes.containsKey(was.name())
          && was.renamed(reported.get(name))) continue;
      view3d.newElement(name, entry.getValue());
    }
    // A file the engine now reads without errors has given every element it has.
    unreadAtOpen.retainAll(erring);
  }

  /// The name the block a finding is in declares, read from its first line as the editor holds it,
  /// or null. The engine may give no element for a block it refused, as one in site.ae is.
  private String blockName(LanguageServer.Diagnostic finding) {
    var text = editor.openDesignText(Path.of(finding.file())).orElse(null);
    if (text == null || finding.line() < 0) return null;
    var lines = text.split("\n", -1);
    if (finding.line() >= lines.length) return null;
    var declared = BLOCK_HEAD.matcher(lines[finding.line()]);
    return declared.find() ? declared.group(1) : null;
  }

  private static final java.util.regex.Pattern BLOCK_HEAD =
      java.util.regex.Pattern.compile("^\\s*[a-z_]+\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{");

  /// The blocks Move block moved that the engine has not yet reported where they went, by name,
  /// with the file each went to.
  private final java.util.Map<String, Path> movedBlocks = new java.util.HashMap<>();

  /// A file as one path whether it is given from the site's folder or in full.
  private Path sitePath(String file) {
    return site.root().resolve(file).normalize();
  }

  /// Refreshes every part that shows what the language server reports.
  private void serverChanged() {
    if (!SwingUtilities.isEventDispatchThread()) {
      if (serverUpdateQueued.compareAndSet(false, true))
        SwingUtilities.invokeLater(() -> {
          serverUpdateQueued.set(false);
          serverChanged();
        });
      return;
    }
    if (disposed) return;
    followUsedSnapshot();
    // Notes on a renamed or removed element are labelled as soon as the design says so.
    annotations.elementsChanged();
    if (localScene != null) localScene.reconcile();
    noteNewElements();
    editor.refresh(selection.current() == null && siteSelectionToRestore == null);
    tree.refresh();
    findings.refresh();
    syncInlineFinding();
    preview.refresh();
    restoreSiteElement();
    inspector.refreshFromLanguage();
    syncNeedsSolve();
    messages.refresh();
    fillStatus();
    // A fetch's status line says whether the site uses the snapshot it saved.
    if (fetchWorldDialog != null && fetchWorldDialog.isDisplayable())
      ((LocalCommandPanel) fetchWorldDialog.getContentPane()).refreshSummary();
    proposals.languageChanged();
    refreshCommandAvailability();
    revalidate();
    repaint();
    stateChanged.run();
  }

  /// What the proposal controller asks of this window.
  private final class ProposalLinks implements ProposalController.Links {
    @Override
    public ActionContext actions() {
      return WorkspaceView.this;
    }

    @Override
    public void changed() {
      if (disposed) return;
      inspector.refreshDrawingAvailability();
      fillStatus();
      for (var listener : List.copyOf(availabilityListeners)) listener.run();
      stateChanged.run();
    }

    @Override
    public String solveAction() {
      return disposed || shownSolve == null ? null : shownSolve.solveAction().orElse(null);
    }

    @Override
    public String solveUnavailableReason() {
      var reason = idleSolveReason();
      return reason == null ? ElementSelection.SELECT_TO_SOLVE : reason;
    }

    @Override
    public void showPane(String id) {
      if (!disposed) dock.showPane(id);
    }

    @Override
    public String selectedTaskPane() {
      return disposed ? null : dock.selectedTaskPane();
    }

    @Override
    public void focusPane(String id) {
      if (!disposed) dock.focusPane(id);
    }

    @Override
    public void sitePublished(DemoSite.Listing files) {
      if (disposed) return;
      site.publishDesignFiles(files);
      tree.refresh();
      lsp.watchedFilesChanged();
    }

    @Override
    public void openFinding(Findings.Finding finding) {
      if (!disposed && finding.diagnostic() != null) WorkspaceView.this.openFinding(finding);
    }

    @Override
    public List<Findings.Finding> findings() {
      return Findings.of(site, Findings.Source.LIVE);
    }

    @Override
    public org.assemblyengine.studio.api.Registration showProposalOverlay(
        org.assemblyengine.studio.api.Viewport.Overlay overlay) {
      return view3d.showProposalOverlay(overlay);
    }

    @Override
    public void revealProposalOverlay(View3dPane.ProposalSlices slices) {
      if (disposed) return;
      dock.showPane("camera");
      if (preview.isPlanShowing()) clearInspectedPlan();
      view3d.revealProposalOverlay(slices);
    }

    @Override
    public LanguageServer openReviewEngine(org.assemblyengine.studio.lsp.LanguageContext context) {
      if (disposed || !EngineReadiness.accepts(lsp.state())) return null;
      return engines
          .current()
          .map(engine ->
              new org.assemblyengine.studio.lsp.LiveLanguageServer(
                  List.of(engine.executable().toString(), "serve"),
                  site.root(),
                  engine.environment(),
                  context))
          .orElse(null);
    }

    @Override
    public ElementShapes.ShapeId currentAddress() {
      return disposed ? null : inspector.currentAddress();
    }

    @Override
    public void showAddress(DesignAddress address) {
      if (!disposed) showReviewAddress(address);
    }
  }

  /// The editor, for tests.
  EditorPanel editorPanel() {
    return editor;
  }

  /// The proposal's commands and review, for tests.
  ProposalController proposals() {
    return proposals;
  }

  /// The status bar, for tests.
  StatusBar statusBar() {
    return status;
  }

  /// The element selected, for tests.
  String selectedElementForTest() {
    return selection.current();
  }

  /// Selects an element as a click on it does, for tests.
  void selectElementForTest(String name) {
    selection.select(name);
  }

  /// The shapes of the selected element, for tests.
  ElementShapes shapesForTest() {
    return shapes;
  }

  /// The address Review last asked to show, for tests.
  DesignAddress shownAddressForTest() {
    return shownAddress;
  }

  /// The drawing tools, for tests.
  ToolPanel toolsForTest() {
    return tools;
  }

  // Null opens the real window; a test replaces it to see which page a command asks for.
  private java.util.function.Consumer<SettingsDialog.Page> settingsOpener;

  private void showSettings(SettingsDialog.Page page) {
    if (settingsOpener != null) {
      settingsOpener.accept(page);
      return;
    }
    SettingsDialog.show(
        this,
        this,
        engines,
        () -> preferences == null ? null : preferences.agentCommand().orElse(null),
        page);
  }

  /// Replaces what opens the Settings window, so a test can see which page a command asks for.
  void configureSettings(java.util.function.Consumer<SettingsDialog.Page> opener) {
    settingsOpener = opener;
  }

  private void openEngineSettings(LanguageConnectionPanel.Input input) {
    if (site.isDemo()) return;
    if (languageDialog != null && languageDialog.isDisplayable()) {
      if (input != null)
        ((LanguageConnectionPanel) languageDialog.getContentPane()).focusInput(input);
      languageDialog.toFront();
      return;
    }
    languageDialog = engineConnection().show(this, "Engine connection");
    if (input != null)
      ((LanguageConnectionPanel) languageDialog.getContentPane()).focusInput(input);
  }

  /// The engine connection dialog's content for this site, as Change world snapshot… opens it.
  LanguageConnectionPanel engineConnection() {
    var panel =
        new LanguageConnectionPanel(
            site.root(),
            (LanguageServerSession) lsp,
            engines,
            new LanguageConnectionPanel.AssetArchive(
                localScene::selectedArchive,
                () -> run("scene.choose-assets"),
                () -> run("scene.clear-assets")),
            new LanguageConnectionPanel.SiteTrust(
                () -> startup == null || startup.trusted(), () -> run("language.trust")),
            this);
    if (startup != null)
      panel.following(
          new LanguageConnectionPanel.Following(
              startup::chosen,
              startup::followNewest,
              startup::choose,
              startup::rememberedSnapshot));
    return panel;
  }

  private void showMaterial() {
    dock.showPane("plan");
    planPane.showMaterial();
  }

  @Override
  public List<String> toolbarCommands() {
    if (site.isDemo() || engines.current().isEmpty()) return List.of();
    var next = nextCommands();
    // The other steps work on saved files. Only a plan waits for the engine's check of the design.
    return designCheckMissing() == null
        ? next
        : next.stream().filter(id -> !id.equals(CommandFlow.PLAN)).toList();
  }

  @Override
  public String toolbarWaitReason(String id) {
    // A demo has no plan to make, and a site with no engine is sent to the engine's settings by
    // the plan form: neither has a step that waits here.
    // Apply keeps its place, disabled, for a plan whose files say it can't be applied, with the
    // reason the Plan pane's Apply gives. It offered to apply 0 writes and 0 clears.
    if (id.equals(CommandFlow.APPLY)) {
      if (site.isDemo() || engines.current().isEmpty() || !nextCommands().contains(id)) return null;
      var newest = commandFacts.newestPlan();
      // Until its files are read, Apply can't say whether the plan has anything to apply.
      return readingPlan(newest) ? READING_PLAN : planPane.contentReason(newest);
    }
    if (!id.equals(CommandFlow.PLAN) || site.isDemo() || engines.current().isEmpty()) return null;
    if (nextCommands().contains(id)) {
      var missing = designCheckMissing();
      return missing != null ? missing : lsp.holdingBackErrors() ? checkBeforePlan() : null;
    }
    // A design error stops a plan. The step stays in its place, disabled with the reason, where
    // before it went away and nothing said why.
    if (!hasDesignError()) return null;
    var missing = designCheckMissing();
    if (missing != null) return missing;
    return CommandFlow.next(
                commandFacts,
                usedInputs(),
                editor.hasUnsavedDesignFiles(),
                hasPendingSolve(),
                agent != null && agent.turnRunning(),
                proposals != null && proposals.isOpen(),
                !siteFilesLoaded || editor.restoring() || editor.opening())
            .contains(id)
        ? FIX_DESIGN_ERRORS
        : null;
  }

  /// Why the toolbar's Apply waits while the newest plan's files are read.
  static final String READING_PLAN = "Studio is reading this plan.";

  /// Whether a read of the plan's files is under way, and none of them has been read whole yet.
  private boolean readingPlan(String id) {
    return id != null
        && planRefresh != null
        && id.equals(selectedPlanId)
        && !planPane.readWhole(id);
  }

  /// Why a plan can't be created while the design has an error.
  static final String FIX_DESIGN_ERRORS = "Fix design errors before creating a plan.";

  /// Why Create plan waits while an error typed over has not been checked again.
  static final String CHECK_BEFORE_PLAN = "Wait for the engine to check your last change.";

  /// Why Create plan waits when the check of the last change stopped and none runs: waiting does
  /// nothing then, so it says what starts one.
  static final String CHECK_STOPPED_RETRY =
      "The engine stopped before it checked your last change. Retry the check, or edit the design"
          + " to check it again.";

  static final String CHECK_STOPPED_EDIT =
      "The engine stopped before it checked your last change. Edit the design to check it again.";

  private String checkBeforePlan() {
    // A restarted engine that could not choose the stored files again checks the design with
    // none, and a check of no files says nothing of the error typed over: it stays held, and
    // waiting does nothing until the files are chosen. Journey 11 review.
    var refused = lsp.selectingSavedInputs() ? null : lsp.savedInputFailure().orElse(null);
    if (refused != null) return savedInputsBeforePlan(refused);
    // With only some of them chosen again, as after choosing another snapshot in place of a
    // refused one, no check speaks for the error either, however many run. Journey 12 review.
    var unchosen = lsp.unchosenSavedInput().orElse(null);
    if (unchosen != null) return unchosenBeforePlan(unchosen);
    if (lsp.checkingDesign()) return CHECK_BEFORE_PLAN;
    return lsp.checkStop()
        .map(stop -> stop.retry() ? CHECK_STOPPED_RETRY : CHECK_STOPPED_EDIT)
        .orElse(CHECK_BEFORE_PLAN);
  }

  /// Why Create plan waits while a stored file the last engine had is not chosen again, and the
  /// command that chooses it.
  static String unchosenBeforePlan(LanguageServer.SavedInput input) {
    return switch (input) {
      case SNAPSHOT ->
          "No world snapshot is chosen. Use "
              + Actions.get("engine.change-snapshot").name()
              + " so the engine can check your last change.";
      case BLOCK_LIST ->
          "No block list is chosen. Use "
              + Actions.get("engine.change-block-list").name()
              + " so the engine can check your last change.";
    };
  }

  /// Why Create plan waits when the stored files were refused after a restart: the refusal, and the
  /// command that chooses files again, as the engine problem names it.
  static String savedInputsBeforePlan(Throwable refused) {
    var problem = LanguageConnectionPanel.savedInputProblem(refused);
    return problem.headline()
        + " Use "
        + Actions.get(problem.actionId()).name()
        + " so the engine can check your last change.";
  }

  /// The site's next steps, whether or not the engine is there to check the design for a plan.
  private List<String> nextCommands() {
    var next =
        CommandFlow.next(
            commandFacts,
            usedInputs(),
            editor.hasUnsavedDesignFiles(),
            hasDesignError() || hasPendingSolve(),
            agent != null && agent.turnRunning(),
            proposals != null && proposals.isOpen(),
            !siteFilesLoaded || editor.restoring() || editor.opening(),
            noAuthoredElements());
    // A plan with nothing to write or clear has nothing for Render to draw.
    var newest = commandFacts.newestPlan();
    if (next.contains(CommandFlow.RENDER) && !readingPlan(newest) && planPane.drawsNothing(newest))
      next = next.stream().filter(id -> !id.equals(CommandFlow.RENDER)).toList();
    return next;
  }

  /// Whether the engine has checked the design as it stands and found no element in it, which is a
  /// site with only its settings. Unknown until a check has bound, so nothing is said on a guess.
  private boolean noAuthoredElements() {
    return lsp.designCurrent() && lsp.elements().isEmpty() && !editor.hasUnsavedDesignFiles();
  }

  private boolean sourceUnsettled(Path file) {
    if (lsp.elementsSnapshot().isEmpty()) return false;
    var path = file.toString().replace('\\', '/');
    return !java.util.Objects.equals(lsp.fileVersions().get(path), lsp.elementVersions().get(path))
        || lsp.diagnostics().stream()
            .anyMatch(d -> d.file().equals(path) && SolveStanding.designError(d));
  }

  static final String PLAN_IS_CURRENT =
      "The design, world snapshot and block list have not changed since the last plan.";
  static final String DESIGN_IS_CURRENT = "The design has not changed since the last plan.";
  static final String SITE_INPUTS_UNKNOWN =
      DESIGN_IS_CURRENT
          + " Studio does not know which world snapshot and block list the site uses, so it"
          + " cannot tell whether they changed. Use "
          + Actions.get("engine.change-snapshot").name()
          + " and "
          + Actions.get("engine.change-block-list").name()
          + " to choose them.";
  static final String SITE_INPUTS_NEED_TRUST =
      DESIGN_IS_CURRENT
          + " Studio does not know which world snapshot and block list the site uses, so it"
          + " cannot tell whether they changed. Trust this site so the engine can say.";

  /// Why a plan of the saved design is not made again, or null when it may be. Studio says that
  /// nothing changed only when it knows the plan's snapshot and block list and the site's. When it
  /// does not know the site's, it says so and what would tell it. When the site's are known and the
  /// plan does not record its own, nothing shows the plan to be current, so Create plan is allowed:
  /// it writes only local files, and a new plan records what it was made from.
  private String planCurrentReason() {
    return planCurrentReason(
        commandFacts.planInputs(), usedInputs(), startup == null || startup.trusted());
  }

  static String planCurrentReason(
      CommandFlow.Inputs made, CommandFlow.Inputs used, boolean trusted) {
    if (used.snapshot() == null || used.registry() == null)
      return trusted ? SITE_INPUTS_UNKNOWN : SITE_INPUTS_NEED_TRUST;
    return made.snapshot() == null || made.registry() == null ? null : PLAN_IS_CURRENT;
  }

  static final String PLAN_NEEDS_ENGINE =
      "The engine is stopped. Restart it before creating a plan.";

  /// Why Studio cannot say whether the design is ready for a plan, or null when it can. A plan is
  /// offered once the engine reports no design error and no pending solve. A stopped or starting
  /// engine reports neither, and what it last said may be about text that has since changed. A site
  /// whose engine was never started is left to the plan form, which offers the engine's settings.
  private String designCheckMissing() {
    if (EngineReadiness.stopped(lsp)) return PLAN_NEEDS_ENGINE;
    return lsp.state() == LanguageServer.State.RELOADING ? EngineReadiness.STARTING : null;
  }

  private boolean hasDesignError() {
    return lsp.diagnostics().stream().anyMatch(SolveStanding::designError);
  }

  private boolean hasPendingSolve() {
    var count = lsp.pendingSolveCount();
    return count.isPresent()
        ? count.getAsInt() > 0
        : lsp.diagnostics().stream().map(SolveStanding::of).anyMatch(SolveStanding::direct);
  }

  private void showPlanSolveStep() {
    var names =
        lsp.diagnostics().stream()
            .filter(d -> SolveStanding.of(d).direct())
            .map(LanguageServer.Diagnostic::namedPart)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .toList();
    String step = org.assemblyengine.studio.cli.PlanEvents.solveNextStep(names);
    if (names.isEmpty()) status.message(step);
    else status.message(step, "solve.for-plan", "Solve", () -> solveForPlan(names));
  }

  private void solveForPlan(List<String> names) {
    for (String name : names) {
      for (var element : lsp.elements()) {
        if (!element.name().equals(name)) continue;
        if (lsp.diagnostics().stream()
            .noneMatch(d -> name.equals(d.namedPart()) && SolveStanding.of(d).direct())) continue;
        startSolveTarget(new SolveTarget(name, Path.of(element.path())));
        return;
      }
    }
    status.message("The listed elements no longer need a solve.");
  }

  /// The component that owns the selected element, or empty when none is selected.
  private String selectedComponent() {
    if (selection.current() == null) return "";
    for (var element : lsp.elements())
      if (selection.current().equals(element.name())) return element.component();
    return "";
  }

  private org.assemblyengine.studio.tools.ToolSession.LevelReach levelReach(
      String member, int row, String field) {
    if (extensions == null || selection.current() == null) return null;
    var address =
        new org.assemblyengine.studio.api.Jobs.Subject(
            selection.current(),
            member,
            row < 0 ? java.util.OptionalInt.empty() : java.util.OptionalInt.of(row),
            java.util.Optional.ofNullable(field));
    return extensions.levelReach(selectedComponent(), address);
  }

  private void clearSolveOwners() {
    solveOwnerRequest++;
    solveOwners = List.of();
    selectedHasNoSolve = false;
    view3d.solvingElements(false, List.of());
  }

  private void syncSolveOwners(ElementInspector.MemberSelection selected) {
    clearSolveOwners();
    if (site.isDemo() || selected == null || !selected.members().solved().isEmpty()) {
      syncNeedsSolve();
      return;
    }
    selectedHasNoSolve = true;
    view3d.solvingElements(true, List.of());
    syncNeedsSolve();
    var reply = selected.members();
    var element = renameTarget(reply.element().name(), Path.of(selected.target().path()));
    if (element == null) return;
    long request = solveOwnerRequest;
    String snapshot = reply.retained().snapshot();
    SolveOwners.find(site.root(), lsp, element, snapshot)
        .whenComplete((owners, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (disposed
                  || request != solveOwnerRequest
                  || lsp.elementsSnapshot().filter(snapshot::equals).isEmpty()
                  || failure != null
                  || owners.isEmpty()) return;
              solveOwners = owners;
              view3d.solvingElements(
                  true, owners.stream().map(LanguageServer.Element::name).toList());
              syncNeedsSolve();
              for (var listener : List.copyOf(availabilityListeners)) listener.run();
            }));
  }

  private void goToSolvingElement() {
    if (solveOwners.size() == 1) selectTreeElement(solveOwners.getFirst());
    else if (elementDialog != null && elementDialog.isDisplayable()) elementDialog.toFront();
    else elementDialog = ElementNavigator.open(this, solveOwners, this::selectTreeElement, this);
  }

  /// Says what is true of the design to the preview, which makes its sentences from it.
  private void syncDesignState() {
    if (view3d == null || lsp == null || site.isDemo()) return;
    view3d.designFacts(
        DesignState.site(lsp, PreviewData.updating(lsp))
            .withStop(extensions == null ? java.util.Optional.empty() : extensions.anyStop())
            .withReview(proposals != null && proposals.isOpen())
            .withDrawingTools(toolbar != null && toolbar.hasDrawingTools()));
  }

  private void syncNeedsSolve() {
    syncDesignState();
    if (toolbar == null) return;
    var solve = extensions == null ? null : extensions.solveStatus().orElse(null);
    if (solve != null && !solve.element().equals(selection.current())) solve = null;
    if (solve != null) rememberSolveTarget(solve.element());
    var target = solve == null ? idleSolveTarget() : null;
    String blocked;
    if (target != null) blocked = null;
    else if (solve == null) blocked = idleSolveReason();
    else
      blocked =
          solve.state() == org.assemblyengine.studio.api.Contributions.SolveStanding.UNAVAILABLE
                  && solve.solveAction().isEmpty()
              ? new DesignState(DesignState.site(lsp, false)).runReason().orElse(null)
              : null;
    shownSolve = solve;
    toolbar.solveStatus(
        solve, blocked, solveWaitsForCheck(), target == null ? null : target.name());
    if (localScene != null) localScene.solveStatus(solve);
    view3d.cellRoleNames(
        extensions == null ? java.util.Map.of() : extensions.cellRoleNames(selectedComponent()));
    runPendingSolve(solve);
  }

  /// An element the run widget solves, with the design file that declares it, so a second element
  /// of the same name in another file is not mistaken for it.
  private record SolveTarget(String name, Path file) {}

  private void rememberSolveTarget(String name) {
    var chosen = selection.file();
    for (var element : lsp.elements()) {
      var file = Path.of(element.path());
      if (!element.name().equals(name) || chosen != null && !chosen.equals(file)) continue;
      solveTarget = new SolveTarget(name, file);
      return;
    }
  }

  /// What Solve targets while no element is selected, or null when it has nothing to target: no
  /// element with a solve was selected in this window, the design no longer declares it, or the
  /// engine is starting.
  private SolveTarget idleSolveTarget() {
    var target = solveTarget;
    if (target == null
        || selection.current() != null
        || extensions == null
        || !extensions.solvesAnyElement()
        || lsp.state() == LanguageServer.State.RELOADING) return null;
    for (var element : lsp.elements())
      if (element.name().equals(target.name()) && target.file().equals(Path.of(element.path())))
        return target;
    return null;
  }

  /// Solve with nothing selected selects its target, which shows it in the Inspector and the
  /// preview and leaves the caret where it is, then solves it once its module has read it.
  private void solveLastTarget() {
    var target = idleSolveTarget();
    if (target != null) startSolveTarget(target);
  }

  private void startSolveTarget(SolveTarget target) {
    pendingSolve = target;
    siteSelectionToRestore = null;
    if (preview.isPlanShowing()) clearInspectedPlan();
    selection.select(target.name(), target.file());
    inspector.showElementTab();
    syncNeedsSolve();
  }

  // A test reads what was copied here, where a headless run has no clipboard.
  private Consumer<String> clipboard =
      text ->
          java.awt.Toolkit.getDefaultToolkit()
              .getSystemClipboard()
              .setContents(new java.awt.datatransfer.StringSelection(text), null);

  void clipboard(Consumer<String> target) {
    clipboard = target;
  }

  private void copyPosition() {
    var cell = view3d.pointedCell().orElse(null);
    if (cell == null) {
      status.message(unavailableReason("view.copy-position"));
      return;
    }
    var text = View3dPane.positionText(cell);
    try {
      clipboard.accept(text);
      status.clearProblem("view.copy-position");
      // The position is in the message so the builder sees which cell it was, since the pointer
      // has often left the view to reach the command.
      status("Copied " + text + ".");
    } catch (java.awt.HeadlessException | IllegalStateException unavailable) {
      status.problem(
          "view.copy-position",
          "The clipboard is unavailable.",
          "status.retry",
          "Retry",
          this::copyPosition);
    }
  }

  /// Solves every element that is out of date as one review set, against the world snapshot and
  /// block list the design checks use.
  private void solveOutOfDate() {
    var why = solveOutOfDateUnavailable();
    if (why != null) {
      status.message(why);
      return;
    }
    var engine = engines.current().orElse(null);
    if (engine == null) {
      // Only a test answers the command without an engine.
      proposals.solveOutOfDate(null);
      return;
    }
    var context = lsp.chosenContext().orElse(null);
    var invocation =
        org.assemblyengine.studio.cli.StaleSolve.invocation(
                engine.executable(),
                site.root(),
                context == null || context.snapshot() == null
                    ? null
                    : context.snapshot().selector(),
                context == null || context.registry() == null
                    ? null
                    : context.registry().selector())
            .with(engine);
    proposals.solveOutOfDate(invocation);
  }

  private String solveOutOfDateUnavailable() {
    if (site.isDemo()) return "Solving requires a local site. The demo changes no files.";
    return proposals.solveOutOfDateReason(engines.current().isPresent());
  }

  private String lastSolveUnavailable() {
    if (idleSolveTarget() != null) return null;
    var selected = selection.current();
    if (selected != null)
      return shownSolve == null
          ? extensions == null ? "The engine is not ready." : extensions.missingSolveReason(true)
          : "Solve runs for the selected element, " + selected + ".";
    var reason = idleSolveReason();
    return reason != null ? reason : "No loaded extension solves this site.";
  }

  /// Starts the solve the run widget asked for once its target's own standing offers Solve. A
  /// different selection drops it, so it never solves an element the builder moved away from.
  private void runPendingSolve(org.assemblyengine.studio.api.Contributions.SolveStatus solve) {
    var target = pendingSolve;
    if (target == null) return;
    if (!target.name().equals(selection.current())) {
      pendingSolve = null;
      return;
    }
    var id = solve == null ? null : solve.solveAction().orElse(null);
    if (id == null || unavailableReason(id) != null) return;
    pendingSolve = null;
    // After the selection's other listeners have heard of the change.
    SwingUtilities.invokeLater(() -> {
      if (disposed || !target.name().equals(selection.current())) return;
      if (unavailableReason(id) == null) MenuBars.dispatch(this, id);
      else pendingSolve = target;
    });
  }

  boolean solveElementLoading() {
    return inspector.currentMembers() == null;
  }

  boolean solveEngineReady() {
    var state = engineState();
    return state == ServerStatus.State.READY || state == ServerStatus.State.CHECKING;
  }

  boolean solveEngineStarting() {
    var state = engineState();
    return state == ServerStatus.State.STARTING || state == ServerStatus.State.SLOW_START;
  }

  /// Why the run widget has nothing to run when no solve standing is shown, which keeps it in its
  /// place, disabled, for every selection and while the engine starts; null hides it, for a site no
  /// loaded module solves.
  private String idleSolveReason() {
    if (extensions == null || !extensions.solvesAnyElement()) return null;
    if (solveEngineStarting()) return "The engine is starting.";
    var name = selection.current();
    if (name == null) return ElementSelection.SELECT_TO_SOLVE;
    if (!solveOwners.isEmpty())
      return name
          + " is solved with "
          + String.join(", ", solveOwners.stream().map(LanguageServer.Element::name).toList())
          + ".";
    return extensions.missingSolveReason(true);
  }

  private void syncDockShape() {
    // The caret leaving every element keeps the split where the builder last had it.
    if (dock == null || (selection.current() == null && tools.session().placement() == null))
      return;
    dock.selectedShape(!shapes.shapes().isEmpty() || tools.session().placement() != null);
  }

  /// Loader refusals persist above the workspace instead of disappearing with status messages.
  void extensionNotices(List<? extends javax.swing.JComponent> notices) {
    extensionNotices.removeAll();
    for (var notice : notices) extensionNotices.add(notice);
    extensionNotices.setVisible(!notices.isEmpty());
    extensionNotices.revalidate();
    extensionNotices.repaint();
  }

  @Override
  public void runToolbarCommand(String id) {
    if (toolbarCommands().contains(id)) run(id, commandFacts.newestPlan());
  }

  /// Whether the site uses the stored world snapshot of this digest, by the same account as the
  /// plan summary and the toolbar give ([#usedSelectors]). A site nobody trusted uses none.
  boolean usesSnapshot(String digest) {
    return digest.equals(usedInputs().snapshot());
  }

  private String acceptedSnapshotSelector() {
    return lsp.context().map(value -> ServerStatus.selector(value.snapshot())).orElse(null);
  }

  private static final StudioPreferences.SiteContext NO_INPUTS =
      new StudioPreferences.SiteContext(null, null);

  /// The world snapshot and block list the site uses, each null when Studio does not know it.
  ///
  /// With an engine connected they are the ones it accepted. A restarted engine that refused the
  /// files the last one had uses none, and Studio does not know what it will be given instead, so
  /// nothing is claimed: a plan made from the refused snapshot would otherwise read as current.
  /// While no engine is connected they are the ones chosen for the site, which the next engine
  /// selects, with the files of a fetch made meanwhile in place of any the user did not choose.
  private StudioPreferences.SiteContext usedSelectors() {
    var accepted = lsp.context().orElse(null);
    // A restarted engine first takes the files the last one had, and only then the fetch that
    // waited. Until it has answered for the fetch, the fetch still stands over what it accepted,
    // or the plan of the earlier snapshot would read as current for that moment.
    if (accepted != null)
      return startup == null ? selectors(accepted) : startup.afterPendingFetch(selectors(accepted));
    if (lsp instanceof LanguageServerSession session && session.savedInputFailure().isPresent())
      return NO_INPUTS;
    var chosen = lsp.chosenContext().map(WorkspaceView::selectors).orElse(NO_INPUTS);
    return startup == null ? chosen : startup.afterPendingFetch(chosen);
  }

  private static StudioPreferences.SiteContext selectors(LanguageContext context) {
    return new StudioPreferences.SiteContext(
        ServerStatus.selector(context.snapshot()), ServerStatus.selector(context.registry()));
  }

  /// What the Apply review says beside a plan's recorded snapshot when Create plan has since given
  /// the same plan for the snapshot the site uses as the review is made, or an empty text. A
  /// receipt's date as the Plan pane gives it: when Studio saw it recorded, or its file date.
  String receiptDate(String receipt, java.time.Instant modified) {
    return ArtifactDate.label(artifactDates, receipt, modified);
  }

  String planConfirmation(String plan) {
    for (var saved : siteArtifacts.plans())
      if (saved.id().equals(plan))
        return SnapshotAge.reviewConfirmation(saved, confirmedPlan, usedInputs());
    return "";
  }

  /// Why the plan `plan` is out of date, as its row, summary and render say it, or an empty text.
  String planOutOfDateSentence(String plan) {
    var outOfDate = planOutOfDate(plan, editor.hasUnsavedDesignFiles());
    return outOfDate == null ? "" : outOfDate.sentence();
  }

  /// The snapshot and block list the site uses, for an Apply review to hold and compare.
  Object siteUses() {
    return usedInputs();
  }

  /// Says in the plan summary which snapshot the plan was made from, and that the site uses another
  /// snapshot or block list now when it does. It is said again whenever what the site uses changes,
  /// since a fetch moves the site on while the plan stays on show.
  private void showPlanSnapshot() {
    // Every change of what the site uses comes through here, and an Apply review made before it
    // says what was so then.
    if (mutationForm != null) mutationForm.siteInputsMayHaveChanged();
    // What the site uses decides which plans are out of date, and the rows say so.
    planLates.clear();
    planPane.records.refreshStatus();
    var recorded = planSnapshot;
    if (recorded == null
        || planPane.isReceiptShowing()
        || !recorded.plan().equals(planPane.selectedPlanId())) return;
    var manifest =
        new SiteArtifacts.Plan(
            recorded.plan(),
            recorded.modified(),
            false,
            false,
            recorded.snapshot(),
            recorded.registry());
    var made = CommandFlowFacts.lastMadeFrom(manifest, confirmedPlan);
    var used = usedInputs();
    // An older plan stays out of date whatever is made now. When the newest plan is the plan of
    // what the site uses, the summary points to it and has nothing to create.
    String newest = commandFacts.newestPlan();
    boolean covered =
        made.differFrom(used)
            && newest != null
            && !newest.equals(recorded.plan())
            && planCurrent(editor.hasUnsavedDesignFiles());
    // The sentence says to create a new plan. With the engine stopped that cannot be done, and
    // saying so with the command that starts it is the way on: with no button there was a
    // sentence and nothing to do about it.
    String blocked = covered || !made.differFrom(used) ? null : unavailableReason("plan.again");
    boolean stopped = PLAN_NEEDS_ENGINE.equals(blocked);
    // The newest plan's line says first what the row, the render and the 3D view say first: that
    // the design changed, when it did.
    var outOfDate =
        recorded.plan().equals(newest) ? planOutOfDate(editor.hasUnsavedDesignFiles()) : null;
    planPane.snapshot(
        PlanOutOfDate.summary(outOfDate, made.differFrom(used))
            + SnapshotAge.planLine(
                toolbarSnapshot(manifest.snapshot()),
                SnapshotAge.confirmation(manifest, confirmedPlan, used),
                made,
                toolbarSnapshot(made.snapshot()),
                used,
                toolbarSnapshot(used.snapshot()),
                covered ? CommandDefaults.shortId(newest) : null)
            + (stopped ? " " + PLAN_NEEDS_ENGINE : ""),
        covered
            ? "go.newest-plan"
            : !made.differFrom(used)
                ? null
                : blocked == null
                    ? "plan.again"
                    : stopped && unavailableReason("language.restart") == null
                        ? "language.restart"
                        : null);
  }

  /// The world snapshot and block list the site uses ([#usedSelectors]), as a plan names them. A
  /// plan made from an older snapshot is as out of date with the engine stopped as with it running,
  /// and Apply must not take the place of Create plan in the toolbar because the engine was
  /// stopped. A site nobody trusted uses none that Studio knows of.
  private CommandFlow.Inputs usedInputs() {
    var used = usedSelectors();
    return new CommandFlow.Inputs(
        SnapshotAge.digest(used.snapshot()), SnapshotAge.digest(used.registry()));
  }

  AgentPanel agentPanelForTest() {
    return agent;
  }

  CommandFlow.Inputs usedInputsForTest() {
    return usedInputs();
  }

  /// Why the newest plan is out of date, or null when it is current.
  private PlanOutOfDate planOutOfDate(boolean dirty) {
    boolean design = !CommandFlow.designCurrent(commandFacts, dirty);
    var made = commandFacts.planInputs();
    var used = usedInputs();
    if (!made.differFrom(used)) return design ? PlanOutOfDate.DESIGN : null;
    return PlanOutOfDate.of(
        design,
        made.otherSnapshot(used) ? "World snapshot changed" : "Block list changed",
        SnapshotAge.outOfDate(
            made, toolbarSnapshot(made.snapshot()), used, toolbarSnapshot(used.snapshot())));
  }

  /// Why the plan `id` is out of date, or null when it is current. An older plan can still be
  /// applied, so it says what the newest plan would: once a newer plan was made, a plan from an
  /// older world snapshot lost its warning while its Apply stayed on offer.
  private PlanOutOfDate planOutOfDate(String id, boolean dirty) {
    if (id.equals(commandFacts.newestPlan())) return planOutOfDate(dirty);
    boolean design =
        dirty
            || CommandFlow.olderPlanDesignChanged(
                siteArtifacts.plans(),
                id,
                commandFacts.newestPlan(),
                CommandFlow.designCurrent(commandFacts, false),
                commandFacts.designTime());
    SiteArtifacts.Plan plan = null;
    for (var saved : siteArtifacts.plans()) if (saved.id().equals(id)) plan = saved;
    var made = CommandFlowFacts.lastMadeFrom(plan, confirmedPlan);
    var used = usedInputs();
    if (plan == null || !made.differFrom(used)) return design ? PlanOutOfDate.DESIGN : null;
    return PlanOutOfDate.of(
        design,
        made.otherSnapshot(used) ? "World snapshot changed" : "Block list changed",
        SnapshotAge.outOfDate(
            made, toolbarSnapshot(made.snapshot()), used, toolbarSnapshot(used.snapshot())));
  }

  /// Why the plan `id` is out of date as its row says it, or null when it is current: the words of
  /// [#planOutOfDate(String, boolean)], with the snapshot's note when the inputs differ.
  private PlanList.Late planLate(String id) {
    return planLates.computeIfAbsent(id, key -> Optional.ofNullable(late(key))).orElse(null);
  }

  // What [#planLate] said of each plan since the last refresh of the Plan pane: a row asks on
  // every repaint, and each answer reads the site's plans and snapshots.
  private final Map<String, Optional<PlanList.Late>> planLates = new java.util.HashMap<>();

  /// Whether Apply would open for the plan `id` now, by the rule of the Plan pane's Apply.
  private boolean planApplicable(String id) {
    return planApplyReason(id, applyCommandReason()) == null;
  }

  /// Why Apply can't open for `plan`: the Plan pane's rule, and before the pane has read the plan's
  /// files, what the site's list of plans says of its manifest. An unread plan whose manifest could
  /// not be read or records blocking findings was offered as one that could be applied.
  private String planApplyReason(String plan, String commandReason) {
    var reason = planPane.applyReason(plan, commandReason);
    if (reason != null || plan == null || planPane.readWhole(plan)) return reason;
    for (var saved : siteArtifacts.plans())
      if (saved.id().equals(plan) && !saved.clearOfBlockingFindings()) return PLAN_NEEDS_ATTENTION;
    return null;
  }

  /// Why Apply can't open for a plan whose manifest is unread, unreadable or records blocking
  /// findings.
  static final String PLAN_NEEDS_ATTENTION =
      "This plan needs attention: its manifest can't be read or records findings that prevent"
          + " Apply.";

  /// Why Apply can't run at all, for any plan, or null.
  private String applyCommandReason() {
    return engines.current().isEmpty()
        ? "Choose an engine first."
        : unavailableReason("server.apply");
  }

  private PlanList.Late late(String id) {
    var outOfDate = planOutOfDate(id, editor.hasUnsavedDesignFiles());
    if (outOfDate == null) return null;
    String note = "";
    if (outOfDate.inputs()) {
      CommandFlow.Inputs made;
      if (id.equals(commandFacts.newestPlan())) made = commandFacts.planInputs();
      else {
        SiteArtifacts.Plan plan = null;
        for (var saved : siteArtifacts.plans()) if (saved.id().equals(id)) plan = saved;
        made = CommandFlowFacts.lastMadeFrom(plan, confirmedPlan);
      }
      var used = usedInputs();
      note =
          SnapshotAge.rowNote(
              made, toolbarSnapshot(made.snapshot()), used, toolbarSnapshot(used.snapshot()));
    }
    // A note Studio has no words for says what the sentence gives in full.
    return new PlanList.Late(
        outOfDate.row(note.isEmpty() ? PlanList.OUT_OF_DATE : note), outOfDate.sentence());
  }

  /// Whether the newest plan is the plan of the design, world snapshot and block list in use.
  private boolean planCurrent(boolean dirty) {
    return CommandFlow.current(commandFacts, dirty, usedInputs());
  }

  private StoredInputs.Stored toolbarSnapshot(String selector) {
    return CommandFlowFacts.acceptedSnapshot(commandFacts.snapshots(), selector);
  }

  /// While the engine starts the chip keeps the snapshot chosen for this site, which the engine
  /// selects again once it is ready, so the choice never reads as lost.
  private void updateToolbarSnapshot() {
    var selector = acceptedSnapshotSelector();
    // A restarted engine that refused the chosen file uses none, and the chip still names the
    // choice beside the message that says so.
    var used = usedSelectors().snapshot();
    var shown =
        selector != null
            ? selector
            : used != null
                ? used
                : lsp.chosenContext()
                    .map(value -> ServerStatus.selector(value.snapshot()))
                    .orElse(null);
    boolean loading =
        shown == null
            && (lsp.state() == LanguageServer.State.RELOADING
                || startup != null && startup.choosingSnapshot());
    toolbar.snapshot(shown, toolbarSnapshot(shown), !commandFacts.snapshots().isEmpty(), loading);
    showPlanSnapshot();
    if (rejectedSnapshot != null && rejectedSnapshot.digest().equals(selector)) {
      rejectedSnapshot = null;
      snapshotSelectionProblem = null;
    }
  }

  /// Uses a snapshot the user picked from the toolbar.
  void chooseSnapshot(StoredInputs.Stored file) {
    if (!(lsp instanceof LanguageServerSession session)) return;
    if (snapshotSelectionPending || !EngineReadiness.accepts(session.state())) return;
    snapshotSelectionPending = true;
    var snapshot = org.assemblyengine.studio.lsp.LanguageContext.Change.select(file.digest());
    var registry = org.assemblyengine.studio.lsp.LanguageContext.Change.KEEP;
    // Through the startup, which remembers the choice for the site, also when the file is the one
    // already in use.
    (startup != null ? startup.choose(snapshot, registry) : session.setContext(snapshot, registry))
        .whenComplete((result, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (disposed) return;
              snapshotSelectionPending = false;
              rejectedSnapshot = failure == null ? null : file;
              if (failure == null) {
                snapshotSelectionProblem = null;
              } else {
                boolean chooseAnother = LanguageConnectionPanel.failedInput(failure) != null;
                snapshotSelectionProblem =
                    new WorkspaceEngine.Problem(
                        LanguageConnectionPanel.describe(failure),
                        null,
                        LanguageConnectionPanel.failureDetails(failure),
                        chooseAnother ? "engine.change-snapshot" : "language.retry-selection",
                        chooseAnother ? Actions.get("engine.change-snapshot").name() : "Retry");
              }
              fillStatus();
              refreshCommandAvailability();
            }));
  }

  private void refreshCommandAvailability() {
    if (disposed) return;
    syncDesignState();
    refreshPlanMetadata();
    for (var listener : List.copyOf(availabilityListeners)) listener.run();
  }

  private PlanPane.Metadata planMetadata(String id) {
    var plan =
        siteArtifacts.plans().stream()
            .filter(candidate -> candidate.id().equals(id))
            .findFirst()
            .orElse(null);
    var rollback = plan == null ? null : PlanList.rollbackOf(siteArtifacts, id);
    var applied =
        plan == null
            ? PlanPane.ApplyReceipt.NOT_CHECKED
            : plan.applied()
                ? PlanPane.ApplyReceipt.RECORDED
                : rollback != null
                    ? PlanPane.ApplyReceipt.ROLLED_BACK
                    : PlanPane.ApplyReceipt.NOT_FOUND;
    String design =
        !id.equals(commandFacts.newestPlan())
            ? "Studio hasn’t checked this plan against the current design."
            : editor.hasUnsavedDesignFiles()
                ? "The design has unsaved changes."
                : Boolean.TRUE.equals(commandFacts.confirmedCurrent())
                    ? "Matches the design from the last Create plan."
                    : CommandFlow.designCurrent(commandFacts, false)
                        ? "No newer design file found."
                        : "This plan may not match the current design.";
    return new PlanPane.Metadata(
        ArtifactDate.label(artifactDates, id, plan == null ? null : plan.modified()),
        applied,
        design,
        rollback == null
            ? ""
            : PlanList.rolledBack(
                rollback,
                artifactDates,
                planOutOfDate(id, editor.hasUnsavedDesignFiles()) == null && planApplicable(id)));
  }

  private void refreshSliceNotice() {
    if (!preview.isPlanShowing()) {
      view3d.showPlanState("", "", View3dPane.SliceNotice.DETAILS);
      return;
    }
    var outOfDate =
        commandFacts != null && preview.isPlan(commandFacts.newestPlan())
            ? planOutOfDate(editor.dirty())
            : null;
    boolean changedPlan = outOfDate != null;
    var summary = preview.summary();
    var detail = preview.details();
    if (changedPlan && preview.planReason().isEmpty()) {
      summary = CommandDefaults.shortId(commandFacts.newestPlan()) + " · " + outOfDate.brief();
      detail += "\n" + outOfDate.sentence();
    }
    boolean offerPlan = changedPlan && !site.isDemo() && primaryCommand("plan.again");
    view3d.showPlanState(
        summary,
        detail,
        offerPlan ? View3dPane.SliceNotice.PLAN_AGAIN : View3dPane.SliceNotice.DETAILS);
  }

  private void refreshPlanMetadata() {
    planLates.clear();
    // Whether the summary's button would work follows what Create plan can do now.
    showPlanSnapshot();
    refreshSliceNotice();
    refreshRenderNotice();
    view3d.renders().savedPlanAvailable(!siteArtifacts.plans().isEmpty());
    var outOfDate = planOutOfDate(editor.hasUnsavedDesignFiles());
    boolean otherInputs = outOfDate != null && outOfDate.inputs();
    var made = commandFacts.planInputs();
    var used = usedInputs();
    planPane.records.otherInputs(
        otherInputs ? commandFacts.newestPlan() : null,
        otherInputs
            ? outOfDate.row(
                SnapshotAge.rowNote(
                    made, toolbarSnapshot(made.snapshot()), used, toolbarSnapshot(used.snapshot())))
            : "",
        otherInputs ? outOfDate.sentence() : "");
    planPane.records.showRecords(
        siteArtifacts,
        artifactDates,
        planCurrent(editor.hasUnsavedDesignFiles()) ? commandFacts.newestPlan() : null,
        planPane.isReceiptShowing() ? selectedReceiptId : selectedPlanId);
    // An edit makes a plan out of date with no new plan or receipt for the list to show.
    planPane.records.refreshStatus();
    if (selectedPlanId != null) planPane.updateMetadata(planMetadata(selectedPlanId));
    var engineReason = engines.current().isEmpty() ? "Choose an engine first." : null;
    planPane.setActionAvailability(
        engineReason == null ? unavailableReason("plan.render") : engineReason,
        applyCommandReason());
    receiptSummary.availability(
        unavailableReason("server.rollback"), unavailableReason("server.check"));
  }

  private void refreshRenderNotice() {
    var renders = view3d.renders();
    var id = renders.selectedPlanId();
    String changed = null;
    if (id != null && !site.isDemo()) {
      var outOfDate = planOutOfDate(id, editor.hasUnsavedDesignFiles());
      changed = outOfDate == null ? null : outOfDate.sentence();
    }
    renders.planOutOfDate(changed, changed == null ? null : unavailableReason("plan.again"));
  }

  private void planCommand(String id, String action) {
    selectedPlanId = id;
    run(action);
  }

  private void receiptCommand(String id, String action) {
    selectedReceiptId = id;
    run(action);
  }

  private void commandsChanged() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::commandsChanged);
      return;
    }
    if (disposed) return;
    if (!mutationRuns.active(site.root())) status.clearProblem("close-world");
    findings.refresh();
    refreshTasks();
    runPane.refreshLocalRuns(localCommandRuns.backgroundRuns(site.root()));
    planPane
        .renders()
        .activeRun(
            localCommandRuns.history(site.root(), "renderAll").stream()
                .filter(LocalCommandRuns.Entry::running)
                .findFirst()
                .orElse(null));
    for (var entry : localCommandRuns.history(site.root(), "fetchWorld")) {
      if (entry.running() || !followedFetches.add(entry.id)) continue;
      if (startup != null && entry.batchReport() != null) startup.fetched(entry.batchReport());
    }
    for (var entry : localCommandRuns.history(site.root(), "planGeneration")) {
      if (entry.id <= lastPlanConfirmationEntry || entry.running()) continue;
      var planned = entry.planConfirmation();
      if (planned != null) {
        lastPlanConfirmationEntry = entry.id;
        if (confirmedPlan == null || planned.createdAt() >= confirmedPlan.createdAt()) {
          confirmedPlan = planned;
          if (memory != null) memory.update(state -> state.withPlanned(planned));
        }
      }
    }
    if (artifactWatcher != null) artifactWatcher.refresh();
    else refreshArtifacts();
  }

  /// Runs on the EDT after the site's files changed on disk or a command finished. Open tabs follow
  /// the disk too, since the engine checks an open file's text rather than the file.
  ///
  /// @param paths what changed, or null when that is not known
  private void siteFilesChanged(List<Path> paths) {
    if (disposed) return;
    var form = mutationForm;
    if (form != null) form.siteFilesMayHaveChanged(paths);
    editor.followDisk();
    refreshArtifacts();
  }

  /// Tells an open Apply or Roll back form that the site's files changed, so a review frozen before
  /// the change ends now. Every change is announced through [#siteFilesChanged]. A file Studio has
  /// just written is also said here by its writer, since the watcher can be seconds behind or not
  /// running at all.
  ///
  /// @param known whether a file is known to have changed, or only may have
  private void reviewedSiteChanged(boolean known) {
    var form = mutationForm;
    if (form == null) return;
    if (known) form.siteFileChanged();
    else form.siteFilesMayHaveChanged(null);
  }

  /// Stands in for opening Apply, which needs a window.
  void mutationFormForTest(MutationPanel form) {
    mutationForm = form;
    form.siteUses(this::siteUses);
  }

  private void refreshArtifacts() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::refreshArtifacts);
      return;
    }
    if (disposed) return;
    if (extensions != null && lsp instanceof LanguageServerSession session) session.designChanged();
    long generation = ++artifactGeneration;
    if (artifactRefresh != null) artifactRefresh.cancel(true);
    var confirmed = confirmedPlan;
    var discovery = fileDiscovery;
    var remembered = memory == null ? Map.<String, SiteState.Dated>of() : memory.state().dates();
    // Whether a plan is applied is a fact of the server Apply goes to: the one this
    // site's Apply review starts with.
    var server = memory == null ? null : memory.state().server();
    // The site's own snapshot may be a tile no plan was made from and no chooser lists, so it is
    // named here for its tick to be read.
    var usedSnapshot = usedInputs().snapshot();
    artifactRefresh =
        new javax.swing.SwingWorker<>() {
          @Override
          protected ArtifactState doInBackground() throws Exception {
            if (site.isDemo()) {
              return new ArtifactState(
                  SiteArtifacts.read(site.root()),
                  Map.of(),
                  CommandFlow.Facts.EMPTY,
                  DemoSite.Listing.none(),
                  List.of(),
                  SnapshotExtent.readSiteBounds(site.root()),
                  null,
                  Map.of());
            }
            var designs = discovery.get();
            var artifacts = SiteArtifacts.read(site.root(), server);
            var dates =
                ArtifactDate.recorded(
                    site.root(),
                    confirmed,
                    localCommandRuns,
                    mutationRuns,
                    artifacts.receipts(),
                    remembered);
            var facts = CommandFlowFacts.read(site.root(), designs.files(), artifacts, confirmed);
            return new ArtifactState(
                artifacts,
                dates,
                facts,
                designs,
                SiteComponents.read(site.root()),
                SnapshotExtent.readSiteBounds(site.root()),
                ArtifactDate.remember(site.root(), dates, artifacts.receipts(), remembered),
                snapshotTicks(site.root(), artifacts, confirmed, facts.snapshots(), usedSnapshot));
          }

          @Override
          protected void done() {
            if (disposed || isCancelled() || generation != artifactGeneration) return;
            artifactRefresh = null;
            try {
              var state = get();
              status.clearProblem("refresh-artifacts");
              commandFacts = state.facts();
              siteFilesLoaded = true;
              var bounds =
                  state
                      .bounds()
                      .map(b -> new org.assemblyengine.studio.serve.Span(b.min(), b.max()))
                      .orElse(null);
              tools.layer().siteBounds(bounds);
              view3d.siteBounds(bounds);
              inspector.setSiteBounds(bounds);
              updateToolbarSnapshot();
              siteArtifacts = state.artifacts();
              followPlanResult(generation);
              artifactDates = state.dates();
              snapshotTicks = state.ticks();
              ticksReadFor = usedSnapshot;
              followUsedSnapshot();
              // The Inspector says what the site's snapshot can, which a new receipt changes.
              if (messages != null) messages.refresh();
              if (memory != null && state.remember() != null) {
                var keep = state.remember();
                if (!keep.equals(memory.state().dates()))
                  memory.update(saved -> saved.withDates(keep));
              }
              site.publishDesignFiles(state.designs());
              tree.setDeclaredComponents(state.components());
              tree.refresh();
              if (planPane.isReceiptShowing() && selectedReceiptId != null) {
                loadReceipt(selectedReceiptId, false);
              }
              if (languageDialog != null && languageDialog.isDisplayable())
                ((LanguageConnectionPanel) languageDialog.getContentPane()).refreshStored();
              planPane.refreshRenders();
              view3d.renders().refresh();
              var newest =
                  siteArtifacts.plans().isEmpty() ? null : siteArtifacts.plans().getFirst().id();
              // A plan read while it was being written reads as not valid. Its files have
              // changed since, so until it is read whole it is read again, and a read under way
              // may be of the files as they were.
              if (newest != null
                  && (!newest.equals(selectedPlanId) || !planPane.readWhole(newest))
                  && !planPane.isReceiptShowing()
                  && !inspectingPlan) showDefaultPlan(newest);
              refreshCommandAvailability();
              refreshOpenForms();
            } catch (InterruptedException failure) {
              Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException failure) {
              showWorkspaceProblem(
                  "refresh-artifacts",
                  "Refresh saved site files",
                  "Studio couldn’t update this site’s saved files and available commands.",
                  failure.getCause(),
                  WorkspaceView.this::refreshArtifacts);
            }
            stateChanged.run();
          }
        };
    artifactRefresh.execute();
  }

  /// A default plan supplies the saved summary and render without overriding the 3D or Top mode.
  private void showDefaultPlan(String id) {
    loadPlan(id, false, null);
  }

  void selectStoredPlan(String id) {
    selectStoredPlan(id, null);
  }

  private void selectStoredPlan(String id, Runnable afterSelection) {
    inspectingPlan = true;
    cancelReceiptRead();
    selectedReceiptId = null;
    if (planPane.isReceiptShowing()) {
      planPane.clearPlan();
    }
    loadPlan(id, true, afterSelection);
  }

  private void loadPlan(String id, boolean focus, Runnable afterSelection) {
    status.clearProblem("read-plan");
    long generation = ++planGeneration;
    if (planRefresh != null) planRefresh.cancel(true);
    selectedPlanId = id;
    planRefresh =
        new javax.swing.SwingWorker<>() {
          @Override
          protected PlanDisplay doInBackground() {
            var modified = SiteArtifacts.planModified(site.root(), id);
            var plan = PlanInspection.inspect(site.root(), id);
            var snapshot = plan.manifest() == null ? null : plan.manifest().provenance().snapshot();
            var record = InspectionRecordInspection.inspect(site.root(), id, snapshot);
            return new PlanDisplay(plan, modified, PlanBrowser.formatRecord(record));
          }

          @Override
          protected void done() {
            if (disposed || isCancelled() || generation != planGeneration) return;
            planRefresh = null;
            try {
              var display = get();
              status.clearProblem("read-plan");
              if (focus) {
                showInspectedPlan(id, display.plan(), display.modified());
                dock.showPane("plan");
              } else {
                planPane.showPlan(id, display.plan(), planMetadata(id), display.modified());
                view3d.renders().showPlan(id);
                refreshRenderNotice();
              }
              if (afterSelection != null) afterSelection.run();
              planPane.showInspectionRecord(id, display.record());
              var manifest = display.plan().manifest();
              planSnapshot =
                  new PlanSnapshot(
                      id,
                      display.modified(),
                      manifest == null
                          ? null
                          : SnapshotAge.digest(manifest.provenance().snapshot()),
                      manifest == null
                          ? null
                          : SnapshotAge.digest(manifest.provenance().registry()));
              showPlanSnapshot();
              // The toolbar's Apply follows what the plan's files say, now read.
              refreshCommandAvailability();
              stateChanged.run();
            } catch (InterruptedException failure) {
              Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException failure) {
              showWorkspaceProblem(
                  "read-plan",
                  "Open plan",
                  "Studio couldn’t open plan " + CommandDefaults.shortId(id) + ".",
                  failure.getCause(),
                  () -> loadPlan(id, focus, afterSelection));
            }
          }
        };
    planRefresh.execute();
  }

  private void renderPlan(String id) {

    selectedPlanId = id;
    run("plan.render");
  }

  /// Whether the run that made a plan said every cell of its elements was in place: a run of this
  /// session, or one whose word Studio kept with the plan's date.
  private boolean planInPlace(String id) {
    var date = artifactDates.get(id);
    if (date != null && date.inPlace()) return true;
    return planFindings(id).stream()
        .anyMatch(org.assemblyengine.studio.contracts.EngineFinding::alreadyInPlace);
  }

  /// Whether the world still holds a plan whose cells were all in place in its world snapshot.
  private PlanList.World planWorld(String id) {
    var plan =
        siteArtifacts.plans().stream()
            .filter(candidate -> candidate.id().equals(id))
            .findFirst()
            .orElse(null);
    if (plan == null) return PlanList.World.UNKNOWN;
    var made = CommandFlowFacts.lastMadeFrom(plan, confirmedPlan);
    return PlanList.World.of(
        siteArtifacts,
        made,
        usedInputs(),
        made.snapshot() == null ? null : snapshotTicks.get(made.snapshot()),
        memory == null ? null : memory.state().server());
  }

  /// The tick of each world snapshot a plan was made from, and of each the site could use, read off
  /// the event thread. The site's own snapshot is among those it could use, so the Inspector can
  /// tell when a run wrote to the world after it was fetched. A tile of a whole-site fetch is the
  /// same fetch as its manifest, so only the manifest is read.
  ///
  /// @param used the digest of the snapshot the site uses, read even when it is such a tile, or
  ///   null when Studio does not know it
  static Map<String, SiteArtifacts.SnapshotFacts> snapshotTicks(
      Path root,
      SiteArtifacts.Snapshot artifacts,
      SiteState.Planned confirmed,
      List<StoredInputs.Stored> stored,
      String used) {
    var digests = new java.util.LinkedHashSet<String>();
    for (var plan : artifacts.plans())
      digests.add(CommandFlowFacts.lastMadeFrom(plan, confirmed).snapshot());
    for (var file : stored) if (!file.partOfFetch()) digests.add(file.digest());
    digests.add(used);
    var ticks = new java.util.HashMap<String, SiteArtifacts.SnapshotFacts>();
    for (var digest : digests) {
      if (digest == null) continue;
      var tick = SiteArtifacts.snapshotFacts(root, digest);
      if (tick != null) ticks.put(digest, tick);
    }
    return Map.copyOf(ticks);
  }

  /// What became of the world after the site's own world snapshot was fetched, by the rule the Plan
  /// pane uses for a plan made from it, or null while its tick is still being read.
  private PlanList.World siteSnapshotWorld() {
    if (siteSnapshotWorldForTest != null) return siteSnapshotWorldForTest.get();
    var used = usedInputs();
    if (used.snapshot() == null) return PlanList.World.NO_SNAPSHOT;
    if (!snapshotTicks.containsKey(used.snapshot()) && !used.snapshot().equals(ticksReadFor))
      return null;
    return PlanList.World.of(
        siteArtifacts,
        used,
        used,
        snapshotTicks.get(used.snapshot()),
        memory == null ? null : memory.state().server());
  }

  /// The site's snapshot whose tick a finished read could not find, and the one being read on its
  /// own: a snapshot chosen since is read, and is not called unreadable before then.
  private String ticksReadFor;

  private String tickReading;

  /// Reads the tick of a world snapshot the engine has come to use, so the Inspector can tell
  /// whether a run came after it. Only that file is read: the site's other files have not changed.
  private void followUsedSnapshot() {
    if (site.isDemo()) return;
    var used = usedInputs().snapshot();
    if (used == null
        || used.equals(ticksReadFor)
        || used.equals(tickReading)
        || snapshotTicks.containsKey(used)) return;
    tickReading = used;
    var root = site.root();
    Thread.ofVirtual()
        .name("snapshot-tick")
        .start(() -> {
          var facts = SiteArtifacts.snapshotFacts(root, used);
          SwingUtilities.invokeLater(() -> {
            if (used.equals(tickReading)) tickReading = null;
            if (disposed) return;
            if (facts != null) {
              var ticks = new java.util.HashMap<>(snapshotTicks);
              ticks.put(used, facts);
              snapshotTicks = Map.copyOf(ticks);
            } else ticksReadFor = used;
            messages.refresh();
            followUsedSnapshot();
          });
        });
  }

  private java.util.function.Supplier<PlanList.World> siteSnapshotWorldForTest;
  private java.util.function.BooleanSupplier canFetchForTest;

  /// Stands in for receipts and a world snapshot on disk, and for a server to fetch from.
  void siteSnapshotWorldForTest(
      java.util.function.Supplier<PlanList.World> world, java.util.function.BooleanSupplier fetch) {
    siteSnapshotWorldForTest = world;
    canFetchForTest = fetch;
    messages.refresh();
  }

  /// The findings of the run in this session that made a plan, newest first, or none.
  private List<org.assemblyengine.studio.contracts.EngineFinding> planFindings(String id) {
    for (var entry : localCommandRuns.history(site.root(), "planGeneration").reversed()) {
      var report = entry.report();
      if (report != null
          && report.observation() instanceof org.assemblyengine.studio.cli.CommandReport.Plan plan
          && plan.result() instanceof org.assemblyengine.studio.cli.PlanEvents.Finished finished
          && finished.planId().equals(id)) return finished.findings();
    }
    return List.of();
  }

  LocalCommandRuns commandRuns() {
    return localCommandRuns;
  }

  private OperationFollowThrough followThrough;
  // A deferred or failed refresh reads the server again, so the reads are shown once more and
  // confirmed; a check of saved files alone runs at once. A test answers in place of the dialog.
  private java.util.function.Predicate<String> confirmFollowReads =
      text -> Messages.confirm(this, "Check completed operation", text, "Read world");

  void confirmFollowReadsForTest(java.util.function.Predicate<String> confirm) {
    confirmFollowReads = confirm;
  }

  private void verifyOperation() {
    var state = followThrough().state();
    if (state == null || followThrough().unavailableReason() != null) return;
    var reads = state.outstandingReads();
    if (!reads.isEmpty()
        && !confirmFollowReads.test(
            (state.waitingForRegistry()
                    ? "Read only the missing block list on "
                    : "Read the world on ")
                + state.operation().server()
                + " again?\nThese are the reads shown with the "
                + (state.operation().apply() ? "Apply" : "Roll back")
                + ". They change nothing in the world.\n\n"
                + CommandConfirmation.commands(reads))) return;
    if (!disposed && state == followThrough().state()) followThrough().resume();
  }

  private OperationFollowThrough followThrough() {
    if (followThrough == null)
      followThrough = new OperationFollowThrough(followRunner(), this::operationChanged);
    return followThrough;
  }

  /// Carries an Apply or Roll back the engine reported finished through to its check, or keeps it
  /// pending when the builder chose to read the world later.
  void operationCompleted(OperationFollowThrough.Operation operation, Boolean refresh) {
    if (!operation.site().equals(site.root().toAbsolutePath().normalize())) return;
    followThrough().completed(operation, refresh);
  }

  /// Where a pending follow-through is kept between sessions, beside the site's layout, or null
  /// without a preferences folder.
  private Path operationFile() {
    if (preferences == null || site.isDemo()) return null;
    return PendingOperationStore.file(preferences.directory(), site.root(), site.name());
  }

  /// Shows what an earlier session left to verify. Nothing runs: the reads wait for the builder to
  /// confirm them again.
  private void restorePendingOperation() {
    var file = operationFile();
    if (file == null) return;
    PendingOperationStore.load(file, site.root())
        .thenAccept(restored -> {
          if (restored != null)
            SwingUtilities.invokeLater(() -> {
              if (!disposed && followThrough().state() == null) followThrough().restore(restored);
            });
        });
  }

  private void saveOperation(OperationFollowThrough.State state) {
    var file = operationFile();
    if (file == null) return;
    PendingOperationStore.save(file, state)
        .whenCompleteAsync(
            (ignored, error) -> {
              if (error != null && !disposed && followThrough().state() == state)
                status.message(
                    "Studio could not save verification progress. Keep this window open and check"
                        + " the receipts in Plans.");
            },
            SwingUtilities::invokeLater);
  }

  // WorkspaceFrame includes this queue in the close barrier.
  static final org.assemblyengine.studio.lifecycle.SaveQueue OPERATION_WRITES =
      PendingOperationStore.WRITES;

  private void operationChanged(OperationFollowThrough.State state) {
    saveOperation(state);
    if (disposed) return;
    dock.operationChanged(state);
    switch (state.phase()) {
      case READ_FAILED, CHECK_FAILED ->
          status.problem(
              "operation",
              state.text(),
              "operation.verify",
              "Check completed operation",
              () -> run("operation.verify"));
      case DEFERRED, INCOMPLETE, DIFFERENCES -> {
        status.clearProblem("operation");
        if (state.phase() == OperationFollowThrough.Phase.INCOMPLETE && state.unchecked().isEmpty())
          status.result(state.text());
        else
          status.message(
              state.text(),
              state.phase() == OperationFollowThrough.Phase.DIFFERENCES
                  ? "view.runs"
                  : "operation.verify",
              state.phase() == OperationFollowThrough.Phase.DIFFERENCES
                  ? "Open Run"
                  : "Check completed operation",
              () ->
                  run(
                      state.phase() == OperationFollowThrough.Phase.DIFFERENCES
                          ? "view.runs"
                          : "operation.verify"));
      }
      case REFRESHING, VERIFYING -> status.message(state.text());
      case MATCH, ROLLED_BACK -> {
        status.clearProblem("operation");
        status.result(state.text());
      }
    }
    refreshCommandAvailability();
  }

  /// Reads and checks through the site's command runs, so they show in Run like the same commands
  /// started from their forms, and wait for the site as those do.
  private OperationFollowThrough.Runner followRunner() {
    return new OperationFollowThrough.Runner() {
      public void read(
          java.util.List<org.assemblyengine.studio.cli.Invocation> reads,
          String staged,
          java.util.function.Consumer<OperationFollowThrough.ReadResult> done) {
        var fetch = new org.assemblyengine.studio.cli.FetchWorld(reads);
        LocalCommandRuns.Entry entry;
        try {
          if (staged != null) {
            entry =
                localCommandRuns.submit(
                    "fetchRegistry",
                    reads.getLast(),
                    new LocalCommandPanel.Run() {
                      public org.assemblyengine.studio.cli.CommandReport run(
                          org.assemblyengine.studio.cli.Invocation invocation) {
                        return fetch.resumeRegistry(invocation);
                      }

                      public void cancel() {
                        fetch.cancel();
                      }
                    },
                    10 * 60_000);
            whenFinished(
                entry,
                () -> {
                  String registry = storedDigest(entry.report(), true);
                  boolean complete = entry.succeeded() && registry != null;
                  if (complete && !disposed && startup != null) startup.fetched(staged, registry);
                  done.accept(new OperationFollowThrough.ReadResult(staged, complete));
                });
            return;
          }
          entry =
              localCommandRuns.submitBatch(
                  "fetchWorld",
                  reads,
                  new LocalCommandRuns.BatchRun() {
                    public java.util.List<org.assemblyengine.studio.cli.Invocation> invocations() {
                      return reads;
                    }

                    public org.assemblyengine.studio.cli.RenderBatch.Result run(
                        LocalCommandRuns.Entry progress) {
                      return fetch.run(progress::fetchProgress);
                    }

                    public void cancel() {
                      fetch.cancel();
                    }
                  },
                  10 * 60_000,
                  () -> null);
        } catch (RuntimeException refused) {
          done.accept(new OperationFollowThrough.ReadResult(staged, false));
          return;
        }
        // A partial operation refresh must not change the working pair.
        followedFetches.add(entry.id);
        whenFinished(
            entry,
            () -> {
              var batch = entry.batchReport();
              var children =
                  batch == null
                      ? List.<org.assemblyengine.studio.cli.RenderBatch.Child>of()
                      : batch.children();
              String snapshot =
                  children.isEmpty() ? null : storedDigest(children.getFirst().report(), false);
              String registry =
                  children.size() == 2 ? storedDigest(children.getLast().report(), true) : null;
              boolean complete = entry.succeeded() && snapshot != null && registry != null;
              if (complete && !disposed && startup != null) startup.fetched(snapshot, registry);
              done.accept(new OperationFollowThrough.ReadResult(snapshot, complete));
            });
      }

      public void check(
          org.assemblyengine.studio.cli.Invocation check,
          java.util.function.Consumer<org.assemblyengine.studio.cli.CheckEvents.Result> done) {
        var evidence = new org.assemblyengine.studio.cli.CheckEvidence();
        LocalCommandRuns.Entry entry;
        try {
          entry =
              localCommandRuns.submit(
                  "checkEvidence",
                  check,
                  new CheckEvidencePanel.Run() {
                    public org.assemblyengine.studio.cli.CommandReport run(
                        org.assemblyengine.studio.cli.Invocation invocation) {
                      return evidence.run(invocation);
                    }

                    public void cancel() {
                      evidence.cancel();
                    }
                  },
                  120_000);
        } catch (RuntimeException refused) {
          done.accept(null);
          return;
        }
        whenFinished(
            entry,
            () ->
                done.accept(
                    entry.report() != null
                            && entry.report().observation()
                                instanceof org.assemblyengine.studio.cli.CommandReport.Check c
                        ? c.result()
                        : null));
      }
    };
  }

  private static String storedDigest(
      org.assemblyengine.studio.cli.CommandReport report, boolean registry) {
    if (report == null
        || report.lifecycle().releaseBlocked()
        || !(report.observation()
            instanceof org.assemblyengine.studio.cli.CommandReport.Fetch fetch)
        || !fetch.stored()
        || fetch.path().startsWith(".ae/registry/") != registry) return null;
    return org.assemblyengine.studio.cli.FetchTiles.digest(fetch.path());
  }

  /// Runs `then` once on the event thread when `entry` has stopped running.
  private static void whenFinished(LocalCommandRuns.Entry entry, Runnable then) {
    var fired = new java.util.concurrent.atomic.AtomicBoolean();
    Runnable[] listener = new Runnable[1];
    listener[0] =
        () -> {
          if (!entry.running() && fired.compareAndSet(false, true)) {
            entry.unsubscribe(listener[0]);
            SwingUtilities.invokeLater(then);
          }
        };
    entry.subscribe(listener[0]);
    listener[0].run();
  }

  void openReceipt(String id) {
    if (planRefresh != null) planRefresh.cancel(true);
    planRefresh = null;
    selectedReceiptId = id;
    loadReceipt(id, true);
  }

  SiteFiles.AppliedReceipt appliedReceipt(Path root, String element) {
    var lookup = ReceiptStoreInspection.appliedReceipt(root, element);
    if (!lookup.known()) return new SiteFiles.Unknown();
    var receipt = lookup.receipt();
    if (receipt == null) return new SiteFiles.NotApplied();
    verifiedExtensionReceipts.add(receipt.id());
    return new SiteFiles.Applied(receipt.id(), rollbackCommand(root, receipt));
  }

  private Optional<String> rollbackCommand(Path root, ReceiptStoreInspection.Receipt receipt) {
    var engine = engines.current().orElse(null);
    if (engine == null) return Optional.empty();
    // The receipt names its server; the file is the one the site remembers.
    var state = memory == null ? SiteState.empty() : memory.state();
    var servers =
        CommandDefaults.serverDefaults(
            site.root(), preferences, state.withServer(receipt.server()));
    if (!servers.matching().contains(receipt.server())) return Optional.empty();
    try {
      var review =
          MutationReview.capture(
              MutationReview.Mode.ROLLBACK,
              engine,
              root,
              servers.configuration(),
              receipt.server(),
              receipt.id());
      return Optional.of(CommandConfirmation.commands(List.of(review.invocation())));
    } catch (MutationReview.ReviewException unavailable) {
      return Optional.empty();
    }
  }

  boolean openExtensionReceipt(String id) {
    if (disposed
        || !(verifiedExtensionReceipts.contains(id)
            || siteArtifacts.receipts().stream().anyMatch(receipt -> receipt.id().equals(id))))
      return false;
    openReceipt(id);
    return true;
  }

  private void loadReceipt(String id, boolean focus) {
    var metadata =
        siteArtifacts.receipts().stream()
            .filter(receipt -> receipt.id().equals(id))
            .findFirst()
            .orElse(
                new SiteArtifacts.Receipt(id, "", "", "unavailable", "", java.time.Instant.EPOCH));
    cancelReceiptRead();
    long generation = receiptGeneration;
    if (focus) {
      receiptSummary.loading(metadata);
      planPane.showReceipt(receiptSummary);
      planPane.records.highlight(id);
      dock.showPane("plan");
    }
    receiptRefresh =
        new javax.swing.SwingWorker<>() {
          @Override
          protected ReceiptInspection.Result doInBackground() {
            return ReceiptInspection.inspect(site.root(), id);
          }

          @Override
          protected void done() {
            if (disposed || isCancelled() || generation != receiptGeneration) return;
            receiptRefresh = null;
            try {
              receiptSummary.showReceipt(metadata, get());
              status.clearProblem("read-receipt");
              receiptSummary.recordDate(
                  ArtifactDate.label(artifactDates, metadata.id(), metadata.modified()));
              siteArtifacts.plans().stream()
                  .filter(p -> p.id().equals(metadata.planId()))
                  .findFirst()
                  .ifPresent(p ->
                      receiptSummary.showPlanDate(
                          p.id(), ArtifactDate.label(artifactDates, p.id(), p.modified())));
              receiptSummary.availability(
                  unavailableReason("server.rollback"), unavailableReason("server.check"));
              stateChanged.run();
            } catch (InterruptedException failure) {
              Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException failure) {
              showWorkspaceProblem(
                  "read-receipt",
                  "Open receipt",
                  "Studio couldn’t open receipt " + CommandDefaults.shortId(id) + ".",
                  failure.getCause(),
                  () -> {
                    if (focus) openReceipt(id);
                    else if (id.equals(selectedReceiptId)) loadReceipt(id, false);
                    else openReceipt(id);
                  });
            }
          }
        };
    receiptRefresh.execute();
  }

  private void cancelReceiptRead() {
    ++receiptGeneration;
    if (receiptRefresh != null) {
      receiptRefresh.cancel(true);
      receiptRefresh = null;
    }
  }

  private ServerStatus.State engineState() {
    return ServerStatus.state(lsp, site.isDemo(), enginePhase());
  }

  private void fillStatus() {
    if (toolbar != null) updateToolbarSnapshot();
    var state = engineState();
    serverStatus.update(state);
    var engine = engines.current().orElse(null);
    if (engine != null)
      serverStatus
          .control()
          .setToolTipText(
              serverStatus.control().getAccessibleContext().getAccessibleName()
                  + ": "
                  + engine.executable());
    else
      serverStatus
          .control()
          .setToolTipText(serverStatus.control().getAccessibleContext().getAccessibleName());
    refreshEnginePopover(state);
    refreshEngineProblem();
    refreshTasks();
    status.setFindings(FindingCount.item(lsp, () -> run("view.findings")));
    fillAgentStatus();
  }

  private WorkspaceEngine.Problem engineProblem() {
    if (site.isDemo()) return null;
    if (lsp instanceof LanguageServerSession session) {
      var notice = session.notice();
      if (lsp.state() == LanguageServer.State.STOPPED && session.connected()) {
        return new WorkspaceEngine.Problem(
            notice.orElse("The engine stopped."),
            null,
            null,
            "language.restart",
            Actions.get("language.restart").name());
      }
      var selection = session.savedInputFailure().orElse(null);
      if (selection != null) return LanguageConnectionPanel.savedInputProblem(selection);
    }
    if (snapshotSelectionProblem != null) return snapshotSelectionProblem;
    if (startup != null && startup.problem() != null) return startup.problem();
    if (engines.problem() != null) return engines.problem();
    if (lsp instanceof LanguageServerSession session) {
      var details = session.noticeDetails().orElse(null);
      if (details != null && session.notice().isPresent()) {
        boolean retry = session.canRetryDesignChecks();
        return new WorkspaceEngine.Problem(
            session.notice().orElseThrow(),
            null,
            details,
            retry ? "language.retry-design-checks" : null,
            retry ? "Retry" : null);
      }
    }
    return null;
  }

  private void refreshEngineProblem() {
    var problem = engineProblem();
    if (problem == null) {
      status.persistentProblem("engine", null, null, null, null);
    } else if (problem.details() != null) {
      status.persistentProblem(
          "engine",
          problem.headline(),
          "language.problem-details",
          "Details",
          () -> run("language.problem-details"));
    } else {
      var id = problem.actionId();
      status.persistentProblem(
          "engine",
          problem.headline(),
          id,
          problem.actionLabel(),
          id == null || unavailableReason(id) != null ? null : () -> run(id));
    }
  }

  private void showEngineProblemDetails() {
    var problem = engineProblem();
    if (problem == null || problem.details() == null) return;
    var action = problem.actionId();
    var headline =
        problem.reason() == null ? problem.headline() : problem.headline() + " " + problem.reason();
    Runnable recover = null;
    if (action != null && unavailableReason(action) == null) {
      if ("language.retry-selection".equals(action) && problem == snapshotSelectionProblem) {
        var attempted = rejectedSnapshot;
        if (!snapshotSelectionPending && attempted != null && EngineReadiness.accepts(lsp.state()))
          recover = () -> chooseSnapshot(attempted);
      } else {
        recover = () -> run(action);
      }
    }
    showWorkspaceDetails(
        "Engine problem details",
        headline,
        problem.details(),
        action,
        problem.actionLabel(),
        recover);
  }

  private LanguageConnectionPanel engineSettingsPanel() {
    return languageDialog != null && languageDialog.isDisplayable()
        ? (LanguageConnectionPanel) languageDialog.getContentPane()
        : null;
  }

  private boolean canRetrySavedInputs() {
    if (startup != null && startup.canRetryContext()) return true;
    if (!(lsp instanceof LanguageServerSession session) || !session.canRetrySavedInputs())
      return false;
    return session.savedInputFailure().map(LanguageConnectionPanel::failedInput).isEmpty();
  }

  private void refreshEnginePopover(ServerStatus.State state) {
    if (!serverStatus.isOpen()) return;
    serverStatus.refresh(
        state == ServerStatus.State.READY ? engineInputs() : null,
        state == ServerStatus.State.CHECKING ? ServerStatus.checkingFile(lsp) : null,
        lsp.exit().orElse(null),
        site.name(),
        engines.searching());
  }

  private void fillAgentStatus() {
    if (!agent.needsPermission()) {
      proposals.fillStatus(status);
      return;
    }
    // A waiting permission request is a decision, so it stays a link to where it is answered.
    var permission = Buttons.quiet("Agent needs permission", Buttons.Height.COMPACT);
    permission.putClientProperty("studio.actionId", "view.agent");
    permission.addActionListener(event -> run("view.agent"));
    status.setAgent(permission);
  }

  private void refreshTasks() {
    boolean checking = engineState() == ServerStatus.State.CHECKING;
    var file = checking ? ServerStatus.checkingFile(lsp) : null;
    tasks.refresh(checking, file, unavailableReason("language.disconnect") == null);
    runPane.refreshDesignCheck(checking, file, lsp);
    status.setTasks(tasks.available() ? tasks.control() : null);
  }

  private LanguageStartup.Phase enginePhase() {
    if (site.isDemo()) return null;
    if (startup != null) {
      var phase = startup.phase();
      if (phase != LanguageStartup.Phase.UNTRUSTED || !startup.trusted()) return phase;
    }
    if (lsp instanceof LanguageServerSession session && session.connected())
      return LanguageStartup.Phase.RUNNING;
    if (engines.searching()) return LanguageStartup.Phase.SEARCHING;
    return engines.current().isPresent()
        ? LanguageStartup.Phase.RUNNING
        : LanguageStartup.Phase.NO_ENGINE;
  }

  private ServerStatus.Inputs engineInputs() {
    var engine = engines.current().orElse(null);
    var selection = lsp.context().orElse(null);
    var snapshot = selection == null ? null : ServerStatus.selector(selection.snapshot());
    var registry = selection == null ? null : ServerStatus.selector(selection.registry());
    var summary =
        startup != null
            ? startup.snapshotSummary()
            : snapshot == null ? "None chosen" : CommandDefaults.shortId(snapshot);
    var archive = localScene == null ? null : localScene.selectedArchive().orElse(null);
    return new ServerStatus.Inputs(
        engine == null ? "Not identified" : engine.name(),
        engine == null ? null : engine.executable().toString(),
        summary,
        snapshot,
        registry,
        archive,
        ServerStatus.lastCheck(lsp),
        completedWorldTiles());
  }

  private int completedWorldTiles() {
    return localScene == null
        ? 0
        : localScene.streamer().map(streamer -> streamer.worldProgress().completed()).orElse(0);
  }

  private void showEngineOutput() {
    lsp.exit()
        .ifPresent(
            exit -> ServerStatus.output(exit).show(this, Actions.get("engine.output").name()));
  }

  private void restartEngine() {
    if (startup != null) {
      startup.restart();
    } else if (lsp instanceof LanguageServerSession session && !session.connected()) {
      engines
          .current()
          .ifPresent(engine ->
              session.connect(
                  List.of(engine.executable().toString(), "serve"),
                  site.root(),
                  engine.environment()));
    } else {
      lsp.restart();
    }
  }

  /// The plan and finding layers, for tests.
  LayeredScene sceneLayers() {
    return layers;
  }

  /// The scene of a local site's world, or null for a demo site, for tests.
  LocalScene localScene() {
    return localScene;
  }

  /// The plan the Plan pane shows, for tests.
  String selectedPlanId() {
    return selectedPlanId;
  }

  /// The receipt a receipt command was last opened for, for tests.
  String selectedReceiptId() {
    return selectedReceiptId;
  }

  /// The Plan pane, for tests.
  PlanPane planPane() {
    return planPane;
  }

  /// The 3D view, for tests.
  View3dPane view3dPane() {
    return view3d;
  }

  /// Whether this component's named Engine tool currently owns the editable worker session.
  public boolean ownsActiveTool(String componentId, String toolId) {
    return !disposed && tools != null && tools.ownsActiveTool(componentId, toolId);
  }

  /// Registers a module's namespaced activation action for one of its declared Engine tools.
  public org.assemblyengine.studio.api.Viewport.ToolRegistration registerAuthoringTool(
      String componentId, org.assemblyengine.studio.api.Viewport.Tool tool) {
    if (disposed) throw new IllegalStateException("This workspace is closed.");
    return tools.registerAuthoringTool(componentId, tool);
  }

  /// Starts Studio's member drawing flow for a compatible selected element.
  void startShapeTool(String member) {
    if (disposed) throw new IllegalStateException("This workspace is closed.");
    shapeDrawing.add(member);
  }

  // The drawer's Findings tab, which the docked list opens once the host exists.
  private void revealFindings() {
    dock.focusPane("findings");
  }

  /// The findings list, for tests.
  AllFindings allFindings() {
    return findings;
  }

  void clearInspectedPlan() {
    if (disposed) return;
    marks.clearPlan();
    preview.showLanguage();
    selectedPlanId = null;
    inspectingPlan = false;
    planPane.clearPlan();
    view3d.renders().clearPlan();
    stateChanged.run();
  }

  void showInspectedPlan(String id, PlanInspection.Result result) {
    showInspectedPlan(id, result, null);
  }

  private void showInspectedPlan(
      String id, PlanInspection.Result result, java.time.Instant modified) {
    if (disposed) return;
    inspectingPlan = true;
    selectedPlanId = id;
    planPane.showPlan(id, result, planMetadata(id), modified);
    view3d.renders().showPlan(id);
    refreshRenderNotice();
    if (result.status() == PlanInspection.Status.UNVERIFIED) marks.showPlan(site.root(), id);
    else marks.clearPlan();
    preview.showPlan(site.root(), id, result);
    selection.select(null);
    stateChanged.run();
  }

  void configureMutationReview(MutationReviewOpener opener) {
    mutationReviewOpener = opener;
  }

  /// Opens the diagnostic's file with the caret on the start of its range.
  void goTo(LanguageServer.Diagnostic diagnostic) {
    navigateFinding(diagnostic, false);
  }

  private void navigateFinding(LanguageServer.Diagnostic diagnostic, boolean revealEditor) {
    navigateFinding(DiagnosticLocation.from(diagnostic), revealEditor);
  }

  private void navigateFinding(
      java.util.Optional<DiagnosticLocation> location, boolean revealEditor) {
    if (location.isEmpty()) {
      status.message("This finding has no usable location in a design file.");
      return;
    }
    editor.openDiagnostic(
        location.orElseThrow(),
        result -> {
          switch (result) {
            case INVALID -> status.message("This finding has no usable location in a design file.");
            case UNAVAILABLE ->
                status.message(
                    "Studio couldn’t go to the finding because its design file is unavailable.");
            case OPENED -> {
              status.message(null);
              if (revealEditor && dock.bottomExpanded()) dock.toggleBottom();
            }
          }
        });
  }

  void jumpTo(LanguageServer.Diagnostic diagnostic) {
    for (var finding : findings.live()) {
      if (finding.diagnostic().equals(diagnostic)) {
        openFinding(finding);
        return;
      }
    }
    navigateFinding(diagnostic, true);
  }

  void showConflict(String element) {
    status.clearProblem("engine.settings");
    switch (preview.conflictResult(element)) {
      case SHOWN -> {
        status.message(null);
        view3d.showConflict(element, preview.conflictRuns(element));
        selection.select(element);
        dock.revealPreview();
      }
      case LIMIT_EXCEEDED -> status.message("This conflict is too large to show in the preview.");
      case NOT_FOUND -> status.message("Conflict is not available in the current preview.");
      case UNAVAILABLE ->
          status.problem(
              "The engine is needed to show conflicts in the preview.",
              "engine.settings",
              Actions.get("engine.settings").name(),
              () -> run("engine.settings"));
    }
  }

  /// Runs a camera move. The camera actions are available whether or not the 3D view is showing, so
  /// a move made while the pane is hidden brings the pane forward first and is never a move nobody
  /// sees.
  private void camera(Runnable move) {
    if (!view3d.isShowing()) dock.focusPane("view3d");
    move.run();
    // The layer toggles run here too, and are not a camera change the pane reports.
    if (memory != null) memory.changed();
  }

  private boolean planSelectedForPreview() {
    return selectedPlanId != null && !planPane.isReceiptShowing() && selection.current() == null;
  }

  private boolean inPlanPreviewMode() {
    return view3d.mode() == ViewMode.PLAN || view3d.mode() == ViewMode.ELEVATION;
  }

  private boolean previewShowing() {
    // Without a native peer the dock still tracks whether the pane is open and exposed.
    return view3d.isShowing()
        || (java.awt.GraphicsEnvironment.isHeadless()
            && dock.isOpen("view3d")
            && !dock.bottomExpanded());
  }

  private String showSelectionUnavailable() {
    if (planSelectedForPreview()) {
      if (!preview.isPlan(selectedPlanId)) return null;
      if (!preview.isPlanAvailable()) return "Studio couldn't show this plan's cells.";
      if (!preview.planReason().isEmpty()) return "This plan contains no cells.";
      return previewShowing() && inPlanPreviewMode() ? "The plan is already in the preview." : null;
    }
    // A visible out-of-view notice already identifies a frameable selection.
    if (view3d.selectionOutOfView() != null) return null;
    if (selection.current() == null) return "Select an element or plan to show in the preview.";
    // Framed but hidden by the cutaway or the design layer is not in view: Show in view is how
    // the builder learns what hides it.
    if (selectionHidden()) return null;
    return previewShowing() ? "The selection is already in view." : "The preview is hidden.";
  }

  /// What hides the selection after Show in view framed it, and what Reveal changed, so Restore can
  /// put back exactly that. Null when nothing is hidden or nothing was revealed.
  private record Obstruction(
      String name, Integer cut, boolean designHidden, int top, Camera before) {}

  private Obstruction obstruction, revealed;

  /// Says what keeps the framed selection out of sight: the design layer hidden, or a cutaway below
  /// its lowest block. Neither is changed until the builder asks, as a filter is not.
  private void noteObstruction(Camera before) {
    obstruction = null;
    var shown = view3d.selectionShown();
    if (shown == null) return;
    Integer cut = view3d.cutLevel();
    boolean cutHides = cut != null && shown.bottom() > cut;
    boolean designHidden = localScene != null && !localScene.designShown();
    if (!cutHides && !designHidden) {
      refreshCommandAvailability();
      return;
    }
    String text =
        designHidden && cutHides
            ? "The design layer is hidden and the 3D cutaway at Y "
                + cut
                + " is below "
                + shown.name()
                + "."
            : designHidden
                ? "The design layer is hidden, so " + shown.name() + " is not drawn."
                : "The 3D cutaway at Y "
                    + cut
                    + " hides "
                    + shown.name()
                    + ", which starts at Y "
                    + shown.bottom()
                    + ".";
    obstruction =
        new Obstruction(shown.name(), cutHides ? cut : null, designHidden, shown.top(), before);
    status.message(text, "view.reveal-selection", "Reveal", () -> run("view.reveal-selection"));
    refreshCommandAvailability();
  }

  private boolean selectionHidden() {
    var shown = view3d.selectionShown();
    if (shown == null) return false;
    Integer cut = view3d.cutLevel();
    return cut != null && shown.bottom() > cut || localScene != null && !localScene.designShown();
  }

  /// Lifts only what Show in view named, and keeps what it changed for Restore view.
  private void revealSelection() {
    var hidden = obstruction;
    if (hidden == null) return;
    obstruction = null;
    camera(() -> {
      boolean layer = hidden.designHidden() && localScene != null && !localScene.designShown();
      if (layer) localScene.toggleDesign();
      // The builder may have moved the cut since, so it is raised only while it still hides.
      Integer cut = view3d.cutLevel();
      boolean raised = hidden.cut() != null && cut != null && cut < hidden.top();
      if (raised) view3d.cutAbove(hidden.top());
      revealed =
          new Obstruction(hidden.name(), raised ? cut : null, layer, hidden.top(), hidden.before());
      status.message(
          raised && layer
              ? "Design layer shown and cutaway raised to Y " + hidden.top() + "."
              : layer
                  ? "Design layer shown."
                  : raised
                      ? "Cutaway raised to Y " + hidden.top() + " to show " + hidden.name() + "."
                      : hidden.name() + " is no longer hidden.",
          "view.restore-reveal",
          "Restore view",
          () -> run("view.restore-reveal"));
    });
    refreshCommandAvailability();
  }

  /// Puts back the cutaway, layer and camera from before Show in view, and nothing else.
  private void restoreReveal() {
    var changed = revealed;
    if (changed == null) return;
    revealed = null;
    camera(() -> {
      if (changed.cut() != null) view3d.cutAbove(changed.cut());
      if (changed.designHidden() && localScene != null && localScene.designShown())
        localScene.toggleDesign();
      if (changed.before() != null) view3d.moveTo(changed.before());
      status.result(
          changed.cut() != null
              ? "Cutaway back at Y " + changed.cut() + "."
              : "Design layer hidden again.");
    });
    refreshCommandAvailability();
  }

  private void showSelectionInPreview() {
    // The notice's Show the new elements has its own command, so this frames only the selection:
    // journey 10's plan opened in Top came from the two sharing one.
    if (!planSelectedForPreview()) {
      var before = view3d.camera();
      camera(view3d::showSelectionInView);
      noteObstruction(before);
      return;
    }
    Runnable showPlan =
        () -> {
          if (!previewShowing()) dock.revealPreview();
          camera(() -> {
            if (!inPlanPreviewMode()) view3d.setMode(ViewMode.PLAN);
          });
        };
    if (preview.isPlan(selectedPlanId)) showPlan.run();
    else selectStoredPlan(selectedPlanId, showPlan);
  }

  private void showStopInView(
      org.assemblyengine.studio.serve.Span span, org.assemblyengine.studio.serve.Span setting) {
    if (span != null && !view3d.isShowing()) dock.revealPreview();
    view3d.showStop(span, setting);
    if (span != null && memory != null) memory.changed();
  }

  void applyDesignEdit(
      org.assemblyengine.studio.serve.WorkspaceEdit edit,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    // An extension tool names its own result (Add terrace); an edit with no tool behind it keeps
    // the plain "Edit design".
    if (tools != null && tools.namesHistory())
      editor.applyWorkspaceEdit(edit, tools.drawingHistoryName(), done);
    else editor.applyWorkspaceEdit(edit, done);
  }

  private String drawingHistoryName() {
    return tools.drawingHistoryName();
  }

  @Override
  public boolean designUndoAt(Component focused) {
    if (focused == null) return false;
    if (focused instanceof javax.swing.text.JTextComponent text)
      return Boolean.TRUE.equals(text.getClientProperty("studio.designUndo"));
    // Anywhere else in this window that is not a text editor: toolbar, panes, preview, Inspector.
    // Text keeps its own history, and another window's focus is not this site's design.
    var window = SwingUtilities.getWindowAncestor(this);
    return window == null || SwingUtilities.getWindowAncestor(focused) == window;
  }

  @Override
  public String historyActionName(boolean redo, Component focus) {
    if (designUndoAt(focus)) return editor.historyName(redo, true);
    var source = editor.selectedEditor();
    return source != null && source.area() == focus
        ? editor.historyName(redo, false)
        : redo ? "Redo" : "Undo";
  }

  @Override
  public String paletteActionName(org.assemblyengine.studio.actions.StudioAction action) {
    if (action.id().equals("view.show-selection"))
      return action.name() + (planSelectedForPreview() ? ": plan" : ": selection");
    return actionName(action);
  }

  @Override
  public String actionName(org.assemblyengine.studio.actions.StudioAction action) {
    var recovery = status.actionLabel(action.id());
    if (recovery != null && action.id().startsWith("status.")) return recovery;
    if (action.id().equals("file.reload"))
      return editor != null && editor.currentDirty() ? "Reload file…" : "Reload file";
    if (action.id().equals("scene.toggle-see-through"))
      return view3d != null && view3d.isSeeThrough() ? "Hide buried cells" : "Show buried cells";
    switch (action.id()) {
      case "edit.undo-workspace-edit" -> {
        return editor.historyName(false, true);
      }
      case "edit.redo-workspace-edit" -> {
        return editor.historyName(true, true);
      }
      case "proposal.undo-accept" -> {
        return proposals == null ? action.name() : proposals.acceptUndoName();
      }
      case "view.show-new-elements" -> {
        return view3d == null ? action.name() : view3d.showNewElementsName();
      }
      case "edit.undo", "edit.redo" -> {
        return historyActionName(
            action.id().equals("edit.redo"),
            java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
      }
      default -> {}
    }
    if (tools != null && action.id().startsWith("tools.")) {
      var label = tools.drawingActionName(action.id());
      if (label != null) return label;
    }
    if (inspector != null && action.id().startsWith("inspector.")) {
      var label = inspector.formActionName(action.id());
      if (label != null) return label;
    }
    if (action.id().equals("inspector.pickLevel") && shapeDrawing != null) {
      var level = shapes.level(activeLevelId()).orElse(null);
      if (level != null)
        return org.assemblyengine.studio.shapes.MemberNames.pickLevel(level.name());
      var candidate = shapeDrawing.otherLevel();
      if (candidate != null)
        return org.assemblyengine.studio.shapes.MemberNames.pickLevel(candidate.label());
    }
    return action.name();
  }

  java.util.concurrent.CompletableFuture<java.util.Optional<String>> undoDesignEdit() {
    return replayDesignEdit(false);
  }

  java.util.concurrent.CompletableFuture<java.util.Optional<String>> redoDesignEdit() {
    return replayDesignEdit(true);
  }

  private java.util.concurrent.CompletableFuture<java.util.Optional<String>> replayDesignEdit(
      boolean redo) {
    String name = editor.historyName(redo, true);
    int separator = name.indexOf(' ');
    String named = editor.historyOutcome(redo);
    String outcome =
        named != null
            ? named
            : separator < 0
                ? name + " complete."
                : (redo ? "Redid “" : "Undid “") + name.substring(separator + 1) + "”.";
    return editor
        .replayDesign(redo)
        .thenApply(refusal -> {
          if (!disposed) {
            if (refusal.isEmpty()) inspector.refresh();
            status.message(refusal.orElse(outcome));
            // The status line is easy to miss, so the refusal also shows where the builder is
            // looking: in the preview and the Inspector.
            if (refusal.isPresent() && !EditorPanel.UNDO_CANCELED.equals(refusal.get()))
              messages.refuse(refusal.get());
            else messages.clearRefusal();
            refreshCommandAvailability();
          }
          return refusal;
        });
  }

  private PlanComparisonBrowser activeComparison() {
    return comparisonDialog != null && comparisonDialog.isDisplayable()
        ? (PlanComparisonBrowser) comparisonDialog.getContentPane()
        : null;
  }

  private void registerComparisonCommand(String id, String name) {
    siteActions.register(
        SiteActions.SiteAction.of(
                id,
                name,
                () -> {
                  var current = activeComparison();
                  if (current != null) current.invoke(id);
                })
            .availableWhen(() -> {
              var current = activeComparison();
              return current == null
                  ? "Open a comparison of two saved plans first."
                  : current.unavailable(id);
            }));
  }

  @Override
  public void run(String id) {
    run(id, selectedPlanId);
  }

  private void run(String id, String plan) {
    var reason =
        id.equals(CommandFlow.APPLY)
            ? planApplyReason(plan, unavailableReason(id))
            : unavailableReason(id);
    if (reason != null) {
      if (id.equals(ProposalController.ACCEPT)
          && proposals != null
          && proposals.deferSolveAcceptance(reason)) return;
      status.message(reason);
      return;
    }
    // The layer answers first. Built-in handlers stay in this switch until they move out one by
    // one.
    if (siteActions.has(id)) {
      siteActions.run(id);
      return;
    }
    switch (id) {
      case "status.details",
          "status.retry",
          "status.dismiss",
          "file.cancel-refresh",
          "solve.for-plan" ->
          status.runAction(id);
      case "finding.go-to-setting", "finding.go-to-source", "solve.show-in-view" ->
          messages.runPrimary(id);
      case "inspector.retry-settings",
          "inspector.retry-edit",
          "inspector.open-blocking-finding",
          "inspector.recover-setting",
          "inspector.open-settings-file" ->
          inspector.runRecovery(id);
      case "design.message-details" -> messages.toggleDetails();
      case "window.close",
          "window.minimize",
          "window.zoom",
          "window.full-screen",
          "window.bring-all-to-front",
          "window.welcome",
          "window.next" ->
          MenuBars.runWindowAction(id, this);
      case "edit.undo-workspace-edit" -> undoDesignEdit();
      case "edit.redo-workspace-edit" -> redoDesignEdit();
      case "inspector.addSetting",
          "inspector.cancelSettingDraft",
          "inspector.removeSetting",
          "inspector.removeField",
          "inspector.removeRow",
          "inspector.addRow",
          "inspector.addSiteSetting",
          "inspector.removeSiteSetting",
          "inspector.resetToSite",
          "inspector.addReference",
          "inspector.removeReference",
          "inspector.pickReference",
          "inspector.cancelPick",
          "inspector.saveRequiredSiteSettings",
          "inspector.cancelRequiredSiteSettings",
          "inspector.addShape" ->
          inspector.runFormAction(id);
      case "inspector.redraw" -> shapeDrawing.redraw(activeShapeId());
      case "inspector.changeHeight" -> {
        if (tools.session().hasRedrawHeightOffer()) tools.changeRedrawnHeight();
        else shapeDrawing.changeHeight(activeShapeId());
      }
      case "inspector.addPoint" -> shapeDrawing.addPoint(activeShapeId());
      case "inspector.pickLevel" -> shapeDrawing.pickLevel(activeLevelId());
      case "inspector.editWithKeys" -> camera(view3d::focusFirstGrip);
      case "scene.next-shape", "scene.previous-shape" ->
          shapes.cycle(id.equals("scene.next-shape") ? 1 : -1, this);
      case "agent.start",
          "agent.configure",
          "agent.stop",
          "agent.send",
          "agent.attach-annotation",
          "agent.remove-annotation",
          "agent.check-receipts",
          "agent.cancel",
          "agent.allow",
          "agent.reject" ->
          agent.run(id);
      case "app.palette" -> CommandPalette.show(this, this);
      case "app.settings" -> showSettings(null);
      case "app.reopen-sites" -> toggleReopenSites();
      case "help.keymap" -> HelpDialogs.showShortcuts(this, this);
      case "help.view-controls" -> HelpDialogs.showViewControls(this, this);
      case "help.findings" -> HelpDialogs.showFindingDocumentation(this);
      case "help.engine" -> HelpDialogs.showEngineDocumentation(this);
      case "help.about" -> HelpDialogs.showAbout(this);
      case "go.back" -> editor.goBack();
      case "go.source-change" -> editor.revealSourceChange();
      case "go.forward" -> editor.goForward();
      case "edit.complete" -> editor.complete();
      case "edit.format-document" -> editor.formatDocument();
      case "go.definition" -> editor.definition();
      case "go.references" -> editor.references();
      case "go.hover" -> editor.hover();
      case "go.select-element-in-preview" ->
          editor
              .editorElementAtAction()
              .ifPresent(element -> {
                if (preview.isPlanShowing()) clearInspectedPlan();
                if (view3d.mode() == ViewMode.RENDER || view3d.mode() == ViewMode.PROFILE)
                  view3d.setMode(ViewMode.SCENE);
                selection.select(element.name(), Path.of(element.path()));
                dock.revealPreview();
                inspector.showElementTab();
              });
      case "engine.settings", "language.choose-engine" -> showSettings(SettingsDialog.Page.ENGINE);
      case "language.use-default-engine" -> engines.useDefault();
      case "engine.connection" -> openEngineSettings(null);
      case "engine.details" -> {
        var state = engineState();
        serverStatus.show(
            state == ServerStatus.State.READY ? engineInputs() : null,
            state == ServerStatus.State.CHECKING ? ServerStatus.checkingFile(lsp) : null,
            lsp.exit().orElse(null),
            site.name(),
            engines.searching());
      }
      case "engine.change-snapshot" ->
          openEngineSettings(LanguageConnectionPanel.Input.WORLD_SNAPSHOT);
      case "engine.change-block-list" ->
          openEngineSettings(LanguageConnectionPanel.Input.BLOCK_LIST);
      case "engine.output" -> showEngineOutput();
      case "engine.keep-waiting" -> {
        banners.keepWaiting();
        editor.refresh(false);
      }
      case "language.disconnect" -> ((LanguageServerSession) lsp).disconnect();
      case "language.trust" -> startup.trust();
      case "language.forget-trust" -> startup.forgetTrust();
      case "language.restart" -> restartEngine();
      case "language.start" -> {
        var panel = engineSettingsPanel();
        if (panel != null && panel.canStart()) panel.startEngine();
        else restartEngine();
      }
      case "language.problem-details" -> showEngineProblemDetails();
      case "language.refresh-saved-files" -> engineSettingsPanel().refreshStored();
      case "language.retry-selection" -> {
        var panel = engineSettingsPanel();
        if (panel != null && panel.canRetrySelection()) panel.retrySelection();
        else if (rejectedSnapshot != null) chooseSnapshot(rejectedSnapshot);
      }
      case "language.retry-saved-files" -> {
        if (startup != null && startup.canRetryContext()) startup.retryContext();
        else ((LanguageServerSession) lsp).retrySavedInputs();
      }
      case "language.retry-design-checks" -> ((LanguageServerSession) lsp).retryDesignChecks();
      case "language.retry-preferences" -> {
        if (startup != null && startup.canRetryPreferences()) startup.retryPreferences();
        else engines.retryPreferences();
      }
      case "scene.retry-preview" -> localScene.retry();
      case "scene.cancel-loading", "scene.retry-loading", "scene.loading-details" ->
          view3d.runPreviewProgress(id);
      case "scene.retry-renders", "scene.render-details" -> view3d.renders().runRecovery(id);
      case "scene.retry-overlay" -> view3d.retryOverlay();
      case "scene.retry-edit" -> view3d.retryEdit();
      case "design.cancel-save" -> inspector.cancelSave();
      case "scene.finding-source" -> marks.goToFindingSource();
      case "scene.open-blocking-finding" -> view3d.openBlockingFinding();
      case "scene.go-to-solving-element" -> goToSolvingElement();
      case "scene.plan-cell-details" -> view3d.showPlanCellDetails();
      case "handles.open-design-file" -> handles.openDesignFile();
      case "solve.last-element" -> solveLastTarget();
      case "solve.out-of-date" -> solveOutOfDate();
      case "solve.options" -> toolbar.showSolveMenu();
      case "solve.cancel" -> {
        if (proposals.staleSolveRunning()) proposals.cancelStaleSolve();
        else if (extensions != null) extensions.cancelSolveWait();
      }
      case "view.theme-dark" -> changeTheme.accept(Theme.DARK);
      case "view.theme-light" -> changeTheme.accept(Theme.LIGHT);
      case "view.theme-hc" -> changeTheme.accept(Theme.HIGH_CONTRAST);
      case "view.soft-wrap-source" -> toggleSourceSoftWrap();
      case "view.site" -> dock.togglePane("site");
      case "tools.select" -> {
        if (tools.unavailableReason("tools.cancel") == null) tools.run("tools.cancel");
        else dock.focusPane("view3d");
      }
      case "go.newest-plan" -> {
        selectStoredPlan(siteArtifacts.plans().getFirst().id());
      }
      case "go.newest-receipt" -> {
        openReceipt(siteArtifacts.receipts().getFirst().id());
      }
      case "file.open-plan" -> {
        if (standalonePlanDialog != null && standalonePlanDialog.isDisplayable()) {
          standalonePlanDialog.toFront();
        } else {
          standalonePlanDialog = PlanBrowser.chooseDirectory(this);
          if (standalonePlanDialog != null)
            ArtifactBrowser.attachActions(standalonePlanDialog, this);
        }
      }
      case "file.start-from-server" -> StartFromServer.show(this, preferences, openSite);
      case "view.plan" -> dock.togglePane("plan");
      case "plan.compare" -> {
        if (comparisonDialog == null || !comparisonDialog.isDisplayable()) {
          comparisonDialog =
              site.isDemo()
                  ? PlanComparisonBrowser.showDemo(this)
                  : PlanComparisonBrowser.showLocal(this, site.root());
          PlanComparisonBrowser.attachActions(comparisonDialog, this);
          var browser = (PlanComparisonBrowser) comparisonDialog.getContentPane();
          var plans = siteArtifacts.plans().stream().map(SiteArtifacts.Plan::id).toList();
          int at = plans.indexOf(plan);
          if (at >= 0) browser.seed(at + 1 < plans.size() ? plans.get(at + 1) : null, plan);
          browser.route(this::run, target -> planApplyReason(target, applyCommandReason()));
        } else comparisonDialog.toFront();
      }
      case "plan.retry-read" -> selectStoredPlan(selectedPlanId);
      case "plan.cancel-materials" -> planPane.material().cancel();
      case "plan.retry-materials" -> planPane.material().retry();
      case "receipt.retry-read" -> loadReceipt(selectedReceiptId, true);
      case "view.findings" -> findings.show(status);
      case "finding.open-element" -> jumpTo(inspector.firstFinding());
      case "finding.open-line" -> editor.openFindingAtAction();
      case "finding.close" -> {
        if (inlineEditor != null) inlineEditor.closeCard();
      }
      case "finding.fix" -> {
        if (inlineFinding != null) editor.applyFindingFix(inlineFinding.diagnostic());
      }
      case "view.runs" -> {
        // Focused through the host, not only shown, so a retry still putting focus back into a
        // pane that was just restored stops and does not take it from the list.
        dock.focusPane("run");
        SwingUtilities.invokeLater(runPane::focusList);
      }
      case "view.tasks" -> tasks.show();
      case "run.cancel" -> runLog.cancelSelected();
      case "plan.retry-renders" -> planPane.refreshRenders();
      case "plan.stop-render" -> planPane.renders().stopRender();
      case "run.clear-finished" -> runLog.clearFinished();
      case "view.material" -> showMaterial();
      case "view.inspector" -> dock.togglePane("inspector");
      case "view.pin-inspector" -> pinInspector(!inspectorPinned());
      case "view.agent" -> {
        boolean closing = "agent".equals(dock.focusedPane());
        dock.togglePane("agent");
        if (!closing && agent.needsPermission()) agent.focusPermission();
      }
      case "view.3d" -> dock.togglePane("view3d");
      case "view.editor" -> dock.focusPane("editor");
      case "view.review" -> {
        if ("review".equals(dock.focusedPane())) dock.togglePane("review");
        else proposals.focusReviewTab();
      }
      case "tools.scratch",
          "tools.coordinates",
          "tools.insert",
          "tools.remove",
          "tools.box",
          "tools.pick",
          "tools.pick-selected",
          "tools.pick-remove",
          "tools.range",
          "tools.commit",
          "tools.cancel",
          "tools.draw",
          "tools.draw-add",
          "tools.draw-height",
          "tools.draw-remove",
          "tools.raise-box-top",
          "tools.lower-box-top",
          "tools.raise-box-bottom",
          "tools.lower-box-bottom",
          "tools.cancel-job" ->
          tools.run(id);
      case "handles.next",
          "handles.previous",
          "handles.left",
          "handles.right",
          "handles.forward",
          "handles.back",
          "handles.up",
          "handles.down",
          "handles.cancel" ->
          handles.run(id);
      case "scene.choose-assets" -> {
        if (localScene != null) localScene.chooseArchive();
      }
      case "scene.dismiss-asset-hint" -> {
        if (localScene != null) localScene.dismissAssetHint();
      }
      case "scene.clear-assets" -> {
        if (localScene != null) localScene.clearArchive();
      }
      case "camera.orbit-left" -> camera(() -> view3d.orbitSteps(-1, 0));
      case "camera.orbit-right" -> camera(() -> view3d.orbitSteps(1, 0));
      case "camera.orbit-up" -> camera(() -> view3d.orbitSteps(0, 1));
      case "camera.orbit-down" -> camera(() -> view3d.orbitSteps(0, -1));
      case "camera.pan-left" -> camera(() -> view3d.panSteps(-1, 0));
      case "camera.pan-right" -> camera(() -> view3d.panSteps(1, 0));
      case "camera.pan-up" -> camera(() -> view3d.panSteps(0, 1));
      case "camera.pan-down" -> camera(() -> view3d.panSteps(0, -1));
      case "camera.zoom-in" -> camera(() -> view3d.zoomIn());
      case "camera.zoom-out" -> camera(() -> view3d.zoomOut());
      case "camera.fly-forward" -> camera(() -> view3d.flySteps(1, 0, 0));
      case "camera.fly-back" -> camera(() -> view3d.flySteps(-1, 0, 0));
      case "camera.fly-left" -> camera(() -> view3d.flySteps(0, -1, 0));
      case "camera.fly-right" -> camera(() -> view3d.flySteps(0, 1, 0));
      case "camera.fly-up" -> camera(() -> view3d.flySteps(0, 0, 1));
      case "camera.fly-down" -> camera(() -> view3d.flySteps(0, 0, -1));
      case "camera.go-to" -> camera(() -> view3d.promptGoTo());
      case "camera.reset" -> camera(() -> view3d.resetCamera());
      case "camera.cut-above" -> camera(() -> view3d.promptCut());
      case "camera.cut-raise" -> camera(() -> view3d.stepCut(1));
      case "camera.cut-lower" -> camera(() -> view3d.stepCut(-1));
      case "camera.cut-clear" -> camera(() -> view3d.cutAbove(null));
      case "scene.toggle-world" -> {
        if (localScene != null) camera(localScene::toggleWorld);
      }
      case "scene.toggle-design" -> {
        if (localScene != null) camera(localScene::toggleDesign);
      }
      case "scene.toggle-outlines" -> camera(view3d::toggleOutlines);
      case "slice.toggle-world",
          "slice.toggle-write",
          "slice.toggle-clear",
          "slice.toggle-adopt",
          "slice.toggle-held",
          "slice.toggle-conflict",
          "slice.toggle-below",
          "slice.reset-filters" ->
          camera(() -> view3d.runSliceFilter(id));
      case "scene.mode-3d" -> camera(() -> view3d.setMode(ViewMode.SCENE));
      case "scene.mode-plan" -> camera(() -> view3d.setMode(ViewMode.PLAN));
      case "scene.mode-elevation" -> camera(() -> view3d.setMode(ViewMode.ELEVATION));
      case "scene.mode-profile" -> camera(() -> view3d.setMode(ViewMode.PROFILE));
      case "scene.mode-render" -> {
        if (!view3d.isShowing()) dock.revealPreview();
        view3d.setMode(ViewMode.RENDER);
        if (memory != null) memory.changed();
      }
      case "scene.toggle-see-through" -> {
        camera(() -> view3d.setSeeThrough(!view3d.isSeeThrough()));
        arrangementChanged();
      }
      case "scene.toggle-plan" -> camera(marks::togglePlan);
      case "scene.toggle-findings" -> camera(marks::toggleFindings);
      case "view.annotations" -> dock.togglePane("annotations");
      case "scene.toggle-annotations",
          "annotations.toggle-through-terrain",
          "annotations.add-by-click" ->
          camera(() -> annotations.run(id));
      case "annotations.add-at",
          "annotations.copy",
          "annotations.edit",
          "annotations.relink",
          "annotations.remove",
          "annotations.mark-done",
          "annotations.reopen",
          "annotations.refresh" ->
          annotations.run(id);
      case "scene.show-finding" ->
          camera(() -> marks.showFinding(findings.selectedFinding(), status::message));
      case "scene.select-at-target" -> {
        if (localScene != null) camera(localScene::selectAtTarget);
      }
      case "view.copy-position" -> copyPosition();
      case "view.zoom-in" -> camera(view3d::zoomIn);
      case "view.zoom-out" -> camera(view3d::zoomOut);
      case "view.zoom-reset" -> camera(view3d::zoomFit);
      case "view.nearest-design-layer" -> camera(view3d::showNearestDesignLayer);
      case "view.nearest-changed-layer" -> camera(view3d::showNearestChangedLayer);
      case "view.show-selection" -> showSelectionInPreview();
      case "view.reveal-selection" -> revealSelection();
      case "view.restore-reveal" -> restoreReveal();
      case "view.show-new-elements" -> camera(view3d::showNewElements);
      case "view.dismiss-new-elements" -> view3d.dismissNewElements();
      case "extensions.disable" -> disableExtension();
      case "extensions.manage" -> manageExtensions();
      case "window.reset-layout" -> {
        if (paneResize != null) paneResize.finish(false);
        dock.resetLayout();
      }
      case "window.resize-panes" -> {
        if (paneResize == null || !paneResize.active())
          paneResize = PaneResize.start(dock.component(), this::status, () -> paneResize = null);
      }
      case "demo.ready" -> serverState(LanguageServer.State.READY);
      case "demo.paused" -> serverState(LanguageServer.State.PAUSED);
      case "demo.reloading" -> serverState(LanguageServer.State.RELOADING);
      case "demo.stopped" -> serverState(LanguageServer.State.STOPPED);
      case "go.next-finding" -> findings.navigate(1, inlineFinding);
      case "go.prev-finding" -> findings.navigate(-1, inlineFinding);
      case "job.preview-result",
          "proposal.review",
          "proposal.review-files",
          "proposal.open-conflicting-file",
          "proposal.refresh",
          "proposal.accept",
          "proposal.cancel-accept",
          "proposal.accept-file",
          "proposal.reject-file",
          "checkpoint.save",
          "proposal.send-back",
          "proposal.reject",
          "proposal.undo-accept",
          "review.reveal-change",
          "review.accept-change",
          "review.reject-change",
          "review.return-to-chat",
          "checkpoint.recover" ->
          proposals.run(id);
      case ProposalController.TOGGLE_PREVIEW -> proposals.togglePreview();
      case "diff.next-change" -> {
        var diff = DiffView.focused();
        if (diff != null) diff.nextChange();
      }
      case "diff.prev-change" -> {
        var diff = DiffView.focused();
        if (diff != null) diff.previousChange();
      }
      case "file.open-site" -> chooseSite();
      case "file.choose-recent-site" ->
          toolbar.showSites(
              preferences == null
                  ? List.of(site.root())
                  : preferences.recentSites().stream()
                      .map(StudioPreferences.RecentSite::path)
                      .toList(),
              site.root(),
              openSite);
      case "site.snapshots" ->
          toolbar.showSnapshots(
              StoredInputs.choices(
                  commandFacts.snapshots(),
                  org.assemblyengine.studio.artifacts.SiteArtifacts.digest(
                      acceptedSnapshotSelector()),
                  startup == null ? null : startup.rememberedSnapshot()),
              acceptedSnapshotSelector(),
              this::chooseSnapshot);
      case "site.snapshot-details" -> {
        var selector = acceptedSnapshotSelector();
        if (selector == null) return;
        var file = toolbarSnapshot(selector);
        boolean canChange = file == null && unavailableReason("engine.change-snapshot") == null;
        showWorkspaceDetails(
            "World snapshot details",
            file == null
                ? "The selected world snapshot’s file is unavailable."
                : ArtifactDate.fileTime(file.modified())
                    + " · "
                    + (file.kind().equals("manifest") ? "Whole site" : "Tile"),
            selector,
            "engine.change-snapshot",
            Actions.get("engine.change-snapshot").name(),
            canChange ? () -> run("engine.change-snapshot") : null);
      }
      case "file.refresh-site" -> refreshSiteFiles();
      case NewDesignFileDialog.ACTION -> newDesignFile("");
      case "file.add-example-design" -> addExampleDesign();
      case "file.open-design", "file.copy-relative-path" -> tree.run(id);
      case "go.file" -> filePicker().show(this);
      case "go.element" -> {
        if (elementDialog != null && elementDialog.isDisplayable()) elementDialog.toFront();
        else {
          elementDialog =
              ElementNavigator.open(
                  this,
                  lsp.elements(),
                  element -> {
                    if (!disposed) selectTreeElement(element);
                  },
                  this);
        }
      }
      case "go.line" -> goToLine();
      case "file.save" -> {
        // Save follows the keyboard: in a kit pane it saves the kit, not the open design file.
        var kit = focusedKit();
        if (kit != null) kitPanes.save(kit);
        else editor.saveCurrent(outcome -> saved(outcome, () -> {}));
      }
      case "file.save-all" -> saveAll(() -> {});
      case "file.reload" -> reloadCurrent();
      case EditorPanel.RELOAD_FROM_DISK -> reloadFromDisk();
      case EditorPanel.KEEP_MY_VERSION -> keepMyVersion();
      case "file.close-tab" -> closeTab();
      case "file.next-tab" -> editor.nextTab();
      case "edit.undo" -> editor.undoCurrent();
      case "edit.redo" -> editor.redoCurrent();
      case "edit.cut", "edit.copy", "edit.paste", "edit.delete", "edit.select-all" ->
          editor.clipboardAction(id);
      case "edit.toggle-comment" -> editor.toggleCommentCurrent();
      case "edit.find" -> editor.showFind();
      case "edit.replace" -> editor.showReplace();
      case "edit.rename-element" -> renameElement();
      case "edit.check-format" -> {
        if (formatCheckDialog == null || !formatCheckDialog.isDisplayable()) {
          formatCheckDialog = FormatCheckPanel.show(this, site.root(), localCommandRuns, engines);
          LocalCommandPanel.attachActions(formatCheckDialog, this);
        } else formatCheckDialog.toFront();
      }
      case "edit.format" -> {
        if (formatRewriteDialog == null || !formatRewriteDialog.isDisplayable()) {
          formatRewriteDialog =
              FormatRewritePanel.show(this, site.root(), localCommandRuns, formatSession, engines);
          LocalCommandPanel.attachActions(formatRewriteDialog, this);
        } else formatRewriteDialog.toFront();
      }
      case "server.apply", "server.rollback" -> {
        if (mutationDialog != null
            && mutationDialog.isDisplayable()
            && ((MutationPanel) mutationDialog.getContentPane()).busyDialog()) {
          mutationDialog.toFront();
          return;
        }
        closeMutationReview.run();
        closeMutationReview = () -> {};
        var mode =
            id.equals("server.apply") ? MutationReview.Mode.APPLY : MutationReview.Mode.ROLLBACK;
        closeMutationReview =
            mutationReviewOpener.open(site.root(), preferences, mutationRuns, mode, plan);
      }
      case "server.apply-dry-run" ->
          openForm(
              applyDryRunDialog,
              defaults ->
                  applyDryRunDialog =
                      ApplyDryRunPanel.show(
                          this, site.root(), preferences, localCommandRuns, engines, defaults));
      case "server.fetch-world" ->
          openForm(
              fetchWorldDialog,
              defaults -> {
                fetchWorldDialog =
                    FetchWorldPanel.show(
                        this,
                        site.root(),
                        preferences,
                        localCommandRuns,
                        memory,
                        engines,
                        defaults);
                ((LocalCommandPanel) fetchWorldDialog.getContentPane())
                    .snapshotInUse(this::usesSnapshot);
                return fetchWorldDialog;
              });
      case "server.recovery" -> {
        if (recoveryDialog == null || !recoveryDialog.isDisplayable())
          recoveryDialog = RecoveryPanel.show(this, site.root(), mutationRuns);
        else recoveryDialog.toFront();
      }
      case "server.servers" -> {
        if (serversDialog == null || !serversDialog.isDisplayable())
          serversDialog =
              ServerConfigurationPanel.show(this, preferences, site.root(), this::useServer);
        else serversDialog.toFront();
      }
      case "servers.add-server", "servers.edit-server", "servers.add-site" -> {
        // The commands work on the file the Servers window has loaded, so they open it first.
        if (serversDialog == null || !serversDialog.isDisplayable())
          serversDialog =
              ServerConfigurationPanel.show(this, preferences, site.root(), this::useServer);
        else serversDialog.toFront();
        ServerConfigurationPanel.of(serversDialog)
            .edit(
                switch (id) {
                  case "servers.add-server" -> ServerEditPanel.Mode.ADD_SERVER;
                  case "servers.edit-server" -> ServerEditPanel.Mode.EDIT_SERVER;
                  default -> ServerEditPanel.Mode.ADD_SITE;
                });
      }
      case "server.check" ->
          openForm(
              checkEvidenceDialog,
              defaults ->
                  checkEvidenceDialog =
                      CheckEvidencePanel.show(
                          this, site.root(), localCommandRuns, engines, defaults));
      case "plan.again" -> {
        if (hasPendingSolve()) showPlanSolveStep();
        else openForm(planGenerationDialog, defaults -> openPlanForm(defaults));
      }
      case "plan.repeat" -> repeatPlan();
      case "operation.verify" -> verifyOperation();
      case "plan.render" ->
          openForm(
              renderAllDialog,
              plan,
              defaults ->
                  renderAllDialog =
                      RenderAllPanel.show(this, site.root(), localCommandRuns, engines, defaults));
      case "plan.note" ->
          openForm(
              receiptNoteDialog,
              defaults ->
                  receiptNoteDialog =
                      ReceiptNotePanel.show(
                          this, site.root(), localCommandRuns, engines, defaults));
      case "app.quit" -> {
        if (appQuit == null) closeWindow();
        else appQuit.run();
      }
      default -> showCommandOrExplain(id);
    }
  }

  private void refreshOpenForms() {
    var forms = new java.util.ArrayList<javax.swing.JDialog>();
    for (var dialog :
        java.util.Arrays.asList(
            planGenerationDialog,
            renderAllDialog,
            receiptNoteDialog,
            fetchWorldDialog,
            applyDryRunDialog,
            checkEvidenceDialog,
            mutationDialog)) if (dialog != null && dialog.isDisplayable()) forms.add(dialog);
    if (forms.isEmpty()) return;
    loadDefaults(defaults -> {
      for (var dialog : forms) {
        if (!dialog.isDisplayable()) continue;
        if (dialog.getContentPane() instanceof LocalCommandPanel local)
          local.refreshDefaults(defaults);
        else if (dialog.getContentPane() instanceof MutationPanel mutation)
          mutation.refreshDefaults(defaults);
      }
    });
  }

  private void bindCommandResults() {
    if (planGenerationDialog != null)
      LocalCommandPanel.bindResultAction(planGenerationDialog, this::commandResultAction);
    if (renderAllDialog != null)
      LocalCommandPanel.bindResultAction(renderAllDialog, this::commandResultAction);
  }

  void commandResultAction(LocalCommandRuns.Entry entry) {
    if (!entry.renderFindings().isEmpty()) {
      findings.showEarlier(entry, status);
    } else if (entry.report() != null
        && entry.report().observation()
            instanceof org.assemblyengine.studio.cli.CommandReport.Plan refusedPlan
        && refusedPlan.result() instanceof org.assemblyengine.studio.cli.PlanEvents.Refused refused
        && refused.needsSolve()) {
      solveForPlan(refused.solveElements());
    } else if (entry.report() != null
        && entry.report().observation()
            instanceof org.assemblyengine.studio.cli.CommandReport.Plan plan
        && plan.result() instanceof org.assemblyengine.studio.cli.PlanEvents.Finished finished) {
      selectStoredPlan(finished.planId());
      // The form has closed, so its result line no longer says the plan came with warnings.
      // Cells already in place are a result, not findings, and are said as one.
      int count = finished.problems().size();
      if (count > 0)
        planResult(
            finished.planId(),
            "Plan created with " + (count == 1 ? "1 finding." : count + " findings."));
      else if (!finished.findings().isEmpty())
        planResult(finished.planId(), "Plan created. " + finished.counted());
    } else if (entry.operation.equals("renderAll")) {
      var arguments = entry.invocation.arguments();
      // Journey 12: the form closes when the render finishes, and nothing on screen said so.
      var said = renderFinished(entry.invocations);
      if (renderedPlan(entry.invocations) instanceof String plan) planResult(plan, said);
      else {
        planResult = null;
        status.result(said);
      }
      if (arguments.size() == 9)
        selectStoredPlan(
            arguments.get(2),
            () -> {
              view3d.setMode(ViewMode.RENDER);
              view3d.renders().selectRender(arguments.get(6), arguments.get(8));
            });
    }
  }

  /// Keeps a result that names `plan` in the status bar until the builder dismisses it, another
  /// message replaces it, or the plan is deleted or replaced. Review of journey 13: "Plan created
  /// with 2 findings." stayed after that plan was deleted, and after a newer plan took its place.
  private void planResult(String plan, String text) {
    planResult = new PlanResult(plan, artifactGeneration, null, null);
    status.result(planResult.key(), text);
  }

  /// Takes back the kept result about a plan once a read of the site's saved files begun after it
  /// finds the plan gone, written again, or followed by a plan that was not there before.
  private void followPlanResult(long generation) {
    var kept = planResult;
    if (kept == null || generation <= kept.after()) return;
    var plan = siteArtifacts.plans().stream().filter(p -> p.id().equals(kept.plan())).findFirst();
    var plans =
        siteArtifacts.plans().stream()
            .map(SiteArtifacts.Plan::id)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    boolean holds =
        plan.isPresent()
            && (kept.plans() == null
                || (java.util.Objects.equals(plan.get().modified(), kept.modified())
                    && kept.plans().containsAll(plans)));
    if (!holds) {
      planResult = null;
      status.clearResult(kept.key());
    } else if (kept.plans() == null)
      planResult = new PlanResult(kept.plan(), kept.after(), plan.get().modified(), plans);
  }

  /// The plan a render's command names, or null for a command of another form.
  private static String renderedPlan(List<org.assemblyengine.studio.cli.Invocation> renders) {
    var first = renders.getFirst().arguments();
    return first.size() == 9 ? first.get(2) : null;
  }

  /// What the status bar says once a render has finished and its form has closed: what was drawn,
  /// and where to see it.
  static String renderFinished(List<org.assemblyengine.studio.cli.Invocation> renders) {
    var first = renders.getFirst().arguments();
    // Only a command of the form the selection beside reads names the plan and the view.
    if (first.size() != 9)
      return renders.size() == 1
          ? "Render finished. It shows in Render and under Renders in the Plan pane."
          : "Render finished: "
              + renders.size()
              + " views. They show in Render and under Renders in the Plan pane.";
    var plan = CommandDefaults.shortId(first.get(2));
    return renders.size() == 1
        ? "Render finished: the "
            + first.get(6)
            + " view of plan "
            + plan
            + ". It shows in Render and under Renders in the Plan pane."
        : "Render finished: "
            + renders.size()
            + " views of plan "
            + plan
            + ". They show in Render and under Renders in the Plan pane.";
  }

  /// Opens the Servers window on what a command form could not use. The form offers choosing
  /// another file itself, so this is only reached to add a server, add the site or see why a file
  /// does not read.
  void recoverServerInputs(ServerInputs.Recovery request) {
    // Seeing why a file does not read changes nothing, so it needs no more than the window does.
    var action =
        request.trouble() == CommandDefaults.Trouble.UNREADABLE
            ? "server.servers"
            : "servers.add-server";
    if (unavailableReason(action) != null) return;
    run("server.servers");
    if (serversDialog == null) return;
    ServerConfigurationPanel.of(serversDialog)
        .recover(request, site.root(), preferences == null ? null : preferences.directory());
  }

  /// "Use this server" in the Servers window is an explicit choice for the site that is open, so
  /// the site's command forms start with it from now on. The window is answered once the choice has
  /// been checked and taken, and says nothing of it before.
  ///
  /// @param file a file the Servers window has loaded, which it does only for one outside this site
  private void useServer(
      Path file, ServerConfiguration.Server server, Consumer<SiteServerChoice.Outcome> answer) {
    serverChoice.use(
        file, server.name(), new SiteState.ServerFacts(server.sandbox(), server.port()), answer);
  }

  /// The site's remembered state, which a command form reads its server from and writes it to.
  SiteMemory siteMemory() {
    return memory;
  }

  /// Loads the site's choices off the event thread, then opens the confirmation with them, so a
  /// field is a picker over what is on disk and the form never waits on the file system.
  private void openForm(
      javax.swing.JDialog existing,
      java.util.function.Function<CommandDefaults, javax.swing.JDialog> open) {
    openForm(existing, null, open);
  }

  private void openForm(
      javax.swing.JDialog existing,
      String plan,
      java.util.function.Function<CommandDefaults, javax.swing.JDialog> open) {
    long request = plan == null ? 0 : ++renderRequest;
    if (existing != null && existing.isDisplayable()) {
      if (plan != null && existing.getContentPane() instanceof RenderAllPanel render) {
        loadDefaults(
            plan,
            defaults -> {
              if (request == renderRequest && existing.isDisplayable())
                render.choosePlan(plan, defaults);
            });
      }
      existing.toFront();
      return;
    }
    loadDefaults(
        plan == null ? selectedPlanId : plan,
        defaults -> {
          if (plan != null && request != renderRequest) return;
          if (plan != null && !plan.equals(defaults.plan())) {
            planUnavailable(defaults);
            return;
          }
          var dialog = open.apply(defaults);
          if (dialog != null) LocalCommandPanel.attachActions(dialog, this);
          bindCommandResults();
        });
  }

  private void planUnavailable(CommandDefaults defaults) {
    status.clearProblem("plan-unavailable");
    String text = "The selected plan is no longer available.";
    // Use the fresh list rather than the older Plan pane list that led here.
    if (defaults.plans().isEmpty()) status.message(text);
    else
      status.problem(
          "plan-unavailable",
          text,
          "status.retry",
          "Select newest plan",
          () -> {
            status.clearProblem("plan-unavailable");
            selectStoredPlan(defaults.plans().getFirst());
          });
  }

  private void loadDefaults(java.util.function.Consumer<CommandDefaults> use) {
    loadDefaults(selectedPlanId, use);
  }

  private void loadDefaults(String plan, java.util.function.Consumer<CommandDefaults> use) {
    loadDefaults(plan, selectedReceiptId, use);
  }

  private void loadDefaults(
      String plan, String receipt, java.util.function.Consumer<CommandDefaults> use) {
    var accepted = lsp.context().orElse(null);
    var state = memory == null ? null : memory.state();
    new javax.swing.SwingWorker<CommandDefaults, Void>() {
      @Override
      protected CommandDefaults doInBackground() throws Exception {
        return CommandDefaults.load(site.root(), preferences, accepted, plan, receipt, state);
      }

      @Override
      protected void done() {
        if (disposed) return;
        try {
          var defaults = get();
          status.clearProblem("stored-files");
          use.accept(defaults);
        } catch (InterruptedException failure) {
          Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException failure) {
          showWorkspaceProblem(
              "stored-files",
              "Read saved site files",
              "Studio couldn’t read saved files for " + site.name() + ".",
              failure.getCause(),
              () -> loadDefaults(plan, receipt, use));
        }
      }
    }.execute();
  }

  @Override
  public String unavailableReason(String id) {
    if (siteActions.has(id)) {
      return disposed ? "This site is closed." : siteActions.unavailableReason(id);
    }
    Actions.get(id);
    if (disposed) return "This site is closed.";
    return switch (id) {
      case "status.details", "status.retry", "status.dismiss" ->
          status.hasAction(id) ? null : "There is no status message with this action.";
      case "file.cancel-refresh" -> fileRefresh == null ? "No site file refresh is running." : null;
      case "window.close",
          "window.minimize",
          "window.zoom",
          "window.full-screen",
          "window.bring-all-to-front",
          "window.welcome",
          "window.next" ->
          MenuBars.windowActionUnavailableReason(id, this);
      case "tools.scratch",
          "tools.coordinates",
          "tools.insert",
          "tools.remove",
          "tools.box",
          "tools.pick",
          "tools.pick-selected",
          "tools.pick-remove",
          "tools.range",
          "tools.commit",
          "tools.cancel",
          "tools.draw",
          "tools.draw-add",
          "tools.draw-height",
          "tools.draw-remove",
          "tools.raise-box-top",
          "tools.lower-box-top",
          "tools.raise-box-bottom",
          "tools.lower-box-bottom",
          "tools.cancel-job" ->
          tools == null ? "This workspace is still opening." : tools.unavailableReason(id);
      case "handles.next",
          "handles.previous",
          "handles.left",
          "handles.right",
          "handles.forward",
          "handles.back",
          "handles.up",
          "handles.down",
          "handles.cancel" ->
          handles == null ? "This workspace is still opening." : handles.unavailableReason(id);
      case "file.start-from-server" ->
          preferences == null
              ? "Studio settings are unavailable, so you can’t start a site from a server."
              : null;
      case "file.open-design", "file.copy-relative-path" -> tree.unavailableReason();
      case NewDesignFileDialog.ACTION -> newDesignFileUnavailableReason();
      case "file.add-example-design" -> newDesignFileUnavailableReason();
      case "file.choose-recent-site" -> null;
      case "site.snapshots" ->
          commandFacts.snapshots().isEmpty() && acceptedSnapshotSelector() == null
              ? "Fetch a world snapshot first."
              : null;
      case "site.snapshot-details" ->
          acceptedSnapshotSelector() == null ? "No world snapshot selected." : null;
      case "file.open-recent-site", "file.locate-recent-site", "file.retry-recent-site" ->
          "Choose a recent site from the welcome screen.";
      case "file.toggle-missing-sites", "file.remove-missing-site", "file.remove-missing-sites" ->
          "Manage missing sites from the welcome screen.";
      case "app.reopen-sites" ->
          preferences == null ? "Studio can't save preferences without its settings folder." : null;
      case "view.tasks" -> tasks.available() ? null : "No background tasks are running.";
      case "solve.last-element" -> lastSolveUnavailable();
      case "solve.out-of-date" -> solveOutOfDateUnavailable();
      case "solve.for-plan" -> status.hasAction(id) ? null : "No plan is waiting for a solve.";
      case "solve.options" ->
          toolbar.hasSolveOptions()
              ? null
              : extensions == null
                  ? "The engine is not ready."
                  : extensions.missingSolveReason(false);
      case "solve.cancel" ->
          proposals.staleSolveRunning() || solveWaitsForCheck()
              ? null
              : "No solve is running or waiting for the design check.";
      case "app.palette",
          "app.settings",
          "help.keymap",
          "help.view-controls",
          "help.findings",
          "help.engine",
          "help.about",
          "app.quit",
          "file.open-site",
          "file.open-plan",
          "file.refresh-site",
          "go.file",
          "view.theme-dark",
          "view.theme-light",
          "view.theme-hc",
          "view.site",
          "view.plan",
          "window.reset-layout",
          "window.resize-panes",
          "view.pin-inspector",
          "view.findings",
          "view.inspector",
          "view.3d",
          "tools.select",
          "view.annotations",
          "view.runs",
          "camera.orbit-left",
          "camera.orbit-right",
          "camera.orbit-up",
          "camera.orbit-down",
          "camera.pan-left",
          "camera.pan-right",
          "camera.pan-up",
          "camera.pan-down",
          "camera.zoom-in",
          "camera.zoom-out",
          "camera.fly-forward",
          "camera.fly-back",
          "camera.fly-left",
          "camera.fly-right",
          "camera.fly-up",
          "camera.fly-down",
          "camera.go-to",
          "camera.reset",
          "camera.cut-above",
          "camera.cut-raise",
          "camera.cut-lower",
          "camera.cut-clear" ->
          null;
      case "scene.cancel-loading", "scene.retry-loading", "scene.loading-details" ->
          view3d.previewProgressUnavailable(id);
      case "scene.retry-renders", "scene.render-details" ->
          view3d.renders().recoveryUnavailable(id);
      case "scene.retry-overlay" -> view3d.overlayRetryUnavailable();
      case "design.cancel-save" -> inspector.cancelSaveUnavailable();
      case "scene.retry-edit" -> {
        var blocked = shapeEditRefusal();
        yield blocked != null ? blocked : view3d.editRetryUnavailable();
      }
      case "scene.finding-source" ->
          marks == null ? "This workspace is still opening." : marks.findingSourceUnavailable();
      case "scene.open-blocking-finding" -> view3d.blockingFindingUnavailable();
      case "scene.go-to-solving-element" ->
          solveOwners.isEmpty() ? "No solving element is known for the selection." : null;
      case "scene.plan-cell-details" -> view3d.planCellDetailsUnavailable();
      case "handles.open-design-file" ->
          handles == null
              ? "This workspace is still opening."
              : handles.openDesignFileUnavailable();
      case "scene.retry-preview" ->
          localScene == null ? "Open a local site to retry loading its preview." : null;
      case "scene.choose-assets", "scene.clear-assets" ->
          site.isDemo() ? "Choosing an asset archive requires a local site." : null;
      case "scene.dismiss-asset-hint" ->
          localScene != null && localScene.offeringAssets()
              ? null
              : "No asset archive hint is shown.";
      // The plan and finding layers draw over any scene, and keep their state while the pane is
      // hidden, so they are always available, for the same reason as the camera.
      case "scene.toggle-outlines",
          "scene.toggle-plan",
          "scene.toggle-findings",
          "slice.toggle-world",
          "slice.toggle-write",
          "slice.toggle-clear",
          "slice.toggle-adopt",
          "slice.toggle-held",
          "slice.toggle-conflict",
          "slice.toggle-below",
          "slice.reset-filters",
          "scene.show-finding" ->
          null;
      case "scene.toggle-annotations",
          "annotations.toggle-through-terrain",
          "annotations.add-at",
          "annotations.add-by-click",
          "annotations.copy",
          "annotations.edit",
          "annotations.relink",
          "annotations.remove",
          "annotations.reopen",
          "annotations.refresh",
          "annotations.mark-done" ->
          annotations.unavailableReason(id);
      case "scene.mode-profile" ->
          site.isDemo() || view3d.hasExtensionProfiles()
              ? null
              : "No extension supplies a profile for this site.";
      // The modes and see-through are the pane's own state, kept while it is hidden, so they are
      // always available for the same reason as the camera.
      case "scene.mode-3d",
          "scene.mode-plan",
          "scene.mode-elevation",
          "scene.mode-render",
          "scene.toggle-see-through" ->
          null;
      case "scene.toggle-world", "scene.toggle-design", "scene.select-at-target" ->
          // Not tied to whether the 3D view is showing: the handler brings the view forward, as
          // the camera actions do.
          site.isDemo()
              ? "Open a local site to use this preview action."
              : localScene != null && localScene.hasScene()
                  ? null
                  : "The 3D view has no site to draw yet.";
      case "run.cancel" -> runLog.cancellable() ? null : "No command is running.";
      case "plan.retry-renders" ->
          !planPane.isReceiptShowing() && planPane.renders().canRetrySavedRenders()
              ? null
              : "There are no saved renders to retry.";
      case "plan.stop-render" ->
          !planPane.isReceiptShowing() && planPane.renders().canStopRender()
              ? null
              : "No render can be stopped for the selected plan.";
      case "run.clear-finished" -> runLog.hasFinished() ? null : "No finished runs to clear.";
      case "go.newest-plan" ->
          siteArtifacts.plans().isEmpty() ? "No saved plans in this site." : null;
      case "go.newest-receipt" ->
          siteArtifacts.receipts().isEmpty() ? "No saved receipts in this site." : null;
      case "view.material" ->
          planPane.selectedPlanId() != null && !planPane.isReceiptShowing()
              ? null
              : "Select a plan in the Plan tab to view its material counts.";
      case "view.zoom-in", "view.zoom-out", "view.zoom-reset", "view.soft-wrap-source" -> null;
      case "view.copy-position" ->
          view3d == null
              ? "Point at a cell in the 3D, Top or Side view first."
              : view3d.copyPositionUnavailable();
      case "view.nearest-design-layer" ->
          view3d != null && view3d.hasNearestDesignLayer()
              ? null
              : "The current layer or section does not need to move.";
      case "view.nearest-changed-layer" ->
          view3d != null && view3d.hasNearestChangedLayer()
              ? null
              : "Open a solve result, then move to a layer or section with no changes.";
      case "view.show-selection" -> showSelectionUnavailable();
      case "view.reveal-selection" ->
          obstruction == null
              ? "Nothing hides the selection. Show in view says when something does."
              : null;
      case "view.restore-reveal" -> revealed == null ? "Nothing was revealed to put back." : null;
      case "view.show-new-elements" ->
          view3d == null ? View3dPane.NO_NEW_ELEMENTS : view3d.newElementsUnavailable();
      case "view.dismiss-new-elements" ->
          view3d == null ? View3dPane.NO_NEW_ELEMENTS : view3d.dismissNewElementsUnavailable();
      case "file.save" -> {
        var kit = focusedKit();
        yield kit != null
            ? kit.saving()
                ? "Wait for the kit to finish saving."
                : kit.changed() ? null : "The kit has no unsaved changes."
            : editor.isBusy()
                ? "Wait for the current file operation."
                : editor.currentFile() == null ? "Open a file first." : null;
      }
      case "file.save-all", "file.reload", "file.close-tab" ->
          editor.isBusy()
              ? "Wait for the current file operation."
              : editor.currentFile() == null ? "Open a file first." : null;
      case EditorPanel.RELOAD_FROM_DISK, EditorPanel.KEEP_MY_VERSION ->
          editor.isBusy()
              ? "Wait for the current file operation."
              : editor.currentChangedOnDisk() ? null : "The open file has not changed on disk.";
      case "go.line" -> editor.canGoToLine() ? null : "Open a file first.";
      case "go.back" -> editor.canGoBack() ? null : "No previous editor location.";
      case "go.source-change" -> editor.sourceChangeUnavailableReason();
      case "go.forward" -> editor.canGoForward() ? null : "No next editor location.";
      case "file.next-tab" -> editor.canNextTab() ? null : "Open another file first.";
      case "edit.undo" -> editor.canUndoCurrent() ? null : "No edit is available to undo.";
      case "edit.redo" -> editor.canRedoCurrent() ? null : "No edit is available to redo.";
      case "edit.cut", "edit.copy", "edit.paste", "edit.delete", "edit.select-all" ->
          editor.clipboardUnavailableReason(id);
      case "edit.toggle-comment" ->
          editor.canToggleCommentCurrent() ? null : "Open an editable design file first.";
      case "edit.find", "edit.replace" ->
          editor.canSearch() ? null : "Open an editable file first.";
      case "edit.rename-element" -> renameElementUnavailableReason();
      case "edit.check-format" ->
          site.isDemo()
              ? "Formatting checks require a local site. Recorded demo files are not checked."
              : null;
      case "edit.format" ->
          site.isDemo()
              ? "Formatting requires a local site. Recorded demo files are not rewritten."
              : operations.formatLocked()
                  ? "Wait for formatting and reloading design files to finish."
                  : null;
      case "plan.retry-read" ->
          planRefresh == null && planPane.retryReadAvailable()
              ? null
              : "There is no plan to read again.";
      case "plan.cancel-materials" ->
          !planPane.isReceiptShowing() && planPane.material().canCancel()
              ? null
              : "No material count is running.";
      case "plan.retry-materials" ->
          !planPane.isReceiptShowing() && planPane.material().canRetry()
              ? null
              : "There is no material count to retry.";
      case "receipt.retry-read" ->
          planPane.isReceiptShowing() && receiptSummary.retryAvailable()
              ? null
              : "There is no receipt to read again.";
      case "plan.compare" ->
          siteArtifacts.plans().size() >= 2 ? null : "Needs two plans in this site.";
      case "plan.repeat" -> unavailableReason("plan.again");
      case "operation.verify" ->
          site.isDemo()
              ? "Open a local site to check a completed operation."
              : followThrough().unavailableReason();
      case "plan.again" ->
          site.isDemo()
              ? "Creating a plan requires a local site."
              : designCheckMissing() != null
                  ? designCheckMissing()
                  : hasDesignError()
                      ? FIX_DESIGN_ERRORS
                      // Journey 9 review: an error typed over is left out until the engine checks
                      // the new text, and nothing yet says it is gone. A plan made meanwhile
                      // could be of a design with that error, so it waits for the check, however
                      // long it takes.
                      : lsp.holdingBackErrors()
                          ? checkBeforePlan()
                          : agent != null && agent.turnRunning()
                              ? "Wait for the agent turn to finish."
                              : proposals != null && proposals.isOpen()
                                  ? "Finish the open review before creating a plan."
                                  : !hasPendingSolve()
                                          && planCurrent(editor.hasUnsavedDesignFiles())
                                      ? planCurrentReason()
                                      : null;
      case "finding.open-element" ->
          inspector.firstFinding() == null ? "The selected element has no finding." : null;
      case "finding.open-line" ->
          editor.isBusy()
              ? "Wait for the current file operation."
              : editor.hasFindingAtAction() ? null : "There is no finding on this line.";
      case "go.select-element-in-preview" ->
          editor.editorElementAtAction().isPresent() ? null : "Place the caret in an element.";
      case "finding.close", "finding.fix" ->
          inlineEditor == null || !inlineEditor.cardOpen()
              ? "No finding is open."
              : !id.equals("finding.fix")
                  ? null
                  : inlineFinding.diagnostic().fixTitle().isBlank()
                      ? "This finding has no fix."
                      : editor.isBusy() ? "Wait for the current file operation." : null;
      case "plan.render" ->
          site.isDemo()
              ? "Studio shows saved renders in the demo. Open a local site to create new renders."
              : null;
      case "plan.note" -> site.isDemo() ? "Adding a receipt note requires a local site." : null;
      case "demo.ready", "demo.paused", "demo.reloading", "demo.stopped" ->
          site.isDemo() ? null : "Recorded engine states are available only in the demo.";
      case "go.next-finding", "go.prev-finding" ->
          editor.isBusy()
              ? "Wait for the current file operation."
              : findings.canNavigateFinding()
                  ? null
                  : findings.filterText().isEmpty()
                      ? "No visible findings to navigate."
                      : "No findings match the filter " + findings.filterText() + ".";
      case "job.preview-result",
          "proposal.review",
          "proposal.review-files",
          "proposal.open-conflicting-file",
          "proposal.refresh",
          "proposal.accept",
          "proposal.cancel-accept",
          "proposal.accept-file",
          "proposal.reject-file",
          "checkpoint.save",
          "proposal.send-back",
          "proposal.reject",
          "proposal.undo-accept",
          "review.reveal-change",
          "review.accept-change",
          "review.reject-change",
          "review.return-to-chat",
          "checkpoint.recover" ->
          proposals == null ? "This workspace is still opening." : proposals.unavailableReason(id);
      case ProposalController.TOGGLE_PREVIEW ->
          proposals == null ? "This workspace is still opening." : proposals.previewUnavailable();
      case "diff.next-change" -> {
        var diff = DiffView.focused();
        yield diff == null
            ? "Focus a file comparison to move between its changes."
            : diff.canGoToNextChange() ? null : "No later change in this comparison.";
      }
      case "diff.prev-change" -> {
        var diff = DiffView.focused();
        yield diff == null
            ? "Focus a file comparison to move between its changes."
            : diff.canGoToPreviousChange() ? null : "No earlier change in this comparison.";
      }
      case "engine.settings", "engine.details" -> null;
      case "engine.connection" ->
          site.isDemo() ? "The demo uses recorded replies and runs no engine." : null;
      case "engine.change-snapshot", "engine.change-block-list" ->
          lsp instanceof LanguageServerSession session
                  && session.connected()
                  && (lsp.state() == LanguageServer.State.READY
                      || lsp.state() == LanguageServer.State.PAUSED)
              ? null
              : "Start the engine to choose saved files.";
      case "engine.output" ->
          !site.isDemo() && lsp.exit().isPresent() ? null : "No engine output is available.";
      case "engine.keep-waiting" ->
          lsp.startingSlowly() ? null : "The engine is not taking longer than usual to start.";
      case "language.start" -> {
        if (site.isDemo()) yield "The demo uses recorded replies and runs no engine.";
        var panel = engineSettingsPanel();
        if (panel != null && panel.canStart()) yield null;
        if (!(lsp instanceof LanguageServerSession session))
          yield "This site has no engine connection.";
        if (session.connected()) yield "The engine is already connected.";
        if (startup != null && !startup.trusted()) yield "Trust this site to start the engine.";
        yield engines.current().isPresent() ? null : "Choose an engine before starting it.";
      }
      case "language.problem-details" -> {
        var problem = engineProblem();
        yield problem != null && problem.details() != null
            ? null
            : "No engine problem has details.";
      }
      case "language.refresh-saved-files" -> {
        var panel = engineSettingsPanel();
        if (panel == null) yield "Open Engine settings to refresh saved files.";
        yield panel.canRefreshStored() ? null : "The list of saved files is already loading.";
      }
      case "language.retry-selection" -> {
        var panel = engineSettingsPanel();
        yield (panel != null && panel.canRetrySelection()
                || snapshotSelectionProblem != null
                    && !snapshotSelectionPending
                    && id.equals(snapshotSelectionProblem.actionId())
                    && EngineReadiness.accepts(lsp.state()))
            ? null
            : "No saved-file selection is ready to retry.";
      }
      case "language.retry-saved-files" ->
          canRetrySavedInputs() ? null : "No automatic saved-file selection is ready to retry.";
      case "language.retry-design-checks" ->
          lsp instanceof LanguageServerSession session && session.canRetryDesignChecks()
              ? null
              : "No design check is ready to retry.";
      case "language.retry-preferences" ->
          (startup != null && startup.canRetryPreferences()) || engines.canRetryPreferences()
              ? null
              : "No engine preference write is ready to retry.";
      case "language.restart" ->
          startup != null && !startup.trusted()
              ? "Trust this site before starting its engine."
              : lsp instanceof LanguageServerSession session
                      && (session.connected() || engines.current().isPresent())
                  ? null
                  : "Choose an engine to start it.";
      case "language.disconnect" ->
          lsp instanceof LanguageServerSession session
                  && session.connected()
                  && lsp.state() != LanguageServer.State.STOPPED
              ? null
              : "The engine is not running.";
      case "language.choose-engine" ->
          site.isDemo() ? "The demo uses recorded replies and runs no engine." : null;
      case "language.use-default-engine" ->
          site.isDemo()
              ? "The demo uses recorded replies and runs no engine."
              : engines.defaultEngineUnavailable();
      case "language.trust" ->
          startup == null
              ? "You can only change trust for a local site when Studio can save your settings."
              : startup.trusted() ? "This site is already trusted." : null;
      case "language.forget-trust" ->
          startup == null
              ? "You can only change trust for a local site when Studio can save your settings."
              : startup.trusted() ? null : "This site is not trusted.";
      case "edit.undo-workspace-edit", "edit.redo-workspace-edit" ->
          annotations.saving()
              ? "Wait for the annotation to be saved."
              : editor.designHistoryReason(id.equals("edit.redo-workspace-edit"));
      case "edit.complete", "edit.format-document", "go.definition", "go.references", "go.hover" ->
          !editor.currentIsDesignFile()
              ? "Open a design file first."
              : site.isDemo()
                  ? "The demo does not include this engine action."
                  : !(lsp instanceof LanguageServerSession session) || !session.connected()
                      ? "Start the engine to use this action."
                      : lsp.state() == LanguageServer.State.STOPPED
                          ? "The engine stopped. Restart it to use this action."
                          : lsp.state() == LanguageServer.State.UNAVAILABLE
                              ? "The engine is starting."
                              : editor.isBusy()
                                  ? "Wait for the current file operation."
                                  : id.equals("edit.format-document") && !editor.canFormatDocument()
                                      ? "Open an editable design file first."
                                      : null;
      case "go.element" ->
          site.isDemo()
                  || (lsp instanceof LanguageServerSession session
                      && session.connected()
                      && lsp.state() != LanguageServer.State.STOPPED)
              ? null
              : "Start the engine to find elements.";
      case "view.agent", "view.editor", "view.review" -> null;
      case "extensions.disable" ->
          extensions == null || extensions.session().loadedModules().isEmpty()
              ? "No loaded Studio extensions in this site."
              : null;
      case "extensions.manage" ->
          extensions == null
              ? "Open a local site with Studio settings available to change extension permissions."
              : null;
      case "finding.go-to-setting",
          "finding.go-to-source",
          "solve.show-in-view",
          "design.message-details" ->
          messages == null ? "This workspace is still opening." : messages.unavailable(id);
      case "inspector.retry-settings",
          "inspector.retry-edit",
          "inspector.open-blocking-finding",
          "inspector.recover-setting",
          "inspector.open-settings-file" ->
          inspector == null
              ? "This workspace is still opening."
              : inspector.recoveryUnavailable(id);
      case "inspector.addSetting",
          "inspector.cancelSettingDraft",
          "inspector.removeSetting",
          "inspector.removeField",
          "inspector.removeRow",
          "inspector.addRow",
          "inspector.addSiteSetting",
          "inspector.removeSiteSetting",
          "inspector.resetToSite",
          "inspector.addReference",
          "inspector.removeReference",
          "inspector.pickReference",
          "inspector.cancelPick",
          "inspector.saveRequiredSiteSettings",
          "inspector.cancelRequiredSiteSettings",
          "inspector.addShape" ->
          inspector != null && inspector.canRunFormAction(id)
              ? null
              : "Select a matching setting in the Inspector first.";
      case "inspector.redraw" -> shapeDrawing.pickReason(activeShapeId());
      case "inspector.changeHeight" ->
          tools != null && tools.session().hasRedrawHeightOffer()
              ? null
              : shapeDrawing.changeHeightReason(activeShapeId());
      case "inspector.addPoint" -> shapeDrawing.addPointReason(activeShapeId());
      case "inspector.pickLevel" -> shapeDrawing.pickLevelReason(activeLevelId());
      case "inspector.editWithKeys" -> {
        var reason = previewGripUnavailable();
        yield reason != null ? reason : view3d.selectedGripUnavailable();
      }
      case "scene.next-shape", "scene.previous-shape" ->
          shapes.shapes().size() > 1 ? null : "Select an element with more than one shape.";
      case "agent.start",
          "agent.configure",
          "agent.stop",
          "agent.send",
          "agent.attach-annotation",
          "agent.remove-annotation",
          "agent.check-receipts",
          "agent.cancel",
          "agent.allow",
          "agent.reject" ->
          agent == null ? "This workspace is still opening." : agent.unavailableReason(id);
      case "server.fetch-world" -> site.isDemo() ? "Fetching a world requires a local site." : null;
      case "server.apply-dry-run" -> site.isDemo() ? "Apply dry run requires a local site." : null;
      case "server.apply", "server.rollback" ->
          site.isDemo()
              ? "Reviewing a world change requires a local site."
              : engines.current().isPresent()
                  ? null
                  : engines.searching()
                      ? "Studio is still looking for the engine."
                      : id.equals("server.rollback")
                          ? "Choose an engine before rolling back changes."
                          : "Choose an engine before applying changes.";
      case "server.check" -> site.isDemo() ? "Checking a receipt requires a site folder." : null;
      case "server.recovery" ->
          site.isDemo() ? "Open a local site to inspect an interrupted world command." : null;
      case "server.servers" -> null;
      case "servers.add-server", "servers.edit-server", "servers.add-site" ->
          site.isDemo() ? "Changing servers.json requires a local site." : null;
      default -> "This action is unavailable in this workspace.";
    };
  }

  public FormatSession formatSession() {
    return formatSession;
  }

  public boolean loading() {
    return editor.isBusy()
        || annotations.loading()
        || tools.loading()
        || artifactRefresh != null
        || planRefresh != null;
  }

  public void onStateChanged(Runnable listener) {
    stateChanged = listener;
  }

  public void requestClose(Runnable close) {
    requestClose(close, () -> {});
  }

  public void requestClose(Runnable close, Runnable cancelled) {
    requestClose("Close site", close, cancelled);
  }

  private void requestClose(String title, Runnable close, Runnable cancelled) {
    status.clearProblem("quit");
    var request = new CloseRequest(close, cancelled);
    if (disposed) {
      request.finish(false);
      return;
    }
    pendingCloseRequests.add(request);
    if (closeBlocked()) {
      request.finish(false);
      return;
    }
    boolean kits = kitPanes != null && kitPanes.unsaved();
    if (!editor.dirty() && !kits) {
      request.finish(true);
      return;
    }
    var choice =
        closeDecision == null
            ? askUnsaved(title, closeQuestion(site.root(), editor.dirtyFiles(), kits), "Save all")
            : closeDecision.getAsInt();
    if (choice == 0) saveForClose(request);
    else request.finish(choice == 1);
  }

  private boolean closeBlocked() {
    if (disposed) return true;
    if (operations.formatLocked()) {
      status.message("Wait for formatting and reloading design files before closing.");
      return true;
    }
    if (mutationRuns.active(site.root())) {
      showWorldCloseBlock();
      return true;
    }
    if (proposals.solveAcceptanceDeferred()) {
      status.message("Finish accepting the solve before closing, or cancel in Review.");
      return true;
    }
    if (editor.isBusy() || kitPanes != null && kitPanes.saving()) {
      status.message("Wait for the current file operation before closing.");
      return true;
    }
    return false;
  }

  private void saveForClose(CloseRequest request) {
    Runnable saveKits =
        () -> {
          if (hasNewDesignEdits()) request.finish(false);
          else if (kitPanes == null) finishSavedClose(request, true);
          else kitPanes.saveAll(saved -> finishSavedClose(request, saved));
        };
    if (editor.dirty()) saveAll(saveKits, () -> request.finish(false));
    else saveKits.run();
  }

  private void finishSavedClose(CloseRequest request, boolean kitsSaved) {
    // The editor stays live while kit files are written. Approve only what Save all covered.
    if (request.finished) return;
    if (!kitsSaved || closeBlocked() || hasNewDesignEdits()) {
      request.finish(false);
      return;
    }
    request.finish(true);
  }

  private boolean hasNewDesignEdits() {
    if (!editor.dirty()) return false;
    newerEditsBeforeSave(null, true);
    return true;
  }

  /// Names the site and every file with unsaved edits, so two sites' questions in one Quit cannot
  /// be told apart only by the window behind them. The folder's full path follows its name, since
  /// two sites can share a folder name.
  static String closeQuestion(Path root, List<Path> dirty, boolean kits) {
    var text = new StringBuilder("Save changes in ");
    text.append(root.getFileName()).append(" before closing it?\n").append(root);
    int count = dirty.size();
    if (count > 0) {
      text.append("\n\n")
          .append(count == 1 ? "1 file has" : count + " files have")
          .append(" unsaved changes:");
      int shown = 0;
      for (var file : dirty) {
        if (shown++ == 8) {
          text.append("\n").append(count - 8).append(" more");
          break;
        }
        var path = file.startsWith(root) ? root.relativize(file) : file;
        text.append("\n").append(org.assemblyengine.studio.contracts.SitePath.slashed(path));
      }
    }
    if (kits) text.append("\n\nA kit has unsaved painting.");
    return text.toString();
  }

  private void showWorldCloseBlock() {
    boolean running =
        mutationRuns.history(site.root()).stream().anyMatch(MutationRuns.Run::running);
    String text =
        running
            ? "A world command is still running, so this site can’t close yet."
            : "Studio can’t close this site until it can confirm the world command has stopped.";
    if (running
        && mutationDialog != null
        && mutationDialog.isDisplayable()
        && ((MutationPanel) mutationDialog.getContentPane()).busyDialog()) {
      var dialog = mutationDialog;
      status.problem("close-world", text, "status.retry", "Show running command", dialog::toFront);
    } else {
      status.problem(
          "close-world",
          text,
          "server.recovery",
          "Inspect saved command results",
          () -> run("server.recovery"));
    }
  }

  /// Asks what to do with unsaved edits. Cancel keeps editing, so the answers the callers read are
  /// the old ones: 0 saves, 1 discards and 2 keeps editing.
  private int askUnsaved(String title, String message, String saveLabel) {
    var answer = new int[] {-1};
    unsavedChoice(message, saveLabel, choice -> answer[0] = choice).showModal(this, title);
    return answer[0] == 1 ? 0 : answer[0] == 0 ? 1 : 2;
  }

  /// Asks about a kit's unsaved painting before its extension turns off: 0 saves and 1 doesn't.
  int askUnsavedKit(String message) {
    var answer = new int[] {-1};
    unsavedKitChoice(message, choice -> answer[0] = choice).showModal(this, "Close kit");
    return answer[0];
  }

  /// The kit closes whatever the answer, so there is nothing to cancel: the question offers only
  /// Save and Don't save, and Escape or the close box leave it open until one is pressed. Save
  /// loses nothing, so it stays the default and Return saves.
  static DialogScaffold unsavedKitChoice(String message, java.util.function.IntConsumer choose) {
    var answered = new boolean[1];
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE) {
          @Override
          protected boolean canDismiss() {
            return answered[0];
          }
        };
    dialog.heading(message);
    dialog.closeButton().setVisible(false);
    var dontSave = Buttons.secondary("Don't save");
    dontSave.setName("messageOption0");
    dontSave.addActionListener(event -> {
      answered[0] = true;
      choose.accept(1);
      dialog.dismiss();
    });
    dialog.secondary(dontSave);
    var save = dialog.safePrimary("Save");
    save.setName("messageOption1");
    save.addActionListener(event -> {
      answered[0] = true;
      choose.accept(0);
      dialog.dismiss();
    });
    return dialog;
  }

  /// Save loses nothing, so it stays the default and Return saves; Discard changes is outlined.
  static DialogScaffold unsavedChoice(
      String message, String saveLabel, java.util.function.IntConsumer choose) {
    return Messages.safeChoicePanel(message, List.of("Discard changes"), saveLabel, choose);
  }

  void closeDecisionForTest(java.util.function.IntSupplier decision) {
    closeDecision = decision;
  }

  void saveFailureReporterForTest(Consumer<EditorPanel.SaveOutcome> reporter) {
    saveFailureReporter = (outcome, batch) -> reporter.accept(outcome);
  }

  void reloadFailureReporterForTest(Consumer<EditorPanel.SaveOutcome> reporter) {
    reloadFailureReporter = reporter;
  }

  public void prepareQuit(
      Consumer<org.assemblyengine.studio.lifecycle.QuitCoordinator.PreparedClose> done,
      Runnable commit) {
    requestClose(
        "Quit Assembly Studio",
        () -> {
          var snapshot = WorkspaceCloseSnapshot.capture(editor, kitPanes);
          var prepared =
              new org.assemblyengine.studio.lifecycle.QuitCoordinator.PreparedClose(
                  () -> canCommitQuit(snapshot), commit);
          operations.whenIdle(() -> done.accept(prepared));
        },
        () -> done.accept(null));
  }

  private boolean canCommitQuit(WorkspaceCloseSnapshot snapshot) {
    if (disposed) return false;
    var reason = quitBlockReason(snapshot);
    if (reason == null) return true;
    status.problem("quit", reason, "status.retry", "Retry", () -> run("app.quit"));
    return false;
  }

  private String quitBlockReason(WorkspaceCloseSnapshot snapshot) {
    if (mutationRuns.active(site.root()))
      return "Studio can’t quit until it can confirm the world command has stopped.";
    if (editor.isBusy() || proposals.solveAcceptanceDeferred())
      return "Studio couldn’t quit because a design file operation is in progress.";
    var current = WorkspaceCloseSnapshot.capture(editor, kitPanes);
    if (current.savingKit()) return "Studio couldn’t quit because a kit is still saving.";
    if (!snapshot.equals(current)) return "Studio couldn’t quit because the open files changed.";
    return null;
  }

  /// The builder's choice about the Inspector on the right: true to pin it, false for an explicit
  /// unpin, null when the width decides.
  private Boolean inspectorPin;

  boolean inspectorPinned() {
    var spec = panes.find("inspector");
    return spec != null && spec.region() == PaneRegion.RIGHT;
  }

  private void restoreInspectorPin() {
    var store = LayoutStore.forSite(preferences, site.root(), site.name());
    if (store.file() == null) return;
    new org.assemblyengine.studio.lifecycle.BackgroundRead<>(
            org.assemblyengine.studio.lifecycle.BackgroundRead.readers(),
            java.time.Duration.ofSeconds(10),
            store::readInspectorPin)
        .result()
        .whenCompleteAsync(
            (pin, failure) -> {
              // A choice made while the file was being read is newer than the file.
              if (!disposed && failure == null && inspectorPin == null) {
                inspectorPin = pin;
                fitInspectorPin();
              }
            },
            SwingUtilities::invokeLater);
  }

  /// Pins or unpins the Inspector as the builder asked, and keeps the choice for this site.
  void pinInspector(boolean pinned) {
    inspectorPin = pinned;
    LayoutStore.forSite(preferences, site.root(), site.name()).saveInspectorPin(pinned);
    fitInspectorPin();
    if (pinned && !inspectorPinned())
      status("The Inspector goes on the right when the window is wider.");
    else if (pinned || inspectorPinned()) dock.focusPane("inspector");
  }

  /// Puts the Inspector on the right when the window has room for it beside both work surfaces, or
  /// when the builder pinned it and the window can still show a task pane, and moves it back to the
  /// task slot otherwise. The pin goes before either work surface loses space.
  private void fitInspectorPin() {
    if (disposed) return;
    int width = dock.component().getWidth();
    if (width <= 0) return;
    int threshold =
        com.formdev.flatlaf.util.UIScale.scale(
            Boolean.TRUE.equals(inspectorPin) ? WorkspaceFit.ROOMY : WorkspaceFit.WIDE);
    boolean right = !Boolean.FALSE.equals(inspectorPin) && width >= threshold;
    var spec = panes.find("inspector");
    if (spec == null || (spec.region() == PaneRegion.RIGHT) == right) return;
    boolean focused = "inspector".equals(dock.focusedPane());
    boolean shown = right || dock.isOpen("inspector");
    panes.remove("inspector");
    panes.register(
        new PaneSpec(
            spec.id(),
            spec.title(),
            spec.icon(),
            right ? PaneRegion.RIGHT : PaneRegion.LEFT,
            right ? 0 : 1,
            spec.closable(),
            spec.floatable(),
            spec.viewAction(),
            spec.component()));
    // Moving back leaves the task slot on the pane it showed; only focus brings the Inspector.
    if (focused && shown) dock.focusPane("inspector");
  }

  /// A plan made from this window, for Save and plan with last settings.
  private record MadePlan(PlanGenerationPanel.Settings settings, LocalCommandRuns.Entry run) {}

  private MadePlan lastPlan;

  private javax.swing.JDialog openPlanForm(CommandDefaults defaults) {
    planGenerationDialog =
        PlanGenerationPanel.show(this, site.root(), localCommandRuns, engines, defaults);
    if (planGenerationDialog != null
        && planGenerationDialog.getContentPane() instanceof PlanGenerationPanel form)
      form.onSubmitted((settings, run) -> lastPlan = new MadePlan(settings, run));
    return planGenerationDialog;
  }

  /// Saves the design and makes a plan with the settings of the last plan that succeeded here.
  /// Anything that makes those settings doubtful opens the ordinary form instead, so nothing is
  /// planned from inputs the builder has not seen. It never reaches a server.
  private void repeatPlan() {
    var last = lastPlan;
    if (last == null || !last.run().succeeded()) {
      run("plan.again");
      status("Make a plan here once; later plans can reuse its settings.");
      return;
    }
    if (planGenerationDialog != null && planGenerationDialog.isDisplayable()) {
      planGenerationDialog.toFront();
      return;
    }
    if (!editor.hasUnsavedDesignFiles()) {
      planWith(last.settings());
      return;
    }
    editor.saveDesignFiles(outcome -> {
      if (disposed) return;
      if (editor.hasUnsavedDesignFiles()) {
        run("plan.again");
        status("A design file was not saved, so check the plan in the form.");
      } else planWith(last.settings());
    });
  }

  private void planWith(PlanGenerationPanel.Settings settings) {
    var why = unavailableReason("plan.again");
    if (why != null) {
      status(why);
      return;
    }
    loadDefaults(defaults -> {
      if (disposed) return;
      boolean sameWorld =
          (defaults.snapshot() == null || defaults.snapshot().equals(settings.snapshot()))
              && (defaults.registry() == null || defaults.registry().equals(settings.registry()));
      var dialog = openPlanForm(defaults);
      if (dialog == null) return;
      LocalCommandPanel.attachActions(dialog, this);
      bindCommandResults();
      if (!sameWorld) {
        status("The world data changed since the last plan, so check it before planning.");
        return;
      }
      if (dialog.getContentPane() instanceof PlanGenerationPanel form && !form.repeat(settings))
        status("Check the plan settings in the form.");
    });
  }

  /// The keyboard resize in progress, or null.
  private PaneResize paneResize;

  /// The work surface, editor or preview, that last had the keys, for Escape in the drawer.
  private String lastWork = "editor";

  private final java.beans.PropertyChangeListener noteWorkFocus =
      event -> {
        if (!(event.getNewValue() instanceof Component owner)) return;
        for (var id : List.of("editor", "view3d")) {
          var spec = panes.find(id);
          if (spec != null && SwingUtilities.isDescendingFrom(owner, spec.component()))
            lastWork = id;
        }
      };

  /// Escape that nothing inside a drawer pane wanted, such as a filter's own clearing, returns the
  /// keys to the work. The drawer stays open, since the keyboard plan unwinds focus before space.
  private void returnFromDrawerOnEscape(PaneRegistry registry) {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .addPropertyChangeListener("permanentFocusOwner", noteWorkFocus);
    for (var spec : registry.drawerEntries()) {
      var pane = spec.component();
      pane.getInputMap(javax.swing.JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
          .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "studio.returnToWork");
      pane.getActionMap()
          .put(
              "studio.returnToWork",
              new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                  if (!disposed) dock.focusPane(dock.isOpen(lastWork) ? lastWork : "editor");
                }
              });
    }
  }

  public void dispose() {
    if (disposed) return;
    disposed = true;
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .removePropertyChangeListener("permanentFocusOwner", noteWorkFocus);
    if (paneResize != null) paneResize.finish(true);
    engines.cancelDiscovery();
    serverStatus.close();
    tasks.close();
    unsubscribeArtifacts.run();
    unsubscribeMutations.run();
    unsubscribeOperations.run();
    localCommandRuns.unsubscribeHistory(localHistoryChanged);
    if (artifactWatcher != null) artifactWatcher.close();
    if (artifactRefresh != null) artifactRefresh.cancel(true);
    if (planRefresh != null) planRefresh.cancel(true);
    cancelReceiptRead();
    planPane.close();
    // Kit panes close first, so turning their extensions off doesn't ask about a closed window's
    // painting a second time.
    if (kitPanes != null) kitPanes.close();
    if (extensions != null) extensions.close();
    // While the editor, the layers and the camera still have what they show.
    LayoutStore.forSite(preferences, site.root(), site.name()).saveSizes(dock.sizes());
    if (memory != null) memory.close();
    tools.close();
    siteActions.close();
    annotations.close();
    agent.close();
    inspector.dispose();
    tree.dispose();
    selection.dispose();
    dock.dispose();
    for (var request : java.util.List.copyOf(pendingCloseRequests)) request.finish(false);
    fileRefreshGeneration++;
    if (fileRefresh != null) fileRefresh.cancel(true);
    status.clear();
    if (elementDialog != null) elementDialog.dispose();
    if (languageDialog != null) {
      ((LanguageConnectionPanel) languageDialog.getContentPane()).close();
      languageDialog.dispose();
    }
    unsubscribe.run();
    unsubscribeEngine.run();
    if (startup != null) startup.close();
    if (planGenerationDialog != null) {
      ((PlanGenerationPanel) planGenerationDialog.getContentPane()).close();
      planGenerationDialog.dispose();
    }
    if (renderAllDialog != null) {
      ((RenderAllPanel) renderAllDialog.getContentPane()).close();
      renderAllDialog.dispose();
    }
    if (receiptNoteDialog != null) {
      ((ReceiptNotePanel) receiptNoteDialog.getContentPane()).close();
      receiptNoteDialog.dispose();
    }
    closeMutationReview.run();
    closeMutationReview = () -> {};
    if (applyDryRunDialog != null) {
      ((ApplyDryRunPanel) applyDryRunDialog.getContentPane()).close();
      applyDryRunDialog.dispose();
    }
    if (fetchWorldDialog != null) {
      ((FetchWorldPanel) fetchWorldDialog.getContentPane()).close();
      fetchWorldDialog.dispose();
    }
    if (recoveryDialog != null) {
      ((RecoveryPanel) recoveryDialog.getContentPane()).close();
      recoveryDialog.dispose();
    }
    if (serversDialog != null) {
      ((ServerConfigurationPanel) serversDialog.getContentPane()).close();
      serversDialog.dispose();
    }
    if (checkEvidenceDialog != null) {
      ((CheckEvidencePanel) checkEvidenceDialog.getContentPane()).close();
      checkEvidenceDialog.dispose();
    }
    if (formatCheckDialog != null) {
      ((FormatCheckPanel) formatCheckDialog.getContentPane()).close();
      formatCheckDialog.dispose();
    }
    if (formatRewriteDialog != null) {
      ((FormatRewritePanel) formatRewriteDialog.getContentPane()).close();
      formatRewriteDialog.dispose();
    }
    if (standalonePlanDialog != null) {
      ((PlanBrowser) standalonePlanDialog.getContentPane()).close();
      standalonePlanDialog.dispose();
    }
    if (comparisonDialog != null) {
      ((PlanComparisonBrowser) comparisonDialog.getContentPane()).close();
      comparisonDialog.dispose();
    }
    // Cancels any streaming command and drops its listeners, so a late event changes nothing.
    runPane.close();
    runLog.dispose();
    proposals.close();
    // The streamer goes first, so nothing is asking for tiles of a pane that is closing.
    if (localScene != null) localScene.close();
    // Ends the render thread and its GL context, so neither outlives the window.
    view3d.close();
    if (recordedScene != null) recordedScene.close();
    marks.close();
    layers.close();
    findings.close();
    editor.dispose();
    lsp.close();
    formatSession.unregister(editor);
  }

  org.assemblyengine.studio.ui.QuickPicker<Path> filePicker() {
    return FileNavigator.createPicker(
        site.editorFiles(),
        file -> {
          if (!disposed) editor.open(file);
        },
        this);
  }

  private void refreshSiteFiles() {
    long generation = ++fileRefreshGeneration;
    if (fileRefresh != null) fileRefresh.cancel(true);
    status.progress(
        "Refreshing site files", "file.cancel-refresh", "Cancel", this::cancelFileRefresh);
    var discovery = fileDiscovery;
    fileRefresh =
        new javax.swing.SwingWorker<>() {
          @Override
          protected DemoSite.Listing doInBackground() {
            return discovery.get();
          }

          @Override
          protected void done() {
            if (disposed || generation != fileRefreshGeneration || isCancelled()) return;
            fileRefresh = null;
            try {
              site.publishDesignFiles(get());
              status.clearProblem("file.refresh-site");
              tree.refresh();
              refreshArtifacts();
              lsp.watchedFilesChanged();
              status.clearProblem("file.refresh-site");
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              status.problem(
                  "file.refresh-site",
                  "Studio couldn’t finish refreshing the site files.",
                  "status.retry",
                  "Retry",
                  WorkspaceView.this::refreshSiteFiles);
            } catch (java.util.concurrent.ExecutionException e) {
              showWorkspaceProblem(
                  "file.refresh-site",
                  "Refresh site files",
                  "Studio couldn’t refresh the files in " + site.name() + ".",
                  e.getCause(),
                  WorkspaceView.this::refreshSiteFiles);
            } finally {
              status.progress(null);
              fileRefreshFinished.run();
            }
          }
        };
    fileRefresh.execute();
  }

  private void cancelFileRefresh() {
    if (fileRefresh == null) return;
    ++fileRefreshGeneration;
    fileRefresh.cancel(true);
    fileRefresh = null;
    status.clearProblem("file.refresh-site");
    status.progress(null);
    fileRefreshFinished.run();
  }

  void fileDiscoveryForTest(java.util.function.Supplier<List<Path>> discovery, Runnable finished) {
    fileDiscovery = () -> site.discoverDesignFiles(discovery);
    fileRefreshFinished = finished;
  }

  /// The banner's answer that drops the edits for the file's new text, without asking again: the
  /// banner already said what changed.
  private void reloadFromDisk() {
    if (disposed || editor.isBusy() || !editor.currentChangedOnDisk()) return;
    status.clearProblem("file.reload");
    reloadSelected(editor.currentFile(), editor.selectionGeneration(), true);
  }

  private void keepMyVersion() {
    if (disposed || editor.isBusy() || !editor.currentChangedOnDisk()) return;
    var target = editor.currentFile();
    editor.keepCurrentVersion();
    status.message(
        "Kept your version of " + target + ". Saving asks before replacing the file on disk.");
  }

  private void reloadCurrent() {
    if (disposed || editor.isBusy() || editor.currentFile() == null) return;
    var target = editor.currentFile();
    status.clearProblem("file.reload");
    long generation = editor.selectionGeneration();
    if (!editor.currentDirty()) {
      reloadSelected(target, generation, false);
      return;
    }
    int choice = reloadDecision.applyAsInt(target);
    if (!reloadTargetCurrent(target, generation)) {
      showReloadConflict(target);
      return;
    }
    if (choice == 0) {
      editor.saveCurrent(outcome ->
          reloadSaveContinuation.accept(() -> {
            if (!reloadTargetCurrent(target, generation)) {
              showReloadConflict(target);
              return;
            }
            saved(outcome, () -> reloadSelected(target, generation, false));
          }));
    } else if (choice == 1) {
      reloadSelected(target, generation, true);
    }
  }

  private int askReloadDecision(Path target) {
    return askUnsaved("Reload file", "Save changes before reloading " + target + "?", "Save");
  }

  void reloadTestHooks(
      java.util.function.ToIntFunction<Path> decision, Consumer<Runnable> afterSave) {
    reloadDecision = decision;
    reloadSaveContinuation = afterSave;
  }

  /// Asks what to do with a local file that changed on disk under unsaved edits, as Save does for a
  /// design file: 0 overwrites, 1 reloads from disk and 2 keeps editing.
  int decideConflict(Path path) {
    return conflictDecision.applyAsInt(path);
  }

  void conflictTestHook(java.util.function.ToIntFunction<Path> decision) {
    conflictDecision = decision;
  }

  private boolean reloadTargetCurrent(Path target, long generation) {
    return !disposed
        && target.equals(editor.currentFile())
        && generation == editor.selectionGeneration();
  }

  private void reloadSelected(Path target, long generation, boolean discard) {
    if (!reloadTargetCurrent(target, generation)) return;
    if (!discard && editor.currentDirty()) {
      status.problem(
          "file.reload",
          target + " changed while Studio was saving.",
          "status.retry",
          "Reload file…",
          () -> retryFileAction("file.reload", target));
      return;
    }
    Consumer<EditorPanel.SaveOutcome> completed =
        outcome -> {
          if (disposed) return;
          if (outcome.error() != null) {
            reloadFailureReporter.accept(outcome);
          } else if (outcome.result() == StudioDocument.SaveResult.CONFLICT) {
            showReloadConflict(target);
          } else {
            status.clearProblem("file.reload");
            status.message("Reloaded " + outcome.path() + ".");
          }
        };
    if (discard) editor.discardAndReloadCurrent(completed);
    else editor.reloadCurrent(completed);
  }

  private void retryFileAction(String id, Path target) {
    if (disposed) return;
    if (editor.isBusy() || !editor.selectPath(target)) {
      status.message(
          editor.isBusy()
              ? "Wait for the current file operation."
              : target + " is no longer open.");
      return;
    }
    run(id);
  }

  private void showReloadConflict(Path target) {
    String text = "Studio didn’t reload " + target + " because the file or active tab changed.";
    status.problem(
        "file.reload", text, "status.retry", "Retry", () -> retryFileAction("file.reload", target));
  }

  private String lastGoToLine = "";

  /// Asks for a line or line:column and keeps invalid input available to correct.
  private void goToLine() {
    var target = editor.currentFile();
    var field = new javax.swing.JTextField(lastGoToLine);
    field.setName("messageInput");
    field.selectAll();
    var form = FormLayout.form().field("Line or line:column", field, "For example: 12 or 12:4.");
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("Which line in " + target + "?")
            .body(form)
            .closeLabel("Cancel")
            .initialFocus(field);
    var go = dialog.primary("Go to line");
    go.setActionCommand("go.line");
    go.addActionListener(event -> {
      var problem =
          target.equals(editor.currentFile())
              ? editor.goToLine(field.getText())
              : "The active design file changed.";
      if (problem == null) {
        lastGoToLine = field.getText().strip();
        dialog.dismiss();
        SwingUtilities.invokeLater(editor::focusText);
      } else {
        var hint = form.hintAt(0, 0);
        hint.setText(problem);
        StudioTheme.fg(hint, "danger-text");
        field.getAccessibleContext().setAccessibleDescription(problem);
        dialog.fit();
        field.requestFocusInWindow();
      }
    });
    dialog.showModal(this, "Go to line");
  }

  private void closeTab() {
    if (editor.closeCurrent() || editor.currentFile() == null || editor.isBusy()) return;
    var target = editor.currentFile();
    long generation = editor.selectionGeneration();
    var choice = askUnsaved("Close tab", "Save changes to " + target + "?", "Save");
    if (!reloadTargetCurrent(target, generation)) return;
    if (choice == 0) {
      editor.saveCurrent(outcome ->
          saved(
              outcome,
              () -> {
                editor.selectPath(target);
                editor.closeCurrent();
              }));
    } else if (choice == 1) {
      editor.discardCurrent();
    }
  }

  private void saveForAgent(Runnable ready, Consumer<String> refused) {
    if (editor.isBusy() || editor.opening()) {
      refused.accept("Studio is still updating your design files.");
      return;
    }
    editor.saveAll(outcome -> {
      if (outcome.completion() == EditorPanel.SaveCompletion.NEWER_EDITS) {
        refused.accept("Some design files changed while Studio was saving.");
      } else if (outcome.error() != null) {
        refused.accept("Studio couldn’t save " + outcome.path() + ". Your edits are still open.");
      } else if (outcome.result() == StudioDocument.SaveResult.CONFLICT) {
        refused.accept(outcome.path() + " changed outside Studio. Your edits are still open.");
      } else ready.run();
    });
  }

  private void saveAll(Runnable afterSave) {
    saveAll(afterSave, () -> {});
  }

  private void saveAll(Runnable afterSave, Runnable cancelled) {
    editor.saveAll(
        outcome -> saved(outcome, afterSave, () -> saveAll(afterSave, cancelled), cancelled, true));
  }

  private void saved(EditorPanel.SaveOutcome outcome, Runnable afterSave) {
    saved(outcome, afterSave, afterSave, () -> {}, false);
  }

  private void saved(
      EditorPanel.SaveOutcome outcome,
      Runnable afterSave,
      Runnable afterConflict,
      Runnable cancelled,
      boolean batch) {
    if (outcome.completion() == EditorPanel.SaveCompletion.NEWER_EDITS) {
      newerEditsBeforeSave(outcome.path(), batch);
      cancelled.run();
    } else if (outcome.error() != null) {
      saveFailureReporter.accept(outcome, batch);
      cancelled.run();
    } else if (outcome.result() == StudioDocument.SaveResult.CONFLICT) {
      if (disposed || !editor.selectPath(outcome.path())) {
        cancelled.run();
        return;
      }
      long generation = editor.selectionGeneration();
      if (!java.util.Objects.equals(outcome.snapshot(), editor.currentText())) {
        newerEditsBeforeSave(outcome.path(), false);
        cancelled.run();
        return;
      }
      var choice = conflictDecision.applyAsInt(outcome.path());
      if (!reloadTargetCurrent(outcome.path(), generation)
          || !java.util.Objects.equals(outcome.snapshot(), editor.currentText())) {
        cancelled.run();
        return;
      }
      if (choice == 0) {
        editor.overwriteCurrent(
            retry -> saved(retry, afterConflict, afterConflict, cancelled, batch));
      } else if (choice == 1) {
        editor.discardAndReloadCurrent(retry -> {
          if (disposed) return;
          if (retry.error() != null) {
            reloadFailureReporter.accept(retry);
            cancelled.run();
          } else if (retry.result() == StudioDocument.SaveResult.CONFLICT) {
            showReloadConflict(retry.path());
            cancelled.run();
          } else {
            afterConflict.run();
            if (!disposed) status.message("Reloaded " + retry.path() + ".");
          }
        });
      } else {
        cancelled.run();
      }
    } else {
      status.clearProblem("file.save");
      // A save writes a file the review froze. Checked and not assumed, since this is also
      // reached when there was nothing to write.
      reviewedSiteChanged(false);
      afterSave.run();
    }
  }

  private void newerEditsBeforeSave(Path file, boolean batch) {
    if (batch) {
      status.problem(
          "file.save",
          "Some design files changed while Studio was saving.",
          "file.save-all",
          "Save all",
          () -> run("file.save-all"));
    } else {
      status.problem(
          "file.save",
          file + " changed while Studio was saving.",
          "status.retry",
          "Save",
          () -> retryFileAction("file.save", file));
    }
  }

  private void showSaveFailure(EditorPanel.SaveOutcome outcome, boolean batch) {
    showWorkspaceDetails(
        batch ? "Save all" : "Save file",
        saveFailureText(site.root(), outcome.path(), batch ? editor.dirtyFiles() : List.of()),
        failureText(outcome.error()),
        batch ? "file.save-all" : "file.save",
        batch ? "Save all" : "Save",
        batch ? () -> run("file.save-all") : () -> retryFileAction("file.save", outcome.path()));
  }

  /// A04: with several sites open, and two of them perhaps sharing a folder name, the failure says
  /// which site by its full path, and a Save all says what is still unsaved there, since a close or
  /// Quit waiting on it does not go ahead.
  static String saveFailureText(Path root, Path failed, List<Path> unsaved) {
    var text =
        new StringBuilder("Studio couldn’t save ")
            .append(shownPath(root, failed))
            .append(" in ")
            .append(root.getFileName())
            .append(". Your edits are still open.\n")
            .append(root);
    if (!unsaved.isEmpty()) {
      text.append("\n\nStill unsaved here:");
      int shown = 0;
      for (var file : unsaved) {
        if (shown++ == 8) {
          text.append("\n").append(unsaved.size() - 8).append(" more");
          break;
        }
        text.append("\n").append(shownPath(root, file));
      }
    }
    return text.toString();
  }

  private static String shownPath(Path root, Path file) {
    var path = file.isAbsolute() && file.startsWith(root) ? root.relativize(file) : file;
    return org.assemblyengine.studio.contracts.SitePath.slashed(path);
  }

  private void showReloadFailure(EditorPanel.SaveOutcome outcome) {
    showWorkspaceDetails(
        "Reload file",
        "Studio couldn’t reload " + outcome.path() + ". Your edits are still open.",
        failureText(outcome.error()),
        "status.retry",
        "Retry",
        () -> retryFileAction("file.reload", outcome.path()));
  }

  private int askConflictDecision(Path path) {
    var answer = new int[] {-1};
    saveConflictChoice(path, choice -> answer[0] = choice).showModal(this, "Save file");
    return answer[0] < 0 ? 2 : answer[0];
  }

  static DialogScaffold saveConflictChoice(Path path, java.util.function.IntConsumer choose) {
    return Messages.choicePanel(
        path + " changed on disk. Your edits are still open.",
        List.of("Overwrite disk file", "Reload from disk"),
        DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
        choose);
  }

  /// One of several items, chosen from a list. [Messages] asks for text or a button, not an item.
  ///
  /// @return the selected index, or -1 when the builder cancelled
  private int pick(
      String title, String message, String label, List<String> items, String confirmLabel) {
    var scaffold = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    var choices = new JComboBox<>(items.toArray(String[]::new));
    choices.setName("workspaceChoice");
    scaffold.heading(message).body(FormLayout.form().field(label, choices));
    scaffold.closeLabel("Cancel");
    var picked = new int[] {-1};
    scaffold
        .primary(confirmLabel)
        .addActionListener(event -> {
          picked[0] = choices.getSelectedIndex();
          scaffold.dismiss();
        });
    scaffold.showModal(this, title);
    return picked[0];
  }

  private void chooseSite() {
    FilePickers.folder(this, "Open site", "Open site", site.root()).ifPresent(openSite);
  }

  private void closeWindow() {
    var window = SwingUtilities.getWindowAncestor(this);
    if (window != null) requestClose(window::dispose);
  }

  /// Shows the command an action would run. The demo runs no `ae` command, and an action with none
  /// says it is not in the demo yet.
  private void showCommandOrExplain(String id) {
    var name = withoutEllipsis(actionName(Actions.get(id)));
    var line = commandLine(id);
    if (line == null) {
      status.message("The demo doesn’t include “" + name + "”.");
      return;
    }
    CommandDialog.show(this, name, line);
  }

  private static String withoutEllipsis(String name) {
    return name.endsWith("…") ? name.substring(0, name.length() - 1) : name;
  }

  void showWorkspaceProblem(
      String key, String title, String headline, Throwable failure, Runnable retry) {
    status.problem(
        key,
        headline,
        "status.details",
        "Details",
        () ->
            showWorkspaceDetails(
                title, headline, failureText(failure), "status.retry", "Retry", retry));
  }

  private static String failureText(Throwable failure) {
    var output = new StringWriter();
    failure.printStackTrace(new PrintWriter(output));
    return output.toString();
  }

  private void showWorkspaceDetails(
      String title,
      String headline,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    workspaceDetailsDialog(
            DialogScaffold.Risk.ORDINARY,
            headline,
            null,
            details,
            actionId,
            actionLabel,
            action == null
                ? null
                : () -> {
                  if (!disposed) action.run();
                })
        .showModal(this, title);
  }

  private static DialogScaffold workspaceDetailsDialog(
      DialogScaffold.Risk risk,
      String headline,
      String choice,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, risk).heading(headline);
    if (choice != null) dialog.intro(choice).closeLabel("Cancel").cancelByDefault();
    var disclosure = (Disclosure) ProblemDetails.disclosure("workspaceDetails", details);
    disclosure.toggle().setActionCommand("status.details");
    disclosure.setExpanded(choice == null);
    dialog.body(disclosure);
    if (action != null) {
      var recover = dialog.primary(actionLabel);
      recover.setActionCommand(actionId);
      recover.addActionListener(event -> {
        dialog.dismiss();
        SwingUtilities.invokeLater(action);
      });
    }
    return dialog;
  }

  @Override
  public String commandLine(String id) {
    // A layer action runs no ae command, so there is nothing to show before it runs.
    if (siteActions.has(id)) return null;
    if (id.equals("server.apply-dry-run"))
      return "Choose a plan and server to see the exact dry-run command.";
    if (id.equals("server.fetch-world"))
      return "Review the world snapshot and block list commands before fetching.";
    if (id.equals("server.check"))
      return "Choose a receipt and world snapshot, then review the check command.";
    if (id.equals("edit.check-format"))
      return site.isDemo() ? null : "See the exact command before checking design file formatting.";
    if (id.equals("edit.format"))
      return site.isDemo() ? null : "See the exact command before formatting design files.";
    if (id.equals("plan.again"))
      return "Choose the world snapshot and block list, then see the exact plan command.";
    if (id.equals("plan.render")) return "Choose the views and see the exact render commands.";
    if (id.equals("plan.note"))
      return "Choose the receipt and the renders you checked, then verify the exact command.";
    if (!site.isDemo()) {
      return null;
    }
    var template = Actions.get(id).command();
    if (template == null) {
      return null;
    }

    var line = template;
    for (var placeholder : placeholderValues().entrySet()) {
      line = line.replace(placeholder.getKey(), placeholder.getValue());
    }
    return line;
  }

  /// What each `{placeholder}` of a command template stands for in the demo. A placeholder with no
  /// explicit selection, such as `{plan}`, stays as written.
  private Map<String, String> placeholderValues() {
    var receipts = site.receipts();
    var file = editor.currentFile();
    return Map.of(
        "{snapshot}", "4c1e09a2",
        "{assets}", "~/assets/1.20.1.zip",
        "{servers}", "~/.config/assembly/servers.json",
        "{server}", "sandbox-1",
        "{receipt}", receipts.isEmpty() ? "{receipt}" : receipts.getFirst(),
        "{who}", "builder",
        "{file}", file == null ? "{file}" : file.toString());
  }

  @Override
  public void status(String text) {
    notice(text);
  }

  /// A short outcome. One that teaches the undo key also offers the same undo as a link, since a
  /// key depends on where focus is and a link does not.
  private void notice(String text) {
    if (text != null && text.endsWith(Actions.designUndoHint())) {
      status.message(
          text, UNDO_DESIGN_EDIT, "Undo", () -> MenuBars.dispatch(this, UNDO_DESIGN_EDIT));
    } else {
      status.message(text);
    }
  }

  @Override
  public SiteActions siteActions() {
    return siteActions;
  }

  org.assemblyengine.studio.extensions.ExtensionSession extensionSession() {
    return extensions == null ? null : extensions.session();
  }

  ExtensionPresentation extensionPresentation() {
    return extensions == null ? null : extensions.presentation();
  }

  private void disableExtension() {
    var modules = extensions.session().loadedModules();
    if (modules.isEmpty()) return;
    var names = modules.stream().map(ExtensionSession.LoadedModule::name).toList();
    var labels =
        modules.stream()
            .map(module -> distinguishExtension(module.name(), module.fingerprint(), names))
            .toList();
    int index =
        pick(
            "Disable extension",
            "Which extension should Studio disable for next time? It stays loaded until this site closes.",
            "Extension",
            labels,
            "Disable extension");
    if (index >= 0) disableExtension(modules.get(index));
  }

  private void disableExtension(ExtensionSession.LoadedModule module) {
    extensions
        .session()
        .disable(module.fingerprint())
        .whenCompleteAsync(
            (unused, failure) -> {
              if (disposed) return;
              if (failure == null) {
                status.clearProblem("extensions.disable");
                status.message(
                    "Studio won’t load this file for "
                        + module.name()
                        + " the next time you open the site.");
              } else {
                showWorkspaceProblem(
                    "extensions.disable",
                    "Disable extension",
                    "Studio couldn’t disable " + module.name() + ".",
                    failure,
                    () -> disableExtension(module));
              }
            },
            SwingUtilities::invokeLater);
  }

  private void manageExtensions() {
    extensions
        .session()
        .rememberedDecisions()
        .whenCompleteAsync(
            (decisions, failure) -> {
              if (disposed) return;
              if (failure != null) {
                showWorkspaceProblem(
                    "extensions.manage",
                    "Manage extensions",
                    "Studio couldn’t load saved extension permissions.",
                    failure,
                    this::manageExtensions);
                return;
              }
              status.clearProblem("extensions.manage");
              if (decisions.isEmpty()) {
                Messages.inform(this, "Manage extensions", "No remembered extension decisions.");
                return;
              }
              var names =
                  decisions.stream().map(ExtensionSession.RememberedDecision::name).toList();
              var labels =
                  decisions.stream()
                      .map(decision ->
                          distinguishExtension(decision.name(), decision.fingerprint(), names)
                              + " · "
                              + extensionState(decision))
                      .toList();
              int index =
                  pick(
                      "Manage extensions",
                      "Which saved permission do you want to open? It applies to this exact file in every site.",
                      "Saved permission",
                      labels,
                      "Continue");
              if (index < 0) return;
              var selected = decisions.get(index);
              forgetExtensionDialog(
                      selected.name(),
                      selected.fingerprint(),
                      () -> {
                        if (!disposed) forgetExtensionDecision(selected);
                      })
                  .showModal(this, "Forget extension decision");
            },
            SwingUtilities::invokeLater);
  }

  static DialogScaffold forgetExtensionDialog(String name, String fingerprint, Runnable forget) {
    return workspaceDetailsDialog(
        DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
        "Forget the saved permission for " + name + "?",
        "Studio will ask before loading this file the next time you open a site that uses it. "
            + "Open sites keep their current extensions.",
        fingerprint,
        "extensions.manage",
        "Forget decision",
        forget);
  }

  private static String distinguishExtension(String name, String fingerprint, List<String> names) {
    return names.indexOf(name) == names.lastIndexOf(name)
        ? name
        : name + " · " + CommandDefaults.shortId(fingerprint);
  }

  private static String extensionState(ExtensionSession.RememberedDecision decision) {
    if (decision.allowed()) {
      return decision.loaded() ? "Loaded in this site" : "Allowed, not loaded in this site";
    }
    return decision.loaded() ? "Disabled for next time; still loaded in this site" : "Not allowed";
  }

  private void forgetExtensionDecision(ExtensionSession.RememberedDecision decision) {
    extensions
        .session()
        .forgetDecision(decision.fingerprint())
        .whenCompleteAsync(
            (unused, failure) -> {
              if (disposed) return;
              if (failure == null) {
                status.clearProblem("extensions.forget");
                status.message(
                    "Studio will ask before loading "
                        + decision.name()
                        + " the next time you open a site that uses it.");
              } else {
                showWorkspaceProblem(
                    "extensions.forget",
                    "Forget extension decision",
                    "Studio couldn’t forget the saved permission for " + decision.name() + ".",
                    failure,
                    () -> forgetExtensionDecision(decision));
              }
            },
            SwingUtilities::invokeLater);
  }

  PaneRegistry extensionPanes() {
    return panes;
  }

  DockHost dockHost() {
    return dock;
  }

  /// The pictures a loaded extension gives the setting `member` of a `kind` element, if any.
  java.util.Optional<
          java.util.function.Function<
              String, java.util.Optional<org.assemblyengine.studio.api.Contributions.Picture>>>
      elementPictures(String kind, String member) {
    return extensions == null ? java.util.Optional.empty() : extensions.pictures(kind, member);
  }

  private org.assemblyengine.studio.kits.KitEditor focusedKit() {
    return kitPanes == null ? null : kitPanes.focused();
  }

  /// The open kit panes, made on first use so a site whose extensions offer no kit has none.
  KitPanes kitPanes() {
    if (kitPanes == null) kitPanes = new KitPanes(this, site.root());
    return kitPanes;
  }

  ElementInspector elementInspector() {
    return inspector;
  }

  WorkspaceToolbar workspaceToolbar() {
    return toolbar;
  }

  LayoutStore workspaceLayouts() {
    return LayoutStore.forSite(preferences, site.root(), site.name());
  }

  Map<String, Object> layoutView() {
    return org.assemblyengine.studio.settings.SiteStateStore.layoutView(
        withCurrentView(SiteState.empty()));
  }

  void applyLayoutView(Map<String, Object> state) {
    var saved = org.assemblyengine.studio.settings.SiteStateStore.readLayoutView(state);
    if (saved.view() != null) {
      restoreView(saved.view());
      restoreLayers(saved.layers());
    }
  }

  private void restoreView(SiteState.View view) {
    view3d.restoreSlices(view.top(), view.side());
    var eye = view.camera();
    if (eye != null
        && Integer.valueOf(SiteState.View.FRAMING_GENERATION).equals(view.framingGeneration())) {
      view3d.moveTo(new Camera(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance()));
    }
    // See-through returns to the 3D mode, so the mode comes after it.
    view3d.setSeeThrough(view.seeThrough());
    view3d.cutAbove(view.cutHeight());
    var mode = viewMode(view.mode());
    if (mode != null) view3d.setMode(mode);
  }

  private void restoreLayers(SiteState.Layers shown) {
    if (localScene != null) localScene.showLayers(shown.world(), shown.design());
    marks.restoreLayers(shown.plan(), shown.findings());
    layers.review().setVisible(shown.review());
  }

  StudioPreferences workspacePreferences() {
    return preferences;
  }

  /// Whether a module's solve is held until the design check in flight settles.
  private boolean solveWaitsForCheck() {
    return extensions != null && extensions.solveWaitingForCheck();
  }

  boolean hasExtensionJobs() {
    return extensions != null && extensions.busy();
  }

  WorkspaceToolbar.ExtensionCommand toolCommand(String id) {
    return tools == null ? null : tools.command(id);
  }

  String drawingGuide() {
    if (tools == null || tools.session().tool() == null && tools.session().hostDraft() == null)
      return "";
    return tools.layer().drawingGuide();
  }

  void cancelExtensionJobs() {
    if (extensions != null) extensions.cancelRunning();
  }

  private List<ExtensionJobs.ReportedStop> stopsFor(String name) {
    return extensions == null ? List.of() : extensions.stopsFor(name);
  }

  private void memberWritten(ElementInspector.MemberChange edit) {
    if (extensions != null && extensions.memberWritten(edit)) refreshExtensionAvailability();
  }

  // An address a Review row or a decision asked to show. It is applied when the Inspector has the
  // element's members, and again as they reload for a moment after, because the reload that a
  // decision causes rebuilds the shapes and forgets which one was current.
  private DesignAddress shownAddress;
  private long shownAddressUntil;

  private void showReviewAddress(DesignAddress address) {
    shownAddress = address;
    shownAddressUntil = System.nanoTime() + 3_000_000_000L;
    if (!address.element().equals(selection.current())) selection.select(address.element());
    applyShownAddress();
  }

  private void applyShownAddress() {
    var request = shownAddress;
    if (request == null) return;
    if (System.nanoTime() > shownAddressUntil) {
      shownAddress = null;
      return;
    }
    var part = request.part();
    if (part == null || !request.element().equals(selection.current())) return;
    if (shapes.contains(part) && !part.equals(shapes.current().orElse(null)))
      shapes.select(part, this);
  }

  void runAt(DesignAddress address, String id) {
    var request = new AddressAction(address, id);
    pendingAddressAction = null;
    if (!address.element().equals(selection.current())) selection.select(address.element());
    var part = address.part();
    if (part == null) {
      if (id.equals("finding.go-to-setting")) revealSelectedElement(address.element());
      return;
    }
    var members = inspector.currentMembers();
    if (members == null || !members.members().element().name().equals(address.element())) {
      pendingAddressAction = request;
      if (id.equals("finding.go-to-setting")) dock.focusPane("inspector");
      return;
    }
    applyAddressAction(request);
  }

  private void finishAddressAction(AddressAction request, ElementInspector.MemberSelection loaded) {
    if (disposed || pendingAddressAction != request || inspector.currentMembers() != loaded) return;
    pendingAddressAction = null;
    if (request.address().element().equals(selection.current())
        && request.address().element().equals(loaded.members().element().name())) {
      applyAddressAction(request);
    }
  }

  private void applyAddressAction(AddressAction request) {
    var address = request.address();
    var id = request.actionId();
    var part = address.part();
    if (id.equals("finding.go-to-setting")) {
      dock.focusPane("inspector");
      if (!inspector.revealAddress(part)) revealSelectedElement(address.element());
    } else if (shapes.contains(part)) {
      shapes.select(part, this);
      MenuBars.dispatch(this, id);
    } else revealSelectedElement(address.element());
  }

  private ElementShapes.ShapeId activeShapeId() {
    return shapes
        .currentShape()
        .map(ElementShapes.Shape::id)
        .orElseGet(() -> shapes.current().orElse(null));
  }

  private ElementShapes.LevelId activeLevelId() {
    return shapes.currentLevel().map(ElementShapes.Level::id).orElseGet(shapeDrawing::currentLevel);
  }

  private String shapeEditRefusal() {
    if (agent != null && agent.turnRunning()) return "Wait for the agent turn to finish.";
    return proposals != null && proposals.isOpen()
        ? "Finish the open review before editing shapes."
        : null;
  }

  private String previewGripUnavailable() {
    var reason = shapeEditRefusal();
    return reason != null ? reason : view3d.previewGripUnavailable();
  }

  void refreshExtensionAvailability() {
    if (disposed) return;
    if (view3d != null) view3d.invalidateExtensionOverlays();
    syncNeedsSolve();
    if (messages != null) messages.refresh();
    if (inspector != null) inspector.refreshDrawingAvailability();
    if (tools != null) tools.layer().drawingInputChanged();
    for (var listener : List.copyOf(availabilityListeners)) listener.run();
    stateChanged.run();
  }

  @Override
  public boolean demo() {
    return site.isDemo();
  }
}
