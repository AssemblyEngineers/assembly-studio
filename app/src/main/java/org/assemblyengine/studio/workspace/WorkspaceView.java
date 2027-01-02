package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.HeadlessException;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.HierarchyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoublePredicate;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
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
import org.assemblyengine.studio.actions.WorldLabels;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.ElementSolve;
import org.assemblyengine.studio.cli.FetchSnapshot;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.LoadChoice;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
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
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.ElementDiscovery;
import org.assemblyengine.studio.view3d.HandleLayer;
import org.assemblyengine.studio.view3d.KitPreviewCanvas;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.PlanChangesView;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TestProfile;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationLinks;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Checked;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandFormReads;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.PlanConfirmations;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.assemblyengine.studio.workspace.command.RestoreCommands;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.assemblyengine.studio.workspace.command.SiteFileMonitor;
import org.assemblyengine.studio.workspace.command.SiteServerChoice;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.WindowPlacement;
import org.assemblyengine.studio.workspace.dock.WorkspaceLayout;
import org.assemblyengine.studio.workspace.dock.WorkspacePanes;
import org.assemblyengine.studio.workspace.drawing.DrawingCommands;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.drawing.HostShapeDrawing;
import org.assemblyengine.studio.workspace.drawing.ToolPanel;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.ExtensionEditing;
import org.assemblyengine.studio.workspace.editor.FileNavigator;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.editor.RetainedDeclaration;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.editor.WorkPlace;
import org.assemblyengine.studio.workspace.engine.EngineCommands;
import org.assemblyengine.studio.workspace.engine.EngineConnectionWindow;
import org.assemblyengine.studio.workspace.engine.EngineProblems;
import org.assemblyengine.studio.workspace.engine.LanguageConnectionPanel;
import org.assemblyengine.studio.workspace.engine.LanguageStartup;
import org.assemblyengine.studio.workspace.engine.ServerBanners;
import org.assemblyengine.studio.workspace.engine.ServerStatus;
import org.assemblyengine.studio.workspace.engine.SiteInputs;
import org.assemblyengine.studio.workspace.engine.WorkspaceEngineIssues;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow;
import org.assemblyengine.studio.workspace.extension.ExtensionCamera;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.extension.ExtensionManagement;
import org.assemblyengine.studio.workspace.extension.ExtensionReceipts;
import org.assemblyengine.studio.workspace.extension.SolveOptions;
import org.assemblyengine.studio.workspace.extension.SolveOwnerLookup;
import org.assemblyengine.studio.workspace.extension.SolveOwners;
import org.assemblyengine.studio.workspace.findings.AllFindings;
import org.assemblyengine.studio.workspace.findings.FindingArrival;
import org.assemblyengine.studio.workspace.findings.FindingCount;
import org.assemblyengine.studio.workspace.findings.FindingFixPresenter;
import org.assemblyengine.studio.workspace.findings.FindingNavigation;
import org.assemblyengine.studio.workspace.findings.InlineFindings;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.ElementKits;
import org.assemblyengine.studio.workspace.inspector.ReportedStop;
import org.assemblyengine.studio.workspace.inspector.SiteDataFiles;
import org.assemblyengine.studio.workspace.plan.ArtifactBrowser;
import org.assemblyengine.studio.workspace.plan.CommandTargetCapture;
import org.assemblyengine.studio.workspace.plan.ConfirmedPlan;
import org.assemblyengine.studio.workspace.plan.FinishedPlans;
import org.assemblyengine.studio.workspace.plan.FormSlots;
import org.assemblyengine.studio.workspace.plan.FormatCommands;
import org.assemblyengine.studio.workspace.plan.KnownPlans;
import org.assemblyengine.studio.workspace.plan.LocalCommandForms;
import org.assemblyengine.studio.workspace.plan.PlanBrowser;
import org.assemblyengine.studio.workspace.plan.PlanComparison;
import org.assemblyengine.studio.workspace.plan.PlanComparisonBrowser;
import org.assemblyengine.studio.workspace.plan.PlanForm;
import org.assemblyengine.studio.workspace.plan.PlanFreshness;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanNotices;
import org.assemblyengine.studio.workspace.plan.PlanPane;
import org.assemblyengine.studio.workspace.plan.PlanSource;
import org.assemblyengine.studio.workspace.plan.PlanStaging;
import org.assemblyengine.studio.workspace.plan.PlanStanding;
import org.assemblyengine.studio.workspace.plan.PlanStep;
import org.assemblyengine.studio.workspace.plan.ReceiptSummary;
import org.assemblyengine.studio.workspace.plan.SavedArtifactCatalog;
import org.assemblyengine.studio.workspace.plan.SavedArtifactSelection;
import org.assemblyengine.studio.workspace.plan.SavedArtifactSelection.PlanPresentation;
import org.assemblyengine.studio.workspace.plan.SavedFileRefresh;
import org.assemblyengine.studio.workspace.plan.SavedPlanCommands;
import org.assemblyengine.studio.workspace.plan.SavedPlanDisplay;
import org.assemblyengine.studio.workspace.plan.WorldChangeCommands;
import org.assemblyengine.studio.workspace.plan.WorldChangeReview;
import org.assemblyengine.studio.workspace.preview.ConflictPreview;
import org.assemblyengine.studio.workspace.preview.DemoSlices;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.preview.PreviewPresentation;
import org.assemblyengine.studio.workspace.preview.RecordedPreview;
import org.assemblyengine.studio.workspace.preview.SceneMarks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewIntake;
import org.assemblyengine.studio.workspace.review.ReviewScene;
import org.assemblyengine.studio.workspace.run.CommandRunFollowing;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.TasksPopover;
import org.assemblyengine.studio.workspace.setup.ServerCommands;
import org.assemblyengine.studio.workspace.setup.ServerConfigurationPanel;
import org.assemblyengine.studio.workspace.setup.StartFromServer;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.CommandWindows;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.assemblyengine.studio.workspace.worldchange.LastWorldChange;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.assemblyengine.studio.workspace.worldchange.OperationNotices;
import org.assemblyengine.studio.workspace.worldchange.OperationReadRunner;
import org.assemblyengine.studio.workspace.worldchange.OperationVerificationCommand;
import org.assemblyengine.studio.workspace.worldchange.PendingOperationStore;
import org.assemblyengine.studio.workspace.worldchange.RecoveryPanel;
import org.assemblyengine.studio.workspace.worldchange.SiteOperationVerification;
import org.jspecify.annotations.Nullable;

/// The workspace of one site: toolbar, docked tool windows around the editor, status bar.
///
/// It is a panel, so the screenshot tests can paint it without a window. It owns the wiring between
/// the parts (the language server's changes, the editor's caret and the preview's selection) and
/// runs every action id the menus, the palette and the toolbar send it.
public final class WorkspaceView extends StudioPanel implements ActionContext {
  static BiFunction<PaneRegistry, WorkspaceView, DockHost> hostFactory = DockHost::create;

  @Nullable Path blockListFile() {
    return inputs.blockListFile();
  }

  boolean hasPlanInputs() {
    return inputs.used().complete() && lsp.designCurrent();
  }

  @Nullable String newestPlanId() {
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
  private final @Nullable RecordedSite recording;
  private final LayoutStore layoutStore;
  private final DrawingFile drawingFile = new DrawingFile(null);
  private final WorkspaceEngineIssues engineIssues;
  private final @Nullable StudioPreferences preferences;
  private final MutationRuns mutationRuns;
  // Null for a demo site, which remembers nothing, and for a window with no preferences to keep it
  // in.
  private final @Nullable SiteMemory memory;
  private final WorkspacePresentation presentation;
  private final RememberedSelection rememberedSelection;

  private final Forms forms;
  // The engine every command of this window runs with. A demo site has none and looks for none.
  private final WorkspaceEngine engines;
  private final LocalCommandRuns localCommandRuns;
  private final LanguageServer lsp;
  // Null unless this is a local site with preferences to remember trust and context in.
  private final @Nullable LanguageStartup startup;
  private final SiteInputs inputs;
  private final EngineState engineStage;
  private final Consumer<Path> openSite;
  private final Consumer<Theme> changeTheme;
  private final @Nullable Runnable appQuit;
  private Runnable stateChanged = () -> {};
  private final SessionOperations operations;
  private final FormatSession formatSession;
  // Read off the event thread too, as when Review starts a second engine.
  private volatile boolean disposed;
  private final AtomicBoolean serverUpdateQueued = new AtomicBoolean();
  private final WorkspaceExtensions extensions;
  private Consumer<List<Path>> siteFilesHeard = paths -> {};
  private int siteChanges;
  private @Nullable KitPanes kitPanes;
  private @Nullable ElementKits elementKits;

  @SuppressWarnings("NullAway.Init") // observeKitSaves, which the constructor calls, sets this.
  private KitSaveNotice kitSaves;

  // Counts the findings asked for, so a kit finding still being read gives way to a later one.
  private long findingsAsked;
  private final ExtensionHost extensionHost = new HostedExtensions();
  private final JPanel extensionNotices = new StudioPanel();

  /// What docking, tools and extension modules add to this window. Each window has its own, so a
  /// second site never sees the first one's actions.
  private final SiteActions siteActions = heldActions();

  private final CommandBindings commands = new CommandBindings();
  private final PreviewCommands previewCommands;
  private final DrawingCommands drawingCommands;
  private final SelectionReveal selectionReveal;
  private final Selections selections;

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
  private final KitWindow kitWindow = new KitWindow();
  private final KitCommands kitCommands = new KitCommands(kitWindow);
  private final NamedKits namedKits = new NamedKits(kitWindow, kitCommands);
  private final Editing editing;
  private final ServerBanners banners;
  private final SiteTree tree;
  private final AllFindings findings;
  private final FindingFixPresenter findingFixes;
  private final WorkFocus workFocus;

  @SuppressWarnings("NullAway.Init") // startWorkspace, which the constructor calls, sets this.
  private ProfilePane profilePane;

  private final InlineFindings inline;
  private final FindingNavigation findingNavigation;
  private final ConflictPreview conflicts;
  private final PreviewData preview;
  private final PlanPane planPane;
  private final ReceiptSummary receiptSummary = createReceiptSummary();
  private final SavedArtifactCatalog savedArtifacts = new SavedArtifactCatalog();
  private final Plans plans;
  private final NextStep nextStep;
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
          this::notifyCommandAvailability);
  private final PendingSolves pendingSolves;
  private final ElementSolveWorkflow solves;
  private final SiteCommands siteCommands;

  // createSiteCommands, which the constructor calls, sets this.
  @SuppressWarnings("NullAway.Init")
  private SolvePreview solvePreview;

  private final WorkspaceToolbar toolbar;
  private final AnnotationsPanel annotations;
  // The demo's scene, or null on a local site.
  private final @Nullable RecordedPreview recordedPreview;
  // The world the scene layers draw over, which the recorded preview or the local scene fills.
  private final SwitchingScene worldScene = new SwitchingScene(null);
  private final LayeredScene layers;
  // The plan and finding layers draw over either scene, so a demo site gets them too.
  private final SceneMarks marks;
  private final ProposalController proposals;
  private final AgentPanel agent;
  // Null for a demo site, which draws the built-in scene.
  private final @Nullable LocalScene localScene;
  private @Nullable Supplier<Optional<String>> standInWorld;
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
  private final InspectorPin inspectorPin;
  // Closed in this order with the site, each with what runs in it.
  private final CommandWindows commandWindows = new CommandWindows();
  private final CommandWindows.Slot<JDialog> serversDialog =
      commandWindows.dialog(dialog -> ((ServerConfigurationPanel) dialog.getContentPane()).close());
  private final CommandWindows.Slot<JDialog> standalonePlanDialog =
      commandWindows.dialog(dialog -> ((PlanBrowser) dialog.getContentPane()).close());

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
    private @Nullable Runnable onQuit;
    private @Nullable StudioPreferences preferences;
    private MutationRuns mutationRuns = new MutationRuns();
    private @Nullable LocalCommandRuns commandRuns;
    private SessionOperations operations = new SessionOperations();
    private SiteMemory.@Nullable Prepared memory;
    private LanguageStartup.Factory startups = LanguageStartup::forWorkspace;
    private @Nullable WorkspaceEngine engine;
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
    public Builder onQuit(@Nullable Runnable onQuit) {
      this.onQuit = onQuit;
      return this;
    }

