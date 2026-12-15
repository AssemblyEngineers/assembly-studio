package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowFocusListener;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.DrawingShape;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.ToolLayer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;

/// One worker session for toolbar commands, palette commands and the drawing in the view.
final class ToolPanel {
  private static final ToolSession.Notice RUNNING_JOB =
      new ToolSession.Notice("An extension job is running.", null, "tools.cancel-job");
  private static final List<String> RECOVERY_ACTIONS =
      List.of(
          "tools.retry-drawing",
          "tools.retry-list",
          "tools.open-design-file",
          "tools.notice-details",
          "tools.dismiss-notice");

  private enum CatalogState {
    WAITING,
    LOADING,
    READY,
    FAILED
  }

  private record CatalogInput(
      long connection, Map<String, Integer> versions, Optional<String> snapshot) {}

  private final Timer catalogRetry;
  private final LanguageServer lsp;
  private final ServeChannel channel;
  private final SiteActions actions;
  private final ActionContext context;
  private final View3dPane view;
  private final ToolSession session;
  private final ToolLayer layer;
  private final List<String> declared = new ArrayList<>();
  private final Runnable unsubscribe;
  private ElementInspector.MemberSelection selection;
  private List<ToolClient.ToolInfo> tools = List.of();
  private CatalogInput catalogInput;
  private CatalogState catalogState = CatalogState.WAITING;
  private long observedConnection = Long.MIN_VALUE;
  private long catalogRequest;
  private String catalogNote = "Start the engine to load authoring tools.";
  private ToolSession.Notice catalogProblem;
  private boolean closed;
  private Runnable changed = () -> {};
  private BooleanSupplier externalJobs = () -> false;
  private BooleanSupplier externalJobWaits = () -> false;
  private KeyboardFocusManager escapeFocus;
  private KeyEventDispatcher escapeDrawing;
  private Runnable cancelExternalJobs = () -> {};
  private PointEntry pointEntry;
  private final ToolDrawingEditor drawingEditor;
  private boolean finishing;
  private Workspace.Selected before;
  private Supplier<String> selectedName =
      () -> selection == null ? null : selection.members().element().name();
  private String element, drawingFile, kind;
  private WorkspaceClient.Members drawingMembers;
  private FinishedBox finishedBox;
  private BiConsumer<Workspace.Element, WorkspaceEdit.Position> selectElement =
      (ignored, point) -> {};
  private ToolPickEditor pickEditor;
  private JDialog rangeDialog;
  private ToolRangeEditor rangeEditor;
  private final List<RegisteredTool> moduleTools = new ArrayList<>();
  private RegisteredTool moduleToolOwner;
  private final Function<String, String> text;
  private Supplier<String> activeFile = () -> null;

  /// Keep the starting control so focus can be handed back after the drawing closes.
  private Component focusBeforeDrawing;

  private boolean drawingOpen;
  private boolean focusReturnPending;
  private Window activationWindow;
  private final WindowFocusListener drawingActivation =
      new WindowAdapter() {
        @Override
        public void windowGainedFocus(WindowEvent event) {
          clearDrawingActivation();
          SwingUtilities.invokeLater(() -> {
            var window = SwingUtilities.getWindowAncestor(view);
            if (!closed && drawingOpen && window != null && window.isFocused()) focusCanvas();
          });
        }
      };
  private Supplier<List<Path>> designFiles = List::of;
  private Consumer<Path> openDesignFile;
  private BiConsumer<Path, Runnable> openDesignFileForDrawing;
  private String scratchFileToOpen;
  private long drawingRequest;
  private Presenter presenter;

  /// How the panel opens its dialogs. Headless tests drive the same dialogs without a window.
  @FunctionalInterface
  interface Presenter {
    void show(DialogScaffold dialog, String title, boolean modal);
  }

  private record PointEntry(
      DialogScaffold dialog,
      JTextField coordinates,
      JComboBox<String> handle,
      Prose refusal,
      boolean insert) {}

  private record FinishedBox(
      String file, String buffer, WorkspaceClient.Members before, MemberValue.BoxValue drawn) {}

  private record NewDrawing(String path, String kind, String snapshot, String guidance) {}

  ToolPanel(
      LanguageServer lsp,
      ServeChannel channel,
      SiteActions actions,
      ActionContext context,
      View3dPane view,
      Function<String, String> text,
      BiConsumer<WorkspaceEdit, Consumer<String>> apply) {
    this.lsp = lsp;
    this.channel = channel;
    this.actions = actions;
    this.context = context;
    this.view = view;
    this.text = text;
    presenter = this::showDialog;
    // A retained-snapshot race or queued solve can settle without another language update.
    catalogRetry =
        new Timer(
            150,
            event -> {
              ((Timer) event.getSource()).stop();
              refresh();
            });
    catalogRetry.setRepeats(false);
    session = createSession(apply);
    layer = new ToolLayer(view, session);
    layer.changeHeightAction(() -> MenuBars.dispatch(context, "inspector.changeHeight"));
    drawingEditor =
        new ToolDrawingEditor(session, context, this::focusCanvas, layer::drawingInputChanged);
    layer.coordinateField(drawingEditor.component());
    layer.drawingCommands(this::unavailableReason, id -> MenuBars.dispatch(context, id));
    registerRecoveryActions();
    layer.notices(this::externalNotice);
    session.onFinished(this::finished);
    session.onChange(this::sessionChanged);
    bindDrawingKeys();
    unsubscribe = lsp.onChange(() -> SwingUtilities.invokeLater(this::refresh));
    refresh();
  }

  private void showDialog(DialogScaffold dialog, String title, boolean modal) {
    if (modal) dialog.showModal(view, title);
    else dialog.show(view, title);
  }

  /// Binds the worker to current editor text and the workspace's edit handler.
  private ToolSession createSession(BiConsumer<WorkspaceEdit, Consumer<String>> apply) {
    return new ToolSession(
        channel,
        new ToolSession.Host() {
          @Override
          public String text(String path) {
            return text.apply(path);
          }

          @Override
          public boolean editsDesign() {
            return workerEditsDesign();
          }

          @Override
          public Target currentTarget(Target original) {
            return currentDrawingTarget(original);
          }

          @Override
          public void apply(WorkspaceEdit edit, Consumer<String> done) {
            apply.accept(edit, done);
          }
        });
  }

  private boolean workerEditsDesign() {
    return moduleToolOwner == null || moduleToolOwner.declaration.editsDesign();
  }

  private Target currentDrawingTarget(Target original) {
    if (element == null) return Target.of(original.path(), original.start());
    var key = lsp.retainedTarget(element).orElse(null);
    if (key != null) {
      // A draft keeps its original element and file. Coordinates belong to the new binding.
      return key.path().equals(original.path())
          ? Target.of(key.path(), new WorkspaceEdit.Position(key.line(), key.character()))
              .at(key.snapshot())
          : null;
    }
    if (lsp.checkingDesign() || lsp.elementsSnapshot().isPresent()) return null;
    // Demo and recorded sessions may have source text without a language-server binding.
    return Target.of(original.path(), elementStart(original));
  }

  /// Publishes drawing state before updating the editors tied to the worker session.
  private void sessionChanged() {
    view.clearObsoleteEditRetry();
    updateDrawingLifetime();
    changed.run();
    updateGestureEditors();
  }

  private void updateDrawingLifetime() {
    boolean open = session.tool() != null || session.hostDraft() != null;
    if (drawingOpen && !open) {
      moveFocusOffDrawingOrigin();
      focusReturnPending = true;
      clearDrawingActivation();
    }
    drawingOpen = open;
    if (focusReturnPending && !open) returnFocus();
    if (session.tool() == null && !session.canRetry()) moduleToolOwner = null;
    if (session.placement() == null || session.busy() || !drawingEditor.matchesStep()) {
      drawingEditor.close();
    }
  }

