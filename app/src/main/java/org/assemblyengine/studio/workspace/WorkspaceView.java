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
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyEvent;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.AbstractAction;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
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
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FetchSnapshot;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.view3d.ElementDiscovery;
import org.assemblyengine.studio.view3d.HandleLayer;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.RecordedScene;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TestProfile;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.assemblyengine.studio.workspace.SavedArtifactSelection.PlanPresentation;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.WindowPlacement;
import org.assemblyengine.studio.workspace.dock.WorkspaceLayout;
import org.assemblyengine.studio.workspace.dock.WorkspacePanes;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.FileNavigator;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.editor.RetainedDeclaration;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.editor.WorkPlace;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.CommandWindows;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;

/// The workspace of one site: toolbar, docked tool windows around the editor, status bar.
///
/// It is a panel, so the screenshot tests can paint it without a window. It owns the wiring between
/// the parts (the language server's changes, the editor's caret and the preview's selection) and
/// runs every action id the menus, the palette and the toolbar send it.
public final class WorkspaceView extends StudioPanel implements ActionContext {
  static BiFunction<PaneRegistry, WorkspaceView, DockHost> hostFactory = DockHost::create;

  Path blockListFile() {
    return inputs.blockListFile();
  }

  boolean hasPlanInputs() {
    return inputs.used().complete() && lsp.designCurrent();
  }

  String newestPlanId() {
    return savedArtifacts.facts().newestPlan();
  }

  PlanFreshness.CurrentDesignPlan currentDesignPlan() {
    return plans.standing().currentDesignPlan();
  }

  private static final String UNDO_DESIGN_EDIT = "edit.undo-workspace-edit";

  // How long the 3D camera rests before the tile streamer is told where it is.
  private static final int SCENE_PAUSE_MILLIS = 120;

  // How long the view rests before what it shows is remembered for the site.
  private static final int REMEMBER_PAUSE_MILLIS = 800;

  private final DemoSite site;
  private final RecordedSite recording;
  private final LayoutStore layoutStore;
  private Path lastElementDesignFile;
  private final WorkspaceEngineIssues engineIssues;
  private final StudioPreferences preferences;
  private final MutationRuns mutationRuns;
  // Null for a demo site, which remembers nothing, and for a window with no preferences to keep it
  // in.
  private final SiteMemory memory;
  private final WorkspacePresentation presentation;
  private final RememberedSelection rememberedSelection;

  private final Forms forms;
  // The engine every command of this window runs with. A demo site has none and looks for none.
  private final WorkspaceEngine engines;
  private final LocalCommandRuns localCommandRuns;
  private final LanguageServer lsp;
  // Null unless this is a local site with preferences to remember trust and context in.
  private final LanguageStartup startup;
  private final SiteInputs inputs;
  private final EngineState engineStage;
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
  private final ExtensionHost extensionHost = new HostedExtensions();
  private final JPanel extensionNotices = new StudioPanel();

  /// What docking, tools and extension modules add to this window. Each window has its own, so a
  /// second site never sees the first one's actions.
  private final SiteActions siteActions = new SiteActions();

  private final CommandBindings commands = new CommandBindings();
  private final PreviewCommands previewCommands;
  private final DrawingCommands drawingCommands;
  private final SelectionReveal selectionReveal;
  private final Selections selections;

  private JDialog languageDialog;
  private final DocumentDialogs dialogs;
  private final DocumentActions documents;
  private final WorkspaceClosing closing;
  private final SiteFileMonitor files;
  private final SiteArtifactReads artifactReads;
  private final ElementDiscovery elementDiscovery;
  private final Runnable unsubscribeWorkspace;
  private final StatusBar status = new StatusBar();
  private final WorkspaceProblems problems = new WorkspaceProblems(this, status, () -> disposed);
  // The extension session exists only once the window has finished building, after commands bind.
  private final ExtensionManagement extensionManagement =
      new ExtensionManagement(this::extensionSession, status, problems, this);
  private final ServerStatus serverStatus = new ServerStatus(this);
  private final TasksPopover tasks;
  private final EditorPanel editor;
  private final DesignFileWorkflow designFileWorkflow;
  private final Editing editing;
  private final ServerBanners banners;
  private final SiteTree tree;
  private final AllFindings findings;
  private final FindingFixPresenter findingFixes;
  private final InlineFindings inline;
  private final FindingNavigation findingNavigation;
  private final ConflictPreview conflicts;
  private final PreviewData preview;
  private final PlanPane planPane;
  private final ReceiptSummary receiptSummary;
  private final SavedArtifactCatalog savedArtifacts = new SavedArtifactCatalog();
  private final Plans plans;
  private final Runs runs;
  private Runnable unsubscribeCommandRuns = () -> {};
  private Runnable unsubscribeOperations = () -> {};

  private final View3dPane view3d;
  private final HandleLayer handles;
  private final ToolPanel tools;
  private final SolveOwnerLookup solveOwners =
      new SolveOwnerLookup(
          this::findSolveOwners,
          this::stillReads,
          this::markSolvingElements,
          this::syncNeedsSolve,
          this::announceAvailability);
  private final PendingSolves pendingSolves;
  private final ElementSolveWorkflow solves;
  private final SiteCommands siteCommands;
  private final WorkspaceToolbar toolbar;
  private final AnnotationsPanel annotations;
  // The demo's scene, or null. Closed with the window, since its meshes are direct memory.
  private RecordedScene recordedScene;
  private final LayeredScene layers;
  // The plan and finding layers draw over either scene, so a demo site gets them too.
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
  private Map<String, Integer> formVersions = Map.of();
  private final PaneRegistry panes = new PaneRegistry();
  private final RunLog runLog = new RunLog();
  private final RunPane runPane = new RunPane(runLog);
  private final DockHost dock;
  private final WorkspaceLayout workspaceLayout;
  // Closed in this order with the site, each with what runs in it.
  private final CommandWindows commandWindows = new CommandWindows();
  private final CommandWindows.Slot<JDialog> recoveryDialog =
      commandWindows.dialog(dialog -> ((RecoveryPanel) dialog.getContentPane()).close());
  private final CommandWindows.Slot<JDialog> serversDialog =
      commandWindows.dialog(dialog -> ((ServerConfigurationPanel) dialog.getContentPane()).close());
  private final CommandWindows.Slot<JDialog> formatCheckDialog =
      commandWindows.dialog(dialog -> ((FormatCheckPanel) dialog.getContentPane()).close());
  private final CommandWindows.Slot<JDialog> formatRewriteDialog =
      commandWindows.dialog(dialog -> ((FormatRewritePanel) dialog.getContentPane()).close());
  private final CommandWindows.Slot<JDialog> standalonePlanDialog =
      commandWindows.dialog(dialog -> ((PlanBrowser) dialog.getContentPane()).close());
  private JDialog elementDialog;

  public WorkspaceView(DemoSite site) {
    this(new Builder(site));
  }

  private WorkspaceView(Builder built) {
    this(
        built.site,
        built.openSite,
        built.changeTheme,
        built.onQuit,
        built.preferences,
        built.mutationRuns,
        built.commandRuns != null
            ? built.commandRuns
            : new LocalCommandRuns(built.mutationRuns.ownership()),
        built.operations,
        built.startups,
        built.engine,
        prepareSiteMemory(built.preferences, built.site, built.memory),
        built.prompts,
        built.deliveries);
  }

  /// Starts building a window on `site`. What the builder is not given, the window does without: no
  /// site opens from it, the theme changes Studio-wide, nothing is remembered, and it runs its own
  /// command records.
  public static Builder of(DemoSite site) {
    return new Builder(site);
  }

  /// What a window is built from, given by name since most windows need only a few of them.
  public static final class Builder {
    private final DemoSite site;
    private Consumer<Path> openSite = path -> {};
    private Consumer<Theme> changeTheme = StudioTheme::switchTo;
    private Runnable onQuit;
    private StudioPreferences preferences;
    private MutationRuns mutationRuns = new MutationRuns();
    private LocalCommandRuns commandRuns;
    private SessionOperations operations = new SessionOperations();
    private SiteMemory.Prepared memory;
    private LanguageStartup.Factory startups = LanguageStartup::forWorkspace;
    private WorkspaceEngine engine;
    private WorkspacePrompts prompts = WorkspacePrompts.DIALOGS;
    private WorkspaceDeliveries deliveries = WorkspaceDeliveries.IMMEDIATE;

    private Builder(DemoSite site) {
      this.site = Objects.requireNonNull(site);
    }

    /// Opens another site in place of this one.
    public Builder openSite(Consumer<Path> openSite) {
      this.openSite = Objects.requireNonNull(openSite);
      return this;
    }

    public Builder changeTheme(Consumer<Theme> changeTheme) {
      this.changeTheme = Objects.requireNonNull(changeTheme);
      return this;
    }

    /// Quits Studio, which the window's Quit command asks for.
    public Builder onQuit(Runnable onQuit) {
      this.onQuit = onQuit;
      return this;
    }

    public Builder preferences(StudioPreferences preferences) {
      this.preferences = preferences;
      return this;
    }

    /// The world changes Studio runs, which outlive the window. The window's own command runs share
    /// their ownership unless `commandRuns` gives others.
    public Builder mutationRuns(MutationRuns mutationRuns) {
      this.mutationRuns = Objects.requireNonNull(mutationRuns);
      return this;
    }

    public Builder commandRuns(LocalCommandRuns commandRuns) {
      this.commandRuns = Objects.requireNonNull(commandRuns);
      return this;
    }

    public Builder operations(SessionOperations operations) {
      this.operations = Objects.requireNonNull(operations);
      return this;
    }

    /// What the site remembered, read before the window opens. Without it the window reads it.
    public Builder memory(SiteMemory.Prepared memory) {
      this.memory = memory;
      return this;
    }

    /// Builds what starts the language service, which a test replaces with one over stand-ins.
    Builder startups(LanguageStartup.Factory startups) {
      this.startups = Objects.requireNonNull(startups);
      return this;
    }

    /// The window's engine, in place of the one found where the preferences say.
    Builder engine(WorkspaceEngine engine) {
      this.engine = engine;
      return this;
    }

    /// A test's answers to what the window asks, in place of its dialogs.
    Builder prompts(WorkspacePrompts prompts) {
      this.prompts = Objects.requireNonNull(prompts);
      return this;
    }

    /// Where a test runs what the window's reads publish.
    Builder deliveries(WorkspaceDeliveries deliveries) {
      this.deliveries = Objects.requireNonNull(deliveries);
      return this;
    }

