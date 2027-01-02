package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.ExtensionSession.LoadedModule;
import org.assemblyengine.studio.extensions.LoadChoice;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.extensions.WorldModuleFiles;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.JobClient.Solver;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementRef;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow.Report;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow.Target;
import org.assemblyengine.studio.workspace.extension.ExtensionCamera;
import org.assemblyengine.studio.workspace.extension.ExtensionEdits;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.extension.WorkspaceSolverCatalog;
import org.assemblyengine.studio.workspace.inspector.DesignMessagePanel;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.ReportedStop;
import org.assemblyengine.studio.workspace.run.StopRows;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Keeps extension navigation on the same selection and camera as the workspace's built-in UI.
final class ExtensionWorkspace implements WorkspaceExtensions, ElementSolveWorkflow.Solver {
  private static final String WORKSPACE_UNDO = "edit.undo-workspace-edit";

  /// Starts a temporary pick of an element in the preview, which ends with `picked` or `cancelled`.
  @FunctionalInterface
  interface ElementPick {
    Registration start(
        String prompt, Predicate<String> accepts, Consumer<String> picked, Runnable cancelled);
  }

  private final ExtensionCamera camera;
  private final ElementPick pick;
  private final ExtensionSession session;
  private final ModuleHost moduleHost;
  private final Map<String, ExtensionJobs> jobs = new LinkedHashMap<>();
  private @Nullable ExtensionPresentation presentation;
  private Runnable picturesListener = () -> {};
  private boolean picturesDue;
  // Given by mount, once every place a module mounts into exists; null until then.
  private @Nullable ExtensionHost host;
  private final Runnable refreshAvailability;
  private final LanguageServer language;
  private final ElementSelection selection;
  private final WorkspaceSolverCatalog solvers;
  private final Runnable unsubscribe;
  private List<JComponent> loadNotices = List.of();
  private final Map<String, JComponent> jobNotices = new LinkedHashMap<>();
  // The extensions whose notice can show places in the 3D view, which goes with the notice.
  private final Set<String> placesNoticed = new HashSet<>();

  /// The components whose solve notice says to answer the waiting solve first.
  private final Set<String> toldToWait = new HashSet<>();

  private @Nullable JComponent extensionProblem;
  private @Nullable SolveOwner selectedSolveOwner;
  private final BooleanSupplier trusted;
  private boolean checkpointsOpened;
  private boolean closed;

  enum SolveControl {
    SOLVE,
    OPTIONS
  }

  enum SolveEngine {
    STARTING,
    READY,
    UNAVAILABLE
  }

  enum PendingCatalog {
    LOADING,
    FAILED
  }

  private record SolveOwner(
      LanguageServer.Element element,
      LoadedModule module,
      long connection,
      @Nullable Path selectionFile,
      @Nullable Target target,
      boolean declaredSolver) {
    boolean matches(ElementSelection selection) {
      return element.name().equals(selection.current())
          && Objects.equals(selectionFile, selection.file());
    }
  }

  /// Built before the parts that ask it about loaded modules, which it answers with none until a
  /// module loads. No module loads before `mount` gives it the places modules mount into.
  ///
  /// @param camera the preview's camera as modules see it, which this closes with the site
  /// @param pick starts a module's pick of an element in the preview
  /// @param trusted whether the builder's first answer about trusting the site granted it
  /// @param refreshAvailability asks every surface that offers an extension's commands to say again
  ///   whether they can run
  ExtensionWorkspace(
      Path site,
      Path preferencesDirectory,
      ElementSelection selection,
      LanguageServer lsp,
      ExtensionCamera camera,
      ElementPick pick,
      BooleanSupplier trusted,
      Runnable refreshAvailability) {
    this(
        SiteScope.legacy(site),
        preferencesDirectory,
        selection,
        lsp,
        camera,
        pick,
        trusted,
        refreshAvailability);
  }

  ExtensionWorkspace(
      SiteScope scope,
      Path preferencesDirectory,
      ElementSelection selection,
      LanguageServer lsp,
      ExtensionCamera camera,
      ElementPick pick,
      BooleanSupplier trusted,
      Runnable refreshAvailability) {
    this.trusted = trusted;
    this.language = lsp;
    this.selection = selection;
    this.camera = camera;
    this.pick = pick;
    this.refreshAvailability = refreshAvailability;
    solvers = new WorkspaceSolverCatalog(lsp, refreshAvailability);
    var selected = selection.forExtension(lsp);
    moduleHost = new ModuleHost(scope, selected);
    session =
        new ExtensionSession(
            scope.root(),
            scope.inspection(),
            language,
            preferencesDirectory,
            (name, fingerprint, reply) -> host().loadsModule(name, fingerprint, reply),
            this::report,
            problem -> showLoadNotices(List.of(problem)));
    session.recoveryCopies(EditorPanel::allRecoverySnapshots);
    // Mounting contributions can refresh the toolbar before the session publishes the module.
    session.onAvailabilityChanged(refreshAvailability);
    unsubscribe = lsp.onChange(() -> SwingUtilities.invokeLater(this::connectionChanged));
  }

  private void connectionChanged() {
    if (closed) return;
    if (session != null) session.connectionChanged();
    List.copyOf(jobs.values()).forEach(ExtensionJobs::connectionChanged);
  }

