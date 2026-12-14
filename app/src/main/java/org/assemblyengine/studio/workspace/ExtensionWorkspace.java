package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.View3dPane;

/// Keeps extension navigation on the same selection and camera as the workspace's built-in UI.
final class ExtensionWorkspace implements AutoCloseable {
  private final List<Consumer<Workspace.CameraPlace>> cameraListeners = new ArrayList<>();
  private final ExtensionSession session;
  private final Map<String, ExtensionJobs> jobs = new LinkedHashMap<>();
  private final ExtensionPresentation presentation;
  private final WorkspaceView owner;
  private final LanguageServer language;
  private final ElementSelection selection;
  private final Runnable unsubscribe;
  private List<JComponent> loadNotices = List.of();
  private final Map<String, JComponent> jobNotices = new LinkedHashMap<>();
  private JComponent extensionProblem;
  private long solverGeneration = Long.MIN_VALUE;
  private List<JobClient.Solver> solvers;
  private boolean solverFailure;
  private boolean closed;

  ExtensionWorkspace(
      Path site,
      Path preferencesDirectory,
      ElementSelection selection,
      LanguageServer lsp,
      WorkspaceView owner) {
    this.owner = owner;
    this.language = lsp;
    this.selection = selection;
    View3dPane view = owner.view3dPane();
    presentation = new ExtensionPresentation(owner, selection, lsp);
    var selected = selection.forExtension(lsp);
    Workspace.Camera camera =
        new Workspace.Camera() {
          @Override
          public Workspace.CameraPlace current() {
            return place(view.camera());
          }

          @Override
          public Registration listen(Consumer<Workspace.CameraPlace> listener) {
            cameraListeners.add(listener);
            return () -> cameraListeners.remove(listener);
          }

          @Override
          public void requestMove(Workspace.CameraPlace requested) {
            Workspace.Point eye = requested.eye();
            Workspace.Point target = requested.target();
            if (!finite(eye) || !finite(target))
              throw new IllegalArgumentException("Camera coordinates must be finite");
            double dx = eye.x() - target.x();
            double dy = eye.y() - target.y();
            double dz = eye.z() - target.z();
            double distance = Math.hypot(Math.hypot(dx, dz), dy);
            if (!Double.isFinite(distance) || distance == 0)
              throw new IllegalArgumentException(
                  "Camera eye and target must be distinct finite positions");
            view.moveTo(
                new Camera(
                    target.x(),
                    target.y(),
                    target.z(),
                    Math.atan2(dx, -dz),
                    Math.asin(dy / distance),
                    distance));
          }
        };
    view.onCameraChange(next -> {
      if (!cameraListeners.isEmpty()) {
        Workspace.CameraPlace place = place(next);
        for (var listener : List.copyOf(cameraListeners)) listener.accept(place);
      }
    });
    session =
        new ExtensionSession(
            site,
            preferencesDirectory,
            new ExtensionSession.Host() {
              @Override
              public ModuleContext createContext(String componentId) {
                var job =
                    new ExtensionJobs(
                        componentId,
                        lsp,
                        owner.editorPanel(),
                        owner.runLog(),
                        owner.proposals().previews(),
                        owner::status,
                        problem -> jobNotice(componentId, problem),
                        owner.proposals()::offerJob,
                        owner::refreshExtensionAvailability);
                var edit =
                    new ExtensionEdits(
                        componentId,
                        site,
                        lsp,
                        owner.editorPanel(),
                        owner.proposals(),
                        owner::applyDesignEdit,
                        toolId -> owner.ownsActiveTool(componentId, toolId),
                        ExtensionWorkspace.this::report);
                jobs.put(componentId, job);
                var services =
                    new ModuleContext.Services(
                        componentId,
                        lsp,
                        owner.editorPanel()::openDesignText,
                        new Jobs() {
                          @Override
                          public OwnedJob start(Request request) {
                            if (busy()) {
                              var sentence =
                                  "An extension already has a solve in progress for this site.";
                              jobNotice(componentId, new Notice(sentence, null));
                              throw new ExtensionCalls.Refusal(sentence);
                            }
                            return owner.startExtensionJob(job, request);
                          }

                          @Override
                          public Optional<StopAge> latestStop(String element) {
                            return job.latestStop(element);
                          }
                        },
                        edit,
                        tool -> owner.registerAuthoringTool(componentId, tool),
                        owner.proposals()::registerCheckpointStore,
                        owner::appliedReceipt,
                        owner::openExtensionReceipt,
                        request ->
                            view.pickElement(
                                pickPromptLead(request.prompt()),
                                name ->
                                    referenceByName(name, lsp)
                                        .map(request.accepts()::test)
                                        .orElse(false),
                                name ->
                                    referenceByName(name, lsp)
                                        .filter(request.accepts())
                                        .ifPresentOrElse(request.picked(), request.cancelled()),
                                request.cancelled()),
                        tool -> shapeToolUnavailable(tool, selected, lsp),
                        tool -> {
                          if (shapeToolUnavailable(tool, selected, lsp).isEmpty())
                            owner.startShapeTool(tool.member());
                        },
                        () -> {
                          try {
                            edit.close();
                          } finally {
                            jobNotice(componentId, null);
                            job.close();
                            jobs.remove(componentId);
                            owner.refreshExtensionAvailability();
                          }
                        });
                return new ModuleContext(
                    site, selected, camera, services, ExtensionWorkspace.this::report);
              }

              @Override
              public void started(ExtensionSession.LoadedModule module) {
                presentation.mount(module.name(), module.context());
              }

              @Override
              public void stopped(ExtensionSession.LoadedModule module) {
                presentation.unmount(module.name());
              }

              @Override
              public void loadNotices(List<Notice> notices) {
                showLoadNotices(notices);
              }
            },
            (name, fingerprint) -> ask(owner, name, fingerprint),
            this::report,
            problem -> showLoadNotices(List.of(problem)));
    session.recoveryCopies(EditorPanel::allRecoverySnapshots);
    unsubscribe =
        lsp.onChange(() ->
            SwingUtilities.invokeLater(() -> {
              if (closed) return;
              List.copyOf(jobs.values()).forEach(ExtensionJobs::connectionChanged);
            }));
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

  static String pickPromptLead(String prompt) {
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

  private void jobNotice(String component, Notice problem) {
    if (problem == null) jobNotices.remove(component);
    else jobNotices.put(component, noticeRow("extensionSolveNotice", problem));
    syncNotices();
  }

  private void syncNotices() {
    var rows = new ArrayList<>(loadNotices);
    rows.addAll(jobNotices.values());
    if (extensionProblem != null) rows.add(extensionProblem);
    owner.extensionNotices(rows);
  }

  private JComponent noticeRow(String name, Notice problem) {
    String id = problem.actionId();
    if (id == null || owner.unavailableReason(id) != null) return noticeRow(name, problem, null);
    long generation = language.connectionGeneration();
    return noticeRow(
        name,
        problem,
        () -> {
          if (owner.unavailableReason(id) != null
              || (id.equals("language.disconnect")
                  && generation != language.connectionGeneration())) return;
          if (problem.action() != null) problem.action().run();
          if (problem.action() == null || id.equals("view.runs")) owner.run(id);
        });
  }

  static JComponent noticeRow(String name, Notice problem, Runnable recovery) {
    int gap = StudioTheme.px("space-4");
    var headline =
        Prose.small(problem.message(), problem.warning() ? "warning-text" : "text-primary");
    headline.setName(name);
    var row = Ui.column(gap, headline);
    if (!problem.warning()) StudioTheme.bg(row, "surface-panel");
    row.setBorder(Ui.pad(gap, StudioTheme.px("space-12"), gap, StudioTheme.px("space-12")));
    String id = problem.actionId();
    if (recovery != null) {
      var button =
          Buttons.secondary(
              switch (id) {
                case "tools.cancel-job" -> "Stop";
                case "view.runs" -> "Open solve report";
                default -> Actions.get(id).name();
              },
              Buttons.Height.COMPACT);
      button.setName(name + "Action");
      button.putClientProperty("studio.actionId", id);
      button.setActionCommand(id);
      button.addActionListener(event -> recovery.run());
      var actions = Ui.row(gap, button);
      actions.setAlignmentX(Component.LEFT_ALIGNMENT);
      row.add(javax.swing.Box.createVerticalStrut(gap));
      row.add(actions);
    }
    if (problem.details() != null) {
      row.add(javax.swing.Box.createVerticalStrut(gap));
      row.add(ProblemDetails.disclosure(name + "Details", problem.details()));
    }
    return row;
  }

  void start() {
    session.start();
  }

  ExtensionSession session() {
    return session;
  }

  ExtensionPresentation presentation() {
    return presentation;
  }

  boolean busy() {
    return jobs.values().stream().anyMatch(ExtensionJobs::busy);
  }

  /// Whether a module's solve is held until the design check in flight settles.
  boolean solveWaitingForCheck() {
    return jobs.values().stream().anyMatch(ExtensionJobs::waitingForCheck);
  }

  /// Cancels the solve that waits for the design check, before it reaches the engine.
  void cancelSolveWait() {
    for (var job : List.copyOf(jobs.values())) if (job.waitingForCheck()) job.cancelRunning();
  }

  /// The newest stop of any element's solve, for the design as a whole.
  Optional<Jobs.StopAge> anyStop() {
    Optional<Jobs.StopAge> found = Optional.empty();
    for (var job : jobs.values()) {
      var stop = job.anyStop();
      if (stop.orElse(null) == Jobs.StopAge.CURRENT) return stop;
      if (stop.isPresent()) found = stop;
    }
    return found;
  }

  private void loadSolvers() {
    if (closed) return;
    var state = language.state();
    if (state != LanguageServer.State.READY && state != LanguageServer.State.PAUSED) {
      solverGeneration = Long.MIN_VALUE;
      solvers = null;
      return;
    }
    long generation = language.connectionGeneration();
    if (solverGeneration == generation) return;
    solverGeneration = generation;
    solvers = null;
    solverFailure = false;
    new JobClient(ServeChannel.over(language))
        .list()
        .whenComplete((result, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (closed
                  || solverGeneration != generation
                  || language.connectionGeneration() != generation) return;
              if (failure == null) solvers = result;
              else solverFailure = true;
              owner.refreshExtensionAvailability();
            }));
  }

  String missingSolveReason(boolean solve) {
    if (selection.current() != null && !owner.solveElementLoading()) loadSolvers();
    LanguageServer.Element selected = null;
    for (var element : language.elements()) {
      if (element.name().equals(selection.current())
          && (selection.file() == null || selection.file().toString().equals(element.path()))) {
        selected = element;
        break;
      }
    }
    return missingSolveReason(
        owner.solveEngineReady(),
        owner.solveEngineStarting(),
        selection.current(),
        selected,
        solvers,
        owner.solveElementLoading(),
        solverFailure,
        solve);
  }

  static String missingSolveReason(
      LanguageServer.State state,
      String name,
      LanguageServer.Element element,
      List<JobClient.Solver> solvers,
      boolean loading) {
    return missingSolveReason(
        state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED,
        state == LanguageServer.State.RELOADING,
        name,
        element,
        solvers,
        loading,
        false,
        false);
  }

  static String missingSolveReason(
      boolean ready,
      boolean starting,
      String name,
      LanguageServer.Element element,
      List<JobClient.Solver> solvers,
      boolean loading,
      boolean failure,
      boolean solve) {
    if (starting) return "The engine is starting.";
    if (name == null) return ElementSelection.SELECT_TO_SOLVE;
    if (loading || element == null)
      return "Loading " + name + ". Solve is offered when it has loaded.";
    if (!ready) return "The engine is not ready.";
    if (solvers == null)
      return failure
          ? "Studio couldn't load solve options for " + name + "."
          : "Loading solve options for " + name + ".";
    boolean declared =
        solvers.stream()
            .anyMatch(solver ->
                solver.component().equals(element.component())
                    && solver.kinds().contains(element.kind()));
    return declared
        ? solve
            ? "The extension doesn't offer Solve in Studio for " + name + "."
            : "Studio has no solve options for " + name + "."
        : "There is nothing to solve for " + name + " (" + element.kind() + ").";
  }

  /// Whether a loaded module owns an element of this site, so Solve has a place in the toolbar. A
  /// starting engine has listed nothing yet, and the elements it will list keep Solve's place.
  boolean solvesAnyElement() {
    var modules = new java.util.HashSet<String>();
    for (var module : session.loadedModules()) modules.add(module.name());
    for (var element : language.shownElements())
      if (modules.contains(element.component())) return true;
    return false;
  }

  Optional<Contributions.SolveStatus> solveStatus() {
    String current = selection.current();
    LanguageServer.Element selected = null;
    if (current != null) {
      for (var element : language.elements()) {
        if (current.equals(element.name())
            && (selection.file() == null || selection.file().toString().equals(element.path()))) {
          selected = element;
          break;
        }
      }
    }
    var job = selected == null ? null : jobs.get(selected.component());
    var state = selected == null ? null : elementState(selected, current, job);
    if (job != null && job.presentationFailed()) {
      var standing = state == null ? null : state.runStanding();
      presentation.fallbackSolveState(selected.component(), standing);
      return standing == null
          ? Optional.empty()
          : Optional.of(
              new Contributions.SolveStatus(
                  current, standing, Optional.empty(), Optional.empty(), Optional.empty()));
    }
    presentation.fallbackSolveState(null, null);
    // A source that does not compile keeps the run widget in the toolbar, disabled, so Solve never
    // vanishes; the module cannot report on an element the engine could not bind.
    if (state != null && state.standing() == DesignState.Standing.BROKEN_SOURCE)
      return Optional.of(
          new Contributions.SolveStatus(
              current, state.runStanding(), Optional.empty(), Optional.empty(), Optional.empty()));
    for (var module : session.loadedModules()) {
      var moduleJobs = jobs.get(module.name());
      if (moduleJobs != null && moduleJobs.presentationFailed()) continue;
      var reported = module.context().solveStatus();
      if (reported.isEmpty()) continue;
      var status = reported.orElseThrow();
      String component = module.name();
      var detail = status.detailAction().map(id -> ModuleContext.actionId(component, id));
      if (detail.isEmpty()
          && status.state() == Contributions.SolveStanding.STOPPED
          && owner.unavailableReason(DesignMessagePanel.DETAILS) == null)
        detail = Optional.of(DesignMessagePanel.DETAILS);
      var undo = status.undoAction().map(id -> ModuleContext.actionId(component, id));
      if (undo.isEmpty() && owner.unavailableReason(ProposalController.UNDO_ACCEPT) == null)
        undo = Optional.of(ProposalController.UNDO_ACCEPT);
      return Optional.of(
          new Contributions.SolveStatus(
              status.element(),
              standing(status, state),
              status.solveAction().map(id -> ModuleContext.actionId(component, id)),
              detail,
              undo));
    }
    return Optional.empty();
  }

  /// The standing the host works out from the engine's findings and the members' solve states. A
  /// module's own report stands only for what the host cannot see: a solve running, one that
  /// failed, or one that is not offered.
  private static Contributions.SolveStanding standing(
      Contributions.SolveStatus reported, DesignState state) {
    var kept = reported.state();
    if (state == null
        || kept == Contributions.SolveStanding.SOLVING
        || kept == Contributions.SolveStanding.FAILED
        || kept == Contributions.SolveStanding.UNAVAILABLE) return kept;
    return state.runStanding();
  }

  private DesignState elementState(LanguageServer.Element element, String name, ExtensionJobs job) {
    var findings = language.diagnostics().stream().filter(element::contains).toList();
    var solved = selection.solveStates();
    var facts = DesignState.of(language, findings);
    var site = DesignState.site(language, false);
    boolean changed =
        solved.values().stream().anyMatch(state -> state == Workspace.SolveState.STALE)
            || facts.changedSinceSolve();
    boolean pending =
        facts.needSolve() > 0
            || solved.values().stream().anyMatch(state -> state != Workspace.SolveState.CURRENT);
    var stop = job == null ? Optional.<Jobs.StopAge>empty() : job.latestStop(name);
    // Nothing known yet about the element: the host says nothing rather than "Solved".
    if (solved.isEmpty() && stop.isEmpty() && !pending && site.errors() == 0) return null;
    return new DesignState(
        new DesignState.Facts(
            facts.engine(),
            0,
            site.errors(),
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

  java.util.Map<org.assemblyengine.studio.api.Viewport.CellRole, String> cellRoleNames(
      String component) {
    for (var module : session.loadedModules()) {
      if (module.name().equals(component)) return module.context().cellRoleNames();
    }
    return java.util.Map.of();
  }

  /// The pictures of the first loaded module that pictures the setting `member` of a `kind`
  /// element, or empty when none does.
  java.util.Optional<
          java.util.function.Function<
              String, java.util.Optional<org.assemblyengine.studio.api.Contributions.Picture>>>
      pictures(String kind, String member) {
    for (var module : session.loadedModules()) {
      var pictures = module.context().pictures(kind, member);
      if (pictures.isPresent()) return pictures;
    }
    return java.util.Optional.empty();
  }

  /// A range reader bound to one address, or null if its extension contributes no ranges.
  org.assemblyengine.studio.tools.ToolSession.LevelReach levelReach(
      String component, org.assemblyengine.studio.api.Jobs.Subject address) {
    for (var module : session.loadedModules()) {
      if (module.name().equals(component) && module.context().hasLevelRanges())
        return footprint -> module.context().levelRange(address, footprint);
    }
    return null;
  }

  List<ExtensionJobs.ReportedStop> stopsFor(String element) {
    for (var job : jobs.values()) {
      var stops = job.stopsFor(element);
      if (!stops.isEmpty()) return stops;
    }
    return List.of();
  }

  boolean memberWritten(ElementInspector.MemberChange edit) {
    boolean changed = false;
    for (var job : jobs.values()) changed |= job.memberWritten(edit);
    return changed;
  }

  void cancelRunning() {
    for (var job : List.copyOf(jobs.values())) job.cancelRunning();
  }

  @Override
  public void close() {
    closed = true;
    unsubscribe.run();
    session.close();
    presentation.close();
    cameraListeners.clear();
  }

  private static boolean ask(Component owner, String name, String fingerprint) {
    if (GraphicsEnvironment.isHeadless() || !owner.isShowing()) {
      throw new IllegalStateException("Extension consent requires a visible Studio window");
    }
    var scaffold = loadConfirmation(name, fingerprint);
    var load = new boolean[1];
    scaffold
        .primaryButton()
        .addActionListener(event -> {
          load[0] = true;
          scaffold.dismiss();
        });
    scaffold.showModal(owner, "Load extension");
    return load[0];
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

  private static Workspace.CameraPlace place(Camera camera) {
    double[] eye = camera.eye();
    return new Workspace.CameraPlace(
        new Workspace.Point(eye[0], eye[1], eye[2]),
        new Workspace.Point(camera.x(), camera.y(), camera.z()));
  }

  private static boolean finite(Workspace.Point point) {
    return Double.isFinite(point.x()) && Double.isFinite(point.y()) && Double.isFinite(point.z());
  }
}