    public WorkspaceView build() {
      return new WorkspaceView(this);
    }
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
      SiteMemory.Prepared siteMemory,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries) {
    super(new BorderLayout());
    dialogs = new DocumentDialogs(this, prompts);
    try {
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
      this.files = new SiteFileMonitor(site);
      this.artifactReads = new SiteArtifactReads(site, localCommandRuns, mutationRuns, deliveries);
      elementDiscovery = new ElementDiscovery(site.root());
      this.lsp = site.lsp();
      pendingSolves = new PendingSolves(lsp);
      solves = createElementSolves();
      tasks = createTasksPopover();
      memory = openMemory(siteMemory);
      this.engines = resolveWorkspaceEngine(engines);
      startup = createLanguageStartup(startups);
      inputs = new SiteInputs(lsp, startup, site.root());
      runs = createRuns(prompts.followUpRead());
      engineIssues = connectEngineStatus();
      banners = new ServerBanners(lsp, this::goTo, site.isDemo(), startup, this);
      editor = new EditorPanel(site, status::message, banners::bannerFor, operations);
      documents = createDocumentActions(prompts, deliveries.reloadAfterSave());
      closing = createClosing();
      configureEditorActions();
      engineStage = new EngineState(site, lsp, startup, this.engines, this::localScene);
      tree = createSiteTree(mode());
      findings = new AllFindings(site, localCommandRuns, this::openFinding, this::showFindingRun);
      preview = new PreviewData(lsp, site.isDemo());
      var worldScene = new SwitchingScene(null);
      layers = new LayeredScene(worldScene);
      view3d = createSceneView();
      configureSceneView(worldScene);
      planPane = createPlanPane();
      receiptSummary = createReceiptSummary();
      plans = createPlans();
      annotations = createAnnotations();
      marks = new SceneMarks(view3d, layers);
      conflicts = connectPreviewAndFindings();
      localScene = createLocalScene(worldScene);
      inspector = createInspector();
      rememberedSelection = createRememberedSelection();
      presentation = createPresentation(siteMemory);
      handles = createDesignHandles();
      tools = bindDrawingFiles(createDrawingTools());
      shapeDrawing = createShapeDrawing();
      connectDrawingAndInspector();
      messages = createDesignMessages();
      inline = new InlineFindings(editor, lsp, findings, messages, this::run, this::openFinding);
      selectionReveal = connectInspectorMessagesAndSelection();
      proposals = createReview();
      agent = createAgent(mode());
      designFileWorkflow = createDesignFiles(prompts);
      dock = createDock();
      findingNavigation = createFindingNavigation();
      findingFixes = createFindingFixes();
      workspaceLayout = createWorkspaceLayout();
      previewCommands = new PreviewCommands(view3d, dock, memory);
      drawingCommands = new DrawingCommands(tools, shapes, shapeDrawing);
      selections = createSelections();
      editing = createEditing(prompts.renameDialog());
      siteCommands = createSiteCommands();
      forms = createForms();
      toolbar = createToolbar(mode());
      unsubscribeWorkspace = mountAndObserveWorkspace();
      extensions = createLocalExtensions();
      startWorkspace();
    } catch (RuntimeException | Error failure) {
      releaseAfterFailedStart(failure);
      throw failure;
    }
  }

  /// A window that stops partway through construction is never shown or disposed by its caller, so
  /// it releases what it had already opened (the language session, a render thread, file watchers)
  /// in the usual order, and reports the failure that stopped it.
  private void releaseAfterFailedStart(Throwable failure) {
    disposed = true;
    try {
      teardown().run();
    } catch (RuntimeException closing) {
      failure.addSuppressed(closing);
    }
  }

  private FindingNavigation createFindingNavigation() {
    var arrival =
        new FindingArrival(
            editor,
            lsp,
            status,
            marks,
            dock,
            inline,
            selection,
            this::returnToDesign,
            this::actionWindow);
    return new FindingNavigation(editor, lsp, findings, this::workPlace, arrival);
  }

  private WorkspaceLayout createWorkspaceLayout() {
    var layout = new WorkspaceLayout(layoutStore, panes, dock, status);
    layout.onPinChoice(this::inspectorPinChosen);
    return layout;
  }

  private RememberedSelection createRememberedSelection() {
    return new RememberedSelection(editor, lsp, selection, inspector, shapeNavigation);
  }

  private SiteMemory openMemory(SiteMemory.Prepared prepared) {
    return prepared == null ? null : SiteMemory.open(prepared, REMEMBER_PAUSE_MILLIS, this, status);
  }

  /// The owners of the commands that edit the design as a whole. Only the window holds them
  /// together.
  private record Editing(DesignReplay replay, ElementRenameWorkflow rename) {}

  private Editing createEditing(Consumer<DialogScaffold> renameDialog) {
    var replay =
        new DesignReplay(
            editor, annotations, inspector, messages, status, this::refreshCommandAvailability);
    var rename =
        new ElementRenameWorkflow(
            site, selection, editor, proposals, this::agentWriting, operations, renameDialog);
    return new Editing(replay, rename);
  }

  private HostShapeDrawing createShapeDrawing() {
    return new HostShapeDrawing(tools, shapes, inspector, this::shapeEditRefusal, this::levelReach);
  }

  private WorkspacePresentation createPresentation(SiteMemory.Prepared prepared) {
    return new WorkspacePresentation(
        memory,
        prepared == null ? SiteState.Tabs.NONE : prepared.restorable(),
        editor,
        rememberedSelection,
        new PreviewPresentation(view3d, localScene, marks, layers));
  }

  private WorkspaceToolbar.Mode mode() {
    return site.isDemo() ? WorkspaceToolbar.Mode.RECORDED_DEMO : WorkspaceToolbar.Mode.LOCAL;
  }

  /// The owners of the commands that act on the site. Only the window holds them together.
  private record SiteCommands(
      SolveAvailability solveAvailability,
      SolveCommands solve,
      SolveOptions solveOptions,
      SnapshotChoice snapshots,
      EngineProblems engineProblems,
      ServerCommands servers) {}

  /// Built before the toolbar, which asks about these commands as it is made.
  private SiteCommands createSiteCommands() {
    var solveAvailability =
        new SolveAvailability(
            lsp,
            solves,
            selection,
            solveOwners,
            () -> extensions,
            this::solveEngine,
            this::agentWriting);
    var solve =
        new SolveCommands(
            site,
            solves,
            solveAvailability,
            () -> extensions,
            engines,
            proposals,
            status,
            new SolveUpdates());
    var solveOptions =
        new SolveOptions(
            solves::options,
            solveAvailability::missingOptionsReason,
            new ToolbarSolveMenu(),
            siteActions,
            id -> MenuBars.dispatch(this, id),
            findingFixes::commandStarted);
    var snapshots =
        new SnapshotChoice(
            lsp,
            startup,
            engineIssues,
            savedArtifacts,
            inputs,
            new ToolbarSnapshotChip(),
            problems,
            this,
            this::snapshotSettled);
    var serverChoice =
        new SiteServerChoice(
            memory,
            site.root(),
            task -> Thread.ofVirtual().name("studio-use-server").start(task),
            SwingUtilities::invokeLater);
    var servers =
        new ServerCommands(
            site,
            exploringSample(),
            preferences,
            serverChoice,
            serversDialog,
            this,
            this,
            this::refreshArtifacts);
    var engineProblems =
        new EngineProblems(
            engineIssues, status, problems, this, snapshots::choose, this::engineSettingsPanel);
    return new SiteCommands(
        solveAvailability, solve, solveOptions, snapshots, engineProblems, servers);
  }

  /// The toolbar's world snapshot chip. The toolbar is built after the commands are bound.
  private final class ToolbarSnapshotChip implements SnapshotChoice.Chip {
    @Override
    public void show(String selector, StoredInputs.Stored file, boolean hasSaved, boolean loading) {
      toolbar.snapshot(selector, file, hasSaved, loading);
    }

    @Override
    public void offer(
        List<StoredInputs.Stored> files, String selector, Consumer<StoredInputs.Stored> use) {
      toolbar.showSnapshots(files, selector, use);
    }
  }

  /// What the window updates as a solve chooses its target.
  private final class SolveUpdates implements SolveCommands.Updates {
    @Override
    public void choosing() {
      rememberedSelection.supersede();
      returnToDesign();
    }

    @Override
    public void chosen() {
      inspector.showElementTab();
      syncNeedsSolve();
    }

    @Override
    public void cancelled() {
      refreshExtensionAvailability();
    }
  }

  /// The toolbar's Solve options menu. The toolbar is built after the commands are bound.
  private final class ToolbarSolveMenu implements SolveOptions.Menu {
    @Override
    public boolean ready() {
      return toolbar != null;
    }

    @Override
    public void show(
        List<StudioAction> actions, BooleanSupplier current, Consumer<StudioAction> choose) {
      toolbar.showSolveMenu(actions, current, choose);
    }
  }

  /// The owners of what a pick does to the shared selection, of showing it in the preview and of
  /// acting at an address in it. Only the window holds them together.
  private record Selections(
      SourceSelection source, PreviewSelection preview, AddressActions addresses) {}

  private Selections createSelections() {
    var source =
        new SourceSelection(
            editor,
            lsp,
            selection,
            rememberedSelection,
            tree,
            inspector,
            view3d,
            preview,
            this::returnToDesign,
            status);
    var inPreview =
        new PreviewSelection(
            selection, plans.display(), preview, view3d, dock, previewCommands, selectionReveal);
    var addresses =
        new AddressActions(
            selection,
            inspector,
            shapes,
            shapeNavigation,
            () -> dock.focusPane("inspector"),
            source::reveal,
            this::returnToDesign,
            this);
    return new Selections(source, inPreview, addresses);
  }

  /// The owners of the command forms and of requests to make a plan, which opens its form through
  /// them. Only the window holds them together.
  private record Forms(
      FormSlots slots,
      WorldChangeReview review,
      LocalCommandForms local,
      PlanForm plan,
      PlanWorkflow planning,
      PlanStaging staging) {
    /// Ends the plan requests before the forms they open, then the reads still to arrive, then the
    /// review, then every form in [CommandForm] order.
    void close() {
      planning.close();
      staging.close();
      slots.closeReads();
      review.close();
      slots.close();
    }
  }

