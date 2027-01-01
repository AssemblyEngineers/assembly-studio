package org.assemblyengine.studio.workspace.drawing;

import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.DrawingShape;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.ToolLayer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.editor.EditorReading;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// One worker session for toolbar commands, palette commands and the drawing in the view.
public final class ToolPanel {
  private static final List<String> RECOVERY_ACTIONS =
      List.of(
          "tools.retry-drawing",
          "tools.retry-list",
          "tools.open-design-file",
          "tools.notice-details",
          "tools.dismiss-notice");

  private final DrawingToolCatalog catalog;
  private final StartChannel worker;
  private final LanguageServer lsp;
  private final SiteActions actions;
  private final ActionContext context;
  private final View3dPane view;
  private final ToolSession session;
  private final ToolLayer layer;
  private final DiscoveredToolActions discovered;
  private final DrawingSelection selection;
  private static final String CHOOSE_AGAIN = "The drawing tools changed. Choose a tool again.";
  private static final String SELECTION_CHANGED =
      "The selection changed. Choose a drawing tool again.";
  private boolean closed;
  private Runnable changed = () -> {};
  private Consumer<Runnable> afterPreviewChanges = Runnable::run;
  private BooleanSupplier externalJobs = () -> false;
  private BooleanSupplier externalJobWaits = () -> false;
  private BooleanSupplier externalSurveyWaits = () -> false;
  private Supplier<@Nullable String> externalJobName = () -> null;
  private BooleanSupplier externalSurvey = () -> false;
  private final SurveyBoxDrawing surveyBox;
  private static final String TOOL_JOB_RUNNING = "A tool job is running.";
  private static final String CANCEL_SOLVE = "Cancel solve";
  public static final String CANCEL_SURVEY = "Cancel survey";
  private final DrawingKeys keys;
  private Runnable cancelExternalJobs = () -> {};
  private final GestureEditors gestures;
  private final ToolDrawingEditor drawingEditor;
  private boolean finishing;
  private final DrawnElement drawn;
  private final List<RegisteredTool> moduleTools = new ArrayList<>();
  private @Nullable RegisteredTool moduleToolOwner;
  private final Function<String, @Nullable String> text;
  private Supplier<@Nullable String> activeFile = () -> null;
  private final DrawingFocus focus;
  private Supplier<List<Path>> designFiles = List::of;
  private @Nullable Path assembly;
  private @Nullable Consumer<Path> openDesignFile;
  private @Nullable BiConsumer<Path, Runnable> openDesignFileForDrawing;
  private @Nullable ScratchDrawingForm scratchForm;
  private long drawingRequest;
  private @Nullable KeptStart keptStart;
  private Supplier<@Nullable EditorReading> waitingForRead = () -> null;
  private final Runnable unfollow;
  private Runnable unfollowPicks = () -> {};
  private DrawingToolCatalog.@Nullable Choice unboundChoice;
  private Presenter presenter;

  /// How the panel opens its dialogs. Headless tests drive the same dialogs without a window.
  @FunctionalInterface
  interface Presenter {
    void show(DialogScaffold dialog, String title, boolean modal);
  }

  private record NewDrawing(String kind, @Nullable String snapshot, String guidance) {}

  private record ToolStart(
      long request,
      DrawingToolCatalog.Choice choice,
      @Nullable RegisteredTool owner,
      ElementInspector.@Nullable MemberSelection selection,
      Workspace.Selected before,
      String scratchFile,
      Map<String, List<String>> picks) {}

  /// A chosen start that waits for the catalog, or for something `ready` answers for: a file being
  /// read, or the Inspector reading its element again. `waiting` is what the status bar says of it.
  private record KeptStart(
      ToolStart start, BooleanSupplier ready, Runnable resume, String waiting) {}

  public ToolPanel(
      LanguageServer lsp,
      ServeChannel channel,
      SiteActions actions,
      ActionContext context,
      View3dPane view,
      Function<String, @Nullable String> text,
      BiConsumer<WorkspaceEdit, Consumer<@Nullable String>> apply) {
    this.lsp = lsp;
    this.actions = actions;
    this.context = context;
    this.view = view;
    this.text = text;
    selection = new DrawingSelection(lsp);
    drawn = new DrawnElement(lsp, text, selection, this::drawingResult);
    presenter = this::showDialog;
    catalog =
        new DrawingToolCatalog(lsp, channel, this::toolConnectionChanged, this::catalogChanged);
    discovered =
        new DiscoveredToolActions(
            actions,
            () -> closed ? List.of() : catalog.lastKnown(),
            this::declaredByModule,
            this::startReason,
            this::startDiscovered);
    worker = new StartChannel(channel, catalog);
    session = createSession(worker, apply);
    layer = new ToolLayer(view, session);
    layer.changeHeightAction(() -> MenuBars.dispatch(context, "inspector.changeHeight"));
    drawingEditor =
        new ToolDrawingEditor(session, context, this::focusCanvas, layer::drawingInputChanged);
    focus = new DrawingFocus(view, drawingEditor.component());
    gestures =
        new GestureEditors(
            session,
            layer,
            context,
            view,
            view::focus,
            selection,
            (dialog, title, modal) -> presenter.show(dialog, title, modal),
            new GestureEditors.Updates() {
              @Override
              public void changed() {
                changed.run();
              }

              @Override
              public void focusCanvas() {
                ToolPanel.this.focusCanvas();
              }
            });
    layer.coordinateField(drawingEditor.component());
    layer.drawingCommands(this::unavailableReason, id -> MenuBars.dispatch(context, id));
    layer.refusals(context::status);
    registerRecoveryActions();
    layer.notices(this::externalNotice);
    session.onFinished(this::finished);
    session.onChange(this::sessionChanged);
    keys =
        new DrawingKeys(
            view,
            session,
            layer,
            drawingEditor,
            context,
            new DrawingKeys.Commands() {
              @Override
              public @Nullable String unavailableReason(String id) {
                return ToolPanel.this.unavailableReason(id);
              }

              @Override
              public boolean picking() {
                return gestures.picking();
              }

              @Override
              public void openEditor(String initial) {
                openDrawingEditor(initial);
              }

              @Override
              public void dropKeptStart() {
                ToolPanel.this.dropKeptStart();
              }
            });
    catalog.refresh();
    unfollow = followForKeptStart();
    surveyBox = new SurveyBoxDrawing(this);
  }

  /// Hears what can end or resume a kept start besides the catalog, and returns what stops it.
  private Runnable followForKeptStart() {
    // A check can begin and end between two of the catalog's looks, which then publishes nothing.
    // A kept start looks for itself after the catalog's listener has.
    var language = lsp.onChange(() -> SwingUtilities.invokeLater(this::resumeKeptStart));
    var refusals = actions.onRefusal(this::choiceRefused);
    return () -> {
      language.run();
      refusals.run();
    };
  }