  private void updateGestureEditors() {
    if (session.session() == null && pointEntry != null) pointEntry.dialog().dismiss();
    if (session.session() == null) closeGestureEditors();
    if (pickEditor != null && session.session() != null) {
      pickEditor.states(session.picks());
      updatePick();
    }
    if (rangeEditor != null && session.session() != null) {
      rangeEditor.states(session.ranges());
      var notice = session.notice();
      rangeEditor.message(session.message(), notice != null && notice.details() != null);
    }
  }

  private void bindDrawingKeys() {
    var drawingKeys =
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent event) {
            drawingKeyPressed(event);
          }

          @Override
          public void keyTyped(KeyEvent event) {
            drawingKeyTyped(event);
          }
        };
    view.addKeyListener(drawingKeys);
    view.sliceView().addKeyListener(drawingKeys);
    bindDrawingEscape(view);
    bindDrawingEscape(view.sliceView());
    bindDrawingReturn(view);
    bindDrawingReturn(view.sliceView());
  }

  /// Pick and placement editors own their keys before the general drawing commands see them.
  private void drawingKeyPressed(KeyEvent event) {
    if (hasCommandModifier(event) || dispatchPickKey(event) || dispatchPlacementKey(event)) return;

    int key = event.getKeyCode();
    String id = drawingAction(key, event.isShiftDown());
    if (id != null) {
      event.consume();
      MenuBars.dispatch(context, id);
    } else if (key == KeyEvent.VK_ESCAPE
        && !event.isShiftDown()
        && session.placement() == null
        && session.canDismissError()) {
      event.consume();
      MenuBars.dispatch(context, "tools.dismiss-notice");
    }
  }

  private boolean dispatchPickKey(KeyEvent event) {
    if (pickEditor == null || event.isShiftDown()) return false;
    String action =
        switch (event.getKeyCode()) {
          case KeyEvent.VK_ENTER -> "tools.pick";
          case KeyEvent.VK_BACK_SPACE -> "tools.draw-remove";
          case KeyEvent.VK_ESCAPE -> "tools.cancel";
          default -> null;
        };
    if (action == null) return false;
    event.consume();
    MenuBars.dispatch(context, action);
    return true;
  }

  private boolean dispatchPlacementKey(KeyEvent event) {
    int key = event.getKeyCode();
    if (key == KeyEvent.VK_TAB
        && drawingEditor.editingHeight()
        && unavailableReason("tools.draw") == null) {
      event.consume();
      if (event.isShiftDown()) event.getComponent().transferFocusBackward();
      else MenuBars.dispatch(context, "tools.draw");
      return true;
    }
    if ((key != KeyEvent.VK_ENTER && key != KeyEvent.VK_ESCAPE)
        || event.isShiftDown()
        || session.placement() == null) return false;
    event.consume();
    if (key == KeyEvent.VK_ENTER) {
      confirmDrawing();
    } else if (!layer.escapeMeasurement()) {
      MenuBars.dispatch(context, "tools.cancel");
    }
    return true;
  }

  private void drawingKeyTyped(KeyEvent event) {
    char character = event.getKeyChar();
    if (!hasCommandModifier(event) && layer.typeMeasurement(character)) {
      event.consume();
      return;
    }
    if (unavailableReason("tools.draw") != null
        || hasCommandModifier(event)
        || (character != '-' && (character < '0' || character > '9'))) return;
    event.consume();
    openDrawingEditor(String.valueOf(character));
  }

  private void openDrawingEditor(String initial) {
    drawingEditor.open(initial);
    focusRequest.accept(drawingEditor);
  }

  private void submitDrawingInput() {
    drawingEditor.addPoint();
    if (drawingEditor.isOpen()) focusRequest.accept(drawingEditor);
    else focusCanvas();
  }

  private static boolean hasCommandModifier(KeyEvent event) {
    return event.isAltDown() || event.isControlDown() || event.isMetaDown();
  }

  /// An in-progress measurement consumes Return before the drawing can finish.
  private void confirmDrawing() {
    if (measurementTyping()) layer.acceptMeasurement();
    else layer.finishDrawing();
  }

  boolean measurementTyping() {
    return layer.measurementTyping();
  }

  String measurementDisplayValue() {
    return layer.measurementDisplayValue();
  }

  private void bindDrawingEscape(JComponent canvas) {
    var stroke = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
    var keys = canvas.getInputMap(JComponent.WHEN_FOCUSED);
    var previousKey = keys.get(stroke);
    var previous = previousKey == null ? null : canvas.getActionMap().get(previousKey);
    keys.put(stroke, "tools.drawingEscape");
    canvas
        .getActionMap()
        .put(
            "tools.drawingEscape",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (session.placement() != null && layer.escapeMeasurement()) return;
                if (session.placement() != null && unavailableReason("tools.cancel") == null)
                  MenuBars.dispatch(context, "tools.cancel");
                else if (previous != null && previous.isEnabled()) previous.actionPerformed(event);
              }
            });
  }

  private void bindDrawingReturn(JComponent canvas) {
    var stroke = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
    var keys = canvas.getInputMap(JComponent.WHEN_FOCUSED);
    var previousKey = keys.get(stroke);
    var previous = previousKey == null ? null : canvas.getActionMap().get(previousKey);
    keys.put(stroke, "tools.drawingReturn");
    canvas
        .getActionMap()
        .put(
            "tools.drawingReturn",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (session.placement() != null) {
                  confirmDrawing();
                } else if (previous != null && previous.isEnabled())
                  previous.actionPerformed(event);
              }
            });
  }

  void watchDrawingEscape(JComponent workspace) {
    escapeFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    escapeDrawing = event -> dispatchWorkspaceDrawingKey(event, workspace);
    escapeFocus.addKeyEventDispatcher(escapeDrawing);
  }

  /// Workspace shortcuts stay with the focused window and leave open menus in control.
  private boolean dispatchWorkspaceDrawingKey(KeyEvent event, JComponent workspace) {
    if (event.getID() != KeyEvent.KEY_PRESSED
        || event.getModifiersEx() != 0
        || session.placement() == null
        || !inWorkspaceWindow(event.getComponent(), workspace)
        || MenuSelectionManager.defaultManager().getSelectedPath().length != 0) return false;

    return switch (event.getKeyCode()) {
      case KeyEvent.VK_ENTER -> finishDrawingFrom(event.getComponent());
      case KeyEvent.VK_ESCAPE -> escapeDrawingFrom(event);
      default -> false;
    };
  }

  /// Submit controls handle Return before it can finish the drawing.
  private boolean finishDrawingFrom(Component source) {
    if (source instanceof JTextComponent
        || SwingUtilities.isDescendingFrom(source, drawingEditor.component())
        || !(source == view || SwingUtilities.isDescendingFrom(source, view))
        || (source instanceof AbstractButton
            && SwingUtilities.getAncestorOfClass(DrawingPrompt.class, source) == null)) {
      return false;
    }
    confirmDrawing();
    return true;
  }

  private boolean escapeDrawingFrom(KeyEvent event) {
    if (layer.escapeMeasurement()) return true;
    if (unavailableReason("tools.cancel") != null) return false;
    // An editor can revert its own input without abandoning the drawing.
    if (event.getComponent() instanceof JComponent control
        && (control instanceof JTextComponent
            || SwingUtilities.isDescendingFrom(control, drawingEditor.component()))) {
      var stroke = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
      var key = control.getInputMap(JComponent.WHEN_FOCUSED).get(stroke);
      return key != null
          && SwingUtilities.notifyAction(
              control.getActionMap().get(key), stroke, event, control, 0);
    }
    MenuBars.dispatch(context, "tools.cancel");
    return true;
  }

  private static boolean inWorkspaceWindow(Component source, JComponent workspace) {
    var window = SwingUtilities.getWindowAncestor(workspace);
    return window != null
        ? SwingUtilities.getWindowAncestor(source) == window
        : source == workspace || SwingUtilities.isDescendingFrom(source, workspace);
  }

  private String drawingAction(int key, boolean shift) {
    if (session.adjustableHeight()) {
      if (key == KeyEvent.VK_UP) return shift ? "tools.raise-box-bottom" : "tools.raise-box-top";
      if (key == KeyEvent.VK_DOWN) return shift ? "tools.lower-box-bottom" : "tools.lower-box-top";
    }
    if (shift) return null;
    if (session.hasRedrawHeightOffer()) {
      if (key == KeyEvent.VK_H) return "inspector.changeHeight";
      if (key == KeyEvent.VK_ESCAPE) return "tools.dismiss-notice";
    }
    if (session.placement() == null)
      return key == KeyEvent.VK_ESCAPE && session.tool() != null ? "tools.cancel" : null;
    return switch (key) {
      case KeyEvent.VK_ESCAPE -> "tools.cancel";
      case KeyEvent.VK_BACK_SPACE -> "tools.draw-remove";
      default -> null;
    };
  }

  ToolLayer layer() {
    return layer;
  }

  ToolSession session() {
    return session;
  }

  ElementInspector.MemberSelection selection() {
    return selection;
  }

  String shapeEditReason() {
    if (externalJobs.getAsBoolean()) return externalJobReason();
    if (!EngineReadiness.accepts(lsp.state())) return catalogNote;
    if (selection == null) return "Select an element first.";
    if (selection.readOnly()) return readOnlyReason("shape");
    return currentSelection() ? null : "Wait for the selected element to finish loading.";
  }

  void startDrawing(ToolSession.HostDraft draft) {
    rememberFocus();
    finishedBox = null;
    showDrawingView();
    focusCanvas();
    session.beginDrawing(draft);
    focusCanvas();
  }

  void startHeight(ToolSession.HostDraft draft, List<Point> box) {
    rememberFocus();
    finishedBox = null;
    showDrawingView();
    focusCanvas();
    session.beginHeight(draft, box);
    focusCanvas();
  }

  void changeRedrawnHeight() {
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

  String drawingActionName(String id) {
    if (id.equals("tools.pick") && pickEditor != null) return "Preview selection";
    if (id.equals("tools.range") && rangeEditor != null) return "Preview range";
    if (id.equals("tools.cancel")) {
      if (pickEditor != null) return "Clear selection";
      if (session.tool() != null && session.placement() == null) return "Cancel edit";
    }
    if (pointEntry != null) {
      if (pointEntry.insert() && id.equals("tools.insert")) return "Add point";
      if (!pointEntry.insert() && id.equals("tools.coordinates")) return "Move point";
    }
    return switch (id) {
      case "tools.commit" -> layer.finishLabel();
      case "tools.draw-height" -> drawingEditor.submitLabel(id);
      default -> null;
    };
  }

  String drawingHistoryName() {
    var draft = session.hostDraft();
    if (draft != null) return draft.title();
    if (moduleToolOwner != null) return moduleToolOwner.declaration.resultLabel();
    var tool = session.tool();
    return tool == null ? "Draw shape" : humanTitle(tool.name());
  }

  /// Whether a tool, drawn or from a module, is active and so names the edit it makes.
  boolean namesHistory() {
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
                && moduleToolOwner.declaration.id().endsWith(".tool." + toolId));
  }

  Viewport.ToolRegistration registerAuthoringTool(String componentId, Viewport.Tool declaration) {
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
    private final WorkspaceToolbar.ExtensionCommand command;
    private boolean removed;

    RegisteredTool(String component, Viewport.Tool declaration) {
      this.component = Objects.requireNonNull(component);
      this.declaration = Objects.requireNonNull(declaration);
      this.command =
          new WorkspaceToolbar.ExtensionCommand(
              declaration.actionId(),
              declaration.title(),
              declaration.description(),
              declaration.icon(),
              null,
              () -> moduleToolOwner == this && session.tool() != null);
      Objects.requireNonNull(declaration.workerToolId());
    }

    private ToolClient.ToolInfo workerTool() {
      return tools.stream().filter(this::matches).findFirst().orElse(null);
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
      var reason = declaration.unavailableReason().get();
      if (reason.isPresent()) return reason;
      if (catalogState != CatalogState.READY) return Optional.of(catalogNote);
      var tool = workerTool();
      return Optional.ofNullable(
          tool == null
              ? "This component doesn’t provide this drawing tool."
              : activationReason(tool));
    }

    @Override
    public void requestActivation() {
      var refusal = unavailableReason();
      if (removed || closed) throw new IllegalStateException(refusal.orElseThrow());
      if (refusal.isPresent()) {
        if (session.tool() == null) {
          layer.title(declaration.title());
          session.drawingError(refusal.get());
        }
        return;
      }
      if (moduleToolOwner == this && session.tool() != null) {
        session.cancel();
        return;
      }
      var requestedSelection = selection;
      var requestedName = selectedName.get();
      session.switchTool(() -> {
        if (!sameDrawingSelection(requestedSelection, requestedName)) {
          session.drawingError("The selection changed. Choose a drawing tool again.");
          return;
        }
        var reason = unavailableReason();
        if (reason.isPresent()) {
          layer.title(declaration.title());
          session.drawingError(reason.get());
          return;
        }
        moduleToolOwner = this;
        start(workerTool());
      });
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

  private boolean sameDrawingSelection(ElementInspector.MemberSelection original, String name) {
    if (!Objects.equals(name, selectedName.get())) return false;
    if (original == null || selection == null) return original == selection;
    return original.target().equals(selection.target())
        && original
            .members()
            .retained()
            .snapshot()
            .equals(selection.members().retained().snapshot());
  }

  void select(ElementInspector.MemberSelection selected) {
    // The inspector reports members again on every engine update. Only a different selection
    // changes what tools are available, and each refresh rebuilds toolbar and menu state.
    if (Objects.equals(selection, selected)) return;
    selection = selected;
    reportFinishedBox();
    updatePick();
    session.refreshLevelRange();
    changed.run();
  }

  void levelSettingsChanged() {
    session.refreshLevelRange();
    layer.drawingInputChanged();
  }

  boolean loading() {
    return catalogState == CatalogState.LOADING || catalogRetry.isRunning();
  }

  void onStateChanged(Runnable listener) {
    changed = listener;
  }

  void externalJobs(BooleanSupplier running, Runnable cancel) {
    externalJobs = running;
    cancelExternalJobs = cancel;
    layer.externalJobs(running);
    layer.drawingInputChanged();
  }

  /// A queued solve blocks tools while the toolbar's run widget reports its pending status.
  void externalJobWaits(BooleanSupplier waiting) {
    externalJobWaits = waiting;
    layer.externalJobWaits(waiting);
  }

  /// Only a started module job can be stopped from the drawing controls.
  private boolean externalJobRunning() {
    return externalJobs.getAsBoolean() && !externalJobWaits.getAsBoolean();
  }

  private String externalJobReason() {
    return externalJobWaits.getAsBoolean() ? ToolLayer.SOLVE_WAITS : RUNNING_JOB.text();
  }

  private void registerRecoveryActions() {
    registerRecovery(
        "tools.retry-drawing",
        "Retry drawing tool",
        () -> {
          session.retry();
          focusCanvas();
        });
    registerRecovery(
        "tools.retry-list",
        "Retry loading drawing tools",
        () -> {
          catalogState = CatalogState.WAITING;
          refresh();
        });
    registerRecovery(
        "tools.open-design-file",
        "Open design file",
        () -> {
          var path = fileToOpen();
          if (path == null) return;
          openDesignFile.accept(path);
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

  private void registerRecovery(String id, String label, Runnable run) {
    actions.register(
        SiteActions.SiteAction.of(id, label, run).availableWhen(() -> unavailableReason(id)));
  }

  private ToolSession.Notice externalNotice() {
    if (externalJobRunning() || session.unavailableReason("cancel-job") == null) return RUNNING_JOB;
    if (session.tool() != null || session.hostDraft() != null || session.hasRedrawHeightOffer())
      return null;
    return catalogProblem;
  }

  private ToolSession.Notice currentNotice() {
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

  void openDesignFile(Consumer<Path> open) {
    openDesignFile = open;
  }

  void openDesignFileForDrawing(BiConsumer<Path, Runnable> open) {
    openDesignFileForDrawing = open;
  }

  void designFiles(Supplier<List<Path>> files) {
    designFiles = files;
  }

  private Path fileToOpen() {
    String name = scratchFileToOpen != null ? scratchFileToOpen : session.fileToOpen();
    if (name == null || openDesignFile == null || text.apply(name) != null) return null;
    return designFiles.get().stream()
        .filter(
            path -> name.equals(path.toString().replace(path.getFileSystem().getSeparator(), "/")))
        .findFirst()
        .orElse(null);
  }

  private void catalogProblem(ToolSession.Notice problem) {
    if (catalogProblem == problem) return;
    catalogProblem = problem;
    layer.drawingInputChanged();
  }

  private void refresh() {
    if (closed) return;
    observeConnection(lsp.connectionGeneration());
    var input = currentInput();
    observeCatalogInput(input);
    if (!EngineReadiness.accepts(lsp.state()) || !currentBindings(input)) {
      waitForCatalogBindings();
      return;
    }
    if (catalogState != CatalogState.WAITING || catalogRetry.isRunning()) return;
    requestCatalog(input);
  }

  /// A replacement connection invalidates the worker session and its discovered actions.
  private void observeConnection(long connection) {
    if (connection == observedConnection) return;
    if (observedConnection != Long.MIN_VALUE)
      session.connectionChanged(ToolSession.CONNECTION_CHANGED);
    observedConnection = connection;
    catalogRequest++;
    catalogRetry.stop();
    catalogInput = null;
    catalogState = CatalogState.WAITING;
    for (String id : declared) actions.remove(id);
    declared.clear();
    tools = List.of();
    catalogNote = "Start the engine to load authoring tools.";
  }

  private void observeCatalogInput(CatalogInput input) {
    if (input.equals(catalogInput)) return;
    catalogInput = input;
    catalogRequest++;
    catalogRetry.stop();
    catalogState = CatalogState.WAITING;
    catalogProblem(null);
  }

  private void waitForCatalogBindings() {
    if (catalogState == CatalogState.LOADING) catalogRequest++;
    catalogState = CatalogState.WAITING;
    catalogRetry.stop();
    catalogNote =
        EngineReadiness.refusal(lsp.state())
            .orElseGet(() ->
                !lsp.checkingDesign() && !lsp.diagnostics().isEmpty()
                    ? "Open Findings to see what is preventing the design from loading."
                    : "Drawing tools need the latest design. Wait for the current check to"
                        + " finish.");
    catalogProblem(null);
    changed.run();
  }

  /// Both results recheck the request and its input on the event thread before publishing.
  private void requestCatalog(CatalogInput input) {
    long ticket = ++catalogRequest;
    catalogState = CatalogState.LOADING;
    catalogNote = "Loading authoring tools…";
    catalogProblem(null);
    changed.run();
    if (closed || ticket != catalogRequest) return;
    new ToolClient(channel)
        .list()
        .thenAccept(found -> SwingUtilities.invokeLater(() -> catalogListed(ticket, input, found)))
        .exceptionally(failure -> {
          SwingUtilities.invokeLater(() -> catalogFailed(ticket, input, failure));
          return null;
        });
  }

  private void catalogListed(long ticket, CatalogInput input, List<ToolClient.ToolInfo> found) {
    if (!currentCatalogRequest(ticket, input)) return;
    tools = found;
    refreshDiscovered();
    catalogNote =
        tools.isEmpty()
            ? "This site has no authoring tools."
            : "Choose a tool for the selected element.";
    catalogState = CatalogState.READY;
    changed.run();
  }

  private void catalogFailed(long ticket, CatalogInput input, Throwable failure) {
    if (!currentCatalogRequest(ticket, input)) return;
    Throwable cause = failure;
    while (cause instanceof CompletionException && cause.getCause() != null)
      cause = cause.getCause();
    if (cause instanceof ServeError.ContentModified) {
      retryCatalog("Reloading drawing tools after the design changed…", 150);
    } else if (cause instanceof ServeError.JobRunning) {
      // A running job blocks discovery too. Retain the catalog while waiting for the retry.
      retryCatalog("Drawing tools will load after the current job finishes.", 500);
    } else {
      catalogState = CatalogState.FAILED;
      catalogNote = "Studio couldn’t load the drawing tools.";
      catalogProblem(
          new ToolSession.Notice(
              catalogNote,
              cause instanceof ServeError error
                  ? Json.encode(
                      Map.of(
                          "code", error.code(),
                          "message", error.getMessage(),
                          "data", error.data()))
                  : cause.toString(),
              "tools.retry-list"));
    }
    changed.run();
  }

  private void retryCatalog(String note, int delay) {
    catalogState = CatalogState.WAITING;
    catalogNote = note;
    catalogRetry.setInitialDelay(delay);
    catalogRetry.restart();
  }

  private CatalogInput currentInput() {
    return new CatalogInput(lsp.connectionGeneration(), lsp.fileVersions(), lsp.elementsSnapshot());
  }

  private boolean currentBindings(CatalogInput input) {
    // Findings leave the elements stale but bound; only a check still in flight is not current.
    if (lsp.checkingDesign()) return false;
    var bound = lsp.elementVersions();
    for (var version : input.versions().entrySet())
      if (!version.getValue().equals(bound.get(version.getKey()))) return false;
    return true;
  }

  private boolean currentCatalogRequest(long ticket, CatalogInput input) {
    if (closed || ticket != catalogRequest) return false;
    if (!input.equals(currentInput())
        || !EngineReadiness.accepts(lsp.state())
        || !currentBindings(input)) {
      refresh();
      return false;
    }
    return true;
  }

  private void refreshDiscovered() {
    for (String id : declared) actions.remove(id);
    declared.clear();
    if (closed) return;
    for (var tool : tools) {
      if (moduleTools.stream()
          .anyMatch(t ->
              t.component.equals(tool.component())
                  && t.declaration.workerToolId().equals(tool.name()))) continue;
      String id = declaredId("tools.start", tool.component(), tool.name());
      declared.add(id);
      actions.register(
          SiteActions.SiteAction.of(
                  id,
                  humanTitle(tool.name()),
                  () -> {
                    moduleToolOwner = null;
                    start(tool);
                  })
              .availableWhen(() -> startReason(tool)));
    }
  }

  static String humanTitle(String name) {
    String words = name.replace('_', ' ').replace('-', ' ');
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  WorkspaceToolbar.ExtensionCommand command(String id) {
    for (var tool : moduleTools) if (tool.declaration.actionId().equals(id)) return tool.command;
    return null;
  }

  private static String declaredId(String prefix, String component, String name) {
    return prefix
        + ".x"
        + HexFormat.of().formatHex((component + "\0" + name).getBytes(StandardCharsets.UTF_8));
  }

  private Target target() {
    return new Target(
        selection.target().path(),
        selection.target().start(),
        Optional.of(selection.members().retained().snapshot()));
  }

  private String selectedReason(List<String> kinds) {
    if (!EngineReadiness.accepts(lsp.state())) return catalogNote;
    if (selectedName.get() == null) return "Select an element first.";
    if (!currentSelection()) return "Wait for the selected element to finish loading.";
    if (selection.readOnly()) return readOnlyReason("element");
    if (!kinds.contains(selection.members().element().kind()))
      return "Select an element this tool can edit: " + String.join(", ", kinds) + ".";
    return null;
  }

  private boolean currentSelection() {
    return selection != null
        && selection.members().element().name().equals(selectedName.get())
        && !lsp.checkingDesign()
        && lsp.elementsSnapshot()
            .map(selection.members().retained().snapshot()::equals)
            .orElse(true);
  }

  private String readOnlyReason(String object) {
    var path = selection.target().path();
    if (path.replace('\\', '/').startsWith(".ae/libraries/"))
      return selection.members().element().name() + " is in a locked library.";
    if (lsp.checkingDesign()) return path + " changed. Wait for the preview to update.";
    return "Fix the findings in the design before editing this " + object + ".";
  }

  private String startReason(ToolClient.ToolInfo tool) {
    if (externalJobs.getAsBoolean()) return externalJobReason();
    if (catalogState != CatalogState.READY) return catalogNote;
    var reason = session.unavailableReason("begin");
    if (reason == null) reason = selectedReason(tool.kinds());
    return reason != null ? reason : mismatchFileReason(tool);
  }

  private String activationReason(ToolClient.ToolInfo tool) {
    if (externalJobs.getAsBoolean()) return externalJobReason();
    var reason = session.unavailableReason("switch");
    if (reason != null) return reason;
    if (currentSelection() && tool.kinds().contains(selection.members().element().kind())) {
      reason = selectedReason(tool.kinds());
      return reason != null ? reason : mismatchFileReason(tool);
    }
    String selected = selectedName.get();
    if (selected != null && !currentSelection()) {
      var bound = lsp.elements().stream().filter(e -> e.name().equals(selected)).findFirst();
      if (bound.isEmpty() || tool.kinds().contains(bound.get().kind()))
        return "Wait for the selected element to finish loading.";
    }
    if (tool.kinds().size() != 1) return "Select a compatible element first.";
    return designFileForScratch().isBlank() ? "Create a design file to draw in." : null;
  }

  private String mismatchFileReason(ToolClient.ToolInfo tool) {
    return drawingShape(tool).filter(shape -> !shape.accepts(tool)).isPresent()
            && designFileForScratch().isBlank()
        ? "Create a design file to draw in."
        : null;
  }

  private Optional<DrawingShape> drawingShape(ToolClient.ToolInfo tool) {
    return tool.gesture().orElse(null) instanceof ToolClient.Sequence
        ? DrawingShape.read(selection.members())
        : Optional.empty();
  }

  private WorkspaceEdit.Position elementStart(Target fallback) {
    String source = text.apply(fallback.path());
    if (source == null || element == null || kind == null) return fallback.start();
    var block =
        Pattern.compile(
                "(?m)^([ \t]*)"
                    + Pattern.quote(kind)
                    + "[ \t]+"
                    + Pattern.quote(element)
                    + "[ \t]*\\{")
            .matcher(source);
    // If the named target was removed, EOF lets the worker refuse it instead of accidentally
    // drawing into a different block at the old position.
    int offset = block.find() ? block.end(1) : source.length();
    long line = 0;
    int start = 0;
    for (int i = 0; i < offset; i++)
      if (source.charAt(i) == '\n') {
        line++;
        start = i + 1;
      }
    return new WorkspaceEdit.Position(line, offset - start);
  }

  private Workspace.Selected selectionSnapshot() {
    String name = selectedName.get();
    if (name == null) return new Workspace.Selected(List.of());
    boolean hasMembers = selection != null && name.equals(selection.members().element().name());
    var path =
        hasMembers
            ? Optional.of(selection.target().path())
            : lsp.elements().stream()
                .filter(e -> name.equals(e.name()))
                .map(LanguageServer.Element::path)
                .findFirst();
    return new Workspace.Selected(
        List.of(
            new Workspace.Element(
                name, path, hasMembers ? selection.members().solved() : Map.of())));
  }

  void selectedName(Supplier<String> value) {
    selectedName = value;
  }

  void onSelectElement(BiConsumer<Workspace.Element, WorkspaceEdit.Position> select) {
    selectElement = select;
  }

  private void finished(List<Point> points, boolean edited) {
    var after = before;
    var design = Optional.<Viewport.DesignText>empty();
    if (edited && drawingFile != null) {
      String buffer = text.apply(drawingFile);
      if (drawingMembers == null) drawingResult(element + " added.");
      else if (session.placement() instanceof ToolClient.Box)
        finishedBox =
            new FinishedBox(
                drawingFile,
                buffer,
                drawingMembers,
                new MemberValue.BoxValue(new Span(points.getFirst(), points.getLast())));
      else drawingResult(element + " updated.");
      var selected = new Workspace.Element(element, Optional.of(drawingFile));
      selectElement.accept(
          selected, elementStart(Target.of(drawingFile, new WorkspaceEdit.Position(0, 0))));
      after = new Workspace.Selected(List.of(selected));
      design = Optional.of(new Viewport.DesignText(drawingFile, buffer));
    }
    if (moduleToolOwner == null) return;
    var event =
        new Viewport.Finished(
            points.stream().map(p -> new Workspace.Point(p.x(), p.y(), p.z())).toList(),
            before,
            after,
            design);
    finishing = true;
    try {
      List.copyOf(moduleToolOwner.listeners).forEach(listener -> listener.accept(event));
    } finally {
      finishing = false;
    }
  }

  private void reportFinishedBox() {
    if (finishedBox == null || selection == null || selection.readOnly()) return;
    var finished = finishedBox;
    if (!finished.buffer().equals(text.apply(finished.file()))) {
      finishedBox = null;
      return;
    }
    var after = selection.members();
    if (!finished.file().equals(selection.target().path())
        || !finished.before().element().name().equals(after.element().name())
        || finished.before().retained().snapshot().equals(after.retained().snapshot())) return;
    finishedBox = null;
    var added = addedBoxName(finished.before(), after, finished.drawn());
    drawingResult(added == null ? after.element().name() + " updated." : added + " added.");
  }

  private static String addedBoxName(
      WorkspaceClient.Members before, WorkspaceClient.Members after, MemberValue.BoxValue drawn) {
    String added = null;
    for (var member : after.members()) {
      if (member.type() != MemberType.RECORDS) continue;
      var next = rows(member);
      if (next.isEmpty() || !next.getLast().containsValue(drawn)) continue;
      var earlier =
          before.members().stream()
              .filter(previous -> previous.name().equals(member.name()))
              .findFirst()
              .orElse(null);
      var old = earlier == null ? List.of() : rows(earlier);
      if (next.size() != old.size() + 1 || !next.subList(0, old.size()).equals(old)) continue;
      if (added != null) return null;
      added = MemberNames.address(after, new ShapeId(member.name(), old.size(), null));
    }
    return added;
  }

  private static List<Map<String, MemberValue>> rows(Member member) {
    return member.written().map(Member.Written::value).orElse(null)
            instanceof MemberValue.RecordsValue value
        ? value.rows()
        : List.of();
  }

  private String uniqueName(String kind, String path) {
    String prefix = (kind.equals("water_body") ? "water" : kind) + "_";
    var names = new HashSet<String>();
    for (var value : lsp.elements()) names.add(value.name());
    var words =
        Pattern.compile("\\b" + Pattern.quote(prefix) + "[0-9]+\\b").matcher(text.apply(path));
    while (words.find()) names.add(words.group());
    int i = 1;
    while (names.contains(prefix + i)) i++;
    return prefix + i;
  }

  private void start(ToolClient.ToolInfo tool) {
    long request = ++drawingRequest;
    if (!currentSelection() || !tool.kinds().contains(selection.members().element().kind())) {
      startNew(
          request, tool, new NewDrawing(designFileForScratch(), tool.kinds().getFirst(), null, ""));
      return;
    }
    var shape = drawingShape(tool);
    if (shape.isPresent() && !shape.get().accepts(tool)) {
      var bound = selection.members();
      startNew(
          request,
          tool,
          new NewDrawing(
              designFileForScratch(),
              bound.element().kind(),
              bound.retained().snapshot(),
              mismatchGuidance(tool, bound.element().kind(), shape.get())));
    } else {
      startBound(tool, shape.isPresent());
    }
  }

  private String mismatchGuidance(
      ToolClient.ToolInfo tool, String selectedKind, DrawingShape shape) {
    String title = toolTitle(tool).toLowerCase(Locale.ROOT);
    var alternatives =
        tools.stream()
            .filter(candidate -> candidate.component().equals(tool.component()))
            .filter(
                candidate -> candidate.kinds().contains(selectedKind) && shape.accepts(candidate))
            .filter(candidate ->
                moduleTools.stream()
                    .noneMatch(
                        entry -> entry.matches(candidate) && !entry.declaration.editsDesign()))
            .map(this::toolTitle)
            .distinct()
            .toList();
    String drawing =
        workerEditsDesign() ? "Drawing a new " + title + "." : "Drawing " + title + " separately.";
    return alternatives.isEmpty()
        ? drawing
        : drawing
            + " Use "
            + String.join(" or ", alternatives)
            + " to redraw the selected "
            + shape.word().replace('_', ' ')
            + ".";
  }

  private void startNew(long request, ToolClient.ToolInfo tool, NewDrawing draft) {
    String file = draft.path();
    if (file.isBlank()) return;
    rememberFocus();
    if (text.apply(file) != null) {
      startScratch(tool, draft, uniqueName(draft.kind(), file));
      return;
    }
    if (openDesignFileForDrawing == null) return;
    var owner = moduleToolOwner;
    var requestedSelection = selection;
    var requestedName = selectedName.get();
    openDesignFileForDrawing.accept(
        Path.of(file),
        () -> {
          if (closed
              || drawingRequest != request
              || moduleToolOwner != owner
              || externalJobs.getAsBoolean()
              || session.unavailableReason("scratch") != null
              || text.apply(file) == null) return;
          if (draft.snapshot() != null
              && !sameDrawingSelection(requestedSelection, requestedName)) {
            session.drawingError("The selection changed. Choose a drawing tool again.");
            return;
          }
          startScratch(tool, draft, uniqueName(draft.kind(), file));
        });
  }

  private void startBound(ToolClient.ToolInfo tool, boolean shaped) {
    var target = target();
    rememberFocus();
    drawingMembers = selection.members();
    kind = drawingMembers.element().kind();
    drawingFile = target.path();
    element = drawingMembers.element().name();
    prepareDrawing(
        tool,
        resultLabel("Update " + element),
        shaped && workerEditsDesign() ? "Redrawing " + element + "." : "");
    session.begin(tool, target);
    showWorkerDrawing(tool);
  }

  private void startScratch(ToolClient.ToolInfo tool, NewDrawing draft, String name) {
    drawingMembers = null;
    kind = draft.kind();
    drawingFile = draft.path();
    element = name;
    prepareDrawing(tool, resultLabel("Add " + element), draft.guidance());
    session.scratch(tool, drawingFile, kind, element, draft.snapshot());
    showWorkerDrawing(tool);
  }

  private void prepareDrawing(ToolClient.ToolInfo tool, String label, String guidance) {
    focusCanvas();
    finishedBox = null;
    before = selectionSnapshot();
    layer.title(toolTitle(tool));
    layer.resultLabel(label);
    layer.drawingGuidance(guidance);
  }

  private void showWorkerDrawing(ToolClient.ToolInfo tool) {
    if (tool.gesture().isEmpty() || view.mode() != ViewMode.PLAN) context.run("scene.mode-3d");
    focusCanvas();
  }

  private String toolTitle(ToolClient.ToolInfo tool) {
    for (var entry : moduleTools) {
      if (entry.matches(tool)) return entry.declaration.title();
    }
    return humanTitle(tool.name());
  }

  private String resultLabel(String fallback) {
    return moduleToolOwner == null ? fallback : moduleToolOwner.declaration.resultLabel();
  }

  private String finishGuidance() {
    String label = layer.finishLabel();
    if (label == null) return "";
    return session.writesDesign()
        ? " Use " + label + " to save the edit to the design file."
        : " Use " + label + " when the preview is ready.";
  }

  private void focusCanvas() {
    var mode = view.mode();
    var canvas = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION ? view.sliceView() : view;
    if (KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner() != canvas)
      focusRequest.accept(canvas);
    var window = SwingUtilities.getWindowAncestor(view);
    if (drawingOpen && window != null && !window.isFocused() && activationWindow != window) {
      clearDrawingActivation();
      activationWindow = window;
      window.addWindowFocusListener(drawingActivation);
    }
  }

  private void clearDrawingActivation() {
    if (activationWindow != null) activationWindow.removeWindowFocusListener(drawingActivation);
    activationWindow = null;
  }

  private void rememberFocus() {
    // Replacing a drawing keeps the origin until its focus handoff is complete.
    if (drawingOpen || focusReturnPending) return;
    focusBeforeDrawing =
        KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    var window = SwingUtilities.getWindowAncestor(view);
    if (window != null
        && focusBeforeDrawing != null
        && SwingUtilities.getWindowAncestor(focusBeforeDrawing) != window)
      focusBeforeDrawing = null;
  }

  /// Move focus before the starting control can be disabled or hidden.
  private void moveFocusOffDrawingOrigin() {
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    if (owner == null || owner != focusBeforeDrawing || drawingFocus(owner)) return;
    var mode = view.mode();
    focusRequest.accept(
        mode == ViewMode.PLAN || mode == ViewMode.ELEVATION ? view.sliceView() : view);
  }

  /// Keep keys on the canvas unless the builder deliberately moved focus during the drawing.
  private void returnFocus() {
    SwingUtilities.invokeLater(() -> {
      if (!focusReturnPending) return;
      focusReturnPending = false;
      if (drawingOpen || closed) return;
      var target = focusBeforeDrawing;
      focusBeforeDrawing = null;
      var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
      if (owner != null && !drawingFocus(owner) && owner != target) return;
      if (target instanceof JTextComponent text
          && text.isEditable()
          && text.isEnabled()
          && SwingUtilities.getAncestorOfClass(MemberForm.class, text) != null
          && visibleInWorkspace(text)) {
        focusRequest.accept(target);
      } else {
        view.focusCanvasWithoutGrip();
        focusCanvas();
      }
    });
  }

  private Consumer<Component> focusRequest = Component::requestFocusInWindow;

  /// Tests with no window stand in for the focus request a window would deliver.
  void focusRequest(Consumer<Component> request) {
    focusRequest = request;
  }

  /// The preview canvas and the drawing's own prompt and number field.
  private boolean drawingFocus(Component component) {
    return component == view
        || component == view.sliceView()
        || SwingUtilities.getAncestorOfClass(DrawingPrompt.class, component) != null
        || SwingUtilities.isDescendingFrom(component, drawingEditor.component());
  }

  private boolean visibleInWorkspace(Component component) {
    Component root = view;
    while (root.getParent() != null) root = root.getParent();
    for (var at = component; at != null; at = at.getParent()) {
      if (!at.isVisible()) return false;
      if (at == root) return true;
    }
    return false;
  }

  String unavailableReason(String id) {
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
      case "tools.retry-drawing" -> session.canRetry() ? null : "No drawing to retry.";
      case "tools.retry-list" ->
          catalogProblem != null && currentBindings(currentInput())
              ? null
              : "No drawing tool list to retry.";
      case "tools.open-design-file" -> fileToOpen() == null ? "No design file to open." : null;
      case "tools.draw", "tools.draw-add", "tools.draw-height" -> drawingUnavailableReason(id);
      case "tools.draw-remove" ->
          pickEditor == null
              ? session.backReason()
              : pickEditor.count() == 0
                  ? "There’s no element to remove from the selection."
                  : session.unavailableReason("pick");
      case "tools.pick" -> finishPickReason();
      case "tools.pick-selected" -> pickSelectedReason();
      case "tools.pick-remove" ->
          pickEditor == null || !pickEditor.hasRemoval()
              ? "Select an element in the list to remove it."
              : session.unavailableReason("pick");
      case "tools.range" ->
          session.ranges().isEmpty()
              ? "This tool has no ranges."
              : session.unavailableReason("range");
      case "tools.scratch" ->
          catalogState != CatalogState.READY || tools.isEmpty()
              ? catalogNote
              : session.unavailableReason("scratch");
      case "tools.commit" -> finishRefusal();
      case "tools.raise-box-top",
          "tools.lower-box-top",
          "tools.raise-box-bottom",
          "tools.lower-box-bottom" ->
          session.adjustableHeight() ? null : "Use Change height to open the height controls.";
      case "tools.cancel" ->
          pickEditor == null
              ? session.unavailableReason("cancel")
              : session.unavailableReason("pick");
      case "tools.cancel-job" -> cancelJobReason();
      case "tools.insert" -> session.unavailableReason("insert");
      case "tools.remove", "tools.coordinates" ->
          layer.selected() == null
              ? "Focus a tool point first."
              : session.unavailableReason("move");
      case "tools.box" ->
          boxPoints().size() == 2
              ? session.unavailableReason("move")
              : "Focus a grip on a tool shape with two points.";
      default -> "Choose a tool or solver.";
    };
  }

  private String drawingUnavailableReason(String id) {
    var placement = session.placement();
    if (placement == null) return "This tool doesn’t accept drawn points.";
    if (!id.equals("tools.draw")
        && (!drawingEditor.isOpen() || !drawingEditor.submitId().equals(id)))
      return "Open the coordinate field for this step first.";
    if (!session.adjustableHeight()
        && !session.footprintLevelStep()
        && session.drawing().size() >= placement.max()) return "Use Back to change a point.";
    return session.unavailableReason("place");
  }

  private String finishRefusal() {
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

  private String finishPickReason() {
    if (session.picks().isEmpty()) return "This tool doesn’t ask you to select any elements.";
    if (session.placement() != null) return "Finish this drawing first.";
    String reason = session.unavailableReason("pick");
    return reason != null || pickEditor == null ? reason : pickEditor.finishReason();
  }

  private String cancelJobReason() {
    if (externalJobRunning()) return null;
    // The run widget owns cancellation while a solve is waiting to start.
    if (externalJobWaits.getAsBoolean())
      return "The solve hasn’t started. Cancel solve stops it while it waits.";
    return session.unavailableReason("cancel-job");
  }

  void run(String id) {
    if (unavailableReason(id) != null) return;
    switch (id) {
      case "tools.draw" -> openDrawingEditor("");
      case "tools.draw-add", "tools.draw-height" -> submitDrawingInput();
      case "tools.draw-remove" -> {
        if (pickEditor != null) {
          pickEditor.back();
          updatePick();
        } else {
          drawingEditor.close();
          session.removeCell();
        }
        focusCanvas();
      }
      case "tools.scratch" -> scratch();
      case "tools.pick" -> pick();
      case "tools.pick-selected" -> {
        pickEditor.add(selection.members().element().name());
        updatePick();
      }
      case "tools.pick-remove" -> {
        pickEditor.remove();
        updatePick();
      }
      case "tools.range" -> range();
      case "tools.commit" -> {
        session.commit();
        if (drawingOpen) focusCanvas();
      }
      case "tools.raise-box-top" -> layer.nudgeBoxEdge(false, 1);
      case "tools.lower-box-top" -> layer.nudgeBoxEdge(false, -1);
      case "tools.raise-box-bottom" -> layer.nudgeBoxEdge(true, 1);
      case "tools.lower-box-bottom" -> layer.nudgeBoxEdge(true, -1);
      case "tools.cancel" -> {
        if (pickEditor != null) {
          closePick();
          focusCanvas();
        } else session.cancel();
      }
      case "tools.cancel-job" -> {
        if (externalJobRunning()) cancelExternalJobs.run();
        else session.cancelJob();
      }
      case "tools.insert" -> coordinates(true);
      case "tools.coordinates" -> coordinates(false);
      case "tools.remove" -> {
        var point = layer.selected();
        session.remove(point.handle(), point.index());
      }
      case "tools.box" -> box();
      default -> throw new IllegalArgumentException(id);
    }
  }

  private record ScratchFields(
      JComboBox<String> tools,
      JComboBox<String> kinds,
      JTextField file,
      JTextField name,
      Prose refusal,
      AbstractButton openFile) {}

  private void scratch() {
    var availableTools = tools;
    if (availableTools.isEmpty()) return;
    drawingRequest++;
    rememberFocus();
    var fields = scratchFields(availableTools);
    var scaffold = scratchDialog(fields);
    clearScratchRefusalOnFileEdit(scaffold, fields);
    scaffold
        .primary("Start drawing")
        .addActionListener(event -> submitScratch(scaffold, fields, availableTools));
    presenter.show(scaffold, "Create element with tool", true);
  }

  private ScratchFields scratchFields(List<ToolClient.ToolInfo> availableTools) {
    var names = availableTools.stream().map(this::toolTitle).toArray(String[]::new);
    var choice = new JComboBox<>(names);
    var kind = new JComboBox<String>();
    Runnable update =
        () -> {
          kind.removeAllItems();
          for (String name : availableTools.get(choice.getSelectedIndex()).kinds())
            kind.addItem(name);
        };
    choice.addActionListener(event -> update.run());
    update.run();
    var file = new JTextField(designFileForScratch());
    var name = new JTextField();
    var refusal = Prose.small("", "danger-text");
    refusal.setVisible(false);
    var openFile = Buttons.secondary("Open design file");
    openFile.setActionCommand("tools.open-design-file");
    openFile.putClientProperty("studio.actionId", "tools.open-design-file");
    openFile.addActionListener(event -> MenuBars.dispatch(context, "tools.open-design-file"));
    openFile.setVisible(false);
    choice.getAccessibleContext().setAccessibleName("Authoring tool");
    kind.getAccessibleContext().setAccessibleName("Element kind");
    file.getAccessibleContext().setAccessibleName("Design file");
    name.getAccessibleContext().setAccessibleName("New element name");
    return new ScratchFields(choice, kind, file, name, refusal, openFile);
  }

  private DialogScaffold scratchDialog(ScratchFields fields) {
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Choose the tool and name the new element.");
    scaffold.body(
        FormLayout.form()
            .field("Tool", fields.tools())
            .field("Kind", fields.kinds())
            .field("Design file", fields.file())
            .field("New element name", fields.name())
            .full(fields.refusal())
            .full(fields.openFile()));
    scaffold.closeLabel("Cancel");
    scaffold.onDismiss(() -> scratchFileToOpen = null);
    return scaffold;
  }

  /// The recovery action belongs to the refused path and expires when that input changes.
  private void clearScratchRefusalOnFileEdit(DialogScaffold scaffold, ScratchFields fields) {
    fields
        .file()
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                clear();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                clear();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {}

              private void clear() {
                scratchFileToOpen = null;
                if (!fields.refusal().isVisible()) return;
                fields.openFile().setVisible(false);
                fields.refusal().setVisible(false);
                scaffold.fit();
              }
            });
  }

  private void submitScratch(
      DialogScaffold scaffold, ScratchFields fields, List<ToolClient.ToolInfo> availableTools) {
    String path = fields.file().getText().strip();
    String element = fields.name().getText().strip();
    String reason = scratchReason(path, element);
    if (reason != null) {
      // Keep the pending inputs available until the user fixes the refusal.
      fields.refusal().setText(reason);
      fields.refusal().getAccessibleContext().setAccessibleName(reason);
      fields.refusal().setVisible(true);
      scratchFileToOpen = path;
      fields.openFile().setVisible(fileToOpen() != null);
      scaffold.fit();
      return;
    }

    scaffold.dismiss();
    var tool = availableTools.get(fields.tools().getSelectedIndex());
    moduleToolOwner = null;
    startScratch(
        tool, new NewDrawing(path, (String) fields.kinds().getSelectedItem(), null, ""), element);
  }

  private String designFileForScratch() {
    if (currentSelection()
        && !selection.readOnly()
        && DesignFiles.acceptsElements(Path.of(selection.target().path()))
        && text.apply(selection.target().path()) != null) return selection.target().path();
    String active = activeFile.get();
    if (active != null
        && DesignFiles.acceptsElements(Path.of(active))
        && text.apply(active) != null) return active;
    return designFiles.get().stream()
        .filter(DesignFiles::acceptsElements)
        .map(path -> path.toString().replace(path.getFileSystem().getSeparator(), "/"))
        .findFirst()
        .orElse("");
  }

  private String scratchReason(String path, String element) {
    if (path.isEmpty() || element.isEmpty()) return "Enter a design file and a new element name.";
    if (!DesignFiles.acceptsElements(Path.of(path)))
      return "Open a design file other than site.ae before drawing.";
    if (!element.matches("[a-z][a-z0-9_]*"))
      return "Start the element name with a lowercase letter, then use lowercase letters, digits"
          + " and underscores.";
    if (text.apply(path) == null) return path + " must be open before drawing.";
    return session.unavailableReason("scratch");
  }

  void activeFile(Supplier<String> file) {
    activeFile = file;
  }

  void presentDialogs(Presenter presenter) {
    this.presenter = presenter;
  }

  private String pickSelectedReason() {
    if (pickEditor == null) return "Open Pick tool elements first.";
    String reason = session.unavailableReason("pick");
    if (reason != null) return reason;
    if (selection == null) return "Select an element in 3D or Site.";
    return pickEditor.addReason(
        selection.members().element().name(), selection.members().element().kind());
  }

  private void pick() {
    if (pickEditor != null) {
      var open = pickEditor;
      session.pick(
          open.state().name(),
          open.elements(),
          () -> {
            if (pickEditor == open) closePick();
          });
      return;
    }
    pickEditor = new ToolPickEditor(session.picks(), context, this::updatePick);
    layer.pickEditor(pickEditor);
    updatePick();
    focusCanvas();
  }

  private void updatePick() {
    if (pickEditor == null) return;
    pickEditor.availability(context);
    layer.drawingInputChanged();
    changed.run();
  }

  private void closePick() {
    if (pickEditor == null) return;
    pickEditor = null;
    layer.pickEditor(null);
    changed.run();
  }

  private void range() {
    if (rangeEditor != null) {
      session.range(rangeEditor.range(), rangeEditor.from(), rangeEditor.to());
      return;
    }
    rangeEditor =
        new ToolRangeEditor(
            session.ranges(),
            finishGuidance(),
            context,
            () -> {
              rangeDialog = null;
              rangeEditor = null;
              changed.run();
            });
    rangeDialog = rangeEditor.show(view, "Edit tool range");
  }

  private void closeGestureEditors() {
    closePick();
    if (rangeDialog != null) rangeDialog.dispose();
  }

  private void coordinates(boolean insert) {
    if (pointEntry != null && pointEntry.insert() == insert) {
      submitPoint();
      return;
    }
    if (pointEntry != null) pointEntry.dialog().dismiss();
    if (session.tool() == null) return;
    var names =
        session.tool().handles().stream().map(ToolClient.HandleSpec::name).toArray(String[]::new);
    var handle = new JComboBox<>(names);
    var selected = layer.selected();
    if (selected != null) handle.setSelectedItem(selected.handle());
    handle.setEnabled(insert);
    var field = new JTextField(selected == null ? "0, 0, 0" : coordinates(selected.position()));
    field.setColumns(24);
    String id = insert ? "tools.insert" : "tools.coordinates";
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading(insert ? "Add a point at exact coordinates." : "Set the point's coordinates.");
    scaffold.closeLabel("Cancel").initialFocus(field);
    var refusal = coordinateRefusal();
    var submit = scaffold.primary(insert ? "Add point" : "Move point");
    submit.addActionListener(event -> MenuBars.dispatch(context, id));
    field.addActionListener(event -> MenuBars.dispatch(context, id));
    handle.getAccessibleContext().setAccessibleName("Tool handle");
    field.getAccessibleContext().setAccessibleName("Tool point coordinates in blocks");
    scaffold.intro("Press Enter to place the point in the preview." + finishGuidance());
    scaffold.body(
        FormLayout.form()
            .field("Handle", handle)
            .field("X, Y, Z in blocks (up to three decimal places)", field)
            .full(refusal));
    scaffold.onDismiss(() -> {
      if (pointEntry != null && pointEntry.dialog() == scaffold) pointEntry = null;
    });
    pointEntry = new PointEntry(scaffold, field, handle, refusal, insert);
    presenter.show(scaffold, insert ? "Add tool point" : "Move tool point with coordinates", false);
    // The scaffold puts focus on the first control once it is up; this is the one to type in.
    SwingUtilities.invokeLater(() -> {
      field.requestFocusInWindow();
      field.selectAll();
    });
  }

  private void submitPoint() {
    var entry = pointEntry;
    if (entry == null) return;
    var position = readCoordinates(entry.dialog(), entry.coordinates(), entry.refusal());
    if (position != null) {
      if (entry.insert()) {
        String name = (String) entry.handle().getSelectedItem();
        long index = session.handles().stream().filter(p -> p.handle().equals(name)).count();
        session.insert(name, index, position);
      } else {
        var selected = layer.selected();
        if (selected == null) return;
        session.move(selected.handle(), selected.index(), position);
      }
      entry.coordinates().selectAll();
    }
  }

  private List<ToolClient.HandlePoint> boxPoints() {
    var selected = layer.selected();
    return selected == null
        ? List.of()
        : session.handles().stream().filter(p -> p.handle().equals(selected.handle())).toList();
  }

  private void box() {
    var points = boxPoints();
    if (points.size() != 2) return;
    var min = new JTextField(coordinates(points.get(0).position()));
    var max = new JTextField(coordinates(points.get(1).position()));
    min.getAccessibleContext().setAccessibleName("First tool corner coordinates");
    max.getAccessibleContext().setAccessibleName("Second tool corner coordinates");
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Set exact coordinates for both corners.");
    var minRefusal = coordinateRefusal();
    var maxRefusal = coordinateRefusal();
    scaffold.body(
        FormLayout.form()
            .field("First corner: X, Y, Z", min)
            .full(minRefusal)
            .field("Second corner: X, Y, Z", max)
            .full(maxRefusal));
    scaffold.closeLabel("Cancel");
    scaffold
        .primary("Set corners")
        .addActionListener(event -> {
          Point first = readCoordinates(scaffold, min, minRefusal);
          if (first == null) return;
          Point second = readCoordinates(scaffold, max, maxRefusal);
          if (second == null) return;
          session.move(points.get(0).handle(), points.get(0).index(), first);
          session.move(points.get(1).handle(), points.get(1).index(), second);
          scaffold.dismiss();
          view.focus();
        });
    presenter.show(scaffold, "Set tool corners", true);
  }

  private static Prose coordinateRefusal() {
    var refusal = Prose.small("", "danger-text");
    refusal.setVisible(false);
    return refusal;
  }

  private static Point readCoordinates(DialogScaffold dialog, JTextField field, Prose refusal) {
    try {
      var point = parseCoordinates(field.getText());
      if (refusal.isVisible()) {
        refusal.setVisible(false);
        field.getAccessibleContext().setAccessibleDescription(null);
        dialog.fit();
      }
      return point;
    } catch (IllegalArgumentException failure) {
      refusal.setText(failure.getMessage());
      refusal.setVisible(true);
      field.getAccessibleContext().setAccessibleDescription(failure.getMessage());
      dialog.fit();
      field.requestFocusInWindow();
      field.selectAll();
      return null;
    }
  }

  static Point parseCoordinates(String text) {
    var parts = text.strip().split("[\\s,]+", -1);
    if (parts.length != 3) throw new IllegalArgumentException("Enter X, Y and Z in blocks.");
    try {
      return new Point(
          new BigDecimal(parts[0]).movePointRight(3).longValueExact(),
          new BigDecimal(parts[1]).movePointRight(3).longValueExact(),
          new BigDecimal(parts[2]).movePointRight(3).longValueExact());
    } catch (NumberFormatException | ArithmeticException failure) {
      throw new IllegalArgumentException(
          "Enter numbers with up to three decimal places within the coordinate range.", failure);
    }
  }

  private static String coordinates(Point point) {
    return BigDecimal.valueOf(point.x(), 3).toPlainString()
        + ", "
        + BigDecimal.valueOf(point.y(), 3).toPlainString()
        + ", "
        + BigDecimal.valueOf(point.z(), 3).toPlainString();
  }

  void close() {
    if (escapeFocus != null) escapeFocus.removeKeyEventDispatcher(escapeDrawing);
    clearDrawingActivation();
    closed = true;
    catalogRetry.stop();
    catalogRequest++;
    if (pointEntry != null) pointEntry.dialog().dismiss();
    closeGestureEditors();
    unsubscribe.run();
    while (!moduleTools.isEmpty()) moduleTools.getLast().close();
    for (String id : declared) actions.remove(id);
    for (String id : RECOVERY_ACTIONS) actions.remove(id);
    session.close();
  }
}