  /// Built after the plan and site command owners the forms use, and before the commands bind.
  private Forms createForms() {
    var slots =
        new FormSlots(
            CommandFormReads.forSite(site, preferences, memory, localScene == null, problems),
            status,
            this::inspectedPlanReason,
            plans.display()::open);
    var review =
        new WorldChangeReview(
            slots, site.root(), preferences, mutationRuns, engines, this, this::connectReview);
    var local =
        new LocalCommandForms(
            slots,
            site.root(),
            preferences,
            localCommandRuns,
            engines,
            memory,
            localScene,
            this,
            new LocalFormConnection());
    var plan =
        new PlanForm(
            slots, site.root(), localCommandRuns, engines, this, this, this::commandResultAction);
    var planning =
        new PlanWorkflow(
            lsp,
            pendingSolves,
            editor,
            inputs,
            plans.standing(),
            siteCommands.solve(),
            plans.finished(),
            plan,
            status,
            new PlanCommandAnswers());
    var staging =
        new PlanStaging(
            plan,
            plans.standing(),
            plans.confirmed(),
            plans.finished(),
            localCommandRuns,
            site.root(),
            this,
            planning::submitted);
    return new Forms(slots, review, local, plan, planning, staging);
  }

  /// What an Apply or Roll back review reads from the site and where it reports.
  private void connectReview(MutationPanel panel) {
    panel.useCommandRuns(localCommandRuns);
    panel.serverInputs().rememberIn(memory);
    panel.onServerRecovery(siteCommands.servers()::recover);
    panel.onOpenReceipt(plans.display()::openReceipt);
    panel.planConfirmation(plans.standing()::confirmation);
    panel.planNotice(plans.standing()::applyNotice);
    // The same date and source label as the receipt list gives.
    panel.receiptDate(savedArtifacts::date);
    panel.siteUses(inputs::used);
    panel.onCompleted(runs.verification()::completed);
    panel.attachActions(this, runs.check());
  }

  /// What a new Render, Note, Check, Dry run or Fetch window is given by the window.
  private final class LocalFormConnection implements LocalCommandForms.Connection {
    @Override
    public void connect(CommandForm form, JDialog dialog) {
      attachCommandActions(dialog);
      var panel = (LocalCommandPanel) dialog.getContentPane();
      if (form == CommandForm.RENDER)
        panel.bindResultAction(WorkspaceView.this::commandResultAction);
      if (form == CommandForm.FETCH) panel.snapshotInUse(inputs::usesSnapshot);
    }

    @Override
    public void message(String text) {
      status.message(text);
    }
  }

  /// Why a form can't act on the plan its read inspected, which the Plan pane's evidence decides.
  private String inspectedPlanReason(CommandForm form, String id, PlanInspection.Result result) {
    var reason = form == CommandForm.APPLY ? applyCommandReason() : null;
    return planPane.inspectedReason(form, id, result, reason);
  }

  /// Built after the review and the agent, whose work a new file must not join.
  private DesignFileWorkflow createDesignFiles(WorkspacePrompts prompts) {
    var workflow =
        new DesignFileWorkflow(
            site,
            editor,
            tree,
            elementDiscovery,
            proposals,
            plans.savedFiles(),
            status,
            this,
            view3d::surface,
            new DesignFileCoordination(),
            prompts);
    if (!site.isDemo())
      messages.onNewDesignFile(
          workflow::moveToNew, file -> site.designFiles().contains(file), workflow::moveToExisting);
    return workflow;
  }

  /// What the window answers and follows for the design file workflow.
  private final class DesignFileCoordination implements DesignFileWorkflow.Coordination {
    @Override
    public boolean agentWriting() {
      return WorkspaceView.this.agentWriting();
    }

    @Override
    public void written(SiteDiskChange change) {
      reviewedSiteChanged(change);
    }

    @Override
    public void elementMoved() {
      noteNewElements();
    }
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
    siteCommands.solve().bind(commands);
    siteCommands.solveOptions().bind(commands);
    ReviewCommands.bind(commands, proposals, agent);
    bindPlans();
    bindRuns();
    bindServerCommands();
    commands.verifyCoverage();
  }

  private DocumentActions createDocumentActions(
      WorkspacePrompts prompts, Consumer<Runnable> reloadAfterSave) {
    return new DocumentActions(
        site.root(), editor, dialogs, problems, status, this::run, prompts, reloadAfterSave);
  }