    public Builder preferences(@Nullable StudioPreferences preferences) {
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
    public Builder memory(SiteMemory.@Nullable Prepared memory) {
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
      @Nullable Runnable appQuit,
      @Nullable StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations,
      LanguageStartup.Factory startups,
      @Nullable WorkspaceEngine engines,
      SiteMemory.@Nullable Prepared siteMemory,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries) {
    super(new BorderLayout());
    dialogs = new DocumentDialogs(this, prompts, site.world().isPresent());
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
      layoutStore = LayoutStore.forSite(preferences, new SiteScope(site), site.name());
      this.files = new SiteFileMonitor(site);
      this.artifactReads = new SiteArtifactReads(site, localCommandRuns, mutationRuns, deliveries);
      elementDiscovery = new ElementDiscovery(site.root());
      this.lsp = site.lsp();
      pendingSolves = new PendingSolves(lsp, this::onlyPlanBuilt);
      solves = createElementSolves();
      tasks = createTasksPopover();
      memory = openMemory(siteMemory);
      this.engines = resolveWorkspaceEngine(engines);
      startup = createLanguageStartup(startups);
      inputs = new SiteInputs(lsp, startup, scope());
      runs = createRuns(prompts.followUpRead());
      engineIssues = connectEngineStatus();
      banners = new ServerBanners(lsp, this::goTo, site.isDemo(), startup, this);
      editor = createEditor();
      documents = createDocumentActions(prompts, deliveries.reloadAfterSave());
      closing = createClosing();
      nextStep = createNextStep();
      configureEditorActions();
      engineStage = new EngineState(site, lsp, startup, this.engines, this::localScene);
      tree = createSiteTree(mode());
      findings = createFindings();
      preview = new PreviewData(lsp, site.isDemo());
      layers = new LayeredScene(worldScene);
      view3d = createSceneView();
      extensions = createLocalExtensions();
      recordedPreview = configureSceneView(worldScene);
      planPane = createPlanPane();
      plans = createPlans();
      annotations = createAnnotations(siteMemory);
      marks = new SceneMarks(view3d, layers);
      // Review is built once its scene parts exist and before the preview's design state is first
      // synced, which reads whether a review is open. Its pick claim follows the finding marks'.
      proposals = createReview();
      conflicts = connectPreviewAndFindings();
      localScene = createLocalScene(worldScene);
      inspector = createInspector();
      rememberedSelection = createRememberedSelection();
      presentation = createPresentation(siteMemory);
      handles = createDesignHandles();
      tools = bindDrawingFiles(createDrawingTools());
      shapeDrawing = createShapeDrawing();
      messages = createDesignMessages();
      inline = new InlineFindings(editor, lsp, findings, messages, this::run, this::openFinding);
      selectionReveal = connectInspectorMessagesAndSelection();
      agent = createAgent(mode());
      designFileWorkflow = createDesignFiles(prompts);
      dock = createDock();
      findingNavigation = createFindingNavigation();
      findingFixes = createFindingFixes();
      workFocus = new WorkFocus(panes, dock, findingFixes::focusChanged);
      workspaceLayout = new WorkspaceLayout(layoutStore, panes, dock, status);
      inspectorPin = createInspectorPin();
      previewCommands = new PreviewCommands(view3d, dock, memory);
      drawingCommands = new DrawingCommands(tools, shapes, shapeDrawing);
      selections = createSelections();
      editing = createEditing(prompts.renameDialog());
      siteCommands = createSiteCommands();
      forms = createForms();
      toolbar = createToolbar(mode());
      unsubscribeWorkspace = mountAndObserveWorkspace();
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

  /// The findings list, with its row menu reading this window's actions.
  private AllFindings createFindings() {
    var list = new AllFindings(site, localCommandRuns, this::openFinding, this::showFindingRun);
    list.attachActions(this);
    return list;
  }

  private FindingNavigation createFindingNavigation() {
    var arrival =
        new FindingArrival(
            editor::revealDiagnosticCaret,
            editor::editorElementAtAction,
            lsp,
            status,
            marks,
            dock,
            inline,
            selection,
            this::returnToDesign,
            this::actionWindow);
    var navigation =
        new FindingNavigation(this::openFindingSource, lsp, findings, this::workPlace, arrival);
    inline.navigation(navigation);
    findings.navigation(navigation);
    messages.onStopSource(this::goToStopSource);
    return navigation;
  }

  /// A finding in a kit goes to the grid when the kit reads, and every other to its source.
  private void openFindingSource(
      Optional<DiagnosticLocation> target,
      BooleanSupplier current,
      Consumer<EditorPanel.DiagnosticNavigation> completed) {
    long asked = ++findingsAsked;
    var kit =
        target
            .map(DiagnosticLocation::file)
            .filter(file -> !site.isDemo() && KitFiles.isKit(file))
            .orElse(null);
    if (kit == null) {
      editor.openFindingLocation(target, current, completed);
      return;
    }
    editor.retireNavigation();
    kitPanes()
        .openFinding(
            kit,
            () -> asked == findingsAsked && current.getAsBoolean(),
            settled -> editor.openFindingLocation(target, current, completed, settled),
            () -> completed.accept(EditorPanel.DiagnosticNavigation.SUPERSEDED));
  }

  /// Opens a file of the site where it belongs: a kit on its grid, anything else as text.
  private void openSiteFile(Path file) {
    if (site.isDemo() || !KitFiles.isKit(file)) editor.open(file);
    else kitPanes().openKit(file, editor.takesFocus());
  }

  /// Built with the layout, whose pin choice it follows from the first.
  private InspectorPin createInspectorPin() {
    var pin =
        new InspectorPin(
            workspaceLayout, inspector, () -> disposed, this::notifyCommandAvailability);
    workspaceLayout.onPinChoice(pin::chosen);
    return pin;
  }

  private RememberedSelection createRememberedSelection() {
    return new RememberedSelection(editor, lsp, selection, inspector, shapeNavigation);
  }

  private @Nullable SiteMemory openMemory(SiteMemory.@Nullable Prepared prepared) {
    return prepared == null ? null : SiteMemory.open(prepared, REMEMBER_PAUSE_MILLIS, this, status);
  }

  /// The owners of the commands that edit the design as a whole. Only the window holds them
  /// together.
  private record Editing(
      DesignReplay replay, ElementRenameWorkflow rename, FormatCommands format) {}

  private Editing createEditing(@Nullable Consumer<DialogScaffold> renameDialog) {
    var replay =
        new DesignReplay(
            editor, annotations, inspector, messages, status, this::refreshCommandAvailability);
    var rename =
        new ElementRenameWorkflow(
            site,
            selection,
            editor,
            proposals::isOpen,
            this::agentWriting,
            operations,
            status::message,
            renameDialog);
    var format =
        new FormatCommands(
            this,
            site.root(),
            site.isDemo(),
            worldWorkspace(),
            localCommandRuns,
            formatSession,
            engines,
            operations,
            this::attachCommandActions);
    return new Editing(replay, rename, format);
  }

  /// Built after the drawing tools and the Inspector, which it connects.
  private HostShapeDrawing createShapeDrawing() {
    var drawing =
        new HostShapeDrawing(tools, shapes, inspector, this::shapeEditRefusal, this::levelReach);
    connectDrawingAndInspector(drawing);
    return drawing;
  }

  private WorkspacePresentation createPresentation(SiteMemory.@Nullable Prepared prepared) {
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
      EngineConnectionWindow engineConnection,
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
            () -> extensions.solving(),
            this::solveEngine,
            proposals::restoreReason,
            this::agentWriting);
    solvePreview =
        new SolvePreview(
            dock.component(),
            () -> preferences != null && preferences.skipSolvePreview(),
            lsp::onChange,
            this::solveWaitingChanged);
    var solve =
        new SolveCommands(
            site,
            solves,
            solveAvailability,
            () -> extensions.solving(),
            engines,
            proposals,
            status,
            new SolveUpdates(),
            solvePreview,
            new SolveOrder(lsp, solvePreview::refresh),
            this::settlementReason);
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
    var engineConnection = new EngineConnectionWindow(this, site.isDemo(), this::engineConnection);
    var engineProblems =
        new EngineProblems(
            engineIssues, status, problems, this, snapshots::choose, engineConnection::panel);
    return new SiteCommands(
        solveAvailability,
        solve,
        solveOptions,
        snapshots,
        engineConnection,
        engineProblems,
        servers);
  }

  /// The toolbar's world snapshot chip. The toolbar is built after the commands are bound.
  private final class ToolbarSnapshotChip implements SnapshotChoice.Chip {
    @Override
    public void show(
        @Nullable String selector,
        StoredInputs.@Nullable Stored file,
        boolean hasSaved,
        boolean loading) {
      toolbar.snapshot(selector, file, hasSaved, loading);
    }

    @Override
    public void offer(
        List<StoredInputs.Stored> files,
        @Nullable String selector,
        Consumer<StoredInputs.Stored> use) {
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

  /// The owners of what a pick does to the shared selection, of picking an element to go to, of
  /// showing it in the preview and of acting at an address in it. Only the window holds them
  /// together.
  private record Selections(
      SourceSelection source,
      ElementNavigator.Window elements,
      PreviewSelection preview,
      AddressActions addresses) {}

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
    planPane.onShowElement(inPreview::showPlanElement);
    view3d
        .planChanges()
        .onDrawn(() -> planPane.elementsUnavailable(marks::elementUnavailable), status::message);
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
    return new Selections(source, new ElementNavigator.Window(this, this), inPreview, addresses);
  }

  /// The owners of the command forms, of requests to make a plan, which opens its form through
  /// them, and of the world-change and saved-plan commands that open them. Only the window holds
  /// them together.
  private record Forms(
      FormSlots slots,
      WorldChangeReview review,
      LocalCommandForms local,
      PlanForm plan,
      PlanWorkflow planning,
      PlanStaging staging,
      WorldChangeCommands worldChanges,
      SavedPlanCommands savedPlans) {
    /// Ends the plan requests before the forms they open, then the reads still to arrive, then the
    /// review, then every form in [CommandForm] order, then the Recovery window.
    void close() {
      planning.close();
      staging.close();
      slots.closeReads();
      review.close();
      slots.close();
      worldChanges.close();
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
    plan.settlement(this::settlementReason);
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
            scope(),
            this,
            planning::submitted);
    var worldChanges =
        new WorldChangeCommands(
            plans.targets(),
            plans.standing(),
            review,
            local,
            engines,
            site.isDemo(),
            () -> RecoveryPanel.show(this, site.root(), mutationRuns),
            status::message);
    var savedPlans =
        new SavedPlanCommands(
            plans.targets(), local, plans.comparison(), this::knownPlans, site.isDemo());
    return new Forms(slots, review, local, plan, planning, staging, worldChanges, savedPlans);
  }

  /// What an Apply or Roll back review reads from the site and where it reports.
  private void connectReview(MutationPanel panel) {
    panel.useCommandRuns(localCommandRuns);
    panel.serverInputs().rememberIn(memory);
    panel.onServerRecovery(siteCommands.servers()::recover);
    panel.onOpenReceipt(plans.display()::openReceipt);
    panel.onShowFinding(
        finding -> showFindingInPreview(Findings.fromEngine(List.of(finding)).getFirst()));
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
      if (form == CommandForm.RENDER || form == CommandForm.CHECK)
        panel.bindResultAction(WorkspaceView.this::commandResultAction);
      if (form == CommandForm.FETCH) panel.snapshotInUse(inputs::usesSnapshot);
    }

    @Override
    public void message(String text) {
      status.message(text);
    }
  }

  /// Why a form can't act on the plan its read inspected, which the Plan pane's evidence decides.
  private @Nullable String inspectedPlanReason(
      CommandForm form, String id, PlanInspection.Result result) {
    var reason = form == CommandForm.APPLY ? applyCommandReason() : null;
    return planPane.inspectedReason(form, id, result, reason);
  }

  private void closeFileCreation() {
    designFileWorkflow.close();
    kitCommands.close();
  }

  /// Built after the review and the agent, whose work a new file must not join.
  private DesignFileWorkflow createDesignFiles(WorkspacePrompts prompts) {
    var workflow =
        new DesignFileWorkflow(
            site,
            editor,
            tree,
            elementDiscovery,
            proposals::isOpen,
            plans.savedFiles(),
            status,
            this,
            view3d::surface,
            new DesignFileCoordination(),
            prompts);
    if (!site.isDemo())
      messages.onNewDesignFile(
          site,
          workflow::moveToNew,
          file -> site.designFiles().contains(file),
          workflow::moveToExisting);
    return workflow;
  }

  /// The window as the commands that make and change kits see it.
  private final class KitWindow implements KitCommands.Window {
    @Override
    public SiteScope scope() {
      return WorkspaceView.this.scope();
    }

    @Override
    public boolean demo() {
      return site.isDemo();
    }

    @Override
    public LanguageServer language() {
      return lsp;
    }

    @Override
    public @Nullable KitPanes kits() {
      return kitPanes;
    }

    @Override
    public @Nullable String creationUnavailableReason() {
      return designFileWorkflow.creationUnavailableReason("kit");
    }

    @Override
    public List<Path> designFiles() {
      return site.designFiles();
    }

    @Override
    public Optional<String> openText(Path file) {
      return editor.openDesignText(file);
    }

    @Override
    public <T> void read(Supplier<T> work, Consumer<T> done) {
      Thread.ofVirtual()
          .start(() -> {
            var result = work.get();
            SwingUtilities.invokeLater(() -> done.accept(result));
          });
    }

    @Override
    public <T> void write(Supplier<T> work, Consumer<T> done) {
      editor.siteIo(work, done);
    }

    @Override
    public @Nullable Path blockList() {
      return inputs == null ? null : inputs.blockListFile();
    }

    @Override
    public void show(String title, DialogScaffold dialog) {
      dialogs.showFileDialog(title, dialog);
    }

    @Override
    public void say(String message) {
      status.message(message);
    }

    @Override
    public void created(Path file) {
      reviewedSiteChanged(new SiteDiskChange.Written(List.of(file)));
      // The engine's own watcher may not be running.
      lsp.watchedFileChanged(file, LanguageServer.FileEvent.CREATED);
      refreshSiteFiles();
    }

    @Override
    public CompletableFuture<Optional<KitPanes.Target>> openKit(Path file) {
      return kitPanes().openTarget(file, true);
    }
  }

  /// What the window answers and follows for the design file workflow.
  private final class DesignFileCoordination implements DesignFileWorkflow.Coordination {
    @Override
    public @Nullable String restoreReason() {
      return proposals.restoreReason();
    }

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
    return new WorkspaceToolbar(scope().label(), mode, this);
  }

  private Runnable mountAndObserveWorkspace() {
    assembleWorkspaceChrome();
    // An initial caret follows the same path as later source navigation.
    linkSelection();
    openAndObserveEditorFiles();
    observeKitSaves();
    var stopServerUpdates = lsp.onChange(this::serverChanged);
    var stopEngineUpdates = engines.onChange(this::engineChanged);
    return () -> {
      stopServerUpdates.run();
      stopEngineUpdates.run();
    };
  }

  private void observeKitSaves() {
    kitSaves =
        new KitSaveNotice(
            lsp,
            elementKits(),
            status,
            editor::unsavedKit,
            () -> MenuBars.dispatch(this, KitSaveNotice.SOLVE));
    editor.onKitSaved(kitSaves::saved);
  }

  private ElementKits elementKits() {
    if (elementKits == null) elementKits = new ElementKits(lsp, scope());
    return elementKits;
  }

  private void bindCommands() {
    var text = new EditorCommands(editor, editor.textCommands(), lsp, site.isDemo());
    text.bind(commands, documents);
    bindFiles(text);
    bindEditing();
    bindNavigation();
    kitCommands.bind(commands);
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

  private EditorPanel createEditor() {
    // The editor takes null for no banner, and isn't checked yet to say so.
    Function<Path, @Nullable JComponent> bannerFor = banners::bannerFor;
    return new EditorPanel(site, status::message, bannerFor, operations);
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
        () -> worldCloseBlock().show(),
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
  private static SiteMemory.@Nullable Prepared prepareSiteMemory(
      @Nullable StudioPreferences preferences,
      DemoSite site,
      SiteMemory.@Nullable Prepared prepared) {
    if (preferences == null || site.isDemo()) return null;
    return prepared == null
        ? SiteMemory.prepare(preferences.siteStatesDirectory(), new SiteScope(site))
        : prepared;
  }

  private WorkspaceEngine resolveWorkspaceEngine(@Nullable WorkspaceEngine engines) {
    return engines != null
        ? engines
        : site.isDemo()
            ? WorkspaceEngine.none()
            : WorkspaceEngine.forWindow(preferences, this, status::message);
  }

  SiteScope scope() {
    return new SiteScope(site);
  }

  private boolean engineTrusted() {
    return startup == null ? site.world().isEmpty() : startup.trusted();
  }

  private @Nullable LanguageStartup createLanguageStartup(LanguageStartup.Factory startups) {
    return preferences != null && !site.isDemo() && lsp instanceof LanguageServerSession session
        ? startups.create(site.root(), session, preferences, this.engines, this, status::message)
        : null;
  }

  private WorkspaceEngineIssues connectEngineStatus() {
    var issues = new WorkspaceEngineIssues(lsp, startup, engines, site.isDemo());
    engines.sessionState(() -> engineState().settingsState);
    return issues;
  }

  /// The window's own commands, each held back by the same rule as a built-in one.
  private SiteActions heldActions() {
    var actions = new SiteActions();
    actions.holdWhile(this::entryRefusal);
    return actions;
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
    formatSession.register(editor.formatParticipant());
    KeyBindings.install(this, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, this);
    // Focus can be outside the view, or nowhere, as when a pane is maximized and every pane leaves
    // and returns. A key still reaches the window's actions then; one a component binds itself, or
    // one that needs a text focus, keeps its priority.
    KeyBindings.install(this, WHEN_IN_FOCUSED_WINDOW, this);
    editor.bindActions(this);
    runPane.attachActions(this);
    runPane.onLocalResult(this::commandResultAction);
    runPane.onShowStop(this::showSurveyStop);
    watchRunsClosing();
  }

  private SiteTree createSiteTree(WorkspaceToolbar.Mode mode) {
    return new SiteTree(
        site,
        mode,
        new SiteTree.FileActions(
            this::openSiteFile,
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

  /// Configures the 3D view. A recorded demo's scene starts loading here, once the camera is framed
  /// on it, and is returned for the window to close; a local site has none.
  private @Nullable RecordedPreview configureSceneView(SwitchingScene worldScene) {
    view3d.setName("view3d");
    view3d.attachActions(this);
    view3d.useElements(lsp);
    // A window with no preferences cannot remember that the hint has done its work, so it would
    // show it at every open; it says nothing instead.
    if (preferences != null)
      view3d.cameraHint(() -> !preferences.viewControlsUsed(), preferences::markViewControlsUsed);
    view3d.onBlockingFinding(this::jumpTo);
    RecordedPreview recorded = null;
    if (recording != null) {
      recording
          .frame()
          .ifPresent(frame ->
              view3d.frameCamera(frame.camera(), frame.extent().minY(), false, frame.extent()));
      recorded = new RecordedPreview(recording::openScene, worldScene, view3d::showPreviewProgress);
      recorded.load();
    }
    connectRenderActions();
    return recorded;
  }

  private PlanPane createPlanPane() {
    var pane = new PlanPane(site.root(), this::renderPlan);
    pane.renders().useWorld(scope().world());
    pane.attachActions(this);
    pane.planFindings(
        (id, version) -> savedArtifacts.findings(id, version, localCommandRuns, site.root()));
    pane.world((id, version) -> savedArtifacts.planWorld(id, version, inputs.used()));
    pane.onChangeChosen(this::openReceipt);
    pane.renders()
        .onOpen(
            RenderOpening.opener(
                change -> previewCommands.move(change),
                () -> view3d.setMode(ViewMode.RENDER),
                () -> view3d.renders()));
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
      ExtensionReceipts extensionReceipts,
      CommandTargetCapture targets) {}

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
            view3d::showPlanState,
            view3d.renders(),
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
            scope(), engines, memory, preferences, savedArtifacts, display::openReceipt);
    var targets = new CommandTargetCapture(scope(), display, standing, receiptSummary);
    return new Plans(
        standing,
        display,
        savedFiles,
        notices,
        comparison,
        confirmed,
        finished,
        extensionReceipts,
        targets);
  }

  /// The plans, review and the agent are built later, so the step asks for them when it weighs. It
  /// is built before the editor's actions attach, since the Run pane asks it for a step then.
  private NextStep createNextStep() {
    return new NextStep(
        site.isDemo(),
        engines,
        lsp,
        new NextStep.Design(editor::hasUnsavedDesignFiles, editor::restoring, editor::opening),
        savedArtifacts,
        inputs,
        pendingSolves,
        () -> plans.standing(),
        new NextStep.Busy(() -> agent != null && agent.turnRunning(), () -> proposals.isOpen()));
  }

  private ReceiptSummary createReceiptSummary() {
    return new ReceiptSummary(
        id -> receiptCommand(id, "server.rollback"),
        id -> receiptCommand(id, "server.check"),
        id -> {
          if (id.equals(selectedReceiptId())) run("receipt.retry-read");
        },
        this::rollbackLine);
  }

  /// The command that rolls back a listed change, to the server its record names and the servers
  /// file this site last used. Nothing is read from disk here.
  private ReceiptSummary.@Nullable RollbackCommand rollbackLine(SiteArtifacts.Receipt receipt) {
    // A window built without preferences knows no servers file, and so no command.
    if (preferences == null) return null;
    var later = SiteArtifacts.laterStages(savedArtifacts.artifacts().receipts(), receipt);
    if (later == SiteArtifacts.LaterStages.UNKNOWN) return null;
    boolean everyStage = later == SiteArtifacts.LaterStages.APPLIED;
    var state = memory == null ? null : memory.state();
    var servers = serversFile();
    if (servers == null) return null;
    var server =
        !receipt.server().isBlank()
            ? receipt.server()
            : state != null && state.server() != null ? state.server() : "NAME";
    var engine = engines.current().map(found -> found.executable().toString()).orElse("ae");
    return new ReceiptSummary.RollbackCommand(
        CommandConfirmation.rollbackLine(engine, receipt.id(), everyStage, servers, server),
        everyStage);
  }

  private @Nullable Path serversFile() {
    if (preferences == null) return null;
    var state = memory == null ? null : memory.state();
    if (state != null && state.serversFile() != null) return state.serversFile();
    return preferences
        .serverSelection()
        .map(selection -> selection.configuration())
        .orElseGet(() -> preferences.directory().resolve("servers.json"));
  }

  private void connectRenderActions() {
    view3d
        .renders()
        .onNextStep(
            () -> run("plan.again"),
            () -> run("file.open-site"),
            Actions.get("engine.settings").name(),
            () -> run("engine.settings"));
    var world = scope().world();
    if (world == null) view3d.renders().useSite(site.root());
    else view3d.renders().useWorld(world);
    view3d.renders().onRender(this::renderPlan);
    view3d
        .renders()
        .onCameraRun(
            site.isDemo()
                ? null
                : new RenderCameraRuns(
                    scope(),
                    engines::current,
                    this::renderArchivePath,
                    mutationRuns.ownership(),
                    this::restoreWait));
    view3d.renders().onShowPlan(() -> run("view.plan"));
  }

  /// The archive Render uses for this site, or null when the site has none chosen.
  private @Nullable Path renderArchivePath() {
    return localScene == null
        ? null
        : localScene.archiveChoices().renderArchive().map(Checked::path).orElse(null);
  }

  private AnnotationsPanel createAnnotations(SiteMemory.@Nullable Prepared memory) {
    var panel =
        new AnnotationsPanel(
            site,
            layers.annotations(),
            view3d,
            this,
            memory == null ? null : memory.store().directory());
    panel.onChanged(() -> stateChanged.run());
    panel.holdWhile(this::restoreWait);
    new AnnotationLinks(selection, lsp, this::inspectorMembers, () -> inspector.currentAddress())
        .connect(panel, shapes);
    editor.onElementRename(panel::renaming);
    panel.onHistory((name, replay) ->
        editor.rememberHistory(
            name, List.of(site.root().relativize(panel.file())), replay, () -> {}, null));
    return panel;
  }

  /// The Inspector is built after the annotations panel, so its reply is read when a note is
  /// placed.
  private ElementInspector.@Nullable MemberSelection inspectorMembers() {
    var selected = inspector.currentMembers();
    return selected == null ? inspector.formMembers() : selected;
  }

  /// The preview's conflict drawing follows each preview change, so it is made here.
  private ConflictPreview connectPreviewAndFindings() {
    // The dock is built later; a conflict is only shown once the window is running.
    var conflicts =
        new ConflictPreview(
            status,
            preview,
            view3d::showConflict,
            view3d::clearConflict,
            selection,
            () -> dock.revealPreview(),
            this::run);
    marks.onFindingActions(() -> run("view.findings"), this::goToFindingSource);
    marks.onShowPlan(() -> run("view.plan"));
    marks.onPutAway(planPane::comparisonPutAway);
    marks.onPlanWanted(id -> plans.display().open(id));

    if (recording != null) connectRecordedCells();
    else preview.onTaken(reading -> view3d.useTakenCells(reading.runs(), reading.truncated()));
    preview.onPlanCells(cells -> {
      if (cells == null) view3d.clearPlanCells();
      else if (preview.isPlanUnlisted()) view3d.showUnlistedPlanCells(preview.changesBlocks());
      else view3d.showPlanCells(cells);
    });
    preview.onChange(() -> {
      refreshSliceNotice();
      view3d.updating(PreviewData.updating(lsp));
      if (!site.isDemo()) view3d.refreshDesign(lsp, site.root(), site.designFiles());
      syncDesignState();
      conflicts.previewChanged();
    });

    findings.onShown(marks::findingsShown);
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
    var recorded = Objects.requireNonNull(recording);
    if (recorded.diagnostic()) view3d.useProfile(new TestProfile());
    recording
        .frame()
        .ifPresent(
            frame -> view3d.restoreSlices(new SiteState.Slice(frame.topLayer(), null), null));
    view3d.pointerCells(ray -> recordedPointer(ray, view3d, layers, cells::ownerAt));
    if (!recording.diagnostic()) {
      view3d.onScenePick((ray, keepSelection) -> {
        var element =
            recordedPointer(ray, view3d, layers, cells::ownerAt)
                .find(() -> false)
                .map(View3dPane.Pointed::element);
        if (element.isPresent() || !keepSelection)
          selections.source().pickInPreview(element.orElse(null));
      });
    }
  }

  /// The recorded scene's search as the preview shows it now: `scene`'s tiles, cut and dimmed as
  /// `preview` draws them.
  static View3dPane.PointerPick recordedPointer(
      Ray ray, View3dPane preview, SceneSource scene, Function<Point, Optional<String>> owner) {
    return recordedPick(
        ray,
        preview.cutRegion(),
        scene.meshes(),
        scene.designMeshes(),
        preview.dimmedAlong(ray),
        owner);
  }

  /// The cell of a hit that `named` kept, which is one that has a cell.
  private static Point cellOf(WorldCellPick.Hit hit) {
    return Objects.requireNonNull(hit.cell());
  }

  /// The search for the cell a ray reaches first in a recorded scene, where the design is drawn
  /// tiles like the world. A face of the design is read when it is in front of the world's, or when
  /// it shows through ground that see-through dims.
  static View3dPane.PointerPick recordedPick(
      Ray ray,
      @Nullable CutRegion cut,
      List<TileMesh> world,
      List<TileMesh> design,
      DoublePredicate dimmed,
      Function<Point, Optional<String>> owner) {
    return cancelled -> {
      var ground = WorldCellPick.pick(ray, cut, world, cancelled);
      var building = WorldCellPick.pick(ray, cut, design, cancelled);
      var drawn =
          Optional.ofNullable(building)
              .flatMap(WorldCellPick.Hit::named)
              .map(hit ->
                  new View3dPane.Pointed(
                      cellOf(hit), owner.apply(cellOf(hit)).orElse(null), hit.exact()));
      if (building != null && (ground == null || building.distance() < ground.distance()))
        return drawn;
      var solid =
          Optional.ofNullable(ground)
              .flatMap(WorldCellPick.Hit::named)
              .map(hit -> new View3dPane.Pointed(cellOf(hit), null, hit.exact()));
      boolean through =
          building != null
              && drawn.isPresent()
              && WorldCellPick.showsThrough(
                  ray, cut, world, ground, building.distance(), dimmed, cancelled);
      return through ? drawn.map(seen -> seen.shownThrough(solid)) : solid;
    };
  }

  private @Nullable LocalScene createLocalScene(SwitchingScene worldScene) {
    if (site.isDemo()) return null;
    var scene =
        new LocalScene(
            scope(),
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
    annotations.designPicker(scene::annotationDesignPick);
    scene.attachActions(this);
    scene.onOpening(status::siteOpening);
    status.onCancelLoading("scene.cancel-loading", () -> run("scene.cancel-loading"));
    // The preview says how loading goes; the status bar takes over only while it is hidden.
    view3d.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0)
        status.previewHidden(!view3d.isShowing());
    });
    status.previewHidden(!view3d.isShowing());
    scene.onWorldDrawn(this::showBuiltWorld);
    scene.bindSetup(
        this::engineTrusted,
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
    pane.trustState(this::engineTrusted);
    pane.onNamedEdit((edit, title, done) -> {
      var waiting = proposals.restoreReason();
      if (waiting != null) done.accept(new WorkspaceEditApplier.Refused(waiting));
      else editor.applyPrintedEdit(edit, title, done);
    });
    pane.onPreviewSaving(view3d::editSaveProgress);
    var settingsFile =
        scope().inspection() == null
            ? Path.of("settings.ae")
            : Path.of(scope().inspection().assembly().name(), "settings.ae");
    site.world().ifPresent(world -> pane.useAssemblySettings(world.assembly().name()));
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
    tools.waitingForRead(editor::waitingForRead);
    tools.designFiles(site::designFiles);
    site.world()
        .ifPresent(w -> {
          var assembly = Path.of(w.assembly().name());
          drawingFile.useAssembly(assembly);
          tools.useAssembly(assembly);
        });
    return tools;
  }

  private void connectDrawingAndInspector(HostShapeDrawing drawing) {
    inspector.configureShapes(shapes, drawing);
    inspector.onPickReference((picked, cancelled) -> {
      var names =
          lsp.elements().stream()
              .map(LanguageServer.Element::name)
              .collect(Collectors.toUnmodifiableSet());
      return view3d.pickElement("Pick an element.", names::contains, picked, cancelled);
    });
    inspector.elementPictures(extensions::pictures);
    extensions.onPicturesChanged(inspector::refreshPictures);
    if (!site.isDemo())
      inspector.dataFiles(design -> new SiteDataFiles(scope(), design, lsp, this::openSiteFile));
    inspector.configureGripFocus(this::previewGripUnavailable);
    inspector.onDesignEdit(this::notice);
    inspector.onDesignEditWithdrawn(this::clearStatus);
    tools.onStateChanged(this::refreshExtensionAvailability);
    tools.onDrawingOpened(this::returnToDesign);
    tools.afterPreviewChanges(work -> previewCommands.after(work));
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
    tools.externalJobs(extensions::busy, extensions::activeJob, extensions::cancelRunning);
    tools.externalSurvey(extensions::surveying);
    tools.externalJobWaits(
        () -> siteCommands.solveAvailability().waitingForCheck(),
        () -> siteCommands.solveAvailability().surveyWaitingForCheck());
    tools.activeFile(() -> drawingFile.enginePath(editor.currentFile()));
  }

  private DesignMessages createDesignMessages() {
    return new DesignMessages(
        inspector,
        view3d::designMessage,
        lsp,
        new DesignMessages.Editing(editor::openDesignText, editor::repairChoice),
        selection,
        this::runAt,
        extensions::stopsFor,
        this::showStopInView,
        this::goToFindingSource);
  }

  private SelectionReveal connectInspectorMessagesAndSelection() {
    messages.onShowFinding(this::showFindingInPreview);
    messages.onSnapshotWorld(
        this::siteSnapshotWorld,
        () -> unavailableReason("server.fetch-world") == null,
        () -> run("server.fetch-world"));
    inspector.onMemberWritten(edit -> {
      if (extensions.memberWritten(edit)) refreshExtensionAvailability();
    });
    inspector.onHeldSubjectChanged(() -> {
      clearHeldSubject();
      notifyCommandAvailability();
    });
    inspector.onLevelSettingsChanged(tools::levelSettingsChanged);
    inspector.onSelectedRead(failed -> {
      // A press on Solve waits for the read that runs, and no longer.
      if (failed) solves.cancelPending();
      syncNeedsSolve();
    });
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
            proposals.jobStarted(
                start.started().job(), solver.component(), start.binding(), start.requestedAt()));
  }

  private AgentPanel createAgent(WorkspaceToolbar.Mode mode) {
    connectSolverJobReporting();
    var context =
        new AgentSiteContext(
            site.root(),
            selection,
            editor::currentFile,
            view3d::camera,
            findings::listed,
            inputs::used,
            annotations.file());
    var panel =
        new AgentPanel(
            mode == WorkspaceToolbar.Mode.RECORDED_DEMO,
            this,
            preferences,
            site.root(),
            scope().world(),
            documents::saveForAgent,
            context::text,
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
    var reviewSite =
        new ReviewSiteAccess(site, tree, lsp, engines, () -> disposed, editor::followDocuments);
    var review =
        new ProposalController(
            site,
            preferences,
            lsp,
            editor,
            status,
            selection,
            scene,
            reviewSite,
            new ProposalLinks());
    updateEditorRestoreReason(review);
    return review;
  }

  private boolean checkpointsPublished;

  private void updateEditorRestoreReason(ProposalController review) {
    var reason = review.restoreReason();
    // Even a legacy site may have an unfinished restore. A draft made before the worker
    // finds it would prevent retries, and a paused restore cannot save that draft.
    if (reason == null && !checkpointsPublished && preferences != null && !site.isDemo())
      reason = "Studio is checking for unfinished changes.";
    editor.restoreReason(reason);
  }

  private FindingFixPresenter createFindingFixes() {
    return new FindingFixPresenter(
        site, findings, editor, selection, dock, this, this::goToFindingSource, inline::finding);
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

  /// Opens the picker over the chart that is on screen, opening the panel when neither is.
  private void pickProfileMarker() {
    if (view3d.profileShowing()) {
      view3d.chooseProfileMarker();
      return;
    }
    dock.focusPane(WorkspacePanes.PROFILE);
    // A pane just revealed takes its size on a later turn, and the picker is placed by it.
    SwingUtilities.invokeLater(view3d::chooseProfileMarker);
  }

  private ProfilePane createProfilePane() {
    view3d.onProfileFrame(previewCommands::move);
    var pane =
        new ProfilePane(
            panes, view3d.profilePanel(), view3d::hasProfiles, this::notifyCommandAvailability);
    view3d.onProfileSources(pane::sync);
    workFocus.bindEscape(pane.component());
    return pane;
  }

  private void connectDock() {
    workFocus.install();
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
    dock.onPaneClosed(this::paneClosed);
    dock.onPaneOpened(this::paneOpened);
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
    add(solvePreview, BorderLayout.CENTER);
    status.setEngine(serverStatus.control());
    add(status, BorderLayout.SOUTH);
    fillStatus();
  }

  private void openAndObserveEditorFiles() {
    if (recording != null)
      recording
          .editorStart()
          .forEach(start -> editor.open(start.file(), start.line(), start.column()));
    else if (!presentation.reopensTabs()) editor.open(site.initialFile());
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
      tools.editorChanged();
      stateChanged.run();
      refreshCommandAvailability();
    });
  }

  private void scheduleWorkspaceStartup() {
    // Before the language service starts, so the forms of a site nobody has trusted have it too.
    if (!site.isDemo()) this.engines.locate();
    if (startup != null) {
      startup.onChange(this::serverChanged);
      startup.onTrustGranted(() -> {
        extensions.trustGranted();
      });
      // After the window is shown, so a question has a window to sit over.
      if (scope().inspection() == null) SwingUtilities.invokeLater(startup::begin);
      else startup.bindWorld(scope(), () -> proposals.restoreReason() == null);
    }
    SwingUtilities.invokeLater(() -> proposals.begin(this::checkpointsOpened));
  }

  private Runnable checkpointsOpenedForTest = () -> {};

  private void checkpointsOpened() {
    if (disposed) return;
    checkpointsPublished = true;
    updateEditorRestoreReason(proposals);
    if (scope().inspection() != null) {
      var reason = proposals.restoreReason();
      if (reason != null) {
        status.message(reason);
        return;
      }
      if (startup != null) startup.begin();
      showSettlement();
    }
    extensions.checkpointsOpened();
    checkpointsOpenedForTest.run();
  }

  void onCheckpointsOpenedForTest(Runnable listener) {
    checkpointsOpenedForTest = listener;
  }

  /// Every part exists now, so the extensions get their places before anything starts.
  private void startWorkspace() {
    profilePane = createProfilePane();
    extensions.mount(extensionHost, extensionPlaces());
    presentation.restore(dock);
    workspaceLayout.restore();
    scheduleWorkspaceStartup();
    watchWorkspaceInputs();
  }

  private WorkspaceExtensions createLocalExtensions() {
    return preferences != null && !site.isDemo()
        ? new ExtensionWorkspace(
            scope(),
            preferences.directory(),
            selection,
            lsp,
            new ExtensionCamera(view3d),
            view3d::pickElement,
            () -> startup != null && startup.initialTrustGranted(),
            this::refreshExtensionAvailability)
        : new NoExtensions();
  }

  private void watchWorkspaceInputs() {
    unsubscribeCommandRuns = runs.following().watch();
    unsubscribeOperations =
        operations.onAvailabilityChanged(() -> {
          if (disposed) return;
          proposals.fileOperationsChanged();
          notifyCommandAvailability();
        });
    files.watch(
        proposals::designFileChanged,
        paths -> {
          plans.savedFiles().invalidate(paths);
          runs.settlement().historyChanged(paths);
        },
        this::siteFilesChanged,
        this::artifactWatchFailed);
    refreshArtifacts();
  }

  void stopWatchingSiteForTest() {
    files.stopWatching();
  }

  /// Gives the site watcher a notice of `paths`, which a test sends late. False while the watch is
  /// still being registered.
  boolean siteNoticeForTest(List<Path> paths) {
    return files.noticeForTest(paths);
  }

  /// Hears each batch the site watcher reports, its paths or null when they are not known.
  void onSiteFilesForTest(Consumer<List<Path>> listener) {
    siteFilesHeard = listener;
  }

  private void artifactWatchFailed(Exception failure) {
    if (disposed) return;
    // The debounce cannot deliver the replacement read after the watcher stops.
    if (savedArtifacts.facts().designs().containsValue(PlanDesignMatch.CHECKING))
      refreshArtifacts();
    String text =
        site.world().isPresent()
            ? "Studio can’t watch for changes to world files."
            : "Studio can’t watch for changes to site files.";
    status.persistentProblem(
        text,
        "status.details",
        "Details",
        () ->
            problems.details(
                site.world().isPresent() ? "World file watching" : "Site file watching",
                text,
                WorkspaceProblems.failureText(failure),
                "file.refresh-site",
                actionName(Actions.get("file.refresh-site")),
                () -> run("file.refresh-site")));
  }

  @Nullable Rectangle savedWindowBounds(List<WindowPlacement.Screen> available) {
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
      drawingFile.shown(file);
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
    editor.selectedElement(name);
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
    return scope().label() + (file == null ? "" : " · " + file);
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
    return selected != null
        && selected.area() == focused
        && (editor.isBusy() || proposals.restoreReason() != null);
  }

  @Override
  public boolean isActionSelected(String id) {
    return switch (id) {
      case "view.workspace-labels", "view.preview-labels" ->
          dock != null && dock.sidebarSelected(id);
      case "app.reopen-sites" -> preferences == null || preferences.reopenSitesAtStartup();
      case "view.soft-wrap-source" -> editor.softWrap();
      case "view.show-commands" -> preferences != null && preferences.showCommands();
      case "app.skip-solve-preview" -> preferences != null && preferences.skipSolvePreview();
      case "view.pin-inspector" -> inspectorPinOn();
      case "view.inspector-follow" -> inspector.following();
      case "scene.toggle-world" ->
          localScene != null && localScene.hasScene() && localScene.worldShown();
      case "scene.toggle-design" ->
          localScene != null && localScene.hasScene() && localScene.designShown();
      case "scene.toggle-plan" -> marks.planVisible();
      case "scene.toggle-findings" -> marks.findingsVisible();
      case "scene.show-before" -> view3d.comparedChanges().side() == PlanChangesView.Side.BEFORE;
      case "scene.show-after" -> view3d.comparedChanges().side() == PlanChangesView.Side.AFTER;
      case "scene.show-split" -> view3d.comparedChanges().side() == PlanChangesView.Side.SPLIT;
      case "scene.toggle-highlight" -> view3d.comparedChanges().highlighted();
      case "scene.toggle-outlines" -> view3d.outlinesShown();
      case "scene.see-through-selection" -> view3d.seesThroughToSelection();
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

  /// A pane was closed. A plan the Plan pane was still reading stops being read.
  void paneClosed(String id) {
    if (id.equals("plan") && !disposed) plans.display().paneClosed();
  }

  /// A pane was opened again.
  void paneOpened(String id) {
    if (id.equals("plan") && !disposed) plans.display().paneOpened();
  }

  /// Native docking changes also update the window menu.
  private void arrangementChanged() {
    if (disposed) return;
    notifyCommandAvailability();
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

  /// The settings that a command saves to. Such a command's reason refuses a window without them.
  private StudioPreferences savedPreferences() {
    return Objects.requireNonNull(preferences);
  }

  private void toggleReopenSites() {
    try {
      var settings = savedPreferences();
      settings.setReopenSitesAtStartup(!settings.reopenSitesAtStartup());
      arrangementChanged();
    } catch (IOException failure) {
      showWorkspaceProblem(
          "app.reopen-sites",
          actionName(Actions.get("app.reopen-sites")),
          "Studio couldn’t save your startup setting.",
          failure,
          this::toggleReopenSites);
    }
  }

  // The parts built before the finding navigator take these, so they reach it once it exists.
  private void openFinding(Findings.Finding finding) {
    findingNavigation.open(finding);
  }

  private void goToStopSource(ReportedStop stop) {
    var place = stop.value().place().orElse(null);
    var subject = stop.value().subject().orElse(null);
    if (place == null || subject == null || stop.earlierDesign()) return;
    var assembly = site.world().map(world -> Path.of(world.assembly().name())).orElse(null);
    if (!DesignFiles.acceptsElements(place.file(), assembly)
        || !DesignFiles.isDesign(site.root(), place.file())) return;
    findingNavigation.checked(
        DiagnosticLocation.from(place),
        () -> extensions.stopsFor(subject.element()).contains(stop));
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
      Supplier<@Nullable String> blocked,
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
    return proposals.agentOwnsDisk() || agent != null && agent.turnRunning();
  }

  private boolean solveBlocked() {
    return proposals != null && (proposals.restoreReason() != null || agentWriting());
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
    view3d.elementsChanged();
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
    kitSaves.languageChanged();
    if (kitPanes != null) kitPanes.elementsChanged();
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
    public @Nullable String planPreparationReason() {
      return WorkspaceView.this.planPreparationReason();
    }

    @Override
    public @Nullable String toolbarStep() {
      return toolbarCommands().stream().findFirst().orElse(null);
    }

    @Override
    public @Nullable PlanStep stepBeforePlan() {
      return WorkspaceView.this.stepBeforePlan();
    }

    @Override
    public @Nullable String unavailableReason(String id) {
      return WorkspaceView.this.unavailableReason(id);
    }

    @Override
    public boolean primaryCommand(String id) {
      return WorkspaceView.this.primaryCommand(id);
    }

    @Override
    public @Nullable String applyBlocked() {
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
      marks.chosen(plans.display().selectedPlanId());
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
      // Only extension modules listen, so a window that hosts none tells nobody.
      if (lsp instanceof LanguageServerSession session) session.designChanged();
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
    public void afterFilePublication(Runnable ready) {
      operations.whenIdle(ready);
    }

    @Override
    public Registration outlineRunStop(Span span) {
      if (!view3d.isShowing()) dock.revealPreview();
      var outline = view3d.showRunStop(span);
      if (memory != null) memory.changed();
      return outline;
    }

    @Override
    public Object siteState() {
      return Arrays.asList(siteChanges, inputs.used().snapshot());
    }

    @Override
    public ActionContext actions() {
      return WorkspaceView.this;
    }

    @Override
    public void changed() {
      if (disposed) return;
      updateEditorRestoreReason(proposals);
      inspector.refreshDrawingAvailability();
      view3d.renders().cameraHeldChanged();
      fillStatus();
      // A review that opens or closes changes the Plan pane's next step.
      refreshPlanLead();
      notifyCommandAvailability();
      stateChanged.run();
    }

    @Override
    public @Nullable String solveAction() {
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
    public @Nullable String selectedTaskPane() {
      return disposed ? null : dock.selectedTaskPane();
    }

    @Override
    public void focusPane(String id) {
      if (!disposed) dock.focusPane(id);
    }

    @Override
    public void openFinding(Findings.Finding finding) {
      if (!disposed && finding.diagnostic() != null) WorkspaceView.this.openFinding(finding);
    }

    @Override
    public void openRelated(LanguageServer.Diagnostic diagnostic, FindingPlace place) {
      if (!disposed) findingNavigation.related(diagnostic, place);
    }

    @Override
    public Registration showProposalOverlay(Viewport.Overlay overlay, Consumer<Runnable> guard) {
      return view3d.showProposalOverlay(overlay, guard);
    }

    @Override
    public void revealProposalOverlay(View3dPane.ProposalSlices slices) {
      if (disposed) return;
      dock.showPane("camera");
      returnToDesign();
      view3d.revealProposalOverlay(slices);
    }

    @Override
    public Registration showProposedBoxes(Viewport.Overlay overlay) {
      return view3d.showProposedBoxes(overlay);
    }

    @Override
    public Registration showProposedKit(Path staged, Path destination, String text) {
      return disposed ? () -> {} : kitPanes().openProposed(staged, destination, text);
    }

    @Override
    public ElementShapes.@Nullable ShapeId currentAddress() {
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
  @Nullable String selectedElementForTest() {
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
  @Nullable DesignAddress shownAddressForTest() {
    return shapeNavigation.reviewAddress();
  }

  /// The drawing tools, for tests.
  ToolPanel toolsForTest() {
    return tools;
  }

  // Null opens the real window; a test replaces it to see which page a command asks for.
  private @Nullable Consumer<SettingsDialog.@Nullable Page> settingsOpener;

  private void showSettings(SettingsDialog.@Nullable Page page) {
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
  void configureSettings(Consumer<SettingsDialog.@Nullable Page> opener) {
    settingsOpener = opener;
  }

  /// The engine connection dialog's content for this site, as Change world snapshot… opens it.
  LanguageConnectionPanel engineConnection() {
    var panel =
        new LanguageConnectionPanel(
            scope(),
            (LanguageServerSession) lsp,
            engines,
            new LanguageConnectionPanel.AssetArchive(
                // The window opens only for a site other than the demo, which has a local scene.
                Objects.requireNonNull(localScene)::selectedArchive,
                () -> run("scene.choose-assets"),
                () -> run("scene.clear-assets")),
            new LanguageConnectionPanel.SiteTrust(
                this::engineTrusted,
                () -> run("language.trust"),
                () -> entryRefusal("language.start")),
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
    return nextStep.commands();
  }

  @Override
  public @Nullable String toolbarWaitReason(String id) {
    return nextStep.waitReason(id);
  }

  /// The component that owns the selected element, or empty when none is selected.
  private String selectedComponent() {
    if (selection.current() == null) return "";
    for (var element : lsp.elements())
      if (selection.current().equals(element.name())) return element.component();
    return "";
  }

  /// The extension's reader for a level setting of `element`, the element the Inspector shows. A
  /// held Inspector's element need not be the selection, so the address never comes from it.
  private ToolSession.@Nullable LevelReach levelReach(
      WorkspaceClient.ElementRef element, String member, int row, @Nullable String field) {
    var address =
        new Jobs.Subject(
            element.name(),
            member,
            row < 0 ? OptionalInt.empty() : OptionalInt.of(row),
            Optional.ofNullable(field));
    return extensions.levelReach(element.component(), address);
  }

  private void clearSolveOwners() {
    solveOwners.clear();
  }

  /// A selection with a solve of its own, or on a demo site, needs no solving element.
  private void syncSolveOwners(ElementInspector.@Nullable MemberSelection selected) {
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

  private @Nullable CompletableFuture<List<LanguageServer.Element>> findSolveOwners(
      SolveOwnerLookup.Lookup lookup) {
    var declaration = RetainedDeclaration.find(lsp, lookup.element(), lookup.file());
    return declaration == null
        ? null
        : SolveOwners.find(site.root(), lsp, declaration.element(), lookup.snapshot());
  }

  private void goToSolvingElement() {
    var owners = solveOwners.owners();
    if (owners.size() == 1) goToElement(owners.getFirst());
    else selections.elements().show(owners, this::goToElement);
  }

  /// Says what is true of the design to the preview, which makes its sentences from it.
  private void syncDesignState() {
    if (view3d == null || lsp == null || site.isDemo()) return;
    view3d.designFacts(
        DesignState.site(lsp, PreviewData.updating(lsp))
            .withStop(extensions.anyStop())
            .withReview(proposals.isOpen())
            .withDrawingTools(toolbar != null && toolbar.hasDrawingTools()));
  }

  private void syncNeedsSolve() {
    syncDesignState();
    if (toolbar == null) return;
    var report = solves.refresh();
    var solve = report == null ? null : report.standing();
    var recall = solve == null ? solves.rememberedSolve() : null;
    var availability = siteCommands.solveAvailability();
    boolean waiting = availability.waitingForCheck();
    var needed = solve == null ? availability.unselectedNeed() : null;
    // A solve the design waits for comes before running the last one again. Its action says itself
    // why it can't run.
    if (needed != null) toolbar.solveStatus(null, null, waiting, needed);
    else
      toolbar.solveStatus(
          solve,
          availability.blockedReason(report, recall),
          waiting,
          recall == null ? null : WorkspaceToolbar.Unselected.last(recall.name()));
    if (localScene != null) localScene.solveStatus(solve);
    view3d.cellRoleNames(extensions.cellRoleNames(selectedComponent()));
  }

  private ElementSolveWorkflow createElementSolves() {
    return new ElementSolveWorkflow(
        lsp, pendingSolves, selection, siteActions, () -> extensions.solving(), this::solveBlocked);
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
  private @Nullable String openToolbarPlanCommand(String id, PlanFreshness freshness) {
    var reason = nextStep.planCommandRefusal(id, freshness, commands.unavailableReason(id));
    if (reason == null)
      openPlanCommand(
          NextStep.planForm(id),
          plans.targets().catalogPlan(freshness, freshness.facts().newestPlan()));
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
    if (marks != null) marks.worldSnapshot(inputs.used().snapshot());
  }

  DocumentActions documentsForTest() {
    return documents;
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
  private @Nullable String applyCommandReason() {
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

  private void solveWaitingChanged() {
    if (disposed) return;
    if (!solvePreview.waiting()) extensions.solveAnswered();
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
    if (solvePreview != null) solvePreview.refresh();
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
    planPane.showCatalog(artifacts, savedArtifacts.dates(), plans.display().selectedId());
    var displayed = plans.display().displayed();
    if (displayed != null) planPane.updateMetadata(plans.standing().metadata(displayed));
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

  /// Runs on the EDT after the site's files changed on disk or a command finished. Open tabs follow
  /// the disk too, since the engine checks an open file's text rather than the file.
  ///
  /// @param paths what changed, or null when that is not known
  private void siteFilesChanged(List<Path> paths) {
    if (disposed) return;
    siteChanges++;
    siteFilesHeard.accept(paths);
    forms.slots().artifactsChanged(paths);
    var form = forms.review().panel();
    if (form != null) form.siteFilesMayHaveChanged(paths);
    editor.followDisk();
    refreshArtifacts();
  }

  /// Studio writers report directly because the site watcher can lag or be disabled.
  void reviewedSiteChanged(SiteDiskChange change) {
    if (disposed) return;
    siteChanges++;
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
    editor.followDocuments();
    tree.setDeclaredComponents(state.components());
    tree.refresh();
    siteCommands.engineConnection().refreshStored();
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

  private void renderPlan(String id) {
    run("plan.render", id);
  }

  /// What became of the world after the site's own world snapshot was fetched, by the rule the Plan
  /// pane uses for a plan made from it, or null while its tick is still being read.
  private PlanHistory.@Nullable World siteSnapshotWorld() {
    return savedArtifacts.siteWorld(inputs.used());
  }

  private @Nullable String configuredServer() {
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
      WorldSettlementCommand settlement,
      OperationNotices notices,
      LastWorldChange last,
      CommandRunFollowing following) {
    /// Drops what a check or a run history reports from now on.
    void close() {
      verification.close();
      following.close();
    }
  }

  private Runs createRuns(@Nullable Predicate<String> followUpRead) {
    var verification = createOperationVerification();
    var check = new OperationVerificationCommand(verification, !site.isDemo(), followUpRead);
    var notices = new OperationNotices(status, verification, siteActions, this::run);
    var following =
        new CommandRunFollowing(site.root(), localCommandRuns, mutationRuns, new RunUpdates());
    var last = new LastWorldChange(check, result -> planPane.result(result));
    return new Runs(verification, check, createSettlement(), notices, last, following);
  }

  /// What the window updates as the site's runs change.
  private final class RunUpdates implements CommandRunFollowing.Updates {
    @Override
    public void planRuns(List<LocalCommandRuns.Entry> planRuns) {
      for (var run : planRuns) forms.planning().started(run);
    }

    @Override
    public void runsChanged(
        List<LocalCommandRuns.Entry> history, LocalCommandRuns.@Nullable Entry rendering) {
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
    public void worldCommandRunning() {
      forgetReportedMarker();
      runs.last().running();
    }

    @Override
    public void worldCommandFinished(MutationRuns.Run run) {
      forgetReportedMarker();
      runs.last().finished(run);
      runs.settlement().worldCommandFinished(run);
    }

    @Override
    public void ownershipChanged(boolean worldCommandActive) {
      if (!worldCommandActive) status.clearProblem(WorldCloseBlock.KEY);
      var form = forms.review().panel();
      // The review's admission follows ownership even when no catalog refresh is due.
      if (form != null) form.siteFilesMayHaveChanged(List.of());
    }
  }

  /// A new Apply or Roll back replaces what an earlier result marked in the 3D view.
  private void forgetReportedMarker() {
    if (marks != null) marks.forgetUnlisted();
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
    marks.buildChecked(state);
    showBuiltWorld();
    runs.notices().changed(state);
    runs.last().checked(state);
    refreshCommandAvailability();
  }

  /// A check reads the world before the scene has drawn it, so the comparison of a verified build
  /// stays until the scene says which world it drew.
  private void showBuiltWorld() {
    if (standInWorld != null) standInWorld.get().ifPresent(marks::worldDrawn);
    else if (localScene != null) localScene.drawnWorld().ifPresent(marks::worldDrawn);
  }

  /// A test's answer to which world is drawn, since no scene draws one without an engine.
  void drawnWorldForTest(Supplier<Optional<String>> world) {
    standInWorld = world;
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
    serverStatus.follow(engineStage);
    siteCommands.engineProblems().refresh();
    refreshTasks();
    status.setFindings(FindingCount.item(lsp, () -> run("view.findings")));
    fillAgentStatus();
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
  @Nullable LocalScene localScene() {
    return localScene;
  }

  /// The selected command target can change before the Plan pane has read it.
  @Nullable String selectedPlanId() {
    return plans.display().selectedPlanId();
  }

  @Nullable String selectedReceiptId() {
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
    if (result.status() == PlanInspection.Status.UNVERIFIED)
      marks.showPlan(scope(), id, inspected.recorded().snapshot());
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

  @Nullable CommandTarget commandTarget(CommandForm form, String id) {
    return plans.targets().target(form, id);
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

  private void jumpTo(LanguageServer.@Nullable Diagnostic diagnostic) {
    findingNavigation.jumpTo(diagnostic);
  }

  void showConflict(String element) {
    conflicts.show(element);
  }

  private void showFindingInPreview(Findings.@Nullable Finding finding) {
    if (finding != null
        && finding.cells().isEmpty()
        && finding.diagnostic() instanceof LanguageServer.Diagnostic diagnostic
        && PreviewData.isConflict(diagnostic)) {
      for (var element : lsp.shownElements()) {
        if (PreviewData.isConflictOn(diagnostic, element.name())) {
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
    findings.bind(commands);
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
        (change, dropped) -> previewCommands.move(change, dropped),
        this::dispatch,
        this::arrangementChanged);
  }

  private Registration showSurveyStop(JobClient.Stop stop) {
    if (disposed) return () -> {};
    if (!view3d.isShowing()) dock.revealPreview();
    returnToDesign();
    return view3d.showSurveyStop(stop.box());
  }

  // An outline shown from Runs goes when the pane is closed, not when it is behind another tab or
  // set aside for a maximized pane.
  private void watchRunsClosing() {
    runPane.addHierarchyListener(event -> {
      var moved = HierarchyEvent.SHOWING_CHANGED | HierarchyEvent.PARENT_CHANGED;
      if ((event.getChangeFlags() & moved) == 0) return;
      // A pane being moved is docked again by the time this runs.
      SwingUtilities.invokeLater(() -> {
        if (!disposed && dock.maximizedPane() == null && !dock.isOpen("run"))
          runPane.clearShownStop();
      });
    });
  }

  private void showStopInView(@Nullable Span span, @Nullable Span setting) {
    if (span != null && !view3d.isShowing()) dock.revealPreview();
    view3d.showStop(span, setting);
    if (span != null && memory != null) memory.changed();
  }

  void applyDesignEdit(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
    var waiting = proposals.restoreReason();
    if (waiting != null) {
      done.accept(new WorkspaceEditApplier.Refused(waiting));
      return;
    }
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
  public boolean designUndoAt(@Nullable Component focused) {
    return designHistoryAt(focused, false);
  }

  private boolean designHistoryAt(@Nullable Component focused, boolean redo) {
    if (focused == null || kitTabAt(focused) != null) return false;
    if (focused instanceof JTextComponent) {
      var history = FieldHistory.at(focused);
      return history != null && history.usesDesignHistory(redo);
    }
    // Anywhere else in this window that is not a text editor: toolbar, panes, preview, Inspector.
    // Text keeps its own history, and another window's focus is not this site's design.
    var window = SwingUtilities.getWindowAncestor(this);
    return window == null || SwingUtilities.getWindowAncestor(focused) == window;
  }

  /// The tab of the `.aekit` kit whose grid side holds `focused`, or null.
  private EditorPanel.@Nullable Tab kitTabAt(@Nullable Component focused) {
    var document = kitPanes == null ? null : kitPanes.documentAt(focused);
    return document == null ? null : editor.tabOfDocument(document);
  }

  @Override
  public @Nullable OwnHistory ownHistoryAt(@Nullable Component focused) {
    var tab = kitTabAt(focused);
    if (tab == null) return null;
    var text = editor.textCommands();
    return new OwnHistory() {
      @Override
      public @Nullable String unavailableReason(boolean redo) {
        if (text.canStep(tab, redo)) return null;
        var refused = text.stepRefusal(tab);
        if (refused != null) return refused;
        return redo ? "This kit has no edit to redo." : "This kit has no edit to undo.";
      }

      @Override
      public void step(boolean redo) {
        text.step(tab, redo);
      }
    };
  }

  @Override
  public String historyActionName(boolean redo, Component focus) {
    var kit = kitTabAt(focus);
    if (kit != null) return editor.historyName(redo, kit);
    if (designHistoryAt(focus, redo)) return editor.historyName(redo, true);
    var source = editor.selectedEditor();
    return source != null && source.area() == focus
        ? editor.historyName(redo, false)
        : redo ? "Redo" : "Undo";
  }

  @Override
  public String paletteActionName(StudioAction action) {
    if (action.id().equals(ProposalController.UNDO_KEEP)
        || action.id().equals(ProposalController.REDO_KEEP))
      return proposals.keepActionName(action.id(), action.name());
    var caption = proposals.actionCaption(action.id());
    if (!caption.isEmpty()) return caption;
    return actionName(action);
  }

  @Override
  public CommandTargets captureCommandTargets() {
    var review = proposals.captureReviewFileTarget();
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
  public boolean worldWorkspace() {
    return site.world().isPresent();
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
      case "solve.cancel" -> {
        return siteCommands.solveAvailability().surveyWaitingForCheck()
            ? ToolPanel.CANCEL_SURVEY
            : action.name();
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
      var id = drawingCommands.activeLevel();
      var level = id == null ? null : shapes.level(id).orElse(null);
      if (level != null) return MemberNames.pickLevel(level.name());
      var candidate = shapeDrawing.otherLevel();
      if (candidate != null) return MemberNames.pickLevel(candidate.label());
    }
    return worldWorkspace() ? WorldLabels.workspace(action) : action.name();
  }

  CompletableFuture<Optional<String>> undoDesignEdit() {
    return editing.replay().undo();
  }

  CompletableFuture<Optional<String>> redoDesignEdit() {
    return editing.replay().redo();
  }

  @Nullable PlanComparisonBrowser activeComparison() {
    return plans.comparison().active();
  }

  @Override
  public void run(String id) {
    dispatch(id, selectedPlanId(), selectedReceiptId());
  }

  private void run(String id, @Nullable String plan) {
    dispatch(id, plan, null);
  }

  private void dispatch(String id, @Nullable String plan, @Nullable String receipt) {
    dispatch(id, () -> commands.dispatch(id, plan, receipt));
  }

  private void dispatch(String id, Supplier<@Nullable String> command) {
    if (disposed) return;
    var waiting = entryRefusal(id);
    if (waiting != null) {
      status.message(waiting);
      return;
    }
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
    if (id.equals(ProposalController.ACCEPT) && proposals.deferSolveAcceptance(reason)) return;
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
    commands.bind(
        "app.skip-solve-preview",
        () -> savedPreferences().setSkipSolvePreview(!savedPreferences().skipSolvePreview()),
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
    messages.bind(commands);
    commands.bind("design.cancel-save", inspector::cancelSave, inspector::cancelSaveUnavailable);
    commands.bind(
        "finding.open-element",
        () -> jumpTo(inspector.firstFinding()),
        () -> inspector.firstFinding() == null ? "The selected element has no finding." : null);
    inline.bind(commands);
  }

  private void bindFiles(EditorCommands text) {
    commands.bind(
        "file.cancel-refresh",
        () -> status.runAction("file.cancel-refresh"),
        () ->
            files.refreshing()
                ? null
                : site.world().isPresent()
                    ? "No world file refresh is running."
                    : "No site file refresh is running.");
    commands.bind("file.open-plan", this::choosePlan);
    commands.bind(
        "file.start-from-server",
        // The reason below refuses the command without saved preferences.
        () ->
            StartFromServer.show(
                this, Objects.requireNonNull(preferences), mutationRuns.ownership(), openSite),
        () ->
            preferences == null
                ? "Studio settings are unavailable, so you can’t start a world from a server."
                : null);
    commands.bind("file.open-site", this::chooseSite);
    commands.bind("file.choose-recent-site", this::showRecentSites);
    commands.unavailable(
        "Choose a recent folder from the welcome screen.",
        "file.open-recent-site",
        "file.locate-recent-site",
        "file.retry-recent-site");
    commands.unavailable(
        "Manage missing folders from the welcome screen.",
        "file.toggle-missing-sites",
        "file.remove-missing-site",
        "file.remove-missing-sites");
    commands.bind("file.refresh-site", this::refreshSiteFiles);
    designFileWorkflow.bind(commands);
    tree.bind(commands);
    tree.attachActions(this);
    commands.bind(
        "file.show-in-site-tree",
        () -> {
          dock.showPane("site");
          tree.showFile(editor.currentFile());
        },
        () -> {
          var reason = text.fileReason();
          if (reason != null) return reason;
          return tree.hasFileRow(editor.currentFile())
              ? null
              : site.world().isPresent()
                  ? "This file has no row in the World tree."
                  : "This file has no row in the Site tree.";
        });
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
    var empty = kit == null ? focusedEmptyKit() : null;
    if (kit != null) kitPanes().save(kit);
    else if (empty != null) kitPanes().saveDocument(empty.document());
    else documents.saveCurrent();
  }

  private @Nullable String saveReason(EditorCommands text) {
    var kit = focusedKit();
    var empty = kit == null ? focusedEmptyKit() : null;
    if (empty != null) {
      if (empty.readOnly() != null) return empty.readOnly();
      if (empty.text().saving()) return "Wait for the kit to finish saving.";
      return empty.text().unsaved() ? null : "The kit has no unsaved changes.";
    }
    if (kit == null) {
      var reason = text.fileReason();
      return reason != null ? reason : editor.currentReadOnlyReason();
    }
    if (kit.readOnlyReason() != null) return kit.readOnlyReason();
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
    editing.format().bind(commands);
  }

  private void attachCommandActions(JDialog dialog) {
    LocalCommandPanel.attachActions(dialog, this, memory, siteCommands.servers()::recover);
  }

  private void bindNavigation() {
    commands.bind(
        "go.select-element-in-preview",
        this::showCaretElement,
        () -> editor.editorElementAtAction().isPresent() ? null : "Place the caret in an element.");
    commands.bind("go.file", () -> filePicker().show(this));
    commands.bind(
        "file.open-kit",
        () -> kitPanes().chooseKit(),
        () -> site.isDemo() ? "Open a site of your own to paint kits." : null);
    commands.bind("kit.switch-view", this::switchKitView, this::switchKitViewReason);
    commands.delegate(
        id -> kitPanes().orbit(id),
        id -> kitPanes == null ? KitPanes.NO_PREVIEW : kitPanes.orbitUnavailable(),
        KitPreviewCanvas.ORBIT_ACTIONS.toArray(String[]::new));
    commands.bind("go.element", this::showElementNavigator, this::elementNavigationReason);
    var lines = new GoToLineDialog(editor::currentFile, editor::goToLine, editor::focusText, this);
    commands.bind("go.line", lines::show, () -> editor.canGoToLine() ? null : "Open a file first.");
  }

  /// From the grid with the keyboard to its text, from a kit's text to its grid, and otherwise from
  /// the grid on screen to its text. Each keeps the place where the engine can name it.
  private void switchKitView() {
    if (kitPanes != null && kitPanes.showTextFromKeys()) return;
    var tab = editor.current();
    var file = editor.currentFile();
    if (tab != null && file != null && isSiteKit(file)) {
      var area = tab.editor.area();
      kitPanes()
          .showGrid(file, tab.buffer.document().path(), area.getText(), area.getCaretPosition());
    } else if (kitPanes != null) kitPanes.showText(kitPanes.shownView());
  }

  private @Nullable String switchKitViewReason() {
    if (kitPanes != null && kitPanes.keysWithoutText()) return "This kit has no text to show.";
    var shown = kitPanes != null && (kitPanes.keysOnGridSide() || kitPanes.shownView() != null);
    return shown || isSiteKit(editor.currentFile()) ? null : "Open a kit first.";
  }

  private boolean isSiteKit(@Nullable Path file) {
    return !site.isDemo() && file != null && KitFiles.isKit(file);
  }

  private @Nullable String elementNavigationReason() {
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
    selections.elements().show(lsp.elements(), this::goToElement);
  }

  private void bindPanes() {
    commands.bind("view.theme-dark", () -> changeTheme.accept(Theme.DARK));
    commands.bind("view.theme-light", () -> changeTheme.accept(Theme.LIGHT));
    commands.bind("view.theme-hc", () -> changeTheme.accept(Theme.HIGH_CONTRAST));
    commands.bind("view.soft-wrap-source", this::toggleSourceSoftWrap);
    commands.bind(
        "view.show-commands",
        () -> savedPreferences().setShowCommands(!savedPreferences().showCommands()),
        () ->
            preferences == null
                ? "Studio can’t save preferences without its settings folder."
                : null);
    commands.bind("view.site", () -> dock.togglePane("site"));
    commands.bind("view.plan", () -> dock.togglePane("plan"));
    commands.bind("view.inspector", () -> dock.togglePane("inspector"));
    commands.bind("view.annotations", () -> dock.togglePane("annotations"));
    commands.bind("view.3d", () -> dock.togglePane("view3d"));
    commands.bind("view.editor", () -> dock.focusPane("editor"));
    commands.bind("view.findings", () -> findings.show(status));
    commands.bind(
        "view.profile-panel",
        () -> dock.focusPane(WorkspacePanes.PROFILE),
        () ->
            view3d.hasProfiles()
                ? null
                : site.world().isPresent()
                    ? "No extension supplies a profile for this world."
                    : "No extension supplies a profile for this site.");
    commands.bind(
        "view.pick-profile-marker",
        this::pickProfileMarker,
        view3d::profileMarkerUnavailableReason);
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
            plans.display().displayed() != null ? null : "Open a plan to see its material counts.");
    inspectorPin.bind(commands);
    commands.bind(
        EditorPanel.DISMISS_MOVE_NOTICE,
        editor::dismissMoveNotice,
        () -> editor.moveNotice().isPresent() ? null : "No block move message is showing.");
    commands.bind(
        "annotations.frame",
        () -> {
          dock.revealPreview();
          previewCommands.after(() -> annotations.run("annotations.frame"));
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
    var window = siteCommands.engineConnection();
    var connection = new EngineCommands(lsp, startup, engines, site.isDemo(), window::panel);
    connection.bind(
        commands,
        engineStage::restart,
        () -> showSettings(SettingsDialog.Page.ENGINE),
        window::open);
    siteCommands.engineProblems().bind(commands);
    commands.bind(
        "engine.settings",
        () -> showSettings(SettingsDialog.Page.ENGINE),
        () -> exploringSample() ? connection.demoReason() : null);
    commands.bind("engine.details", () -> serverStatus.showDetails(engineStage));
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
    forms.savedPlans().bind(commands);
    plans.display().bind(commands);
    planPane.bind(commands, () -> plans.display().displayed() != null);
    forms.planning().bind(commands);
    commands.bind(CommandFlow.STAGING, forms.staging()::open, this::stagingReason);
  }

  /// The plans the last read listed, and those created or selected since that it may not list yet.
  /// Run history outlives a deleted plan, so it counts only until the read in flight can settle it.
  private KnownPlans knownPlans() {
    return KnownPlans.of(
        savedArtifacts,
        selectedPlanId(),
        artifactReads.scanning(),
        () -> localCommandRuns.historyForCanonical(site.root(), "planGeneration"));
  }

  private @Nullable String renderCommandReason() {
    return engines.current().isEmpty()
        ? "Choose an engine first."
        : unavailableReason("plan.render");
  }

  private @Nullable String comparedPlanReason(
      CommandForm form, PlanComparisonBrowser.PlanRead plan) {
    var reason = form == CommandForm.APPLY ? applyCommandReason() : renderCommandReason();
    return planPane.inspectedReason(form, plan.id(), plan.result(), reason);
  }

  private void openComparedPlan(CommandForm form, PlanComparisonBrowser.PlanRead plan) {
    openPlanCommand(form, new CommandTarget(scope(), plan.id(), plan.result().version()));
  }

  private void openPlanCommand(CommandForm form, @Nullable CommandTarget target) {
    if (form == CommandForm.APPLY) forms.review().open(MutationReview.Mode.APPLY, target);
    else forms.local().open(form, target);
  }

  /// Why the window cannot make a plan now, whatever the design: the facts the plan workflow weighs
  /// before a solve or the saved plans.
  private @Nullable String planPreparationReason() {
    var settlement = settlementReason();
    if (settlement != null) return settlement;
    if (site.isDemo()) return "Creating a plan requires a local site.";
    var source = PlanSource.read(lsp).createRefusal();
    if (source != null) return source;
    return authoringRefusal("creating a plan");
  }

  /// Why the builder cannot author now, or null: an agent turn is writing the site, or the open
  /// review holds the design until its changes are decided. `action` names what waits, such as
  /// "creating a plan".
  private @Nullable String authoringRefusal(String action) {
    if (proposals.restoreReason() != null) return proposals.restoreReason();
    if (agent != null && agent.turnRunning()) return "Wait for the agent turn to finish.";
    if (proposals.isOpen()) return "Finish the open review before " + action + ".";
    return null;
  }

  /// What the Plan pane offers before a new plan. An agent turn is still writing, so nothing is
  /// offered until it ends; then its changes are decided before what they need solved.
  private @Nullable PlanStep stepBeforePlan() {
    if (agent != null && agent.turnRunning()) return null;
    var decision = proposals.decisionLabel();
    if (decision != null)
      return new PlanStep(
          ProposalController.REVIEW, decision, "Decide the changes in Review first.");
    var solve = siteCommands.solveAvailability().neededSolve();
    return solve == null ? null : new PlanStep(solve.action(), solve.label(), null);
  }

  /// Unsaved text is a change the facts read from disk have not seen.
  private boolean onlyPlanBuilt() {
    return savedArtifacts.facts().builtSince(inputs.used()) && !editor.hasUnsavedDesignFiles();
  }

  private @Nullable String stagingReason() {
    var preparation = planPreparationReason();
    if (preparation != null) return preparation;
    if (pendingSolves.any()) return pendingSolves.nextStep();
    if (editor.hasUnsavedDesignFiles()) return "Save the design before changing the stage limit.";
    if (nextStep.noAuthoredElements()) return "Add a design file before changing the stage limit.";
    return planFreshness().stagingPlan() != null
        ? null
        : "Create a plan for the saved design and the chosen world data first.";
  }

  private void bindRuns() {
    runLog.bind(commands);
    runPane.bind(commands);
    runs.check().bind(commands, this);
  }

  private WorldSettlementCommand createSettlement() {
    return new WorldSettlementCommand(
        scope(),
        () ->
            lsp instanceof LanguageServerSession session ? session.worldRead().orElse(null) : null,
        engines,
        this::serversFile,
        localCommandRuns,
        () -> disposed,
        this::confirmSettlement,
        status::message,
        this::refreshCommandAvailability);
  }

  private boolean confirmSettlement(String text) {
    var accepted = new boolean[1];
    Messages.choicePanel(
            text,
            List.of("Settle world"),
            DialogScaffold.Risk.WORLD_OR_SERVER,
            answer -> accepted[0] = answer == 0)
        .showModal(this, Actions.get("server.settle").name());
    return accepted[0];
  }

  private void bindServerCommands() {
    forms.worldChanges().bind(commands);
    runs.settlement().bind(commands);
    siteCommands.servers().bind(commands);
  }

  /// Opens what a finished command made. A result that arrives after the window closed is dropped.
  void commandResultAction(LocalCommandRuns.Entry entry) {
    if (disposed) return;
    if (!entry.renderFindings().isEmpty() || !entry.uncheckedFindings().isEmpty())
      findings.showEarlier(entry, status);
    else if (entry.operation.equals("renderAll"))
      plans.finished().renderFinished(entry.invocations);
    else forms.planning().followUp(entry);
  }

  /// The site's remembered state, which a command form reads its server from and writes it to.
  @Nullable SiteMemory siteMemory() {
    return memory;
  }

  @Override
  public @Nullable String unavailableReason(String id) {
    if (disposed)
      return site.world().isPresent() ? "This world is closed." : "This site is closed.";
    var waiting = entryRefusal(id);
    if (waiting != null) return waiting;
    if (siteActions.has(id)) return siteActions.unavailableReason(id);
    var refusal = commands.unavailableReason(id);
    return refusal == null && id.equals("server.check")
        ? forms.worldChanges().checkRefusal(selectedReceiptId())
        : refusal;
  }

  private @Nullable String settlementReason() {
    return runs.settlement().reason();
  }

  private void showSettlement() {
    var reason = settlementReason();
    if (reason != null) status.message(reason);
  }

  /// Direct dispatch must check the same current recovery and settlement as a menu or shortcut.
  private @Nullable String entryRefusal(String id) {
    if (id.equals("server.apply") || id.equals("server.rollback") || id.equals(CommandFlow.PLAN)) {
      var settlement = settlementReason();
      if (settlement != null) return settlement;
    }
    // The Run pane asks about actions before the review controller is constructed.
    if (proposals == null) return null;
    var waiting = restoreWait();
    if (waiting == null) return null;
    // Recovery can lift a temporary block, but renaming stays unavailable in a world.
    if (site.world().isPresent() && ElementRenameWorkflow.ACTION.equals(id))
      return commands.unavailableReason(id);
    return RestoreCommands.blocked(id) ? waiting : null;
  }

  /// Why changes wait for a restore, or null when nothing waits.
  private @Nullable String restoreWait() {
    return proposals == null ? null : proposals.restoreReason();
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
    closing.requestClose(close, cancelled);
  }

  private ClosePolicy closePolicy() {
    return new ClosePolicy(
        operations.formatLocked(),
        mutationRuns.active(site.root()),
        mutationRuns.awaitingHandoff(site.root()),
        proposals.solveAcceptanceDeferred(),
        editor.isBusy()
            || editor.writes().pending()
            || inspector.editWaiting()
            || proposals.changingFiles());
  }

  /// What holds the site when it can't close. It keeps nothing, so each use reads the runs afresh.
  private WorldCloseBlock worldCloseBlock() {
    return new WorldCloseBlock(
        site.root(),
        localCommandRuns,
        mutationRuns,
        status,
        () -> forms.review().busy(),
        this::showFindingRun,
        () -> run("server.recovery"));
  }

  /// Opens the local command that owns the site when quit is unavailable.
  public boolean showBlockingLocalRun() {
    return worldCloseBlock().showLocalRun();
  }

  static DialogScaffold unsavedChoice(String message, String saveLabel, IntConsumer choose) {
    return DocumentDialogs.unsavedChoice(message, saveLabel, choose);
  }

  public void prepareQuit(Consumer<QuitCoordinator.PreparedClose> done, Runnable commit) {
    closing.prepareQuit(done, commit);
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

  /// Whether the builder pinned the Inspector, wherever the window's width has put it.
  boolean inspectorPinChosen() {
    return inspectorPin != null && inspectorPin.pinChosen();
  }

  CompletableFuture<Void> writerShutdown() {
    return CompletableFuture.allOf(annotations.writerShutdown(), agent.writerShutdown());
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
            built(previewCommands, () -> previewCommands.drop()),
            // A solver answer still on its way would otherwise reach a closed preview.
            solveOwners::close,
            built(solvePreview, () -> solvePreview.dispose()),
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
            built(startup, () -> Objects.requireNonNull(startup).close()),
            built(toolbar, () -> toolbar.closeSolveMenu()),
            built(solves, () -> solves.close()),
            built(editing, () -> editing.replay().close()),
            built(editing, () -> editing.rename().close()),
            built(designFileWorkflow, () -> closeFileCreation()),
            built(closing, () -> closing.close()),
            built(documents, () -> documents.close()),
            built(workFocus, () -> workFocus.close()),
            // Before the extensions retire, so the layout is saved with the panel still in it.
            built(profilePane, () -> profilePane.close()),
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
              // Null only when the window stopped being built before the scene view.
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
            built(selections, () -> selections.elements().close()),
            built(siteCommands, () -> siteCommands.engineConnection().close()))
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
            // The demo's meshes are direct memory.
            built(recordedPreview, () -> Objects.requireNonNull(recordedPreview).close()),
            built(marks, () -> marks.close()),
            built(layers, () -> layers.close()),
            built(findings, () -> findings.close()))
        .then(
            "release the design session",
            built(editor, () -> editor.dispose()),
            built(lsp, () -> lsp.close()),
            built(editor, () -> formatSession.unregister(editor.formatParticipant())));
  }

  /// A step for a part the constructor may not have reached, which then has nothing to release.
  private static Teardown.Step built(@Nullable Object part, Teardown.Step close) {
    return part == null ? () -> {} : close;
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
    if (editing != null) editing.format().close();
    commandWindows.close();
    if (plans != null) plans.comparison().close();
  }

  QuickPicker<Path> filePicker() {
    return FileNavigator.createPicker(
        site.editorFiles(),
        file -> {
          if (!disposed) openSiteFile(file);
        },
        this);
  }

  private void refreshSiteFiles() {
    if (disposed) return;
    status.progress(
        site.world().isPresent() ? "Refreshing world files" : "Refreshing site files",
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
                actionName(Actions.get("file.refresh-site")),
                "Studio couldn’t refresh the files in " + scope().label() + ".",
                failure,
                this::refreshSiteFiles),
        () -> status.progress(null));
  }

  void fileDiscoveryForTest(Supplier<List<Path>> discovery, Runnable finished) {
    files.discoverWith(discovery, finished);
  }

  static DialogScaffold saveConflictChoice(Path path, IntConsumer choose) {
    return DocumentDialogs.saveConflictChoice(path, choose);
  }

  private void chooseSite() {
    String openTitle = site.world().isPresent() ? "Open world or site" : "Open site";
    FilePickers.folder(this, openTitle, openTitle, site.root()).ifPresent(openSite);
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
  public @Nullable String commandLine(String id) {
    // Stateless and cheap, so it is made for each question rather than held.
    return new CommandLines(site, exploringSample(), siteActions::has, () -> editor.currentFile())
        .line(id);
  }

  @Override
  public void status(String text) {
    notice(text);
  }

  @Override
  public void clearStatus(String text) {
    status.clearMessage(text);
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

  /// The extensions this window hosts, for tests.
  WorkspaceExtensions extensions() {
    return extensions;
  }

  @Nullable ExtensionSession extensionSession() {
    return extensions.session();
  }

  @Nullable ExtensionPresentation extensionPresentation() {
    return extensions.presentation();
  }

  PaneRegistry extensionPanes() {
    return panes;
  }

  DockHost dockHost() {
    return dock;
  }

  private @Nullable KitEditor focusedKit() {
    return kitPanes == null ? null : kitPanes.focused();
  }

  private KitPanes.@Nullable Target focusedEmptyKit() {
    return kitPanes == null ? null : kitPanes.keysOnEmptyKit();
  }

  /// The open kit panes, made on first use so a site where no kit is opened has none.
  KitPanes kitPanes() {
    if (kitPanes == null) kitPanes = new KitPanes(kitPlaces(), site);
    return kitPanes;
  }

  /// Where loaded modules' contributions appear in this window.
  ExtensionPlaces extensionPlaces() {
    return new ExtensionPlaces(
        toolbar,
        inspector::extensionSection,
        view3d::moduleOverlay,
        view3d::extensionProfile,
        panes,
        dock,
        this::toolCommand,
        problems::report);
  }

  private KitPlaces kitPlaces() {
    return new KitPlaces(
        panes,
        dock,
        this,
        this,
        this::refreshExtensionAvailability,
        lsp,
        new KitTabs(editor, documents, dock),
        worldScene,
        () -> inputs == null ? null : inputs.blockListFile(),
        kitCommands,
        elementKits());
  }

  private record KitTabs(EditorPanel editor, DocumentActions documents, DockHost dock)
      implements KitPlaces.Tabs {
    @Override
    public void open(Path file, Path document, Consumer<KitDocument> opened, Runnable refused) {
      editor.openBehind(file, document, tab -> opened.accept(editor.kitDocument(tab)), refused);
    }

    @Override
    public void show(Path document, int line, int column) {
      var tab = editor.tabOfDocument(document);
      if (tab == null) return;
      var file = tab.editor.file();
      // The grid's pane can be the one maximized, with no editor on screen to show the text in.
      dock.revealEditor();
      // The grid's tab is open, so it can come to the front while a save or a format runs. Only
      // the move to the place waits for them.
      editor.selectPath(file);
      editor.open(file, line, column);
    }

    @Override
    public void show(Path document, String text, int offset) {
      int at = Math.clamp(offset, 0, text.length());
      int line = 1;
      int start = 0;
      for (int i = 0; i < at; i++)
        if (text.charAt(i) == '\n') {
          line++;
          start = i + 1;
        }
      show(document, line, at - start + 1);
    }

    @Override
    public boolean holds(Path document) {
      return editor.tabOfDocument(document) != null;
    }

    @Override
    public CompletableFuture<Optional<String>> save(Path document) {
      var tab = editor.tabOfDocument(document);
      if (tab == null) return CompletableFuture.completedFuture(Optional.of("The kit is closed."));
      return documents.save(tab);
    }

    @Override
    public @Nullable String busyReason() {
      return editor.busyReason();
    }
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

  void applyLayoutView(Map<String, @Nullable Object> state) {
    presentation.applyLayoutView(state);
  }

  @Nullable StudioPreferences workspacePreferences() {
    return preferences;
  }

  @Nullable ExtensionCommand toolCommand(String id) {
    return tools == null ? null : tools.command(id);
  }

  String drawingGuide() {
    if (tools == null || tools.session().tool() == null && tools.session().hostDraft() == null)
      return "";
    return tools.layer().drawingGuide();
  }

  void runAt(DesignAddress address, String id) {
    selections.addresses().run(address, id);
  }

  private @Nullable String shapeEditRefusal() {
    var authoring = authoringRefusal("editing shapes");
    return authoring != null ? authoring : inspector.shapePrintUnavailable();
  }

  private @Nullable String previewGripUnavailable() {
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
    refreshPlanLead();
    notifyCommandAvailability();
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
    public LoadChoice loadsModule(String name, String fingerprint, Consumer<LoadChoice> reply) {
      return dialogs.decideLoadModule(name, fingerprint, reply);
    }

    @Override
    public ElementInspector inspector() {
      return inspector;
    }

    @Override
    public NamedKits namedKits() {
      return namedKits;
    }

    @Override
    public ExtensionEditing editor() {
      return editor;
    }

    @Override
    public ReviewIntake review() {
      return proposals;
    }

    @Override
    public RunLog runLog() {
      return runLog;
    }

    @Override
    public void showNotices(List<? extends JComponent> notices) {
      showExtensionNotices(notices);
    }

    @Override
    public void showQuestion(DialogScaffold question) {
      dialogs.showModuleQuestion(question);
    }

    @Override
    public Jobs.OwnedJob startJob(ExtensionJobs jobs, Jobs.Request request) {
      requireRestoreComplete();
      var started = jobs.start(request);
      solves.cancelPending();
      return started;
    }

    @Override
    public Jobs.OwnedJob startSurvey(ExtensionJobs jobs, Jobs.SurveyRequest request) {
      requireRestoreComplete();
      var started = jobs.startSurvey(request);
      solves.cancelPending();
      clearSurveyStop();
      return started;
    }

    private void requireRestoreComplete() {
      var waiting = proposals.restoreReason();
      if (waiting != null) throw new ExtensionCalls.Refusal(waiting);
    }

    @Override
    public void clearSurveyStop() {
      view3d.clearSurveyStop();
    }

    @Override
    public ExtensionJobs.Window solveWindow() {
      return new ExtensionJobs.Window() {
        @Override
        public boolean waiting() {
          return solvePreview.waiting();
        }

        @Override
        public BooleanSupplier typing() {
          return solvePreview.typing();
        }

        @Override
        public @Nullable Runnable ask(
            Supplier<ExtensionJobs.Solve> solve,
            Runnable start,
            Runnable cancel,
            BooleanSupplier typed) {
          return solvePreview.ask(() -> solveContent(solve.get()), start, cancel, typed);
        }

        @Override
        public @Nullable Runnable askSurvey(
            Supplier<ExtensionJobs.Survey> survey,
            Runnable start,
            Runnable cancel,
            BooleanSupplier typed) {
          return solvePreview.ask(() -> SolveContent.survey(survey.get()), start, cancel, typed);
        }

        @Override
        public Runnable drawBox(String title, Consumer<Jobs.Box> drawn, Runnable abandoned) {
          return tools.surveyBox().draw(title, drawn, abandoned);
        }

        @Override
        public void takeKeys(BooleanSupplier typed) {
          solvePreview.takeKeys(typed);
        }

        @Override
        public void starting() {
          proposals.solveStarted();
        }

        @Override
        public void showStop(JobClient.Stop stop) {
          showSurveyStop(stop);
        }

        @Override
        public Optional<String> solveOutOfDate() {
          // The command answers a waiting solve itself, but a module is refused.
          var why =
              solvePreview.waiting()
                  ? SolveCommands.WAITING
                  : unavailableReason("solve.out-of-date");
          if (why == null) WorkspaceView.this.run("solve.out-of-date");
          return Optional.ofNullable(why);
        }
      };
    }

    private SolveContent solveContent(ExtensionJobs.Solve solve) {
      var context = lsp.chosenContext().orElse(null);
      var command =
          solve.element() == null
              ? ""
              : ElementSolve.shown(
                  solve.element(),
                  solve.component(),
                  solve.solver(),
                  SolveContent.snapshot(context),
                  SolveContent.registry(context));
      return SolveContent.element(lsp, solve.element(), command, solve.unavailable());
    }

    @Override
    public ExtensionWorkspace.SolveEngine solveEngine() {
      return WorkspaceView.this.solveEngine();
    }

    @Override
    public boolean solveElementLoading() {
      return inspector.selectedReply().isEmpty();
    }

    @Override
    public @Nullable String shapeToolRefusal(String member) {
      return shapeDrawing.addReason(member);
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
  }

  /// What the extensions see of this window.
  ExtensionHost extensionHost() {
    return extensionHost;
  }
}