  /// Each context owns the jobs, edits and registrations for its component.
  private final class ModuleHost implements ExtensionSession.Host {
    private final SiteScope scope;
    private final Workspace.Selection selected;

    private ModuleHost(SiteScope scope, Workspace.Selection selected) {
      this.scope = scope;
      this.selected = selected;
    }

    @Override
    public ModuleContext createContext(String componentId) {
      var world =
          scope.inspection() == null ? null : new WorldModuleFiles(scope.inspection(), componentId);
      var job =
          new ExtensionJobs(
              componentId,
              language,
              host().editor(),
              host().runLog(),
              host().review().previews(),
              host().commands()::status,
              problem -> jobNotice(componentId, problem),
              host().review()::offerJob,
              refreshAvailability);
      if (world != null) job.world(world);
      job.window(host().solveWindow());
      job.selection(
          () -> selected.current().elements().stream().map(Workspace.Element::id).toList());
      var edit =
          new ExtensionEdits(
              componentId,
              scope,
              language,
              host().editor(),
              host().review(),
              host()::applyDesignEdit,
              toolId -> host().activeToolOwnership(componentId, toolId),
              ExtensionWorkspace.this::report);
      jobs.put(componentId, job);
      var services =
          new ModuleContext.Services(
              componentId,
              language,
              host().editor()::openDesignText,
              moduleJobs(componentId, job),
              edit,
              tool -> host().registerAuthoringTool(componentId, tool),
              host().review()::registerCheckpointStore,
              host()::appliedReceipt,
              host()::openReceipt,
              request -> pickElement(request, world),
              shapeServices(host(), componentId, selected, language),
              hostActions(host()),
              host()::showQuestion,
              () -> closeServices(componentId, job, edit));
      var context =
          scope.inspection() == null
              ? new ModuleContext(
                  scope.root(), selected, camera, services, ExtensionWorkspace.this::report)
              : new ModuleContext(
                  scope.inspection(), selected, camera, services, ExtensionWorkspace.this::report);
      context.onPicturesChanged(ExtensionWorkspace.this::picturesMayHaveChanged);
      return context;
    }

    @Override
    public void started(ExtensionSession.LoadedModule module) {
      mountedPresentation().mount(module.name(), module.place(), module.context());
      // A module can publish while it starts, before the session lists it. By the later turn it
      // does.
      picturesMayHaveChanged();
    }

    @Override
    public void stopped(ExtensionSession.LoadedModule module) {
      mountedPresentation().unmount(module.name());
    }

    @Override
    public void loadNotices(List<Notice> notices) {
      showLoadNotices(notices);
    }
  }

  static ModuleContext.HostActions hostActions(ExtensionHost host) {
    var commands = host.commands();
    return new ModuleContext.HostActions() {
      @Override
      public Optional<String> unavailableReason(String actionId) {
        return Optional.ofNullable(commands.unavailableReason(menuAction(actionId)));
      }

      @Override
      public void run(String actionId) {
        MenuBars.dispatch(commands, menuAction(actionId));
      }

      @Override
      public Optional<String> unavailableReason(String actionId, String kit) {
        return Optional.ofNullable(host.namedKits().reason(actionId, kit));
      }

      @Override
      public void run(String actionId, String kit) {
        host.namedKits().run(actionId, kit);
      }
    };
  }

  /// Studio's own action for a command a module names. Its menu opens a kit under File.
  private static String menuAction(String actionId) {
    return actionId.equals(NamedKits.OPEN) ? "file.open-kit" : actionId;
  }

  private Jobs moduleJobs(String componentId, ExtensionJobs job) {
    return new Jobs() {
      @Override
      public OwnedJob start(Request request) {
        requireNoJob(componentId, job);
        return host().startJob(job, request);
      }

      @Override
      public OwnedJob startSurvey(SurveyRequest request) {
        requireNoJob(componentId, job);
        return host().startSurvey(job, request);
      }

      @Override
      public void solveOutOfDate() {
        job.solveOutOfDate();
      }

      @Override
      public Optional<StopAge> latestStop(String element) {
        return job.latestStop(element);
      }
    };
  }

  /// Studio runs one module job at a time for a site, whichever extension asks.
  private void requireNoJob(String componentId, ExtensionJobs asking) {
    var running = jobs.values().stream().filter(ExtensionJobs::busy).findFirst().orElse(null);
    if (running == null) return;
    // The job in progress may be one that waits, asked for a second time.
    var window = host().solveWindow();
    if (window.waiting()) window.takeKeys(window.typing());
    var sentence =
        "An extension already has a "
            + (running.surveying() ? "survey" : "solve")
            + " in progress for this site.";
    // This extension's own job keeps its notice, which holds its Stop.
    if (asking.busy()) host().commands().status(sentence);
    else jobNotice(componentId, new Notice(sentence, null));
    throw new ExtensionCalls.Refusal(sentence);
  }

  private Optional<Controls.Reference> reference(String name, @Nullable WorldModuleFiles world) {
    var reference = referenceByName(name, language);
    if (world == null || reference.isEmpty()) return reference;
    var element = reference.orElseThrow();
    var path =
        language.elements().stream()
            .filter(candidate -> name.equals(candidate.name()))
            .findFirst()
            .orElseThrow()
            .path();
    return Optional.of(
        new Controls.Reference(
            world.localName(name),
            element.kind(),
            element.kind() + " in " + world.localPath(path),
            false));
  }

