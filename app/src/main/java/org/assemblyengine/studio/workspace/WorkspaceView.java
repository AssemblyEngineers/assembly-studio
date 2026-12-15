package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.HeadlessException;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import javax.swing.AbstractAction;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTextField;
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
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FetchSnapshot;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.demo.DemoScene;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.editor.AeEditor.FindingMark;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.ElementDiscovery;
import org.assemblyengine.studio.view3d.HandleLayer;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.RecordedScene;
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
  static BiFunction<PaneRegistry, WorkspaceView, DockHost> hostFactory = DockHost::create;

  Path blockListFile() {
    var registry = usedInputs().registry();
    if (registry == null || !registry.matches("[0-9a-f]{64}")) return null;
    return site.root().resolve(".ae/registry").resolve(registry + ".json");
  }

  boolean hasPlanInputs() {
    return usedInputs().complete() && lsp.designCurrent();
  }

  String newestPlanId() {
    return commandFacts.newestPlan();
  }

  PlanFreshness.CurrentDesignPlan currentDesignPlan() {
    var freshness = planFreshness();
    boolean dirty = editor.hasUnsavedDesignFiles();
    var current =
        freshness.currentDesign(
            dirty,
            startup == null || startup.trusted(),
            hasPendingSolve() ? planSolveStep() : null);
    return current != null
        ? current
        : freshness.nextDesignPlan(
            dirty, planPreparationReason(), toolbarCommands().stream().findFirst().orElse(null));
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

  private final CommandForms commandForms;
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
  private final AtomicBoolean serverUpdateQueued = new AtomicBoolean();
  private final ExtensionWorkspace extensions;
  private boolean checkpointsOpened;
  private KitPanes kitPanes;
  private final JPanel extensionNotices = new StudioPanel();

  /// What docking, tools and extension modules add to this window. Each window has its own, so a
  /// second site never sees the first one's actions.
  private final SiteActions siteActions = new SiteActions();

  private final CommandBindings commands = new CommandBindings();
  private final PreviewCommands previewCommands;
  private final DrawingCommands drawingCommands;

  private JDialog languageDialog;
  private final DocumentDialogs dialogs = new DocumentDialogs(this);
  private final DocumentActions documents;
  private final WorkspaceClosing closing;
  private IntSupplier closeDecision;
  private final SiteFileMonitor files;
  private final SiteArtifactReads artifactReads;
  private final ElementDiscovery elementDiscovery;
  private final Runnable unsubscribeWorkspace;
  private final StatusBar status = new StatusBar();
  private final WorkspaceProblems problems = new WorkspaceProblems(this, status, () -> disposed);
  private final ServerStatus serverStatus = new ServerStatus(this);
  private final TasksPopover tasks;
  private final EditorPanel editor;
  private final DesignFileWorkflow designFileWorkflow;
  private final ElementRenameWorkflow elementRename;
  private final ServerBanners banners;
  private final SiteTree tree;
  private final AllFindings findings;
  private Findings.Finding inlineFinding;
  private FindingCard inlineCard;
  private org.assemblyengine.studio.editor.AeEditor inlineEditor;
  private final PreviewData preview;
  private final PlanPane planPane;
  private final ReceiptSummary receiptSummary;
  private String selectedPlanId;
  private String selectedReceiptId;
  private CommandFlow.Facts commandFacts = CommandFlow.Facts.EMPTY;
  private boolean siteFilesLoaded;
  private boolean inspectingPlan;
  private final PlanConfirmations confirmations;
  private SiteServerChoice serverChoice;
  // The window's bounds and the screens, read when the site's state is saved; null until the
  // window has been placed, so a window that never opened saves no place for its site.
  private Supplier<Rectangle> windowBounds;
  private Supplier<List<WindowPlacement.Screen>> screens;
  // Fetches whose stored files the engine has been told about, or that ended before this window.
  private final Set<Long> followedFetches = new HashSet<>();
  private SiteArtifacts.Snapshot siteArtifacts = new SiteArtifacts.Snapshot(List.of(), List.of());
  private final Set<String> verifiedExtensionReceipts = ConcurrentHashMap.newKeySet();
  private Map<String, ArtifactDate> artifactDates = Map.of();
  private PlanHistory.SnapshotTicks snapshotTicks = PlanHistory.SnapshotTicks.EMPTY;
  private Runnable unsubscribeMutations = () -> {};
  private Runnable unsubscribeOperations = () -> {};
  private final Runnable localHistoryChanged = this::commandsChanged;

  /// The plan the status bar's kept result names, so the result is taken back once the plan is
  /// deleted or replaced.
  ///
  /// @param after the read of saved files under way when the result was given, which may predate
  ///   the plan, so only a later read says what became of it
  /// @param modified when the plan was written, from the first read after the result, or null
  /// @param plans the site's plans in that read, or null before it
  private record PlanResult(String plan, long after, Instant modified, Set<String> plans) {
    String key() {
      return "plan " + plan;
    }
  }

  private PlanResult planResult;

  private PlanProvenance displayedPlanProvenance;

  private final View3dPane view3d;
  private final HandleLayer handles;
  private final ToolPanel tools;
  private long solveOwnerRequest;
  private List<LanguageServer.Element> solveOwners = List.of();
  private final ElementSolveWorkflow solves;
  private final WorkspaceToolbar toolbar;
  private final AnnotationsPanel annotations;
  // The demo's scene, or null. Closed with the window, since its meshes are direct memory.
  private RecordedScene recordedScene;
  private final LayeredScene layers;
  private final SceneMarks marks;
  private final ProposalController proposals;
  private final AgentPanel agent;
  private List<Findings.Finding> agentFindings = List.of();
  // Null for a demo site, which draws the built-in scene.
  private final LocalScene localScene;
  private final ElementSelection selection = new ElementSelection();
  private final ElementShapes shapes = new ElementShapes();
  private final ShapeNavigation shapeNavigation = new ShapeNavigation(selection, shapes);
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
  private JDialog standalonePlanDialog;
  private PlanComparisonBrowser comparison;
  private JDialog formatCheckDialog;
  private JDialog formatRewriteDialog;
  private JDialog serversDialog;
  private JDialog recoveryDialog;
  private JDialog elementDialog;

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
    this.operations = Objects.requireNonNull(operations);
    this.formatSession = operations.formatSession(mutationRuns.ownership());
    this.localCommandRuns = Objects.requireNonNull(localCommandRuns);
    this.mutationRuns = Objects.requireNonNull(mutationRuns);
    this.preferences = preferences;
    this.openSite = openSite;
    this.changeTheme = changeTheme;
    this.appQuit = appQuit;
    this.site = site;
    commandForms = new CommandForms(this, site, preferences, mutationRuns);
    this.files = new SiteFileMonitor(site);
    this.artifactReads = new SiteArtifactReads(site, localCommandRuns, mutationRuns);
    elementDiscovery = new ElementDiscovery(site.root());
    this.lsp = site.lsp();
    solves = createElementSolves();
    tasks = createTasksPopover();
    status.setEngine(serverStatus.control());
    memory = openSiteMemory(siteMemory);
    confirmations = new PlanConfirmations(memory == null ? null : memory.saved().planned());
    initializeRememberedChoices();
    restorable = restorableTabs(siteMemory);
    this.engines = resolveWorkspaceEngine(engines);
    startup = createLanguageStartup(startups);
    this.engines.sessionState(() -> engineState().settingsState);
    StudioTheme.bg(this, "surface-base");

    banners = new ServerBanners(lsp, this::goTo, site.isDemo(), startup, this);
    editor = new EditorPanel(site, status::right, banners::bannerFor, operations);
    documents = createDocumentActions();
    closing = createClosing();
    configureEditorActions();
    var mode = site.isDemo() ? WorkspaceToolbar.Mode.RECORDED_DEMO : WorkspaceToolbar.Mode.LOCAL;
    tree = createSiteTree(mode);
    designFileWorkflow = new DesignFileWorkflow(this, site, tree, elementDiscovery);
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
    tools = createDrawingTools();
    bindDrawingFiles();
    shapeDrawing =
        new HostShapeDrawing(tools, shapes, inspector, this::shapeEditRefusal, this::levelReach);
    connectDrawingAndInspector();
    messages = createDesignMessages();
    connectInspectorMessagesAndSelection();
    proposals = createReview();
    connectSolverJobReporting();
    agent = createAgent(mode);
    dock = createDock();
    previewCommands = new PreviewCommands(view3d, dock, memory);
    drawingCommands = new DrawingCommands(tools, shapes, shapeDrawing);
    elementRename =
        new ElementRenameWorkflow(
            site, selection, editor, proposals, this::agentWriting, operations);
    bindCommands();
    connectDock();

    toolbar = new WorkspaceToolbar(site.name(), mode, this);
    assembleWorkspaceChrome();

    unsubscribeWorkspace = observeWorkspace();
    extensions = createLocalExtensions();
    scheduleWorkspaceStartup();
    watchWorkspaceInputs();
  }

  private Runnable observeWorkspace() {
    openAndObserveEditorFiles();
    linkSelection();
    var stopServerUpdates = lsp.onChange(this::serverChanged);
    var stopEngineUpdates = engines.onChange(this::engineChanged);
    return () -> {
      stopServerUpdates.run();
      stopEngineUpdates.run();
    };
  }

  private void bindCommands() {
    var text = new EditorCommands(editor, lsp, site.isDemo());
    text.bind(commands, documents);
    bindFiles(text);
    bindEditing();
    bindNavigation();
    bindShell();
    bindPanes();
    bindEngine();
    bindSite();
    bindPreviewCommands();
    bindMessages();
    bindSolve();
    ReviewCommands.bind(commands, proposals, agent);
    bindPlans();
    bindRuns();
    bindServerCommands();
    commands.verifyCoverage();
  }

  private DocumentActions createDocumentActions() {
    return new DocumentActions(site.root(), editor, dialogs, problems, status, this::run);
  }

  private WorkspaceClosing createClosing() {
    return new WorkspaceClosing(
        documents,
        editor,
        () -> kitPanes,
        operations,
        this::closePolicy,
        status,
        this::showWorldCloseBlock,
        () -> run("app.quit"));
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
            site.isDemo() ? null : folder -> designFileWorkflow.createInFolder(folder)),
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
    planPane.records.outOfDate(this::planOutOfDate);
    planPane.records.applicable(this::planApplicable);
    planPane.records.onSelection(this::selectStoredPlan, this::openReceipt);
    planPane
        .renders()
        .onOpen((view, image) ->
            previewCommands.move(() -> {
              view3d.setMode(ViewMode.RENDER);
              view3d.renders().selectRender(view, image);
            }));
    planPane.onApply(id -> run("server.apply", id));
    planPane.applied(id -> PlanHistory.applyOf(siteArtifacts, id));
    planPane.stoppedPartway(id -> PlanHistory.stoppedPartway(siteArtifacts, id));
    planPane.onRollBack(id -> {
      var receipt = PlanHistory.applyOf(siteArtifacts, id);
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
    marks.onFindingActions(() -> run("view.findings"), this::goToFindingSource);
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
    findings.onShowInView(
        finding -> previewCommands.move(() -> marks.showFinding(finding, status::message)));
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
        lsp, view3d.sliceView(), selection, inspectorClient(), this::applyDesignEdit, this::run);
  }

  private WorkspaceClient inspectorClient() {
    if (!site.isDemo()) return new WorkspaceClient(ServeChannel.over(lsp));
    var recorded = new RecordedServe(site.root().getParent().getParent().resolve("serve"));
    return new WorkspaceClient(recorded, recorded::supportsPrint);
  }

  private void configureInspectorEdits() {
    inspector.trustState(() -> startup == null || startup.trusted());
    inspector.onNamedEdit(editor::applyPrintedEdit);
    inspector.onPreviewSaving(view3d::editSaveProgress);
    var settingsFile = Path.of("settings.ae");
    inspector.onRecoveryNavigation(
        this::jumpTo,
        () -> editor.open(settingsFile),
        () -> Files.isRegularFile(site.root().resolve(settingsFile)));
  }

  private HandleLayer createDesignHandles() {
    var handles =
        new HandleLayer(
            view3d,
            shapes,
            path ->
                Path.of(path).equals(editor.currentFile()) && !editor.isBusy()
                    ? editor.currentText()
                    : null,
            inspector::commit);
    handles.onOpenDesignFile(editor::open);
    editor.onExternalReload(handles::externalReload);
    return handles;
  }

  private ToolPanel createDrawingTools() {
    return new ToolPanel(
        lsp,
        site.isDemo()
            ? new RecordedServe(site.root().getParent().getParent().resolve("serve"))
            : ServeChannel.over(lsp),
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
                        outcome instanceof WorkspaceEditApplier.Refused refused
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
              .map(LanguageServer.Element::name)
              .collect(Collectors.toUnmodifiableSet());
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
      if (file == null || !DesignFiles.acceptsElements(file)) file = lastElementDesignFile;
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
        this::goToFindingSource);
  }

  private void connectInspectorMessagesAndSelection() {
    messages.onShowFinding(
        finding -> previewCommands.move(() -> marks.showFinding(finding, status::message)));
    messages.onSnapshotWorld(
        this::siteSnapshotWorld,
        () ->
            canFetchForTest != null
                ? canFetchForTest.getAsBoolean()
                : unavailableReason("server.fetch-world") == null,
        () -> run("server.fetch-world"));
    if (!site.isDemo())
      messages.onNewDesignFile(
          designFileWorkflow::moveToNew,
          file -> site.designFiles().contains(file),
          designFileWorkflow::moveToExisting);
    inspector.onMemberWritten(this::memberWritten);
    inspector.onAddressChanged(() -> {
      messages.refresh();
      if (memory != null) memory.changed();
    });
    findings.present(messages::finding);

    inspector.onMembers(selected -> {
      if (selected == null) handles.show(null, null, true);
      else
        handles.show(
            selected.target(),
            selected.members(),
            selected.readOnly() || selected.shapePrintUnavailable() != null);
      restoreSiteAddress(selected);
      tools.select(selected);
      syncSolveOwners(selected);
      syncDockShape();
      messages.refresh();
      syncInlineFinding();
      // A newly loaded Inspector message may have selected its own setting after the rebuild.
      if (selected != null) shapeNavigation.restoreReviewAddress();
      if (selected != null && pendingAddressAction != null) {
        var pending = pendingAddressAction;
        // The member callback updates geometry before the Inspector has installed the rows.
        SwingUtilities.invokeLater(() -> finishAddressAction(pending, selected));
      }
    });
    shapes.listen(shapeNavigation::shapesChanged);
  }

  private void connectSolverJobReporting() {
    tools
        .session()
        .onJobStarted((start, solver) ->
            proposals.jobStarted(start.started().job(), solver.component(), start.binding()));
  }

  private AgentPanel createAgent(WorkspaceToolbar.Mode mode) {
    var panel =
        new AgentPanel(
            mode,
            this,
            preferences,
            site.root(),
            documents::saveForAgent,
            this::agentContext,
            () -> this.engines.current().map(engine -> engine.executable()),
            proposals);
    editor.diskOwnedElsewhere(this::agentWriting);
    editor.onSiteDiskChange(this::reviewedSiteChanged);
    editor.onSiteFilesChanged(this::refreshSiteFiles);
    panel.annotations(annotations);
    return panel;
  }

  private ProposalController createReview() {
    var scene = new ReviewScene(view3d, layers, marks);
    return new ProposalController(
        site, preferences, lsp, editor, status, selection, scene, new ProposalLinks());
  }

  private DockHost createDock() {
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
    if (site.isDemo()) replayRecordedFetch();
    return hostFactory.apply(panes, this);
  }

  private void connectDock() {
    bindDockEvents();
    connectAgentStatus();
    restoreLayoutAndBindWindowActions();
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
        if (agentWriting() && solves.cancelPending()) syncNeedsSolve();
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
    extensionNotices.setLayout(new BoxLayout(extensionNotices, BoxLayout.Y_AXIS));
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

  private void scheduleWorkspaceStartup() {
    // Before the language service starts, so the forms of a site nobody has trusted have it too.
    if (!site.isDemo()) this.engines.locate();
    if (startup != null) {
      startup.onChange(this::serverChanged);
      startup.onTrustGranted(this::startExtensionsWhenReady);
      // After the window is shown, so a question has a window to sit over.
      SwingUtilities.invokeLater(startup::begin);
    }
    // After the window is built and the 3D view exists.
    if (memory != null) SwingUtilities.invokeLater(this::restoreSiteState);
    SwingUtilities.invokeLater(() -> proposals.begin(this::checkpointsOpened));
  }

  private ExtensionWorkspace createLocalExtensions() {
    return preferences != null && !site.isDemo()
        ? new ExtensionWorkspace(site.root(), preferences.directory(), selection, lsp, this)
        : null;
  }

  private void checkpointsOpened() {
    checkpointsOpened = true;
    startExtensionsWhenReady();
  }

  private void startExtensionsWhenReady() {
    // Recovery can move the lock file. Trust must also be settled before even remembered
    // extensions can be discovered and loaded. Either prerequisite can finish first.
    if (!disposed
        && extensions != null
        && checkpointsOpened
        && startup != null
        && startup.initialTrustGranted()) {
      extensions.start();
    }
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
    files.watch(
        proposals::designFileChanged,
        this::invalidatePlanInputs,
        this::siteFilesChanged,
        this::artifactWatchFailed);
    refreshArtifacts();
  }

  Jobs.OwnedJob startExtensionJob(ExtensionJobs jobs, Jobs.Request request) {
    var started = jobs.start(request);
    solves.cancelPending();
    proposals.solveStarted();
    return started;
  }

  void stopWatchingSiteForTest() {
    files.stopWatching();
  }

  void catalogDeliveryForTest(Consumer<Runnable> delivery) {
    artifactReads.catalogDeliveryForTest(delivery);
  }

  private void artifactWatchFailed(Exception failure) {
    if (disposed) return;
    // The debounce cannot deliver the replacement read after the watcher stops.
    if (commandFacts.designs().containsValue(PlanDesignMatch.CHECKING)) refreshArtifacts();
    String text = "Studio can’t watch for changes to site files.";
    status.persistentProblem(
        text,
        "status.details",
        "Details",
        () ->
            problems.details(
                "Site file watching",
                text,
                WorkspaceProblems.failureText(failure),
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
            Annotations.file(site.root()).toString(),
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
            .filter(tab -> Files.isRegularFile(site.root().resolve(tab.file())))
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
    shapeNavigation.restoreRememberedAddress(part);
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
  Rectangle savedWindowBounds(List<WindowPlacement.Screen> available) {
    return memory == null ? null : WindowPlacement.restored(memory.saved().window(), available);
  }

  /// From now on the site's state saves where the window is: `bounds` reads the window's bounds, or
  /// null while it has none to keep, such as while minimized, and `available` the screens.
  void windowPlaced(Supplier<Rectangle> bounds, Supplier<List<WindowPlacement.Screen>> available) {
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
      if (file != null && DesignFiles.acceptsElements(file)) lastElementDesignFile = file;
      if (selection.current() == null) tree.selectFile(file);
      syncInlineFinding();
    });
    editor.onElementAtCaret(this::followCaret);
    selection.onChange(this::showSelectedElement);
    selection.onChange(
        name -> tree.selectElement(name, name == null ? editor.currentFile() : selection.file()));
    view3d.onElementPick(name -> {
      if (preview.isPlanShowing()) return;
      siteSelectionToRestore = null;
      selection.select(name);
      if (name != null) revealSelectedElement(name);
    });
    view3d.onDeclarationPick(this::selectPreviewDeclaration);
    // Scene picks follow the same selection path as slice picks.
    if (localScene != null) localScene.bindSelection(selection, this::revealSelectedElement);
    selection.forExtension(lsp).listen(unused -> syncNeedsSolve());
  }

  private void followCaret(String name) {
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
  }

  private void showSelectedElement(String name) {
    shapeNavigation.elementSelected(name);
    if (siteSelectionToRestore != null
        && (!siteSelectionToRestore.element().equals(name)
            || !Path.of(siteSelectionToRestore.file()).equals(selection.file())))
      siteSelectionToRestore = null;
    if (memory != null) memory.changed();
    clearSolveOwners();
    shapes.clear();
    var file = selection.file();
    var extent =
        lsp.elements().stream()
            .filter(e -> e.name().equals(name) && (file == null || file.equals(Path.of(e.path()))))
            .map(LanguageServer.Element::box)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    view3d.selectElement(name, file, extent);
  }

  private void selectPreviewDeclaration(View3dPane.DeclarationPick declaration) {
    siteSelectionToRestore = null;
    editor.open(declaration.file(), declaration.line() + 1, 1);
    selection.select(declaration.name(), declaration.file());
    inspector.showElementTab();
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
  public boolean isTextEditLocked(Component focused) {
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
      case "scene.toggle-world" ->
          localScene != null && localScene.hasScene() && localScene.worldShown();
      case "scene.toggle-design" ->
          localScene != null && localScene.hasScene() && localScene.designShown();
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
    } catch (IOException failure) {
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
    } catch (IOException failure) {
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
    new BackgroundRead<>(BackgroundRead.readers(), Duration.ofSeconds(10), store::readSizes)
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
      inlineCard = null;
    }
    if (inlineCard != null && active != null && active.cardOpen())
      inlineCard.refreshMove(messages.finding(inlineFinding).action());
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

  private FindingCard showInline(Findings.Finding f) {
    var active = editor.selectedEditor();
    var d = f.diagnostic();
    if (active == null || !active.file().toString().equals(d.file())) return null;
    if (inlineEditor != null && inlineEditor != active) inlineEditor.hideCard();
    inlineFinding = f;
    inlineEditor = active;
    var card = new FindingCard(messages.finding(f), () -> run("finding.close"));
    inlineCard = card;
    card.bindFindingKeys(this::run);
    active.showCard(d.line(), card, false);
    card.scrollRectToVisible(new Rectangle(card.getSize()));
    return card;
  }

  private void openFinding(Findings.Finding f) {
    navigateFinding(
        DiagnosticLocation.fromFinding(f),
        f,
        f.diagnostic() == null ? FindingPresentation.SOURCE : FindingPresentation.INLINE);
  }

  private void goToFindingSource(Findings.Finding finding) {
    navigateFinding(DiagnosticLocation.fromFinding(finding), finding, FindingPresentation.SOURCE);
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

  void moveBlockAskForTest(DesignFileWorkflow.MoveAsk ask) {
    designFileWorkflow.moveAskForTest(ask);
  }

  void newDesignFileAskForTest(DesignFileWorkflow.CreateAsk ask) {
    designFileWorkflow.createAskForTest(ask);
  }

  void newDesignFileShowForTest(Consumer<DialogScaffold> display) {
    designFileWorkflow.creationDisplayForTest(display);
  }

  void askNewDesignFile(
      String suggested,
      Supplier<String> blocked,
      NewDesignFileDialog.Io io,
      Consumer<Path> created) {
    designFileWorkflow.askForName(suggested, blocked, io, created);
  }

  private void copySitePath(Path path) {
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(path.toString()), null);
      status.clearProblem("file.copy-relative-path");
      status("Relative path copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      status.problem(
          "file.copy-relative-path",
          "The clipboard is unavailable.",
          "status.retry",
          "Retry",
          () -> copySitePath(path));
    }
  }

  /// Whether an agent may be writing the site's files: from the checkpoint its turn reserves, which
  /// is taken before the Agent pane reports a running turn, until its files reach Review.
  boolean agentWriting() {
    return proposals != null && proposals.agentOwnsDisk() || agent != null && agent.turnRunning();
  }

  void renameDisplayForTest(Consumer<DialogScaffold> display) {
    elementRename.displayForTest(display);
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

  void noteNewElements() {
    elementDiscovery.checked(lsp).ifPresent(view3d::elementsChecked);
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
    commandForms.refreshFetchSummary();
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
      return solves.selectedAction();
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
        Viewport.Overlay overlay) {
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
    public LanguageServer openReviewEngine(LanguageContext context) {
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
      if (!disposed) shapeNavigation.revealFromReview(address);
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

  /// The active address reveal from Review, for tests.
  DesignAddress shownAddressForTest() {
    return shapeNavigation.reviewAddress();
  }

  /// The drawing tools, for tests.
  ToolPanel toolsForTest() {
    return tools;
  }

  // Null opens the real window; a test replaces it to see which page a command asks for.
  private Consumer<SettingsDialog.Page> settingsOpener;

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
  void configureSettings(Consumer<SettingsDialog.Page> opener) {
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
    return PlanSource.check(lsp) == PlanSource.Check.AVAILABLE
        ? next
        : next.stream().filter(id -> !id.equals(CommandFlow.PLAN)).toList();
  }

  private String applyWaitReason(String id) {
    if (!nextCommands().contains(id)) return null;
    var newest = commandFacts.newestPlan();
    // Until its files are read, Apply cannot tell whether a plan changes any cells.
    return planUse(newest).waitingForRead()
        ? PlanUse.READING_PLAN
        : planPane.applyReason(newest, null);
  }

  @Override
  public String toolbarWaitReason(String id) {
    if (site.isDemo() || engines.current().isEmpty()) return null;
    if (id.equals(CommandFlow.APPLY)) return applyWaitReason(id);
    if (!id.equals(CommandFlow.PLAN)) return null;
    var source = PlanSource.read(lsp);
    return source.toolbarWait(commandFlow(source.errors()));
  }

  private PlanUse planUse(String id) {
    return planPane.use(id, id != null && id.equals(selectedPlanId) && artifactReads.readingPlan());
  }

  private CommandFlow commandFlow(boolean designErrors) {
    var design =
        editor.hasUnsavedDesignFiles()
            ? CommandFlow.Design.EDITED
            : noAuthoredElements() ? CommandFlow.Design.EMPTY : CommandFlow.Design.SAVED;
    return new CommandFlow(commandFacts, usedInputs(), activity(designErrors), design);
  }

  private CommandFlow.Activity activity(boolean designErrors) {
    if (!siteFilesLoaded || editor.restoring() || editor.opening())
      return CommandFlow.Activity.OPENING;
    if (agent != null && agent.turnRunning()) return CommandFlow.Activity.AGENT_TURN;
    if (proposals != null && proposals.isOpen()) return CommandFlow.Activity.REVIEW;
    if (hasPendingSolve()) return CommandFlow.Activity.PENDING_SOLVE;
    return designErrors ? CommandFlow.Activity.DESIGN_ERRORS : CommandFlow.Activity.READY;
  }

  private List<String> nextCommands() {
    var next = commandFlow(PlanSource.hasErrors(lsp)).next();
    // A plan with nothing to write or clear has nothing for Render to draw.
    var newest = commandFacts.newestPlan();
    if (next.contains(CommandFlow.RENDER) && planUse(newest).omitRender())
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
    return !Objects.equals(lsp.fileVersions().get(path), lsp.elementVersions().get(path))
        || lsp.diagnostics().stream()
            .anyMatch(d -> d.file().equals(path) && SolveStanding.designError(d));
  }

  private boolean hasPendingSolve() {
    var count = lsp.pendingSolveCount();
    return count.isPresent()
        ? count.getAsInt() > 0
        : lsp.diagnostics().stream().map(SolveStanding::of).anyMatch(SolveStanding::direct);
  }

  private void showPlanSolveStep() {
    var names = solves.elementsBlockingPlan();
    String step = PlanEvents.solveNextStep(names);
    if (names.isEmpty()) status.message(step);
    else status.message(step, "solve.for-plan", "Solve", () -> solveForPlan(names));
  }

  private String planSolveStep() {
    return PlanEvents.solveNextStep(solves.elementsBlockingPlan());
  }

  private void solveForPlan(List<String> names) {
    var target = solves.planTarget(names);
    if (target == null) status.message("The listed elements no longer need a solve.");
    else startSolveTarget(target);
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
        new Jobs.Subject(
            selection.current(),
            member,
            row < 0 ? OptionalInt.empty() : OptionalInt.of(row),
            Optional.ofNullable(field));
    return extensions.levelReach(selectedComponent(), address);
  }

  private void clearSolveOwners() {
    solveOwnerRequest++;
    solveOwners = List.of();
    view3d.solvingElements(false, List.of());
  }

  private void syncSolveOwners(ElementInspector.MemberSelection selected) {
    clearSolveOwners();
    if (site.isDemo() || selected == null || !selected.members().solved().isEmpty()) {
      syncNeedsSolve();
      return;
    }
    view3d.solvingElements(true, List.of());
    syncNeedsSolve();
    var reply = selected.members();
    var declaration =
        RetainedDeclaration.find(lsp, reply.element().name(), Path.of(selected.target().path()));
    if (declaration == null) return;
    long request = solveOwnerRequest;
    String snapshot = reply.retained().snapshot();
    SolveOwners.find(site.root(), lsp, declaration.element(), snapshot)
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
            .withStop(extensions == null ? Optional.empty() : extensions.anyStop())
            .withReview(proposals != null && proposals.isOpen())
            .withDrawingTools(toolbar != null && toolbar.hasDrawingTools()));
  }

  private void syncNeedsSolve() {
    syncDesignState();
    if (toolbar == null) return;
    var solve = solves.refresh();
    var target = solve == null ? idleSolveTarget() : null;
    String blocked;
    if (target != null) blocked = null;
    else if (solve == null) blocked = idleSolveReason();
    else
      blocked =
          solve.state() == Contributions.SolveStanding.UNAVAILABLE && solve.solveAction().isEmpty()
              ? new DesignState(DesignState.site(lsp, false)).runReason().orElse(null)
              : null;
    toolbar.solveStatus(
        solve, blocked, solveWaitsForCheck(), target == null ? null : target.name());
    if (localScene != null) localScene.solveStatus(solve);
    view3d.cellRoleNames(
        extensions == null ? Map.of() : extensions.cellRoleNames(selectedComponent()));
  }

  private ElementSolveWorkflow createElementSolves() {
    return new ElementSolveWorkflow(
        lsp,
        selection,
        siteActions,
        () -> extensions == null ? null : extensions.solveStatus().orElse(null),
        this::agentWriting);
  }

  private ElementSolveWorkflow.Target idleSolveTarget() {
    if (extensions == null || !extensions.solvesAnyElement()) return null;
    return solves.rememberedTarget();
  }

  /// Solve with nothing selected selects its target, which shows it in the Inspector and the
  /// preview and leaves the caret where it is, then solves it once its module has read it.
  private void solveLastTarget() {
    var target = idleSolveTarget();
    if (target != null) startSolveTarget(target);
  }

  private void startSolveTarget(ElementSolveWorkflow.Target target) {
    if (agentWriting()) {
      status.message("Wait for the agent turn to finish.");
      return;
    }
    siteSelectionToRestore = null;
    if (preview.isPlanShowing()) clearInspectedPlan();
    solves.selectForSolve(target);
    inspector.showElementTab();
    syncNeedsSolve();
  }

  // A test reads what was copied here, where a headless run has no clipboard.
  private Consumer<String> clipboard =
      text ->
          Toolkit.getDefaultToolkit()
              .getSystemClipboard()
              .setContents(new StringSelection(text), null);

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
    } catch (HeadlessException | IllegalStateException unavailable) {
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
    if (idleSolveTarget() != null)
      return agentWriting() ? "Wait for the agent turn to finish." : null;
    var selected = selection.current();
    if (selected != null)
      return !solves.hasStanding()
          ? extensions == null ? "The engine is not ready." : extensions.missingSolveReason(true)
          : "Solve runs for the selected element, " + selected + ".";
    var reason = idleSolveReason();
    return reason != null ? reason : "No loaded extension solves this site.";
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
  void extensionNotices(List<? extends JComponent> notices) {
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
    if (accepted == null
        && lsp instanceof LanguageServerSession session
        && session.savedInputFailure().isPresent()) return NO_INPUTS;
    var chosen =
        accepted != null
            ? selectors(accepted)
            : lsp.chosenContext().map(WorkspaceView::selectors).orElse(NO_INPUTS);
    // A restarted engine first takes the files the last one had, and only then the fetch that
    // waited. Until it has answered for the fetch, the fetch still stands over what it accepted,
    // or the plan of the earlier snapshot would read as current for that moment.
    return startup == null ? chosen : startup.afterPendingFetch(chosen);
  }

  private static StudioPreferences.SiteContext selectors(LanguageContext context) {
    return new StudioPreferences.SiteContext(
        ServerStatus.selector(context.snapshot()), ServerStatus.selector(context.registry()));
  }

  /// Use the same date and source label in review as in the receipt list.
  String receiptDate(String receipt, Instant modified) {
    return ArtifactDate.label(artifactDates, receipt, modified);
  }

  String planConfirmation(String plan) {
    return planFreshness().reviewConfirmation(plan);
  }

  String planConfirmation(CommandTarget target) {
    var freshness = planFreshness();
    return matchesPlanVersion(freshness, target) ? freshness.reviewConfirmation(target.id()) : "";
  }

  /// Why the plan `plan` is out of date, as its row, summary and render say it, or an empty text.
  String planOutOfDateSentence(String plan) {
    var outOfDate = planOutOfDate(plan);
    return outOfDate == null ? "" : outOfDate.sentence();
  }

  /// An Apply choice can name an inspected generation while the catalog already describes a
  /// replacement. Only give advice when the comparison belongs to the chosen plan.
  String applyPlanNotice(CommandTarget target) {
    var freshness = planFreshness();
    if (!matchesPlanVersion(freshness, target)) return "";
    boolean dirty = editor.hasUnsavedDesignFiles();
    var issue = freshness.compare(target.id(), dirty);
    if (issue == null) return "";
    return joinPlanNotes(issue.sentence(), applyPlanNextStep(freshness, target.id(), dirty));
  }

  private boolean matchesPlanVersion(PlanFreshness freshness, CommandTarget target) {
    if (!target.site().equals(site.root().toAbsolutePath().normalize())) return false;
    var saved = freshness.plan(target.id());
    return saved != null
        && !target.changed(PlanProvenance.fromCatalog(saved).manifestFingerprint());
  }

  private String applyPlanNextStep(PlanFreshness freshness, String id, boolean dirty) {
    if (hasPendingSolve()) return planSolveStep();
    if (!dirty && freshness.facts().design(id) == PlanDesignMatch.CHECKING) return "";
    var current = freshness.currentPlan(dirty);
    if (current != null && !current.equals(id)) return "Review the current plan in Plans.";
    var blocked = unavailableReason(CommandFlow.PLAN);
    if (blocked == null) return "Create a plan for the current design.";
    return PlanSource.PLAN_NEEDS_ENGINE.equals(blocked) ? blocked : "";
  }

  /// The snapshot and block list the site uses, for an Apply review to hold and compare.
  CommandFlow.Inputs siteUses() {
    return usedInputs();
  }

  /// Says in the plan summary which snapshot the plan was made from, and that the site uses another
  /// snapshot or block list now when it does. It is said again whenever what the site uses changes,
  /// since a fetch moves the site on while the plan stays on show.
  private void showPlanSnapshot() {
    // Every change of what the site uses comes through here, and an Apply review made before it
    // says what was so then.
    if (commandForms.mutation() != null) commandForms.mutation().siteInputsMayHaveChanged();
    // What the site uses decides which plans are out of date, and the rows say so.
    planPane.records.refreshStatus();
    // Selecting another plan requests a read. The summary still belongs to the inspection on view.
    var recorded = displayedPlanProvenance;
    if (recorded == null
        || planPane.isReceiptShowing()
        || !recorded.id().equals(planPane.selectedPlanId())) return;
    var freshness = planFreshness();
    var summary = freshness.snapshotSummary(recorded, editor.hasUnsavedDesignFiles());
    planPane.stagingPlan(freshness.offersStaging(recorded) ? recorded.id() : null);
    if (hasPendingSolve()) {
      summary =
          new PlanFreshness.SnapshotSummary(joinPlanNotes(summary.text(), planSolveStep()), null);
    }
    var match = commandFacts.design(recorded.id());
    if ((match == PlanDesignMatch.CHANGED || match == PlanDesignMatch.UNCONFIRMED)
        && planApplicable(recorded.id())) {
      summary =
          new PlanFreshness.SnapshotSummary(
              joinPlanNotes(summary.text(), "Apply opens a review for this saved plan."),
              summary.action());
    }
    publishPlanSnapshot(summary);
  }

  private void publishPlanSnapshot(PlanFreshness.SnapshotSummary summary) {
    if (CommandFlow.PLAN.equals(summary.action())) {
      var blocked = unavailableReason(CommandFlow.PLAN);
      if (blocked != null) summary = summary.createBlocked(blocked);
    }
    var action = summary.action();
    if ("language.restart".equals(action) && unavailableReason(action) != null) action = null;
    planPane.snapshot(summary.text(), action);
  }

  private static String joinPlanNotes(String first, String next) {
    if (first.isBlank()) return next;
    return next.isBlank() ? first : first + " " + next;
  }

  /// The world snapshot and block list the site uses ([#usedSelectors]), as a plan names them. A
  /// plan made from an older snapshot is as out of date with the engine stopped as with it running,
  /// and Apply must not take the place of Create plan in the toolbar because the engine was
  /// stopped. A site nobody trusted uses none that Studio knows of.
  private CommandFlow.Inputs usedInputs() {
    var used = usedSelectors();
    return CommandFlow.Inputs.fromSelectors(used.snapshot(), used.registry());
  }

  AgentPanel agentPanelForTest() {
    return agent;
  }

  CommandFlow.Inputs usedInputsForTest() {
    return usedInputs();
  }

  PlanFreshness planFreshness() {
    return new PlanFreshness(commandFacts, siteArtifacts, confirmations.active(), usedInputs());
  }

  private PlanOutOfDate planOutOfDate(String id) {
    return planFreshness().compare(id, editor.hasUnsavedDesignFiles());
  }

  /// Whether Apply would open for the plan `id` now, by the rule of the Plan pane's Apply.
  private boolean planApplicable(String id) {
    return planApplyReason(id, applyCommandReason()) == null;
  }

  /// Why Apply can't open for `plan`: the Plan pane's rule, and before the pane has read the plan's
  /// files, what the site's list of plans says of its manifest. An unread plan whose manifest could
  /// not be read or records blocking findings was offered as one that could be applied.
  private String planApplyReason(String plan, String commandReason) {
    return planUse(plan).applyPreflight(planPane.applyReason(plan, commandReason), siteArtifacts);
  }

  /// Why Apply can't run at all, for any plan, or null.
  private String applyCommandReason() {
    return engines.current().isEmpty()
        ? "Choose an engine first."
        : unavailableReason("server.apply");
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
    var snapshot = LanguageContext.Change.select(file.digest());
    var registry = LanguageContext.Change.KEEP;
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
                var problem = SavedInputFailure.decode(failure);
                boolean chooseAnother = problem.input() != null;
                var chooseSnapshot =
                    SavedInputFailure.changeAction(LanguageServer.SavedInput.SNAPSHOT);
                snapshotSelectionProblem =
                    new WorkspaceEngine.Problem(
                        problem.description(),
                        null,
                        problem.details(),
                        chooseAnother ? chooseSnapshot : SavedInputFailure.RETRY_SELECTION,
                        chooseAnother
                            ? Actions.get(chooseSnapshot).name()
                            : problem.recoveryLabel());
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
    var freshness = planFreshness();
    var plan = freshness.plan(id);
    var rollback = plan == null ? null : PlanHistory.rollbackOf(siteArtifacts, id);
    var applied =
        plan == null
            ? PlanPane.ApplyReceipt.NOT_CHECKED
            : plan.applied()
                ? PlanPane.ApplyReceipt.RECORDED
                : rollback != null
                    ? PlanPane.ApplyReceipt.ROLLED_BACK
                    : PlanPane.ApplyReceipt.NOT_FOUND;
    String design = freshness.designNote(id, editor.hasUnsavedDesignFiles());
    return new PlanPane.Metadata(
        ArtifactDate.label(artifactDates, id, plan == null ? null : plan.modified()),
        applied,
        design,
        rollback == null
            ? ""
            : PlanList.rolledBack(
                rollback, artifactDates, planOutOfDate(id) == null && planApplicable(id)));
  }

  private void refreshSliceNotice() {
    if (!preview.isPlanShowing()) {
      view3d.showPlanState("", "", View3dPane.SliceNotice.DETAILS);
      return;
    }
    var displayed = preview.displayedPlan();
    var outOfDate = planOutOfDate(displayed);
    boolean changedPlan = outOfDate != null;
    var summary = preview.summary();
    var detail = preview.details();
    if (changedPlan) {
      // A missing or empty cell set is the first thing to explain. Keep freshness in the details.
      if (preview.planReason().isEmpty())
        summary = CommandDefaults.shortId(displayed) + " · " + outOfDate.brief();
      detail += "\n" + outOfDate.sentence();
    }
    boolean offerPlan = changedPlan && !site.isDemo() && primaryCommand("plan.again");
    view3d.showPlanState(
        summary,
        detail,
        offerPlan ? View3dPane.SliceNotice.PLAN_AGAIN : View3dPane.SliceNotice.DETAILS);
  }

  private void refreshPlanMetadata() {
    // Whether the summary's button would work follows what Create plan can do now.
    showPlanSnapshot();
    refreshSliceNotice();
    refreshRenderNotice();
    view3d.renders().savedPlanAvailable(!siteArtifacts.plans().isEmpty());
    planPane.records.showRecords(
        siteArtifacts,
        artifactDates,
        currentDesignPlan().id(),
        planPane.isReceiptShowing() ? selectedReceiptId : selectedPlanId);
    // An edit makes a plan out of date with no new plan or receipt for the list to show.
    planPane.records.refreshStatus();
    var shown = planPane.selectedPlanId();
    if (shown != null && !planPane.isReceiptShowing()) planPane.updateMetadata(planMetadata(shown));
    planPane.setActionAvailability(renderCommandReason(), applyCommandReason());
    var compared = activeComparison();
    if (compared != null) compared.refreshActions();
    receiptSummary.availability(
        unavailableReason("server.rollback"), unavailableReason("server.check"));
  }

  private void refreshRenderNotice() {
    var renders = view3d.renders();
    var id = renders.selectedPlanId();
    String changed = null;
    if (id != null && !site.isDemo()) {
      var outOfDate = planOutOfDate(id);
      changed = outOfDate == null ? null : outOfDate.sentence();
    }
    boolean needsSolve = changed != null && hasPendingSolve();
    var wait =
        changed == null ? null : needsSolve ? planSolveStep() : unavailableReason("plan.again");
    if (needsSolve) changed = joinPlanNotes(changed, wait);
    renders.planOutOfDate(changed, wait);
  }

  private void receiptCommand(String id, String action) {
    dispatch(action, null, id);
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
    rememberFinishedPlans();
    files.commandFinished(this::refreshArtifacts);
  }

  private void rememberFinishedPlans() {
    for (var entry : localCommandRuns.history(site.root(), "planGeneration"))
      if (!entry.running()) confirmations.finished(entry.id, entry.planConfirmation());
    savePlanConfirmation();
  }

  private void savePlanConfirmation() {
    var active = confirmations.active();
    if (memory != null && !Objects.equals(active, memory.state().planned()))
      memory.update(state -> state.withPlanned(active));
  }

  /// Runs on the EDT after the site's files changed on disk or a command finished. Open tabs follow
  /// the disk too, since the engine checks an open file's text rather than the file.
  ///
  /// @param paths what changed, or null when that is not known
  private void siteFilesChanged(List<Path> paths) {
    if (disposed) return;
    commandForms.artifactsChanged(paths);
    var form = commandForms.mutation();
    if (form != null) form.siteFilesMayHaveChanged(paths);
    editor.followDisk();
    refreshArtifacts();
  }

  /// Studio writers report directly because the site watcher can lag or be disabled.
  void reviewedSiteChanged(SiteDiskChange change) {
    if (disposed) return;
    var paths = change.paths();
    // A read in flight may have discovered a manifest the published catalog has not seen.
    if (invalidatePlanInputs(paths.isEmpty() ? null : paths) || artifactReads.scanning())
      refreshArtifacts();
    var form = commandForms.mutation();
    if (form == null) return;
    switch (change) {
      case SiteDiskChange.Written written ->
          form.siteFilesWritten(written.paths().stream().map(site.root()::resolve).toList());
      case SiteDiskChange.Recheck ignored -> form.siteFilesMayHaveChanged(List.of());
    }
  }

  private boolean invalidatePlanInputs(List<Path> paths) {
    if (disposed) return false;
    var affected = artifactReads.invalidateDesignInputs(paths);
    if (affected.isEmpty()) return false;
    var pending = commandFacts.checkingDesign(affected);
    if (pending != commandFacts) {
      commandFacts = pending;
      refreshCommandAvailability();
    }
    return true;
  }

  /// Stands in for opening Apply, which needs a window.
  void mutationFormForTest(MutationPanel form) {
    commandForms.mutationForTest(form);
  }

  void refreshArtifacts() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::refreshArtifacts);
      return;
    }
    if (disposed) return;
    if (extensions != null && lsp instanceof LanguageServerSession session) session.designChanged();
    artifactReads.refresh(
        confirmations.active(),
        memory == null ? SiteState.empty() : memory.state(),
        usedInputs().snapshot(),
        files.discovery(),
        state -> {
          publishArtifacts(state);
          stateChanged.run();
        },
        failure -> {
          commandFacts = commandFacts.withoutDesignEvidence();
          refreshCommandAvailability();
          showWorkspaceProblem(
              "refresh-artifacts",
              "Refresh saved site files",
              "Studio couldn’t update this site’s saved files and available commands.",
              failure,
              this::refreshArtifacts);
          stateChanged.run();
        });
  }

  private void publishArtifacts(SiteArtifactReads.Catalog state) {
    status.clearProblem("refresh-artifacts");
    commandFacts = state.facts();
    siteArtifacts = state.artifacts();
    siteFilesLoaded = true;
    var bounds = state.bounds().map(b -> new Span(b.min(), b.max())).orElse(null);
    tools.layer().siteBounds(bounds);
    view3d.siteBounds(bounds);
    inspector.setSiteBounds(bounds);
    updateToolbarSnapshot();
    followPlanResult(state.generation());
    artifactDates = state.dates();
    snapshotTicks = new PlanHistory.SnapshotTicks(state.ticks(), state.usedSnapshot());
    followUsedSnapshot();
    // The Inspector says what the site's snapshot can, which a new receipt changes.
    if (messages != null) messages.refresh();
    if (memory != null) {
      var keep = state.remember();
      if (!keep.equals(memory.state().dates())) memory.update(saved -> saved.withDates(keep));
    }
    refreshArtifactViews(state);
  }

  private void refreshArtifactViews(SiteArtifactReads.Catalog state) {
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
    var newest = defaultSavedPlan();
    // A plan read while it was being written reads as not valid. Its files have
    // changed since, so until it is read whole it is read again, and a read under way
    // may be of the files as they were.
    if (displayedPlanReplaced()) loadPlan(selectedPlanId, inspectingPlan, null);
    else if (newest != null
        && (!newest.equals(selectedPlanId) || !planPane.readWhole(newest))
        && !planPane.isReceiptShowing()
        && !inspectingPlan) showDefaultPlan(newest);
    refreshCommandAvailability();
    commandForms.refresh();
  }

  private String defaultSavedPlan() {
    var confirmed = confirmations.active();
    if (confirmed != null && !confirmed.alternatives().isEmpty()) {
      var active = planFreshness().currentPlan(editor.hasUnsavedDesignFiles());
      if (confirmed.planId().equals(active)) return active;
    }
    return siteArtifacts.plans().isEmpty() ? null : siteArtifacts.plans().getFirst().id();
  }

  private boolean displayedPlanReplaced() {
    var displayed = displayedPlanProvenance;
    if (displayed == null
        || planPane.isReceiptShowing()
        || artifactReads.readingPlan()
        || !displayed.id().equals(selectedPlanId)) return false;
    var current = planFreshness().plan(selectedPlanId);
    var version =
        current == null ? null : PlanProvenance.fromCatalog(current).manifestFingerprint();
    return !Objects.equals(displayed.manifestFingerprint(), version);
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
    artifactReads.clearDetails();
    selectedReceiptId = null;
    if (planPane.isReceiptShowing()) {
      planPane.clearPlan();
    }
    loadPlan(id, true, afterSelection);
  }

  private void loadPlan(String id, boolean focus, Runnable afterSelection) {
    status.clearProblem("read-plan");
    selectedPlanId = id;
    artifactReads.plan(
        id,
        display -> showPlanDisplay(id, focus, display, afterSelection),
        failure ->
            showWorkspaceProblem(
                "read-plan",
                "Open plan",
                "Studio couldn’t open plan " + CommandDefaults.shortId(id) + ".",
                failure,
                () -> loadPlan(id, focus, afterSelection)));
  }

  private void showPlanDisplay(
      String id, boolean focus, SiteArtifactReads.PlanDisplay display, Runnable afterSelection) {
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
    if (disposed || !id.equals(selectedPlanId) || planPane.isReceiptShowing()) return;
    planPane.showInspectionRecord(id, PlanBrowser.formatRecord(display.record()));
    displayedPlanProvenance = PlanProvenance.fromInspection(id, display.modified(), display.plan());
    showPlanSnapshot();
    refreshCommandAvailability();
    stateChanged.run();
  }

  private void renderPlan(String id) {
    run("plan.render", id);
  }

  /// Whether the run that made a plan said every cell of its elements was in place: a run of this
  /// session, or one whose word Studio kept with the plan's date.
  private boolean planInPlace(String id) {
    var date = artifactDates.get(id);
    if (date != null && date.inPlace()) return true;
    return planFindings(id).stream().anyMatch(EngineFinding::alreadyInPlace);
  }

  /// Whether the world still holds a plan whose cells were all in place in its world snapshot.
  private PlanHistory.World planWorld(String id) {
    return planFreshness().planWorld(id, snapshotTicks, configuredServer());
  }

  /// What became of the world after the site's own world snapshot was fetched, by the rule the Plan
  /// pane uses for a plan made from it, or null while its tick is still being read.
  private PlanHistory.World siteSnapshotWorld() {
    if (siteSnapshotWorldForTest != null) return siteSnapshotWorldForTest.get();
    return snapshotTicks.siteWorld(siteArtifacts, usedInputs(), configuredServer());
  }

  private String configuredServer() {
    return memory == null ? null : memory.state().server();
  }

  private String tickReading;

  /// Reads the tick of a world snapshot the engine has come to use, so the Inspector can tell
  /// whether a run came after it. Only that file is read: the site's other files have not changed.
  private void followUsedSnapshot() {
    if (site.isDemo()) return;
    var used = usedInputs().snapshot();
    if (used == null || used.equals(tickReading) || snapshotTicks.checked(used)) return;
    tickReading = used;
    var root = site.root();
    Thread.ofVirtual()
        .name("snapshot-tick")
        .start(() -> {
          var facts = SiteArtifacts.snapshotFacts(root, used);
          SwingUtilities.invokeLater(() -> {
            if (used.equals(tickReading)) tickReading = null;
            if (disposed) return;
            snapshotTicks = snapshotTicks.withRead(used, facts);
            messages.refresh();
            followUsedSnapshot();
          });
        });
  }

  private Supplier<PlanHistory.World> siteSnapshotWorldForTest;
  private BooleanSupplier canFetchForTest;

  /// Stands in for receipts and a world snapshot on disk, and for a server to fetch from.
  void siteSnapshotWorldForTest(Supplier<PlanHistory.World> world, BooleanSupplier fetch) {
    siteSnapshotWorldForTest = world;
    canFetchForTest = fetch;
    messages.refresh();
  }

  /// The findings of the run in this session that made a plan, newest first, or none.
  private List<EngineFinding> planFindings(String id) {
    var generation = planFreshness().plan(id);
    for (var entry : localCommandRuns.history(site.root(), "planGeneration").reversed()) {
      var observed = entry.planConfirmation();
      if (observed != null
          && observed.manifestFingerprint() != null
          && CommandFlowFacts.confirmation(generation, observed) == null) continue;
      var report = entry.report();
      if (report != null
          && report.observation() instanceof CommandReport.Plan plan
          && plan.result() instanceof PlanEvents.Finished finished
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
  private Predicate<String> confirmFollowReads =
      text -> Messages.confirm(this, "Check completed operation", text, "Read world");

  void confirmFollowReadsForTest(Predicate<String> confirm) {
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
    if (followThrough == null) {
      var reader =
          new OperationReadRunner(
              localCommandRuns,
              followedFetches::add,
              (snapshot, registry) -> {
                if (!disposed && startup != null) startup.fetched(snapshot, registry);
              });
      followThrough = new OperationFollowThrough(reader, this::operationChanged);
    }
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

  void openReceipt(String id) {
    artifactReads.clearDetails();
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
        ServerChoices.initial(site.root(), preferences, state.withServer(receipt.server()));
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
            .orElse(new SiteArtifacts.Receipt(id, "", "", "unavailable", "", Instant.EPOCH));
    if (focus) {
      receiptSummary.loading(metadata);
      planPane.showReceipt(receiptSummary);
      planPane.records.highlight(id);
      dock.showPane("plan");
    }
    artifactReads.receipt(
        id,
        result -> {
          receiptSummary.showReceipt(metadata, result);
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
        },
        failure ->
            showWorkspaceProblem(
                "read-receipt",
                "Open receipt",
                "Studio couldn’t open receipt " + CommandDefaults.shortId(id) + ".",
                failure,
                () -> {
                  if (!focus && id.equals(selectedReceiptId)) loadReceipt(id, false);
                  else openReceipt(id);
                }));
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
      if (selection != null) {
        var problem = SavedInputFailure.decode(selection);
        return new WorkspaceEngine.Problem(
            problem.savedHeadline(),
            null,
            problem.details(),
            problem.recoveryAction(SavedInputFailure.RETRY_SAVED),
            problem.recoveryLabel());
      }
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
    problems.details(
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
  public Viewport.ToolRegistration registerAuthoringTool(String componentId, Viewport.Tool tool) {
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
    artifactReads.clearDetails();
    marks.clearPlan();
    preview.showLanguage();
    selectedPlanId = null;
    inspectingPlan = false;
    planPane.clearPlan();
    view3d.renders().clearPlan();
    stateChanged.run();
  }

  void showInspectedPlan(String id, PlanInspection.Result result) {
    artifactReads.clearDetails();
    showInspectedPlan(id, result, null);
  }

  private void showInspectedPlan(String id, PlanInspection.Result result, Instant modified) {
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

  void configureMutationReview(CommandForms.ReviewOpener opener) {
    commandForms.reviewOpener(opener);
  }

  void configureLocalCommand(BiConsumer<CommandForm, CommandDefaults> opener) {
    commandForms.localOpener(opener);
  }

  void configurePlanPanel(Function<Path, PlanGenerationPanel> factory) {
    commandForms.planPanelForTest(factory);
  }

  CommandTarget commandTarget(CommandForm form, String id) {
    if (id == null) return null;
    var version = form.readsPlanTarget() ? planPane.version(id) : receiptSummary.version(id);
    return new CommandTarget(site.root(), id, version);
  }

  String inspectedPlanCommandReason(CommandForm form, String id, PlanInspection.Result result) {
    var reason = form == CommandForm.APPLY ? applyCommandReason() : null;
    return planPane.inspectedReason(form, id, result, reason);
  }

  /// Opens the diagnostic's file with the caret on the start of its range.
  void goTo(LanguageServer.Diagnostic diagnostic) {
    navigateFinding(DiagnosticLocation.from(diagnostic), null, FindingPresentation.SOURCE);
  }

  private enum FindingPresentation {
    SOURCE,
    INLINE
  }

  /// The editor guards its navigation order. Also remember where the builder was working, since
  /// changing the preview subject or docked pane can leave the editor's navigation unchanged.
  private record FindingOrigin(
      String element,
      Path file,
      Findings.Finding selectedFinding,
      EditorNavigation.Location source,
      long designRevision,
      Window window,
      DockHost.SourceJumpState dock) {}

  private FindingOrigin findingOrigin() {
    var window = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
    // A command palette or floating tool dialog may close before its source read completes.
    while (window != null && window.getOwner() != null) window = window.getOwner();
    return new FindingOrigin(
        selection.current(),
        selection.file(),
        findings.selectedFinding(),
        editor.currentLocation(),
        editor.designEditGeneration(),
        window,
        dock.sourceJumpState());
  }

  private void navigateFinding(
      Optional<DiagnosticLocation> location,
      Findings.Finding finding,
      FindingPresentation presentation) {
    if (disposed) return;
    var origin = findingOrigin();
    var diagnostic = finding == null ? null : finding.diagnostic();
    boolean live = diagnostic != null && lsp.diagnostics().contains(diagnostic);
    editor.openFindingLocation(
        location,
        () ->
            !disposed
                && origin.equals(findingOrigin())
                && (!live || lsp.diagnostics().contains(diagnostic)),
        result -> finishFindingNavigation(result, finding, presentation));
  }

  private void finishFindingNavigation(
      EditorPanel.DiagnosticNavigation result,
      Findings.Finding finding,
      FindingPresentation presentation) {
    switch (result) {
      case INVALID -> status.message("This finding has no usable location in a design file.");
      case UNAVAILABLE ->
          status.message(
              "Studio couldn’t go to the finding because its design file is unavailable.");
      case OPENED -> {
        status.message(null);
        if (finding != null) marks.sourceOpened(finding);
        dock.revealEditor();
        var window = actionWindow();
        if (window != null) window.validate();
        var card =
            presentation == FindingPresentation.INLINE
                    && lsp.diagnostics().contains(finding.diagnostic())
                ? showInline(finding)
                : null;
        var focus = card == null ? editor.revealDiagnosticCaret() : card;
        if (window != null && !window.isFocused()) {
          // A source link in a floating pane must return keyboard focus across windows.
          window.toFront();
          focus.requestFocus();
        } else FocusReturn.request(focus);
      }
    }
  }

  void jumpTo(LanguageServer.Diagnostic diagnostic) {
    for (var finding : findings.live()) {
      if (finding.diagnostic().equals(diagnostic)) {
        openFinding(finding);
        return;
      }
    }
    goTo(diagnostic);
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
  private void bindPreviewCommands() {
    previewCommands.bind(commands, site.isDemo(), this::arrangementChanged);
    previewCommands.bindTerrain(commands, localScene);
    previewCommands.bindLayers(commands, marks, annotations);
    drawingCommands.bindTools(commands, handles, () -> dock.focusPane("view3d"));
    drawingCommands.bindInspector(commands, inspector);
    commands.bind(
        "inspector.editWithKeys",
        () -> previewCommands.move(view3d::focusFirstGrip),
        () -> {
          var reason = previewGripUnavailable();
          return reason != null ? reason : view3d.selectedGripUnavailable();
        });
    commands.bind(
        "scene.retry-edit",
        view3d::retryEdit,
        () -> {
          var reason = shapeEditRefusal();
          return reason != null ? reason : view3d.editRetryUnavailable();
        });
    commands.bind(
        "scene.go-to-solving-element",
        this::goToSolvingElement,
        () -> solveOwners.isEmpty() ? "No solving element is known for the selection." : null);
    commands.bind(
        "scene.show-finding",
        () ->
            previewCommands.move(
                () -> marks.showFinding(findings.selectedFinding(), status::message)));
    shapeNavigation.bind(commands);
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
    if (view3d.sliceSelectionHiddenByOutlines()) return "Design outlines are hidden.";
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
    previewCommands.move(() -> {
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
    previewCommands.move(() -> {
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
    // New elements have their own framing command. Here the selected plan owns the camera.
    if (!planSelectedForPreview()) {
      var before = view3d.camera();
      previewCommands.move(view3d::showSelectionInView);
      noteObstruction(before);
      return;
    }
    Runnable showPlan =
        () -> {
          if (!previewShowing()) dock.revealPreview();
          previewCommands.move(() -> {
            if (!inPlanPreviewMode()) view3d.setMode(ViewMode.PLAN);
          });
        };
    if (preview.isPlan(selectedPlanId)) showPlan.run();
    else selectStoredPlan(selectedPlanId, showPlan);
  }

  private void showStopInView(Span span, Span setting) {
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
  public String paletteActionName(StudioAction action) {
    if (action.id().equals("view.show-selection"))
      return action.name() + (planSelectedForPreview() ? ": plan" : ": selection");
    return actionName(action);
  }

  @Override
  public String actionName(StudioAction action) {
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
            KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
      }
      default -> {}
    }
    return toolActionName(action);
  }

  private String toolActionName(StudioAction action) {
    if (tools != null && action.id().startsWith("tools.")) {
      var label = tools.drawingActionName(action.id());
      if (label != null) return label;
    }
    if (inspector != null && action.id().startsWith("inspector.")) {
      var label = inspector.formActionName(action.id());
      if (label != null) return label;
    }
    if (action.id().equals("inspector.pickLevel") && shapeDrawing != null) {
      var level = shapes.level(drawingCommands.activeLevel()).orElse(null);
      if (level != null) return MemberNames.pickLevel(level.name());
      var candidate = shapeDrawing.otherLevel();
      if (candidate != null) return MemberNames.pickLevel(candidate.label());
    }
    return action.name();
  }

  CompletableFuture<Optional<String>> undoDesignEdit() {
    return replayDesignEdit(false);
  }

  CompletableFuture<Optional<String>> redoDesignEdit() {
    return replayDesignEdit(true);
  }

  private CompletableFuture<Optional<String>> replayDesignEdit(boolean redo) {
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

  PlanComparisonBrowser activeComparison() {
    if (comparison == null || comparison.closed()) return null;
    var window = comparison.dialog();
    return window == null || window.isDisplayable() ? comparison : null;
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
    dispatch(id, selectedPlanId, selectedReceiptId);
  }

  private void run(String id, String plan) {
    dispatch(id, plan, null);
  }

  private void dispatch(String id, String plan, String receipt) {
    if (disposed) return;
    if (siteActions.has(id)) {
      var reason = siteActions.unavailableReason(id);
      if (reason == null) siteActions.run(id);
      else status.message(reason);
      return;
    }
    var reason = commands.dispatch(id, plan, receipt);
    if (reason != null) explainRefusal(id, reason);
  }

  private void explainRefusal(String id, String reason) {
    if (id.equals(ProposalController.ACCEPT)
        && proposals != null
        && proposals.deferSolveAcceptance(reason)) return;
    status.message(reason);
  }

  private void bindShell() {
    commands.delegate(
        id -> MenuBars.runWindowAction(id, this),
        id -> MenuBars.windowActionUnavailableReason(id, this),
        "window.close",
        "window.minimize",
        "window.zoom",
        "window.full-screen",
        "window.bring-all-to-front",
        "window.welcome",
        "window.next");
    commands.bind("app.palette", () -> CommandPalette.show(this, this));
    commands.bind("app.settings", () -> showSettings(null));
    commands.bind(
        "app.reopen-sites",
        this::toggleReopenSites,
        () ->
            preferences == null
                ? "Studio can't save preferences without its settings folder."
                : null);
    commands.bind("help.keymap", () -> HelpDialogs.showShortcuts(this, this));
    commands.bind("help.view-controls", () -> HelpDialogs.showViewControls(this, this));
    commands.bind("help.findings", () -> HelpDialogs.showFindingDocumentation(this));
    commands.bind("help.engine", () -> HelpDialogs.showEngineDocumentation(this));
    commands.bind("help.about", () -> HelpDialogs.showAbout(this));
    commands.bind(
        "window.reset-layout",
        () -> {
          if (paneResize != null) paneResize.finish(false);
          dock.resetLayout();
        });
    commands.bind(
        "window.resize-panes",
        () -> {
          if (paneResize == null || !paneResize.active()) {
            paneResize = PaneResize.start(dock.component(), this::status, () -> paneResize = null);
          }
        });
    commands.bind("app.quit", appQuit == null ? this::closeWindow : appQuit);
  }

  private void bindMessages() {
    commands.delegate(
        status::runAction,
        id -> status.hasAction(id) ? null : "There is no status message with this action.",
        "status.details",
        "status.retry",
        "status.dismiss");
    commands.delegate(
        messages::runPrimary,
        messages::unavailable,
        DesignMessages.MOVE_BLOCK,
        "finding.go-to-setting",
        "finding.go-to-source",
        "solve.show-in-view");
    commands.bind(
        "design.message-details",
        messages::toggleDetails,
        () -> messages.unavailable("design.message-details"));
    commands.bind("design.cancel-save", inspector::cancelSave, inspector::cancelSaveUnavailable);
    commands.bind(
        "finding.open-element",
        () -> jumpTo(inspector.firstFinding()),
        () -> inspector.firstFinding() == null ? "The selected element has no finding." : null);
    commands.bind(
        "finding.open-line",
        editor::openFindingAtAction,
        () -> {
          if (editor.isBusy()) return "Wait for the current file operation.";
          return editor.hasFindingAtAction() ? null : "There is no finding on this line.";
        });
    commands.bind("finding.close", () -> inlineEditor.closeCard(), this::inlineFindingReason);
    commands.bind(
        "finding.fix",
        () -> editor.applyFindingFix(inlineFinding.diagnostic()),
        this::findingFixReason);
  }

  private String inlineFindingReason() {
    return inlineEditor == null || inlineFinding == null || !inlineEditor.cardOpen()
        ? "No finding is open."
        : null;
  }

  private String findingFixReason() {
    var reason = inlineFindingReason();
    if (reason != null) return reason;
    if (inlineFinding.diagnostic().fixTitle().isBlank()) return "This finding has no fix.";
    return editor.isBusy() ? "Wait for the current file operation." : null;
  }

  private void bindSolve() {
    commands.bind("solve.last-element", this::solveLastTarget, this::lastSolveUnavailable);
    commands.bind("solve.out-of-date", this::solveOutOfDate, this::solveOutOfDateUnavailable);
    commands.bind(
        "solve.for-plan",
        () -> status.runAction("solve.for-plan"),
        () -> status.hasAction("solve.for-plan") ? null : "No plan is waiting for a solve.");
    commands.bind("solve.options", () -> toolbar.showSolveMenu(), this::solveOptionsReason);
    commands.bind(
        "solve.cancel",
        () -> {
          if (proposals.staleSolveRunning()) proposals.cancelStaleSolve();
          else if (extensions != null && extensions.solveWaitingForCheck())
            extensions.cancelSolveWait();
          else {
            solves.cancelPending();
            refreshExtensionAvailability();
          }
        },
        () ->
            proposals.staleSolveRunning() || solveWaitsForCheck()
                ? null
                : "No solve is running or waiting for the design check.");
  }

  private String solveOptionsReason() {
    if (toolbar == null) return "This workspace is still opening.";
    if (toolbar.hasSolveOptions()) return null;
    return extensions == null ? "The engine is not ready." : extensions.missingSolveReason(false);
  }

  private void bindFiles(EditorCommands text) {
    commands.bind(
        "file.cancel-refresh",
        () -> status.runAction("file.cancel-refresh"),
        () -> files.refreshing() ? null : "No site file refresh is running.");
    commands.bind("file.open-plan", this::choosePlan);
    commands.bind(
        "file.start-from-server",
        () -> StartFromServer.show(this, preferences, openSite),
        () ->
            preferences == null
                ? "Studio settings are unavailable, so you can’t start a site from a server."
                : null);
    commands.bind("file.open-site", this::chooseSite);
    commands.bind("file.choose-recent-site", this::showRecentSites);
    commands.unavailable(
        "Choose a recent site from the welcome screen.",
        "file.open-recent-site",
        "file.locate-recent-site",
        "file.retry-recent-site");
    commands.unavailable(
        "Manage missing sites from the welcome screen.",
        "file.toggle-missing-sites",
        "file.remove-missing-site",
        "file.remove-missing-sites");
    commands.bind("file.refresh-site", this::refreshSiteFiles);
    commands.bind(
        NewDesignFileDialog.ACTION,
        designFileWorkflow::create,
        designFileWorkflow::creationUnavailableReason);
    commands.bind(
        "file.add-example-design",
        designFileWorkflow::addExample,
        designFileWorkflow::creationUnavailableReason);
    commands.delegate(
        tree::run, id -> tree.unavailableReason(), "file.open-design", "file.copy-relative-path");
    commands.bind("file.save", this::saveFocusedFile, () -> saveReason(text));
  }

  private void choosePlan() {
    if (standalonePlanDialog != null && standalonePlanDialog.isDisplayable()) {
      standalonePlanDialog.toFront();
      return;
    }
    standalonePlanDialog = PlanBrowser.chooseDirectory(this);
    if (standalonePlanDialog != null) ArtifactBrowser.attachActions(standalonePlanDialog, this);
  }

  private void showRecentSites() {
    var recent =
        preferences == null
            ? List.of(site.root())
            : preferences.recentSites().stream().map(StudioPreferences.RecentSite::path).toList();
    toolbar.showSites(recent, site.root(), openSite);
  }

  private void saveFocusedFile() {
    var kit = focusedKit();
    if (kit != null) kitPanes.save(kit);
    else documents.saveCurrent();
  }

  private String saveReason(EditorCommands text) {
    var kit = focusedKit();
    if (kit == null) return text.fileReason();
    if (kit.saving()) return "Wait for the kit to finish saving.";
    return kit.changed() ? null : "The kit has no unsaved changes.";
  }

  private void bindEditing() {
    commands.bind("edit.undo-workspace-edit", this::undoDesignEdit, () -> historyReason(false));
    commands.bind("edit.redo-workspace-edit", this::redoDesignEdit, () -> historyReason(true));
    commands.bind(
        ElementRenameWorkflow.ACTION,
        () ->
            elementRename.open(
                this, () -> elementNavigationReason() == null, this::showElementNavigator),
        elementRename::unavailableReason);
    commands.bind(
        "edit.check-format",
        this::checkFormatting,
        () ->
            site.isDemo()
                ? "Formatting checks require a local site. Recorded demo files are not checked."
                : null);
    commands.bind(
        "edit.format",
        this::rewriteFormatting,
        () -> {
          if (site.isDemo())
            return "Formatting requires a local site. Recorded demo files are not rewritten.";
          return operations.formatLocked()
              ? "Wait for formatting and reloading design files to finish."
              : null;
        });
  }

  private String historyReason(boolean redo) {
    return annotations.saving()
        ? "Wait for the annotation to be saved."
        : editor.designHistoryReason(redo);
  }

  private void checkFormatting() {
    if (formatCheckDialog != null && formatCheckDialog.isDisplayable()) {
      formatCheckDialog.toFront();
      return;
    }
    formatCheckDialog = FormatCheckPanel.show(this, site.root(), localCommandRuns, engines);
    LocalCommandPanel.attachActions(formatCheckDialog, this);
  }

  private void rewriteFormatting() {
    if (formatRewriteDialog != null && formatRewriteDialog.isDisplayable()) {
      formatRewriteDialog.toFront();
      return;
    }
    formatRewriteDialog =
        FormatRewritePanel.show(this, site.root(), localCommandRuns, formatSession, engines);
    LocalCommandPanel.attachActions(formatRewriteDialog, this);
  }

  private void bindNavigation() {
    commands.bind(
        "go.select-element-in-preview",
        this::showCaretElement,
        () -> editor.editorElementAtAction().isPresent() ? null : "Place the caret in an element.");
    commands.bind(
        "go.newest-plan",
        () -> {
          var preferred = newestPlanId();
          selectStoredPlan(preferred == null ? siteArtifacts.plans().getFirst().id() : preferred);
        },
        () -> siteArtifacts.plans().isEmpty() ? "No saved plans in this site." : null);
    commands.bind(
        "go.newest-receipt",
        () -> openReceipt(siteArtifacts.receipts().getFirst().id()),
        () -> siteArtifacts.receipts().isEmpty() ? "No saved receipts in this site." : null);
    commands.bind(
        "go.next-finding",
        () -> findings.navigate(1, inlineFinding),
        this::findingNavigationReason);
    commands.bind(
        "go.prev-finding",
        () -> findings.navigate(-1, inlineFinding),
        this::findingNavigationReason);
    commands.bind("go.file", () -> filePicker().show(this));
    commands.bind("go.element", this::showElementNavigator, this::elementNavigationReason);
    commands.bind(
        "go.line", this::goToLine, () -> editor.canGoToLine() ? null : "Open a file first.");
  }

  private String findingNavigationReason() {
    if (editor.isBusy()) return "Wait for the current file operation.";
    if (findings.canNavigateFinding()) return null;
    return findings.filterText().isEmpty()
        ? "No visible findings to navigate."
        : "No findings match the filter " + findings.filterText() + ".";
  }

  private String elementNavigationReason() {
    if (site.isDemo()) return null;
    return lsp instanceof LanguageServerSession session
            && session.connected()
            && lsp.state() != LanguageServer.State.STOPPED
        ? null
        : "Start the engine to find elements.";
  }

  private void showCaretElement() {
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
  }

  private void showElementNavigator() {
    if (elementDialog != null && elementDialog.isDisplayable()) {
      elementDialog.toFront();
      return;
    }
    elementDialog =
        ElementNavigator.open(
            this,
            lsp.elements(),
            element -> {
              if (!disposed) selectTreeElement(element);
            },
            this);
  }

  private void bindPanes() {
    commands.bind("view.theme-dark", () -> changeTheme.accept(Theme.DARK));
    commands.bind("view.theme-light", () -> changeTheme.accept(Theme.LIGHT));
    commands.bind("view.theme-hc", () -> changeTheme.accept(Theme.HIGH_CONTRAST));
    commands.bind("view.soft-wrap-source", this::toggleSourceSoftWrap);
    commands.bind("view.site", () -> dock.togglePane("site"));
    commands.bind("view.plan", () -> dock.togglePane("plan"));
    commands.bind("view.inspector", () -> dock.togglePane("inspector"));
    commands.bind("view.annotations", () -> dock.togglePane("annotations"));
    commands.bind("view.3d", () -> dock.togglePane("view3d"));
    commands.bind("view.editor", () -> dock.focusPane("editor"));
    commands.bind("view.findings", () -> findings.show(status));
    commands.bind(
        "view.runs",
        () -> {
          // Focus through the host so a pending focus restore cannot take focus back from the list.
          dock.focusPane("run");
          SwingUtilities.invokeLater(runPane::focusList);
        });
    commands.bind(
        "view.tasks",
        tasks::show,
        () -> tasks.available() ? null : "No background tasks are running.");
    commands.bind(
        "view.material",
        this::showMaterial,
        () ->
            planPane.selectedPlanId() != null && !planPane.isReceiptShowing()
                ? null
                : "Select a plan in the Plan tab to view its material counts.");
    commands.bind("view.pin-inspector", () -> pinInspector(!inspectorPinned()));
    commands.bind(
        "view.agent",
        () -> {
          boolean closing = "agent".equals(dock.focusedPane());
          dock.togglePane("agent");
          if (!closing && agent.needsPermission()) agent.focusPermission();
        });
    commands.bind(
        "view.review",
        () -> {
          if ("review".equals(dock.focusedPane())) dock.togglePane("review");
          else proposals.focusReviewTab();
        });
    commands.bind("view.copy-position", this::copyPosition, view3d::copyPositionUnavailable);
    commands.bind(
        "view.show-selection", this::showSelectionInPreview, this::showSelectionUnavailable);
    commands.bind(
        "view.reveal-selection",
        this::revealSelection,
        () ->
            obstruction == null
                ? "Nothing hides the selection. Show in view says when something does."
                : null);
    commands.bind(
        "view.restore-reveal",
        this::restoreReveal,
        () -> revealed == null ? "Nothing was revealed to put back." : null);
  }

  private void bindEngine() {
    var connection =
        new EngineCommands(lsp, startup, engines, site.isDemo(), this::engineSettingsPanel);
    connection.bind(commands, this::restartEngine);
    commands.bind(
        "language.choose-engine",
        () -> showSettings(SettingsDialog.Page.ENGINE),
        connection::demoReason);
    commands.bind(
        "language.problem-details", this::showEngineProblemDetails, this::languageProblemReason);
    commands.bind(
        "language.retry-selection",
        () -> {
          var panel = engineSettingsPanel();
          if (panel != null && panel.canRetrySelection()) panel.retrySelection();
          else if (rejectedSnapshot != null) chooseSnapshot(rejectedSnapshot);
        },
        () -> retrySelectionReason("language.retry-selection"));
    commands.bind("engine.settings", () -> showSettings(SettingsDialog.Page.ENGINE));
    commands.bind("engine.connection", () -> openEngineSettings(null), connection::demoReason);
    commands.bind("engine.details", this::showEngineDetails);
    commands.bind(
        "engine.change-snapshot",
        () -> openEngineSettings(LanguageConnectionPanel.Input.WORLD_SNAPSHOT),
        connection::inputReason);
    commands.bind(
        "engine.change-block-list",
        () -> openEngineSettings(LanguageConnectionPanel.Input.BLOCK_LIST),
        connection::inputReason);
    commands.bind(
        "engine.output",
        this::showEngineOutput,
        () -> !site.isDemo() && lsp.exit().isPresent() ? null : "No engine output is available.");
    commands.bind(
        "engine.keep-waiting",
        () -> {
          banners.keepWaiting();
          editor.refresh(false);
        },
        () -> lsp.startingSlowly() ? null : "The engine is not taking longer than usual to start.");
  }

  private void showEngineDetails() {
    var state = engineState();
    serverStatus.show(
        state == ServerStatus.State.READY ? engineInputs() : null,
        state == ServerStatus.State.CHECKING ? ServerStatus.checkingFile(lsp) : null,
        lsp.exit().orElse(null),
        site.name(),
        engines.searching());
  }

  private String retrySelectionReason(String id) {

    var panel = engineSettingsPanel();
    return (panel != null && panel.canRetrySelection()
            || snapshotSelectionProblem != null
                && !snapshotSelectionPending
                && id.equals(snapshotSelectionProblem.actionId())
                && EngineReadiness.accepts(lsp.state()))
        ? null
        : "No saved-file selection is ready to retry.";
  }

  private String languageProblemReason() {

    var problem = engineProblem();
    return problem != null && problem.details() != null ? null : "No engine problem has details.";
  }

  private void bindSite() {
    commands.bind(
        "extensions.disable",
        this::disableExtension,
        () ->
            extensions == null || extensions.session().loadedModules().isEmpty()
                ? "No loaded Studio extensions in this site."
                : null);
    commands.bind(
        "extensions.manage",
        this::manageExtensions,
        () ->
            extensions == null
                ? "Open a local site with Studio settings available to change extension permissions."
                : null);
    bindDemoState("demo.ready", LanguageServer.State.READY);
    bindDemoState("demo.paused", LanguageServer.State.PAUSED);
    bindDemoState("demo.reloading", LanguageServer.State.RELOADING);
    bindDemoState("demo.stopped", LanguageServer.State.STOPPED);
    commands.bind(
        "site.snapshots",
        this::showSnapshots,
        () ->
            commandFacts.snapshots().isEmpty() && acceptedSnapshotSelector() == null
                ? "Fetch a world snapshot first."
                : null);
    commands.bind(
        "site.snapshot-details",
        this::showSnapshotDetails,
        () -> acceptedSnapshotSelector() == null ? "No world snapshot selected." : null);
  }

  private void bindDemoState(String id, LanguageServer.State state) {
    commands.bind(
        id,
        () -> serverState(state),
        () -> site.isDemo() ? null : "Recorded engine states are available only in the demo.");
  }

  private void showSnapshots() {
    var selector = acceptedSnapshotSelector();
    toolbar.showSnapshots(
        StoredInputs.choices(
            commandFacts.snapshots(),
            SiteArtifacts.digest(selector),
            startup == null ? null : startup.rememberedSnapshot()),
        selector,
        this::chooseSnapshot);
  }

  private void showSnapshotDetails() {
    var selector = acceptedSnapshotSelector();
    if (selector == null) return;
    var file = toolbarSnapshot(selector);
    boolean canChange = file == null && unavailableReason("engine.change-snapshot") == null;
    problems.details(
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

  private void bindPlans() {
    commands.bindPlan(
        "plan.compare",
        this::comparePlans,
        () -> siteArtifacts.plans().size() >= 2 ? null : "Needs two plans in this site.");
    commands.bind(
        "plan.retry-read",
        () -> selectStoredPlan(selectedPlanId),
        () ->
            !artifactReads.readingPlan() && planPane.retryReadAvailable()
                ? null
                : "There is no plan to read again.");
    commands.bind(
        "plan.cancel-materials",
        () -> planPane.material().cancel(),
        () ->
            !planPane.isReceiptShowing() && planPane.material().canCancel()
                ? null
                : "No material count is running.");
    commands.bind(
        "plan.retry-materials",
        () -> planPane.material().retry(),
        () ->
            !planPane.isReceiptShowing() && planPane.material().canRetry()
                ? null
                : "There is no material count to retry.");
    commands.bind(
        "plan.retry-renders",
        planPane::refreshRenders,
        () ->
            !planPane.isReceiptShowing() && planPane.renders().canRetrySavedRenders()
                ? null
                : "There are no saved renders to retry.");
    commands.bind(
        "plan.stop-render",
        () -> planPane.renders().stopRender(),
        () ->
            !planPane.isReceiptShowing() && planPane.renders().canStopRender()
                ? null
                : "No render can be stopped for the selected plan.");
    commands.bind(
        "plan.again",
        () -> {
          if (hasPendingSolve()) showPlanSolveStep();
          else commandForms.open(CommandForm.PLAN, null);
        },
        this::createPlanReason);
    commands.bind(CommandFlow.STAGING, commandForms::openStaging, this::stagingReason);
    commands.bind("plan.repeat", this::repeatPlan, () -> unavailableReason("plan.again"));
    commands.bindPlan(
        "plan.render",
        plan -> commandForms.open(CommandForm.RENDER, plan),
        () ->
            site.isDemo()
                ? "Studio shows saved renders in the demo. Open a local site to create new renders."
                : null);
    commands.bindPlan(
        "plan.note",
        plan -> commandForms.open(CommandForm.NOTE, plan),
        () -> site.isDemo() ? "Adding a receipt note requires a local site." : null);
  }

  private void comparePlans(String plan) {
    var active = activeComparison();
    if (active != null) {
      if (active.dialog() != null) active.dialog().toFront();
      return;
    }
    comparison =
        site.isDemo() ? new PlanComparisonBrowser(null) : PlanComparisonBrowser.local(site.root());
    comparison.attachActions(this);
    var plans = siteArtifacts.plans().stream().map(SiteArtifacts.Plan::id).toList();
    int at = plan == null ? -1 : plans.indexOf(plan);
    if (at >= 0) comparison.seed(at + 1 < plans.size() ? plans.get(at + 1) : null, plan);
    comparison.route(this::openComparedPlan, this::comparedPlanReason);
    if (!java.awt.GraphicsEnvironment.isHeadless()) comparison.showWindow(this);
  }

  private String renderCommandReason() {
    return engines.current().isEmpty()
        ? "Choose an engine first."
        : unavailableReason("plan.render");
  }

  private String comparedPlanReason(CommandForm form, PlanComparisonBrowser.PlanRead plan) {
    var reason = form == CommandForm.APPLY ? applyCommandReason() : renderCommandReason();
    return planPane.inspectedReason(form, plan.id(), plan.result(), reason);
  }

  private void openComparedPlan(CommandForm form, PlanComparisonBrowser.PlanRead plan) {
    var target = new CommandTarget(site.root(), plan.id(), plan.result().version());
    if (form == CommandForm.APPLY) commandForms.reviewTarget(MutationReview.Mode.APPLY, target);
    else commandForms.openTarget(form, target);
  }

  private String createPlanReason() {
    var preparation = planPreparationReason();
    if (preparation != null) return preparation;
    return hasPendingSolve()
        ? null
        : planFreshness()
            .createRefusal(editor.hasUnsavedDesignFiles(), startup == null || startup.trusted());
  }

  private String planPreparationReason() {
    if (site.isDemo()) return "Creating a plan requires a local site.";
    var source = PlanSource.read(lsp).createRefusal();
    if (source != null) return source;
    if (agent != null && agent.turnRunning()) return "Wait for the agent turn to finish.";
    if (proposals != null && proposals.isOpen())
      return "Finish the open review before creating a plan.";
    return null;
  }

  private String stagingReason() {
    var preparation = planPreparationReason();
    if (preparation != null) return preparation;
    if (hasPendingSolve()) return planSolveStep();
    if (editor.hasUnsavedDesignFiles()) return "Save the design before changing the stage limit.";
    if (noAuthoredElements()) return "Add a design file before changing the stage limit.";
    return planFreshness().stagingPlan() != null
        ? null
        : "Create a plan for the saved design and the chosen world data first.";
  }

  private void bindRuns() {
    commands.bind(
        "receipt.retry-read",
        () -> loadReceipt(selectedReceiptId, true),
        () ->
            planPane.isReceiptShowing() && receiptSummary.retryAvailable()
                ? null
                : "There is no receipt to read again.");
    commands.bind(
        "run.cancel",
        runLog::cancelSelected,
        () -> runLog.cancellable() ? null : "No command is running.");
    commands.bind(
        "run.clear-finished",
        runLog::clearFinished,
        () -> runLog.hasFinished() ? null : "No finished runs to clear.");
    commands.bind(
        "operation.verify",
        this::verifyOperation,
        () ->
            site.isDemo()
                ? "Open a local site to check a completed operation."
                : followThrough().unavailableReason());
  }

  private void bindServerCommands() {
    commands.bindPlan(
        "server.apply",
        plan -> commandForms.review(MutationReview.Mode.APPLY, plan),
        () -> worldChangeReason(MutationReview.Mode.APPLY),
        this::planApplyReason);
    commands.bindReceipt(
        "server.rollback",
        receipt -> commandForms.review(MutationReview.Mode.ROLLBACK, receipt),
        () -> worldChangeReason(MutationReview.Mode.ROLLBACK));
    commands.bindPlan(
        "server.apply-dry-run",
        plan -> commandForms.open(CommandForm.DRY_RUN, plan),
        () -> site.isDemo() ? "Apply dry run requires a local site." : null);
    commands.bind(
        "server.fetch-world",
        () -> commandForms.open(CommandForm.FETCH, null),
        () -> site.isDemo() ? "Fetching a world requires a local site." : null);
    commands.bind(
        "server.recovery",
        this::openRecovery,
        () -> site.isDemo() ? "Open a local site to inspect an interrupted world command." : null);
    commands.bindReceipt(
        "server.check",
        receipt -> commandForms.open(CommandForm.CHECK, receipt),
        () -> site.isDemo() ? "Checking a receipt requires a site folder." : null);
    commands.bind("server.servers", this::openServers);
    bindServerEditor("servers.add-server", ServerEditPanel.Mode.ADD_SERVER);
    bindServerEditor("servers.edit-server", ServerEditPanel.Mode.EDIT_SERVER);
    bindServerEditor("servers.add-site", ServerEditPanel.Mode.ADD_SITE);
  }

  private void bindServerEditor(String id, ServerEditPanel.Mode mode) {
    commands.bind(
        id,
        () -> {
          openServers();
          ServerConfigurationPanel.of(serversDialog).edit(mode);
        },
        () -> site.isDemo() ? "Changing servers.json requires a local site." : null);
  }

  private void openServers() {
    if (serversDialog != null && serversDialog.isDisplayable()) serversDialog.toFront();
    else
      serversDialog =
          ServerConfigurationPanel.show(this, preferences, site.root(), this::useServer);
  }

  private void openRecovery() {
    if (recoveryDialog != null && recoveryDialog.isDisplayable()) recoveryDialog.toFront();
    else recoveryDialog = RecoveryPanel.show(this, site.root(), mutationRuns);
  }

  private String worldChangeReason(MutationReview.Mode mode) {
    if (site.isDemo()) return "Reviewing a world change requires a local site.";
    if (engines.current().isPresent()) return null;
    if (engines.searching()) return "Studio is still looking for the engine.";
    return mode == MutationReview.Mode.ROLLBACK
        ? "Choose an engine before rolling back changes."
        : "Choose an engine before applying changes.";
  }

  void commandResultAction(LocalCommandRuns.Entry entry) {
    if (!entry.renderFindings().isEmpty()) {
      findings.showEarlier(entry, status);
    } else if (entry.report() != null
        && entry.report().observation() instanceof CommandReport.Plan refusedPlan
        && refusedPlan.result() instanceof PlanEvents.Refused refused
        && refused.needsSolve()) {
      solveForPlan(refused.solveElements());
    } else if (entry.report() != null
        && entry.report().observation() instanceof CommandReport.Plan plan
        && plan.result() instanceof PlanEvents.Finished finished) {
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
      // The result must outlive the render form, which closes on completion.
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

  void openMatchingPlan(SiteState.Planned confirmation, SiteArtifactReads.PlanDisplay display) {
    if (disposed) return;
    var previous = confirmations.active();
    if (!confirmations.choose(confirmation)) return;
    var id = display.plan().manifest().planId();
    if (previous != confirmations.active()) {
      var saved = planFreshness().plan(id);
      savePlanConfirmation();
      commandFacts =
          commandFacts.preferring(
              saved, CommandFlowFacts.lastMadeFrom(saved, confirmations.active()));
      // A catalog already reading the previous active choice must not replace this decision.
      if (artifactReads.scanning()) refreshArtifacts();
    }
    artifactReads.clearDetails();
    selectedReceiptId = null;
    if (planPane.isReceiptShowing()) planPane.clearPlan();
    showPlanDisplay(id, true, display, null);
    planResult(id, "Opened the saved plan with these inputs.");
  }

  void observeStageOrigin(CommandForm.Selection selection) {
    var freshness = planFreshness();
    var target = selection.target();
    if (!target.id().equals(freshness.stagingPlan())) return;
    confirmations.learnOrigin(freshness.exactConfirmation(target), selection.plan());
    savePlanConfirmation();
  }

  /// Keeps a result that names `plan` in the status bar until the builder dismisses it, another
  /// message replaces it, or the plan is deleted or replaced.
  private void planResult(String plan, String text) {
    planResult = new PlanResult(plan, artifactReads.generation(), null, null);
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
            .collect(Collectors.toUnmodifiableSet());
    boolean holds =
        plan.isPresent()
            && (kept.plans() == null
                || (Objects.equals(plan.get().modified(), kept.modified())
                    && kept.plans().containsAll(plans)));
    if (!holds) {
      planResult = null;
      status.clearResult(kept.key());
    } else if (kept.plans() == null)
      planResult = new PlanResult(kept.plan(), kept.after(), plan.get().modified(), plans);
  }

  /// The plan a render's command names, or null for a command of another form.
  private static String renderedPlan(List<Invocation> renders) {
    var first = renders.getFirst().arguments();
    return first.size() == 9 ? first.get(2) : null;
  }

  /// What the status bar says once a render has finished and its form has closed: what was drawn,
  /// and where to see it.
  static String renderFinished(List<Invocation> renders) {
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
        request.trouble() == ServerChoices.Trouble.UNREADABLE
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

  void planUnavailable(CommandDefaults defaults) {
    status.clearProblem("plan-unavailable");
    String text = CommandForm.PLAN_MISSING;
    // Use the fresh list rather than the older Plan pane list that led here.
    if (defaults.plans().ids().isEmpty()) status.message(text);
    else
      status.problem(
          "plan-unavailable",
          text,
          "status.retry",
          "Select most recently modified plan",
          () -> {
            status.clearProblem("plan-unavailable");
            selectStoredPlan(defaults.plans().ids().getFirst());
          });
  }

  @Override
  public String unavailableReason(String id) {
    if (disposed) return "This site is closed.";
    return siteActions.has(id) ? siteActions.unavailableReason(id) : commands.unavailableReason(id);
  }

  public FormatSession formatSession() {
    return formatSession;
  }

  public boolean loading() {
    return editor.isBusy()
        || annotations.loading()
        || tools.loading()
        || artifactReads.scanning()
        || artifactReads.readingPlan();
  }

  public void onStateChanged(Runnable listener) {
    stateChanged = listener;
  }

  public void requestClose(Runnable close) {
    requestClose(close, () -> {});
  }

  public void requestClose(Runnable close, Runnable cancelled) {
    closing.request(() -> decideClose("Close site"), close, cancelled);
  }

  private int decideClose(String title) {
    if (closeDecision != null) return closeDecision.getAsInt();
    return dialogs.askUnsaved(
        title,
        DocumentDialogs.closeQuestion(site.root(), editor.dirtyFiles(), closing.unsavedKit()),
        "Save all");
  }

  private ClosePolicy closePolicy() {
    return new ClosePolicy(
        operations.formatLocked(),
        mutationRuns.active(site.root()),
        proposals.solveAcceptanceDeferred(),
        editor.isBusy() || editor.writes().pending() || proposals.changingFiles(),
        kitPanes != null && kitPanes.saving());
  }

  static String closeQuestion(Path root, List<Path> dirty, boolean kits) {
    return DocumentDialogs.closeQuestion(root, dirty, kits);
  }

  private void showWorldCloseBlock() {
    boolean running =
        mutationRuns.history(site.root()).stream().anyMatch(MutationRuns.Run::running);
    String text =
        running
            ? "A world command is still running, so this site can’t close yet."
            : "Studio can’t close this site until it can confirm the world command has stopped.";
    var dialog = commandForms.busyReview();
    if (running && dialog != null) {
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

  int askUnsavedKit(String message) {
    return dialogs.askUnsavedKit(message);
  }

  static DialogScaffold unsavedKitChoice(String message, IntConsumer choose) {
    return DocumentDialogs.unsavedKitChoice(message, choose);
  }

  static DialogScaffold unsavedChoice(String message, String saveLabel, IntConsumer choose) {
    return DocumentDialogs.unsavedChoice(message, saveLabel, choose);
  }

  void closeDecisionForTest(IntSupplier decision) {
    closeDecision = decision;
  }

  void saveFailureReporterForTest(Consumer<EditorPanel.SaveOutcome> reporter) {
    documents.saveFailureReporterForTest(reporter);
  }

  void reloadFailureReporterForTest(Consumer<EditorPanel.SaveOutcome> reporter) {
    documents.reloadFailureReporterForTest(reporter);
  }

  public void prepareQuit(Consumer<QuitCoordinator.PreparedClose> done, Runnable commit) {
    closing.prepareQuit(() -> decideClose("Quit Assembly Studio"), done, commit);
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
    new BackgroundRead<>(BackgroundRead.readers(), Duration.ofSeconds(10), store::readInspectorPin)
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

  /// Save first. If the design changed during the save, let the builder check the inputs.
  private void repeatPlan() {
    if (commandForms.showOpenPlan()) return;
    var settings = commandForms.previousPlan();
    if (settings == null) {
      run("plan.again");
      status("Make a plan here once. Later plans can reuse its settings.");
    } else if (!editor.hasUnsavedDesignFiles()) {
      commandForms.repeatPlan(settings);
    } else {
      editor.saveDesignFiles(outcome -> {
        if (disposed) return;
        if (editor.hasUnsavedDesignFiles()) {
          run("plan.again");
          status("A design file was not saved, so check the plan in the form.");
        } else commandForms.repeatPlan(settings);
      });
    }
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
      pane.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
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
    if (startup != null) startup.close();
    solves.close();
    elementRename.close();
    designFileWorkflow.close();
    closing.close();
    documents.close();
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .removePropertyChangeListener("permanentFocusOwner", noteWorkFocus);
    if (paneResize != null) paneResize.finish(true);
    engines.cancelDiscovery();
    serverStatus.close();
    tasks.close();
    stopArtifactUpdates();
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
    status.clear();
    if (elementDialog != null) elementDialog.dispose();
    if (languageDialog != null) {
      ((LanguageConnectionPanel) languageDialog.getContentPane()).close();
      languageDialog.dispose();
    }
    unsubscribeWorkspace.run();
    closeCommandDialogs();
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

  private void stopArtifactUpdates() {
    files.close();
    artifactReads.close();
    unsubscribeMutations.run();
    unsubscribeOperations.run();
    localCommandRuns.unsubscribeHistory(localHistoryChanged);
    planPane.close();
  }

  private void closeCommandDialogs() {
    commandForms.close();
    if (recoveryDialog != null) {
      ((RecoveryPanel) recoveryDialog.getContentPane()).close();
      recoveryDialog.dispose();
    }
    if (serversDialog != null) {
      ((ServerConfigurationPanel) serversDialog.getContentPane()).close();
      serversDialog.dispose();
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
    if (comparison != null) {
      comparison.close();
      if (comparison.dialog() != null) comparison.dialog().dispose();
    }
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
    if (disposed) return;
    status.progress(
        "Refreshing site files",
        "file.cancel-refresh",
        "Cancel",
        () ->
            files.cancel(() -> {
              status.clearProblem("file.refresh-site");
              status.progress(null);
            }));
    files.refresh(
        () -> {
          status.clearProblem("file.refresh-site");
          tree.refresh();
          refreshArtifacts();
          editor.refreshOpenFilesFromDisk();
        },
        failure ->
            showWorkspaceProblem(
                "file.refresh-site",
                "Refresh site files",
                "Studio couldn’t refresh the files in " + site.name() + ".",
                failure,
                this::refreshSiteFiles),
        () -> status.progress(null));
  }

  void fileDiscoveryForTest(Supplier<List<Path>> discovery, Runnable finished) {
    files.discoverWith(discovery, finished);
  }

  void reloadTestHooks(ToIntFunction<Path> decision, Consumer<Runnable> afterSave) {
    documents.reloadTestHooks(decision, afterSave);
  }

  int decideConflict(Path path) {
    return documents.decideConflict(path);
  }

  void conflictTestHook(ToIntFunction<Path> decision) {
    documents.conflictTestHook(decision);
  }

  private String lastGoToLine = "";

  /// Asks for a line or line:column and keeps invalid input available to correct.
  private void goToLine() {
    var target = editor.currentFile();
    var field = new JTextField(lastGoToLine);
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

  static String saveFailureText(Path root, Path failed, List<Path> unsaved) {
    return DocumentDialogs.saveFailureText(root, failed, unsaved);
  }

  static DialogScaffold saveConflictChoice(Path path, IntConsumer choose) {
    return DocumentDialogs.saveConflictChoice(path, choose);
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
  void showWorkspaceProblem(
      String key, String title, String headline, Throwable failure, Runnable retry) {
    problems.report(key, title, headline, failure, retry);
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
    if (Set.of(CommandFlow.PLAN, CommandFlow.STAGING).contains(id))
      return "Choose the world snapshot, block list and stage limit, then see the exact plan command.";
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

  ExtensionSession extensionSession() {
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
    return WorkspaceProblems.dialog(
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
  Optional<Function<String, Optional<Contributions.Picture>>> elementPictures(
      String kind, String member) {
    return extensions == null ? Optional.empty() : extensions.pictures(kind, member);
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
    return SiteStateStore.layoutView(withCurrentView(SiteState.empty()));
  }

  void applyLayoutView(Map<String, Object> state) {
    var saved = SiteStateStore.readLayoutView(state);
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

  /// Whether a solve is held until the design check in flight settles.
  private boolean solveWaitsForCheck() {
    return solves.waitingForCheck() || extensions != null && extensions.solveWaitingForCheck();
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

  void runAt(DesignAddress address, String id) {
    shapeNavigation.supersedeReveal();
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

  private String shapeEditRefusal() {
    if (agent != null && agent.turnRunning()) return "Wait for the agent turn to finish.";
    return proposals != null && proposals.isOpen()
        ? "Finish the open review before editing shapes."
        : inspector.shapePrintUnavailable();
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