  /// Where a module's survey has its box drawn.
  public SurveyBoxDrawing surveyBox() {
    return surveyBox;
  }

  private void toolConnectionChanged() {
    session.connectionChanged(ToolSession.CONNECTION_CHANGED);
  }

  private void showDialog(DialogScaffold dialog, String title, boolean modal) {
    if (modal) dialog.showModal(view, title);
    else dialog.show(view, title);
  }

  /// Binds the worker to current editor text and the workspace's edit handler.
  private ToolSession createSession(
      ServeChannel channel, BiConsumer<WorkspaceEdit, Consumer<@Nullable String>> apply) {
    return new ToolSession(
        channel,
        new ToolSession.Host() {
          @Override
          public @Nullable String text(String path) {
            return text.apply(path);
          }

          @Override
          public boolean acceptsElements(Path path) {
            return ToolPanel.this.acceptsElements(path);
          }

          @Override
          public @Nullable String assembly() {
            return assembly == null ? null : assembly.toString();
          }

          @Override
          public Optional<List<LanguageServer.Element>> pickElements() {
            var elements = lsp.elements();
            if (elements.isEmpty() && lsp.elementsSnapshot().isEmpty()) return Optional.empty();
            return Optional.of(
                elements.stream()
                    .filter(
                        element -> assembly == null || element.name().startsWith(assembly + "."))
                    .toList());
          }

          @Override
          public boolean editsDesign() {
            return ToolPanel.editsDesign(moduleToolOwner);
          }

          @Override
          public @Nullable Target currentTarget(Target original) {
            return drawn.target(original);
          }

          @Override
          public void apply(WorkspaceEdit edit, Consumer<@Nullable String> done) {
            apply.accept(edit, done);
          }
        });
  }

  private static boolean editsDesign(@Nullable RegisteredTool owner) {
    return owner == null || owner.declaration.editsDesign();
  }

  /// Publishes drawing state before updating the editors tied to the worker session.
  private void sessionChanged() {
    view.clearObsoleteEditRetry();
    updateDrawingLifetime();
    changed.run();
    gestures.sessionChanged();
  }

  private void updateDrawingLifetime() {
    focus.follow(session.tool() != null || session.hostDraft() != null);
    if (session.tool() == null && !session.canRetry()) moduleToolOwner = null;
    var notice = session.notice();
    if (session.session() != null
        || session.tool() == null
            && (notice == null || !"tools.retry-drawing".equals(notice.actionId())))
      unboundChoice = null;
    if (session.placement() == null || session.busy() || !drawingEditor.matchesStep()) {
      drawingEditor.close();
    }
  }

  private void openDrawingEditor(String initial) {
    drawingEditor.open(initial);
    focus.request(drawingEditor);
  }

  private void submitDrawingInput() {
    drawingEditor.addPoint();
    if (drawingEditor.isOpen()) focus.request(drawingEditor);
    else focusCanvas();
  }

  boolean measurementTyping() {
    return layer.measurementTyping();
  }

  String measurementDisplayValue() {
    return layer.measurementDisplayValue();
  }

  /// Lets Return and Escape drive an open drawing from anywhere in `workspace`'s window, until the
  /// panel closes.
  public void watchDrawingEscape(JComponent workspace) {
    keys.watch(workspace);
  }

  public ToolLayer layer() {
    return layer;
  }

  public ToolSession session() {
    return session;
  }

  ElementInspector.@Nullable MemberSelection selection() {
    return selection.current();
  }

  @Nullable String shapeEditReason() {
    if (externalJobs.getAsBoolean()) return externalJobReason();
    return selection.shapeEditReason();
  }

  void startDrawing(ToolSession.HostDraft draft) {
    nextDrawingRequest();
    rememberFocus();
    drawn.forgetFinishedBox();
    showDrawingView();
    focusCanvas();
    session.beginDrawing(draft);
    focusCanvas();
  }

  void startHeight(ToolSession.HostDraft draft, List<Point> box) {
    nextDrawingRequest();
    rememberFocus();
    drawn.forgetFinishedBox();
    showDrawingView();
    focusCanvas();
    session.beginHeight(draft, box);
    focusCanvas();
  }

  void changeRedrawnHeight() {
    nextDrawingRequest();
    rememberFocus();
    showDrawingView();
    focusCanvas();
    session.changeHeight();
    focusCanvas();
  }

  private void showDrawingView() {
    if (view.mode() != ViewMode.SCENE
        && view.mode() != ViewMode.PLAN
        && view.mode() != ViewMode.ELEVATION) context.run("scene.mode-3d");
  }

  void drawingResult(String text) {
    context.status(text + " " + Actions.designUndoHint());
  }

  void retryShapeEdit(String failure, BooleanSupplier current) {
    view.editSaveNotice(failure, current, session::commit);
  }

  public @Nullable String drawingActionName(String id) {
    String gesture = gestures.actionName(id);
    if (gesture != null) return gesture;
    if (id.equals("tools.cancel") && session.tool() != null && !session.needsDrawing())
      return "Cancel edit";
    return switch (id) {
      case "tools.commit" -> layer.finishLabel();
      case "tools.draw-height" -> drawingEditor.submitLabel(id);
      default -> null;
    };
  }

  public String drawingHistoryName() {
    var draft = session.hostDraft();
    if (draft != null) return draft.title();
    if (moduleToolOwner != null) return historyName(moduleToolOwner.declaration);
    var tool = session.tool();
    return tool == null ? "Draw shape" : humanTitle(tool.name());
  }

  /// A module may declare no label for its result, and the edit still needs a name in history.
  private static String historyName(Viewport.Tool declaration) {
    String label = declaration.resultLabel();
    return label == null || label.isBlank() ? declaration.title() : label;
  }

  /// Whether a tool, drawn or from a module, is active and so names the edit it makes.
  public boolean namesHistory() {
    return session.hostDraft() != null || moduleToolOwner != null || session.tool() != null;
  }

  boolean ownsActiveTool(String componentId, String toolId) {
    var active = session.tool();
    return !externalJobs.getAsBoolean()
        && active != null
        && (finishing || (session.session() != null && session.unavailableReason("move") == null))
        && active.component().equals(componentId)
        && (active.name().equals(toolId)
            || moduleToolOwner != null
                && moduleToolOwner
                    .declaration
                    .id()
                    .equals(ModuleContext.toolId(componentId, toolId)));
  }

  public OptionalLong activeToolOwnership(String componentId, String toolId) {
    return ownsActiveTool(componentId, toolId)
        ? OptionalLong.of(session.ownership())
        : OptionalLong.empty();
  }