  private Registration pickElement(Controls.PickRequest request, @Nullable WorldModuleFiles world) {
    return pick.start(
        pickPromptLead(request.prompt()),
        name -> reference(name, world).map(request.accepts()::test).orElse(false),
        name ->
            reference(name, world)
                .filter(request.accepts())
                .ifPresentOrElse(request.picked(), request.cancelled()),
        request.cancelled());
  }

  private void closeServices(String componentId, ExtensionJobs job, ExtensionEdits edit) {
    try {
      edit.close();
    } finally {
      jobNotice(componentId, null);
      job.close();
      jobs.remove(componentId);
      refreshAvailability.run();
    }
  }

  static ModuleContext.ShapeServices shapeServices(
      ExtensionHost host, String component, Workspace.Selection selected, LanguageServer language) {
    return new ModuleContext.ShapeServices(
        // The selection's kind comes first, so a tool for another kind says what to select. The
        // window's own refusal follows, so the tool is offered only when starting it would draw.
        tool ->
            shapeToolUnavailable(tool, selected, language)
                .or(() -> Optional.ofNullable(host.shapeToolRefusal(tool.member()))),
        tool -> host.startShapeTool(tool.member()),
        address -> host.inspector().levelSettings(component, address.element()));
  }

  static Optional<String> shapeToolUnavailable(
      Contributions.ShapeTool tool, Workspace.Selection selection, LanguageServer language) {
    var selected = selection.current().elements();
    if (selected.size() != 1) return Optional.of(shapeToolSelectionReason(tool));
    var element = selected.getFirst();
    var matches =
        language.elements().stream()
            .filter(candidate -> candidate.name().equals(element.id()))
            .filter(candidate -> element.file().map(candidate.path()::equals).orElse(true))
            .toList();
    if (matches.size() != 1 || !tool.elementKinds().contains(matches.getFirst().kind()))
      return Optional.of(shapeToolSelectionReason(tool));
    return Optional.empty();
  }

  private static String shapeToolSelectionReason(Contributions.ShapeTool tool) {
    if (tool.elementKinds().size() != 1) return "Select a compatible element first";
    String kind = tool.elementKinds().iterator().next();
    boolean vowel = !kind.isEmpty() && "aeiou".indexOf(Character.toLowerCase(kind.charAt(0))) >= 0;
    return "Select " + (vowel ? "an " : "a ") + kind + " first";
  }

  static String pickPromptLead(@Nullable String prompt) {
    String text = prompt == null ? "" : prompt.strip();
    if (text.isEmpty()) return "Pick an element.";
    int boundary = text.indexOf('\n');
    if (boundary < 0) boundary = text.length();
    for (int index = 0; index < boundary; index++) {
      char value = text.charAt(index);
      if (".!?".indexOf(value) >= 0
          && (index + 1 == text.length() || Character.isWhitespace(text.charAt(index + 1)))) {
        boundary = index + 1;
        break;
      }
    }
    return text.substring(0, boundary).strip();
  }

  static Optional<Controls.Reference> referenceByName(String name, LanguageServer language) {
    var matches =
        language.elements().stream().filter(candidate -> candidate.name().equals(name)).toList();
    if (matches.size() != 1) return Optional.empty();
    var element = matches.getFirst();
    return Optional.of(
        new Controls.Reference(
            element.name(), element.kind(), element.kind() + " in " + element.path(), false));
  }

  private void showLoadNotices(List<Notice> notices) {
    loadNotices =
        notices.stream().map(problem -> noticeRow("extensionLoadNotice", problem)).toList();
    syncNotices();
  }

  private void report(Notice problem) {
    extensionProblem = noticeRow("extensionProblem", problem);
    syncNotices();
  }

  private void jobNotice(String component, @Nullable Notice problem) {
    if (placesNoticed.remove(component)) host().clearSurveyStop();
    if (problem == null) jobNotices.remove(component);
    else {
      boolean places = !problem.places().isEmpty();
      if (places) placesNoticed.add(component);
      Runnable close = places ? () -> jobNotice(component, null) : null;
      jobNotices.put(component, hostedRow("extensionSolveNotice", problem, close));
    }
    if (problem != null && problem.message().equals(ExtensionJobs.SOLVE_WAITING))
      toldToWait.add(component);
    else toldToWait.remove(component);
    syncNotices();
  }

  @Override
  public void solveAnswered() {
    if (toldToWait.isEmpty()) return;
    toldToWait.forEach(jobNotices::remove);
    toldToWait.clear();
    syncNotices();
  }

  private void syncNotices() {
    var rows = new ArrayList<>(loadNotices);
    rows.addAll(jobNotices.values());
    if (extensionProblem != null) rows.add(extensionProblem);
    host().showNotices(rows);
  }

  private JComponent noticeRow(String name, Notice problem) {
    return hostedRow(name, problem, null);
  }

