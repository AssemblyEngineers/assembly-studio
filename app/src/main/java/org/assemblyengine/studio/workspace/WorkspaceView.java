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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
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
import org.assemblyengine.studio.actions.FieldHistory;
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
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.editor.AeEditor.FindingMark;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes;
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
import org.assemblyengine.studio.view3d.ElementDiscovery;
import org.assemblyengine.studio.view3d.HandleLayer;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.RecordedScene;
import org.assemblyengine.studio.view3d.SelectionObstruction;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TestProfile;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.assemblyengine.studio.workspace.SavedArtifactSelection.PlanPresentation;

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
    return savedArtifacts.facts().newestPlan();
  }

  PlanFreshness.CurrentDesignPlan currentDesignPlan() {
    var freshness = planFreshness();
    boolean dirty = editor.hasUnsavedDesignFiles();
    var current =
        freshness.currentDesign(
            dirty,
            startup == null || startup.trusted(),
            hasPendingSolve() ? planSolveStep() : null);
    if (current == null)
      return freshness.nextDesignPlan(
          dirty, planPreparationReason(), toolbarCommands().stream().findFirst().orElse(null));
    if (freshness.facts().design(current.id()) != PlanDesignMatch.CONFIRMED) return current;
    var plan = catalogPlanUse(freshness, current.id());
    return PlanEvidence.IN_WORLD.equals(planPane.applyReason(plan, null))
        ? new PlanFreshness.CurrentDesignPlan(
            current.id(), PlanEvidence.IN_WORLD + "\n" + current.text(), current.nextAction())
        : current;
  }

  private static final String UNDO_DESIGN_EDIT = "edit.undo-workspace-edit";
  private static final String REVEAL_SELECTION = SelectionReveal.REVEAL;
  private static final String RESTORE_REVEAL = SelectionReveal.RESTORE;

  // How long the 3D camera rests before the tile streamer is told where it is.
  private static final int SCENE_PAUSE_MILLIS = 120;

  // How long the view rests before what it shows is remembered for the site.
  private static final int REMEMBER_PAUSE_MILLIS = 800;

  private final DemoSite site;
  private final RecordedSite recording;
  private Path lastElementDesignFile;
  private final WorkspaceEngineIssues engineIssues;
  private final StudioPreferences preferences;
  private final MutationRuns mutationRuns;
  // Null for a demo site, which remembers nothing, and for a window with no preferences to keep it
  // in.
  private final SiteMemory memory;
  private final WorkspacePresentation presentation;
  private final RememberedSelection rememberedSelection;
  private final LayoutStore layoutStore;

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
  private final SelectionReveal selectionReveal = new SelectionReveal();
  private SelectionReveal.InlineAction revealNotice;
  private boolean changingRevealView;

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
  private final FindingFixPresenter findingFixes;
  private Findings.Finding inlineFinding;
  private FindingCard inlineCard;
  private AeEditor inlineEditor;
  private int inlineLine;
  private final PreviewData preview;
  private final PlanPane planPane;
  private final ReceiptSummary receiptSummary;
  private final SavedArtifactSelection savedDetail = new SavedArtifactSelection();
  private final SavedArtifactCatalog savedArtifacts = new SavedArtifactCatalog();
  private final PlanConfirmations confirmations;
  private SiteServerChoice serverChoice;
  // Fetches whose stored files the engine has been told about, or that ended before this window.
  private final Set<Long> seenManualFetches = new HashSet<>();
  private final SiteOperationVerification operationVerification;
  private OperationVerificationCommand operationCheck;
  private final Set<String> verifiedExtensionReceipts = ConcurrentHashMap.newKeySet();
  private Runnable unsubscribeCommandRuns = () -> {};
  private Runnable unsubscribeOperations = () -> {};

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
  private String shownConflict;

  private record AddressAction(DesignAddress address, String actionId) {}

  private Map<String, Integer> formVersions = Map.of();
  private final PaneRegistry panes = new PaneRegistry();
  private final RunLog runLog = new RunLog();
  private final RunPane runPane = new RunPane(runLog);
  private final DockHost dock;
  private final WorkspaceLayout workspaceLayout;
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
    recording = site.recording().orElse(null);
    layoutStore = LayoutStore.forSite(preferences, site.root(), site.name());
    commandForms = new CommandForms(this, site, preferences, mutationRuns);
    this.files = new SiteFileMonitor(site);
    this.artifactReads = new SiteArtifactReads(site, localCommandRuns, mutationRuns);
    elementDiscovery = new ElementDiscovery(site.root());
    this.lsp = site.lsp();
    solves = createElementSolves();
    tasks = createTasksPopover();
    var prepared = prepareSiteMemory(siteMemory);
    memory =
        prepared == null ? null : SiteMemory.open(prepared, REMEMBER_PAUSE_MILLIS, this, status);
    confirmations = new PlanConfirmations(memory == null ? null : memory.saved().planned());
    initializeRememberedChoices();
    this.engines = resolveWorkspaceEngine(engines);
    startup = createLanguageStartup(startups);
    operationVerification = createOperationVerification();
    engineIssues = connectEngineStatus();
    banners = new ServerBanners(lsp, this::goTo, site.isDemo(), startup, this);
    editor = new EditorPanel(site, status::message, banners::bannerFor, operations);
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
    rememberedSelection =
        new RememberedSelection(editor, lsp, selection, inspector, shapeNavigation);
    presentation = createPresentation(prepared);
    handles = createDesignHandles();
    tools = createDrawingTools();
    bindDrawingFiles();
    shapeDrawing =
        new HostShapeDrawing(tools, shapes, inspector, this::shapeEditRefusal, this::levelReach);
    connectDrawingAndInspector();
    messages = createDesignMessages();
    connectInspectorMessagesAndSelection();
    proposals = createReview();
    agent = createAgent(mode);
    dock = createDock();
    findingFixes = createFindingFixes();
    workspaceLayout = new WorkspaceLayout(layoutStore, panes, dock, status);
    previewCommands = new PreviewCommands(view3d, dock, memory);
    drawingCommands = new DrawingCommands(tools, shapes, shapeDrawing);
    elementRename =
        new ElementRenameWorkflow(
            site, selection, editor, proposals, this::agentWriting, operations);
    toolbar = createToolbar(mode);
    unsubscribeWorkspace = mountAndObserveWorkspace();
    extensions = createLocalExtensions();
    startWorkspace();
  }

  private WorkspacePresentation createPresentation(SiteMemory.Prepared prepared) {
    return new WorkspacePresentation(
        memory,
        prepared == null ? SiteState.Tabs.NONE : prepared.restorable(),
        editor,
        rememberedSelection,
        new PreviewPresentation(view3d, localScene, marks, layers));
  }

  private WorkspaceToolbar createToolbar(WorkspaceToolbar.Mode mode) {
    // The toolbar asks about command availability during construction.
    bindCommands();
    connectDock();
    return new WorkspaceToolbar(site.name(), mode, this);
  }

  private Runnable mountAndObserveWorkspace() {
    assembleWorkspaceChrome();
    // An initial caret follows the same path as later source navigation.
    linkSelection();
    openAndObserveEditorFiles();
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
    findingFixes.bind(commands);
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
        operationVerification,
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

  private SiteMemory.Prepared prepareSiteMemory(SiteMemory.Prepared prepared) {
    if (preferences == null || site.isDemo()) return null;
    return prepared == null
        ? SiteMemory.prepare(preferences.siteStatesDirectory(), site.root())
        : prepared;
  }

  private void initializeRememberedChoices() {
    serverChoice =
        new SiteServerChoice(
            memory,
            site.root(),
            task -> Thread.ofVirtual().name("studio-use-server").start(task),
            SwingUtilities::invokeLater);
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

  private WorkspaceEngineIssues connectEngineStatus() {
    var issues = new WorkspaceEngineIssues(lsp, startup, engines, site.isDemo());
    engines.sessionState(() -> engineState().settingsState);
    return issues;
  }

  private void configureEditorActions() {
    editor.reportCaretPositionTo(status::right);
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
    return recording == null
        ? new View3dPane(layers, this::notice)
        : new View3dPane(layers, this::notice, recording.home());
  }

  private void configureSceneView(SwitchingScene worldScene) {
    view3d.setName("view3d");
    view3d.attachActions(this);
    // A window with no preferences cannot remember that the hint has done its work, so it would
    // show it at every open; it says nothing instead.
    if (preferences != null)
      view3d.cameraHint(() -> !preferences.viewControlsUsed(), preferences::markViewControlsUsed);
    view3d.onBlockingFinding(this::jumpTo);
    if (recording != null) {
      recording
          .frame()
          .ifPresent(frame ->
              view3d.frameCamera(frame.camera(), frame.extent().minY(), false, frame.extent()));
      loadRecordedPreview(worldScene);
    }
  }

  private void connectPlanActions() {
    planPane.attachActions(this);
    planPane.planFindings(
        (id, version) -> savedArtifacts.findings(id, version, localCommandRuns, site.root()));
    planPane.world((id, version) -> savedArtifacts.planWorld(id, version, usedInputs()));
    planPane.records.applicable(this::planApplicable);
    planPane.records.onSelection(
        id -> selectStoredPlan(id, PlanOpening.IN_PLACE, null), this::openReceipt);
    planPane
        .renders()
        .onOpen((view, image) ->
            previewCommands.move(() -> {
              view3d.setMode(ViewMode.RENDER);
              view3d.renders().selectRender(view, image);
            }));
    planPane.onApply(id -> run("server.apply", id));
    planPane.applied(savedArtifacts::applyReceipt);
    planPane.stoppedPartway(savedArtifacts::stoppedPartway);
    planPane.onRollBack(id -> {
      var receipt = savedArtifacts.applyReceipt(id);
      if (receipt != null) receiptCommand(receipt, "server.rollback");
    });
    planPane.material().onStateChanged(() -> stateChanged.run());
  }

  private ReceiptSummary createReceiptSummary() {
    return new ReceiptSummary(
        id -> receiptCommand(id, "server.rollback"),
        id -> receiptCommand(id, "server.check"),
        id -> {
          if (id.equals(selectedReceiptId())) run("receipt.retry-read");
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
    // Only a settled binding can establish that a declaration is gone.
    annotations.declarationPresent(note ->
        !lsp.designCurrent()
            || lsp.elements().stream()
                .anyMatch(element ->
                    Annotations.matchesDeclaration(note, element.name(), element.path())));
    annotations.addressedShape(this::annotationShape);
    annotations.onHistory((name, replay) ->
        editor.rememberHistory(
            name, List.of(Annotations.file(Path.of(""))), replay, () -> {}, null));
  }

  private void connectPreviewAndFindings() {
    marks.onFindingActions(() -> run("view.findings"), this::goToFindingSource);
    marks.onShowPlan(() -> run("view.plan"));

    if (recording != null) connectRecordedCells();
    preview.onPlanCells(cells -> {
      if (cells == null) view3d.clearPlanCells();
      else view3d.showPlanCells(cells);
    });
    preview.onChange(() -> {
      refreshSliceNotice();
      view3d.updating(PreviewData.updating(lsp));
      if (!site.isDemo()) view3d.refreshDesign(lsp, site.root(), site.designFiles());
      syncDesignState();
      retireConflictPreview();
    });

    findings.onShown(shown -> {
      marks.findingsShown(shown);
      agentFindings = shown;
    });
    findings.onFindingSelected(marks::findingSelected);
    findings.onShowInView(this::showFindingInPreview);
    marks.onSelect(findings::select);
  }

  private void connectRecordedCells() {
    // Top and Side use the Engine's recorded cells with terrain projected from the 3D tiles.
    var cells = new DemoSlices();
    view3d.useSlices(cells);
    preview.onSite(cells::set);
    if (recording.diagnostic()) view3d.useProfile(new TestProfile());
    recording
        .frame()
        .ifPresent(
            frame -> view3d.restoreSlices(new SiteState.Slice(frame.topLayer(), null), null));
    view3d.pointerCells(ray -> recordedPointer(ray, cells));
    if (!recording.diagnostic()) {
      view3d.onScenePick((ray, keepSelection) -> {
        var element =
            recordedPointer(ray, cells).find(() -> false).map(View3dPane.Pointed::element);
        if (element.isPresent() || !keepSelection) selectElementInPreview(element.orElse(null));
      });
    }
  }

  private View3dPane.PointerPick recordedPointer(Ray ray, DemoSlices cells) {
    var world = layers.meshes();
    var design = layers.designMeshes();
    var cut = view3d.cutLevel();
    return cancelled -> {
      var ground = WorldCellPick.pick(ray, cut, world, cancelled);
      var building = WorldCellPick.pick(ray, cut, design, cancelled);
      if (building != null && (ground == null || building.distance() < ground.distance()))
        return building
            .named()
            .map(hit ->
                new View3dPane.Pointed(
                    hit.cell(), cells.ownerAt(hit.cell()).orElse(null), hit.exact()));
      return Optional.ofNullable(ground)
          .flatMap(WorldCellPick.Hit::named)
          .map(hit -> new View3dPane.Pointed(hit.cell(), null, hit.exact()));
    };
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
    var pane =
        new ElementInspector(
            lsp,
            view3d.sliceView(),
            selection,
            inspectorClient(),
            this::applyDesignEdit,
            this::run,
            recording == null || recording.hasSiteSettings());
    pane.trustState(() -> startup == null || startup.trusted());
    pane.onNamedEdit(editor::applyPrintedEdit);
    pane.onPreviewSaving(view3d::editSaveProgress);
    var settingsFile = Path.of("settings.ae");
    pane.onRecoveryNavigation(
        this::jumpTo,
        () -> editor.open(settingsFile),
        () -> Files.isRegularFile(site.root().resolve(settingsFile)));
    return pane;
  }

  private WorkspaceClient inspectorClient() {
    if (recording == null) return new WorkspaceClient(ServeChannel.over(lsp));
    var recorded = recording.serve();
    return new WorkspaceClient(recorded, recorded::supportsPrint);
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
        recording == null ? ServeChannel.over(lsp) : recording.serve(),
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
    tools.onStateChanged(this::refreshExtensionAvailability);
    tools.workspaceSelection(selection);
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
    messages.onShowFinding(this::showFindingInPreview);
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
    inspector.onLevelSettingsChanged(tools::levelSettingsChanged);
    inspector.onAddressChanged(() -> {
      messages.refresh();
      presentation.changed();
    });
    findings.present(messages::finding);

    inspector.onMembers(selected -> {
      if (selected == null) handles.show(null, null, true);
      else
        handles.show(
            selected.target(),
            selected.members(),
            selected.readOnly(),
            selected.uneditableMembers());
      rememberedSelection.restoreAddress(selected);
      tools.select(selected);
      syncSolveOwners(selected);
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
    shapes.listen((model, source) -> {
      shapeNavigation.shapesChanged(model, source);
      retireStaleReveal();
    });
  }

  private void connectSolverJobReporting() {
    tools
        .session()
        .onJobStarted((start, solver) ->
            proposals.jobStarted(start.started().job(), solver.component(), start.binding()));
  }

  private AgentPanel createAgent(WorkspaceToolbar.Mode mode) {
    connectSolverJobReporting();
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

  private FindingFixPresenter createFindingFixes() {
    return new FindingFixPresenter(
        site, findings, editor, selection, dock, this, this::goToFindingSource);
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
    if (recording != null && recording.diagnostic()) replayRecordedFetch();
    return hostFactory.apply(panes, this);
  }

  private void connectDock() {
    returnFromDrawerOnEscape(panes);
    connectAgentStatus();
    bindWindowActions();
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

  private void bindWindowActions() {
    if (!site.isDemo()) this.engines.bindSettings(() -> run("engine.settings"));
    var restored = operationVerification.restorePending();
    if (startup != null)
      startup.bindSavedOperation(restored, operationVerification::stagedSnapshot);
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
    StudioTheme.bg(this, "surface-base");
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
    status.setEngine(serverStatus.control());
    add(status, BorderLayout.SOUTH);
    fillStatus();
  }

  private void openAndObserveEditorFiles() {
    if (recording != null)
      recording
          .editorStart()
          .forEach(start -> editor.open(start.file(), start.line(), start.column()));
    else if (!presentation.reopensTabs()) editor.open(Path.of("site.ae"));
    editor.onStateChanged(() -> {
      // Workspace Undo is named for the history step at opening. Retire that menu before a
      // different step can use the same action ID, even if the two steps have the same name.
      toolbar.closeSolveMenu();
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
    SwingUtilities.invokeLater(() -> proposals.begin(this::checkpointsOpened));
  }

  private void startWorkspace() {
    presentation.restore(dock);
    workspaceLayout.restore();
    scheduleWorkspaceStartup();
    watchWorkspaceInputs();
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
    unsubscribeCommandRuns = watchCommandRuns();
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

  private Runnable watchCommandRuns() {
    // Local sites open with a resolved root. Registration needs no filesystem access here.
    var root = site.root();
    // Earlier fetches are available to the startup selection. Reconcile after subscribing so a
    // fetch that finishes during registration still reaches the running workspace.
    for (var entry : localCommandRuns.manualFetchesForCanonical(root))
      if (!entry.running()) seenManualFetches.add(entry.id);
    var stopLocal = localCommandRuns.onHistoryChange(root, this::localCommandsChanged);
    var stopMutation = mutationRuns.onCompletion(root, this::mutationHistoryChanged);
    var stopLateExit = mutationRuns.onLateExit(root, this::mutationHistoryChanged);
    var stopOwnership = mutationRuns.ownership().onChange(root, this::commandOwnershipChanged);
    refreshLocalRunViews();
    refreshLocalRunResults();
    return () -> {
      stopOwnership.run();
      stopLateExit.run();
      stopMutation.run();
      stopLocal.run();
    };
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

  void detailDeliveryForTest(Consumer<Runnable> delivery) {
    artifactReads.detailDeliveryForTest(delivery);
  }

  private void artifactWatchFailed(Exception failure) {
    if (disposed) return;
    // The debounce cannot deliver the replacement read after the watcher stops.
    if (savedArtifacts.facts().designs().containsValue(PlanDesignMatch.CHECKING))
      refreshArtifacts();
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
    if (selected == null) selected = inspector.formMembers();
    // A retained reply can still identify the selected declaration while source is incomplete.
    // A matching name alone cannot carry an address over to a different design file.
    if (selected == null || !selected.members().element().name().equals(element))
      return Optional.of(new Annotations.Target(element, file, Optional.empty()));
    var retainedFile = selected.target().path();
    if (file.isPresent() && !file.get().equals(retainedFile))
      return Optional.of(new Annotations.Target(element, file, Optional.empty()));
    var part = inspector.currentAddress();
    var members = selected.members();
    var address =
        Optional.ofNullable(part)
            .map(id -> new Annotation.MemberAddress(id, MemberNames.address(members, id)));
    return Optional.of(new Annotations.Target(element, Optional.of(retainedFile), address));
  }

  private Optional<ElementShapes.Shape> annotationShape(ElementShapes.ShapeId part) {
    return shapes.current().filter(part::equals).isPresent()
        ? shapes.currentShape()
        : Optional.empty();
  }

  Rectangle savedWindowBounds(List<WindowPlacement.Screen> available) {
    return presentation.savedWindowBounds(available);
  }

  void windowPlaced(Supplier<Rectangle> bounds, Supplier<List<WindowPlacement.Screen>> available) {
    presentation.windowPlaced(bounds, available);
  }

  void windowChanged() {
    presentation.windowChanged();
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
    editor.onElementAtCaret(selection::navigationRevision, this::followCaret);
    selection.onChange(this::showSelectedElement);
    selection.onChange(
        name -> tree.selectElement(name, name == null ? editor.currentFile() : selection.file()));
    view3d.onElementPick(this::selectElementInPreview);
    view3d.onDeclarationPick(this::selectPreviewDeclaration);
    // Scene picks follow the same selection path as slice picks.
    if (localScene != null) localScene.bindSelection(selection, this::revealSelectedElement);
    selection.forExtension(lsp).listen(unused -> syncNeedsSolve());
  }

  private void selectElementInPreview(String name) {
    if (preview.isPlanShowing()) return;
    rememberedSelection.supersede();
    selection.select(name);
    if (name != null) revealSelectedElement(name);
  }

  private void followCaret(String name, EditorPanel.CaretSelection source) {
    if (preview.isPlanShowing()) return;
    var file = editor.currentFile();
    if (source == EditorPanel.CaretSelection.REVEAL) {
      rememberedSelection.supersede();
    } else {
      if (!rememberedSelection.followsCaret(file)) return;
      if (name == null && file != null) name = tree.declarationAt(file, editor.caretLine() - 1);
    }
    // Keep the selection while editing its source if the retained element ranges cannot
    // locate the caret. A different file or a closed tab is not a source repair.
    if (name == null && file != null && file.equals(selection.file()) && sourceUnsettled(file))
      return;
    selection.select(name, name == null ? null : file);
  }

  private void showSelectedElement(String name) {
    retireStaleReveal();
    shapeNavigation.elementSelected(name);
    rememberedSelection.selected(name);
    presentation.changed();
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
    rememberedSelection.supersede();
    if (lsp.designCurrent()) {
      var element =
          lsp.elements().stream()
              .filter(candidate ->
                  candidate.name().equals(declaration.name())
                      && declaration.file().equals(Path.of(candidate.path()))
                      && candidate.first() == declaration.line())
              .findFirst()
              .orElse(null);
      var location = ElementLocation.from(element, site.designFiles()).orElse(null);
      if (location == null) return;
      // The reveal captures the selection revision, so publish this pick before it starts reading.
      selection.select(element.name(), location.file());
      editor.reveal(element, location);
    } else {
      // With a refused binding, the pick's document symbol supplies the current source line.
      editor.open(declaration.file(), declaration.line() + 1, 1);
      selection.select(declaration.name(), declaration.file());
    }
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

  private void syncInlineFinding() {
    var active = editor.selectedEditor();
    var text = active == null ? null : inlineRepairText(active);
    if (inlineEditor != null && (inlineEditor != active || !inlineFindingCurrent(text))) {
      inlineEditor.hideCard();
      inlineEditor = null;
      inlineFinding = null;
      inlineCard = null;
    }
    if (inlineCard != null && active != null && active.cardOpen())
      inlineCard.refreshMove(messages.finding(inlineFinding).action());
    if (active != null) syncFindingMarks(active, text);
  }

  private String inlineRepairText(AeEditor active) {
    String path = active.file().toString();
    int length = active.area().getDocument().getLength();
    for (var finding : findings.live()) {
      var diagnostic = finding.diagnostic();
      var repair = diagnostic.repairLocation();
      if (repair != null && repair.sourceLength() == length && path.equals(diagnostic.file()))
        return active.area().getText();
    }
    return null;
  }

  private void syncFindingMarks(AeEditor active, String text) {
    var byLine = new HashMap<Integer, Findings.Finding>();
    String path = active.file().toString();
    int lines = active.area().getLineCount();
    for (var finding : findings.live()) {
      var diagnostic = finding.diagnostic();
      int line = diagnostic.displayRange(text).line();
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

  private boolean inlineFindingCurrent(String text) {
    var diagnostic = inlineFinding.diagnostic();
    return diagnostic.displayRange(text).line() == inlineLine
        && lsp.diagnostics().contains(diagnostic);
  }

  private FindingCard showInline(Findings.Finding f) {
    var active = editor.selectedEditor();
    var d = f.diagnostic();
    if (active == null || !active.file().toString().equals(d.file())) return null;
    if (inlineEditor != null && inlineEditor != active) inlineEditor.hideCard();
    inlineFinding = f;
    inlineEditor = active;
    inlineLine = active.area().getCaretLineNumber();
    var card = new FindingCard(inlineMessage(f), () -> run("finding.close"));
    inlineCard = card;
    card.bindFindingKeys(this::run);
    active.showCard(inlineLine, card, false);
    card.scrollRectToVisible(new Rectangle(card.getSize()));
    return card;
  }

  private DesignMessage inlineMessage(Findings.Finding finding) {
    var message = messages.finding(finding);
    if (finding.diagnostic().fixTitle().isBlank()
        || message.action() != null && !DesignMessages.GO_TO_SOURCE.equals(message.action().id()))
      return message;
    var fix =
        new DesignMessage.Action(
            "finding.fix",
            "Apply fix",
            () -> {
              if (inlineFinding == finding) run("finding.fix");
            },
            "Apply the engine’s fix to the working file.");
    return new DesignMessage(
        message.kind(),
        FindingCopy.unlistedBlock(finding.diagnostic())
            ? FindingCopy.plain(finding.diagnostic().fixTitle())
            : message.text(),
        message.details(),
        fix,
        message.secondary());
  }

  private void openFinding(Findings.Finding f) {
    navigateFinding(
        DiagnosticLocation.fromFinding(f),
        f.diagnostic(),
        f,
        f.diagnostic() == null ? FindingPresentation.SOURCE : FindingPresentation.INLINE);
  }

  private void goToFindingSource(Findings.Finding finding) {
    navigateFinding(
        DiagnosticLocation.fromFinding(finding),
        finding.diagnostic(),
        finding,
        FindingPresentation.SOURCE);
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
    var location = ElementLocation.from(element, site.designFiles()).orElse(null);
    if (location == null) {
      status.message("Studio couldn’t go to " + element.name() + " in its design file.");
      return;
    }
    rememberedSelection.supersede();
    if (preview.isPlanShowing()) clearInspectedPlan();
    if (view3d.mode() == ViewMode.RENDER || view3d.mode() == ViewMode.PROFILE)
      view3d.setMode(ViewMode.SCENE);
    // This choice owns the source read, so publish it before the editor captures its origin.
    selection.select(element.name(), location.file());
    editor.reveal(element, location);
    inspector.showElementTab();
  }

  private void selectTreeDeclaration(SiteTree.Declaration declaration) {
    rememberedSelection.supersede();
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
    if (recording != null && recording.diagnostic()) {
      site.demoLsp().setState(state);
    }
  }

  private void loadRecordedPreview(SwitchingScene source) {
    if (disposed) return;
    if (recordedScene != null) recordedScene.close();
    Runnable retry = () -> loadRecordedPreview(source);
    try {
      var scene = recording.openScene();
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
    retireStaleReveal();
    // Notes on a renamed or removed element are labelled as soon as the design says so.
    annotations.elementsChanged();
    if (localScene != null) localScene.reconcile();
    noteNewElements();
    editor.refresh(rememberedSelection.canFollowCaretOnRefresh());
    tree.refresh();
    findings.refresh();
    syncInlineFinding();
    preview.refresh();
    rememberedSelection.restoreElement();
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
    commandForms.planning().languageChanged();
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
      var reason = solveBlockedReason(solves.currentReport(), null);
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
    var freshness = planFreshness();
    var plan = catalogPlanUse(freshness, freshness.facts().newestPlan());
    return plan.waitingForRead() ? PlanUse.READING_PLAN : null;
  }

  @Override
  public String toolbarWaitReason(String id) {
    if (site.isDemo() || engines.current().isEmpty()) return null;
    if (id.equals(CommandFlow.APPLY)) return applyWaitReason(id);
    if (!id.equals(CommandFlow.PLAN)) return null;
    var source = PlanSource.read(lsp);
    return source.toolbarWait(commandFlow(source.errors()));
  }

  private PlanUse catalogPlanUse(PlanFreshness freshness, String id) {
    boolean reading = id != null && id.equals(selectedPlanId()) && artifactReads.readingPlan();
    return planPane.catalogUse(id, freshness.planVersion(id), reading);
  }

  private CommandFlow commandFlow(boolean designErrors) {
    var design =
        editor.hasUnsavedDesignFiles()
            ? CommandFlow.Design.EDITED
            : noAuthoredElements() ? CommandFlow.Design.EMPTY : CommandFlow.Design.SAVED;
    return new CommandFlow(savedArtifacts.facts(), usedInputs(), activity(designErrors), design);
  }

  private CommandFlow.Activity activity(boolean designErrors) {
    if (!savedArtifacts.loaded() || editor.restoring() || editor.opening())
      return CommandFlow.Activity.OPENING;
    if (agent != null && agent.turnRunning()) return CommandFlow.Activity.AGENT_TURN;
    if (proposals != null && proposals.isOpen()) return CommandFlow.Activity.REVIEW;
    if (hasPendingSolve()) return CommandFlow.Activity.PENDING_SOLVE;
    return designErrors ? CommandFlow.Activity.DESIGN_ERRORS : CommandFlow.Activity.READY;
  }

  private List<String> nextCommands() {
    var next = commandFlow(PlanSource.hasErrors(lsp)).next();
    if (!next.contains(CommandFlow.RENDER)) return next;
    var freshness = planFreshness();
    var plan = catalogPlanUse(freshness, freshness.facts().newestPlan());
    return next.stream()
        .filter(action ->
            switch (action) {
              case CommandFlow.APPLY ->
                  plan.waitingForRead()
                      || plan.applyPreflight(planPane.applyReason(plan, null), freshness.catalog())
                          == null;
              case CommandFlow.RENDER -> !plan.omitRender();
              default -> true;
            })
        .toList();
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

  private void showPlanSolveStep(List<String> names) {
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
    var report = solves.refresh();
    var solve = report == null ? null : report.standing();
    var recall = solve == null ? solves.rememberedSolve() : null;
    String blocked = solveBlockedReason(report, recall);
    toolbar.solveStatus(
        solve, blocked, solveWaitsForCheck(), recall == null ? null : recall.name());
    if (localScene != null) localScene.solveStatus(solve);
    view3d.cellRoleNames(
        extensions == null ? Map.of() : extensions.cellRoleNames(selectedComponent()));
  }

  private String solveBlockedReason(
      ElementSolveWorkflow.Report report, ElementSolveWorkflow.Recall recall) {
    if (recall != null) return recall.unavailableReason();
    if (report == null) return idleSolveReason();
    var solve = report.standing();
    if (solve.state() == Contributions.SolveStanding.UNAVAILABLE && solve.solveAction().isEmpty()) {
      var repair = new DesignState(DesignState.site(lsp, false)).runReason();
      if (repair.isPresent()) return repair.orElseThrow();
    }
    return report.unavailableReason();
  }

  private ElementSolveWorkflow createElementSolves() {
    return new ElementSolveWorkflow(
        lsp, selection, siteActions, () -> extensions, this::agentWriting);
  }

  /// Solve with nothing selected selects its target, which shows it in the Inspector and the
  /// preview and leaves the caret where it is, then solves it once its module has read it.
  private void solveLastTarget() {
    var recall = solves.rememberedSolve();
    if (recall != null && recall.unavailableReason() == null) startSolveTarget(recall.intent());
  }

  private void startSolveTarget(ElementSolveWorkflow.Intent intent) {
    if (agentWriting()) {
      status.message("Wait for the agent turn to finish.");
      return;
    }
    rememberedSelection.supersede();
    if (preview.isPlanShowing()) clearInspectedPlan();
    solves.selectForSolve(intent);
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
    var recall = solves.rememberedSolve();
    if (recall != null && recall.unavailableReason() != null) return recall.unavailableReason();
    if (recall != null) return agentWriting() ? "Wait for the agent turn to finish." : null;
    var selected = selection.current();
    if (selected != null) {
      var report = solves.currentReport();
      if (report == null)
        return extensions == null ? "The engine is not ready." : extensions.missingSolveReason();
      var reason = solveBlockedReason(report, null);
      return reason == null ? "Solve runs for the selected element, " + selected + "." : reason;
    }
    var reason = idleSolveReason();
    return reason != null ? reason : "No loaded extension solves this site.";
  }

  boolean solveElementLoading() {
    return inspector.currentMembers() == null;
  }

  ExtensionWorkspace.SolveEngine solveEngine() {
    return switch (engineState()) {
      case STARTING, SLOW_START -> ExtensionWorkspace.SolveEngine.STARTING;
      case READY, CHECKING -> ExtensionWorkspace.SolveEngine.READY;
      default -> ExtensionWorkspace.SolveEngine.UNAVAILABLE;
    };
  }

  /// Keeps the disabled run widget in place while a site with solves waits for its selection or
  /// engine. A null reason leaves it hidden when the current selection has no solve controls.
  private String idleSolveReason() {
    if (extensions == null || !extensions.showsSolveSlot()) return null;
    if (solveEngine() == ExtensionWorkspace.SolveEngine.STARTING) return "The engine is starting.";
    var name = selection.current();
    if (name == null) return ElementSelection.SELECT_TO_SOLVE;
    if (!solveOwners.isEmpty())
      return org.assemblyengine.studio.ui.SolveOwnerText.disabledSolve(
          name, solveOwners.stream().map(LanguageServer.Element::name).toList());
    return extensions.missingSolveReason();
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
    if (!toolbarCommands().contains(id)) return;
    var freshness = planFreshness();
    switch (id) {
      case CommandFlow.RENDER, CommandFlow.APPLY ->
          dispatch(id, () -> openToolbarPlanCommand(id, freshness));
      default -> run(id, freshness.facts().newestPlan());
    }
  }

  /// Resolve both the ID and the version from the publication that supplied the toolbar choice.
  private String openToolbarPlanCommand(String id, PlanFreshness freshness) {
    var plan = freshness.facts().newestPlan();
    var reason = commands.unavailableReason(id);
    var form = id.equals(CommandFlow.APPLY) ? CommandForm.APPLY : CommandForm.RENDER;
    if (form == CommandForm.APPLY) reason = catalogApplyReason(freshness, plan, reason);
    if (reason == null) openPlanCommand(form, catalogPlanTarget(freshness, plan));
    return reason;
  }

  /// Whether the site uses the stored world snapshot of this digest, by the same account as the
  /// plan summary and the toolbar give ([#usedSelectors]). A site nobody trusted uses none.
  boolean usesSnapshot(String digest) {
    return digest.equals(usedInputs().snapshot());
  }

  private String acceptedSnapshotSelector() {
    return engineIssues.acceptedSnapshotSelector();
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
    return savedArtifacts.date(receipt, modified);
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
    var freshness = planFreshness();
    boolean dirty = editor.hasUnsavedDesignFiles();
    planPane.records.showFreshness(freshness, dirty);
    // Selecting another plan requests a read. The summary still belongs to the inspection on view.
    var recorded = savedDetail.displayedPlan();
    if (recorded == null) return;
    var summary = freshness.snapshotSummary(recorded, dirty);
    planPane.stagingPlan(freshness.offersStaging(recorded) ? recorded.id() : null);
    if (hasPendingSolve()) {
      summary =
          new PlanFreshness.SnapshotSummary(joinPlanNotes(summary.text(), planSolveStep()), null);
    }
    var match = freshness.inspectedDesign(recorded.id(), recorded.manifestFingerprint());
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
    return savedArtifacts.freshness(usedInputs());
  }

  private PlanOutOfDate planOutOfDate(String id) {
    return planFreshness().compare(id, editor.hasUnsavedDesignFiles());
  }

  /// Whether the catalog describes an applicable plan for this row.
  private boolean planApplicable(String id) {
    return catalogApplyReason(planFreshness(), id, applyCommandReason()) == null;
  }

  /// Apply keeps the evidence of the displayed inspection through the handoff to exact review.
  private String planApplyReason(String plan, String commandReason) {
    return displayedPlan(plan) != null
        ? planPane.applyReason(plan, commandReason)
        : catalogApplyReason(planFreshness(), plan, commandReason);
  }

  private String catalogApplyReason(PlanFreshness freshness, String id, String commandReason) {
    var plan = catalogPlanUse(freshness, id);
    return plan.applyPreflight(planPane.applyReason(plan, commandReason), freshness.catalog());
  }

  /// Why Apply can't run at all, for any plan, or null.
  private String applyCommandReason() {
    return engines.current().isEmpty()
        ? "Choose an engine first."
        : unavailableReason("server.apply");
  }

  private StoredInputs.Stored toolbarSnapshot(String selector) {
    return CommandFlowFacts.acceptedSnapshot(savedArtifacts.facts().snapshots(), selector);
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
    toolbar.snapshot(
        shown, toolbarSnapshot(shown), !savedArtifacts.facts().snapshots().isEmpty(), loading);
    showPlanSnapshot();
  }

  /// Uses a snapshot the user picked from the toolbar.
  void chooseSnapshot(StoredInputs.Stored file) {
    if (!(lsp instanceof LanguageServerSession session)) return;
    var request = engineIssues.beginSnapshot(file);
    if (request == null) return;
    var snapshot = LanguageContext.Change.select(request.file().digest());
    var registry = LanguageContext.Change.KEEP;
    // Through the startup, which remembers the choice for the site, also when the file is the one
    // already in use.
    CompletableFuture<LanguageContext> answer;
    try {
      answer =
          startup == null
              ? session.setContext(snapshot, registry)
              : startup.choose(snapshot, registry);
    } catch (RuntimeException failure) {
      answer = CompletableFuture.failedFuture(failure);
    }
    answer.whenComplete((accepted, failure) ->
        SwingUtilities.invokeLater(() -> finishSnapshotSelection(request, failure)));
  }

  private void finishSnapshotSelection(
      WorkspaceEngineIssues.SnapshotRequest request, Throwable failure) {
    if (disposed || !engineIssues.finishSnapshot(request, failure)) return;
    fillStatus();
    refreshCommandAvailability();
  }

  private void refreshCommandAvailability() {
    if (disposed) return;
    syncDesignState();
    refreshPlanMetadata();
    notifyCommandAvailability();
  }

  private void notifyCommandAvailability() {
    for (var listener : List.copyOf(availabilityListeners)) listener.run();
  }

  private PlanPane.Metadata planMetadata(PlanProvenance displayed) {
    return savedArtifacts.metadata(
        displayed, usedInputs(), editor.hasUnsavedDesignFiles(), this::planApplicable);
  }

  private void refreshSliceNotice() {
    var displayed = preview.displayedPlan();
    if (displayed == null) {
      view3d.showPlanState("", "", View3dPane.SliceNotice.DETAILS);
      return;
    }
    var outOfDate = planFreshness().compareDisplayedPlan(displayed, editor.hasUnsavedDesignFiles());
    boolean changedPlan = outOfDate != null;
    var summary = preview.summary();
    var detail = preview.details();
    if (changedPlan) {
      // A missing or empty cell set is the first thing to explain. Keep freshness in the details.
      if (preview.planReason().isEmpty())
        summary = CommandDefaults.shortId(displayed.id()) + " · " + outOfDate.brief();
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
    var artifacts = savedArtifacts.artifacts();
    view3d.renders().savedPlanAvailable(!artifacts.plans().isEmpty());
    var subject = savedDetail.subject();
    planPane.records.showRecords(
        artifacts, savedArtifacts.dates(), subject == null ? null : subject.id());
    var displayed = savedDetail.displayedPlan();
    if (displayed != null) planPane.updateMetadata(planMetadata(displayed));
    else planPane.records.refreshStatus();
    planPane.setActionAvailability(renderCommandReason(), applyCommandReason());
    var compared = activeComparison();
    if (compared != null) compared.refreshActions();
    receiptSummary.availability(
        unavailableReason("server.rollback"), commands.unavailableReason("server.check"));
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

  private void openCheck(String receipt) {
    var refusal = selectedReceiptCheckRefusal(receipt);
    if (refusal == null) commandForms.open(CommandForm.CHECK, receipt);
    else status.message(refusal);
  }

  private String selectedReceiptCheckRefusal(String receipt) {
    return receipt != null && receipt.equals(selectedReceiptId())
        ? receiptSummary.checkRefusal(receipt)
        : null;
  }

  private void localCommandsChanged(LocalCommandRuns.HistoryChange change) {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(() -> localCommandsChanged(change));
      return;
    }
    if (disposed) return;
    refreshLocalRunViews();
    if (change != LocalCommandRuns.HistoryChange.ACTIVITY) refreshLocalRunResults();
    if (change == LocalCommandRuns.HistoryChange.POSSIBLE_WRITE)
      files.commandFinished(this::refreshArtifacts);
  }

  private void refreshLocalRunViews() {
    refreshTasks();
    runPane.refreshLocalRuns(localCommandRuns.runHistoryForCanonical(site.root()));
    planPane
        .renders()
        .activeRun(
            localCommandRuns.historyForCanonical(site.root(), "renderAll").stream()
                .filter(LocalCommandRuns.Entry::running)
                .findFirst()
                .orElse(null));
  }

  private void refreshLocalRunResults() {
    findings.refresh();
    for (var entry : localCommandRuns.manualFetchesForCanonical(site.root())) {
      if (entry.running() || !seenManualFetches.add(entry.id)) continue;
      if (startup != null && entry.batchReport() != null) startup.fetched(entry.batchReport());
    }
    rememberFinishedPlans();
  }

  private void mutationHistoryChanged(MutationRuns.Run run) {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(() -> mutationHistoryChanged(run));
      return;
    }
    if (disposed) return;
    commandOwnershipChanged();
    if (run.savedFilesMayHaveChanged()) files.commandFinished(this::refreshArtifacts);
  }

  private void commandOwnershipChanged() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::commandOwnershipChanged);
      return;
    }
    if (disposed) return;
    if (!mutationRuns.active(site.root())) status.clearProblem("close-world");
    var form = commandForms.mutation();
    // The review's admission follows ownership even when no catalog refresh is due.
    if (form != null) form.siteFilesMayHaveChanged(List.of());
  }

  private void rememberFinishedPlans() {
    for (var entry : localCommandRuns.historyForCanonical(site.root(), "planGeneration"))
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
    var affected = savedArtifacts.affectedDesigns(site.root(), paths);
    if (affected.isEmpty()) return false;
    artifactReads.cancelCatalog();
    if (savedArtifacts.checkingDesign(affected)) refreshCommandAvailability();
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
          savedArtifacts.readFailed();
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
    var published = savedArtifacts.publish(state, configuredServer(), confirmations.active());
    if (published == null) {
      refreshArtifacts();
      return;
    }
    artifactReads.clearSnapshotTick();
    planPane.refreshPlanRows();
    if (memory != null) {
      var keep = state.remember();
      if (!keep.equals(memory.state().dates())) memory.update(saved -> saved.withDates(keep));
    }
    if (published.expiredResult() != null) status.clearResult(published.expiredResult());
    status.clearProblem("refresh-artifacts");
    var bounds = state.bounds().map(b -> new Span(b.min(), b.max())).orElse(null);
    tools.layer().siteBounds(bounds);
    view3d.siteBounds(bounds);
    inspector.setSiteBounds(bounds);
    updateToolbarSnapshot();
    followUsedSnapshot();
    // The Inspector says what the site's snapshot can, which a new receipt changes.
    if (messages != null) messages.refresh();
    refreshArtifactViews(state);
  }

  private void refreshArtifactViews(SiteArtifactReads.Catalog state) {
    site.publishDesignFiles(state.designs());
    tree.setDeclaredComponents(state.components());
    tree.refresh();
    if (languageDialog != null && languageDialog.isDisplayable())
      ((LanguageConnectionPanel) languageDialog.getContentPane()).refreshStored();
    planPane.refreshRenders();
    view3d.renders().refresh();
    refreshSavedDetail();
    refreshCommandAvailability();
    commandForms.refresh();
  }

  private void refreshSavedDetail() {
    if (savedDetail.subject() instanceof SavedArtifactSelection.Receipt receipt) {
      if (savedDetail.refreshReceiptNow(artifactReads.readingReceipt())) loadReceipt(receipt);
      return;
    }
    var preferred = savedArtifacts.summaryPlan(usedInputs(), editor.hasUnsavedDesignFiles());
    var freshness = planFreshness();
    var plan =
        savedDetail.followPlanCatalog(
            preferred,
            displayedPlan(preferred) != null && catalogPlanUse(freshness, preferred).readWhole(),
            freshness.planVersion(selectedPlanId()),
            artifactReads.readingPlan());
    if (plan != null) loadPlan(plan, PlanOpening.IN_PLACE, null);
  }

  /// A catalog reread updates the plan wherever the pane is. An explicit opening can reveal it.
  private enum PlanOpening {
    IN_PLACE,
    REVEAL_PANE
  }

  void selectStoredPlan(String id) {
    selectStoredPlan(id, null);
  }

  private void selectStoredPlan(String id, Runnable afterSelection) {
    selectStoredPlan(id, PlanOpening.REVEAL_PANE, afterSelection);
  }

  private void selectStoredPlan(String id, PlanOpening opening, Runnable afterSelection) {
    if (disposed) return;
    var plan = selectPlanForInspection(id);
    loadPlan(plan, opening, afterSelection);
    notifyCommandAvailability();
  }

  private SavedArtifactSelection.Plan selectPlanForInspection(String id) {
    boolean leavingReceipt = savedDetail.subject() instanceof SavedArtifactSelection.Receipt;
    var plan = savedDetail.selectPlan(id, PlanPresentation.INSPECTION);
    artifactReads.clearDetails();
    if (leavingReceipt) planPane.clearPlan();
    if (savedDetail.isCurrent(plan)) planPane.records.highlight(id);
    status.clearProblem("read-receipt");
    return plan;
  }

  private void loadPlan(
      SavedArtifactSelection.Plan plan, PlanOpening opening, Runnable afterSelection) {
    if (disposed || !savedDetail.isCurrent(plan)) return;
    status.clearProblem("read-plan");
    var id = plan.id();
    var requestedVersion = planFreshness().planVersion(id);
    artifactReads.plan(
        id,
        display -> {
          var publishedVersion = planFreshness().planVersion(id);
          // A catalog that arrived during this read may already have retired its result.
          if (!Objects.equals(requestedVersion, publishedVersion)
              && !Objects.equals(display.plan().version(), publishedVersion))
            loadPlan(plan, opening, afterSelection);
          else showPlanDisplay(plan, opening, display, afterSelection);
        },
        failure -> {
          if (disposed || !savedDetail.isCurrent(plan)) return;
          showWorkspaceProblem(
              "read-plan",
              "Open plan",
              "Studio couldn’t open plan " + CommandDefaults.shortId(id) + ".",
              failure,
              () -> loadPlan(plan, opening, afterSelection));
        });
  }

  private void showPlanDisplay(
      SavedArtifactSelection.Plan plan,
      PlanOpening opening,
      SiteArtifactReads.PlanDisplay display,
      Runnable afterSelection) {
    var id = plan.id();
    var inspected = PlanProvenance.fromInspection(id, display.modified(), display.plan());
    if (disposed || !savedDetail.publishPlan(plan, inspected)) return;
    status.clearProblem("read-plan");
    presentPlan(plan, inspected, display.plan());
    if (!savedDetail.isCurrent(plan)) return;
    if (opening == PlanOpening.REVEAL_PANE) dock.showPane("plan");
    if (!savedDetail.isCurrent(plan)) return;
    if (afterSelection != null) afterSelection.run();
    if (disposed || !savedDetail.isCurrent(plan)) return;
    planPane.showInspectionRecord(id, PlanBrowser.formatRecord(display.record()));
    refreshCommandAvailability();
    stateChanged.run();
  }

  private void renderPlan(String id) {
    run("plan.render", id);
  }

  /// What became of the world after the site's own world snapshot was fetched, by the rule the Plan
  /// pane uses for a plan made from it, or null while its tick is still being read.
  private PlanHistory.World siteSnapshotWorld() {
    if (siteSnapshotWorldForTest != null) return siteSnapshotWorldForTest.get();
    return savedArtifacts.siteWorld(usedInputs());
  }

  private String configuredServer() {
    return memory == null ? null : memory.state().server();
  }

  /// Reads the tick of a world snapshot the engine has come to use, so the Inspector can tell
  /// whether a run came after it. Only that file is read: the site's other files have not changed.
  private void followUsedSnapshot() {
    if (site.isDemo()) return;
    artifactReads.snapshotTick(
        savedArtifacts.unreadSnapshot(usedInputs().snapshot()),
        (selector, facts) -> {
          if (disposed) return;
          if (selector.equals(usedInputs().snapshot())) {
            savedArtifacts.recordTick(selector, facts);
            messages.refresh();
            refreshCommandAvailability();
            stateChanged.run();
          } else followUsedSnapshot();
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

  LocalCommandRuns commandRuns() {
    return localCommandRuns;
  }

  void confirmFollowReadsForTest(Predicate<String> confirm) {
    operationCheck.confirmForTest(confirm);
  }

  private SiteOperationVerification createOperationVerification() {
    var root = site.root();
    var progress =
        preferences == null || site.isDemo()
            ? null
            : new PendingOperationStore(
                PendingOperationStore.file(preferences.directory(), root, site.name()), root);
    var runner =
        new OperationReadRunner(
            localCommandRuns,
            (snapshot, registry) -> {
              if (startup != null) startup.fetched(snapshot, registry);
            },
            lsp);
    return new SiteOperationVerification(
        root,
        runner,
        progress,
        this::operationChanged,
        this::operationSaveNotice,
        this::operationLoadFailed);
  }

  /// Carries an Apply or Roll back the engine reported finished through to its check, or keeps it
  /// pending when the builder chose to read the world later.
  void operationCompleted(
      OperationFollowThrough.Operation operation, boolean refresh, long settlement) {
    operationVerification.completed(operation, refresh, settlement);
  }

  OperationVerificationCommand operationCheck() {
    return operationCheck;
  }

  private void operationChanged(OperationFollowThrough.State state) {
    dock.operationChanged(state);
    if (!operationVerification.isCurrent(state)) return;
    status.persistentProblem("verification-load", null, null, null, null);
    status.clearProblem("verification-save");
    showOperationStatus(state, state.text());
    refreshCommandAvailability();
  }

  private void operationSaveNotice(SiteOperationVerification.Checkpoint checkpoint) {
    if (checkpoint.failed()) {
      status.problem(
          "verification-save",
          "Studio could not save verification progress. Check that Studio’s settings folder is writable.",
          "status.retry",
          "Retry saving progress",
          () -> operationVerification.retrySave(checkpoint));
    } else {
      status.clearProblem("verification-save");
      var state = checkpoint.state();
      showOperationStatus(state, state.text());
    }
  }

  private void operationLoadFailed() {
    status.persistentProblem(
        "verification-load",
        operationVerification.unavailableReason() + " Open Plan to review the receipts.",
        "view.plan",
        "Open Plan",
        () -> run("view.plan"));
    refreshCommandAvailability();
  }

  private void showOperationStatus(OperationFollowThrough.State state, String text) {
    switch (state.phase()) {
      case READ_FAILED, CHECK_FAILED, COMPARISON_FAILED ->
          status.problem(
              "operation",
              text,
              "operation.verify",
              state.retryLabel(),
              () -> run("operation.verify"));
      case DEFERRED, INCOMPLETE, DIFFERENCES -> {
        status.clearProblem("operation");
        if (state.phase() == OperationFollowThrough.Phase.INCOMPLETE && state.unchecked().isEmpty())
          status.result(text);
        else
          status.message(
              text,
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
      case REFRESHING, VERIFYING -> {
        status.clearProblem("operation");
        status.message(text);
      }
      case MATCH -> {
        status.clearProblem("operation");
        status.result(text);
      }
      case ROLLED_BACK -> rollbackStatus(state, text);
    }
  }

  private void rollbackStatus(OperationFollowThrough.State state, String text) {
    status.clearProblem("operation");
    if (state.restoration().orElse(null) instanceof Compared compared
        && OperationStatusText.fullMatch(compared)) {
      status.result(text);
    } else if (siteActions.has("studio.results")) {
      status.message(text, "studio.results", "Results", () -> run("studio.results"));
    } else {
      status.message(text);
    }
  }

  void openReceipt(String id) {
    if (disposed) return;
    var receipt = savedDetail.selectReceipt(id);
    artifactReads.clearDetails();
    receiptSummary.loading(savedArtifacts.receiptMetadata(id));
    status.clearProblem("read-plan");
    status.clearProblem("read-receipt");
    planPane.showReceipt(receiptSummary);
    planPane.records.highlight(id);
    loadReceipt(receipt);
    if (!savedDetail.isCurrent(receipt)) return;
    dock.showPane("plan");
    notifyCommandAvailability();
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
    if (disposed || !(verifiedExtensionReceipts.contains(id) || savedArtifacts.receipt(id) != null))
      return false;
    openReceipt(id);
    return true;
  }

  private void loadReceipt(SavedArtifactSelection.Receipt receipt) {
    if (disposed || !savedDetail.isCurrent(receipt)) return;
    var id = receipt.id();
    artifactReads.receipt(
        id,
        result -> showReceiptDisplay(receipt, result),
        failure -> receiptReadFailed(receipt, failure));
  }

  private void showReceiptDisplay(
      SavedArtifactSelection.Receipt receipt, SiteArtifactReads.ReceiptDisplay result) {
    if (disposed || !savedDetail.isCurrent(receipt)) return;
    var inspected = result.receipt().receipt();
    var details = savedArtifacts.receiptDetails(receipt.id(), inspected);
    receiptSummary.showReceipt(details.metadata(), result.receipt(), result.rollbackStoreProblem());
    status.clearProblem("read-receipt");
    receiptSummary.recordDate(details.date());
    var plan =
        planFreshness().plan(inspected == null ? details.metadata().planId() : inspected.planId());
    if (plan != null)
      receiptSummary.showPlanDate(plan.id(), savedArtifacts.date(plan.id(), plan.modified()));
    receiptSummary.availability(
        unavailableReason("server.rollback"), commands.unavailableReason("server.check"));
    followReceiptRead(receipt);
    notifyCommandAvailability();
    stateChanged.run();
  }

  private void receiptReadFailed(SavedArtifactSelection.Receipt receipt, Throwable failure) {
    if (disposed || !savedDetail.isCurrent(receipt)) return;
    showWorkspaceProblem(
        "read-receipt",
        "Open receipt",
        "Studio couldn’t open receipt " + CommandDefaults.shortId(receipt.id()) + ".",
        failure,
        () -> loadReceipt(receipt));
    followReceiptRead(receipt);
  }

  private void followReceiptRead(SavedArtifactSelection.Receipt receipt) {
    if (savedDetail.takeReceiptRefresh(receipt)) loadReceipt(receipt);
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

  private void refreshEngineProblem() {
    var issue = engineIssues.current();
    if (issue == null) {
      status.persistentProblem("engine", null, null, null, null);
      return;
    }
    var problem = issue.problem();
    if (problem.details() != null) {
      status.persistentProblem(
          "engine",
          problem.headline(),
          "language.problem-details",
          "Details",
          () -> run("language.problem-details"));
    } else {
      status.persistentProblem(
          "engine",
          problem.headline(),
          problem.actionId(),
          problem.actionLabel(),
          engineIssues.recovery(issue, this, this::chooseSnapshot));
    }
  }

  private void showEngineProblemDetails() {
    var issue = engineIssues.current();
    if (issue == null || issue.problem().details() == null) return;
    var problem = issue.problem();
    var headline =
        problem.reason() == null ? problem.headline() : problem.headline() + " " + problem.reason();
    problems.details(
        "Engine problem details",
        headline,
        problem.details(),
        problem.actionId(),
        problem.actionLabel(),
        engineIssues.recovery(issue, this, this::chooseSnapshot));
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

  /// The selected command target can change before the Plan pane has read it.
  String selectedPlanId() {
    return savedDetail.subject() instanceof SavedArtifactSelection.Plan plan ? plan.id() : null;
  }

  String selectedReceiptId() {
    return savedDetail.subject() instanceof SavedArtifactSelection.Receipt receipt
        ? receipt.id()
        : null;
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
    return activeToolOwnership(componentId, toolId).isPresent();
  }

  OptionalLong activeToolOwnership(String componentId, String toolId) {
    return disposed || tools == null
        ? OptionalLong.empty()
        : tools.activeToolOwnership(componentId, toolId);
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
    if (savedDetail.leavePlan()) {
      artifactReads.clearDetails();
      status.clearProblem("read-plan");
      planPane.clearPlan();
    }
    marks.clearPlan();
    preview.showLanguage();
    view3d.renders().clearPlan();
    refreshCommandAvailability();
    stateChanged.run();
  }

  void showInspectedPlan(String id, PlanInspection.Result result) {
    if (disposed) return;
    var plan = selectPlanForInspection(id);
    var inspected = PlanProvenance.fromInspection(id, null, result);
    if (!savedDetail.publishPlan(plan, inspected)) return;
    presentPlan(plan, inspected, result);
    refreshCommandAvailability();
    stateChanged.run();
  }

  private void presentPlan(
      SavedArtifactSelection.Plan plan, PlanProvenance inspected, PlanInspection.Result result) {
    var id = inspected.id();
    planPane.showPlan(id, result, planMetadata(inspected), inspected.modified());
    if (disposed || !savedDetail.isCurrent(plan)) return;
    view3d.renders().showPlan(id);
    refreshRenderNotice();
    // The default summary supplies a saved render while the live preview keeps its subject.
    if (plan.presentation() == PlanPresentation.SUMMARY) return;
    if (result.status() == PlanInspection.Status.UNVERIFIED) marks.showPlan(site.root(), id);
    else marks.clearPlan();
    preview.showPlan(site.root(), inspected, result);
    selection.select(null);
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
    if (form.readsPlanTarget()) {
      // Staging takes its source from the catalog. Plan actions can also come from an
      // inspection still on display while a different selection is being read.
      var displayed = form.usesPlan() ? displayedPlan(id) : null;
      return displayed != null
          ? new CommandTarget(site.root(), id, displayed.manifestFingerprint())
          : catalogPlanTarget(planFreshness(), id);
    }
    var version = id.equals(selectedReceiptId()) ? receiptSummary.version(id) : null;
    return new CommandTarget(site.root(), id, version);
  }

  private CommandTarget catalogPlanTarget(PlanFreshness freshness, String id) {
    return id == null ? null : new CommandTarget(site.root(), id, freshness.planVersion(id));
  }

  private PlanProvenance displayedPlan(String id) {
    var displayed = savedDetail.displayedPlan();
    return displayed != null && displayed.id().equals(id) ? displayed : null;
  }

  String inspectedPlanCommandReason(CommandForm form, String id, PlanInspection.Result result) {
    var reason = form == CommandForm.APPLY ? applyCommandReason() : null;
    return planPane.inspectedReason(form, id, result, reason);
  }

  /// Opens the diagnostic's file with the caret on the start of its range.
  void goTo(LanguageServer.Diagnostic diagnostic) {
    navigateFinding(
        DiagnosticLocation.from(diagnostic), diagnostic, null, FindingPresentation.SOURCE);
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
      LanguageServer.Diagnostic diagnostic,
      Findings.Finding finding,
      FindingPresentation presentation) {
    if (disposed) return;
    var origin = findingOrigin();
    boolean live = diagnostic != null && lsp.diagnostics().contains(diagnostic);
    editor.openFindingLocation(
        diagnostic != null && !live ? location.map(DiagnosticLocation::primary) : location,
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
    status.clearProblem("conflict-preview");
    switch (preview.conflictResult(element)) {
      case SHOWN -> {
        shownConflict = element;
        status.message(null);
        view3d.showConflict(element, preview.conflictRuns(element));
        selection.select(element);
        dock.revealPreview();
      }
      case LIMIT_EXCEEDED -> status.message("This conflict is too large to show in the preview.");
      case PENDING -> conflictReading();
      case READ_FAILED -> offerConflictRetry();
      case NOT_FOUND -> status.message("Conflict is not available in the current preview.");
      case NO_OVERLAP -> status.message("Studio found no overlapping cells in the checked design.");
      case UNAVAILABLE -> {
        if (preview.isPlanShowing())
          status.message("Show the live design to inspect this conflict.");
        else
          status.problem(
              "The engine is needed to show conflicts in the preview.",
              "engine.settings",
              Actions.get("engine.settings").name(),
              () -> run("engine.settings"));
      }
    }
  }

  private void conflictReading() {
    status.message("Reading the cells for this conflict. Try Show in view again when ready.");
  }

  private void offerConflictRetry() {
    var retry = preview.conflictRetry();
    status.problem(
        "conflict-preview",
        "Studio couldn’t read the cells for this conflict.",
        "status.retry",
        "Retry",
        () -> {
          status.clearProblem("conflict-preview");
          if (retry.getAsBoolean()) conflictReading();
        });
  }

  private void retireConflictPreview() {
    if (!preview.conflictReadFailed()) status.clearProblem("conflict-preview");
    if (shownConflict != null
        && preview.conflictResult(shownConflict) != PreviewData.ConflictResult.SHOWN) {
      shownConflict = null;
      view3d.clearConflict();
    }
  }

  private void showFindingInPreview(Findings.Finding finding) {
    if (finding != null
        && finding.cells().isEmpty()
        && PreviewData.isConflict(finding.diagnostic())) {
      for (var element : lsp.shownElements()) {
        if (ElementInspector.isConflictOn(finding.diagnostic(), element.name())) {
          marks.rememberConflictSource(finding);
          showConflict(element.name());
          return;
        }
      }
    }
    previewCommands.move(() -> marks.showFinding(finding, status::message));
  }

  /// Runs a camera move. The camera actions are available whether or not the 3D view is showing, so
  /// a move made while the pane is hidden brings the pane forward first and is never a move nobody
  /// sees.
  private void bindPreviewCommands() {
    previewCommands.bind(
        commands, recording != null && recording.diagnostic(), this::arrangementChanged);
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
    commands.bind("scene.show-finding", () -> showFindingInPreview(findings.selectedFinding()));
    shapeNavigation.bind(commands);
    view3d.onSelectionVisibilityChange(this::selectionVisibilityChanged);
    view3d.onCameraChange(camera -> refreshRestoreNotice());
    view3d.onOptionChange(this::refreshRestoreNotice);
  }

  private boolean planSelectedForPreview() {
    return selectedPlanId() != null && selection.current() == null;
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
      if (!preview.isPlan(selectedPlanId())) return null;
      if (!preview.isPlanAvailable()) return "Studio couldn't show this plan's cells.";
      if (!preview.planReason().isEmpty()) return "This plan contains no cells.";
      return previewShowing() && inPlanPreviewMode() ? "The plan is already in the preview." : null;
    }
    if (selection.current() == null) return "Select an element or plan to show in the preview.";
    var blocked = view3d.selectionFramingUnavailable();
    if (blocked != null) return blocked;
    if (view3d.selectionOutOfView() != null || view3d.selectionObstruction() != null) return null;
    return previewShowing() ? "The selection is already in view." : "The preview is hidden.";
  }

  private SelectionReveal.Target selectionRevealTarget() {
    var snapshot =
        lsp.context()
            .map(LanguageContext::snapshot)
            .map(LanguageContext.Input::selector)
            .orElse(null);
    return new SelectionReveal.Target(
        selection.current(),
        selection.file(),
        shapes.current().orElse(null),
        shapes.currentShape().orElse(null),
        snapshot,
        view3d.selectionShown());
  }

  private void retireStaleReveal() {
    var target = selectionRevealTarget();
    if (selectionReveal.retire(target)) {
      if (status.hasAction(REVEAL_SELECTION) || status.hasAction(RESTORE_REVEAL))
        status.message(null);
      arrangementChanged();
    }
    refreshRevealNotice(target);
  }

  private void selectionVisibilityChanged() {
    if (disposed) return;
    retireStaleReveal();
    var request = selectionReveal.request(selectionRevealTarget());
    if (request != null && status.hasAction(REVEAL_SELECTION)) {
      var remaining = request.remaining(view3d.selectionObstruction());
      if (remaining == null) status.message(SelectionReveal.NO_LONGER_HIDDEN);
      else noteObstruction(request, remaining);
    }
    arrangementChanged();
  }

  private SelectionReveal.InlineAction inlineRevealFor(SelectionReveal.Target target) {
    return selectionReveal.inline(target, view3d.selectionObstruction(), selectionView());
  }

  private void refreshRevealNotice(SelectionReveal.Target target) {
    if (disposed || changingRevealView) return;
    var next = inlineRevealFor(target);
    if (next == revealNotice || next instanceof SelectionReveal.Offer && next.equals(revealNotice))
      return;
    revealNotice = next;
    view3d.selectionNotice(
        next == null
            ? null
            : new View3dPane.SelectionNotice(
                next.message(), next.id(), next.label(), () -> runInlineReveal(next)));
  }

  private void refreshRestoreNotice() {
    if (disposed) return;
    var target = selectionRevealTarget();
    if (selectionReveal.restore(target) != null) refreshRevealNotice(target);
  }

  private void runInlineReveal(SelectionReveal.InlineAction expected) {
    if (disposed || changingRevealView || expected != revealNotice) return;
    if (expected instanceof SelectionReveal.Restore restore) {
      runSelectionReveal(restore, RESTORE_REVEAL);
    } else if (expected instanceof SelectionReveal.Offer offer) {
      dispatch(REVEAL_SELECTION, () -> revealOffered(offer));
    }
  }

  private String revealOffered(SelectionReveal.Offer offer) {
    // The inline link already names its settings, so it can frame and reveal in one command.
    changeRevealView(() -> {
      if (revealNotice != offer || !offer.equals(inlineRevealFor(selectionRevealTarget()))) return;
      var request = selectionReveal.framedFor(offer);
      if (request == null) request = frameSelectionReveal(offer.target(), offer.obstruction());
      if (request != null) applyReveal(request);
    });
    return null;
  }

  private String revealSelectionUnavailable() {
    var blocked = view3d.selectionFramingUnavailable();
    if (blocked != null) return blocked;
    var current = view3d.selectionObstruction();
    var request = selectionReveal.request(selectionRevealTarget());
    if (request == null)
      return current == null
          ? "Nothing hides the selection."
          : current.message() + " Use Show in view first.";
    return request.remaining(current) == null ? SelectionReveal.NO_LONGER_HIDDEN : null;
  }

  private void noteObstruction(SelectionReveal.Request request, SelectionObstruction hidden) {
    status.message(
        hidden.message(),
        REVEAL_SELECTION,
        "Reveal",
        () -> runSelectionReveal(request, REVEAL_SELECTION));
  }

  /// The link belongs to the request that produced its text, even if a later Show in view makes the
  /// same command available for a different selection.
  private void runSelectionReveal(SelectionReveal.State expected, String command) {
    if (!disposed && selectionReveal.owns(expected, selectionRevealTarget())) run(command);
  }

  private void revealSelection() {
    var request = selectionReveal.request(selectionRevealTarget());
    if (request == null) return;
    changeRevealView(() -> applyReveal(request));
  }

  private void applyReveal(SelectionReveal.Request request) {
    var hidden = request.remaining(view3d.selectionObstruction());
    if (hidden == null || !selectionReveal.take(request, selectionRevealTarget())) return;
    var before = selectionView();
    if (hidden.designHidden()) showDesignLayer(true);
    if (hidden.cut() != null) view3d.cutAbove(hidden.selection().revealCut());
    var after = selectionView();
    var restore = request.revealed(before, after);
    selectionReveal.remember(restore);
    status.message(
        restore.message(),
        restore.id(),
        restore.label(),
        () -> runSelectionReveal(restore, RESTORE_REVEAL));
  }

  private SelectionReveal.View selectionView() {
    return new SelectionReveal.View(
        view3d.camera(), view3d.cutLevel(), localScene == null || localScene.designShown());
  }

  private void showDesignLayer(boolean show) {
    if (localScene != null) localScene.showLayers(localScene.worldShown(), show);
  }

  private String restoreRevealUnavailable() {
    var restore = selectionReveal.restore(selectionRevealTarget());
    if (restore == null) return "Nothing was revealed to put back.";
    var current = selectionView();
    return restore.restore(current).equals(current)
        ? "There are no earlier view settings to restore."
        : null;
  }

  private void restoreReveal() {
    var restore = selectionReveal.restore(selectionRevealTarget());
    if (restore == null) return;
    changeRevealView(() -> applyRestore(restore));
  }

  private void applyRestore(SelectionReveal.Restore restore) {
    if (!selectionReveal.take(restore, selectionRevealTarget())) return;
    var current = selectionView();
    var prior = restore.restore(current);
    if (prior.equals(current)) return;
    if (!Objects.equals(current.cut(), prior.cut())) view3d.cutAbove(prior.cut());
    if (current.designShown() != prior.designShown()) showDesignLayer(prior.designShown());
    if (!current.camera().equals(prior.camera())) view3d.moveTo(prior.camera());
    status.result(SelectionReveal.restoredMessage(current, prior));
  }

  private void showElementInPreview() {
    var target = selectionRevealTarget();
    previewCommands.move(() -> {
      var request = frameSelectionReveal(target, null);
      if (request != null) noteObstruction(request, request.obstruction());
    });
    revealChanged();
  }

  private void revealChanged() {
    refreshRevealNotice(selectionRevealTarget());
    arrangementChanged();
  }

  private void changeRevealView(Runnable change) {
    // Keep the focused link mounted while changing the layer and cut publishes visibility.
    changingRevealView = true;
    try {
      previewCommands.move(change);
    } finally {
      changingRevealView = false;
      revealChanged();
    }
  }

  private SelectionReveal.Request frameSelectionReveal(
      SelectionReveal.Target target, SelectionObstruction offered) {
    if (!target.equals(selectionRevealTarget())) return null;
    var before = view3d.camera();
    view3d.showSelectionInView();
    var hidden = view3d.selectionObstruction();
    if (hidden == null || !target.equals(selectionRevealTarget())) return null;
    if (offered != null) hidden = hidden.remainingFrom(offered);
    if (hidden == null) return null;
    var request = new SelectionReveal.Request(target, hidden, before, view3d.camera());
    selectionReveal.remember(request);
    return request;
  }

  private void showSelectionInPreview() {
    // New elements have their own framing command. Here the selected plan owns the camera.
    if (!planSelectedForPreview()) {
      showElementInPreview();
      return;
    }
    Runnable showPlan =
        () -> {
          if (!previewShowing()) dock.revealPreview();
          previewCommands.move(() -> {
            if (!inPlanPreviewMode()) view3d.setMode(ViewMode.PLAN);
          });
        };
    var plan = selectedPlanId();
    if (preview.isPlan(plan)) showPlan.run();
    else selectStoredPlan(plan, showPlan);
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
    return designHistoryAt(focused, false);
  }

  private boolean designHistoryAt(Component focused, boolean redo) {
    if (focused == null) return false;
    if (focused instanceof javax.swing.text.JTextComponent) {
      var history = FieldHistory.at(focused);
      return history != null && history.usesDesignHistory(redo);
    }
    // Anywhere else in this window that is not a text editor: toolbar, panes, preview, Inspector.
    // Text keeps its own history, and another window's focus is not this site's design.
    var window = SwingUtilities.getWindowAncestor(this);
    return window == null || SwingUtilities.getWindowAncestor(focused) == window;
  }

  @Override
  public String historyActionName(boolean redo, Component focus) {
    if (designHistoryAt(focus, redo)) return editor.historyName(redo, true);
    var source = editor.selectedEditor();
    return source != null && source.area() == focus
        ? editor.historyName(redo, false)
        : redo ? "Redo" : "Undo";
  }

  @Override
  public String paletteActionName(StudioAction action) {
    if (action.id().equals("view.show-selection"))
      return action.name() + (planSelectedForPreview() ? ": plan" : ": selection");
    if (proposals != null
        && (action.id().equals(ProposalController.UNDO_KEEP)
            || action.id().equals(ProposalController.REDO_KEEP)))
      return proposals.keepActionName(action.id(), action.name());
    return actionName(action);
  }

  @Override
  public PaletteTargets capturePaletteTargets() {
    return proposals == null ? PaletteTargets.LIVE : proposals.captureReviewFileTarget();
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
    dispatch(id, selectedPlanId(), selectedReceiptId());
  }

  private void run(String id, String plan) {
    dispatch(id, plan, null);
  }

  private void dispatch(String id, String plan, String receipt) {
    dispatch(id, () -> commands.dispatch(id, plan, receipt));
  }

  private void dispatch(String id, Supplier<String> command) {
    if (disposed) return;
    findingFixes.commandStarted();
    if (siteActions.has(id)) {
      var reason = siteActions.unavailableReason(id);
      if (reason == null) siteActions.run(id);
      else status.message(reason);
      return;
    }
    var reason = command.get();
    if (reason != null) explainRefusal(id, reason);
    findingFixes.placementChanged();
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
    commands.bind("window.reset-layout", workspaceLayout::reset);
    commands.bind("window.resize-panes", workspaceLayout::resizeWithKeyboard);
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
    if (editor.comparing()) return "Open the working file to use its inline fix.";
    return editor.isBusy() ? "Wait for the current file operation." : null;
  }

  private void bindSolve() {
    commands.bind("solve.last-element", this::solveLastTarget, this::lastSolveUnavailable);
    commands.bind("solve.out-of-date", this::solveOutOfDate, this::solveOutOfDateUnavailable);
    commands.bind(
        "solve.for-plan",
        () -> status.runAction("solve.for-plan"),
        () -> status.hasAction("solve.for-plan") ? null : "No plan is waiting for a solve.");
    commands.bind("solve.options", this::showSolveOptions, this::solveOptionsReason);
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
    // A registered command can still explain its own refusal in the menu.
    if (solves.options() != null) return null;
    return extensions == null
        ? "The engine is not ready."
        : extensions.missingSolveOptionsReason(solves.currentReport() != null);
  }

  private void showSolveOptions() {
    var options = solves.options();
    if (options != null)
      toolbar.showSolveMenu(options.actions(), action -> runSolveOption(options, action));
  }

  private void runSolveOption(ElementSolveWorkflow.Options options, StudioAction action) {
    if (options != solves.options()) return;
    String id = action.id();
    if (Actions.has(id)) {
      MenuBars.dispatch(this, id);
      return;
    }
    findingFixes.commandStarted();
    if (options != solves.options()) return;
    var invoke = siteActions.availableInvocation(id);
    // An extension's availability callback can change selection or replace a registration.
    if (options == solves.options()) invoke.ifPresent(Runnable::run);
  }

  private void bindFiles(EditorCommands text) {
    commands.bind(
        "file.cancel-refresh",
        () -> status.runAction("file.cancel-refresh"),
        () -> files.refreshing() ? null : "No site file refresh is running.");
    commands.bind("file.open-plan", this::choosePlan);
    commands.bind(
        "file.start-from-server",
        () -> StartFromServer.show(this, preferences, mutationRuns.ownership(), openSite),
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
          selectStoredPlan(
              preferred == null ? savedArtifacts.artifacts().plans().getFirst().id() : preferred);
        },
        () -> savedArtifacts.artifacts().plans().isEmpty() ? "No saved plans in this site." : null);
    commands.bind(
        "go.newest-receipt",
        () -> openReceipt(savedArtifacts.artifacts().receipts().getFirst().id()),
        () ->
            savedArtifacts.artifacts().receipts().isEmpty()
                ? "No saved receipts in this site."
                : null);
    commands.bind(
        "go.next-finding",
        () -> findingFixes.navigate(1, inlineFinding),
        this::findingNavigationReason);
    commands.bind(
        "go.prev-finding",
        () -> findingFixes.navigate(-1, inlineFinding),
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
            savedDetail.displayedPlan() != null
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
    commands.bind(REVEAL_SELECTION, this::revealSelection, this::revealSelectionUnavailable);
    commands.bind(RESTORE_REVEAL, this::restoreReveal, this::restoreRevealUnavailable);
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
        SavedInputFailure.RETRY_SELECTION,
        () -> {
          var retry = selectionRetry();
          if (retry != null) retry.run();
        },
        () -> selectionRetry() == null ? "No saved-file selection is ready to retry." : null);
    commands.bind(
        "engine.settings",
        () -> showSettings(SettingsDialog.Page.ENGINE),
        () -> exploringSample() ? connection.demoReason() : null);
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

  private Runnable selectionRetry() {
    var panel = engineSettingsPanel();
    if (panel != null && panel.canRetrySelection()) return panel::retrySelection;
    var file = engineIssues.retrySnapshot();
    return file == null ? null : () -> chooseSnapshot(file);
  }

  private String languageProblemReason() {
    var issue = engineIssues.current();
    return issue != null && issue.problem().details() != null
        ? null
        : "No engine problem has details.";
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
            savedArtifacts.facts().snapshots().isEmpty() && acceptedSnapshotSelector() == null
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
        () ->
            recording != null && recording.diagnostic()
                ? null
                : "Recorded engine states are available in the diagnostic demo.");
  }

  private void showSnapshots() {
    var selector = acceptedSnapshotSelector();
    toolbar.showSnapshots(
        StoredInputs.choices(
            savedArtifacts.facts().snapshots(),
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
        () ->
            savedArtifacts.artifacts().plans().size() >= 2
                ? null
                : "Needs two plans in this site.");
    commands.bind(
        "plan.retry-read", () -> selectStoredPlan(selectedPlanId()), this::planReadRetryReason);
    commands.bind(
        "plan.cancel-materials",
        () -> planPane.material().cancel(),
        () ->
            savedDetail.displayedPlan() != null && planPane.material().canCancel()
                ? null
                : "No material count is running.");
    commands.bind(
        "plan.retry-materials",
        () -> planPane.material().retry(),
        () ->
            savedDetail.displayedPlan() != null && planPane.material().canRetry()
                ? null
                : "There is no material count to retry.");
    commands.bind(
        "plan.retry-renders",
        planPane::refreshRenders,
        () ->
            savedDetail.displayedPlan() != null && planPane.renders().canRetrySavedRenders()
                ? null
                : "There are no saved renders to retry.");
    commands.bind(
        "plan.stop-render",
        () -> planPane.renders().stopRender(),
        () ->
            savedDetail.displayedPlan() != null && planPane.renders().canStopRender()
                ? null
                : "No render can be stopped for the selected plan.");
    var planning = commandForms.planning();
    commands.bind("plan.again", planning::create, this::createPlanReason);
    commands.bind(CommandFlow.STAGING, commandForms::openStaging, this::stagingReason);
    commands.bind("plan.repeat", planning::repeat, this::createPlanReason);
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

  private String planReadRetryReason() {
    var displayed = savedDetail.displayedPlan();
    return displayed != null
            && displayed.id().equals(selectedPlanId())
            && !artifactReads.readingPlan()
            && planPane.retryReadAvailable()
        ? null
        : "There is no plan to read again.";
  }

  private void comparePlans(String plan) {
    var active = activeComparison();
    if (active != null) {
      if (active.dialog() != null) active.dialog().toFront();
      return;
    }
    comparison =
        site.isDemo()
            ? new PlanComparisonBrowser(null)
            : PlanComparisonBrowser.local(site.root(), () -> savedArtifacts.artifacts().plans());
    comparison.seed(null, plan);
    comparison.attachActions(this);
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
    openPlanCommand(form, new CommandTarget(site.root(), plan.id(), plan.result().version()));
  }

  private void openPlanCommand(CommandForm form, CommandTarget target) {
    if (form == CommandForm.APPLY) commandForms.reviewTarget(MutationReview.Mode.APPLY, target);
    else commandForms.openTarget(form, target);
  }

  private String createPlanReason() {
    return planDecision() instanceof PlanWorkflow.PlanDecision.Refused refused
        ? refused.reason()
        : null;
  }

  private PlanWorkflow.PlanDecision planDecision() {
    var refusal = planPreparationReason();
    if (refusal != null) return new PlanWorkflow.PlanDecision.Refused(refusal);
    // A solve is an available next action, but it terminates this request to create a plan.
    if (hasPendingSolve()) return PlanWorkflow.PlanDecision.Next.SOLVE;
    refusal =
        planFreshness()
            .createRefusal(editor.hasUnsavedDesignFiles(), startup == null || startup.trusted());
    return refusal == null
        ? PlanWorkflow.PlanDecision.Next.PROCEED
        : new PlanWorkflow.PlanDecision.Refused(refusal);
  }

  boolean proceedToPlan(BooleanSupplier current) {
    return switch (planDecision()) {
      case PlanWorkflow.PlanDecision.Next.PROCEED -> current.getAsBoolean();
      case PlanWorkflow.PlanDecision.Next.SOLVE -> {
        var elements = solves.elementsBlockingPlan();
        if (current.getAsBoolean()) showPlanSolveStep(elements);
        yield false;
      }
      case PlanWorkflow.PlanDecision.Refused refused -> {
        if (current.getAsBoolean()) status.message(refused.reason());
        yield false;
      }
    };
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
        () -> openReceipt(selectedReceiptId()),
        () ->
            selectedReceiptId() != null && receiptSummary.retryAvailable()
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
    operationCheck = new OperationVerificationCommand(operationVerification, !site.isDemo());
    commands.bind(
        OperationVerificationCommand.ID,
        () -> operationCheck.run(this),
        operationCheck::unavailableReason);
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
        this::openCheck,
        () -> site.isDemo() ? "Checking a receipt requires a site folder." : null);
    commands.bind(
        "server.servers",
        this::openServers,
        () -> exploringSample() ? "Server settings require a local site." : null);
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
      openFinishedPlan(finished, entry.planConfirmation());
    } else if (entry.operation.equals("renderAll")) {
      openRenderResult(entry.invocations);
    }
  }

  private void openFinishedPlan(PlanEvents.Finished finished, SiteState.Planned observed) {
    selectStoredPlan(finished.planId());
    // The form has closed, so warnings and cells already in place need a result here.
    int count = finished.problems().size();
    var version = observed == null ? null : observed.manifestFingerprint();
    if (count > 0)
      showPlanResult(
          finished.planId(),
          version,
          "Plan created with " + (count == 1 ? "1 finding." : count + " findings."));
    else if (!finished.findings().isEmpty())
      showPlanResult(finished.planId(), version, "Plan created. " + finished.counted());
  }

  private void openRenderResult(List<Invocation> renders) {
    var arguments = renders.getFirst().arguments();
    var said = renderFinished(renders);
    if (arguments.size() != 9) {
      status.result(said);
      return;
    }
    var id = arguments.get(2);
    showPlanResult(id, null, said);
    selectStoredPlan(
        id,
        () -> {
          view3d.setMode(ViewMode.RENDER);
          view3d.renders().selectRender(arguments.get(6), arguments.get(8));
        });
  }

  void openMatchingPlan(SiteState.Planned confirmation, SiteArtifactReads.PlanDisplay display) {
    if (disposed) return;
    var previous = confirmations.active();
    if (!confirmations.choose(confirmation)) return;
    var id = display.plan().manifest().planId();
    if (previous != confirmations.active()) {
      savedArtifacts.prefer(confirmations.active());
      savePlanConfirmation();
      // A catalog already reading the previous active choice must not replace this decision.
      if (artifactReads.scanning()) refreshArtifacts();
    }
    var plan = selectPlanForInspection(id);
    showPlanDisplay(plan, PlanOpening.REVEAL_PANE, display, null);
    showPlanResult(id, display.plan().version(), "Opened the saved plan with these inputs.");
  }

  void observeStageOrigin(CommandForm.Selection selection) {
    var freshness = planFreshness();
    var target = selection.target();
    if (!target.id().equals(freshness.stagingPlan())) return;
    var previous = confirmations.active();
    confirmations.learnOrigin(freshness.exactConfirmation(target), selection.plan());
    if (previous != confirmations.active()) savedArtifacts.prefer(confirmations.active());
    savePlanConfirmation();
  }

  private void showPlanResult(String plan, String version, String text) {
    status.result(savedArtifacts.keepResult(plan, artifactReads.generation(), version), text);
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
        file,
        server.name(),
        new SiteState.ServerFacts(server.sandbox(), server.port()),
        outcome -> {
          if (outcome == SiteServerChoice.Outcome.USED) refreshArtifacts();
          answer.accept(outcome);
        });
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
    if (siteActions.has(id)) return siteActions.unavailableReason(id);
    var refusal = commands.unavailableReason(id);
    return refusal == null && id.equals("server.check")
        ? selectedReceiptCheckRefusal(selectedReceiptId())
        : refusal;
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
    closing.request(
        () -> decideClose("Close site"),
        state ->
            dialogs.askVerificationClose(
                "Close site", "Close without saving progress", site.root(), state),
        close,
        cancelled);
  }

  private int decideClose(String title) {
    if (closeDecision != null) return closeDecision.getAsInt();
    return dialogs.askCloseSite(title, site.root(), editor.dirtyFiles(), closing.unsavedKit());
  }

  private ClosePolicy closePolicy() {
    return new ClosePolicy(
        operations.formatLocked(),
        mutationRuns.active(site.root()),
        mutationRuns.awaitingHandoff(site.root()),
        proposals.solveAcceptanceDeferred(),
        editor.isBusy() || editor.writes().pending() || proposals.changingFiles(),
        kitPanes != null && kitPanes.saving());
  }

  private void showWorldCloseBlock() {
    var local = localCommandRuns.leaseHolder(site.root());
    if (local != null) {
      String text =
          local.running()
              ? "A local command is still running, so this site can’t close yet."
              : "Studio can’t close this site until it can confirm the local command has stopped.";
      status.problem(
          "close-world", text, "view.runs", "Open run", () -> showBlockingLocalRun(local));
      return;
    }
    var holder = mutationRuns.leaseHolder(site.root());
    if (holder.isEmpty() && mutationRuns.ownership().blocked(site.root())) {
      status.problem(
          "close-world", "A command is using this site. Wait for it to finish.", null, null, null);
      return;
    }
    boolean running =
        holder
            .map(MutationRuns.Run::running)
            .orElseGet(() ->
                mutationRuns.history(site.root()).stream().anyMatch(MutationRuns.Run::running));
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

  /// Opens the local command that owns the site when quit is unavailable.
  public boolean showBlockingLocalRun() {
    var entry = localCommandRuns.leaseHolder(site.root());
    if (entry == null) return false;
    showBlockingLocalRun(entry);
    return true;
  }

  private void showBlockingLocalRun(LocalCommandRuns.Entry entry) {
    entry.openInRun();
    showFindingRun(entry);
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

  void fileDialogDisplayForTest(BiConsumer<String, DialogScaffold> display) {
    dialogs.fileDialogDisplayForTest(display);
  }

  void verificationCloseDecisionForTest(
      Function<String, DocumentDialogs.VerificationClose> decision) {
    dialogs.verificationCloseDecisionForTest(decision);
  }

  void saveFailureReporterForTest(Consumer<EditorPanel.SaveOutcome> reporter) {
    documents.saveFailureReporterForTest(reporter);
  }

  void reloadFailureReporterForTest(Consumer<EditorPanel.SaveOutcome> reporter) {
    documents.reloadFailureReporterForTest(reporter);
  }

  public void prepareQuit(Consumer<QuitCoordinator.PreparedClose> done, Runnable commit) {
    String title = "Quit Assembly Studio";
    closing.prepareQuit(
        () -> decideClose(title),
        state ->
            dialogs.askVerificationClose(title, "Quit without saving progress", site.root(), state),
        done,
        commit);
  }

  boolean inspectorPinned() {
    return workspaceLayout != null && workspaceLayout.inspectorPinned();
  }

  void pinInspector(boolean pinned) {
    workspaceLayout.pinInspector(pinned);
  }

  /// The work surface, editor or preview, that last had the keys, for Escape in the drawer.
  private String lastWork = "editor";

  private final java.beans.PropertyChangeListener noteWorkFocus =
      event -> noteWorkFocus(event.getNewValue());

  private void noteWorkFocus(Object focus) {
    if (!(focus instanceof Component owner)) return;
    findingFixes.focusChanged(owner);
    for (var id : List.of("editor", "view3d")) {
      var spec = panes.find(id);
      if (spec != null && SwingUtilities.isDescendingFrom(owner, spec.component())) lastWork = id;
    }
  }

  /// A control in the drawer can handle Escape first, for example to clear its filter. Otherwise
  /// focus returns to the last editor or preview pane, with the editor as a fallback. The drawer
  /// stays open.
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
    operationVerification.close();
    findingFixes.close();
    engineIssues.close();
    if (startup != null) startup.close();
    toolbar.closeSolveMenu();
    solves.close();
    elementRename.close();
    designFileWorkflow.close();
    closing.close();
    documents.close();
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .removePropertyChangeListener("permanentFocusOwner", noteWorkFocus);
    workspaceLayout.finishResize();
    engines.cancelDiscovery();
    serverStatus.close();
    tasks.close();
    stopArtifactUpdates();
    // Kit panes close first, so turning their extensions off doesn't ask about a closed window's
    // painting a second time.
    if (kitPanes != null) kitPanes.close();
    if (extensions != null) extensions.close();
    // While the editor, the layers and the camera still have what they show.
    workspaceLayout.close();
    presentation.close();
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
    preview.close();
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
    unsubscribeCommandRuns.run();
    unsubscribeOperations.run();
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
    if (exploringSample()) return null;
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
    return site.isDemo() ? recordedCommandLine(id) : null;
  }

  private String recordedCommandLine(String id) {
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
    return layoutStore;
  }

  Map<String, Object> layoutView() {
    return presentation.layoutView();
  }

  void applyLayoutView(Map<String, Object> state) {
    presentation.applyLayoutView(state);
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

  /// Whether Welcome opened the sample's editable source with a fixed recorded preview.
  public boolean exploringSample() {
    return recording != null && !recording.diagnostic();
  }
}