  public Viewport.ToolRegistration registerAuthoringTool(
      String componentId, Viewport.Tool declaration) {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Register tools on the event thread.");
    if (closed) throw new IllegalStateException("This workspace is closed.");
    var registration = new RegisteredTool(componentId, declaration);
    actions.register(
        SiteActions.SiteAction.of(
                declaration.actionId(), declaration.title(), registration::requestActivation)
            .availableWhen(() -> registration.unavailableReason().orElse(null)));
    moduleTools.add(registration);
    refreshDiscovered();
    return registration;
  }

  private final class RegisteredTool implements Viewport.ToolRegistration {
    private final String component;
    private final Viewport.Tool declaration;
    private final List<Consumer<Viewport.Finished>> listeners = new ArrayList<>();
    private final ExtensionCommand command;
    private boolean removed;

    RegisteredTool(String component, Viewport.Tool declaration) {
      this.component = Objects.requireNonNull(component);
      this.declaration = Objects.requireNonNull(declaration);
      this.command =
          new ExtensionCommand(
              declaration.actionId(),
              declaration.title(),
              declaration.description(),
              declaration.icon(),
              null,
              () -> moduleToolOwner == this && session.tool() != null);
      Objects.requireNonNull(declaration.workerToolId());
    }

    private DrawingToolCatalog.@Nullable Choice workerChoice(DrawingToolCatalog.Result result) {
      return result.tools().stream()
          .filter(this::matches)
          .findFirst()
          .map(result::choose)
          .orElse(null);
    }

    private boolean matches(ToolClient.ToolInfo tool) {
      return tool.component().equals(component) && tool.name().equals(declaration.workerToolId());
    }

    @Override
    public Optional<String> unavailableReason() {
      if (!SwingUtilities.isEventDispatchThread())
        throw new IllegalStateException("Read tool availability on the event thread.");
      if (removed || closed) return Optional.of("This tool is no longer available.");
      if (moduleToolOwner == this && session.tool() != null)
        return Optional.ofNullable(session.unavailableReason("cancel"));
      return startRefusal();
    }

    private Optional<String> startRefusal() {
      var reason = declaration.unavailableReason().get();
      if (reason.isPresent()) return reason;
      var result = catalog.current();
      if (result == null) return Optional.ofNullable(catalog.unavailableReason());
      var choice = workerChoice(result);
      return Optional.ofNullable(
          choice == null
              ? "This component doesn’t provide this drawing tool."
              : activationReason(choice.tool(), ToolPanel.this::designFileForScratch));
    }

    @Override
    public void requestActivation() {
      activateOrToggle(null);
    }

    @Override
    public void requestActivation(Map<String, List<String>> picks) {
      if (!SwingUtilities.isEventDispatchThread())
        throw new IllegalStateException("Start tools on the event thread.");
      if (removed || closed) throw new IllegalStateException("This tool is no longer available.");
      var snapshot = new LinkedHashMap<String, List<String>>();
      picks.forEach(
          (name, elements) -> snapshot.put(Objects.requireNonNull(name), List.copyOf(elements)));
      activateOrToggle(Collections.unmodifiableMap(snapshot));
    }

    private boolean keptWhileReading(@Nullable Map<String, List<String>> picks) {
      var read = waitingForRead.get();
      if (read == null || removed || closed) return false;
      // Pressing the tool that is drawing ends it, which needs no file.
      if (picks == null && moduleToolOwner == this && session.tool() != null) return false;
      if (declaration.unavailableReason().get().isPresent()) return false;
      var result = catalog.current();
      var choice = result == null ? null : workerChoice(result);
      if (choice == null) return false;
      var chosen = requestTool(choice, this, "", picks == null ? Map.of() : picks);
      keepWhileReading(chosen, read, () -> activateOrToggle(picks));
      return true;
    }

    private void activateOrToggle(@Nullable Map<String, List<String>> picks) {
      if (keptWhileReading(picks)) return;
      var refusal = picks == null ? unavailableReason() : startRefusal();
      if (removed || closed) throw new IllegalStateException("This tool is no longer available.");
      if (refusal.isPresent()) {
        choiceRefused(declaration.actionId());
        if (session.tool() == null) {
          layer.title(declaration.title());
          session.drawingError(refusal.get());
        } else context.status(refusal.get());
        return;
      }
      if (picks == null && moduleToolOwner == this && session.tool() != null) {
        nextDrawingRequest();
        session.cancel();
        return;
      }
      // Extension code asks for its tool here, past the command's own dispatch.
      var held = actions.heldReason(declaration.actionId());
      if (held != null) {
        choiceRefused(declaration.actionId());
        context.status(held);
        return;
      }
      var result = catalog.current();
      var choice = result == null ? null : workerChoice(result);
      if (choice == null) {
        context.status(CHOOSE_AGAIN);
        return;
      }
      var requested =
          requestTool(
              choice, this, scratchFileFor(choice.tool()), picks == null ? Map.of() : picks);
      session.switchTool(() -> activate(requested));
    }

    private void activate(ToolStart requested) {
      if (!ownsRequest(requested)) return;
      // Ending the previous tool takes a round trip, and a check can begin meanwhile.
      keepUntilAnswered(
          requested,
          () -> catalog.refusal(requested.choice()) != null || !awaitsMembers(requested),
          () -> activateAnswered(requested));
    }

    private void activateAnswered(ToolStart chosen) {
      String reason =
          declaration.unavailableReason().get().orElseGet(() -> catalog.refusal(chosen.choice()));
      var requested = chosen;
      if (reason == null) {
        requested = onElementAsItIs(chosen);
        if (requested == null) return;
        reason = activationReason(requested.choice().tool(), requested::scratchFile);
      }
      if (reason == null) start(requested);
      else {
        layer.title(declaration.title());
        session.drawingError(reason);
      }
    }

    @Override
    public Registration listenFinished(Consumer<Viewport.Finished> listener) {
      if (removed) throw new IllegalStateException("This tool is closed.");
      listeners.add(Objects.requireNonNull(listener));
      return () -> listeners.remove(listener);
    }

    @Override
    public void close() {
      if (!SwingUtilities.isEventDispatchThread())
        throw new IllegalStateException("Close tools on the event thread.");
      if (removed) return;
      removed = true;
      actions.remove(declaration.actionId());
      moduleTools.remove(this);
      listeners.clear();
      refreshDiscovered();
      if (moduleToolOwner == this) {
        moduleToolOwner = null;
        session.cancel();
      }
    }
  }

  private boolean keptSelection(ToolStart requested) {
    var elements = requested.before().elements();
    String name = elements.isEmpty() ? null : elements.getFirst().id();
    if (selection.same(requested.selection(), name)) return true;
    session.drawingError(SELECTION_CHANGED);
    return false;
  }

  /// The members the choice was made on, or null when nothing was selected or its members had not
  /// been read.
  private static ElementInspector.@Nullable MemberSelection chosenMembers(ToolStart requested) {
    var members = requested.selection();
    var elements = requested.before().elements();
    return members != null
            && !elements.isEmpty()
            && elements.getFirst().id().equals(members.members().element().name())
        ? members
        : null;
  }