  /// A notice whose action runs the window's command, with a Close button when `close` is given.
  private JComponent hostedRow(String name, Notice problem, @Nullable Runnable close) {
    String id = problem.actionId();
    if (id == null || host().commands().unavailableReason(id) != null)
      return noticeRow(name, problem, null, close);
    long generation = language.connectionGeneration();
    return noticeRow(
        name,
        problem,
        () -> {
          if (host().commands().unavailableReason(id) != null
              || (id.equals("language.disconnect")
                  && generation != language.connectionGeneration())) return;
          if (problem.action() != null) problem.action().run();
          if (problem.action() == null || id.equals("view.runs")) host().commands().run(id);
        },
        close);
  }

  private static String recoveryLabel(Notice problem) {
    if (problem.actionLabel() != null) return problem.actionLabel();
    // A recovery button is made only for a notice that names an action or a label.
    return switch (requireNonNull(problem.actionId())) {
      case "tools.cancel-job" -> "Stop";
      case "view.runs" -> "Open solve report";
      default -> Actions.get(problem.actionId()).name();
    };
  }

  static JComponent noticeRow(String name, Notice problem, @Nullable Runnable recovery) {
    return noticeRow(name, problem, recovery, null);
  }

  private static JComponent noticeRow(
      String name, Notice problem, @Nullable Runnable recovery, @Nullable Runnable close) {
    int gap = StudioTheme.px("space-4");
    var headline =
        Prose.small(problem.message(), problem.warning() ? "warning-text" : "text-primary");
    headline.setName(name);
    var row = Ui.column(gap, headline);
    if (!problem.warning()) StudioTheme.bg(row, "surface-panel");
    row.setBorder(Ui.pad(gap, StudioTheme.px("space-12"), gap, StudioTheme.px("space-12")));
    var places = problem.places();
    if (!places.isEmpty()) {
      row.add(Box.createVerticalStrut(gap));
      row.add(
          new StopRows(
              places.stream().map(Notice.Place::label).toList(),
              index -> places.get(index).show().run()));
    }
    var buttons = new ArrayList<Component>();
    if (recovery != null) buttons.add(recoveryButton(name, problem, recovery));
    if (close != null) {
      var button = Buttons.secondary("Close", Buttons.Height.COMPACT);
      button.setName(name + "Close");
      button.addActionListener(event -> close.run());
      buttons.add(button);
    }
    if (!buttons.isEmpty()) {
      var actions = Ui.row(gap, buttons.toArray(Component[]::new));
      actions.setAlignmentX(Component.LEFT_ALIGNMENT);
      row.add(Box.createVerticalStrut(gap));
      row.add(actions);
    }
    if (problem.details() != null) {
      row.add(Box.createVerticalStrut(gap));
      row.add(ProblemDetails.disclosure(name + "Details", problem.details()));
    }
    return row;
  }

  private static Component recoveryButton(String name, Notice problem, Runnable recovery) {
    String id = problem.actionId();
    var button = Buttons.secondary(recoveryLabel(problem), Buttons.Height.COMPACT);
    button.setName(name + "Action");
    button.putClientProperty("studio.actionId", id);
    button.setActionCommand(id);
    button.addActionListener(event -> recovery.run());
    return button;
  }

  /// The site's checkpoints have opened. Recovery can move the lock file, so the session starts
  /// only after this, and only once the site is trusted.
  @Override
  public void checkpointsOpened() {
    checkpointsOpened = true;
    startWhenReady();
  }

  /// The builder trusted the site. Trust must be settled before even remembered extensions can be
  /// discovered and loaded, and it can come before or after the checkpoints open.
  @Override
  public void trustGranted() {
    startWhenReady();
  }

  /// Gives the modules the window's places, once every one of them exists. The session starts only
  /// after this, so no module mounts into a window that is still being built.
  @Override
  public void mount(ExtensionHost host, ExtensionPlaces places) {
    if (this.host != null) throw new IllegalStateException("The extensions are already mounted");
    this.host = host;
    presentation =
        new ExtensionPresentation(
            places, host.commands(), refreshAvailability, selection, language);
    startWhenReady();
  }

  /// Whether `mount` has run. Until then the solve questions belong to nobody.
  boolean mounted() {
    return host != null;
  }

  private ExtensionHost host() {
    return requireNonNull(host, "Mount the extensions first");
  }

  @Override
  public @Nullable ExtensionWorkspace solving() {
    return mounted() ? this : null;
  }

  /// Starts the mounted session at once, for a test whose transport opens no checkpoints.
  void startNowForTest() {
    if (host == null) throw new IllegalStateException("Mount the extensions first");
    session.start(moduleHost);
  }

  private void startWhenReady() {
    if (!closed && host != null && checkpointsOpened && trusted.getAsBoolean())
      session.start(moduleHost);
  }

  @Override
  public ExtensionSession session() {
    return session;
  }

  @Override
  public @Nullable ExtensionPresentation presentation() {
    return presentation;
  }

  private ExtensionPresentation mountedPresentation() {
    return requireNonNull(presentation, "Mount the extensions first");
  }

  /// Whether a module job keeps the drawing tools closed.
  @Override
  public boolean busy() {
    return jobs.values().stream().anyMatch(ExtensionJobs::blocksTools);
  }

  /// What the first active module job is doing, such as "Solving grade", or null when none runs.
  @Override
  public @Nullable String activeJob() {
    for (var job : jobs.values()) {
      var active = job.activeJob();
      if (active != null) return active;
    }
    return null;
  }

  @Override
  public boolean surveying() {
    return jobs.values().stream().anyMatch(ExtensionJobs::surveying);
  }