  private WorkspaceClosing createClosing() {
    return new WorkspaceClosing(
        documents,
        dialogs,
        site.root(),
        editor,
        () -> kitPanes,
        operations,
        runs.verification(),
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

  /// What the site remembers, read before the window opens, or null where nothing is remembered.
  private static SiteMemory.Prepared prepareSiteMemory(
      StudioPreferences preferences, DemoSite site, SiteMemory.Prepared prepared) {
    if (preferences == null || site.isDemo()) return null;
    return prepared == null
        ? SiteMemory.prepare(preferences.siteStatesDirectory(), site.root())
        : prepared;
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
            element -> selections.source().pickInTree(element),
            declaration -> selections.source().pickInTree(declaration),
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
    connectRenderActions();
  }

  private PlanPane createPlanPane() {
    var pane = new PlanPane(site.root(), this::renderPlan);
    pane.attachActions(this);
    pane.planFindings(
        (id, version) -> savedArtifacts.findings(id, version, localCommandRuns, site.root()));
    pane.world((id, version) -> savedArtifacts.planWorld(id, version, inputs.used()));
    pane.records.applicable(id -> plans.standing().applicable(id));
    pane.records.onSelection(id -> plans.display().openInPlace(id), this::openReceipt);
    pane.renders()
        .onOpen((view, image) ->
            previewCommands.move(() -> {
              view3d.setMode(ViewMode.RENDER);
              view3d.renders().selectRender(view, image);
            }));
    pane.onApply(id -> run("server.apply", id));
    pane.applied(savedArtifacts::applyReceipt);
    pane.stoppedPartway(savedArtifacts::stoppedPartway);
    pane.onRollBack(id -> {
      var receipt = savedArtifacts.applyReceipt(id);
      if (receipt != null) receiptCommand(receipt, "server.rollback");
    });
    pane.designEmpty(() -> lsp.designCurrent() && lsp.elements().isEmpty());
    pane.material().onStateChanged(() -> stateChanged.run());
    return pane;
  }

  /// The owners of saved plans and receipts. Only the window holds them together.
  private record Plans(
      PlanStanding standing,
      SavedPlanDisplay display,
      SavedFileRefresh savedFiles,
      PlanNotices notices,
      PlanComparison comparison,
      ConfirmedPlan confirmed,
      FinishedPlans finished,
      ExtensionReceipts extensionReceipts) {}

  private Plans createPlans() {
    var answers = new PlanCommandAnswers();
    var detail = new SavedArtifactSelection();
    var confirmations = new PlanConfirmations(memory == null ? null : memory.saved().planned());
    var standing =
        new PlanStanding(
            site.root(),
            savedArtifacts,
            inputs,
            pendingSolves,
            editor::hasUnsavedDesignFiles,
            detail,
            artifactReads::readingPlan,
            planPane,
            answers);
    var display =
        new SavedPlanDisplay(
            detail,
            artifactReads,
            standing,
            savedArtifacts,
            planPane,
            receiptSummary,
            problems,
            new PlanDetailUpdates());
    var savedFiles =
        new SavedFileRefresh(
            site,
            artifactReads,
            savedArtifacts,
            confirmations,
            memory,
            inputs,
            files,
            problems,
            new SavedFileUpdates());
    var notices =
        new PlanNotices(
            site.isDemo(),
            standing,
            display,
            planPane,
            preview,
            view3d,
            this::configuredServer,
            answers);
    var comparison =
        new PlanComparison(
            site, savedArtifacts, this, this, this::openComparedPlan, this::comparedPlanReason);
    var confirmed =
        new ConfirmedPlan(
            confirmations, memory, savedArtifacts, artifactReads, savedFiles, standing);
    var finished =
        new FinishedPlans(
            confirmed,
            display,
            savedArtifacts,
            artifactReads,
            status,
            (view, image) -> {
              view3d.setMode(ViewMode.RENDER);
              view3d.renders().selectRender(view, image);
            },
            this::focusFinishedPlan);
    var extensionReceipts =
        new ExtensionReceipts(
            site.root(), engines, memory, preferences, savedArtifacts, display::openReceipt);
    return new Plans(
        standing, display, savedFiles, notices, comparison, confirmed, finished, extensionReceipts);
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

  private AnnotationsPanel createAnnotations() {
    var panel = new AnnotationsPanel(site, layers.annotations(), view3d, this);
    panel.onChanged(() -> stateChanged.run());
    new AnnotationLinks(selection, lsp, this::inspectorMembers, () -> inspector.currentAddress())
        .connect(panel, shapes);
    panel.onHistory((name, replay) ->
        editor.rememberHistory(
            name, List.of(Annotations.file(Path.of(""))), replay, () -> {}, null));
    return panel;
  }

  /// The Inspector is built after the annotations panel, so its reply is read when a note is
  /// placed.
  private ElementInspector.MemberSelection inspectorMembers() {
    var selected = inspector.currentMembers();
    return selected == null ? inspector.formMembers() : selected;
  }

  /// The preview's conflict drawing follows each preview change, so it is made here.
  private ConflictPreview connectPreviewAndFindings() {
    // The dock is built later; a conflict is only shown once the window is running.
    var conflicts =
        new ConflictPreview(
            status, preview, view3d, selection, () -> dock.revealPreview(), this::run);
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
      conflicts.previewChanged();
    });

    findings.onShown(shown -> {
      marks.findingsShown(shown);
      agentFindings = shown;
    });
    findings.onFindingSelected(marks::findingSelected);
    findings.onShowInView(this::showFindingInPreview);
    marks.onSelect(findings::select);
    return conflicts;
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
        if (element.isPresent() || !keepSelection)
          selections.source().pickInPreview(element.orElse(null));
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
    if (site.isDemo()) return null;
    var scene =
        new LocalScene(
            site.root(),
            lsp,
            AssetArchiveStore.forSite(preferences, site.root(), site.name()),
            GameAssets.in(preferences == null ? null : preferences.directory()),
            view3d,
            worldScene,
            LocalScene.Streamers.over(lsp),
            SCENE_PAUSE_MILLIS);
    connectLocalScene(scene);
    return scene;
  }

  private void connectLocalScene(LocalScene scene) {
    annotations.picker(scene::annotationAt);
    scene.attachActions(this);
    scene.onOpening(status::siteOpening);
    status.onCancelLoading("scene.cancel-loading", () -> run("scene.cancel-loading"));
    // The preview says how loading goes; the status bar takes over only while it is hidden.
    view3d.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0)
        status.previewHidden(!view3d.isShowing());
    });
    status.previewHidden(!view3d.isShowing());
    scene.bindSetup(
        () -> startup == null || startup.trusted(),
        () -> startup != null && startup.choosingSnapshot(),
        () -> run("language.trust"),
        () -> run("language.choose-engine"),
        () -> run("server.fetch-world"));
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

  private ToolPanel bindDrawingFiles(ToolPanel tools) {
    tools.watchDrawingEscape(this);
    tools.openDesignFile(editor::open);
    tools.openDesignFileForDrawing(editor::openForDrawing);
    tools.designFiles(site::designFiles);
    return tools;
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
    tools.onDrawingOpened(this::returnToDesign);
    tools.workspaceSelection(selection);
    tools.onSelectElement((element, position) -> {
      var file = Path.of(element.file().orElseThrow());
      editor.open(
          file, Math.toIntExact(position.line() + 1), Math.toIntExact(position.character() + 1));
      returnToDesign();
      selection.select(element.id(), file, ElementSelection.Origin.PICKED);
    });
    if (localScene != null) {
      localScene.onTilesChanged(() -> {
        if (serverStatus.showingWorldTiles())
          serverStatus.updateWorldTiles(engineStage.completedWorldTiles());
        tools.layer().terrainChanged();
      });
      tools
          .layer()
          .terrain(() -> localScene.streamer().map(TileStreamer::meshes).orElseGet(List::of));
    }
    tools.externalJobs(
        this::hasExtensionJobs,
        () -> extensions == null ? null : extensions.activeJob(),
        this::cancelExtensionJobs);
    tools.externalJobWaits(() -> siteCommands.solveAvailability().waitingForCheck());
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

  private SelectionReveal connectInspectorMessagesAndSelection() {
    messages.onShowFinding(this::showFindingInPreview);
    messages.onSnapshotWorld(
        this::siteSnapshotWorld,
        () -> unavailableReason("server.fetch-world") == null,
        () -> run("server.fetch-world"));
    inspector.onMemberWritten(this::memberWritten);
    inspector.onHeldSubjectChanged(() -> {
      clearHeldSubject();
      notifyCommandAvailability();
    });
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
      inline.sync();
      // A newly loaded Inspector message may have selected its own setting after the rebuild.
      if (selected != null) shapeNavigation.restoreReviewAddress();
      // The Inspector reports its first, empty members while the window is still being built.
      if (selected != null) selections.addresses().membersLoaded(selected);
    });
    shapes.listen(shapeNavigation::shapesChanged);
    return createSelectionReveal();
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
    var restored = runs.verification().restorePending();
    if (startup != null) startup.bindSavedOperation(restored, runs.verification()::stagedSnapshot);
    plans.comparison().bind(siteActions);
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
    if (dock instanceof DeskHooks desk) desk.configureToolbar(toolbar);
    toolbar.onDrawingToolsChanged(this::syncDesignState);
    view3d.previewTools(
        dock instanceof DeskHooks desk ? desk.previewTools(toolbar) : toolbar.previewTools());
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
        ? new ExtensionWorkspace(
            site.root(), preferences.directory(), selection, lsp, extensionHost)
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
    unsubscribeCommandRuns = runs.following().watch();
    unsubscribeOperations =
        operations.onAvailabilityChanged(() -> {
          if (disposed) return;
          proposals.fileOperationsChanged();
          for (var listener : List.copyOf(availabilityListeners)) listener.run();
        });
    files.watch(
        proposals::designFileChanged,
        paths -> plans.savedFiles().invalidate(paths),
        this::siteFilesChanged,
        this::artifactWatchFailed);
    refreshArtifacts();
  }

  void stopWatchingSiteForTest() {
    files.stopWatching();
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
    var used = inputs.used();
    var file = editor.currentFile();
    return new AgentContext(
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
      inline.sync();
    });
    selection.onChange(this::showSelectedElement);
    selection.onChange(
        name -> tree.selectElement(name, name == null ? editor.currentFile() : selection.file()));
    selections.source().link(localScene);
    selection.forExtension(lsp).listen(unused -> syncNeedsSolve());
  }

  private void showSelectedElement(String name) {
    selectionReveal.selectionChanged();
    shapeNavigation.elementSelected(name);
    rememberedSelection.selected(name);
    presentation.changed();
    // A held Inspector keeps its element's shapes and solve owners until it shows another.
    if (inspector.following()) clearHeldSubject();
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

  private void clearHeldSubject() {
    clearSolveOwners();
    shapes.clear();
  }

  /// The title of the window around this workspace: the site, then the file being edited.
  public String title() {
    var file = editor.currentFile();
    return site.name() + (file == null ? "" : " · " + file);
  }

  /// Starts keyboard focus in the editor, not on the first button of the toolbar.
  boolean focusEditor() {
    return editor.focusText();
  }

  @Override
  public Window actionWindow() {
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
      case "view.pin-inspector" -> inspectorPinOn();
      case "view.inspector-follow" -> inspector.following();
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

  // The parts built before the finding navigator take these, so they reach it once it exists.
  private void openFinding(Findings.Finding finding) {
    findingNavigation.open(finding);
  }

  private void goToFindingSource(Findings.Finding finding) {
    findingNavigation.openSource(finding);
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

  void goToElement(LanguageServer.Element element) {
    selections.source().goTo(element);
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
  private boolean agentWriting() {
    return proposals != null && proposals.agentOwnsDisk() || agent != null && agent.turnRunning();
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
            "Studio couldn’t load the recorded preview.", 0, 0, failure.toString(), null, retry));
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

  private void noteNewElements() {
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
    plans.savedFiles().followUsedSnapshot();
    selectionReveal.selectionChanged();
    // Notes on a renamed or removed element are labelled as soon as the design says so.
    annotations.elementsChanged();
    if (localScene != null) localScene.reconcile();
    noteNewElements();
    editor.refresh(rememberedSelection.canFollowCaretOnRefresh());
    tree.refresh();
    findings.refresh();
    inline.sync();
    preview.refresh();
    rememberedSelection.restoreElement();
    inspector.refreshFromLanguage();
    syncNeedsSolve();
    messages.refresh();
    fillStatus();
    // A fetch's status line says whether the site uses the snapshot it saved.
    forms.local().refreshFetchSummary();
    proposals.languageChanged();
    refreshCommandAvailability();
    revalidate();
    repaint();
    forms.planning().languageChanged();
    stateChanged.run();
  }

  /// What the window answers about its commands for the plan owners, since command availability is
  /// the window's job.
  private final class PlanCommandAnswers
      implements PlanStanding.Commands, PlanNotices.Commands, PlanWorkflow.Preparation {
    @Override
    public String planPreparationReason() {
      return WorkspaceView.this.planPreparationReason();
    }

    @Override
    public String toolbarStep() {
      return toolbarCommands().stream().findFirst().orElse(null);
    }

    @Override
    public String unavailableReason(String id) {
      return WorkspaceView.this.unavailableReason(id);
    }

    @Override
    public boolean primaryCommand(String id) {
      return WorkspaceView.this.primaryCommand(id);
    }

    @Override
    public String applyBlocked() {
      return applyCommandReason();
    }
  }

  /// What the window updates as the Plan pane's detail changes.
  private final class PlanDetailUpdates implements SavedPlanDisplay.Updates {
    @Override
    public void presented(
        SavedArtifactSelection.Plan plan, PlanProvenance inspected, PlanInspection.Result result) {
      planPresented(plan, inspected, result);
    }

    @Override
    public void left() {
      planLeft();
    }

    @Override
    public void reveal() {
      dock.showPane("plan");
    }

    @Override
    public void chosen() {
      notifyCommandAvailability();
    }

    @Override
    public void shown() {
      refreshCommandAvailability();
      stateChanged.run();
    }

    @Override
    public void receiptActions() {
      refreshReceiptActions();
    }

    @Override
    public void receiptShown() {
      notifyCommandAvailability();
      stateChanged.run();
    }
  }

  /// What the window updates as the saved-file catalog changes.
  private final class SavedFileUpdates implements SavedFileRefresh.Updates {
    @Override
    public void reading() {
      if (extensions != null && lsp instanceof LanguageServerSession session)
        session.designChanged();
    }

    @Override
    public void published(
        SiteArtifactReads.Catalog state, SavedArtifactCatalog.Published published) {
      catalogPublished(state, published);
    }

    @Override
    public void availabilityChanged() {
      refreshCommandAvailability();
    }

    @Override
    public void tickRead() {
      messages.refresh();
      refreshCommandAvailability();
    }

    @Override
    public void stateChanged() {
      WorkspaceView.this.stateChanged.run();
    }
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
      var reason = siteCommands.solveAvailability().blockedReason(solves.currentReport(), null);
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
    public Registration showProposalOverlay(Viewport.Overlay overlay) {
      return view3d.showProposalOverlay(overlay);
    }

    @Override
    public void revealProposalOverlay(View3dPane.ProposalSlices slices) {
      if (disposed) return;
      dock.showPane("camera");
      returnToDesign();
      view3d.revealProposalOverlay(slices);
    }

    @Override
    public LanguageServer openReviewEngine(LanguageContext context) {
      if (disposed || !EngineReadiness.accepts(lsp.state())) return null;
      return engines
          .current()
          .map(engine ->
              new LiveLanguageServer(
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

  /// Focus outside every pane after a form closes is where the window put it, not a place the
  /// builder chose, so the plan that form made takes it.
  private void focusFinishedPlan() {
    if (disposed) return;
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (owner != null
        && SwingUtilities.getWindowAncestor(owner) != SwingUtilities.getWindowAncestor(this))
      return;
    if (dock.paneContaining(owner) == null) dock.focusPane("plan");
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
    var plan = plans.standing().catalogUse(freshness, freshness.facts().newestPlan());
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

  private CommandFlow commandFlow(boolean designErrors) {
    var design =
        editor.hasUnsavedDesignFiles()
            ? CommandFlow.Design.EDITED
            : noAuthoredElements() ? CommandFlow.Design.EMPTY : CommandFlow.Design.SAVED;
    return new CommandFlow(savedArtifacts.facts(), inputs.used(), activity(designErrors), design);
  }

  private CommandFlow.Activity activity(boolean designErrors) {
    if (!savedArtifacts.loaded() || editor.restoring() || editor.opening())
      return CommandFlow.Activity.OPENING;
    if (agent != null && agent.turnRunning()) return CommandFlow.Activity.AGENT_TURN;
    if (proposals != null && proposals.isOpen()) return CommandFlow.Activity.REVIEW;
    if (pendingSolves.any()) return CommandFlow.Activity.PENDING_SOLVE;
    return designErrors ? CommandFlow.Activity.DESIGN_ERRORS : CommandFlow.Activity.READY;
  }

  private List<String> nextCommands() {
    var next = commandFlow(PlanSource.hasErrors(lsp)).next();
    if (!next.contains(CommandFlow.RENDER)) return next;
    var freshness = planFreshness();
    var plan = plans.standing().catalogUse(freshness, freshness.facts().newestPlan());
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

  /// The component that owns the selected element, or empty when none is selected.
  private String selectedComponent() {
    if (selection.current() == null) return "";
    for (var element : lsp.elements())
      if (selection.current().equals(element.name())) return element.component();
    return "";
  }

  private ToolSession.LevelReach levelReach(String member, int row, String field) {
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
    solveOwners.clear();
  }

  /// A selection with a solve of its own, or on a demo site, needs no solving element.
  private void syncSolveOwners(ElementInspector.MemberSelection selected) {
    solveOwners.follow(
        site.isDemo() || selected == null || !selected.members().solved().isEmpty()
            ? null
            : new SolveOwnerLookup.Lookup(
                selected.members().element().name(),
                Path.of(selected.target().path()),
                selected.members().retained().snapshot()));
  }

  private boolean stillReads(String snapshot) {
    return lsp.elementsSnapshot().filter(snapshot::equals).isPresent();
  }

  private void markSolvingElements(boolean withoutOwnSolve, List<String> names) {
    view3d.solvingElements(withoutOwnSolve, names);
  }

  private void announceAvailability() {
    for (var listener : List.copyOf(availabilityListeners)) listener.run();
  }

  private CompletableFuture<List<LanguageServer.Element>> findSolveOwners(
      SolveOwnerLookup.Lookup lookup) {
    var declaration = RetainedDeclaration.find(lsp, lookup.element(), lookup.file());
    return declaration == null
        ? null
        : SolveOwners.find(site.root(), lsp, declaration.element(), lookup.snapshot());
  }

  private void goToSolvingElement() {
    var owners = solveOwners.owners();
    if (owners.size() == 1) goToElement(owners.getFirst());
    else if (elementDialog != null && elementDialog.isDisplayable()) elementDialog.toFront();
    else elementDialog = ElementNavigator.open(this, owners, this::goToElement, this);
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
    var availability = siteCommands.solveAvailability();
    toolbar.solveStatus(
        solve,
        availability.blockedReason(report, recall),
        availability.waitingForCheck(),
        recall == null ? null : recall.name());
    if (localScene != null) localScene.solveStatus(solve);
    view3d.cellRoleNames(
        extensions == null ? Map.of() : extensions.cellRoleNames(selectedComponent()));
  }

  private ElementSolveWorkflow createElementSolves() {
    return new ElementSolveWorkflow(
        lsp, pendingSolves, selection, siteActions, () -> extensions, this::agentWriting);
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

  private ExtensionWorkspace.SolveEngine solveEngine() {
    return switch (engineState()) {
      case STARTING, SLOW_START -> ExtensionWorkspace.SolveEngine.STARTING;
      case READY, CHECKING -> ExtensionWorkspace.SolveEngine.READY;
      default -> ExtensionWorkspace.SolveEngine.UNAVAILABLE;
    };
  }

  /// Loader refusals persist above the workspace instead of disappearing with status messages.
  private void showExtensionNotices(List<? extends JComponent> notices) {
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
    if (form == CommandForm.APPLY)
      reason = plans.standing().catalogApplyReason(freshness, plan, reason);
    if (reason == null) openPlanCommand(form, catalogPlanTarget(freshness, plan));
    return reason;
  }

  /// Whether the site uses the stored world snapshot of this digest, by the same account as the
  /// plan summary and the toolbar give.
  boolean usesSnapshot(String digest) {
    return inputs.usesSnapshot(digest);
  }

  String planConfirmation(String plan) {
    return plans.standing().confirmation(plan);
  }

  /// Why the plan `plan` is out of date, as its row, summary and render say it, or an empty text.
  String planOutOfDateSentence(String plan) {
    return plans.standing().outOfDateSentence(plan);
  }

  String applyPlanNotice(CommandTarget target) {
    return plans.standing().applyNotice(target);
  }

  /// Says in the plan summary which snapshot the plan was made from, and that the site uses another
  /// snapshot or block list now when it does. It is said again whenever what the site uses changes,
  /// since a fetch moves the site on while the plan stays on show.
  private void showPlanSnapshot() {
    // Every change of what the site uses comes through here, and an Apply review made before it
    // says what was so then.
    if (forms.review().panel() != null) forms.review().panel().siteInputsMayHaveChanged();
    plans.notices().snapshot();
  }

  AgentPanel agentPanelForTest() {
    return agent;
  }

  CommandFlow.Inputs usedInputsForTest() {
    return inputs.used();
  }

  PlanFreshness planFreshness() {
    return plans.standing().freshness();
  }

  /// Why Apply can't run at all, for any plan, or null.
  private String applyCommandReason() {
    return engines.current().isEmpty()
        ? "Choose an engine first."
        : unavailableReason("server.apply");
  }

  private void updateToolbarSnapshot() {
    siteCommands.snapshots().show();
    showPlanSnapshot();
  }

  /// Uses a snapshot the user picked from the toolbar.
  void chooseSnapshot(StoredInputs.Stored file) {
    siteCommands.snapshots().choose(file);
  }

  /// The engine has answered a snapshot chosen in the toolbar.
  private void snapshotSettled() {
    fillStatus();
    refreshCommandAvailability();
  }

  private void refreshCommandAvailability() {
    if (disposed) return;
    syncDesignState();
    refreshPlanMetadata();
    refreshPlanLead();
    notifyCommandAvailability();
  }

  private void refreshPlanLead() {
    plans.notices().lead();
  }

  private void notifyCommandAvailability() {
    for (var listener : List.copyOf(availabilityListeners)) listener.run();
  }

  private void refreshSliceNotice() {
    plans.notices().slice();
  }

  private void refreshPlanMetadata() {
    // Whether the summary's button would work follows what Create plan can do now.
    showPlanSnapshot();
    refreshSliceNotice();
    refreshRenderNotice();
    var artifacts = savedArtifacts.artifacts();
    view3d.renders().savedPlanAvailable(!artifacts.plans().isEmpty());
    planPane.records.showRecords(artifacts, savedArtifacts.dates(), plans.display().selectedId());
    var displayed = plans.display().displayed();
    if (displayed != null) planPane.updateMetadata(plans.standing().metadata(displayed));
    else planPane.records.refreshStatus();
    planPane.setActionAvailability(renderCommandReason(), applyCommandReason());
    var compared = activeComparison();
    if (compared != null) compared.refreshActions();
    refreshReceiptActions();
  }

  private void refreshReceiptActions() {
    receiptSummary.availability(
        unavailableReason("server.rollback"), commands.unavailableReason("server.check"));
  }

  private void refreshRenderNotice() {
    plans.notices().render();
  }

  private void receiptCommand(String id, String action) {
    dispatch(action, null, id);
  }

  private void openCheck(String receipt) {
    var refusal = selectedReceiptCheckRefusal(receipt);
    if (refusal == null) openLocal(CommandForm.CHECK, receipt);
    else status.message(refusal);
  }

  private String selectedReceiptCheckRefusal(String receipt) {
    return receipt != null && receipt.equals(selectedReceiptId())
        ? receiptSummary.checkRefusal(receipt)
        : null;
  }

  /// Runs on the EDT after the site's files changed on disk or a command finished. Open tabs follow
  /// the disk too, since the engine checks an open file's text rather than the file.
  ///
  /// @param paths what changed, or null when that is not known
  private void siteFilesChanged(List<Path> paths) {
    if (disposed) return;
    forms.slots().artifactsChanged(paths);
    var form = forms.review().panel();
    if (form != null) form.siteFilesMayHaveChanged(paths);
    editor.followDisk();
    refreshArtifacts();
  }

  /// Studio writers report directly because the site watcher can lag or be disabled.
  void reviewedSiteChanged(SiteDiskChange change) {
    if (disposed) return;
    var paths = change.paths();
    // A read in flight may have discovered a manifest the published catalog has not seen.
    if (plans.savedFiles().invalidate(paths.isEmpty() ? null : paths) || artifactReads.scanning())
      refreshArtifacts();
    var form = forms.review().panel();
    if (form == null) return;
    switch (change) {
      case SiteDiskChange.Written written ->
          form.siteFilesWritten(written.paths().stream().map(site.root()::resolve).toList());
      case SiteDiskChange.Recheck ignored -> form.siteFilesMayHaveChanged(List.of());
    }
  }

  /// Stands in for opening Apply, which needs a window.
  void mutationFormForTest(MutationPanel form) {
    forms.review().panelForTest(form);
  }

  void refreshArtifacts() {
    plans.savedFiles().refresh();
  }

  /// Every pane that shows the saved files follows a published catalog, in this order.
  private void catalogPublished(
      SiteArtifactReads.Catalog state, SavedArtifactCatalog.Published published) {
    planPane.refreshPlanRows();
    plans.savedFiles().rememberDates(state);
    if (published.expiredResult() != null) status.clearResult(published.expiredResult());
    status.clearProblem(SavedFileRefresh.PROBLEM);
    var bounds = state.bounds().map(b -> new Span(b.min(), b.max())).orElse(null);
    tools.layer().siteBounds(bounds);
    view3d.siteBounds(bounds);
    inspector.setSiteBounds(bounds);
    updateToolbarSnapshot();
    plans.savedFiles().followUsedSnapshot();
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
    plans.display().refresh();
    var comparing = activeComparison();
    if (comparing != null) comparing.catalogChanged();
    refreshCommandAvailability();
    forms.slots().refresh();
  }

  void selectStoredPlan(String id) {
    plans.display().open(id);
  }

  private void selectStoredPlan(String id, Runnable afterSelection) {
    plans.display().open(id, afterSelection);
  }

  private void renderPlan(String id) {
    run("plan.render", id);
  }

  /// What became of the world after the site's own world snapshot was fetched, by the rule the Plan
  /// pane uses for a plan made from it, or null while its tick is still being read.
  private PlanHistory.World siteSnapshotWorld() {
    return savedArtifacts.siteWorld(inputs.used());
  }

  private String configuredServer() {
    return memory == null ? null : memory.state().server();
  }

  /// The Inspector's and preview's messages about the selected element.
  DesignMessages designMessages() {
    return messages;
  }

  LocalCommandRuns commandRuns() {
    return localCommandRuns;
  }

  /// The owners of what follows a finished command. Only the window holds them together.
  private record Runs(
      SiteOperationVerification verification,
      OperationVerificationCommand check,
      OperationNotices notices,
      CommandRunFollowing following) {
    /// Drops what a check or a run history reports from now on.
    void close() {
      verification.close();
      following.close();
    }
  }

  private Runs createRuns(Predicate<String> followUpRead) {
    var verification = createOperationVerification();
    var check = new OperationVerificationCommand(verification, !site.isDemo(), followUpRead);
    var notices = new OperationNotices(status, verification, siteActions, this::run);
    var following =
        new CommandRunFollowing(site.root(), localCommandRuns, mutationRuns, new RunUpdates());
    return new Runs(verification, check, notices, following);
  }

  /// What the window updates as the site's runs change.
  private final class RunUpdates implements CommandRunFollowing.Updates {
    @Override
    public void planRuns(List<LocalCommandRuns.Entry> planRuns) {
      for (var run : planRuns) forms.planning().started(run);
    }

    @Override
    public void runsChanged(
        List<LocalCommandRuns.Entry> history, LocalCommandRuns.Entry rendering) {
      refreshTasks();
      runPane.refreshLocalRuns(history);
      planPane.renders().activeRun(rendering);
    }

    @Override
    public void resultsChanged() {
      findings.refresh();
    }

    @Override
    public void fetched(RenderBatch.Result report) {
      if (startup != null) startup.fetched(report);
    }

    @Override
    public void plansFinished(List<LocalCommandRuns.Entry> planRuns) {
      plans.confirmed().finished(planRuns);
    }

    @Override
    public void savedFilesMayHaveChanged() {
      files.commandFinished(WorkspaceView.this::refreshArtifacts);
    }

    @Override
    public void ownershipChanged(boolean worldCommandActive) {
      if (!worldCommandActive) status.clearProblem("close-world");
      var form = forms.review().panel();
      // The review's admission follows ownership even when no catalog refresh is due.
      if (form != null) form.siteFilesMayHaveChanged(List.of());
    }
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
    runs.verification().completed(operation, refresh, settlement);
  }

  OperationVerificationCommand operationCheck() {
    return runs.check();
  }

  private void operationChanged(OperationFollowThrough.State state) {
    if (dock instanceof DeskHooks desk) desk.operationChanged(state);
    if (!runs.verification().isCurrent(state)) return;
    runs.notices().changed(state);
    refreshCommandAvailability();
  }

  private void operationSaveNotice(SiteOperationVerification.Checkpoint checkpoint) {
    runs.notices().saved(checkpoint);
  }

  private void operationLoadFailed() {
    runs.notices().unreadable();
    refreshCommandAvailability();
  }

  void openReceipt(String id) {
    plans.display().openReceipt(id);
  }

  private ServerStatus.State engineState() {
    return engineStage.state();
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
    siteCommands.engineProblems().refresh();
    refreshTasks();
    status.setFindings(FindingCount.item(lsp, () -> run("view.findings")));
    fillAgentStatus();
  }

  private LanguageConnectionPanel engineSettingsPanel() {
    return languageDialog != null && languageDialog.isDisplayable()
        ? (LanguageConnectionPanel) languageDialog.getContentPane()
        : null;
  }

  private void refreshEnginePopover(ServerStatus.State state) {
    if (!serverStatus.isOpen()) return;
    serverStatus.refresh(
        state == ServerStatus.State.READY ? engineStage.inputs() : null,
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

  private void showEngineOutput() {
    lsp.exit()
        .ifPresent(
            exit -> ServerStatus.output(exit).show(this, Actions.get("engine.output").name()));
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
    return plans.display().selectedPlanId();
  }

  String selectedReceiptId() {
    return plans.display().selectedReceiptId();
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
    return extensionHost.activeToolOwnership(componentId, toolId).isPresent();
  }

  /// Registers a module's namespaced activation action for one of its declared Engine tools.
  public Viewport.ToolRegistration registerAuthoringTool(String componentId, Viewport.Tool tool) {
    if (disposed) throw new IllegalStateException("This workspace is closed.");
    return tools.registerAuthoringTool(componentId, tool);
  }

  // The drawer's Findings tab, which the docked list opens once the host exists.
  private void revealFindings() {
    dock.focusPane("findings");
  }

  /// The findings list, for tests.
  AllFindings allFindings() {
    return findings;
  }

  /// Returns the preview from a saved plan to the design. Every deliberate pick in the design calls
  /// this first, so the Inspector and the preview never describe two different things.
  private void returnToDesign() {
    if (preview.isPlanShowing()) clearInspectedPlan();
  }

  void clearInspectedPlan() {
    plans.display().leavePlan();
  }

  void showInspectedPlan(String id, PlanInspection.Result result) {
    plans.display().showInspected(id, result);
  }

  /// The preview follows a plan whose inspection has reached the Plan pane: its saved renders and
  /// their notice, and for a plan opened to inspect, its cells in place of the selected element.
  private void planPresented(
      SavedArtifactSelection.Plan plan, PlanProvenance inspected, PlanInspection.Result result) {
    var id = inspected.id();
    view3d.renders().showPlan(id);
    refreshRenderNotice();
    // The default summary supplies a saved render while the live preview keeps its subject.
    if (plan.presentation() == PlanPresentation.SUMMARY) return;
    if (result.status() == PlanInspection.Status.UNVERIFIED) marks.showPlan(site.root(), id);
    else marks.clearPlan();
    preview.showPlan(site.root(), inspected, result);
    selection.select(null);
  }

  /// The preview returns to the design once no plan is on show.
  private void planLeft() {
    marks.clearPlan();
    preview.showLanguage();
    view3d.renders().clearPlan();
    refreshCommandAvailability();
    stateChanged.run();
  }

  void configureMutationReview(WorldChangeReview.Opener opener) {
    forms.review().openerForTest(opener);
  }

  void configureLocalCommand(BiConsumer<CommandForm, CommandDefaults> opener) {
    forms.local().openerForTest(opener);
    forms.plan().openerForTest(opener);
  }

  void configurePlanPanel(Function<Path, PlanGenerationPanel> factory) {
    forms.plan().panelForTest(factory);
  }

  CommandTarget commandTarget(CommandForm form, String id) {
    if (id == null) return null;
    if (form.readsPlanTarget()) {
      // Staging takes its source from the catalog. Plan actions can also come from an
      // inspection still on display while a different selection is being read.
      var displayed = form.usesPlan() ? plans.display().displayed(id) : null;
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

  /// Opens the diagnostic's file with the caret on the start of its range.
  void goTo(LanguageServer.Diagnostic diagnostic) {
    findingNavigation.goTo(diagnostic);
  }

  /// Where the builder is working. The window captures it, since it reads the selection, the
  /// findings list, the editor and the dock, which the navigator does not otherwise need.
  private WorkPlace workPlace() {
    var window = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
    // A command palette or floating tool dialog may close before its source read completes.
    while (window != null && window.getOwner() != null) window = window.getOwner();
    return new WorkPlace(
        selection.current(),
        selection.file(),
        findings.selectedFinding(),
        editor.currentLocation(),
        editor.designEditGeneration(),
        window,
        dock.sourceJumpState());
  }

  private void jumpTo(LanguageServer.Diagnostic diagnostic) {
    findingNavigation.jumpTo(diagnostic);
  }

  void showConflict(String element) {
    conflicts.show(element);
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
        () ->
            solveOwners.owners().isEmpty()
                ? "No solving element is known for the selection."
                : null);
    commands.bind("scene.show-finding", () -> showFindingInPreview(findings.selectedFinding()));
    shapeNavigation.bind(commands);
    selectionReveal.bind(shapes);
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

  private SelectionReveal createSelectionReveal() {
    return new SelectionReveal(
        view3d,
        localScene,
        status,
        commands,
        this::selectionRevealTarget,
        change -> previewCommands.move(change),
        this::dispatch,
        this::arrangementChanged);
  }

  private void showStopInView(Span span, Span setting) {
    if (span != null && !view3d.isShowing()) dock.revealPreview();
    view3d.showStop(span, setting);
    if (span != null && memory != null) memory.changed();
  }

  void applyDesignEdit(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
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
    if (focused instanceof JTextComponent) {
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
      return action.name() + (selections.preview().planSelected() ? ": plan" : ": selection");
    if (proposals != null
        && (action.id().equals(ProposalController.UNDO_KEEP)
            || action.id().equals(ProposalController.REDO_KEEP)))
      return proposals.keepActionName(action.id(), action.name());
    if (proposals != null) {
      var caption = proposals.actionCaption(action.id());
      if (!caption.isEmpty()) return caption;
    }
    return actionName(action);
  }

  @Override
  public CommandTargets captureCommandTargets() {
    var review = proposals == null ? CommandTargets.LIVE : proposals.captureReviewFileTarget();
    var selected = runLog.selected();
    Integer runId = selected == null ? null : selected.id();
    var changed = "The selected run changed.";
    var selectedRun =
        runId == null
            ? DisplayedTarget.absent(changed)
            : new DisplayedTarget(
                () -> {
                  var run = runLog.selected();
                  return run != null && run.id() == runId;
                },
                changed);
    return id -> id.equals("run.cancel") ? selectedRun : review.target(id);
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
    return editing.replay().undo();
  }

  CompletableFuture<Optional<String>> redoDesignEdit() {
    return editing.replay().redo();
  }

  PlanComparisonBrowser activeComparison() {
    return plans.comparison().active();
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
                ? "Studio can’t save preferences without its settings folder."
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
    commands.bind("finding.close", inline::close, inline::closeReason);
    commands.bind("finding.fix", inline::fix, inline::fixReason);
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
    standalonePlanDialog.show(
        () -> PlanBrowser.chooseDirectory(this),
        dialog -> ArtifactBrowser.attachActions(dialog, this));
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
    editing.replay().bind(commands);
    commands.bind(
        ElementRenameWorkflow.ACTION,
        () ->
            editing
                .rename()
                .open(this, () -> elementNavigationReason() == null, this::showElementNavigator),
        editing.rename()::unavailableReason);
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

  private void checkFormatting() {
    formatCheckDialog.show(
        () -> FormatCheckPanel.show(this, site.root(), localCommandRuns, engines),
        this::attachCommandActions);
  }

  private void rewriteFormatting() {
    formatRewriteDialog.show(
        () -> FormatRewritePanel.show(this, site.root(), localCommandRuns, formatSession, engines),
        this::attachCommandActions);
  }

  private void attachCommandActions(JDialog dialog) {
    LocalCommandPanel.attachActions(dialog, this, memory, siteCommands.servers()::recover);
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
        () -> findingFixes.navigate(1, inline.finding()),
        this::findingNavigationReason);
    commands.bind(
        "go.prev-finding",
        () -> findingFixes.navigate(-1, inline.finding()),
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
          returnToDesign();
          if (view3d.mode() == ViewMode.RENDER || view3d.mode() == ViewMode.PROFILE)
            view3d.setMode(ViewMode.SCENE);
          selection.select(element.name(), Path.of(element.path()), ElementSelection.Origin.PICKED);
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
              if (!disposed) goToElement(element);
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
            plans.display().displayed() != null
                ? null
                : "Select a plan in the Plan tab to view its material counts.");
    commands.bind("view.pin-inspector", () -> pinInspector(!inspectorPinOn()));
    commands.bind(
        EditorPanel.DISMISS_MOVE_NOTICE,
        editor::dismissMoveNotice,
        () -> editor.moveNotice().isPresent() ? null : "No block move message is showing.");
    commands.bind(
        "view.inspector-follow", this::toggleInspectorFollow, this::inspectorFollowUnavailable);
    commands.bind(
        "annotations.frame",
        () -> {
          dock.revealPreview();
          annotations.run("annotations.frame");
        },
        () -> annotations.unavailableReason("annotations.frame"));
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
    selections.preview().bind(commands);
  }

  private void bindEngine() {
    var connection =
        new EngineCommands(lsp, startup, engines, site.isDemo(), this::engineSettingsPanel);
    connection.bind(
        commands,
        engineStage::restart,
        () -> showSettings(SettingsDialog.Page.ENGINE),
        this::openEngineSettings);
    siteCommands.engineProblems().bind(commands);
    commands.bind(
        "engine.settings",
        () -> showSettings(SettingsDialog.Page.ENGINE),
        () -> exploringSample() ? connection.demoReason() : null);
    commands.bind("engine.details", this::showEngineDetails);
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
        state == ServerStatus.State.READY ? engineStage.inputs() : null,
        state == ServerStatus.State.CHECKING ? ServerStatus.checkingFile(lsp) : null,
        lsp.exit().orElse(null),
        site.name(),
        engines.searching());
  }

  private void bindSite() {
    extensionManagement.bind(commands);
    bindDemoState("demo.ready", LanguageServer.State.READY);
    bindDemoState("demo.paused", LanguageServer.State.PAUSED);
    bindDemoState("demo.reloading", LanguageServer.State.RELOADING);
    bindDemoState("demo.stopped", LanguageServer.State.STOPPED);
    siteCommands.snapshots().bind(commands);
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

  private void bindPlans() {
    commands.bindPlan(
        "plan.compare", plan -> plans.comparison().open(plan), () -> knownPlans().compareReason());
    commands.bind(
        "plan.retry-read", () -> selectStoredPlan(selectedPlanId()), this::planReadRetryReason);
    planPane.bind(commands, () -> plans.display().displayed() != null);
    forms.planning().bind(commands);
    commands.bind(CommandFlow.STAGING, forms.staging()::open, this::stagingReason);
    commands.bindPlan(
        "plan.render",
        plan -> openLocal(CommandForm.RENDER, plan),
        () ->
            site.isDemo()
                ? "Studio shows saved renders in the demo. Open a local site to create new renders."
                : savedPlanReason("render"));
    commands.bindPlan(
        "plan.note",
        plan -> openLocal(CommandForm.NOTE, plan),
        () ->
            site.isDemo()
                ? "Adding a receipt note requires a local site."
                : savedPlanReason("record renders for"));
  }

  private String savedPlanReason(String verb) {
    return knownPlans().noneReason(verb);
  }

  /// The plans the last read listed, and those created or selected since that it may not list yet.
  /// Run history outlives a deleted plan, so it counts only until the read in flight can settle it.
  private KnownPlans knownPlans() {
    var listed = new HashSet<String>();
    for (var plan : savedArtifacts.artifacts().plans()) listed.add(plan.id());
    var unlisted = new HashSet<String>();
    var selected = selectedPlanId();
    if (selected != null) unlisted.add(selected);
    boolean reading = artifactReads.scanning();
    if (reading)
      for (var entry : localCommandRuns.historyForCanonical(site.root(), "planGeneration"))
        if (!entry.running()
            && entry.report() != null
            && entry.report().observation() instanceof CommandReport.Plan plan
            && plan.result() instanceof PlanEvents.Finished finished)
          unlisted.add(finished.planId());
    unlisted.removeAll(listed);
    return new KnownPlans(savedArtifacts.loaded(), reading, listed, unlisted);
  }

  private String planReadRetryReason() {
    var displayed = plans.display().displayed();
    return displayed != null
            && displayed.id().equals(selectedPlanId())
            && !artifactReads.readingPlan()
            && planPane.retryReadAvailable()
        ? null
        : "There is no plan to read again.";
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

  /// Opens a local command form on the plan or receipt `id`, whose target is captured now.
  private void openLocal(CommandForm form, String id) {
    forms.local().open(form, commandTarget(form, id));
  }

  private void openPlanCommand(CommandForm form, CommandTarget target) {
    if (form == CommandForm.APPLY) forms.review().open(MutationReview.Mode.APPLY, target);
    else forms.local().open(form, target);
  }

  /// Why the window cannot make a plan now, whatever the design: the facts the plan workflow weighs
  /// before a solve or the saved plans.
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
    if (pendingSolves.any()) return pendingSolves.nextStep();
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
    runLog.bind(commands);
    runs.check().bind(commands, this);
  }

  private void bindServerCommands() {
    commands.bindPlan(
        "server.apply",
        plan -> review(MutationReview.Mode.APPLY, plan),
        () -> worldChangeReason(MutationReview.Mode.APPLY),
        (plan, reason) -> plans.standing().applyReason(plan, reason));
    commands.bindReceipt(
        "server.rollback",
        receipt -> review(MutationReview.Mode.ROLLBACK, receipt),
        () -> worldChangeReason(MutationReview.Mode.ROLLBACK));
    commands.bindPlan(
        "server.apply-dry-run",
        plan -> openLocal(CommandForm.DRY_RUN, plan),
        () -> site.isDemo() ? "Apply dry run requires a local site." : null);
    commands.bind(
        "server.fetch-world",
        () -> openLocal(CommandForm.FETCH, null),
        () -> site.isDemo() ? "Fetching a world requires a local site." : null);
    commands.bind(
        "server.recovery",
        this::openRecovery,
        () -> site.isDemo() ? "Open a local site to inspect an interrupted world command." : null);
    commands.bindReceipt(
        "server.check",
        this::openCheck,
        () -> site.isDemo() ? "Checking a receipt requires a site folder." : null);
    siteCommands.servers().bind(commands);
  }

  /// Opens the review of the plan or receipt `id`, whose target is captured now.
  private void review(MutationReview.Mode mode, String id) {
    forms.review().open(mode, commandTarget(WorldChangeReview.form(mode), id));
  }

  private void openRecovery() {
    recoveryDialog.show(() -> RecoveryPanel.show(this, site.root(), mutationRuns), dialog -> {});
  }

  private String worldChangeReason(MutationReview.Mode mode) {
    if (site.isDemo()) return "Reviewing a world change requires a local site.";
    if (engines.current().isPresent()) return null;
    if (engines.searching()) return "Studio is still looking for the engine.";
    return mode == MutationReview.Mode.ROLLBACK
        ? "Choose an engine before rolling back changes."
        : "Choose an engine before applying changes.";
  }

  /// Opens what a finished command made. A result that arrives after the window closed is dropped.
  void commandResultAction(LocalCommandRuns.Entry entry) {
    if (disposed) return;
    if (!entry.renderFindings().isEmpty()) findings.showEarlier(entry, status);
    else if (entry.operation.equals("renderAll"))
      plans.finished().renderFinished(entry.invocations);
    else forms.planning().followUp(entry);
  }

  /// The site's remembered state, which a command form reads its server from and writes it to.
  SiteMemory siteMemory() {
    return memory;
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
    String title = "Close site";
    closing.request(
        title,
        () -> decideClose(title),
        state ->
            dialogs.askVerificationClose(
                title,
                "Close without saving progress",
                site.root(),
                OperationFollowThrough.pending(state)),
        close,
        cancelled);
  }

  private int decideClose(String title) {
    return dialogs.decideCloseSite(title, site.root(), editor.dirtyFiles(), closing.unsavedKit());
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
    var dialog = forms.review().busy();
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

  static DialogScaffold unsavedKitChoice(String message, IntConsumer choose) {
    return DocumentDialogs.unsavedKitChoice(message, choose);
  }

  static DialogScaffold unsavedChoice(String message, String saveLabel, IntConsumer choose) {
    return DocumentDialogs.unsavedChoice(message, saveLabel, choose);
  }

  public void prepareQuit(Consumer<QuitCoordinator.PreparedClose> done, Runnable commit) {
    String title = "Quit Assembly Studio";
    closing.prepareQuit(
        title,
        () -> decideClose(title),
        state ->
            dialogs.askVerificationClose(
                title,
                "Quit without saving progress",
                site.root(),
                OperationFollowThrough.pending(state)),
        done,
        commit);
  }

  boolean inspectorPinned() {
    return workspaceLayout != null && workspaceLayout.inspectorPinned();
  }

  /// Whether the pin control, its menu check mark and its command read as on.
  boolean inspectorPinOn() {
    return workspaceLayout != null && workspaceLayout.pinOn();
  }

  void pinInspector(boolean pinned) {
    workspaceLayout.pinInspector(pinned);
  }

  /// Pinning the Inspector keeps its element, and unpinning returns it to the selection. While
  /// pinned, Follow lets the pane stay open and follow the caret.
  private void inspectorPinChosen(boolean pinned) {
    if (pinned) inspector.hold();
    else inspector.follow();
    notifyCommandAvailability();
  }

  /// Whether the builder pinned the Inspector, wherever the window's width has put it.
  boolean inspectorPinChosen() {
    return workspaceLayout != null && Boolean.TRUE.equals(workspaceLayout.pinChoice());
  }

  private String inspectorFollowUnavailable() {
    if (disposed) return "This site is closed.";
    return inspectorPinChosen() ? null : "Pin the Inspector first.";
  }

  private void toggleInspectorFollow() {
    if (inspectorFollowUnavailable() != null) return;
    if (inspector.following()) inspector.hold();
    else inspector.follow();
    notifyCommandAvailability();
  }

  /// The work surface, editor or preview, that last had the keys, for Escape in the drawer.
  private String lastWork = "editor";

  private final PropertyChangeListener noteWorkFocus = event -> noteWorkFocus(event.getNewValue());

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
    teardown().run();
  }

  /// The order this window releases what it owns. Each stage relies on the ones after it still
  /// being open: work stops before the reads it would start, extensions retire before the panes
  /// they painted into, panes close while what they show is still there, and the design session
  /// that everything else reads closes last. Every step names a part that a constructor stopped
  /// partway may not have built yet, so the same order releases a half-built window.
  private Teardown teardown() {
    return new Teardown()
        .then(
            "stop new work",
            built(selectionReveal, () -> selectionReveal.close()),
            // A solver answer still on its way would otherwise reach a closed preview.
            solveOwners::close,
            built(findingNavigation, () -> findingNavigation.close()),
            built(selections, () -> selections.addresses().close()),
            extensionManagement::close,
            built(plans, () -> plans.display().close()),
            built(plans, () -> plans.savedFiles().close()),
            built(plans, () -> plans.extensionReceipts().close()),
            built(runs, () -> runs.close()),
            built(findingFixes, () -> findingFixes.close()),
            built(engineIssues, () -> engineIssues.close()),
            built(siteCommands, () -> siteCommands.snapshots().close()),
            built(startup, () -> startup.close()),
            built(toolbar, () -> toolbar.closeSolveMenu()),
            built(solves, () -> solves.close()),
            built(editing, () -> editing.replay().close()),
            built(editing, () -> editing.rename().close()),
            built(designFileWorkflow, () -> designFileWorkflow.close()),
            built(closing, () -> closing.close()),
            built(documents, () -> documents.close()),
            () ->
                KeyboardFocusManager.getCurrentKeyboardFocusManager()
                    .removePropertyChangeListener("permanentFocusOwner", noteWorkFocus),
            built(workspaceLayout, () -> workspaceLayout.finishResize()),
            built(engines, () -> engines.cancelDiscovery()),
            built(serverStatus, () -> serverStatus.close()),
            built(tasks, () -> tasks.close()))
        .then("stop reading the site", this::stopArtifactUpdates)
        .then(
            "retire extensions",
            // Kit panes close first, so turning their extensions off doesn't ask about a closed
            // window's painting a second time.
            () -> {
              if (kitPanes != null) kitPanes.close();
            },
            () -> {
              if (extensions != null) extensions.close();
            })
        .then(
            "close panes while their content is still there",
            built(workspaceLayout, () -> workspaceLayout.close()),
            built(presentation, () -> presentation.close()),
            built(tools, () -> tools.close()),
            built(siteActions, () -> siteActions.close()),
            built(annotations, () -> annotations.close()),
            built(agent, () -> agent.close()),
            built(inspector, () -> inspector.dispose()),
            built(tree, () -> tree.dispose()),
            built(selection, () -> selection.dispose()),
            built(dock, () -> dock.dispose()),
            built(status, () -> status.clear()),
            this::closeElementDialogs)
        .then(
            "close command windows and runs",
            built(unsubscribeWorkspace, () -> unsubscribeWorkspace.run()),
            // Plan requests end here, before the editor and session they read are released.
            this::closeCommandDialogs,
            // Cancels any streaming command and drops its listeners, so a late event changes
            // nothing.
            built(runPane, () -> runPane.close()),
            built(runLog, () -> runLog.dispose()),
            built(proposals, () -> proposals.close()))
        .then(
            "release rendering",
            built(preview, () -> preview.close()),
            // The streamer goes first, so nothing is asking for tiles of a pane that is closing.
            () -> {
              if (localScene != null) localScene.close();
            },
            // Ends the render thread and its GL context, so neither outlives the window.
            built(view3d, () -> view3d.close()),
            () -> {
              if (recordedScene != null) recordedScene.close();
            },
            built(marks, () -> marks.close()),
            built(layers, () -> layers.close()),
            built(findings, () -> findings.close()))
        .then(
            "release the design session",
            built(editor, () -> editor.dispose()),
            built(lsp, () -> lsp.close()),
            built(editor, () -> formatSession.unregister(editor)));
  }

  /// A step for a part the constructor may not have reached, which then has nothing to release.
  private static Teardown.Step built(Object part, Teardown.Step close) {
    return part == null ? () -> {} : close;
  }

  private void closeElementDialogs() {
    if (elementDialog != null) elementDialog.dispose();
    if (languageDialog != null) {
      ((LanguageConnectionPanel) languageDialog.getContentPane()).close();
      languageDialog.dispose();
    }
  }

  private void stopArtifactUpdates() {
    if (files != null) files.close();
    if (artifactReads != null) artifactReads.close();
    unsubscribeCommandRuns.run();
    unsubscribeOperations.run();
    if (planPane != null) planPane.close();
  }

  private void closeCommandDialogs() {
    if (forms != null) forms.close();
    commandWindows.close();
    if (plans != null) plans.comparison().close();
  }

  QuickPicker<Path> filePicker() {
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

  private void chooseSite() {
    FilePickers.folder(this, "Open site", "Open site", site.root()).ifPresent(openSite);
  }

  private void closeWindow() {
    var window = SwingUtilities.getWindowAncestor(this);
    if (window != null) requestClose(window::dispose);
  }

  /// Keeps `headline` in the status bar until the problem under `key` is cleared, with details that
  /// show the failure and offer `retry`.
  private void showWorkspaceProblem(
      String key, String title, String headline, Throwable failure, Runnable retry) {
    problems.report(key, title, headline, failure, retry);
  }

  /// Shows the command an action would run. The demo runs no `ae` command, and an action with none
  /// says it is not in the demo yet.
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

  private KitEditor focusedKit() {
    return kitPanes == null ? null : kitPanes.focused();
  }

  /// The open kit panes, made on first use so a site whose extensions offer no kit has none.
  KitPanes kitPanes() {
    if (kitPanes == null) kitPanes = new KitPanes(extensionHost, site.root());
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

  private void cancelExtensionJobs() {
    if (extensions != null) extensions.cancelRunning();
  }

  private List<ExtensionJobs.ReportedStop> stopsFor(String name) {
    return extensions == null ? List.of() : extensions.stopsFor(name);
  }

  private void memberWritten(ElementInspector.MemberChange edit) {
    if (extensions != null && extensions.memberWritten(edit)) refreshExtensionAvailability();
  }

  void runAt(DesignAddress address, String id) {
    selections.addresses().run(address, id);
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

  /// What the window offers its extensions. A class of its own, so the window's answers stay
  /// private to it.
  private final class HostedExtensions implements ExtensionHost {
    @Override
    public ActionContext commands() {
      return WorkspaceView.this;
    }

    @Override
    public Component window() {
      return WorkspaceView.this;
    }

    @Override
    public WorkspaceToolbar toolbar() {
      return toolbar;
    }

    @Override
    public ElementInspector inspector() {
      return inspector;
    }

    @Override
    public View3dPane view() {
      return view3d;
    }

    @Override
    public PaneRegistry panes() {
      return panes;
    }

    @Override
    public DockHost dock() {
      return dock;
    }

    @Override
    public KitPanes kits() {
      return kitPanes();
    }

    @Override
    public EditorPanel editor() {
      return editor;
    }

    @Override
    public ProposalController review() {
      return proposals;
    }

    @Override
    public RunLog runLog() {
      return runLog;
    }

    @Override
    public void refreshAvailability() {
      refreshExtensionAvailability();
    }

    @Override
    public void showNotices(List<? extends JComponent> notices) {
      showExtensionNotices(notices);
    }

    @Override
    public void showProblem(
        String key, String title, String headline, Throwable failure, Runnable retry) {
      showWorkspaceProblem(key, title, headline, failure, retry);
    }

    @Override
    public WorkspaceToolbar.ExtensionCommand toolCommand(String id) {
      return WorkspaceView.this.toolCommand(id);
    }

    @Override
    public Jobs.OwnedJob startJob(ExtensionJobs jobs, Jobs.Request request) {
      var started = jobs.start(request);
      solves.cancelPending();
      proposals.solveStarted();
      return started;
    }

    @Override
    public ExtensionWorkspace.SolveEngine solveEngine() {
      return WorkspaceView.this.solveEngine();
    }

    @Override
    public boolean solveElementLoading() {
      return inspector.currentMembers() == null;
    }

    @Override
    public void startShapeTool(String member) {
      if (disposed) throw new IllegalStateException("This workspace is closed.");
      shapeDrawing.add(member);
    }

    @Override
    public Viewport.ToolRegistration registerAuthoringTool(String componentId, Viewport.Tool tool) {
      return WorkspaceView.this.registerAuthoringTool(componentId, tool);
    }

    @Override
    public OptionalLong activeToolOwnership(String componentId, String toolId) {
      return disposed || tools == null
          ? OptionalLong.empty()
          : tools.activeToolOwnership(componentId, toolId);
    }

    @Override
    public SiteFiles.AppliedReceipt appliedReceipt(Path root, String element) {
      return plans.extensionReceipts().applied(root, element);
    }

    @Override
    public boolean openReceipt(String id) {
      return plans.extensionReceipts().open(id);
    }

    @Override
    public void applyDesignEdit(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
      WorkspaceView.this.applyDesignEdit(edit, done);
    }

    @Override
    public int decideConflict(Path path) {
      return documents.decideConflict(path);
    }

    @Override
    public int askUnsavedKit(String message) {
      return dialogs.askUnsavedKit(message);
    }
  }

  /// What the extensions see of this window.
  ExtensionHost extensionHost() {
    return extensionHost;
  }
}