  private boolean declared(ElementInspector.MemberSelection chosen) {
    var name = chosen.members().element().name();
    var path = chosen.target().path();
    return lsp.elements().stream()
        .anyMatch(element -> element.name().equals(name) && element.path().equals(path));
  }

  /// Whether the Inspector has yet to read the chosen element as the design now has it.
  private boolean awaitsMembers(ToolStart requested) {
    var chosen = chosenMembers(requested);
    return chosen != null
        && chosen.members().element().name().equals(selection.name())
        && !selection.isCurrent()
        && declared(chosen);
  }

  /// The start on the chosen element as the design has it now: the choice was of the element, not
  /// of what it held before a check. Null, with the reason shown, when the element is gone or
  /// another one is selected.
  private @Nullable ToolStart onElementAsItIs(ToolStart requested) {
    var chosen = chosenMembers(requested);
    if (chosen == null) return keptSelection(requested) ? requested : null;
    var name = chosen.members().element().name();
    var path = chosen.target().path();
    var now = selection.current();
    if (now == null
        || !selection.isCurrent()
        || !name.equals(selection.name())
        || !now.target().path().equals(path)) {
      session.drawingError(
          declared(chosen)
              ? SELECTION_CHANGED
              : name + " is no longer in " + path + ". Choose a drawing tool again.");
      return null;
    }
    var file = requested.scratchFile();
    return new ToolStart(
        requested.request(),
        requested.choice(),
        requested.owner(),
        now,
        selection.snapshot(),
        file.isBlank() ? scratchFileFor(requested.choice().tool()) : file,
        requested.picks());
  }

  public void select(ElementInspector.MemberSelection selected) {
    // The inspector reports members again on every engine update. Only a different selection
    // changes what tools are available, and each refresh rebuilds toolbar and menu state.
    if (!selection.update(selected)) return;
    drawn.selectionChanged();
    gestures.updatePick();
    session.refreshLevelRange();
    changed.run();
    // Queued, since the Inspector reports from inside its own update.
    if (keptStart != null) SwingUtilities.invokeLater(this::resumeKeptStart);
  }

  public void levelSettingsChanged() {
    session.refreshLevelRange();
    layer.drawingInputChanged();
  }

  public boolean loading() {
    return catalog.loading();
  }

  public void onStateChanged(Runnable listener) {
    changed = listener;
  }

  /// Runs once each time a drawing opens, whichever tool or form opened it.
  public void onDrawingOpened(Runnable listener) {
    focus.onOpened(listener);
  }

  /// `after` runs work once any preview change still waiting has been made, and at once when none
  /// is. It is called on the event thread.
  public void afterPreviewChanges(Consumer<Runnable> after) {
    afterPreviewChanges = after;
  }

  public void externalJobs(
      BooleanSupplier running, Supplier<@Nullable String> name, Runnable cancel) {
    externalJobs = running;
    externalJobName = name;
    cancelExternalJobs = cancel;
    layer.externalJobs(running);
    layer.externalJobName(name);
    layer.drawingInputChanged();
  }

  /// Says whether the module job is a survey, which the control that stops it names.
  public void externalSurvey(BooleanSupplier survey) {
    externalSurvey = survey;
  }

  /// A queued solve blocks tools while the toolbar's run widget reports its pending status.
  public void externalJobWaits(BooleanSupplier waiting, BooleanSupplier survey) {
    externalJobWaits = waiting;
    externalSurveyWaits = survey;
    layer.externalJobWaits(waiting, survey);
  }

  /// Only a started module job can be stopped from the drawing controls.
  private boolean externalJobRunning() {
    return externalJobs.getAsBoolean() && !externalJobWaits.getAsBoolean();
  }

  private String externalJobReason() {
    if (!externalJobWaits.getAsBoolean())
      return ToolLayer.externalJobRunning(externalJobName.get());
    return externalSurveyWaits.getAsBoolean() ? ToolLayer.SURVEY_WAITS : ToolLayer.SOLVE_WAITS;
  }

  /// The strip names the running solve, as the Inspector does, and stops it with Cancel solve.
  private ToolSession.Notice runningJobNotice() {
    if (!externalJobRunning())
      return new ToolSession.Notice(TOOL_JOB_RUNNING, null, "tools.cancel-job");
    return new ToolSession.Notice(
        ToolLayer.externalJobRunning(externalJobName.get()),
        null,
        "tools.cancel-job",
        externalSurvey.getAsBoolean() ? CANCEL_SURVEY : CANCEL_SOLVE);
  }

  private void registerRecoveryActions() {
    registerRecovery("tools.retry-drawing", "Retry drawing tool", this::retryDrawing);
    registerRecovery("tools.retry-list", "Retry loading drawing tools", catalog::retry);
    registerRecovery(
        "tools.open-design-file",
        "Open design file",
        () -> {
          var path = fileToOpen();
          if (path == null) return;
          // No file is openable without this hook.
          Objects.requireNonNull(openDesignFile).accept(path);
          session.designFileOpened();
        });
    registerRecovery("tools.notice-details", "Tool details", this::showNoticeDetails);
    registerRecovery(
        "tools.dismiss-notice",
        "Dismiss",
        () -> {
          if (session.hasRedrawHeightOffer()) session.cancel();
          else session.dismissError();
          focusCanvas();
        });
  }

  private void retryDrawing() {
    if (unavailableReason("tools.retry-drawing") != null) return;
    nextDrawingRequest();
    showDrawingView();
    if (unboundChoice == null) session.retry();
    else worker.startWith(unboundChoice, session::retry);
    focusCanvas();
  }

  private void registerRecovery(String id, String label, Runnable run) {
    actions.register(
        SiteActions.SiteAction.of(id, label, run).availableWhen(() -> unavailableReason(id)));
  }

  private ToolSession.@Nullable Notice externalNotice() {
    if (externalJobRunning() || session.unavailableReason("cancel-job") == null)
      return runningJobNotice();
    if (session.tool() != null || session.hostDraft() != null || session.hasRedrawHeightOffer())
      return null;
    return catalog.problem();
  }

  private ToolSession.@Nullable Notice currentNotice() {
    var notice = session.notice();
    return notice == null ? externalNotice() : notice;
  }