  /// Whether a module's solve is held until the design check in flight settles.
  boolean solveWaitingForCheck() {
    return jobs.values().stream().anyMatch(ExtensionJobs::waitingForCheck);
  }

  /// Whether a module's survey is what that check holds.
  boolean surveyWaitingForCheck() {
    return jobs.values().stream().anyMatch(ExtensionJobs::surveyWaitingForCheck);
  }

  /// Cancels the solve that waits for the design check, before it reaches the engine.
  void cancelSolveWait() {
    for (var job : List.copyOf(jobs.values())) if (job.waitingForCheck()) job.cancelRunning();
  }

  /// The newest stop of any element's solve, for the design as a whole.
  @Override
  public Optional<Jobs.StopAge> anyStop() {
    Optional<Jobs.StopAge> found = Optional.empty();
    for (var job : jobs.values()) {
      var stop = job.anyStop();
      if (stop.orElse(null) == Jobs.StopAge.CURRENT) return stop;
      if (stop.isPresent()) found = stop;
    }
    return found;
  }

  String missingSolveReason() {
    return missingSolveReason(SolveControl.SOLVE, false);
  }

  String missingSolveOptionsReason(boolean hasStanding) {
    return missingSolveReason(SolveControl.OPTIONS, hasStanding);
  }

  private String missingSolveReason(SolveControl control, boolean hasStanding) {
    String current = selection.current();
    if (current != null
        && host().solveEngine() == SolveEngine.READY
        // A read can fail before the engine's first check, and the element is read again after it.
        && !language.checkingDesign()
        && host().inspector().selectedReadFailed())
      return "Studio couldn’t load solve options for " + current + ".";
    boolean loading = host().solveElementLoading();
    if (current != null && !loading) solvers.refresh();
    var selected = selectedElement(current);
    var options = solvers.current();
    if (hasStanding && selected != null) {
      if (moduleFor(session.loadedModules(), selected.component()) == null)
        return missingSolveModule(selected);
      if (options != null && !declaresSolver(options, selected)) return noSolver(selected);
    }
    return missingSolveReason(
        host().solveEngine(),
        current,
        loading ? null : selected,
        options,
        pendingCatalog(),
        control);
  }

  static String missingSolveReason(
      SolveEngine engine,
      @Nullable String name,
      LanguageServer.@Nullable Element element,
      @Nullable List<Solver> solvers,
      PendingCatalog pending,
      SolveControl control) {
    if (engine == SolveEngine.STARTING) return "The engine is starting.";
    if (name == null) return ElementSelection.SELECT_TO_SOLVE;
    if (element == null) return "Loading " + name + ". Solve is offered when it has loaded.";
    if (engine != SolveEngine.READY) return "The engine is not ready.";
    if (solvers == null)
      return pending == PendingCatalog.FAILED
          ? "Studio couldn’t load solve options for " + name + "."
          : "Loading solve options for " + name + ".";
    return declaresSolver(solvers, element)
        ? control == SolveControl.SOLVE
            ? "The extension doesn’t offer Solve in Studio for " + name + "."
            : "Studio has no solve options for " + name + "."
        : "There is nothing to solve for " + name + " (" + element.kind() + ").";
  }

  private static boolean declaresSolver(List<Solver> options, LanguageServer.Element element) {
    return options.stream()
        .anyMatch(solver ->
            solver.component().equals(element.component())
                && solver.kinds().contains(element.kind()));
  }

  /// The idle widget reserves space while an engine restarts, even if it was replaced before the
  /// first catalog arrived. A remembered command still needs an offer from the current connection.
  boolean showsSolveSlot() {
    var modules = session.loadedModules();
    if (modules.isEmpty()) return false;
    solvers.refresh();
    var shown = language.shownElements();
    var selected = selectedElement(selection.current(), shown);
    if (selected != null && selected.kind().equals("cells")) {
      var options = solvers.current();
      if (options == null || !declaresSolver(options, selected)) return false;
    }
    var known = solvers.lastKnown();
    boolean starting = language.state() == LanguageServer.State.RELOADING;
    return shown.stream()
        .anyMatch(element ->
            (known == null ? starting : declaresSolver(known, element))
                && modules.stream().anyMatch(module -> module.name().equals(element.component())));
  }

  @Override
  public @Nullable String recallUnavailableReason(Target target) {
    var element = target.declaration().element();
    if (moduleFor(session.loadedModules(), element.component()) == null)
      return missingSolveModule(element);
    // The binding may settle after the caret leaves, when only the recalled widget needs the list.
    solvers.refresh();
    var options = solvers.current();
    if (options != null && declaresSolver(options, element)) return null;
    return solveControlUnavailable(element, options);
  }

  private String solveControlUnavailable(
      LanguageServer.Element element, @Nullable List<Solver> options) {
    // A missing catalog entry precludes a command, even when a saved result still describes
    // this declaration.
    if (options != null && !declaresSolver(options, element)) return noSolver(element);
    return missingSolveReason(
        host().solveEngine(),
        element.name(),
        element,
        options,
        pendingCatalog(),
        SolveControl.SOLVE);
  }

  private PendingCatalog pendingCatalog() {
    return solvers.failed() ? PendingCatalog.FAILED : PendingCatalog.LOADING;
  }

  private static String missingSolveModule(LanguageServer.Element element) {
    return "The Studio module for " + element.component() + " is unavailable.";
  }

  private static String noSolver(LanguageServer.Element element) {
    return "The engine offers no solver for " + element.name() + ".";
  }

  @Override
  public boolean selectedElementRead() {
    return !host().solveElementLoading();
  }

  @Override
  public @Nullable Report selectedSolve() {
    var modules = session.loadedModules();
    if (selection.current() == null) {
      selectedSolveOwner = null;
      mountedPresentation().fallbackSolveState(null, null);
      return null;
    }
    var target = Target.find(language, selection.current(), selection.file());
    if (!modules.isEmpty()) host().inspector().readSelectedSolves();
    var members = currentSolveMembers(target);
    var site = DesignState.site(language, false);
    if (!modules.isEmpty()) solvers.refresh();
    var solve = updateSolveOwner(modules, target, !members.isEmpty(), site.refusesSolve());
    if (solve != null) return solveReport(solve, site, members);
    mountedPresentation().fallbackSolveState(null, null);
    if (members.isEmpty()) return null;
    // Members are only read for a declaration that was found.
    var element = requireNonNull(target).declaration().element();
    var reason =
        moduleFor(modules, element.component()) == null
            ? missingSolveModule(element)
            : solveControlUnavailable(element, solvers.current());
    return designReport(element, elementState(element, null, site, members), reason);
  }

  private @Nullable SolveOwner updateSolveOwner(
      List<LoadedModule> modules,
      @Nullable Target target,
      boolean hasSolveMembers,
      boolean brokenSource) {
    var element =
        target == null ? selectedElement(selection.current()) : target.declaration().element();
    if (element != null) {
      selectedSolveOwner = boundSolveOwner(element, target, modules, hasSolveMembers);
      return selectedSolveOwner;
    }
    // A check can drop the declaration before it publishes the finding that explains why. Keep
    // the same selection's owner across that gap and use it only to show the disabled status.
    var previous = selectedSolveOwner;
    if (previous == null
        || !previous.matches(selection)
        || previous.connection() != language.connectionGeneration()
        || !modules.contains(previous.module())
        || previous.module().context().isClosed()
        || !brokenSource && !language.checkingDesign()) selectedSolveOwner = null;
    return brokenSource ? selectedSolveOwner : null;
  }

  private @Nullable SolveOwner boundSolveOwner(
      LanguageServer.Element element,
      @Nullable Target target,
      List<LoadedModule> modules,
      boolean hasSolveMembers) {
    long connection = language.connectionGeneration();
    var module = moduleFor(modules, element.component());
    if (module == null || target != null && target.connection() != connection) return null;
    var options = solvers.current();
    boolean declared = options != null && declaresSolver(options, element);
    if (!declared && (options != null || !hasSolveMembers)) return null;
    if (connection != language.connectionGeneration()) return null;
    return new SolveOwner(element, module, connection, selection.file(), target, declared);
  }

  private static @Nullable LoadedModule moduleFor(List<LoadedModule> modules, String component) {
    for (var module : modules)
      if (module.name().equals(component) && !module.context().isClosed()) return module;
    return null;
  }

  /// Use the reply itself because the Inspector has it before the selection tells its listeners.
  /// The checked declaration supplies the scope for those observations.
  private Map<String, SolveState> currentSolveMembers(@Nullable Target target) {
    if (target == null) return Map.of();
    var selected = host().inspector().selectedReply().orElse(null);
    if (selected == null || selected.members().solved().isEmpty()) return Map.of();
    var declaration = target.declaration();
    var key = declaration.key();
    var element = declaration.element();
    var reply = selected.members();
    boolean matches =
        key.snapshot().equals(reply.retained().snapshot())
            && selected
                .target()
                .equals(new ElementTarget(key.path(), new Position(key.line(), key.character())))
            && reply
                .element()
                .equals(new ElementRef(element.name(), element.kind(), element.component()));
    return matches && target.stillRetained(language) ? reply.solved() : Map.of();
  }

  private @Nullable Report solveReport(
      SolveOwner solve, DesignState.Facts site, Map<String, SolveState> members) {
    var element = solve.element();
    var job = jobs.get(solve.module().name());
    var state = elementState(element, job, site, members);
    if (job != null && job.presentationFailed()) {
      var standing = state == null ? Contributions.SolveStanding.UNAVAILABLE : state.runStanding();
      mountedPresentation().fallbackSolveState(solve.module().name(), standing);
      return new Report(
          hostSolveStatus(element.name(), standing),
          null,
          null,
          "The extension’s solve controls are unavailable.");
    }
    mountedPresentation().fallbackSolveState(null, null);
    // Site errors can block an owned solve. They cannot establish ownership.
    if (site.refusesSolve())
      return new Report(hostSolveStatus(element.name(), Contributions.SolveStanding.UNAVAILABLE));
    var published =
        solve
            .module()
            .context()
            .solveStatus()
            .filter(report -> element.name().equals(report.element()))
            .orElse(null);
    if (published != null) return bindReport(solve, published, state);
    return members.isEmpty()
        ? null
        : designReport(element, state, solveControlUnavailable(element, solvers.current()));
  }