  private void showNoticeDetails() {
    var notice = currentNotice();
    if (notice == null || notice.details() == null) return;
    var dialog =
        new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY)
            .heading(notice.text());
    var output = new JTextArea(notice.details(), 6, 1);
    output.setEditable(false);
    output.setFont(StudioTheme.font("code"));
    output.setCaretPosition(0);
    output.getAccessibleContext().setAccessibleName("Tool details");
    var copy = Buttons.secondary("Copy");
    copy.putClientProperty("studio.actionId", "edit.copy");
    copy.addActionListener(event -> {
      output.selectAll();
      output.copy();
    });
    dialog.body(new JScrollPane(output)).secondary(copy);
    presenter.show(dialog, "Tool details", true);
  }

  public void openDesignFile(Consumer<Path> open) {
    openDesignFile = open;
  }

  public void openDesignFileForDrawing(BiConsumer<Path, Runnable> open) {
    openDesignFileForDrawing = open;
  }

  public void useAssembly(Path assembly) {
    this.assembly = assembly;
    drawn.useAssembly(assembly.toString());
  }

  private boolean acceptsElements(Path path) {
    return DesignFiles.acceptsElements(path, assembly);
  }

  public void designFiles(Supplier<List<Path>> files) {
    designFiles = files;
  }

  private @Nullable Path fileToOpen() {
    var form = scratchForm == null ? null : scratchForm.fileToOpen();
    return openable(form != null ? form : session.fileToOpen());
  }

  private @Nullable Path openable(@Nullable String name) {
    if (name == null || openDesignFile == null || text.apply(name) != null) return null;
    return designFiles.get().stream()
        .filter(
            path -> name.equals(path.toString().replace(path.getFileSystem().getSeparator(), "/")))
        .findFirst()
        .orElse(null);
  }

  private void catalogChanged() {
    refreshDiscovered();
    if (closed) return;
    if (catalog.current() != null) clearPendingStatus();
    if (scratchForm != null) scratchForm.refresh();
    resumeKeptStart();
    layer.drawingInputChanged();
    changed.run();
  }

  // A refusal posted while discovery waited stays in the status bar after the tools load. Each
  // text is cleared only while the bar still shows it, so a later message from elsewhere stays.
  private void clearPendingStatus() {
    DrawingToolCatalog.PENDING_REASONS.forEach(context::clearStatus);
  }

  private void refreshDiscovered() {
    discovered.refresh();
  }

  private boolean declaredByModule(ToolClient.ToolInfo tool) {
    return moduleTools.stream().anyMatch(registration -> registration.matches(tool));
  }

  private void startDiscovered(ToolClient.ToolInfo tool) {
    var result = catalog.current();
    var read = waitingForRead.get();
    if (read != null && result != null && result.tools().contains(tool)) {
      var chosen = requestTool(result.choose(tool), null, "", Map.of());
      keepWhileReading(chosen, read, () -> startDiscovered(tool));
      return;
    }
    var reason = startReason(tool);
    // A start kept for a file reaches here without the action having been asked again.
    if (reason != null) context.status(reason);
    else if (result != null && result.tools().contains(tool))
      start(requestTool(result.choose(tool), null));
  }

  static String humanTitle(String name) {
    String words = name.replace('_', ' ').replace('-', ' ');
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  public @Nullable ExtensionCommand command(String id) {
    for (var tool : moduleTools) if (tool.declaration.actionId().equals(id)) return tool.command;
    return null;
  }

  private @Nullable String startReason(ToolClient.ToolInfo tool) {
    if (externalJobs.getAsBoolean()) return externalJobReason();
    var result = catalog.current();
    if (result == null) return catalog.unavailableReason();
    if (!result.tools().contains(tool) || declaredByModule(tool))
      return "This drawing action is no longer available.";
    var reason = session.unavailableReason("begin");
    if (reason == null) reason = selection.reason(tool.kinds());
    return reason != null ? reason : mismatchFileReason(tool, this::designFileForScratch);
  }

  private @Nullable String activationReason(
      ToolClient.ToolInfo tool, Supplier<String> scratchFile) {
    if (externalJobs.getAsBoolean()) return externalJobReason();
    var reason = session.unavailableReason("switch");
    if (reason != null) return reason;
    if (selection.compatible(tool)) {
      reason = selection.reason(tool.kinds());
      return reason != null ? reason : mismatchFileReason(tool, scratchFile);
    }
    String selected = selection.name();
    if (selected != null && !selection.isCurrent()) {
      var bound = lsp.elements().stream().filter(e -> e.name().equals(selected)).findFirst();
      if (bound.isEmpty() || tool.kinds().contains(bound.get().kind()))
        return "Wait for the selected element to finish loading.";
    }
    if (tool.kinds().size() != 1) return ToolBlocker.SELECT_COMPATIBLE.text();
    return scratchFile.get().isBlank() ? ToolBlocker.NO_DESIGN_FILE.text() : null;
  }

  private @Nullable String mismatchFileReason(
      ToolClient.ToolInfo tool, Supplier<String> scratchFile) {
    return selection.shapeMismatch(tool) && scratchFile.get().isBlank()
        ? ToolBlocker.NO_DESIGN_FILE.text()
        : null;
  }

  public void workspaceSelection(ElementSelection workspace) {
    selection.follow(workspace);
    // Only a pick is the builder choosing. Opening the design file moves the caret's selection.
    unfollowPicks.run();
    unfollowPicks = workspace.onPick(pick -> dropKeptStartUnlessFor(pick.element()));
  }

  private void dropKeptStartUnlessFor(String element) {
    if (keptStart == null) return;
    var chosenFor = keptStart.start().before().elements();
    if (chosenFor.isEmpty() || !chosenFor.getFirst().id().equals(element)) dropKeptStart();
  }

  /// Another drawing choice gives up the kept one, whether or not it could run.
  private void choiceRefused(String id) {
    if (keptStart == null || !choosesDrawing(id) || id.equals(actionId(keptStart.start()))) return;
    dropKeptStart();
  }

  private boolean choosesDrawing(String id) {
    return id.equals("tools.scratch") || id.startsWith("tools.start.") || command(id) != null;
  }

  private static String actionId(ToolStart start) {
    return start.owner() == null
        ? DiscoveredToolActions.declaredId(start.choice().tool())
        : start.owner().declaration.actionId();
  }

  public void onSelectElement(BiConsumer<Workspace.Element, WorkspaceEdit.Position> select) {
    drawn.onSelectElement(select);
  }

  /// Runs the callback a finished drawing uses to select its element, for tests with no drawing
  /// tools.
  void selectDrawnElement(String element, String file) {
    drawn
        .selectElement()
        .accept(
            new Workspace.Element(element, Optional.of(file)), new WorkspaceEdit.Position(0, 0));
  }

  private void finished(List<Point> points, boolean edited) {
    var owner = moduleToolOwner;
    var selectionBefore = drawn.before();
    var after = selectionBefore;
    var design = Optional.<Viewport.DesignText>empty();
    String file = drawn.file();
    if (edited && file != null) {
      String buffer = text.apply(file);
      var placement = session.placement();
      // A world pick can create an element without a placement. Legacy tools keep the selection.
      after =
          placement == null && !drawn.isWorldScratch()
              ? selection.snapshot()
              : drawn.after(points, buffer, placement);
      // The buffer cannot be read while the editor is busy, and a module takes no missing text.
      if (buffer != null) design = Optional.of(new Viewport.DesignText(file, buffer));
    }
    if (owner == null) return;
    var event =
        new Viewport.Finished(
            points.stream().map(p -> new Workspace.Point(p.x(), p.y(), p.z())).toList(),
            Objects.requireNonNull(selectionBefore),
            Objects.requireNonNull(after),
            design);
    finishing = true;
    try {
      List.copyOf(owner.listeners).forEach(listener -> listener.accept(event));
    } finally {
      finishing = false;
    }
  }

  private long nextDrawingRequest() {
    dropKeptStart();
    long request = ++drawingRequest;
    var form = scratchForm;
    scratchForm = null;
    if (form != null) form.retire();
    return request;
  }

  private ToolStart requestTool(DrawingToolCatalog.Choice choice, @Nullable RegisteredTool owner) {
    return requestTool(choice, owner, scratchFileFor(choice.tool()), Map.of());
  }

  /// The design file for a new element, or empty when the tool edits the selected one.
  private String scratchFileFor(ToolClient.ToolInfo tool) {
    return !selection.compatible(tool) || selection.shapeMismatch(tool)
        ? designFileForScratch()
        : "";
  }

  private ToolStart requestTool(
      DrawingToolCatalog.Choice choice,
      @Nullable RegisteredTool owner,
      String file,
      Map<String, List<String>> picks) {
    // Cancellation and opening a tab can move the caret before the worker starts.
    var selected = selection.current();
    var before = selection.snapshot();
    return new ToolStart(nextDrawingRequest(), choice, owner, selected, before, file, picks);
  }

  private boolean ownsRequest(ToolStart requested) {
    return !closed
        && requested.request() == drawingRequest
        && (requested.owner() == null || !requested.owner().removed);
  }

  private void start(ToolStart requested) {
    if (!ownsRequest(requested)) return;
    var tool = requested.choice().tool();
    if (!selection.compatible(tool)) {
      startNew(requested, new NewDrawing(tool.kinds().getFirst(), null, ""));
      return;
    }
    var shape = selection.shape(tool);
    if (shape.isPresent() && !shape.get().accepts(tool)) {
      var bound = Objects.requireNonNull(selection.current()).members();
      startNew(
          requested,
          new NewDrawing(
              bound.element().kind(),
              bound.retained().snapshot(),
              mismatchGuidance(requested, bound.element().kind(), shape.get())));
    } else {
      startBound(requested, shape.isPresent());
    }
  }

  private String mismatchGuidance(ToolStart requested, String selectedKind, DrawingShape shape) {
    var tool = requested.choice().tool();
    String title = toolTitle(tool).toLowerCase(Locale.ROOT);
    var result = catalog.current();
    var alternatives =
        (result == null ? List.<ToolClient.ToolInfo>of() : result.tools())
            .stream()
                .filter(candidate -> candidate.component().equals(tool.component()))
                .filter(candidate ->
                    candidate.kinds().contains(selectedKind) && shape.accepts(candidate))
                .filter(candidate ->
                    moduleTools.stream()
                        .noneMatch(
                            entry -> entry.matches(candidate) && !entry.declaration.editsDesign()))
                .map(this::toolTitle)
                .distinct()
                .toList();
    String drawing =
        editsDesign(requested.owner())
            ? "Drawing a new " + title + "."
            : "Drawing " + title + " separately.";
    return alternatives.isEmpty()
        ? drawing
        : drawing
            + " Use "
            + String.join(" or ", alternatives)
            + " to redraw the selected "
            + shape.word().replace('_', ' ')
            + ".";
  }

  private void startNew(ToolStart requested, NewDrawing draft) {
    String file = requested.scratchFile();
    if (file.isBlank()) {
      context.status(ToolBlocker.NO_DESIGN_FILE.text());
      return;
    }
    rememberFocus();
    String source = text.apply(file);
    if (source != null) {
      startScratch(requested, draft, drawn.uniqueName(draft.kind(), source));
      return;
    }
    var path = Path.of(file);
    if (openDesignFileForDrawing == null || !designFiles.get().contains(path)) {
      session.drawingError(unreadable(file));
      return;
    }
    // Kept from before the read, so that whatever drops a kept start drops this one meanwhile.
    var opening = new KeptStart(requested, () -> false, () -> {}, "");
    keptStart = opening;
    Runnable draw = () -> startOpenedDrawing(requested, draft);
    // Opening a tab can complete before the check that registers its editor buffer.
    openDesignFileForDrawing.accept(
        path,
        () -> {
          if (keptStart == opening) keepUntilAnswered(requested, () -> true, draw);
        });
    // The open answers only when it succeeds, so a read still under way is followed.
    var read = waitingForRead.get();
    if (keptStart == opening && read != null) keepWhileReading(requested, read, draw);
  }

  /// The editor gives no text while it reads a file, so the choice waits with the builder. It is
  /// dropped if they leave for another file, or the file cannot be read.
  private void keepWhileReading(ToolStart requested, EditorReading read, Runnable resume) {
    var loading = read.loading();
    String waiting = loading == null ? "" : "Loading " + engineName(loading) + "…";
    if (loading != null) context.status(waiting);
    keepUntilAnswered(
        requested,
        () -> read.arrival() != EditorReading.Arrival.READING,
        () -> {
          var arrival = read.arrival();
          if (arrival == EditorReading.Arrival.ARRIVED) resume.run();
          else if (arrival == EditorReading.Arrival.FAILED)
            context.status(unreadable(engineName(Objects.requireNonNull(read.file()))));
        },
        waiting);
  }

  private static String engineName(Path path) {
    return path.toString().replace(path.getFileSystem().getSeparator(), "/");
  }

  public void waitingForRead(Supplier<@Nullable EditorReading> reading) {
    waitingForRead = reading;
  }

  public void editorChanged() {
    // Queued, since the editor reports from inside its own update.
    if (keptStart != null) SwingUtilities.invokeLater(this::resumeKeptStart);
  }

  /// Keeps the chosen tool and what it was chosen for until discovery can verify that exact choice.
  /// Another choice, a pick of another element and Escape drop it.
  private void keepUntilAnswered(
      ToolStart requested, BooleanSupplier elementRead, Runnable resume) {
    keepUntilAnswered(requested, elementRead, resume, "");
  }

  private void keepUntilAnswered(
      ToolStart requested, BooleanSupplier ready, Runnable resume, String waiting) {
    if (catalog.waitingFor(requested.choice())) {
      context.status(Objects.requireNonNullElse(catalog.refusal(requested.choice()), ""));
    }
    keptStart = new KeptStart(requested, ready, resume, waiting);
    resumeKeptStart();
  }

  private void dropKeptStart() {
    var dropped = keptStart;
    keptStart = null;
    if (dropped != null && !dropped.waiting().isEmpty()) context.clearStatus(dropped.waiting());
  }

  private void resumeKeptStart() {
    var pending = keptStart;
    if (pending == null) return;
    var requested = pending.start();
    if (ownsRequest(requested)
        && (catalog.waitingFor(requested.choice()) || !pending.ready().getAsBoolean())) return;
    dropKeptStart();
    if (ownsRequest(requested)) pending.resume().run();
  }

  private void startOpenedDrawing(ToolStart requested, NewDrawing draft) {
    String busy = session.unavailableReason("scratch");
    if (busy != null) {
      context.status(busy);
      return;
    }
    if (!canStart(requested)) return;
    String file = requested.scratchFile();
    String source = text.apply(file);
    if (source == null) {
      context.status(unreadable(file));
      return;
    }
    if (draft.snapshot() != null && !keptSelection(requested)) return;
    startScratch(requested, draft, drawn.uniqueName(draft.kind(), source));
  }

  /// Why `file` gave no text. The editor gives none while it is busy, for an open file too.
  private String unreadable(String file) {
    return lsp.fileVersions().containsKey(file)
        ? "Studio couldn’t read " + file + " just now. Choose a drawing tool again."
        : "Open " + file + " before drawing.";
  }

  // The module admitted the action before opening the file. The tab can trigger its own read of
  // the editor while the already chosen worker tool is still eligible to start.
  private boolean canStart(ToolStart requested) {
    if (!ownsRequest(requested)) return false;
    String reason =
        externalJobs.getAsBoolean() ? externalJobReason() : catalog.refusal(requested.choice());
    if (reason == null) return true;
    context.status(reason);
    return false;
  }

  private void startBound(ToolStart requested, boolean shaped) {
    var tool = requested.choice().tool();
    var target = selection.target();
    rememberFocus();
    var members = Objects.requireNonNull(selection.current()).members();
    String name = members.element().name();
    prepareDrawing(
        requested,
        resultLabel(requested.owner(), "Update " + name),
        shaped && editsDesign(requested.owner()) ? "Redrawing " + name + "." : "");
    if (!canStart(requested)) return;
    if (!keptSelection(requested)) return;
    drawn.bind(members, target.path());
    startWorker(requested, () -> session.begin(tool, target, () -> initialPicks(requested)));
  }

  private void startScratch(ToolStart requested, NewDrawing draft, String name) {
    var tool = requested.choice().tool();
    prepareDrawing(requested, resultLabel(requested.owner(), "Add " + name), draft.guidance());
    if (!canStart(requested)) return;
    if (draft.snapshot() != null && !keptSelection(requested)) return;
    String file = requested.scratchFile();
    drawn.scratch(draft.kind(), file, name);
    String snapshot = scratchSnapshot(draft);
    startWorker(
        requested,
        () ->
            session.scratch(
                tool, file, draft.kind(), name, snapshot, () -> initialPicks(requested)));
  }

  private void initialPicks(ToolStart requested) {
    if (ownsRequest(requested)) gestures.initialPicks(requested.picks().entrySet().iterator());
  }

  private @Nullable String scratchSnapshot(NewDrawing draft) {
    if (draft.snapshot() != null) return draft.snapshot();
    var result = catalog.current();
    return result == null ? null : result.snapshot().orElse(null);
  }

  private void startWorker(ToolStart requested, Runnable begin) {
    String busy = session.unavailableReason("begin");
    if (busy != null) {
      context.status(busy);
      return;
    }
    moduleToolOwner = requested.owner();
    unboundChoice = requested.choice();
    worker.startWith(unboundChoice, begin);
    clearPendingStatus();
    showWorkerDrawing(requested.choice().tool());
  }

  private void prepareDrawing(ToolStart requested, @Nullable String label, String guidance) {
    focusCanvas();
    drawn.prepare(requested.before());
    layer.title(toolTitle(requested.choice().tool()));
    layer.resultLabel(label);
    layer.drawingGuidance(guidance);
  }

  void showWorkerDrawing(ToolClient.ToolInfo tool) {
    if (tool.gesture().isEmpty() || view.mode() != ViewMode.PLAN) context.run("scene.mode-3d");
    // The canvas follows the mode, which a preview still waiting for its size has not changed yet.
    afterPreviewChanges.accept(this::focusCanvas);
  }

  private String toolTitle(ToolClient.ToolInfo tool) {
    for (var entry : moduleTools) {
      if (entry.matches(tool)) return entry.declaration.title();
    }
    return humanTitle(tool.name());
  }

  private static @Nullable String resultLabel(@Nullable RegisteredTool owner, String fallback) {
    return owner == null ? fallback : owner.declaration.resultLabel();
  }

  private void focusCanvas() {
    focus.canvas();
  }

  private void rememberFocus() {
    focus.remember();
  }

  /// Tests with no window stand in for the focus request a window would deliver.
  void focusRequest(Consumer<Component> request) {
    focus.focusRequest(request);
  }

  @Nullable String unavailableReason(String id) {
    if (id.equals("tools.notice-details")) {
      var notice = currentNotice();
      return notice != null && notice.details() != null ? null : "No tool details to show.";
    }
    if (id.equals("tools.dismiss-notice"))
      return session.canDismissError() || session.hasRedrawHeightOffer()
          ? null
          : "No notice to dismiss.";
    if (id.equals("go.element")) return context.unavailableReason(id);
    if (externalJobs.getAsBoolean() && !id.equals("tools.cancel-job")) return externalJobReason();
    return switch (id) {
      case "tools.retry-drawing" ->
          !session.canRetry()
              ? "No drawing to retry."
              : unboundChoice == null ? null : catalog.refusal(unboundChoice);
      case "tools.retry-list" ->
          catalog.problem() == null ? "No drawing tool list to retry." : null;
      case "tools.open-design-file" -> fileToOpen() == null ? "No design file to open." : null;
      case "tools.draw", "tools.draw-add", "tools.draw-height" -> drawingUnavailableReason(id);
      case "tools.draw-remove" ->
          gestures.picking()
              ? gestures.pickBackReason()
              : gestures.pointing() ? null : session.backReason();
      case "tools.pick",
          "tools.pick-selected",
          "tools.pick-remove",
          "tools.range",
          "tools.stations",
          "tools.station-next",
          "tools.station-previous",
          "tools.station-set",
          "tools.insert",
          "tools.remove",
          "tools.coordinates",
          "tools.box" ->
          gestures.unavailableReason(id);
      case "tools.scratch" -> scratchUnavailableReason();
      case "tools.commit" -> finishRefusal();
      case "tools.raise-box-top",
          "tools.lower-box-top",
          "tools.raise-box-bottom",
          "tools.lower-box-bottom" ->
          session.adjustableHeight() ? null : "Use Change height to open the height controls.";
      case "tools.cancel" ->
          gestures.picking()
              ? session.unavailableReason("pick")
              : session.unavailableReason("cancel");
      case "tools.cancel-job" -> cancelJobReason();
      default -> "Choose a tool or solver.";
    };
  }

  private @Nullable String scratchUnavailableReason() {
    String reason = catalog.unavailableReason();
    return reason != null ? reason : session.unavailableReason("scratch");
  }

  private @Nullable String drawingUnavailableReason(String id) {
    var placement = session.placement();
    if (placement == null) return "This tool doesn’t accept drawn points.";
    if (gestures.picking()) return "Finish picking elements first.";
    if (layer.stations().running()) return "Finish choosing the stations first.";
    if (!id.equals("tools.draw")
        && (!drawingEditor.isOpen() || !drawingEditor.submitId().equals(id)))
      return "Open the coordinate field for this step first.";
    if (!session.adjustableHeight()
        && !session.footprintLevelStep()
        && !session.previewsSequence()
        && session.drawing().size() >= placement.max()) return "Use Back to change a point.";
    return session.unavailableReason("place");
  }

  private @Nullable String finishRefusal() {
    var draft = session.hostDraft();
    if (draft != null
        && draft.placement() instanceof ToolClient.Sequence
        && draft.footprint() != null) {
      String reason = shapeEditReason();
      if (reason != null) return reason;
    }
    String measurement = layer.measurementFinishRefusal();
    if (measurement != null) return measurement;
    String coordinates = drawingEditor.finishRefusal();
    return coordinates != null ? coordinates : session.finishRefusal();
  }

  private @Nullable String cancelJobReason() {
    if (externalJobRunning()) return null;
    // The run widget owns cancellation while a solve is waiting to start.
    if (externalJobWaits.getAsBoolean())
      return externalSurveyWaits.getAsBoolean()
          ? "The survey hasn’t started. Cancel survey stops it while it waits."
          : "The solve hasn’t started. Cancel solve stops it while it waits.";
    return session.unavailableReason("cancel-job");
  }

  void run(String id) {
    if (unavailableReason(id) != null) return;
    // A point typed and not placed would hold Finish back from behind the station steps. A pick
    // closes the field by the request it sends.
    if (id.equals("tools.stations")) drawingEditor.close();
    switch (id) {
      case "tools.draw" -> openDrawingEditor("");
      case "tools.draw-add", "tools.draw-height" -> submitDrawingInput();
      case "tools.draw-remove" -> {
        if (gestures.picking()) {
          gestures.pickBack();
        } else if (gestures.pointing()) {
          gestures.stationBack();
        } else {
          drawingEditor.close();
          session.removeCell();
        }
        focusCanvas();
      }
      case "tools.scratch" -> scratch();
      case "tools.pick",
          "tools.pick-selected",
          "tools.pick-remove",
          "tools.range",
          "tools.stations",
          "tools.station-next",
          "tools.station-previous",
          "tools.station-set",
          "tools.insert",
          "tools.coordinates",
          "tools.remove",
          "tools.box" ->
          gestures.run(id);
      case "tools.commit" -> {
        session.commit();
        if (focus.open()) focusCanvas();
      }
      case "tools.raise-box-top" -> layer.nudgeBoxEdge(false, 1);
      case "tools.lower-box-top" -> layer.nudgeBoxEdge(false, -1);
      case "tools.raise-box-bottom" -> layer.nudgeBoxEdge(true, 1);
      case "tools.lower-box-bottom" -> layer.nudgeBoxEdge(true, -1);
      case "tools.cancel" -> {
        nextDrawingRequest();
        if (gestures.picking()) {
          gestures.closePick();
          focusCanvas();
        } else session.cancel();
      }
      case "tools.cancel-job" -> {
        if (externalJobRunning()) cancelExternalJobs.run();
        else session.cancelJob();
      }
      default -> throw new IllegalArgumentException(id);
    }
  }

  private void scratch() {
    var result = catalog.current();
    if (result == null || result.tools().isEmpty()) return;
    nextDrawingRequest();
    rememberFocus();
    var form =
        new ScratchDrawingForm(
            result,
            this::toolTitle,
            designFileForScratch(),
            new ScratchDrawingForm.Rules() {
              @Override
              public @Nullable String toolRefusal(DrawingToolCatalog.Choice choice) {
                return externalJobs.getAsBoolean() ? externalJobReason() : catalog.refusal(choice);
              }

              @Override
              public boolean waitingFor(DrawingToolCatalog.Choice choice) {
                return catalog.waitingFor(choice);
              }

              @Override
              public @Nullable String startRefusal(String path, String element) {
                return scratchReason(path, element);
              }

              @Override
              public boolean canOpen(String path) {
                return openable(path) != null;
              }
            },
            () -> MenuBars.dispatch(context, "tools.open-design-file"),
            (choice, path, kind, element) ->
                startScratch(
                    requestTool(choice, null, path, Map.of()),
                    new NewDrawing(kind, null, ""),
                    element));
    scratchForm = form;
    form.refresh();
    presenter.show(form.dialog(), "Create element with tool", true);
  }

  private String designFileForScratch() {
    var selected = selection.current();
    if (selected != null && selection.isCurrent()) {
      String path = selected.target().path();
      if (!selected.readOnly() && acceptsElements(Path.of(path)) && text.apply(path) != null)
        return path;
    }
    String active = activeFile.get();
    if (active != null && acceptsElements(Path.of(active)) && text.apply(active) != null)
      return active;
    return designFiles.get().stream()
        .filter(this::acceptsElements)
        .map(path -> path.toString().replace(path.getFileSystem().getSeparator(), "/"))
        .findFirst()
        .orElse("");
  }

  private @Nullable String scratchReason(String path, String element) {
    if (path.isEmpty() || element.isEmpty()) return "Enter a design file and a new element name.";
    if (!acceptsElements(Path.of(path)))
      return assembly == null
          ? "Open a design file other than site.ae before drawing."
          : "Open a design file in " + assembly + " before drawing.";
    if (!element.matches("[a-z][a-z0-9_]*"))
      return "Start the element name with a lowercase letter, then use lowercase letters, digits"
          + " and underscores.";
    if (text.apply(path) == null) return path + " must be open before drawing.";
    return session.unavailableReason("scratch");
  }

  public void activeFile(Supplier<@Nullable String> file) {
    activeFile = file;
  }

  void presentDialogs(Presenter presenter) {
    this.presenter = presenter;
  }

  public void close() {
    if (closed) return;
    keys.close();
    focus.close();
    closed = true;
    var abandoned = keptStart;
    nextDrawingRequest();
    unfollow.run();
    unfollowPicks.run();
    catalog.close();
    if (abandoned != null) {
      context.status(Objects.requireNonNullElse(catalog.unavailableReason(), ""));
    }
    gestures.close();
    while (!moduleTools.isEmpty()) moduleTools.getLast().close();
    discovered.close();
    for (String id : RECOVERY_ACTIONS) actions.remove(id);
    session.close();
  }
}