  private static Report designReport(
      LanguageServer.Element element, @Nullable DesignState state, @Nullable String unavailable) {
    // With members to report, elementState always has something to say about the element.
    var standing = requireNonNull(state).runStanding();
    return new Report(hostSolveStatus(element.name(), standing), null, null, unavailable);
  }

  private Report bindReport(
      SolveOwner solve, Contributions.SolveStatus report, @Nullable DesignState state) {
    var module = solve.module();
    var local = report.solveAction().orElse(null);
    var action = registeredSolveAction(module, report.solveAction()).orElse(null);
    var target = solve.target();
    var published = publishedTarget(module.context(), target, local);
    var designStanding = standing(report, state);
    var blocked =
        !solve.declaredSolver()
                || action == null
                    && (designStanding == Contributions.SolveStanding.SOLVED
                        || designStanding == Contributions.SolveStanding.NEEDS_SOLVE)
            ? solveControlUnavailable(solve.element(), solvers.current())
            : null;
    // An in-flight check still supports the selected action's own admission workflow. Only a
    // retained declaration can establish a target that outlives the selection.
    var standing =
        solve.declaredSolver()
            ? withHostActions(
                module,
                report,
                designStanding,
                target != null || language.checkingDesign() ? action : null,
                blocked)
            : hostSolveStatus(report.element(), designStanding);
    return new Report(standing, published, action, blocked, target);
  }

  private static Optional<String> registeredSolveAction(LoadedModule module, Optional<String> id) {
    return id.filter(local ->
            module.context().actions().stream().anyMatch(action -> action.id().equals(local)))
        .map(local -> ModuleContext.actionId(module.name(), local));
  }

  private static @Nullable Target publishedTarget(
      ModuleContext context, @Nullable Target target, @Nullable String action) {
    if (target == null) return null;
    var binding = context.solveBinding().orElse(null);
    return binding != null
            && binding.action().equals(action)
            && binding.connection() == target.connection()
            && binding.sourceRevision() == target.sourceRevision()
            && binding.declaration().equals(target.declaration().key())
        ? target
        : null;
  }

  private LanguageServer.@Nullable Element selectedElement(@Nullable String name) {
    return selectedElement(name, language.elements());
  }

  private LanguageServer.@Nullable Element selectedElement(
      @Nullable String name, List<LanguageServer.Element> elements) {
    if (name == null) return null;
    Path file = selection.file();
    LanguageServer.Element selected = null;
    for (var element : elements) {
      if (!name.equals(element.name()) || file != null && !file.equals(Path.of(element.path())))
        continue;
      if (selected != null) return null;
      selected = element;
    }
    return selected;
  }

  private static Contributions.SolveStatus hostSolveStatus(
      String element, Contributions.SolveStanding standing) {
    return new Contributions.SolveStatus(
        element, standing, Optional.empty(), Optional.empty(), Optional.empty());
  }

  private Contributions.SolveStatus withHostActions(
      LoadedModule module,
      Contributions.SolveStatus status,
      Contributions.SolveStanding standing,
      @Nullable String action,
      @Nullable String blocked) {
    var detail = registeredSolveAction(module, status.detailAction());
    if (status.detailAction().isEmpty() && status.state() == Contributions.SolveStanding.STOPPED)
      detail = Optional.of(DesignMessagePanel.DETAILS);
    var undo = registeredSolveAction(module, status.undoAction());
    // An omitted Undo leaves the workspace history entry in the menu. A contributed ID owns the
    // slot even while its registration is missing or its command is disabled.
    if (status.undoAction().isEmpty()
        && (blocked == null
            || detail.isPresent()
            || host().commands().unavailableReason(WORKSPACE_UNDO) == null))
      undo = Optional.of(WORKSPACE_UNDO);
    return new Contributions.SolveStatus(
        status.element(), standing, Optional.ofNullable(action), detail, undo);
  }

  /// The standing the host works out from the engine's findings and the members' solve states. A
  /// module reports solve attempts in progress or failed. A report of unavailable controls leaves
  /// the checked design's standing intact.
  private static Contributions.SolveStanding standing(
      Contributions.SolveStatus reported, @Nullable DesignState state) {
    var kept = reported.state();
    if (state == null
        || kept == Contributions.SolveStanding.SOLVING
        || kept == Contributions.SolveStanding.FAILED) return kept;
    return state.runStanding();
  }

  private @Nullable DesignState elementState(
      LanguageServer.Element element,
      @Nullable ExtensionJobs job,
      DesignState.Facts site,
      Map<String, SolveState> solved) {
    var findings = language.diagnostics().stream().filter(element::contains).toList();
    var facts = DesignState.of(language, findings);
    boolean changed =
        solved.values().stream().anyMatch(state -> state == SolveState.STALE)
            || facts.changedSinceSolve();
    boolean pending =
        facts.needSolve() > 0
            || solved.values().stream().anyMatch(state -> state != SolveState.CURRENT);
    var stop = job == null ? Optional.<Jobs.StopAge>empty() : job.latestStop(element.name());
    // Nothing known yet about the element: the host says nothing rather than "Solved".
    if (solved.isEmpty() && stop.isEmpty() && !pending && !site.refusesSolve()) return null;
    return new DesignState(
        new DesignState.Facts(
            facts.engine(),
            0,
            site.errors(),
            site.planErrors(),
            facts.warnings(),
            pending ? Math.max(1, facts.needSolve()) : 0,
            changed,
            false,
            stop,
            DesignState.Cells.NONE,
            false,
            site.blockingFile(),
            site.drawingTools()));
  }

  @Override
  public Map<Viewport.CellRole, String> cellRoleNames(String component) {
    for (var module : session.loadedModules()) {
      if (module.name().equals(component)) return module.context().cellRoleNames();
    }
    return Map.of();
  }

  @Override
  public void onPicturesChanged(Runnable listener) {
    picturesListener = listener;
  }

  /// Tells the window in a later turn, so a module is never asked from inside its own publication
  /// and one that publishes often is read once a turn. A closing window has no form left to update.
  private void picturesMayHaveChanged() {
    if (closed || picturesDue) return;
    picturesDue = true;
    SwingUtilities.invokeLater(() -> {
      picturesDue = false;
      if (!closed) picturesListener.run();
    });
  }

  /// The pictures for the setting `member` of a `kind` element of `component`: the ones of that
  /// component's module, else of the first loaded module that pictures the setting, else empty.
  @Override
  public Optional<Function<String, Optional<Contributions.Picture>>> pictures(
      String component, String kind, String member) {
    var modules = new ArrayList<>(session.loadedModules());
    // The sort is stable, so the other modules keep their order behind the declaring one.
    modules.sort(Comparator.comparing(module -> !module.name().equals(component)));
    for (var module : modules) {
      var pictures = module.context().pictures(kind, member);
      if (pictures.isPresent()) return pictures;
    }
    return Optional.empty();
  }

  /// A range reader bound to one address, or null if its extension contributes no ranges.
  @Override
  public ToolSession.@Nullable LevelReach levelReach(String component, Jobs.Subject address) {
    for (var module : session.loadedModules()) {
      if (module.name().equals(component))
        return module.context().levelRangeQuery(address).map(LevelPicker::new).orElse(null);
    }
    return null;
  }

  private record LevelPicker(ModuleContext.LevelRangeQuery query)
      implements ToolSession.LevelReach {
    @Override
    public Optional<Contributions.ReachableLevels> of(Optional<Contributions.Footprint> footprint) {
      return query.range(footprint);
    }

    @Override
    public void cancel(Optional<Contributions.Footprint> footprint) {
      query.cancel(footprint);
    }
  }

  @Override
  public List<ReportedStop> stopsFor(String element) {
    for (var job : jobs.values()) {
      var stops = job.stopsFor(element);
      if (!stops.isEmpty()) return stops;
    }
    return List.of();
  }

  @Override
  public boolean memberWritten(ElementInspector.MemberChange edit) {
    boolean changed = false;
    for (var job : jobs.values()) changed |= job.memberWritten(edit);
    return changed;
  }

  @Override
  public void cancelRunning() {
    for (var job : List.copyOf(jobs.values())) job.cancelRunning();
  }

  @Override
  public void close() {
    closed = true;
    solvers.close();
    unsubscribe.run();
    session.close();
    if (presentation != null) presentation.close();
    camera.close();
  }

  static LoadChoice ask(
      Component owner, String name, String fingerprint, Consumer<LoadChoice> reply) {
    if (GraphicsEnvironment.isHeadless() || !owner.isShowing()) {
      throw new IllegalStateException("Extension consent requires a visible Studio window");
    }
    var scaffold = loadConfirmation(name, fingerprint);
    var choice = replyOnChoice(scaffold, reply);
    scaffold.showModal(owner, "Load extension");
    return choice.get();
  }

  /// Gives `reply` the choice as it is made, and answers what it was. Every way out of the dialog
  /// is a dismissal. Studio remembers the answer, so only a button makes a choice: Escape and a
  /// window that closes leave it open. The reply cannot wait for `showModal` to return, which a
  /// dialog opened later in another window holds back.
  static Supplier<LoadChoice> replyOnChoice(DialogScaffold scaffold, Consumer<LoadChoice> reply) {
    var choice = new AtomicReference<>(LoadChoice.NONE);
    scaffold.onDismiss(() -> reply.accept(choice.get()));
    requireNonNull(scaffold.primaryButton(), "A question to load a module has a primary button.")
        .addActionListener(event -> {
          choice.set(LoadChoice.LOAD);
          scaffold.dismiss();
        });
    scaffold.onCloseButton(() -> choice.set(LoadChoice.DO_NOT_LOAD));
    return choice::get;
  }

  static DialogScaffold loadConfirmation(String name, String fingerprint) {
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("Load the Studio module for " + name + "?")
            .body(
                FormLayout.form()
                    .field("Extension", Prose.mono(name, "text-primary"))
                    .field("Fingerprint", Prose.mono(fingerprint, "text-primary"))
                    .full(
                        Prose.of(
                            "This code runs inside Studio with your permissions, not in a sandbox. "
                                + "It can read site files and servers.json. Load only code you trust.",
                            "text-primary"))
                    .full(
                        Prose.small(
                            "Studio remembers your choice for identical copies of this extension, even on other sites.",
                            "text-secondary")))
            // Declining is a choice Studio remembers, so it says so rather than Cancel.
            .closeLabel("Do not load")
            .cancelByDefault();
    scaffold.primary("Load module");
    return scaffold;
  }
}
